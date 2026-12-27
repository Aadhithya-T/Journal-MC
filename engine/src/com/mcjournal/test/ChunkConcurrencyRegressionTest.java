package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic latch-based concurrency regression tests for:
 * - Finding A: Chunk publication and cancellation (no orphaned chunks without status)
 * - Finding B: Atomic MESHING state transitions, revision-aware mesh publication,
 *   and unload/reload chunk-instance isolation.
 */
public class ChunkConcurrencyRegressionTest {

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("   RUNNING CHUNK CONCURRENCY REGRESSION TESTS (A: LIFECYCLE, B: MESH RACES)    ");
        System.out.println("===============================================================================");

        testPostGenerationCancellationLeavesNoOrphan();
        testConcurrentUnloadBlocksStalePublish();
        testOverlappingNeighborRebuildsCoalesceAtomically();
        testInFlightEditDuringMeshingRejectsStaleGeometry();
        testUnloadReloadIsolatesOldWorkerFromNewChunkInstance();
        testSyncRebuildRetriesOnInFlightEdit();
        testSyncRebuildDelegatesToActiveAsyncWorker();
        testSyncRebuildIgnoresUnloadingChunk();
        testE2StreamingNeighborBurstCoalescesToSingleJob();
        testE2AntiStarvationDeadlinePromotesPendingChunk();
        testE2QueuedUnloadCancelsBeforeBuildMesh();
        testE2MultiThreadedInvalidationPreservesFinalGeometry();
        testE2UploadQueueDeduplicationAndUnloadCancellation();
        testE2ProcessGpuUploadsSkipsUnloadingChunks();

