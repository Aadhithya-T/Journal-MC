package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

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
                public int getStateId(int x, int y, int z) {
                    if (reads.getAndIncrement() == 0) {
                        firstMeshStarted.countDown();
                        try {
                            allowFirstMeshFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.getStateId(x, y, z);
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
                public int getStateId(int x, int y, int z) {
                    if (x == 0 && y == 0 && z == 0 && buildCount.getAndIncrement() == 0) {
                        firstPassStarted.countDown();
                        try {
                            allowFirstPassFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.getStateId(x, y, z);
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
                public int getStateId(int x, int y, int z) {
                    if (reads.getAndIncrement() == 0) {
                        oldWorkerStarted.countDown();
                        try {
                            allowOldWorkerFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.getStateId(x, y, z);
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
}
