package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Deterministic regression tests for PR 1:
 * 1. Defensive voxel-array isolation (constructor, getStateIds, getBlockStates, createSnapshot)
 * 2. ChunkGenerator delta application updates dataVersion, meshRevision, and dirty state
 * 3. Concurrent edit between snapshot capture and save acknowledgement never loses data
 * 4. Overlapping saves: failed older save never rewinds persistedVersion past newer success
 * 5. Failed save clears in-flight tracking without touching persistedVersion
 * 6. ChunkNeighborhood captures an isolated snapshot unaffected by subsequent chunk mutations
 */
public class ChunkSnapshotAndPersistenceRaceTest {

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("   RUNNING PR 1: CHUNK SNAPSHOT & PERSISTENCE DIRTY-FLAG RACE TEST SUITE       ");
        System.out.println("===============================================================================");

        File tempDir = Files.createTempDirectory("mcj_pr1_snapshot_").toFile();
        try {
            testDefensiveVoxelArrayIsolation();
            testChunkGeneratorDeltaTracksVersions();
            testConcurrentEditDuringAsyncSaveIsNotLost(tempDir);
            testOverlappingSavesFailedOlderDoesNotRewindNewer();
            testFailedSaveLeavesDirtyAndAllowsRetry(tempDir);
            testNeighborhoodSnapshotIsIsolatedFromLaterEdits();

            System.out.println("\n>>> ALL PR 1 SNAPSHOT & PERSISTENCE RACE TESTS PASSED! <<<\n");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    private static void testDefensiveVoxelArrayIsolation() {
        System.out.print("[PR1.1] Defensive voxel-array isolation on constructor and getters... ");

        short stoneId = (short) Blocks.STONE.getDefaultState().getStateId();
        short dirtId = (short) Blocks.DIRT.getDefaultState().getStateId();

        short[] input = new short[Chunk.TOTAL_VOXELS];
        input[Chunk.getIndex(2, 10, 3)] = stoneId;

        Chunk chunk = new Chunk(0, 0, input);
        // Mutating caller's constructor array must NOT leak into the chunk
        input[Chunk.getIndex(2, 10, 3)] = dirtId;
        assert chunk.getStateId(2, 10, 3) == stoneId : "Constructor must defensively copy input array";

        // Mutating getStateIds() return value must NOT affect chunk
        short[] copy1 = chunk.getStateIds();
        copy1[Chunk.getIndex(2, 10, 3)] = dirtId;
        assert chunk.getStateId(2, 10, 3) == stoneId : "getStateIds() must return a defensive copy";

        // Mutating getBlockStates() return value must NOT affect chunk
        short[] copy2 = chunk.getBlockStates();
        copy2[Chunk.getIndex(2, 10, 3)] = dirtId;
        assert chunk.getStateId(2, 10, 3) == stoneId : "getBlockStates() must return a defensive copy";

        // Mutating createSnapshot().stateIds() must NOT affect chunk OR the snapshot itself
        Chunk.VoxelSnapshot snap = chunk.createSnapshot();
        snap.stateIds()[Chunk.getIndex(2, 10, 3)] = dirtId;
        assert chunk.getStateId(2, 10, 3) == stoneId : "createSnapshot() must not mutate live chunk";
        assert snap.getStateId(2, 10, 3) == stoneId : "Mutating snap.stateIds() must not mutate VoxelSnapshot";
        assert chunk.getDataVersion() == 0 : "Read copies must not bump dataVersion";

        System.out.println("PASSED");
    }

    private static void testChunkGeneratorDeltaTracksVersions() {
        System.out.print("[PR1.2] ChunkGenerator delta overlay updates dataVersion & meshRevision... ");

        ChunkPersistence persistence = new ChunkPersistence(null, WorldBounds.DEFAULT);
        ChunkGenerator generator = new ChunkGenerator(42L, persistence, WorldBounds.DEFAULT);
        ChunkPos pos = new ChunkPos(1, 1);

        int idx = Chunk.getIndex(4, 64, 4);
        generator.registerDelta(pos, idx, Blocks.COBBLESTONE.getDefaultState());

        Chunk generated = generator.generateChunk(pos);
        assert generated.getStateIdAtIndex(idx) == Blocks.COBBLESTONE.getDefaultState().getStateId()
                : "Delta block must be applied";
        assert generated.isDirty() : "Chunk with applied delta must be dirty";
        assert generated.getDataVersion() >= 1 : "Delta must advance dataVersion";
        assert generated.getMeshRevision() >= 1 : "Delta must advance meshRevision";

        persistence.close();
        System.out.println("PASSED");
    }

    private static void testConcurrentEditDuringAsyncSaveIsNotLost(File tempDir) throws Exception {
        System.out.print("[PR1.3] Concurrent edit during async save remains dirty & persists... ");

        File worldDir = new File(tempDir, "concurrent_save");
        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);

        try {
            CountDownLatch snapshotCaptured = new CountDownLatch(1);
            CountDownLatch allowBeginSave = new CountDownLatch(1);

            Chunk racedChunk = new Chunk(0, 0) {
                @Override
                public boolean beginSave(long version) {
                    snapshotCaptured.countDown();
                    try {
                        allowBeginSave.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return super.beginSave(version);
                }
            };
            // Edit 1 (to be captured in save #1)
            racedChunk.setBlockState(1, 64, 1, Blocks.STONE.getDefaultState());

            // Start async save #1 on a separate caller thread
            CompletableFuture<CompletableFuture<Void>> saveTask1 = CompletableFuture.supplyAsync(
                    () -> persistence.saveAllDirtyAsync(List.of(racedChunk)));

            assert snapshotCaptured.await(5, TimeUnit.SECONDS) : "saveAllDirtyAsync did not reach beginSave";

            // Edit 2 happens AFTER snapshot #1 was taken, BEFORE save #1 completes
            racedChunk.setBlockState(2, 64, 2, Blocks.OAK_LOG.getDefaultState());
            allowBeginSave.countDown();

            CompletableFuture<Void> diskWrite1 = saveTask1.get(5, TimeUnit.SECONDS);
            diskWrite1.get(5, TimeUnit.SECONDS);

            // Edit 2 was NOT in snapshot #1, so chunk MUST remain dirty with unsnapshotted changes
            assert racedChunk.isDirty() : "Chunk edited during async save must remain dirty";
            assert racedChunk.hasUnsnapshottedChanges() : "Edit 2 must be flagged as unsnapshotted";

            // Disk copy after save #1 must contain Edit 1, not lose dirty tracking for Edit 2
            Chunk afterSave1 = persistence.loadFromDisk(0, 0);
            assert afterSave1 != null;
            assert afterSave1.getBlockState(1, 64, 1).is(Blocks.STONE) : "Edit 1 must be saved";
            assert afterSave1.getBlockState(2, 64, 2).isAir() : "Edit 2 happened after snapshot #1";

            // Save #2 must pick up Edit 2 and clear dirty
            persistence.saveAllDirtyAsync(List.of(racedChunk)).get(5, TimeUnit.SECONDS);
            assert !racedChunk.isDirty() : "Chunk must be clean after save #2 persists Edit 2";

            Chunk afterSave2 = persistence.loadFromDisk(0, 0);
            assert afterSave2 != null;
            assert afterSave2.getBlockState(1, 64, 1).is(Blocks.STONE) : "Edit 1 must persist";
            assert afterSave2.getBlockState(2, 64, 2).is(Blocks.OAK_LOG) : "Edit 2 must persist after save #2";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    private static void testOverlappingSavesFailedOlderDoesNotRewindNewer() {
        System.out.print("[PR1.4] Overlapping saves: failed older save never rewinds newer... ");

        Chunk chunk = new Chunk(0, 0);
        chunk.setBlockState(0, 10, 0, Blocks.STONE.getDefaultState());
        long v1 = chunk.getDataVersion();
        assert chunk.beginSave(v1) : "First save of v1 must be accepted";
        assert !chunk.beginSave(v1) : "Duplicate in-flight save of v1 must be rejected";

        chunk.setBlockState(0, 11, 0, Blocks.DIRT.getDefaultState());
        long v2 = chunk.getDataVersion();
        assert v2 > v1;
        assert chunk.beginSave(v2) : "Save of newer v2 must be accepted while v1 is in-flight";

        // v2 completes successfully FIRST
        chunk.completeSave(v2, true);
        assert chunk.getPersistedVersion() == v2 : "persistedVersion must advance to v2";
        assert !chunk.isDirty() : "Chunk must be clean once latest version v2 is persisted";

        // v1 completes LATER with FAILURE -> must NOT rewind persistedVersion or re-dirty chunk!
        chunk.completeSave(v1, false);
        assert chunk.getPersistedVersion() == v2 : "Failed older save must never rewind persistedVersion";
        assert !chunk.isDirty() : "Chunk must stay clean after failed older save";

        // Trying to save v1 again must be rejected since persistedVersion >= v1
        assert !chunk.beginSave(v1) : "Already-superseded version v1 must not start a new save";

        System.out.println("PASSED");
    }

    private static void testFailedSaveLeavesDirtyAndAllowsRetry(File tempDir) throws Exception {
        System.out.print("[PR1.5] Failed save clears in-flight state & keeps chunk dirty for retry... ");

        File blocker = new File(tempDir, "not_a_dir.lock");
        Files.writeString(blocker.toPath(), "lock");
        ChunkPersistence failingPersistence = new ChunkPersistence(blocker, WorldBounds.DEFAULT);
        try {
            Chunk c = new Chunk(0, 0);
            c.setBlockState(3, 40, 3, Blocks.SAND.getDefaultState());
            long v1 = c.getDataVersion();

            boolean failedExceptionally = false;
            try {
                failingPersistence.saveAllDirtyAsync(List.of(c)).get(5, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException expected) {
                failedExceptionally = expected.getCause() instanceof ChunkPersistence.BatchPersistenceException;
            }
            assert failedExceptionally : "Failed async save batch must complete exceptionally with BatchPersistenceException";

            assert c.getPersistedVersion() == 0 : "Failed save must not advance persistedVersion";
            assert c.isDirty() : "Chunk must stay dirty after failed save";
            assert c.hasUnsnapshottedChanges() : "In-flight entry must be cleared so retry can run";
            assert c.beginSave(v1) : "Retrying v1 must be allowed after failure";
            c.completeSave(v1, false);
        } finally {
            failingPersistence.close();
        }

        System.out.println("PASSED");
    }

    private static void testNeighborhoodSnapshotIsIsolatedFromLaterEdits() {
        System.out.print("[PR1.6] ChunkNeighborhood snapshot is isolated from later mutations... ");

        Chunk center = new Chunk(0, 0);
        center.setBlockState(5, 64, 5, Blocks.STONE.getDefaultState());

        ChunkNeighborhood neighborhood = new ChunkNeighborhood(center, null, WorldBounds.DEFAULT);

        // Mutate chunk AFTER neighborhood snapshot was captured
        center.setBlockState(5, 64, 5, Blocks.AIR.getDefaultState());

        assert neighborhood.getBlockState(5, 64, 5).is(Blocks.STONE)
                : "ChunkNeighborhood must keep reading its consistent snapshot after live chunk mutation";
        assert center.getBlockState(5, 64, 5).isAir()
                : "Live chunk must reflect the new edit";

        System.out.println("PASSED");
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
