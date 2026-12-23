package com.mcjournal.client;

import com.mcjournal.PipelineMetrics;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Performance telemetry and engine metrics tracker (P12, PR 6).
 * Tracks real-time FPS, authoritative TPS, asynchronous generation/meshing/upload timings,
 * aggregate meshing/persistence counters, visible and loaded chunk counts, draw calls,
 * and rendered vertices.
 *
 * <p>Individual operation latency samples for percentiles (p50/p95/max) are intentionally
 * collected by standalone benchmark harnesses rather than stored globally here.</p>
 */
public class EngineMetrics implements PipelineMetrics {
    private static final EngineMetrics INSTANCE = new EngineMetrics();

    public static EngineMetrics getInstance() {
        return INSTANCE;
    }

    // Frame & Tick rates
    private volatile int fps = 60;
    private volatile int tps = 20;

    // Asynchronous Pipeline Durations (running exponential moving averages in ms)
    private volatile double chunkGenTimeMs = 0.0;
    private volatile double meshGenTimeMs = 0.0;
    private volatile double gpuUploadTimeMs = 0.0;

    // Chunk Lifecycle Counts
    private volatile int chunksLoaded = 0;
    private volatile int chunksGenerating = 0;
    private volatile int chunksMeshing = 0;
    private volatile int chunksVisible = 0;
    private volatile int dirtyChunks = 0;

    // Frame Draw Statistics
    private final AtomicInteger frameDrawCalls = new AtomicInteger(0);
    private final AtomicLong frameVerticesRendered = new AtomicLong(0);
    private final AtomicInteger frameGpuUploads = new AtomicInteger(0);
    private final AtomicInteger frameFluidUpdates = new AtomicInteger(0);

    // Latched stats for current frame display
    private volatile int lastDrawCalls = 0;
    private volatile long lastVerticesRendered = 0;
    private volatile int lastGpuUploads = 0;
    private volatile int lastFluidUpdates = 0;

    // Aggregate meshing counters (PR 6)
    private final AtomicLong meshBuildAttempts = new AtomicLong(0);
    private final AtomicLong meshBuildsPublished = new AtomicLong(0);
    private final AtomicLong meshRebuildRetries = new AtomicLong(0);
    private final AtomicLong meshStaleDiscards = new AtomicLong(0);
    private final AtomicLong meshCancelled = new AtomicLong(0);
    private final AtomicLong meshFailed = new AtomicLong(0);
    private final AtomicLong meshSyncToAsyncHandoffs = new AtomicLong(0);
    private final AtomicLong meshInterleavedBytesPublished = new AtomicLong(0);
    private final AtomicLong meshEndToEndCount = new AtomicLong(0);
    private final AtomicLong meshEndToEndTotalNanos = new AtomicLong(0);

    // Aggregate persistence counters (PR 6) — split batch-level vs chunk-level (lock-free)
    private final AtomicLong persistenceBatchesSubmitted = new AtomicLong(0);
    private final AtomicLong persistenceRejectedBatches = new AtomicLong(0);
    private final AtomicInteger persistencePendingBatches = new AtomicInteger(0);
    private final AtomicInteger persistenceActiveBatches = new AtomicInteger(0);
    private final AtomicInteger persistencePeakPendingBatches = new AtomicInteger(0);

    private final AtomicLong persistenceChunksSubmitted = new AtomicLong(0);
    private final AtomicInteger persistencePendingChunks = new AtomicInteger(0);
    private final AtomicInteger persistencePeakPendingChunks = new AtomicInteger(0);
    private final AtomicLong persistenceChunksCompleted = new AtomicLong(0);
    private final AtomicLong persistenceChunksFailed = new AtomicLong(0);
    private final AtomicLong persistenceLogicalBytesWritten = new AtomicLong(0);
    private final AtomicLong persistenceTotalSaveNanos = new AtomicLong(0);

    // Debug overlay toggle (F3 key)
    private boolean debugOverlayVisible = false;

    public void toggleDebugOverlay() {
        this.debugOverlayVisible = !this.debugOverlayVisible;
    }

    public boolean isDebugOverlayVisible() {
        return debugOverlayVisible;
    }

    public void setDebugOverlayVisible(boolean visible) {
        this.debugOverlayVisible = visible;
    }

    public void updateRates(int fps, int tps) {
        this.fps = fps;
        this.tps = tps;
    }

    public void recordChunkGenTime(double ms) {
        this.chunkGenTimeMs = (this.chunkGenTimeMs == 0.0) ? ms : (this.chunkGenTimeMs * 0.90 + ms * 0.10);
    }

