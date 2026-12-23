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
    private final AtomicLong meshBuildsCompleted = new AtomicLong(0);
    private final AtomicLong meshRebuildRetries = new AtomicLong(0);
    private final AtomicLong meshStaleDiscards = new AtomicLong(0);
    private final AtomicLong meshSyncToAsyncHandoffs = new AtomicLong(0);
    private final AtomicLong meshInterleavedBytesPublished = new AtomicLong(0);

    // Aggregate persistence counters (PR 6)
    // Semantics: submitted = accepted by executor, active = executing, pending = queued not yet started, peak = max pending
    private final AtomicLong persistenceTasksSubmitted = new AtomicLong(0);
    private final AtomicInteger persistenceTasksPending = new AtomicInteger(0);
    private final AtomicInteger persistenceTasksActive = new AtomicInteger(0);
    private final AtomicInteger persistencePeakPending = new AtomicInteger(0);
    private final AtomicLong persistenceChunksSaved = new AtomicLong(0);
    private final AtomicLong persistenceChunksFailed = new AtomicLong(0);
    private final AtomicLong persistenceLogicalBytesWritten = new AtomicLong(0);
    private volatile double persistenceTotalSaveTimeMs = 0.0;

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

    @Override
    public void recordMeshGenTime(double ms) {
        this.meshGenTimeMs = (this.meshGenTimeMs == 0.0) ? ms : (this.meshGenTimeMs * 0.90 + ms * 0.10);
    }

    @Override
    public void recordMeshPublished(double ms, int interleavedBytes) {
        meshBuildsCompleted.incrementAndGet();
        meshInterleavedBytesPublished.addAndGet(Math.max(0, interleavedBytes));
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
    public int recordSaveTaskEnqueuing() {
        return persistenceTasksPending.incrementAndGet();
    }

    @Override
    public void recordSaveTaskAccepted(int pendingAtEnqueue) {
        persistenceTasksSubmitted.incrementAndGet();
        persistencePeakPending.accumulateAndGet(Math.max(0, pendingAtEnqueue), Math::max);
    }

    @Override
    public void recordSaveTaskRejected() {
        persistenceTasksPending.decrementAndGet();
    }

    @Override
    public void recordSaveTaskStarted() {
        persistenceTasksPending.decrementAndGet();
        persistenceTasksActive.incrementAndGet();
    }

    @Override
    public void recordSaveTaskFinished() {
        persistenceTasksActive.decrementAndGet();
    }

    @Override
    public synchronized void recordChunkSave(double ms, long logicalPayloadBytes, boolean succeeded) {
        persistenceTotalSaveTimeMs += ms;
        if (succeeded) {
            persistenceChunksSaved.incrementAndGet();
            persistenceLogicalBytesWritten.addAndGet(Math.max(0L, logicalPayloadBytes));
        } else {
            persistenceChunksFailed.incrementAndGet();
        }
    }

    public synchronized void resetBaselineCounters() {
        meshBuildsCompleted.set(0);
        meshRebuildRetries.set(0);
        meshStaleDiscards.set(0);
        meshSyncToAsyncHandoffs.set(0);
        meshInterleavedBytesPublished.set(0);
        persistenceTasksSubmitted.set(0);
        persistenceTasksPending.set(0);
        persistenceTasksActive.set(0);
        persistencePeakPending.set(0);
        persistenceChunksSaved.set(0);
        persistenceChunksFailed.set(0);
        persistenceLogicalBytesWritten.set(0);
        persistenceTotalSaveTimeMs = 0.0;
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

    public long getMeshBuildsCompleted() {
        return meshBuildsCompleted.get();
    }

    public long getMeshRebuildRetries() {
        return meshRebuildRetries.get();
    }

    public long getMeshStaleDiscards() {
        return meshStaleDiscards.get();
    }

    public long getMeshSyncToAsyncHandoffs() {
        return meshSyncToAsyncHandoffs.get();
    }

    public long getMeshInterleavedBytesPublished() {
        return meshInterleavedBytesPublished.get();
    }

    public long getPersistenceTasksSubmitted() {
        return persistenceTasksSubmitted.get();
    }

    public int getPersistenceTasksPending() {
        return persistenceTasksPending.get();
    }

    public int getPersistenceTasksActive() {
        return persistenceTasksActive.get();
    }

    public int getPersistencePeakPending() {
        return persistencePeakPending.get();
    }

    public long getPersistenceChunksSaved() {
        return persistenceChunksSaved.get();
    }

    public long getPersistenceChunksFailed() {
        return persistenceChunksFailed.get();
    }

    public long getPersistenceLogicalBytesWritten() {
        return persistenceLogicalBytesWritten.get();
    }

    public double getPersistenceTotalSaveTimeMs() {
        return persistenceTotalSaveTimeMs;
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
