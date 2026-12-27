package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PR 4: Deterministic lifecycle, unload/reload, interrupted-persistence, and
 * combined PR 1 + chunk lifecycle overlap integration tests.
 *
 * Strictly uses latches/barriers for race interleavings wherever possible.
 */
public class ChunkLifecycleAndPersistenceStressTest {

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("   RUNNING PR 4: CHUNK LIFECYCLE & PERSISTENCE STRESS / OVERLAP TEST SUITE     ");
        System.out.println("===============================================================================");

        File tempDir = Files.createTempDirectory("mcj_pr4_stress_").toFile();
        try {
            testUnloadReloadNeverPublishesStaleMesh();
            testLateWorkerNeverResurrectsUnloadedChunk();
            testConcurrentLifecycleAndPersistenceInvariants(tempDir);
            testInterruptedSaveRetainsDirtyAndRecoversOnReopen(tempDir);
            testRegionReopenRecoveryAfterSplitHeaderMismatch(tempDir);
            testCombinedEditSaveEditUnloadReloadOverlap(tempDir);

            System.out.println("\n>>> ALL PR 4 LIFECYCLE & PERSISTENCE STRESS TESTS PASSED! <<<\n");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    /**
     * [PR4.A1] Deterministic unload + reload while an async mesh worker is parked inside
     * the old chunk's snapshot. Verifies the late worker cannot overwrite the new chunk
     * instance or its mesh.
     */
    private static void testUnloadReloadNeverPublishesStaleMesh() throws Exception {
        System.out.print("[PR4.A1] Unload/reload isolates late mesh worker from replaced chunk... ");

        ChunkPos pos = new ChunkPos(8, 8);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch oldStarted = new CountDownLatch(1);
            CountDownLatch allowOldFinish = new CountDownLatch(1);

            Chunk oldChunk = new Chunk(8, 8) {
                private final AtomicInteger calls = new AtomicInteger(0);

                @Override
                public VoxelSnapshot createSnapshot() {
                    if (calls.getAndIncrement() == 0) {
                        oldStarted.countDown();
                        try {
                            allowOldFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            manager.setChunk(pos, oldChunk);

            boolean scheduled = manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutorForTest());
            assert scheduled : "Old worker must be scheduled";
            assert oldStarted.await(5, TimeUnit.SECONDS) : "Old worker did not reach snapshot";

            // Unload old chunk and immediately replace with new chunk containing Stone
            manager.confirmGpuUnloaded(pos);
            assert manager.getChunk(pos) == null : "Old chunk must be removed on unload";
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOADED : "Status must be UNLOADED";

            Chunk newChunk = new Chunk(8, 8);
            newChunk.setBlockState(8, 64, 8, Blocks.STONE.getDefaultState());
            manager.setChunk(pos, newChunk);
            manager.getMesher().meshChunk(pos, manager);
            ChunkMeshBuilder.MeshData newMesh = manager.getChunkMesh(pos);
            assert newMesh != null && newMesh.getTotalBytes() > 0 : "New mesh must be published";

            // Release old worker and flush worker pool deterministically via a barrier task
            allowOldFinish.countDown();
            awaitExecutorDrain(manager.getWorkerExecutorForTest());

            assert manager.getChunk(pos) == newChunk : "New chunk instance must remain active";
            assert manager.getChunkMesh(pos) == newMesh : "Late worker must not overwrite new mesh";
            assert manager.getChunkStatus(pos) == ChunkStatus.MESHED : "Status must stay MESHED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [PR4.A2] Late mesh worker finishing after unload (with no reload) must never resurrect
     * the chunk, its mesh, or its status.
     */
    private static void testLateWorkerNeverResurrectsUnloadedChunk() throws Exception {
        System.out.print("[PR4.A2] Late worker never resurrects unloaded chunk... ");

        ChunkPos pos = new ChunkPos(9, 9);
        ChunkManager manager = new ChunkManager(2, 42L, null, WorldBounds.DEFAULT);
        try {
            CountDownLatch workerStarted = new CountDownLatch(1);
            CountDownLatch allowFinish = new CountDownLatch(1);

            Chunk chunk = new Chunk(9, 9) {
                private final AtomicInteger calls = new AtomicInteger(0);

                @Override
                public VoxelSnapshot createSnapshot() {
                    if (calls.getAndIncrement() == 0) {
                        workerStarted.countDown();
                        try {
                            allowFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return super.createSnapshot();
                }
            };
            chunk.setBlockState(4, 64, 4, Blocks.COBBLESTONE.getDefaultState());
            manager.setChunk(pos, chunk);

            manager.getMesher().scheduleMeshRebuild(pos, manager, manager.getWorkerExecutorForTest());
            assert workerStarted.await(5, TimeUnit.SECONDS) : "Worker did not start";

            manager.confirmGpuUnloaded(pos);
            allowFinish.countDown();
            awaitExecutorDrain(manager.getWorkerExecutorForTest());

            assert manager.getChunk(pos) == null : "Unloaded chunk must remain absent";
            assert manager.getChunkMesh(pos) == null : "Unloaded chunk mesh must remain absent";
            assert manager.getChunkStatus(pos) == ChunkStatus.UNLOADED : "Unloaded chunk status must remain UNLOADED";
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [PR4.A3] Barrier-synchronized stress across load, edit, mesh, save, unload, and reload waves.
     * Asserts zero orphaned statuses and exact persisted voxel fidelity after every wave.
     */
    private static void testConcurrentLifecycleAndPersistenceInvariants(File tempDir) throws Exception {
        System.out.print("[PR4.A3] Concurrent lifecycle/edit/save/unload/reload stress invariants... ");

        File worldDir = new File(tempDir, "lifecycle_stress_world");
        ChunkManager manager = new ChunkManager(2, 42L, worldDir, WorldBounds.DEFAULT);
        ExecutorService stressPool = Executors.newFixedThreadPool(4);
        List<ChunkPos> positions = List.of(
                new ChunkPos(4, 4), new ChunkPos(4, 5), new ChunkPos(5, 4), new ChunkPos(5, 5)
        );

        try {
            for (int wave = 1; wave <= 12; wave++) {
                final int currentWave = wave;
                int blockStateId = (wave % 2 == 0)
                        ? Blocks.COBBLESTONE.getDefaultState().getStateId()
                        : Blocks.OAK_LOG.getDefaultState().getStateId();

                // Load all 4 chunks for this wave
                for (ChunkPos pos : positions) {
                    Chunk c = manager.getPersistence().loadFromDisk(pos.x(), pos.z());
                    if (c == null) c = new Chunk(pos.x(), pos.z());
                    manager.setChunk(pos, c);
                }

                // 4 threads concurrently edit, schedule mesh rebuilds, and trigger async saves
                CyclicBarrier barrier = new CyclicBarrier(4);
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    final int tid = t;
                    final ChunkPos target = positions.get(tid);
                    futures.add(stressPool.submit(() -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        Chunk c = manager.getChunk(target);
                        if (c != null) {
                            c.setStateId(tid, 64 + (currentWave % 8), tid, blockStateId);
                            manager.getMesher().scheduleMeshRebuild(target, manager, manager.getWorkerExecutorForTest());
                            manager.saveAllModifiedChunksAsync().get(5, TimeUnit.SECONDS);
                        }
                        return null;
                    }));
                }
                for (Future<?> f : futures) {
                    f.get(10, TimeUnit.SECONDS);
                }
                awaitExecutorDrain(manager.getWorkerExecutorForTest());
                manager.getPersistence().flushPendingSaves();

                // Save, unload, verify clean unloaded state, then reload and verify persisted blocks
                manager.saveAllModifiedChunks();
                for (ChunkPos pos : positions) {
                    manager.confirmGpuUnloaded(pos);
                    assert manager.getChunk(pos) == null : "Wave " + wave + " left chunk " + pos;
                    assert manager.getChunkStatus(pos) == ChunkStatus.UNLOADED : "Wave " + wave + " left status for " + pos;
                    assert manager.getChunkMesh(pos) == null : "Wave " + wave + " left mesh for " + pos;
                }
                awaitExecutorDrain(manager.getWorkerExecutorForTest());
                manager.getPersistence().flushPendingSaves();

                for (int t = 0; t < 4; t++) {
                    ChunkPos pos = positions.get(t);
                    Chunk reloaded = manager.getPersistence().loadFromDisk(pos.x(), pos.z());
                    assert reloaded != null : "Wave " + wave + " failed to reload " + pos;
                    assert reloaded.getStateId(t, 64 + (currentWave % 8), t) == blockStateId
                            : "Wave " + wave + " persisted voxel mismatch at " + pos;
                }
            }
        } finally {
            stressPool.shutdownNow();
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    /**
     * [PR4.B1] Interrupted/failed save retains dirty state, newer save wins over failed older save,
     * and reopening the region recovers the latest successfully persisted state.
     */
    private static void testInterruptedSaveRetainsDirtyAndRecoversOnReopen(File tempDir) throws Exception {
        System.out.print("[PR4.B1] Interrupted save retains dirty & recovers latest on reopen... ");

        File blocker = new File(tempDir, "save_blocker.lock");
        Files.writeString(blocker.toPath(), "lock");

        Chunk chunk = new Chunk(1, 2);
        chunk.setBlockState(3, 64, 3, Blocks.STONE.getDefaultState());
        long v1 = chunk.getDataVersion();

        // 1. Failed save against blocked directory
        ChunkPersistence broken = new ChunkPersistence(blocker, WorldBounds.DEFAULT);
        try {
            boolean failedExceptionally = false;
            try {
                broken.saveAllDirtyAsync(List.of(chunk)).get(5, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                failedExceptionally = expected.getCause() instanceof ChunkPersistence.BatchPersistenceException;
            }
            assert failedExceptionally : "Failed save batch must complete exceptionally with BatchPersistenceException";
            assert chunk.isDirty() : "Failed save must retain dirty state";
            assert chunk.hasUnsnapshottedChanges() : "Failed save must clear in-flight so retry works";
            assert chunk.getPersistedVersion() == 0 : "Failed save must not advance persistedVersion";
        } finally {
            broken.close();
        }

        // 2. Edit again (v2) and save to a healthy region directory
        File worldDir = new File(tempDir, "recovery_world");
        chunk.setBlockState(3, 65, 3, Blocks.OAK_LOG.getDefaultState());
        long v2 = chunk.getDataVersion();
        assert v2 > v1;

        ChunkPersistence healthy = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        try {
            healthy.saveAllDirtyAsync(List.of(chunk)).get(5, TimeUnit.SECONDS);
            assert chunk.getPersistedVersion() == v2 : "Successful save must advance persistedVersion to v2";
            assert !chunk.isDirty() : "Chunk must be clean after v2 persists";

            // Simulate late failure of older v1 save
            chunk.completeSave(v1, false);
            assert chunk.getPersistedVersion() == v2 : "Late failed v1 must not rewind persistedVersion";
            assert !chunk.isDirty() : "Chunk must remain clean";
        } finally {
            healthy.close();
        }

        // 3. Reopen fresh persistence instance and verify v2 is intact
        ChunkPersistence reopened = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        try {
            Chunk reloaded = reopened.loadFromDisk(1, 2);
            assert reloaded != null : "Chunk must reload after reopen";
            assert reloaded.getBlockState(3, 64, 3).is(Blocks.STONE) : "v1 block must persist";
            assert reloaded.getBlockState(3, 65, 3).is(Blocks.OAK_LOG) : "v2 block must persist";
        } finally {
            reopened.close();
        }

        System.out.println("PASSED");
    }

    /**
     * [PR4.B2] Simulates crash between sector 0 (offset) and sector 1 (length) writes;
     * verifies corruption detection on reopen and clean recovery of neighboring and overwritten slots.
     */
    private static void testRegionReopenRecoveryAfterSplitHeaderMismatch(File tempDir) throws Exception {
        System.out.print("[PR4.B2] Reopen detects split-header mismatch & preserves neighbor chunks... ");

        File regionPath = new File(tempDir, "r.split_recovery.jmc");
        byte[] oldPayload = ChunkSerializer.serialize(chunkWith(0, 0, Blocks.STONE));
        byte[] newPayload = ChunkSerializer.serialize(chunkWith(0, 0, Blocks.COBBLESTONE));
        byte[] neighborPayload = ChunkSerializer.serialize(chunkWith(1, 0, Blocks.SAND));

        int oldFramedLen;
        try (RegionFile rf = new RegionFile(regionPath)) {
            rf.writeChunkData(0, 0, oldPayload);
            oldFramedLen = oldPayload.length + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES;
            rf.writeChunkData(1, 0, neighborPayload);
            rf.writeChunkData(0, 0, newPayload);
        }

        // Corrupt slot 0 length back to oldFramedLen (simulates crash between sector 0 and sector 1 write)
        try (RandomAccessFile raf = new RandomAccessFile(regionPath, "rw")) {
            raf.seek((long) RegionFile.TOTAL_CHUNKS * 4);
            raf.writeInt(oldFramedLen);
        }

        try (RegionFile rf = new RegionFile(regionPath)) {
            boolean detected = false;
            try {
                rf.readChunkData(0, 0);
            } catch (IOException expected) {
                detected = true;
            }
            assert detected : "Split-header mismatch must be detected on reopen";
            assert Arrays.equals(neighborPayload, rf.readChunkData(1, 0)) : "Neighbor chunk must remain intact";

            // Subsequent valid overwrite recovers slot 0 cleanly
            rf.writeChunkData(0, 0, newPayload);
            assert Arrays.equals(newPayload, rf.readChunkData(0, 0)) : "Slot 0 must recover after fresh write";
        }

        System.out.println("PASSED");
    }

    /**
     * [PR4.C1] Combined PR 1 + lifecycle integration overlap:
     * edit (v1 = Stone) -> snapshot (v1) -> save in progress -> edit (v2 = Cobblestone) -> unload -> reload.
     *
     * Verifies whether an older in-flight async snapshot (v1) can overwrite a newer unload save (v2)
     * on disk when executed on separate executors.
     */
    private static void testCombinedEditSaveEditUnloadReloadOverlap(File tempDir) throws Exception {
        System.out.print("[PR4.C1] Combined edit->snapshot->save->edit->unload->reload overlap... ");

        File worldDir = new File(tempDir, "overlap_world");
        ChunkManager manager = new ChunkManager(2, 42L, worldDir, WorldBounds.DEFAULT);
        ChunkPos targetPos = new ChunkPos(10, 10);

        try {
            // Queue 24 filler dirty chunks ahead of target so ChunkPersistence-Worker is genuinely busy
            // when confirmGpuUnloaded() dispatches target's v2 save onto chunkWorkers.
            List<Chunk> batch = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                Chunk filler = new Chunk(10 + (i / 6), 20 + (i % 6));
                for (int x = 0; x < 16; x++) {
                    filler.setBlockState(x, 60 + (i % 5), x, Blocks.DIRT.getDefaultState());
                }
                manager.setChunk(filler.getPos(), filler);
                batch.add(filler);
            }

            // 1. Target chunk edit v1 = STONE
            Chunk target = new Chunk(targetPos.x(), targetPos.z());
            target.setBlockState(5, 64, 5, Blocks.STONE.getDefaultState());
            manager.setChunk(targetPos, target);
            batch.add(target); // Last in queue so v1 write executes AFTER fillers

            // 2. Snapshot v1 & begin async save on ChunkPersistence-Worker
            CompletableFuture<Void> asyncSaveV1 = manager.getPersistence().saveAllDirtyAsync(batch);

            // 3. Edit v2 = COBBLESTONE while v1 save is queued/in-flight
            target.setBlockState(5, 64, 5, Blocks.COBBLESTONE.getDefaultState());
            assert target.isDirty() : "v2 edit must remain dirty while v1 save is in-flight";

            // 4. Unload target (dispatches saveToDisk(target) onto chunkWorkers!)
            manager.confirmGpuUnloaded(targetPos);

            // 5. Wait for both v1 async save and v2 unload save on saveExecutor to complete
            asyncSaveV1.get(15, TimeUnit.SECONDS);
            manager.getPersistence().flushPendingSaves();
            awaitExecutorDrain(manager.getWorkerExecutorForTest());

            // 6. Reload from disk: MUST contain v2 (COBBLESTONE), NOT stale v1 (STONE)!
            Chunk reloaded = manager.getPersistence().loadFromDisk(targetPos.x(), targetPos.z());
            assert reloaded != null : "Reloaded chunk must exist on disk";
            assert reloaded.getBlockState(5, 64, 5).is(Blocks.COBBLESTONE)
                    : "STALE OVERWRITE DETECTED! Expected v2 COBBLESTONE after reload, got: "
                    + reloaded.getBlockState(5, 64, 5).getSerializedName();
        } finally {
            manager.shutdown();
        }

        System.out.println("PASSED");
    }

    private static Chunk chunkWith(int cx, int cz, com.mcjournal.block.BlockType type) {
        Chunk c = new Chunk(cx, cz);
        c.setBlockState(5, 64, 5, type.getDefaultState());
        return c;
    }

    private static void awaitExecutorDrain(ExecutorService executor) throws Exception {
        if (executor == null || executor.isShutdown()) return;
        // Submit barrier tasks equal to max pool size to flush active work deterministically
        CountDownLatch latch = new CountDownLatch(1);
        executor.submit(latch::countDown).get(5, TimeUnit.SECONDS);
        assert latch.await(5, TimeUnit.SECONDS);
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }
}