    public void recordMeshGenTime(double ms) {
        this.meshGenTimeMs = (this.meshGenTimeMs == 0.0) ? ms : (this.meshGenTimeMs * 0.90 + ms * 0.10);
    }

    @Override
    public void recordMeshBuildAttempt(double ms) {
        meshBuildAttempts.incrementAndGet();
        recordMeshGenTime(ms);
    }

    @Override
    public void recordMeshPublished(double ms, int interleavedBytes) {
        meshBuildsPublished.incrementAndGet();
        meshInterleavedBytesPublished.addAndGet(Math.max(0, interleavedBytes));
    }

    @Override
    public void recordMeshEndToEnd(double e2eMs, MeshOutcome outcome) {
        meshEndToEndCount.incrementAndGet();
        meshEndToEndTotalNanos.addAndGet(Math.max(0L, Math.round(e2eMs * 1_000_000.0)));
        if (outcome == MeshOutcome.CANCELLED) {
            meshCancelled.incrementAndGet();
        } else if (outcome == MeshOutcome.FAILED) {
            meshFailed.incrementAndGet();
        }
    }

    @Override
    public void recordMeshRetry() {
        meshRebuildRetries.incrementAndGet();
    }

    @Override
    public void recordMeshStaleDiscard() {
        meshStaleDiscards.incrementAndGet();
    }

    @Override
    public void recordMeshSyncToAsyncHandoff() {
        meshSyncToAsyncHandoffs.incrementAndGet();
    }

    @Override
    public long recordSaveBatchEnqueuing(int chunkCount) {
        int pb = persistencePendingBatches.incrementAndGet();
        int pc = persistencePendingChunks.addAndGet(Math.max(0, chunkCount));
        return PipelineMetrics.packPending(pb, pc);
    }

    @Override
    public void recordSaveBatchAccepted(int chunkCount, long packedPendingAtEnqueue) {
        persistenceBatchesSubmitted.incrementAndGet();
        persistenceChunksSubmitted.addAndGet(Math.max(0, chunkCount));
        persistencePeakPendingBatches.accumulateAndGet(
                Math.max(0, PipelineMetrics.unpackPendingBatches(packedPendingAtEnqueue)), Math::max);
        persistencePeakPendingChunks.accumulateAndGet(
                Math.max(0, PipelineMetrics.unpackPendingChunks(packedPendingAtEnqueue)), Math::max);
    }

    @Override
    public void recordSaveBatchRejected(int chunkCount) {
        persistencePendingBatches.decrementAndGet();
        persistencePendingChunks.addAndGet(-Math.max(0, chunkCount));
        persistenceRejectedBatches.incrementAndGet();
    }

    @Override
    public void recordSaveBatchStarted() {
        persistencePendingBatches.decrementAndGet();
        persistenceActiveBatches.incrementAndGet();
    }

    @Override
    public void recordSaveBatchFinished() {
        persistenceActiveBatches.decrementAndGet();
    }

    @Override
    public void recordChunkSaveFinished(double ms, long logicalPayloadBytes, boolean succeeded) {
        persistencePendingChunks.decrementAndGet();
        persistenceTotalSaveNanos.addAndGet(Math.max(0L, Math.round(ms * 1_000_000.0)));
        if (succeeded) {
            persistenceChunksCompleted.incrementAndGet();
            persistenceLogicalBytesWritten.addAndGet(Math.max(0L, logicalPayloadBytes));
        } else {
            persistenceChunksFailed.incrementAndGet();
        }
    }

    public void resetBaselineCounters() {
        meshBuildAttempts.set(0);
        meshBuildsPublished.set(0);
        meshRebuildRetries.set(0);
        meshStaleDiscards.set(0);
        meshCancelled.set(0);
        meshFailed.set(0);
        meshSyncToAsyncHandoffs.set(0);
        meshInterleavedBytesPublished.set(0);
        meshEndToEndCount.set(0);
        meshEndToEndTotalNanos.set(0);

        persistenceBatchesSubmitted.set(0);
        persistenceRejectedBatches.set(0);
        persistencePendingBatches.set(0);
        persistenceActiveBatches.set(0);
        persistencePeakPendingBatches.set(0);
        persistenceChunksSubmitted.set(0);
        persistencePendingChunks.set(0);
        persistencePeakPendingChunks.set(0);
        persistenceChunksCompleted.set(0);
        persistenceChunksFailed.set(0);
        persistenceLogicalBytesWritten.set(0);
        persistenceTotalSaveNanos.set(0);
    }

    public void recordGpuUploadTime(double ms) {
        this.gpuUploadTimeMs = (this.gpuUploadTimeMs == 0.0) ? ms : (this.gpuUploadTimeMs * 0.90 + ms * 0.10);
    }

