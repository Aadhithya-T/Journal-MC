package com.mcjournal;

import java.util.*;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Handles chunk voxel mesh generation, coalesced streaming invalidations, and neighbor mesh rebuilds.
 *
 * <p>E2 scheduling contract:
 * <ul>
 *   <li>At most one active {@link ChunkStatus#MESHING} worker task exists per {@link ChunkPos};
 *       overlapping invalidations coalesce atomically via {@code bumpMeshRevision() + requestRemesh()}.</li>
 *   <li>Streaming publishes ({@link #notifyChunkPublished}) defer meshing inside a bounded,
 *       FIFO-ordered coalescing set until a chunk's cardinal neighbors finish generating
 *       (or {@link #DEFAULT_COALESCE_WAIT_MS} elapses as an anti-starvation bound), preventing
 *       bursty intermediate rebuilds and stale neighbor-arrival discards.</li>
 *   <li>Ready streaming chunks are dispatched in player-distance order (expired entries first
 *       for starvation freedom).</li>
 *   <li>Unloading, replaced, or out-of-range streaming chunks are cancelled <em>before</em>
 *       calling {@link ChunkMeshBuilder#buildMesh} so obsolete work is never executed unnecessarily.</li>
 *   <li>Enforces world bounds so invalid out-of-world chunk meshes are never requested or built.</li>
 * </ul>
 */
public class ChunkMesher {
    private static final int MAX_SYNC_RETRIES = 8;
    public static final long DEFAULT_COALESCE_WAIT_MS = 100L;

    private record PendingEntry(Chunk chunk, long firstScheduledNanos, long enqueuedAtNanos) {}
    private record ReadyEntry(ChunkPos pos, PendingEntry entry, boolean expired, int distSq) {}

    private final ConcurrentMap<ChunkPos, Chunk> chunks;
    private final ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes;
    private final ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses;
    private final ChunkUploadQueue uploadQueue;

    private final Object coalesceLock = new Object();
    private final LinkedHashMap<ChunkPos, PendingEntry> pendingStreaming = new LinkedHashMap<>();
    private final AtomicInteger queuedExecutorJobs = new AtomicInteger(0);
    private volatile long coalesceWaitNanos = TimeUnit.MILLISECONDS.toNanos(DEFAULT_COALESCE_WAIT_MS);
    private volatile PipelineMetrics metrics = PipelineMetrics.NOOP;

    public ChunkMesher(ConcurrentMap<ChunkPos, Chunk> chunks,
                       ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes,
                       ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses,
                       ChunkUploadQueue uploadQueue) {
        this.chunks = chunks;
        this.meshes = meshes;
        this.chunkStatuses = chunkStatuses;
        this.uploadQueue = uploadQueue;
    }

    public void setMetrics(PipelineMetrics metrics) {
        this.metrics = (metrics != null) ? metrics : PipelineMetrics.NOOP;
    }

    public PipelineMetrics getMetrics() {
        return metrics;
    }

    public void setCoalesceWaitMillis(long waitMillis) {
        this.coalesceWaitNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, waitMillis));
    }

    public long getCoalesceWaitMillis() {
        return TimeUnit.NANOSECONDS.toMillis(coalesceWaitNanos);
    }

    public int getPendingStreamingCount() {
        synchronized (coalesceLock) {
            return pendingStreaming.size();
        }
    }

    public int getQueuedExecutorJobCount() {
        return Math.max(0, queuedExecutorJobs.get());
    }

    /**
     * Cancels any deferred streaming mesh request for {@code pos} (e.g. on unload or replacement).
     */
    public void cancelPendingStreaming(ChunkPos pos) {
        if (pos == null) return;
        PendingEntry removed;
        synchronized (coalesceLock) {
            removed = pendingStreaming.remove(pos);
        }
        if (removed != null) {
            metrics.recordMeshEndToEnd((System.nanoTime() - removed.firstScheduledNanos()) / 1_000_000.0,
                    PipelineMetrics.MeshOutcome.CANCELLED);
        }
    }

    /**
     * Clears all deferred streaming mesh requests (used during controlled shutdown).
     */
    public void cancelAllPendingStreaming() {
        List<PendingEntry> cancelled;
        synchronized (coalesceLock) {
            if (pendingStreaming.isEmpty()) return;
            cancelled = new ArrayList<>(pendingStreaming.values());
            pendingStreaming.clear();
        }
        long now = System.nanoTime();
        PipelineMetrics m = this.metrics;
        for (PendingEntry entry : cancelled) {
            m.recordMeshEndToEnd((now - entry.firstScheduledNanos()) / 1_000_000.0,
                    PipelineMetrics.MeshOutcome.CANCELLED);
        }
    }

    /**
     * Notifies the scheduler that {@code pos} was newly generated and published.
     * Coalesces mesh requests for {@code pos} and its already-loaded cardinal neighbors
     * inside {@code pendingStreaming}, then dispatches all chunks whose cardinal neighbors
     * have finished generating (or whose anti-starvation deadline elapsed).
     */
    public void notifyChunkPublished(ChunkPos pos, ChunkManager world, ExecutorService workers) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
        if (workers == null || workers.isShutdown()) {
            return;
        }

        long now = System.nanoTime();
        PipelineMetrics m = this.metrics;
        int px = pos.x();
        int pz = pos.z();
        ChunkPos[] affected = {
            pos,
            new ChunkPos(px - 1, pz),
            new ChunkPos(px + 1, pz),
            new ChunkPos(px, pz - 1),
            new ChunkPos(px, pz + 1)
        };

        synchronized (coalesceLock) {
            for (ChunkPos candidate : affected) {
                if (world != null && !world.getWorldBounds().isValidChunk(candidate)) {
                    continue;
                }
                m.recordMeshRequest();
                Chunk chunk = chunks.get(candidate);
                ChunkStatus status = chunkStatuses.get(candidate);
                if (chunk == null || status == null || status.isUnloading()
                        || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                    continue;
                }
                if (status == ChunkStatus.MESHING) {
                    chunk.bumpMeshRevision();
                    chunk.requestRemesh();
                    m.recordMeshCoalesced();
                    continue;
                }
                PendingEntry existing = pendingStreaming.get(candidate);
                if (existing != null && existing.chunk() == chunk) {
                    m.recordMeshCoalesced();
                } else {
                    if (existing != null) {
                        m.recordMeshEndToEnd((now - existing.firstScheduledNanos()) / 1_000_000.0,
                                PipelineMetrics.MeshOutcome.CANCELLED);
                    }
                    pendingStreaming.put(candidate, new PendingEntry(chunk, now, now));
                }
            }
            m.recordMeshQueueDepth(queuedExecutorJobs.get() + pendingStreaming.size());
        }

        drainReadyStreamingMeshes(world, workers);
    }

    /**
     * Promotes any deferred streaming mesh requests whose cardinal neighbors have finished
     * generating (or whose anti-starvation deadline elapsed), cancelling unloading or
     * out-of-range entries before they ever enter the executor.
     */
    public int drainReadyStreamingMeshes(ChunkManager world, ExecutorService workers) {
        if (workers == null || workers.isShutdown()) {
            return 0;
        }

        ChunkPos lastPlayerPos = (world != null && world.getStreamer() != null)
                ? world.getStreamer().getLastPlayerChunkPos()
                : null;
        int unloadDist = (world != null && world.getStreamer() != null)
                ? world.getStreamer().getUnloadDistance()
                : Integer.MAX_VALUE;
        long now = System.nanoTime();
        long waitLimit = this.coalesceWaitNanos;
        PipelineMetrics m = this.metrics;

        List<ReadyEntry> ready = new ArrayList<>();
        List<PendingEntry> cancelled = null;

        synchronized (coalesceLock) {
            if (pendingStreaming.isEmpty()) {
                return 0;
            }
            Iterator<Map.Entry<ChunkPos, PendingEntry>> it = pendingStreaming.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<ChunkPos, PendingEntry> mapEntry = it.next();
                ChunkPos p = mapEntry.getKey();
                PendingEntry entry = mapEntry.getValue();
                Chunk current = chunks.get(p);
                ChunkStatus status = chunkStatuses.get(p);

                boolean outOfRange = (lastPlayerPos != null && p.distanceChebyshev(lastPlayerPos) > unloadDist);
                if (current == null || current != entry.chunk() || status == null || status.isUnloading()
                        || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING || outOfRange) {
                    it.remove();
                    if (cancelled == null) cancelled = new ArrayList<>();
                    cancelled.add(entry);
                    continue;
                }
                if (status == ChunkStatus.MESHING) {
                    current.bumpMeshRevision();
                    current.requestRemesh();
                    m.recordMeshCoalesced();
                    it.remove();
                    continue;
                }

                boolean expired = (now - entry.enqueuedAtNanos()) >= waitLimit;
                boolean neighborsReady = !hasPendingCardinalNeighbors(p, world);
                if (neighborsReady || expired) {
                    int distSq = 0;
                    if (lastPlayerPos != null) {
                        int dx = p.x() - lastPlayerPos.x();
                        int dz = p.z() - lastPlayerPos.z();
                        distSq = dx * dx + dz * dz;
                    }
                    ready.add(new ReadyEntry(p, entry, expired, distSq));
                    it.remove();
                }
            }
        }

        if (cancelled != null) {
            for (PendingEntry entry : cancelled) {
                m.recordMeshEndToEnd((now - entry.firstScheduledNanos()) / 1_000_000.0,
                        PipelineMetrics.MeshOutcome.CANCELLED);
            }
        }

        if (ready.isEmpty()) {
            return 0;
        }

        // Anti-starvation first, then closest chunks to the player first for responsive exploration.
        ready.sort((a, b) -> {
            if (a.expired() != b.expired()) {
                return a.expired() ? -1 : 1;
            }
            return Integer.compare(a.distSq(), b.distSq());
        });

        int dispatched = 0;
        for (ReadyEntry re : ready) {
            if (submitMeshClaim(re.pos(), world, workers, re.entry().firstScheduledNanos(), true, false)) {
                dispatched++;
            }
        }
        return dispatched;
    }

    private boolean hasPendingCardinalNeighbors(ChunkPos pos, ChunkManager world) {
        int px = pos.x();
        int pz = pos.z();
        return isNeighborPendingGeneration(px - 1, pz, world)
                || isNeighborPendingGeneration(px + 1, pz, world)
                || isNeighborPendingGeneration(px, pz - 1, world)
                || isNeighborPendingGeneration(px, pz + 1, world);
    }

    private boolean isNeighborPendingGeneration(int nx, int nz, ChunkManager world) {
        if (world != null && !world.getWorldBounds().isValidChunk(nx, nz)) {
            return false;
        }
        ChunkStatus st = chunkStatuses.get(new ChunkPos(nx, nz));
        return st == ChunkStatus.QUEUED || st == ChunkStatus.GENERATING;
    }

    public void meshChunk(ChunkPos pos, ChunkManager world) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
        long scheduledNanos = takePendingOrNow(pos);
        metrics.recordMeshRequest();
        final Chunk[] targetChunk = {null};
        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING
                    || status == ChunkStatus.MESHING) {
                return status;
            }
            targetChunk[0] = chunk;
            return ChunkStatus.MESHING;
        });

        if (targetChunk[0] != null) {
            buildAndPublishMesh(pos, targetChunk[0], world, null, 0, scheduledNanos, false);
        }
    }

    /**
     * Synchronously rebuilds a single chunk's mesh using the same atomic MESHING claim
     * and revision-check retry loop as asynchronous rebuilds.
     * - If an async worker already owns MESHING, flags remesh so the worker republishes latest state.
     * - If concurrent edits exhaust MAX_SYNC_RETRIES, hands the MESHING slot off to the worker pool.
     * - Never resurrects unloading, queued, generating, or replaced chunk instances.
     */
    public void rebuildSingleMesh(ChunkPos pos, ChunkManager world) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
        long scheduledNanos = takePendingOrNow(pos);
        PipelineMetrics m = this.metrics;
        m.recordMeshRequest();
        final Chunk[] targetChunk = {null};
        final boolean[] delegatedToActiveWorker = {false};

        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                return status;
            }
            if (status == ChunkStatus.MESHING) {
                chunk.bumpMeshRevision();
                chunk.requestRemesh();
                m.recordMeshCoalesced();
                delegatedToActiveWorker[0] = true;
                return status;
            }
            targetChunk[0] = chunk;
            return ChunkStatus.MESHING;
        });

        if (delegatedToActiveWorker[0] || targetChunk[0] == null) {
            return;
        }

        boolean needsAsyncFallback = buildAndPublishMesh(pos, targetChunk[0], world, null, MAX_SYNC_RETRIES, scheduledNanos, false);
        if (needsAsyncFallback) {
            ExecutorService workers = (world != null) ? world.getWorkerExecutor() : null;
            if (workers != null && !workers.isShutdown()) {
                long submittedNanos = System.nanoTime();
                int depth = queuedExecutorJobs.incrementAndGet() + getPendingStreamingCount();
                m.recordMeshScheduled();
                m.recordMeshQueueDepth(depth);
                try {
                    workers.submit(() -> {
                        queuedExecutorJobs.decrementAndGet();
                        m.recordMeshQueueWait((System.nanoTime() - submittedNanos) / 1_000_000.0);
                        buildAndPublishMesh(pos, targetChunk[0], world, workers, 0, scheduledNanos, false);
                    });
                } catch (Exception e) {
                    queuedExecutorJobs.decrementAndGet();
                    restoreStatusOnAbort(pos, targetChunk[0]);
                    m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.FAILED);
                }
            } else {
                restoreStatusOnAbort(pos, targetChunk[0]);
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.CANCELLED);
            }
        }
    }

    public void rebuildNeighborIfLoaded(ChunkPos neighborPos, ChunkManager world, ExecutorService workers) {
        scheduleMeshRebuild(neighborPos, world, workers);
    }

    /**
     * Atomically schedules a revision-aware mesh rebuild for a loaded chunk.
     * Prevents overlapping MESHING tasks and ensures in-flight edits/neighbor changes
     * trigger a clean rebuild without publishing stale geometry.
     */
    public boolean scheduleMeshRebuild(ChunkPos pos, ChunkManager world, ExecutorService workers) {
        return submitMeshClaim(pos, world, workers, takePendingOrNow(pos), false, true);
    }

    private long takePendingOrNow(ChunkPos pos) {
        synchronized (coalesceLock) {
            PendingEntry removed = pendingStreaming.remove(pos);
            return (removed != null) ? removed.firstScheduledNanos() : System.nanoTime();
        }
    }

    private boolean submitMeshClaim(ChunkPos pos, ChunkManager world, ExecutorService workers,
                                    long scheduledNanos, boolean streaming, boolean countAsRequest) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return false;
        }
        if (workers == null || workers.isShutdown()) {
            return false;
        }

        PipelineMetrics m = this.metrics;
        if (countAsRequest) {
            m.recordMeshRequest();
        }

        final Chunk[] targetChunk = {null};
        final boolean[] shouldSubmit = {false};
        final boolean[] coalesced = {false};

        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                return status;
            }
            if (streaming && isStreamingOutOfRange(p, world)) {
                return status;
            }
            chunk.bumpMeshRevision();
            if (status == ChunkStatus.MESHING) {
                chunk.requestRemesh();
                coalesced[0] = true;
                return status;
            }
            targetChunk[0] = chunk;
            shouldSubmit[0] = true;
            return ChunkStatus.MESHING;
        });

        if (coalesced[0]) {
            m.recordMeshCoalesced();
        }
        if (!shouldSubmit[0]) {
            if (streaming && !coalesced[0]) {
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0,
                        PipelineMetrics.MeshOutcome.CANCELLED);
            }
            return false;
        }

        long submittedNanos = System.nanoTime();
        int depth = queuedExecutorJobs.incrementAndGet() + getPendingStreamingCount();
        m.recordMeshScheduled();
        m.recordMeshQueueDepth(depth);

        try {
            workers.submit(() -> {
                queuedExecutorJobs.decrementAndGet();
                m.recordMeshQueueWait((System.nanoTime() - submittedNanos) / 1_000_000.0);
                buildAndPublishMesh(pos, targetChunk[0], world, workers, 0, scheduledNanos, streaming);
            });
            return true;
        } catch (Exception e) {
            queuedExecutorJobs.decrementAndGet();
            restoreStatusOnAbort(pos, targetChunk[0]);
            m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.FAILED);
            return false;
        }
    }

    private static boolean isStreamingOutOfRange(ChunkPos pos, ChunkManager world) {
        if (world == null || world.getStreamer() == null) return false;
        ChunkPos lastPos = world.getStreamer().getLastPlayerChunkPos();
        return lastPos != null && pos.distanceChebyshev(lastPos) > world.getStreamer().getUnloadDistance();
    }

    /**
     * Builds and publishes a chunk mesh only if the owning chunk instance, status, and
     * revision still match. Returns true if maxAttempts (> 0) was exhausted and the caller
     * should hand the MESHING slot off to an async worker (preserving {@code scheduledNanos}).
     */
    private boolean buildAndPublishMesh(ChunkPos pos, Chunk chunk, ChunkManager world,
                                        ExecutorService workers, int maxAttempts, long scheduledNanos,
                                        boolean streaming) {
        int attempts = 0;
        PipelineMetrics m = this.metrics;
        while (true) {
            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                restoreStatusOnAbort(pos, chunk);
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.CANCELLED);
                return false;
            }
            // Early lifecycle gate BEFORE allocating ChunkNeighborhood or running buildMesh():
            // cancels jobs whose chunk was replaced, marked UNLOAD_QUEUED, or moved past unloadDistance.
            if (chunks.get(pos) != chunk || chunkStatuses.get(pos) != ChunkStatus.MESHING
                    || (streaming && isStreamingOutOfRange(pos, world))) {
                restoreStatusOnAbort(pos, chunk);
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.CANCELLED);
                return false;
            }

            chunk.consumeRemeshRequest();
            long capturedRev = chunk.getMeshRevision();
            attempts++;

            long t0 = System.nanoTime();
            ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(chunk, world);
            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
            m.recordMeshBuildAttempt(elapsedMs);

            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                m.recordMeshStaleDiscard();
                restoreStatusOnAbort(pos, chunk);
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.CANCELLED);
                return false;
            }

            final boolean[] retry = {false};
            final boolean[] handoff = {false};
            final boolean[] published = {false};
            final boolean[] discarded = {false};
            final int currentAttempt = attempts;
            chunkStatuses.compute(pos, (p, status) -> {
                if (chunks.get(p) != chunk || status != ChunkStatus.MESHING) {
                    discarded[0] = true;
                    return status;
                }
                if (chunk.getMeshRevision() != capturedRev || chunk.isRemeshRequested()) {
                    discarded[0] = true;
                    if (maxAttempts > 0 && currentAttempt >= maxAttempts) {
                        handoff[0] = true;
                        return ChunkStatus.MESHING;
                    }
                    retry[0] = true;
                    return ChunkStatus.MESHING;
                }
                meshes.put(p, mesh);
                uploadQueue.queueUpload(p, mesh.getTotalBytes());
                published[0] = true;
                return ChunkStatus.MESHED;
            });

            if (published[0]) {
                m.recordMeshPublished(elapsedMs, mesh.getTotalBytes());
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.PUBLISHED);
                return false;
            }
            if (discarded[0]) {
                m.recordMeshStaleDiscard();
            }

            if (handoff[0]) {
                // Keep original scheduledNanos so end-to-end records once at the async terminal outcome
                m.recordMeshSyncToAsyncHandoff();
                return true;
            }
            if (retry[0]) {
                m.recordMeshRetry();
            } else {
                // Terminal stale discard (chunk replaced or status no longer MESHING)
                m.recordMeshEndToEnd((System.nanoTime() - scheduledNanos) / 1_000_000.0, PipelineMetrics.MeshOutcome.STALE_DISCARDED);
                return false;
            }
        }
    }

    private void restoreStatusOnAbort(ChunkPos pos, Chunk chunk) {
        chunkStatuses.compute(pos, (p, status) -> {
            if (chunks.get(p) != chunk || status != ChunkStatus.MESHING) {
                return status;
            }
            return meshes.containsKey(p) ? ChunkStatus.MESHED : ChunkStatus.GENERATED;
        });
    }
}
