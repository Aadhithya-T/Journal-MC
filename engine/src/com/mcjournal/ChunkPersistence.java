package com.mcjournal;

import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/**
 * Handles chunk disk persistence via RegionManager (.jmc) with asynchronous save support (P9.4)
 * and bounds-aware write protection (Phase 4).
 */
public class ChunkPersistence {
    private final WorldBounds bounds;
    private final RegionManager regionManager;
    private final ExecutorService saveExecutor;
    private volatile PipelineMetrics metrics = PipelineMetrics.NOOP;

    public ChunkPersistence(File worldDir) {
        this(worldDir, WorldBounds.UNBOUNDED);
    }

    public ChunkPersistence(File worldDir, WorldBounds bounds) {
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.regionManager = (worldDir != null) ? new RegionManager(worldDir, this.bounds) : null;
        this.saveExecutor = Executors.newSingleThreadExecutor(r -> {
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

    public Chunk loadFromDisk(int cx, int cz) {
        if (regionManager == null) return null;
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(cx, cz)) {
            return null;
        }
        return regionManager.loadChunk(cx, cz);
    }

    public void saveToDisk(Chunk chunk) {
        if (chunk == null) return;
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
            System.err.println("[ChunkPersistence] Refusing to persist invalid chunk: (" + chunk.getCx() + ", " + chunk.getCz() + ")");
            return;
        }
        if (regionManager == null) return;

        Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
        PipelineMetrics m = this.metrics;
        long packedPending = m.recordSaveBatchEnqueuing(1);
        CompletableFuture<Void> future;
        try {
            future = CompletableFuture.runAsync(() -> {
                m.recordSaveBatchStarted();
                long t0 = System.nanoTime();
                long logicalBytes = -1L;
                boolean saved = false;
                try {
                    logicalBytes = regionManager.saveSnapshotWithPayloadBytes(snapshot);
                    saved = logicalBytes >= 0L;
                } finally {
                    double ms = (System.nanoTime() - t0) / 1_000_000.0;
                    chunk.completeSave(snapshot.version(), saved);
                    m.recordChunkSaveFinished(ms, Math.max(0L, logicalBytes), saved);
                    m.recordSaveBatchFinished();
                }
            }, saveExecutor);
            m.recordSaveBatchAccepted(1, packedPending);
        } catch (RejectedExecutionException e) {
            m.recordSaveBatchRejected(1);
            throw e;
        }
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            System.err.println("[ChunkPersistence] Synchronous save failed for (" + chunk.getCx() + ", " + chunk.getCz() + "): " + e.getMessage());
        }
    }

    /**
     * Queues a single chunk save onto the single-threaded saveExecutor so unload saves
     * and periodic async saves execute strictly in FIFO snapshot order (preventing an older
     * queued snapshot from overwriting a newer save on disk).
     */
    public CompletableFuture<Void> saveToDiskAsync(Chunk chunk) {
        if (regionManager == null || chunk == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
            System.err.println("[ChunkPersistence] Refusing to persist invalid chunk: (" + chunk.getCx() + ", " + chunk.getCz() + ")");
            return CompletableFuture.completedFuture(null);
        }
        Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
        if (!chunk.beginSave(snapshot.version())) {
            return CompletableFuture.completedFuture(null);
        }
        PipelineMetrics m = this.metrics;
        long packedPending = m.recordSaveBatchEnqueuing(1);
        try {
            CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
                m.recordSaveBatchStarted();
                long t0 = System.nanoTime();
                long logicalBytes = -1L;
                boolean saved = false;
                try {
                    logicalBytes = regionManager.saveSnapshotWithPayloadBytes(snapshot);
                    saved = logicalBytes >= 0L;
                } finally {
                    double ms = (System.nanoTime() - t0) / 1_000_000.0;
                    chunk.completeSave(snapshot.version(), saved);
                    m.recordChunkSaveFinished(ms, Math.max(0L, logicalBytes), saved);
                    m.recordSaveBatchFinished();
                }
            }, saveExecutor);
            m.recordSaveBatchAccepted(1, packedPending);
            return future;
        } catch (RejectedExecutionException e) {
            m.recordSaveBatchRejected(1);
            throw e;
        }
    }

    /**
     * Blocks until all previously queued saves on saveExecutor have completed.
     */
    public void flushPendingSaves() {
        if (saveExecutor.isShutdown()) return;
        try {
            saveExecutor.submit(() -> {}).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            System.err.println("[ChunkPersistence] Flush failed: " + e.getMessage());
        }
    }

    /**
     * Synchronous dirty chunk save (flushes to disk immediately).
     */
    public void saveAllDirty(Collection<Chunk> chunks) {
        try {
            saveAllDirtyAsync(chunks).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            System.err.println("[ChunkPersistence] Synchronous save failed: " + e.getMessage());
        }
    }

    /**
     * Asynchronous dirty chunk saving (P9.4).
     * 1. Synchronously captures consistent Chunk.VoxelSnapshots under each chunk's stateLock.
     * 2. Tracks each snapshot version as in-flight via beginSave(version) without clearing dirty early.
     * 3. Dispatches compression and disk writes to a background worker.
     * 4. Calls completeSave(version, succeeded) so only durably saved versions advance persistedVersion.
     *
     * @param chunks Collection of chunks to inspect for dirty states
     * @return CompletableFuture completing when disk write is finalized
     */
    public CompletableFuture<Void> saveAllDirtyAsync(Collection<Chunk> chunks) {
        if (regionManager == null || chunks == null || chunks.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }

        // 1. Snapshot dirty chunks synchronously on the caller thread
        record PendingSnapshot(Chunk original, Chunk.VoxelSnapshot snapshot) {}
        List<PendingSnapshot> snapshots = new ArrayList<>();
        for (Chunk chunk : chunks) {
            if (chunk == null || !chunk.hasUnsnapshottedChanges()) {
                continue;
            }
            if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(chunk.getCx(), chunk.getCz())) {
                continue; // Skip out-of-world chunks
            }
            Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
            if (chunk.beginSave(snapshot.version())) {
                snapshots.add(new PendingSnapshot(chunk, snapshot));
            }
        }

        if (snapshots.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }

        // 2. Offload serialization and disk write to background I/O thread
        PipelineMetrics m = this.metrics;
        int batchSize = snapshots.size();
        long packedPending = m.recordSaveBatchEnqueuing(batchSize);
        try {
            CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
                m.recordSaveBatchStarted();
                try {
                    for (PendingSnapshot entry : snapshots) {
                        long t0 = System.nanoTime();
                        long logicalBytes = -1L;
                        boolean saved = false;
                        try {
                            logicalBytes = regionManager.saveSnapshotWithPayloadBytes(entry.snapshot());
                            saved = logicalBytes >= 0L;
                        } finally {
                            double ms = (System.nanoTime() - t0) / 1_000_000.0;
                            entry.original().completeSave(entry.snapshot().version(), saved);
                            m.recordChunkSaveFinished(ms, Math.max(0L, logicalBytes), saved);
                        }
                    }
                } finally {
                    m.recordSaveBatchFinished();
                }
            }, saveExecutor);
            m.recordSaveBatchAccepted(batchSize, packedPending);
            return future;
        } catch (RejectedExecutionException e) {
            m.recordSaveBatchRejected(batchSize);
            throw e;
        }
    }

    public RegionManager getRegionManager() {
        return regionManager;
    }

    public void close() {
        saveExecutor.shutdown();
        try {
            if (!saveExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                saveExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            saveExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }

        if (regionManager != null) {
            regionManager.close();
        }
    }
}
