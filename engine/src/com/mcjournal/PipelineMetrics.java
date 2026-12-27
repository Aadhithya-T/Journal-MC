package com.mcjournal;

/**
 * Lightweight, optional metrics sink for core engine meshing and persistence pipelines.
 * Lives in {@code com.mcjournal} so core classes ({@link ChunkMesher}, {@link ChunkPersistence})
 * do not depend on client UI packages ({@code com.mcjournal.client}).
 *
 * <p>Implementations must be fast, thread-safe, and must not alter scheduling or locking behavior.
 * Per-operation percentile collection (p50/p95/max) is intentionally kept in standalone benchmarks
 * rather than in global runtime metrics.</p>
 *
 * <h3>Persistence Queue Semantics</h3>
 * <ul>
 *   <li><b>Batch-level:</b> {@code batchesSubmitted} (accepted by executor), {@code rejectedBatches}
 *       (rejected with {@code RejectedExecutionException}), {@code pendingBatches} (accepted, not yet
 *       executing), {@code activeBatches} (currently executing), {@code peakPendingBatches}.</li>
 *   <li><b>Chunk-level:</b> A chunk enters {@code pendingChunks} when its batch is accepted by the
 *       executor and leaves {@code pendingChunks} when that individual chunk's save finishes (or is
 *       rolled back immediately if the batch submission is rejected). {@code chunksSubmitted},
 *       {@code pendingChunks}, {@code peakPendingChunks}, {@code chunksCompleted}, and
 *       {@code chunksFailed} track individual chunks independently from batch counts.</li>
 * </ul>
 */
public interface PipelineMetrics {
    PipelineMetrics NOOP = new PipelineMetrics() {};

    enum MeshOutcome {
        PUBLISHED,
        STALE_DISCARDED,
        CANCELLED,
        FAILED
    }

    // --- Meshing ---

    /**
     * Records a single execution attempt of {@code ChunkMeshBuilder.buildMesh},
     * including attempts that are later discarded or retried.
     */
    default void recordMeshBuildAttempt(double execMs) {}

    /**
     * Records a mesh successfully published into the chunk mesh map and upload queue.
     */
    default void recordMeshPublished(double execMs, int interleavedBytes) {}

    /**
     * Records the terminal outcome of a scheduled mesh rebuild using its original
     * scheduling timestamp (retries do not reset the timer or record extra outcomes).
     */
    default void recordMeshEndToEnd(double e2eMs, MeshOutcome outcome) {}

    default void recordMeshRetry() {}

    default void recordMeshStaleDiscard() {}

    default void recordMeshSyncToAsyncHandoff() {}

    /**
     * Records an incoming mesh rebuild or streaming invalidation request (before coalescing).
     */
    default void recordMeshRequest() {}

    /**
     * Records a mesh rebuild request absorbed into an already-pending or active MESHING chunk
     * without submitting a duplicate worker job.
     */
    default void recordMeshCoalesced() {}

    /**
     * Records an actual worker task submitted to the mesh executor.
     */
    default void recordMeshScheduled() {}

    /**
     * Records the current combined mesh queue depth (pending coalesced + queued executor jobs).
     */
    default void recordMeshQueueDepth(int depth) {}

    /**
     * Records how long a scheduled mesh job waited in the executor queue before starting execution.
     */
    default void recordMeshQueueWait(double waitMs) {}

    /**
     * Records a published mesh successfully handed to GPU upload processing (or headless drain).
     */
    default void recordMeshUpload() {}

    // --- Persistence (batch-level and chunk-level separated) ---

    /**
     * Called immediately before submitting a batch to the executor.
     * Returns a packed {@code long} ({@code (pendingBatches << 32) | (pendingChunks & 0xFFFFFFFFL)})
     * to be passed to {@link #recordSaveBatchAccepted(int, long)} if accepted.
     */
    default long recordSaveBatchEnqueuing(int chunkCount) {
        return 0L;
    }

    default void recordSaveBatchAccepted(int chunkCount, long packedPendingAtEnqueue) {}

    default void recordSaveBatchRejected(int chunkCount) {}

    default void recordSaveBatchStarted() {}

    default void recordSaveBatchFinished() {}

    /**
     * Called after {@code chunk.completeSave(...)} for each chunk in a batch.
     */
    default void recordChunkSaveFinished(double ms, long logicalPayloadBytes, boolean succeeded) {}

    static int unpackPendingBatches(long packed) {
        return (int) (packed >>> 32);
    }

    static int unpackPendingChunks(long packed) {
        return (int) packed;
    }

    static long packPending(int pendingBatches, int pendingChunks) {
        return (((long) pendingBatches) << 32) | (pendingChunks & 0xFFFFFFFFL);
    }
}
