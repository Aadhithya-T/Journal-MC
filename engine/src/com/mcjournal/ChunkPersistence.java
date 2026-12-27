package com.mcjournal;

import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/**
 * Handles chunk disk persistence via {@link RegionManager} (.jmc) with:
 * <ul>
 *   <li>Unified version-ordered save lifecycle ({@code beginSave}/{@code completeSave}) across both
 *       asynchronous and synchronous save paths.</li>
 *   <li>Immediate rollback of in-flight state when the persistence executor rejects a submission.</li>
 *   <li>Consistent failure propagation: async futures complete exceptionally with
 *       {@link ChunkSaveException} or {@link BatchPersistenceException}, and synchronous calls
 *       throw {@link PersistenceException}.</li>
 *   <li>Controlled shutdown via {@link #shutdownAndFlush(Collection, long, TimeUnit)} that stops
 *       accepting new saves, captures remaining dirty chunks, drains accepted tasks, verifies
 *       acknowledgements, syncs region files, and closes storage without silently abandoning writes.</li>
 * </ul>
 */
public class ChunkPersistence {
    public static final long DEFAULT_SYNC_TIMEOUT_SECONDS = 30L;
    public static final long DEFAULT_SHUTDOWN_TIMEOUT_SECONDS = 60L;

    /**
     * Base unchecked exception for persistence failures that must never be silently swallowed.
     */
    public static class PersistenceException extends RuntimeException {
        public PersistenceException(String message) {
            super(message);
        }

        public PersistenceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Describes a single failed or unacknowledged chunk save attempt.
     */
    public record FailedChunkSave(int cx, int cz, long version, Throwable cause) {
        @Override
        public String toString() {
            String reason = (cause != null && cause.getMessage() != null)
                    ? cause.getClass().getSimpleName() + ": " + cause.getMessage()
                    : (cause != null ? cause.getClass().getSimpleName() : "unknown failure");
            return "(" + cx + ", " + cz + ") v" + version + " [" + reason + "]";
        }
    }

    /**
     * Exception completing a single-chunk save future or synchronous {@link #saveToDisk(Chunk)}.
     */
    public static class ChunkSaveException extends PersistenceException {
        private final FailedChunkSave failure;

        public ChunkSaveException(int cx, int cz, long version, Throwable cause) {
            super("Failed to persist chunk (" + cx + ", " + cz + ") version " + version
                    + (cause != null && cause.getMessage() != null ? ": " + cause.getMessage() : ""), cause);
            this.failure = new FailedChunkSave(cx, cz, version, cause);
        }

        public FailedChunkSave getFailure() {
            return failure;
        }
    }

    /**
     * Exception completing a batch save future or synchronous {@link #saveAllDirty(Collection)}
     * when one or more chunks fail to persist.
     */
    public static class BatchPersistenceException extends PersistenceException {
        private final List<FailedChunkSave> failures;

        public BatchPersistenceException(List<FailedChunkSave> failures) {
            super(buildMessage(failures), (failures != null && !failures.isEmpty()) ? failures.get(0).cause() : null);
            this.failures = (failures != null) ? List.copyOf(failures) : List.of();
        }

        public List<FailedChunkSave> getFailures() {
            return failures;
        }

        private static String buildMessage(List<FailedChunkSave> failures) {
            if (failures == null || failures.isEmpty()) {
                return "Batch chunk persistence failed";
            }
            StringBuilder sb = new StringBuilder("Failed to persist ")
                    .append(failures.size())
                    .append(" chunk(s): ");
            int limit = Math.min(5, failures.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) sb.append(", ");
                sb.append(failures.get(i));
            }
            if (failures.size() > limit) {
                sb.append(", ... (").append(failures.size() - limit).append(" more)");
            }
            return sb.toString();
        }
    }

