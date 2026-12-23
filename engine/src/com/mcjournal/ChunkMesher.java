package com.mcjournal;

import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;

/**
 * Handles chunk voxel mesh generation and neighbor mesh rebuilds.
 * Enforces world bounds so invalid out-of-world chunk meshes are never requested or built.
 */
public class ChunkMesher {
    private static final int MAX_SYNC_RETRIES = 8;

    private final ConcurrentMap<ChunkPos, Chunk> chunks;
    private final ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes;
    private final ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses;
    private final ChunkUploadQueue uploadQueue;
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

    public void meshChunk(ChunkPos pos, ChunkManager world) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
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
            buildAndPublishMesh(pos, targetChunk[0], world, null, 0);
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
                delegatedToActiveWorker[0] = true;
                return status;
            }
            targetChunk[0] = chunk;
            return ChunkStatus.MESHING;
        });

        if (delegatedToActiveWorker[0] || targetChunk[0] == null) {
            return;
        }

        boolean needsAsyncFallback = buildAndPublishMesh(pos, targetChunk[0], world, null, MAX_SYNC_RETRIES);
        if (needsAsyncFallback) {
            ExecutorService workers = (world != null) ? world.getWorkerExecutorForTest() : null;
            if (workers != null && !workers.isShutdown()) {
                try {
                    workers.submit(() -> buildAndPublishMesh(pos, targetChunk[0], world, workers, 0));
                } catch (Exception e) {
                    restoreStatusOnAbort(pos, targetChunk[0]);
                }
            } else {
                restoreStatusOnAbort(pos, targetChunk[0]);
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
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return false;
        }
        if (workers == null || workers.isShutdown()) {
            return false;
        }

        final Chunk[] targetChunk = {null};
        final boolean[] shouldSubmit = {false};

        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                return status;
            }
            chunk.bumpMeshRevision();
            if (status == ChunkStatus.MESHING) {
                chunk.requestRemesh();
                return status;
            }
            targetChunk[0] = chunk;
            shouldSubmit[0] = true;
            return ChunkStatus.MESHING;
        });

        if (!shouldSubmit[0]) {
            return false;
        }

        try {
            workers.submit(() -> buildAndPublishMesh(pos, targetChunk[0], world, workers, 0));
            return true;
        } catch (Exception e) {
            restoreStatusOnAbort(pos, targetChunk[0]);
            return false;
        }
    }

    /**
     * Builds and publishes a chunk mesh only if the owning chunk instance, status, and
     * revision still match. Returns true if maxAttempts (> 0) was exhausted and the caller
     * should hand the MESHING slot off to an async worker.
     */
    private boolean buildAndPublishMesh(ChunkPos pos, Chunk chunk, ChunkManager world,
                                        ExecutorService workers, int maxAttempts) {
        int attempts = 0;
        PipelineMetrics m = this.metrics;
        while (true) {
            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                restoreStatusOnAbort(pos, chunk);
                return false;
            }
            if (chunks.get(pos) != chunk) {
                return false;
            }

            chunk.consumeRemeshRequest();
            long capturedRev = chunk.getMeshRevision();
            attempts++;

            long t0 = System.nanoTime();
            ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(chunk, world);
            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
            m.recordMeshGenTime(elapsedMs);

            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                m.recordMeshStaleDiscard();
                restoreStatusOnAbort(pos, chunk);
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
            } else if (discarded[0]) {
                m.recordMeshStaleDiscard();
            }

            if (handoff[0]) {
                m.recordMeshSyncToAsyncHandoff();
                return true;
            }
            if (retry[0]) {
                m.recordMeshRetry();
            } else {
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