        System.out.println("\n>>> ALL CHUNK CONCURRENCY REGRESSION TESTS PASSED! <<<\n");
    }

    /**
     * Finding A: Forces worker to pause inside generateChunk() while player moves beyond unloadDistance.
     * Verifies cancelled chunk is NOT left orphaned in chunks without a ChunkStatus, and can reload cleanly.
     */
    private static void testPostGenerationCancellationLeavesNoOrphan() throws Exception {
        System.out.print("[A1] Deterministic post-generation cancellation (no orphan)... ");

        ChunkPos targetPos = new ChunkPos(2, 2);
        CountDownLatch genStarted = new CountDownLatch(1);
        CountDownLatch allowGenFinish = new CountDownLatch(1);
        ChunkPersistence dummyPersistence = new ChunkPersistence(null, WorldBounds.DEFAULT);

        ChunkGenerator gatedGenerator = new ChunkGenerator(42L, dummyPersistence, WorldBounds.DEFAULT) {
            @Override
            public Chunk generateChunk(ChunkPos pos) {
                if (pos.equals(targetPos)) {
                    genStarted.countDown();
                    try {
                        allowGenFinish.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return new Chunk(pos.x(), pos.z());
            }
        };

        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT, gatedGenerator);
        try {
            // 1. Player at (2, 2) queues targetPos
            manager.updatePlayerPosition(2, 2);
            assert genStarted.await(5, TimeUnit.SECONDS) : "Worker did not start generating target chunk";

            // 2. While generating, player teleports far away beyond unloadDistance (2 + 3 = 5)
            manager.updatePlayerPosition(50, 50);

            // 3. Allow terrain generation to complete
            allowGenFinish.countDown();

            // Wait briefly for worker pool to finish post-gen cancellation
            long deadline = System.currentTimeMillis() + 3000;
            while (manager.getChunkStatus(targetPos) == ChunkStatus.GENERATING && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }

            // Verify invariant: chunk must NOT exist in chunks without status, nor be loaded
            assert manager.getChunk(targetPos) == null : "Cancelled chunk must not remain orphaned in chunks map";
            assert manager.getChunkStatus(targetPos) == ChunkStatus.UNLOADED : "Cancelled chunk status must be UNLOADED";
            assert !manager.isChunkLoaded(targetPos) : "Cancelled chunk must not report as loaded";

            // 4. Move player back to (2, 2) and verify chunk can now be queued, generated, and meshed cleanly
            manager.updatePlayerPosition(2, 2);
            deadline = System.currentTimeMillis() + 5000;
            while (!manager.getChunkStatus(targetPos).isReady() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assert manager.getChunk(targetPos) != null : "Returned chunk must load cleanly after prior cancellation";
            assert manager.getChunkStatus(targetPos).isReady() : "Returned chunk must reach MESHED/GPU_LOADED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * Finding A: Verifies publishGeneratedChunk rejects publication if status transitioned away from GENERATING.
     */
    private static void testConcurrentUnloadBlocksStalePublish() {
        System.out.print("[A2] Concurrent unload prevents stale chunk publication... ");

        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            ChunkPos pos = new ChunkPos(10, 10);
            Chunk c = new Chunk(10, 10);

            // Initially UNLOADED -> publish must fail
            assert !manager.publishGeneratedChunk(pos, c) : "Publish must fail when chunk is not GENERATING";
            assert manager.getChunk(pos) == null : "Chunk map must stay empty";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * Finding B: Fires 4 simultaneous rebuildNeighborIfLoaded() calls via CyclicBarrier while the first
     * rebuild is gated on a latch. Verifies only 1 task is submitted and remesh coalesces cleanly.
     */
    private static void testOverlappingNeighborRebuildsCoalesceAtomically() throws Exception {
        System.out.print("[B1] Concurrent rebuildNeighborIfLoaded coalesces atomically... ");

        ChunkPos pos = new ChunkPos(1, 1);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        ExecutorService realWorkers = Executors.newFixedThreadPool(4);

        try {
            CountDownLatch firstMeshStarted = new CountDownLatch(1);
            CountDownLatch allowFirstMeshFinish = new CountDownLatch(1);
            AtomicInteger submittedCount = new AtomicInteger(0);

            Chunk gatedChunk = new Chunk(1, 1) {
                private final AtomicInteger reads = new AtomicInteger(0);

                @Override
                public VoxelSnapshot createSnapshot() {
                    if (reads.getAndIncrement() == 0) {
                        firstMeshStarted.countDown();
                        try {
                            allowFirstMeshFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, gatedChunk);

            ExecutorService countingExecutor = new AbstractExecutorService() {
                @Override public void shutdown() { realWorkers.shutdown(); }
                @Override public java.util.List<Runnable> shutdownNow() { return realWorkers.shutdownNow(); }
                @Override public boolean isShutdown() { return realWorkers.isShutdown(); }
                @Override public boolean isTerminated() { return realWorkers.isTerminated(); }
                @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
                    return realWorkers.awaitTermination(timeout, unit);
                }
                @Override public void execute(Runnable command) {
                    submittedCount.incrementAndGet();
                    realWorkers.execute(command);
                }
            };

            // Trigger initial rebuild and wait until worker is inside buildMesh
            boolean firstAccepted = manager.getMesher().scheduleMeshRebuild(pos, manager, countingExecutor);
            assert firstAccepted : "Initial rebuild must be accepted";
            assert firstMeshStarted.await(5, TimeUnit.SECONDS) : "First mesh task did not start";
            assert submittedCount.get() == 1 : "Expected exactly 1 submitted task";
            assert manager.getChunkStatus(pos) == ChunkStatus.MESHING : "Status must be MESHING";

            // Fire 4 concurrent neighbor rebuilds at the exact same instant
            CyclicBarrier barrier = new CyclicBarrier(4);
            ExecutorService callers = Executors.newFixedThreadPool(4);
            try {
                Future<?>[] futures = new Future<?>[4];
                for (int i = 0; i < 4; i++) {
                    futures[i] = callers.submit(() -> {
                        try {
                            barrier.await(5, TimeUnit.SECONDS);
                        } catch (Exception ignored) {}
                        manager.getMesher().rebuildNeighborIfLoaded(pos, manager, countingExecutor);
                    });
                }
                for (Future<?> f : futures) f.get(5, TimeUnit.SECONDS);
            } finally {
                callers.shutdownNow();
            }

            // Still only 1 worker task submitted; remesh flag must be set
            assert submittedCount.get() == 1 : "Overlapping rebuilds must coalesce into active worker, got: " + submittedCount.get();
            assert gatedChunk.isRemeshRequested() : "Coalesced rebuilds must mark remeshRequested";

            // Release the active worker and wait for coalesced rebuild to finish
            allowFirstMeshFinish.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (manager.getChunkStatus(pos) != ChunkStatus.MESHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }

            assert manager.getChunkStatus(pos) == ChunkStatus.MESHED : "Chunk must reach MESHED after coalesced rebuild";
            assert !gatedChunk.isRemeshRequested() : "remeshRequested must be cleared after rebuild";
            assert manager.getChunkMesh(pos) != null : "Final mesh must be published";
        } finally {
            realWorkers.shutdownNow();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * Finding B: Forces a block edit mid-mesh using a Chunk subclass latch.
     * Verifies the stale mesh (empty air) is rejected and the worker loops to publish
     * the updated geometry (containing the newly placed Stone block).
     */
    private static void testInFlightEditDuringMeshingRejectsStaleGeometry() throws Exception {
        System.out.print("[B2] In-flight block edit rejects stale mesh and republishes latest... ");

        ChunkPos pos = new ChunkPos(2, 2);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch firstPassStarted = new CountDownLatch(1);
            CountDownLatch allowFirstPassFinish = new CountDownLatch(1);
            AtomicInteger buildCount = new AtomicInteger(0);

            Chunk editableChunk = new Chunk(2, 2) {
                @Override
                public VoxelSnapshot createSnapshot() {
                    if (buildCount.getAndIncrement() == 0) {
                        firstPassStarted.countDown();
                        try {
                            allowFirstPassFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, editableChunk);

            // Start async rebuild on empty chunk
            manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutorForTest());
            assert firstPassStarted.await(5, TimeUnit.SECONDS) : "First mesh pass did not start";

            // Mutate block while first mesh pass is mid-flight
            editableChunk.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            editableChunk.requestRemesh();

            // Release first pass
            allowFirstPassFinish.countDown();

            long deadline = System.currentTimeMillis() + 5000;
            while (manager.getChunkStatus(pos) != ChunkStatus.MESHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }

            ChunkMeshBuilder.MeshData finalMesh = manager.getChunkMesh(pos);
            assert finalMesh != null : "Final mesh must be published";
            assert finalMesh.getTotalBytes() > 0 : "Stale empty mesh must be rejected; final mesh must include Stone geometry";
            assert buildCount.get() >= 2 : "Worker must have rebuilt after stale revision detection";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * Finding B + Ownership: Unloads chunk C1 while C1's mesh worker is in-flight,
     * then loads a brand new chunk C2 at the same ChunkPos. Verifies C1's worker
     * cannot overwrite C2's mesh or status.
     */
    private static void testUnloadReloadIsolatesOldWorkerFromNewChunkInstance() throws Exception {
        System.out.print("[B3] Unload/reload isolates stale worker from new Chunk instance... ");

        ChunkPos pos = new ChunkPos(3, 3);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch oldWorkerStarted = new CountDownLatch(1);
            CountDownLatch allowOldWorkerFinish = new CountDownLatch(1);

            Chunk oldChunk = new Chunk(3, 3) {
                private final AtomicInteger reads = new AtomicInteger(0);

                @Override
                public VoxelSnapshot createSnapshot() {
                    if (reads.getAndIncrement() == 0) {
                        oldWorkerStarted.countDown();
                        try {
                            allowOldWorkerFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, oldChunk);

            manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutorForTest());
            assert oldWorkerStarted.await(5, TimeUnit.SECONDS) : "Old worker did not start";

            // Unload oldChunk and immediately load a new Chunk instance at the same position
            manager.confirmGpuUnloaded(pos);
            Chunk newChunk = new Chunk(3, 3);
            newChunk.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(pos, newChunk);
            manager.getMesher().meshChunk(pos, manager);
            ChunkMeshBuilder.MeshData newMesh = manager.getChunkMesh(pos);
            assert newMesh != null && newMesh.getTotalBytes() > 0 : "New chunk mesh must be published";

            // Now release oldWorker
            allowOldWorkerFinish.countDown();
            Thread.sleep(100);

            // New chunk and its mesh must remain completely intact
            assert manager.getChunk(pos) == newChunk : "New chunk instance must remain active";
            assert manager.getChunkMesh(pos) == newMesh : "Old worker must NOT overwrite new chunk's mesh";
            assert manager.getChunkStatus(pos) == ChunkStatus.MESHED : "New chunk status must remain MESHED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * PR 2 [B4]: Forces an edit mid-rebuildSingleMesh(). Verifies the stale empty mesh is
     * discarded and rebuildSingleMesh retries synchronously to publish the updated Stone geometry.
     */
    private static void testSyncRebuildRetriesOnInFlightEdit() throws Exception {
        System.out.print("[B4] Sync rebuildSingleMesh retries on in-flight edit... ");

        ChunkPos pos = new ChunkPos(4, 4);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch firstPassStarted = new CountDownLatch(1);
            CountDownLatch editCommitted = new CountDownLatch(1);
            AtomicInteger snapshotCount = new AtomicInteger(0);

            Chunk editableChunk = new Chunk(4, 4) {
                @Override
                public VoxelSnapshot createSnapshot() {
                    if (snapshotCount.getAndIncrement() == 0) {
                        firstPassStarted.countDown();
                        try {
                            editCommitted.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, editableChunk);

            // Run synchronous rebuild on a separate thread so main thread can inject mid-build edit
            Future<?> syncRebuild = CompletableFuture.runAsync(() -> manager.rebuildSingleMesh(pos));
            assert firstPassStarted.await(5, TimeUnit.SECONDS) : "Sync rebuild did not start";

            editableChunk.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            editCommitted.countDown();

            syncRebuild.get(5, TimeUnit.SECONDS);

            ChunkMeshBuilder.MeshData finalMesh = manager.getChunkMesh(pos);
            assert snapshotCount.get() >= 2 : "Sync rebuild must retry after revision change, got attempts=" + snapshotCount.get();
            assert finalMesh != null && finalMesh.getTotalBytes() > 0 : "Latest Stone geometry must be published";
            assert manager.getChunkStatus(pos) == ChunkStatus.MESHED : "Status must finish at MESHED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * PR 2 [B5]: Calling rebuildSingleMesh while an async worker owns MESHING delegates via
     * bumpMeshRevision + requestRemesh so no competing rebuild runs and latest geometry wins.
     */
    private static void testSyncRebuildDelegatesToActiveAsyncWorker() throws Exception {
        System.out.print("[B5] Sync rebuildSingleMesh delegates to active async worker... ");

        ChunkPos pos = new ChunkPos(5, 5);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch workerStarted = new CountDownLatch(1);
            CountDownLatch allowWorkerFinish = new CountDownLatch(1);
            AtomicInteger snapshotCount = new AtomicInteger(0);

            Chunk chunk = new Chunk(5, 5) {
                @Override
                public VoxelSnapshot createSnapshot() {
                    if (snapshotCount.getAndIncrement() == 0) {
                        workerStarted.countDown();
                        try {
                            allowWorkerFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, chunk);

            manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutorForTest());
            assert workerStarted.await(5, TimeUnit.SECONDS) : "Async worker did not start";

            // Edit block and invoke rebuildSingleMesh while async worker holds MESHING
            chunk.setBlockState(6, 64, 6, Blocks.STONE.getDefaultState());
            manager.rebuildSingleMesh(pos);
            assert chunk.isRemeshRequested() : "rebuildSingleMesh must delegate via requestRemesh when MESHING";

            // Release active worker and wait for it to retry and publish latest geometry
            allowWorkerFinish.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (manager.getChunkStatus(pos) != ChunkStatus.MESHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }

            assert manager.getChunkStatus(pos) == ChunkStatus.MESHED : "Async worker must complete at MESHED";
            assert !chunk.isRemeshRequested() : "remeshRequested must be cleared after worker retry";
            assert snapshotCount.get() >= 2 : "Worker must have rebuilt after delegated remesh";
            ChunkMeshBuilder.MeshData mesh = manager.getChunkMesh(pos);
            assert mesh != null && mesh.getTotalBytes() > 0 : "Delegated rebuild must publish Stone geometry";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * PR 2 [B6]: rebuildSingleMesh must not resurrect or publish meshes for an unloading chunk.
     */
    private static void testSyncRebuildIgnoresUnloadingChunk() {
        System.out.print("[B6] Sync rebuildSingleMesh ignores unloading chunk... ");

        ChunkPos pos = new ChunkPos(6, 6);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            Chunk chunk = new Chunk(6, 6);
            chunk.setBlockState(6, 64, 6, Blocks.STONE.getDefaultState());
            manager.setChunk(pos, chunk);

            // Transition chunk to UNLOAD_QUEUED via player moving far away
            manager.updatePlayerPosition(50, 50);
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOAD_QUEUED : "Chunk must be UNLOAD_QUEUED";

            manager.rebuildSingleMesh(pos);
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOAD_QUEUED : "Status must remain UNLOAD_QUEUED";
            assert manager.getChunkMesh(pos) == null : "No mesh must be published for unloading chunk";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [E2.1] Publishing a chunk while cardinal neighbors are still GENERATING holds it in
     * pendingStreaming (zero premature builds) until the last neighbor finishes, then submits
     * exactly 1 mesh job with zero retries and zero stale discards.
     */
    private static void testE2StreamingNeighborBurstCoalescesToSingleJob() throws Exception {
        System.out.print("[E2.1] Streaming neighbor burst coalesces into single mesh job... ");

        ChunkPos center = new ChunkPos(10, 10);
        ChunkPos east = new ChunkPos(11, 10);
        ChunkPos west = new ChunkPos(9, 10);
        ChunkPos south = new ChunkPos(10, 11);
        ChunkPos north = new ChunkPos(10, 9);
        ChunkPos[] neighbors = {west, south, north, east};

        CountDownLatch centerGate = new CountDownLatch(1);
        CountDownLatch releaseNeighbors = new CountDownLatch(1);
        CountDownLatch eastStarted = new CountDownLatch(1);
        CountDownLatch releaseEast = new CountDownLatch(1);
        AtomicInteger scheduledJobs = new AtomicInteger(0);
        AtomicInteger buildAttempts = new AtomicInteger(0);
        AtomicInteger staleDiscards = new AtomicInteger(0);
        AtomicInteger coalesced = new AtomicInteger(0);

        ChunkPersistence dummy = new ChunkPersistence(null, WorldBounds.DEFAULT);
        ChunkGenerator gen = new ChunkGenerator(42L, dummy, WorldBounds.DEFAULT) {
            @Override
            public Chunk generateChunk(ChunkPos pos) {
                if (pos.equals(east)) {
                    eastStarted.countDown();
                    awaitQuietly(releaseEast);
                } else if (pos.equals(west) || pos.equals(south) || pos.equals(north)) {
                    awaitQuietly(releaseNeighbors);
                }
                Chunk c = new Chunk(pos.x(), pos.z());
                c.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
                return c;
            }
        };

        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT, gen);
        manager.getMesher().setCoalesceWaitMillis(5000); // Pure readiness test (never fire deadline)
        manager.getMesher().setMetrics(new PipelineMetrics() {
            @Override public void recordMeshScheduled() { scheduledJobs.incrementAndGet(); }
            @Override public void recordMeshBuildAttempt(double ms) { buildAttempts.incrementAndGet(); }
            @Override public void recordMeshStaleDiscard() { staleDiscards.incrementAndGet(); }
            @Override public void recordMeshCoalesced() { coalesced.incrementAndGet(); }
        });

        ExecutorService singleExec = Executors.newSingleThreadExecutor();
        try {
            // Prepare center as GENERATED while all 4 cardinal neighbors are QUEUED
            Chunk centerChunk = new Chunk(10, 10);
            centerChunk.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(center, centerChunk);

            java.util.concurrent.ConcurrentMap<ChunkPos, ChunkStatus> statusField = reflectStatuses(manager);
            for (ChunkPos n : neighbors) {
                statusField.put(n, ChunkStatus.QUEUED);
            }

            // Notify center published -> must stay deferred (0 scheduled jobs!)
            manager.getMesher().notifyChunkPublished(center, manager, singleExec);
            assert scheduledJobs.get() == 0 : "Center must wait while cardinal neighbors are QUEUED";
            assert manager.getMesher().getPendingStreamingCount() == 1 : "Center must be held in pendingStreaming";

            // Repeated notifications while neighbors finish must coalesce center (never schedule center prematurely!)
            for (int i = 0; i < 3; i++) {
                ChunkPos n = neighbors[i];
                Chunk nc = new Chunk(n.x(), n.z());
                nc.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
                statusField.put(n, ChunkStatus.GENERATING);
                assert manager.publishGeneratedChunk(n, nc);
                manager.getMesher().notifyChunkPublished(n, manager, singleExec);
                assert manager.getChunkStatus(center) == ChunkStatus.GENERATED
                        : "Center must NOT enter MESHING until final neighbor (east) finishes";
                assert manager.getMesher().getPendingStreamingCount() >= 1 : "Center must remain coalesced while east is still QUEUED";
            }
            assert coalesced.get() >= 2 : "Expected repeated neighbor arrivals to coalesce";
            assert manager.getChunkStatus(center) == ChunkStatus.GENERATED
                    : "Center must still wait for final neighbor (east)";
            int scheduledBeforeEast = scheduledJobs.get();

            // Publish final neighbor (east) -> center unblocks and schedules ONCE alongside east
            Chunk ec = new Chunk(east.x(), east.z());
            ec.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            statusField.put(east, ChunkStatus.GENERATING);
            assert manager.publishGeneratedChunk(east, ec);
            manager.getMesher().notifyChunkPublished(east, manager, singleExec);

            singleExec.submit(centerGate::countDown);
            assert centerGate.await(5, TimeUnit.SECONDS) : "Mesh executor failed to drain";

            assert scheduledJobs.get() - scheduledBeforeEast == 2
                    : "Expected east + center to schedule once each, got " + (scheduledJobs.get() - scheduledBeforeEast);

            assert manager.getMesher().getPendingStreamingCount() == 0 : "All ready chunks must drain";
            assert manager.getChunkStatus(center) == ChunkStatus.MESHED : "Center must finish MESHED";
            assert staleDiscards.get() == 0 : "Expected zero stale discards for coalesced burst, got " + staleDiscards.get();
            assert buildAttempts.get() == scheduledJobs.get() : "Every scheduled job should execute exactly once";
            assert manager.getChunkMesh(center) != null && manager.getChunkMesh(center).getTotalBytes() > 0;
        } finally {
            releaseNeighbors.countDown();
            releaseEast.countDown();
            singleExec.shutdownNow();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [E2.2] Anti-starvation deadline ensures a pending streaming chunk is never trapped
     * indefinitely if a cardinal neighbor remains QUEUED/GENERATING.
     */
    private static void testE2AntiStarvationDeadlinePromotesPendingChunk() throws Exception {
        System.out.print("[E2.2] Anti-starvation deadline promotes pending chunk... ");

        ChunkPos center = new ChunkPos(12, 12);
        ChunkPos stuckNeighbor = new ChunkPos(13, 12);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        ExecutorService singleExec = Executors.newSingleThreadExecutor();
        try {
            Chunk c = new Chunk(12, 12);
            c.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(center, c);
            reflectStatuses(manager).put(stuckNeighbor, ChunkStatus.QUEUED);

            manager.getMesher().setCoalesceWaitMillis(25);
            manager.getMesher().notifyChunkPublished(center, manager, singleExec);
            assert manager.getMesher().getPendingStreamingCount() == 1 : "Must initially defer on QUEUED neighbor";

            // Wait just past the explicit 25ms anti-starvation threshold and drain
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(40);
            while (System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            int promoted = manager.getMesher().drainReadyStreamingMeshes(manager, singleExec);
            assert promoted == 1 : "Expired pending chunk must be promoted (got " + promoted + ")";

            CountDownLatch drained = new CountDownLatch(1);
            singleExec.submit(drained::countDown);
            assert drained.await(5, TimeUnit.SECONDS);
            assert manager.getChunkStatus(center) == ChunkStatus.MESHED : "Promoted chunk must mesh cleanly";
        } finally {
            singleExec.shutdownNow();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [E2.3] A queued streaming mesh job whose chunk transitions to UNLOAD_QUEUED before
     * worker execution must abort at the early lifecycle gate with ZERO buildMesh() calls.
     */
    private static void testE2QueuedUnloadCancelsBeforeBuildMesh() throws Exception {
        System.out.print("[E2.3] Queued unload cancels before buildMesh()... ");

        ChunkPos pos = new ChunkPos(15, 15);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        ExecutorService singleExec = Executors.newSingleThreadExecutor();
        AtomicInteger buildAttempts = new AtomicInteger(0);
        AtomicInteger cancelledOutcomes = new AtomicInteger(0);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);

        manager.getMesher().setMetrics(new PipelineMetrics() {
            @Override public void recordMeshBuildAttempt(double ms) { buildAttempts.incrementAndGet(); }
            @Override public void recordMeshEndToEnd(double ms, MeshOutcome outcome) {
                if (outcome == MeshOutcome.CANCELLED) cancelledOutcomes.incrementAndGet();
            }
        });

        try {
            Chunk c = new Chunk(15, 15);
            c.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(pos, c);

            // Park the single worker thread so the mesh job sits in the queue
            singleExec.submit(() -> {
                blockerEntered.countDown();
                awaitQuietly(releaseBlocker);
            });
            assert blockerEntered.await(5, TimeUnit.SECONDS);

            // Queue mesh job, then mark chunk UNLOAD_QUEUED before worker executes it
            assert manager.getMesher().scheduleMeshRebuild(pos, manager, singleExec);
            reflectStatuses(manager).put(pos, ChunkStatus.UNLOAD_QUEUED);

            // Release blocker and wait for mesh job to exit
            releaseBlocker.countDown();
            CountDownLatch drained = new CountDownLatch(1);
            singleExec.submit(drained::countDown);
            assert drained.await(5, TimeUnit.SECONDS);

            assert buildAttempts.get() == 0 : "Unloading chunk must NEVER execute buildMesh(), got " + buildAttempts.get();
            assert cancelledOutcomes.get() == 1 : "Expected 1 CANCELLED outcome, got " + cancelledOutcomes.get();
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOAD_QUEUED : "Status must remain UNLOAD_QUEUED";
            assert manager.getChunkMesh(pos) == null : "No mesh may be published for unloading chunk";
        } finally {
            releaseBlocker.countDown();
            singleExec.shutdownNow();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [E2.4] Multi-threaded burst of invalidations during an active mesh build coalesces into
     * 1 worker task, preserves every invalidation, and publishes geometry bit-equivalent to
     * a clean build of the final chunk state.
     */
    private static void testE2MultiThreadedInvalidationPreservesFinalGeometry() throws Exception {
        System.out.print("[E2.4] Multi-threaded invalidation preserves final geometry... ");

        ChunkPos pos = new ChunkPos(16, 16);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        CountDownLatch firstSnapEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstSnap = new CountDownLatch(1);
        AtomicInteger scheduled = new AtomicInteger(0);
        AtomicInteger coalesced = new AtomicInteger(0);
        AtomicInteger snapCount = new AtomicInteger(0);

        manager.getMesher().setMetrics(new PipelineMetrics() {
            @Override public void recordMeshScheduled() { scheduled.incrementAndGet(); }
            @Override public void recordMeshCoalesced() { coalesced.incrementAndGet(); }
        });

        try {
            Chunk c = new Chunk(16, 16) {
                @Override
                public VoxelSnapshot createSnapshot() {
                    if (snapCount.getAndIncrement() == 0) {
                        firstSnapEntered.countDown();
                        awaitQuietly(releaseFirstSnap);
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, c);

            assert manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutor());
            assert firstSnapEntered.await(5, TimeUnit.SECONDS);

            // 6 threads simultaneously mutate distinct coordinates and schedule rebuilds
            int threads = 6;
            CyclicBarrier barrier = new CyclicBarrier(threads);
            ExecutorService callers = Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> fs = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    final int idx = i;
                    fs.add(callers.submit(() -> {
                        try { barrier.await(5, TimeUnit.SECONDS); } catch (Exception ignored) {}
                        c.setBlockState(2 + idx * 2, 64, 8, Blocks.STONE.getDefaultState());
                        manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutor());
                    }));
                }
                for (Future<?> f : fs) f.get(5, TimeUnit.SECONDS);
            } finally {
                callers.shutdownNow();
            }

            assert scheduled.get() == 1 : "Expected exactly 1 scheduled worker task, got " + scheduled.get();
            assert coalesced.get() == threads : "Expected all " + threads + " overlapping requests coalesced, got " + coalesced.get();

            releaseFirstSnap.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (manager.getChunkStatus(pos) != ChunkStatus.MESHED && System.currentTimeMillis() < deadline) {
                Thread.onSpinWait();
            }

            ChunkMeshBuilder.MeshData published = manager.getChunkMesh(pos);
            ChunkMeshBuilder.MeshData expected = ChunkMeshBuilder.buildMesh(ChunkNeighborhood.of(c, manager));
            assert published != null : "Final mesh must be published";
            assert java.util.Arrays.equals(expected.solidVertices, published.solidVertices)
                    && java.util.Arrays.equals(expected.solidIndices, published.solidIndices)
                    : "Published mesh does not match final mutated chunk geometry";
        } finally {
            releaseFirstSnap.countDown();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [E2.5] Upload queue deduplicates uploads (updating byteSize in-place) and unloads,
     * cancels superseded pending uploads in O(1) on queueUnload, and cleanly serves reload uploads.
     */
    private static void testE2UploadQueueDeduplicationAndUnloadCancellation() {
        System.out.print("[E2.5] ChunkUploadQueue deduplication & unload cancellation... ");

        ChunkUploadQueue q = new ChunkUploadQueue(8, 1024 * 1024);
        ChunkPos p1 = new ChunkPos(1, 2);
        ChunkPos p2 = new ChunkPos(2, 2);

        q.queueUpload(p1, 100);
        q.queueUpload(p1, 450); // Supersedes byte size without adding a duplicate entry
        q.queueUpload(p2, 200);
        assert q.getPendingUploadCount() == 2 : "Expected 2 deduplicated upload entries, got " + q.getPendingUploadCount();

        // Unload p1 cancels p1's pending upload and deduplicates repeated unloads
        q.queueUnload(p1);
        q.queueUnload(p1);
        assert q.getPendingUploadCount() == 1 : "queueUnload must cancel pending upload for p1";
        assert q.getPendingUnloadCount() == 1 : "queueUnload must deduplicate repeated p1 unloads";
        assert p1.equals(q.pollUnload()) && q.pollUnload() == null;

        // Reload p1 and queue new upload -> poll skips cancelled ghost and yields latest p2 + reloaded p1
        q.queueUpload(p1, 900);
        ChunkUploadQueue.UploadTask first = q.pollUploadTask();
        ChunkUploadQueue.UploadTask second = q.pollUploadTask();
        assert first != null && first.pos().equals(p2) && first.byteSize() == 200 : "Unexpected first upload: " + first;
        assert second != null && second.pos().equals(p1) && second.byteSize() == 900 : "Unexpected second upload: " + second;
        assert q.pollUploadTask() == null && !q.hasPendingUploads();

        System.out.println("PASSED");
    }

    /**
     * [E2.6] processGpuUploads() and markGpuLoaded() must never upload or resurrect an UNLOAD_QUEUED chunk.
     */
    private static void testE2ProcessGpuUploadsSkipsUnloadingChunks() throws Exception {
        System.out.print("[E2.6] processGpuUploads skips UNLOAD_QUEUED chunks... ");

        ChunkPos pos = new ChunkPos(20, 20);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            Chunk c = new Chunk(20, 20);
            c.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(pos, c);
            manager.getMesher().meshChunk(pos, manager);
            assert manager.getChunkMesh(pos) != null;

            // Simulate unload queued after upload task was already added (without calling queueUnload directly)
            reflectStatuses(manager).put(pos, ChunkStatus.UNLOAD_QUEUED);
            int uploaded = manager.processGpuUploads(null);
            assert uploaded == 0 : "UNLOAD_QUEUED chunk must not be uploaded, got " + uploaded;
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOAD_QUEUED : "Status must remain UNLOAD_QUEUED";

            manager.markGpuLoaded(pos);
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOAD_QUEUED : "markGpuLoaded must never overwrite UNLOAD_QUEUED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    @SuppressWarnings("unchecked")
    private static java.util.concurrent.ConcurrentMap<ChunkPos, ChunkStatus> reflectStatuses(ChunkManager manager) throws Exception {
        java.lang.reflect.Field f = ChunkManager.class.getDeclaredField("chunkStatuses");
        f.setAccessible(true);
        return (java.util.concurrent.ConcurrentMap<ChunkPos, ChunkStatus>) f.get(manager);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