    /**
     * Structured outcome returned by controlled shutdown.
     */
    public record ShutdownReport(
            boolean clean,
            boolean timedOut,
            boolean interrupted,
            int drainedTaskCount,
            List<FailedChunkSave> failedChunks,
            List<FailedChunkSave> unacknowledgedChunks,
            List<ChunkPos> stillDirtyChunks,
            List<String> storageErrors
    ) {
        public ShutdownReport {
            failedChunks = (failedChunks != null) ? List.copyOf(failedChunks) : List.of();
            unacknowledgedChunks = (unacknowledgedChunks != null) ? List.copyOf(unacknowledgedChunks) : List.of();
            stillDirtyChunks = (stillDirtyChunks != null) ? List.copyOf(stillDirtyChunks) : List.of();
            storageErrors = (storageErrors != null) ? List.copyOf(storageErrors) : List.of();
        }

        public String summary() {
            if (clean) {
                return "Clean shutdown (drained " + drainedTaskCount + " chunk save(s))";
            }
            StringBuilder sb = new StringBuilder("UNCLEAN shutdown:");
            if (timedOut) sb.append(" [TIMED_OUT]");
            if (interrupted) sb.append(" [INTERRUPTED]");
            if (!failedChunks.isEmpty()) {
                sb.append(" failedChunks=").append(failedChunks);
            }
            if (!unacknowledgedChunks.isEmpty()) {
                sb.append(" unacknowledgedChunks=").append(unacknowledgedChunks);
            }
            if (!stillDirtyChunks.isEmpty()) {
                sb.append(" stillDirtyChunks=").append(stillDirtyChunks);
            }
            if (!storageErrors.isEmpty()) {
                sb.append(" storageErrors=").append(storageErrors);
            }
            return sb.toString();
        }
    }

    private static final class InFlightKey {
        final Chunk chunk;
        final long version;