    public void recordGpuUpload() {
        frameGpuUploads.incrementAndGet();
    }

    public void recordFluidUpdates(int count) {
        frameFluidUpdates.addAndGet(count);
    }

    public void recordDrawCall(int vertexCount) {
        frameDrawCalls.incrementAndGet();
        frameVerticesRendered.addAndGet(vertexCount);
    }

    public void updateChunkCounts(int loaded, int visible, int generating, int meshing, int dirty) {
        this.chunksLoaded = loaded;
        this.chunksVisible = visible;
        this.chunksGenerating = generating;
        this.chunksMeshing = meshing;
        this.dirtyChunks = dirty;
    }

    public void endFrame() {
        this.lastDrawCalls = frameDrawCalls.getAndSet(0);
        this.lastVerticesRendered = frameVerticesRendered.getAndSet(0);
        this.lastGpuUploads = frameGpuUploads.getAndSet(0);
        this.lastFluidUpdates = frameFluidUpdates.getAndSet(0);
    }

    public int getFps() {
        return fps;
    }

    public int getTps() {
        return tps;
    }

    public int getChunksLoaded() {
        return chunksLoaded;
    }

    public int getChunksVisible() {
        return chunksVisible;
    }

    public int getChunksGenerating() {
        return chunksGenerating;
    }

    public int getChunksMeshing() {
        return chunksMeshing;
    }

    public int getDirtyChunks() {
        return dirtyChunks;
    }

    public int getLastDrawCalls() {
        return lastDrawCalls;
    }

    public long getLastVerticesRendered() {
        return lastVerticesRendered;
    }

    public int getLastGpuUploads() {
        return lastGpuUploads;
    }

    public int getLastFluidUpdates() {
        return lastFluidUpdates;
    }

    public double getChunkGenTimeMs() {
        return chunkGenTimeMs;
    }

    public double getMeshGenTimeMs() {
        return meshGenTimeMs;
    }

    public double getGpuUploadTimeMs() {
        return gpuUploadTimeMs;
    }

    public long getMeshBuildAttempts() {
        return meshBuildAttempts.get();
    }

    public long getMeshBuildsPublished() {
        return meshBuildsPublished.get();
    }

    public long getMeshRebuildRetries() {
        return meshRebuildRetries.get();
    }

    public long getMeshStaleDiscards() {
        return meshStaleDiscards.get();
    }

    public long getMeshCancelled() {
        return meshCancelled.get();
    }

    public long getMeshFailed() {
        return meshFailed.get();
    }

    public long getMeshSyncToAsyncHandoffs() {
        return meshSyncToAsyncHandoffs.get();
    }

    public long getMeshInterleavedBytesPublished() {
        return meshInterleavedBytesPublished.get();
    }

    public long getMeshEndToEndCount() {
        return meshEndToEndCount.get();
    }

    public double getMeshEndToEndTotalMs() {
        return meshEndToEndTotalNanos.get() / 1_000_000.0;
    }

    public long getPersistenceBatchesSubmitted() {
        return persistenceBatchesSubmitted.get();
    }

    public long getPersistenceRejectedBatches() {
        return persistenceRejectedBatches.get();
    }

    public int getPersistencePendingBatches() {
        return persistencePendingBatches.get();
    }

    public int getPersistenceActiveBatches() {
        return persistenceActiveBatches.get();
    }

    public int getPersistencePeakPendingBatches() {
        return persistencePeakPendingBatches.get();
    }

    public long getPersistenceChunksSubmitted() {
        return persistenceChunksSubmitted.get();
    }

    public int getPersistencePendingChunks() {
        return persistencePendingChunks.get();
    }

    public int getPersistencePeakPendingChunks() {
        return persistencePeakPendingChunks.get();
    }

    public long getPersistenceChunksCompleted() {
        return persistenceChunksCompleted.get();
    }

    public long getPersistenceChunksFailed() {
        return persistenceChunksFailed.get();
    }

    public long getPersistenceLogicalBytesWritten() {
        return persistenceLogicalBytesWritten.get();
    }

    public double getPersistenceTotalSaveTimeMs() {
        return persistenceTotalSaveNanos.get() / 1_000_000.0;
    }

    /**
     * Formats vertex count in thousands (k) or millions (M).
     */
    public static String formatVertices(long count) {
        if (count >= 1_000_000) {
            return String.format("%.1fM", count / 1_000_000.0);
        } else if (count >= 1_000) {
            return String.format("%.1fk", count / 1_000.0);
        }
        return String.valueOf(count);
    }
}
