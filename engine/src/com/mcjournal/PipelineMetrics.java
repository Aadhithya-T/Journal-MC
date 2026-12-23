package com.mcjournal;

/**
 * Lightweight, optional metrics sink for core engine meshing and persistence pipelines.
 * Lives in {@code com.mcjournal} so core classes ({@link ChunkMesher}, {@link ChunkPersistence})
 * do not depend on client UI packages ({@code com.mcjournal.client}).
 *
 * <p>Implementations must be fast, thread-safe, and must not alter scheduling or locking behavior.
 * Per-operation percentile collection (p50/p95/max) is intentionally kept in standalone benchmarks
 * rather than in global runtime metrics.</p>
 */
public interface PipelineMetrics {
    PipelineMetrics NOOP = new PipelineMetrics() {};

    // --- Meshing ---

    default void recordMeshGenTime(double ms) {}

    default void recordMeshPublished(double ms, int interleavedBytes) {}

    default void recordMeshRetry() {}

    default void recordMeshStaleDiscard() {}

    default void recordMeshSyncToAsyncHandoff() {}

    // --- Persistence ---
    // Semantics:
    //   submitted = tasks accepted by the executor (rejected submissions never increment it)
    //   pending   = tasks accepted (or being handed to executor) and not yet executing
    //   active    = tasks currently executing on the persistence worker
    //   peak      = maximum observed pending queue depth for accepted tasks

    default int recordSaveTaskEnqueuing() {
        return 0;
    }

    default void recordSaveTaskAccepted(int pendingAtEnqueue) {}

    default void recordSaveTaskRejected() {}

    default void recordSaveTaskStarted() {}

    default void recordSaveTaskFinished() {}

    default void recordChunkSave(double ms, long logicalPayloadBytes, boolean succeeded) {}
}