        InFlightKey(Chunk chunk, long version) {
            this.chunk = chunk;
            this.version = version;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof InFlightKey other)) return false;
            return this.chunk == other.chunk && this.version == other.version;
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(chunk) + Long.hashCode(version);
        }
    }

    private record PendingSnapshot(Chunk original, Chunk.VoxelSnapshot snapshot, InFlightKey key,
                                   CompletableFuture<Void> chunkFuture) {}

    private final WorldBounds bounds;
    private final RegionManager regionManager;
    private final ExecutorService saveExecutor;
    private final Object lifecycleLock = new Object();
    private final Map<InFlightKey, CompletableFuture<Void>> inFlightSaves = new LinkedHashMap<>();
    private final Set<Thread> activeWorkerThreads = ConcurrentHashMap.newKeySet();
    private final List<FailedChunkSave> shutdownFailures = Collections.synchronizedList(new ArrayList<>());

    private volatile boolean acceptingSaves = true;
    private volatile boolean closed = false;
    private volatile ShutdownReport lastShutdownReport = null;
    private volatile PipelineMetrics metrics = PipelineMetrics.NOOP;

    public ChunkPersistence(File worldDir) {
        this(worldDir, WorldBounds.UNBOUNDED);
    }

    public ChunkPersistence(File worldDir, WorldBounds bounds) {
        this(worldDir, bounds, createDefaultExecutor());
    }

    /**
     * Creates a ChunkPersistence instance using a caller-supplied executor (primarily for
     * deterministic rejection, ordering, and shutdown testing).
     */
    public ChunkPersistence(File worldDir, WorldBounds bounds, ExecutorService saveExecutor) {
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.regionManager = (worldDir != null) ? new RegionManager(worldDir, this.bounds) : null;
        this.saveExecutor = (saveExecutor != null) ? saveExecutor : createDefaultExecutor();
    }

    private static ExecutorService createDefaultExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ChunkPersistence-Worker");
            t.setDaemon(true);
            return t;
        });
    }

    public void setMetrics(PipelineMetrics metrics) {
        this.metrics = (metrics != null) ? metrics : PipelineMetrics.NOOP;
    }

    public PipelineMetrics getMetrics() {
        return metrics;
    }

    public WorldBounds getWorldBounds() {
        return bounds;
    }

    public boolean isAcceptingSaves() {
        return acceptingSaves;
    }

    public boolean isClosed() {
        return closed;
    }

    public ShutdownReport getLastShutdownReport() {
        return lastShutdownReport;
    }

    public int getInFlightSaveCount() {
        synchronized (lifecycleLock) {
            return inFlightSaves.size();
        }
    }

    public Chunk loadFromDisk(int cx, int cz) {
        if (regionManager == null) return null;
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(cx, cz)) {
            return null;
        }
        return regionManager.loadChunk(cx, cz);
    }

    private void ensureNotPersistenceWorkerThread(String operation) {
        if (activeWorkerThreads.contains(Thread.currentThread())) {
            throw new IllegalStateException("Cannot call blocking " + operation
                    + "() from ChunkPersistence worker thread (would deadlock)");
        }
    }

    /**
     * Synchronously persists the chunk using the exact same versioned {@code beginSave}/{@code completeSave}
     * lifecycle and FIFO executor ordering as {@link #saveToDiskAsync(Chunk)}.
     *
     * @throws IllegalStateException if invoked from this persistence instance's worker thread (deadlock guard).
     * @throws PersistenceException if the chunk is invalid, persistence is rejecting/closed,
     *                              the write fails, the wait times out, or the caller is interrupted.
     */
    public void saveToDisk(Chunk chunk) {
        if (chunk == null || regionManager == null) return;
        ensureNotPersistenceWorkerThread("saveToDisk");
        CompletableFuture<Void> future = saveToDiskAsync(chunk);
        awaitFutureOrThrow(future, DEFAULT_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS,
                "Synchronous save failed for chunk (" + chunk.getCx() + ", " + chunk.getCz() + ")");
    }

    /**
     * Queues a single chunk save onto the persistence executor in FIFO snapshot order.
     *
     * <p>Contract:
     * <ul>
     *   <li>Completes normally only when that snapshot version is durably committed (or already
     *       superseded by a newer persisted version).</li>
     *   <li>Completes exceptionally with {@link ChunkSaveException} (I/O or bounds failure) or
     *       {@link RejectedExecutionException} (if closed/rejected) while immediately rolling back
     *       in-flight tracking so subsequent retries can proceed.</li>
     *   <li>If the exact same {@code (chunk, version)} is already in-flight, returns the existing
     *       in-flight future instead of prematurely returning a completed future.</li>
     * </ul>
     */
    public CompletableFuture<Void> saveToDiskAsync(Chunk chunk) {
        if (regionManager == null || chunk == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
            ChunkSaveException ex = new ChunkSaveException(
                    chunk.getCx(), chunk.getCz(), chunk.getDataVersion(),
                    new IllegalArgumentException("Refusing to persist out-of-bounds chunk"));
            System.err.println("[ChunkPersistence] " + ex.getMessage());
            return CompletableFuture.failedFuture(ex);
        }

        // Retry loop only executes again if an in-flight duplicate failed & rolled back between
        // beginSave() returning false and the inFlightSaves lookup.
        for (int attempt = 0; attempt < 2; attempt++) {
            Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
            InFlightKey key = new InFlightKey(chunk, snapshot.version());
            PendingSnapshot entry;

            synchronized (lifecycleLock) {
                if (snapshot.version() <= chunk.getPersistedVersion()) {
                    return CompletableFuture.completedFuture(null);
                }

                if (!acceptingSaves) {
                    PipelineMetrics m = this.metrics;
                    m.recordSaveBatchRejected(1);
                    return CompletableFuture.failedFuture(
                            new RejectedExecutionException("ChunkPersistence is shutting down; refusing save for ("
                                    + chunk.getCx() + ", " + chunk.getCz() + ") v" + snapshot.version()));
                }

                if (!chunk.beginSave(snapshot.version())) {
                    CompletableFuture<Void> existing = inFlightSaves.get(key);
                    if (existing != null) {
                        return existing;
                    }
                    if (snapshot.version() <= chunk.getPersistedVersion()) {
                        return CompletableFuture.completedFuture(null);
                    }
                    continue;
                }

                CompletableFuture<Void> completion = new CompletableFuture<>();
                entry = new PendingSnapshot(chunk, snapshot, key, completion);
                inFlightSaves.put(key, completion);

                return submitSingleLocked(entry);
            }
        }

        return CompletableFuture.failedFuture(
                new ChunkSaveException(chunk.getCx(), chunk.getCz(), chunk.getDataVersion(),
                        new IllegalStateException("Concurrent save state changed unexpectedly")));
    }

    /**
     * Caller must hold {@link #lifecycleLock}.
     */
    private CompletableFuture<Void> submitSingleLocked(PendingSnapshot entry) {
        PipelineMetrics m = this.metrics;
        long packedPending = m.recordSaveBatchEnqueuing(1);
        try {
            saveExecutor.execute(() -> executeBatch(List.of(entry), null, m));
            m.recordSaveBatchAccepted(1, packedPending);
            return entry.chunkFuture();
        } catch (RejectedExecutionException e) {
            rollbackSubmittedBatchLocked(List.of(entry), e);
            m.recordSaveBatchRejected(1);
            return entry.chunkFuture();
        } catch (RuntimeException e) {
            rollbackSubmittedBatchLocked(List.of(entry), e);
            m.recordSaveBatchRejected(1);
            return entry.chunkFuture();
        } catch (Error err) {
            rollbackSubmittedBatchLocked(List.of(entry), err);
            m.recordSaveBatchRejected(1);
            throw err;
        }
    }

    /**
     * Blocks until all previously queued saves on saveExecutor have completed.
     * Throws {@link IllegalStateException} if invoked from this persistence worker thread,
     * or {@link PersistenceException} if flushing fails, times out, or is interrupted.
     */
    public void flushPendingSaves() {
        ensureNotPersistenceWorkerThread("flushPendingSaves");
        List<CompletableFuture<Void>> pending;
        synchronized (lifecycleLock) {
            if (!acceptingSaves && saveExecutor.isShutdown()) {
                return;
            }
            pending = new ArrayList<>(inFlightSaves.values());
        }
        if (pending.isEmpty()) {
            try {
                saveExecutor.submit(() -> {}).get(DEFAULT_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PersistenceException("Flush interrupted", e);
            } catch (ExecutionException | TimeoutException | RejectedExecutionException e) {
                throw new PersistenceException("Flush failed: " + e.getMessage(), e);
            }
            return;
        }
        awaitFutureOrThrow(CompletableFuture.allOf(pending.toArray(new CompletableFuture[0])),
                DEFAULT_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS, "Flush of pending saves failed");
    }

    /**
     * Synchronous dirty chunk save. Uses the exact same versioned lifecycle and failure contract
     * as {@link #saveAllDirtyAsync(Collection)}.
     *
     * @throws IllegalStateException if invoked from this persistence worker thread (deadlock guard).
     * @throws PersistenceException if any chunk fails to save, the executor rejects the batch,
     *                              the wait times out, or the calling thread is interrupted.
     */
    public void saveAllDirty(Collection<Chunk> chunks) {
        if (regionManager == null || chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureNotPersistenceWorkerThread("saveAllDirty");
        awaitFutureOrThrow(saveAllDirtyAsync(chunks), DEFAULT_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS,
                "Synchronous dirty-chunk save failed");
    }

    /**
     * Asynchronous dirty chunk saving (P9.4) with unified failure propagation and rollback.
     *
     * <p>Contract:
     * <ul>
     *   <li>Completes normally only if every snapshotted chunk in this batch committed durably.</li>
     *   <li>Completes exceptionally with {@link BatchPersistenceException} listing every failed
     *       chunk when one or more writes fail.</li>
     *   <li>Rolls back all in-flight {@code beginSave} registrations immediately and completes
     *       exceptionally with {@link RejectedExecutionException} if the executor rejects submission
     *       or persistence is shutting down.</li>
     * </ul>
     */
    public CompletableFuture<Void> saveAllDirtyAsync(Collection<Chunk> chunks) {
        if (regionManager == null || chunks == null || chunks.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }

        // 1. Snapshot dirty chunks synchronously on the caller thread
        List<PendingSnapshot> pendingSnapshots = new ArrayList<>();
        synchronized (lifecycleLock) {
            for (Chunk chunk : chunks) {
                if (chunk == null || !chunk.hasUnsnapshottedChanges()) {
                    continue;
                }
                if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
                    continue; // Skip out-of-world chunks
                }
                Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
                InFlightKey key = new InFlightKey(chunk, snapshot.version());
                if (!acceptingSaves) {
                    PipelineMetrics m = this.metrics;
                    m.recordSaveBatchRejected(1);
                    return CompletableFuture.failedFuture(
                            new RejectedExecutionException("ChunkPersistence is shutting down; refusing dirty save batch"));
                }
                if (chunk.beginSave(snapshot.version())) {
                    CompletableFuture<Void> chunkFuture = new CompletableFuture<>();
                    inFlightSaves.put(key, chunkFuture);
                    pendingSnapshots.add(new PendingSnapshot(chunk, snapshot, key, chunkFuture));
                }
            }

            if (pendingSnapshots.isEmpty()) {
                return CompletableFuture.completedFuture(null);
            }

            return submitBatchLocked(pendingSnapshots);
        }
    }

    /**
     * Caller must hold {@link #lifecycleLock}.
     */
    private CompletableFuture<Void> submitBatchLocked(List<PendingSnapshot> snapshots) {
        PipelineMetrics m = this.metrics;
        int batchSize = snapshots.size();
        CompletableFuture<Void> batchFuture = new CompletableFuture<>();
        long packedPending = m.recordSaveBatchEnqueuing(batchSize);
        try {
            saveExecutor.execute(() -> executeBatch(snapshots, batchFuture, m));
            m.recordSaveBatchAccepted(batchSize, packedPending);
            return batchFuture;
        } catch (RejectedExecutionException e) {
            rollbackSubmittedBatchLocked(snapshots, e);
            m.recordSaveBatchRejected(batchSize);
            batchFuture.completeExceptionally(e);
            return batchFuture;
        } catch (RuntimeException e) {
            rollbackSubmittedBatchLocked(snapshots, e);
            m.recordSaveBatchRejected(batchSize);
            batchFuture.completeExceptionally(e);
            return batchFuture;
        } catch (Error err) {
            rollbackSubmittedBatchLocked(snapshots, err);
            m.recordSaveBatchRejected(batchSize);
            batchFuture.completeExceptionally(err);
            throw err;
        }
    }

    private void rollbackSubmittedBatchLocked(List<PendingSnapshot> snapshots, Throwable cause) {
        for (PendingSnapshot entry : snapshots) {
            inFlightSaves.remove(entry.key());
            entry.original().completeSave(entry.snapshot().version(), false);
            entry.chunkFuture().completeExceptionally(cause);
            if (!acceptingSaves) {
                shutdownFailures.add(new FailedChunkSave(
                        entry.snapshot().cx(), entry.snapshot().cz(), entry.snapshot().version(), cause));
            }
        }
    }

    private void executeBatch(List<PendingSnapshot> snapshots,
                              CompletableFuture<Void> batchFuture,
                              PipelineMetrics m) {
        Thread workerThread = Thread.currentThread();
        activeWorkerThreads.add(workerThread);
        m.recordSaveBatchStarted();
        List<FailedChunkSave> failures = new ArrayList<>();
        Error fatalError = null;
        try {
            for (int i = 0; i < snapshots.size(); i++) {
                PendingSnapshot entry = snapshots.get(i);
                Chunk.VoxelSnapshot snap = entry.snapshot();
                long t0 = System.nanoTime();
                long logicalBytes = -1L;
                boolean saved = false;
                Exception failure = null;
                Error chunkFatal = null;
                try {
                    logicalBytes = regionManager.saveSnapshotWithPayloadBytesOrThrow(snap);
                    saved = true;
                } catch (IOException | RuntimeException e) {
                    failure = e;
                } catch (Error err) {
                    chunkFatal = err;
                } finally {
                    double ms = (System.nanoTime() - t0) / 1_000_000.0;
                    entry.original().completeSave(snap.version(), saved);
                    synchronized (lifecycleLock) {
                        inFlightSaves.remove(entry.key());
                    }
                    m.recordChunkSaveFinished(ms, Math.max(0L, logicalBytes), saved);
                }

                if (chunkFatal != null) {
                    fatalError = chunkFatal;
                    if (!acceptingSaves) {
                        shutdownFailures.add(new FailedChunkSave(snap.cx(), snap.cz(), snap.version(), chunkFatal));
                    }
                    entry.chunkFuture().completeExceptionally(chunkFatal);
                    // Roll back any unexecuted remaining entries in this batch before rethrowing Error
                    for (int j = i + 1; j < snapshots.size(); j++) {
                        PendingSnapshot remaining = snapshots.get(j);
                        Chunk.VoxelSnapshot remSnap = remaining.snapshot();
                        remaining.original().completeSave(remSnap.version(), false);
                        synchronized (lifecycleLock) {
                            inFlightSaves.remove(remaining.key());
                        }
                        if (!acceptingSaves) {
                            shutdownFailures.add(new FailedChunkSave(remSnap.cx(), remSnap.cz(), remSnap.version(), chunkFatal));
                        }
                        remaining.chunkFuture().completeExceptionally(chunkFatal);
                    }
                    throw chunkFatal;
                }

                if (saved) {
                    entry.chunkFuture().complete(null);
                } else {
                    ChunkSaveException ex = new ChunkSaveException(snap.cx(), snap.cz(), snap.version(), failure);
                    failures.add(ex.getFailure());
                    if (!acceptingSaves) {
                        shutdownFailures.add(ex.getFailure());
                    }
                    entry.chunkFuture().completeExceptionally(ex);
                }
            }
        } finally {
            m.recordSaveBatchFinished();
            activeWorkerThreads.remove(workerThread);
            if (fatalError != null && batchFuture != null) {
                batchFuture.completeExceptionally(fatalError);
            }
        }

        if (batchFuture != null) {
            if (failures.isEmpty()) {
                batchFuture.complete(null);
            } else {
                batchFuture.completeExceptionally(new BatchPersistenceException(failures));
            }
        }
    }

    public RegionManager getRegionManager() {
        return regionManager;
    }

    /**
     * Performs a controlled shutdown:
     * <ol>
     *   <li>Stop accepting new external saves.</li>
     *   <li>Capture any remaining dirty chunks from {@code remainingChunks}.</li>
     *   <li>Submit all required saves to the executor.</li>
     *   <li>Drain all accepted tasks (without prematurely calling {@code shutdownNow()}).</li>
     *   <li>Verify save acknowledgements and collect any failed/unacknowledged/still-dirty chunks.</li>
     *   <li>Flush ({@code syncAll}) all open region files.</li>
     *   <li>Close storage.</li>
     * </ol>
     */
    public ShutdownReport shutdownAndFlush(Collection<Chunk> remainingChunks) {
        return shutdownAndFlush(remainingChunks, DEFAULT_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    public ShutdownReport shutdownAndFlush(Collection<Chunk> remainingChunks, long timeout, TimeUnit unit) {
        Map<InFlightKey, CompletableFuture<Void>> trackedFutures;
        int capturedCount = 0;

        synchronized (lifecycleLock) {
            if (closed && lastShutdownReport != null) {
                return lastShutdownReport;
            }
            // 1. Stop accepting new external saves
            acceptingSaves = false;

            // 2. Capture remaining dirty chunks & 3. submit all required saves before executor shutdown
            if (regionManager != null && remainingChunks != null && !remainingChunks.isEmpty()) {
                List<PendingSnapshot> finalBatch = new ArrayList<>();
                for (Chunk chunk : remainingChunks) {
                    if (chunk == null || !chunk.hasUnsnapshottedChanges()) {
                        continue;
                    }
                    if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
                        continue;
                    }
                    Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
                    InFlightKey key = new InFlightKey(chunk, snapshot.version());
                    if (chunk.beginSave(snapshot.version())) {
                        CompletableFuture<Void> chunkFuture = new CompletableFuture<>();
                        inFlightSaves.put(key, chunkFuture);
                        finalBatch.add(new PendingSnapshot(chunk, snapshot, key, chunkFuture));
                    }
                }
                if (!finalBatch.isEmpty()) {
                    capturedCount = finalBatch.size();
                    submitBatchLocked(finalBatch);
                }
            }

            // Snapshot every in-flight save so we can verify every acknowledgement
            trackedFutures = new LinkedHashMap<>(inFlightSaves);

            // Stop executor from accepting further tasks while draining already-accepted ones
            saveExecutor.shutdown();
        }

        // 4. Drain accepted tasks
        boolean timedOut = false;
        boolean interrupted = false;
        long waitTimeout = Math.max(0L, timeout);
        TimeUnit waitUnit = (unit != null) ? unit : TimeUnit.SECONDS;

        try {
            if (!saveExecutor.awaitTermination(waitTimeout, waitUnit)) {
                timedOut = true;
                System.err.println("[ChunkPersistence] ERROR: Shutdown drain timed out after "
                        + waitTimeout + " " + waitUnit + "; world did not shut down cleanly!");
                saveExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            interrupted = true;
            Thread.currentThread().interrupt();
            System.err.println("[ChunkPersistence] ERROR: Shutdown drain interrupted; world did not shut down cleanly!");
            saveExecutor.shutdownNow();
        }

        // 5. Verify save acknowledgements
        List<FailedChunkSave> failedChunks = new ArrayList<>();
        List<FailedChunkSave> unacknowledgedChunks = new ArrayList<>();
        Set<String> seenFailures = new HashSet<>();

        for (Map.Entry<InFlightKey, CompletableFuture<Void>> entry : trackedFutures.entrySet()) {
            InFlightKey key = entry.getKey();
            CompletableFuture<Void> future = entry.getValue();
            if (!future.isDone()) {
                unacknowledgedChunks.add(new FailedChunkSave(
                        key.chunk.getCx(), key.chunk.getCz(), key.version,
                        new IllegalStateException(timedOut ? "Shutdown drain timed out before save completed"
                                : "Shutdown interrupted before save completed")));
                continue;
            }
            if (future.isCompletedExceptionally()) {
                Throwable cause = extractFutureCause(future);
                FailedChunkSave fcs = (cause instanceof ChunkSaveException cse)
                        ? cse.getFailure()
                        : new FailedChunkSave(key.chunk.getCx(), key.chunk.getCz(), key.version, cause);
                if (seenFailures.add(fcs.cx() + ":" + fcs.cz() + ":" + fcs.version())) {
                    failedChunks.add(fcs);
                }
            }
        }

        // Include any failure recorded directly during shutdown submission/rollback
        synchronized (shutdownFailures) {
            for (FailedChunkSave fcs : shutdownFailures) {
                if (seenFailures.add(fcs.cx() + ":" + fcs.cz() + ":" + fcs.version())) {
                    failedChunks.add(fcs);
                }
            }
        }

        // Also check any chunk still marked dirty (only when disk storage is attached)
        List<ChunkPos> stillDirtyChunks = new ArrayList<>();
        if (regionManager != null && remainingChunks != null) {
            for (Chunk chunk : remainingChunks) {
                if (chunk == null) continue;
                if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
                    continue;
                }
                if (chunk.isDirty()) {
                    stillDirtyChunks.add(chunk.getPos());
                }
            }
        }

        // 6. Flush region files & 7. Close storage
        List<String> storageErrors = new ArrayList<>();
        if (regionManager != null) {
            try {
                regionManager.syncAll();
            } catch (IOException e) {
                storageErrors.add("sync failed: " + e.getMessage());
            }
            try {
                regionManager.close();
            } catch (IOException e) {
                storageErrors.add("close failed: " + e.getMessage());
            }
        }

        boolean clean = !timedOut
                && !interrupted
                && failedChunks.isEmpty()
                && unacknowledgedChunks.isEmpty()
                && stillDirtyChunks.isEmpty()
                && storageErrors.isEmpty();

        ShutdownReport report = new ShutdownReport(
                clean,
                timedOut,
                interrupted,
                Math.max(capturedCount, trackedFutures.size()),
                failedChunks,
                unacknowledgedChunks,
                stillDirtyChunks,
                storageErrors
        );

        synchronized (lifecycleLock) {
            closed = true;
            lastShutdownReport = report;
        }

        if (!clean) {
            System.err.println("[ChunkPersistence] ERROR: " + report.summary());
        }

        return report;
    }

    public void close() {
        shutdownAndFlush(Collections.emptyList());
    }

    private static void awaitFutureOrThrow(CompletableFuture<Void> future, long timeout, TimeUnit unit, String context) {
        try {
            future.get(timeout, unit);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof PersistenceException pe) {
                throw pe;
            }
            if (cause instanceof RejectedExecutionException ree) {
                throw new PersistenceException(context + ": executor rejected save", ree);
            }
            throw new PersistenceException(context + (cause != null && cause.getMessage() != null ? ": " + cause.getMessage() : ""), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PersistenceException(context + ": interrupted", e);
        } catch (TimeoutException e) {
            throw new PersistenceException(context + ": timed out after " + timeout + " " + unit, e);
        }
    }

    private static Throwable extractFutureCause(CompletableFuture<?> future) {
        try {
            future.join();
            return null;
        } catch (CompletionException | CancellationException e) {
            return (e.getCause() != null) ? e.getCause() : e;
        }
    }
}
