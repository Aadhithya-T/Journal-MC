package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkPersistence;
import com.mcjournal.ChunkPos;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.Camera;
import com.mcjournal.client.GameSettings;
import com.mcjournal.client.Player;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.client.WorldSession;
import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Comprehensive regression suite covering all five persistence and world identity fixes:
 * <ol>
 *   <li>UUID-based per-world persistence isolation (World A vs World B, colliding names, rename, delete, legacy migration).</li>
 *   <li>Immediate rollback of in-flight save state on executor rejection (single and batch) and duplicate submission awaiting.</li>
 *   <li>Controlled persistence shutdown draining slow tasks past 3s without abandoning writes, and reporting unclean shutdowns.</li>
 *   <li>Consistent failure propagation across async and sync persistence APIs (exceptional completion with failed chunk list).</li>
 *   <li>Unified save lifecycle &amp; version ordering across synchronous {@code saveToDisk()} and asynchronous saves.</li>
 * </ol>
 */
public class WorldIdentityAndPersistenceIntegrityTest {

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("   RUNNING WORLD IDENTITY & PERSISTENCE INTEGRITY TEST SUITE                   ");
        System.out.println("===============================================================================");

        File tempDir = Files.createTempDirectory("mcj_persistence_integrity_").toFile();
        try {
            testPerWorldUuidIsolationAndLifecycle(tempDir);
            testExecutorRejectionRollsBackInFlightState(tempDir);
            testDuplicateSubmissionAwaitsExistingInFlightSave(tempDir);
            testControlledShutdownDrainsSlowWritesBeyondThreeSeconds(tempDir);
            testShutdownReportsUncleanOnFailureAndTimeout(tempDir);
            testConsistentFailurePropagationAcrossApis(tempDir);
            testSyncSaveObeysBeginSaveAndVersionOrdering(tempDir);
            testReentrantPersistenceWorkerCallRejectedWithoutDeadlock(tempDir);
            testFatalErrorIsRethrownAndRollsBackInFlightState(tempDir);
            testMigrationIdempotencyAndCorruptLegacyPreservation(tempDir);
            testDeletionSafetyAgainstMalformedIdsAndUnusualNames(tempDir);

            System.out.println("\n>>> ALL WORLD IDENTITY & PERSISTENCE INTEGRITY TESTS PASSED! <<<\n");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    /**
     * Issue 1: Two worlds (even with identical/colliding display names) remain completely isolated,
     * renaming changes only the display name (not UUID or directory), and deleting one never affects the other.
     */
    private static void testPerWorldUuidIsolationAndLifecycle(File tempDir) throws Exception {
        System.out.print("[WI-1] Per-world UUID isolation, name collisions, rename & delete... ");

        File savesDir = new File(tempDir, "saves_isolation");
        savesDir.mkdirs();

        GameSettings settings = new GameSettings();
        settings.renderDistance = 2;

        // World A and World B intentionally use names that sanitize to the exact same string!
        WorldSession sessionA = new WorldSession();
        Player playerA = new Player();
        Camera camA = new Camera();
        sessionA.enterWorld(savesDir, 12345L, "My World!", "Plains", null, playerA, camA, null, settings, null);
        String idA = sessionA.getWorldId();
        playerA.pos.set(1100.5f, 75.0f, 1100.5f);
        sessionA.getChunkManager().setBlockStateAt(1100, 74, 1100, Blocks.ANDESITE.getDefaultState());
        WorldSession.WorldShutdownReport shutA = sessionA.shutdown(playerA, 4000.0);
        assert shutA.clean() : "World A shutdown must be clean: " + shutA.summary();

        WorldSession sessionB = new WorldSession();
        Player playerB = new Player();
        Camera camB = new Camera();
        sessionB.enterWorld(savesDir, 98765L, "My World?", "Desert", null, playerB, camB, null, settings, null);
        String idB = sessionB.getWorldId();
        playerB.pos.set(1400.25f, 82.0f, 1450.75f);
        sessionB.getChunkManager().setBlockStateAt(1400, 81, 1450, Blocks.COBBLESTONE.getDefaultState());
        WorldSession.WorldShutdownReport shutB = sessionB.shutdown(playerB, 18000.0);
        assert shutB.clean() : "World B shutdown must be clean: " + shutB.summary();

        assert !idA.equals(idB) : "Distinct worlds must receive distinct UUIDs";
        assert !new File(savesDir, "world.jmc").exists() : "Global saves/world.jmc must NEVER be written";

        // Both worlds must coexist in listWorlds()
        List<WorldSaveManager.SavedWorld> listed = WorldSaveManager.listWorlds(savesDir);
        assert listed.size() == 2 : "Expected 2 isolated worlds, found " + listed.size();

        // Reload each world and confirm zero cross-contamination
        WorldSaveManager.SavedWorld loadedA = WorldSaveManager.loadWorldById(savesDir, idA);
        WorldSaveManager.SavedWorld loadedB = WorldSaveManager.loadWorldById(savesDir, idB);
        assert loadedA != null && loadedB != null;
        assert loadedA.seed == 12345L && loadedB.seed == 98765L;
        assert Math.abs(loadedA.playerX - 1100.5f) < 1e-3f && Math.abs(loadedA.worldTime - 4000.0) < 1e-3;
        assert Math.abs(loadedB.playerX - 1400.25f) < 1e-3f && Math.abs(loadedB.worldTime - 18000.0) < 1e-3;
        assert new File(loadedA.worldDir, "world_metadata.json").exists();
        assert new File(loadedA.worldDir, "world.jmc").exists();
        assert new File(loadedB.worldDir, "world_metadata.json").exists();
        assert new File(loadedB.worldDir, "world.jmc").exists();

        // Reload World A and confirm its region block modification & isolation from World B
        WorldSession reopenA = new WorldSession();
        Player reloadPlayerA = new Player();
        reopenA.enterWorld(savesDir, loadedA.seed, loadedA.name, loadedA.biome, loadedA, reloadPlayerA, new Camera(), null, settings, null);
        assert Math.abs(reloadPlayerA.pos.x - 1100.5f) < 1e-3f : "World A player X must restore";
        assert reopenA.getChunkManager().getBlockStateAt(1100, 74, 1100).is(Blocks.ANDESITE)
                : "World A region block modification must persist";
        assert !reopenA.getChunkManager().getBlockStateAt(1400, 81, 1450).is(Blocks.COBBLESTONE)
                : "World A must NOT contain World B block modifications";
        assert reopenA.shutdown(reloadPlayerA, 4000.0).clean();

        // Reload World B and confirm its region block modification & isolation from World A
        WorldSession checkB = new WorldSession();
        Player reloadPlayerB = new Player();
        checkB.enterWorld(savesDir, loadedB.seed, loadedB.name, loadedB.biome, loadedB, reloadPlayerB, new Camera(), null, settings, null);
        assert Math.abs(reloadPlayerB.pos.x - 1400.25f) < 1e-3f : "World B player X must restore";
        assert checkB.getChunkManager().getBlockStateAt(1400, 81, 1450).is(Blocks.COBBLESTONE)
                : "World B region block modification must persist";
        assert !checkB.getChunkManager().getBlockStateAt(1100, 74, 1100).is(Blocks.ANDESITE)
                : "World B must NOT contain World A block modifications";
        assert checkB.shutdown(reloadPlayerB, 18000.0).clean();

        // Rename World A: display name changes, UUID and directory stay identical
        File origDirA = loadedA.worldDir;
        assert WorldSaveManager.renameWorld(savesDir, idA, "Renamed Alpha");
        WorldSaveManager.SavedWorld renamedA = WorldSaveManager.loadWorldById(savesDir, idA);
        assert renamedA != null && "Renamed Alpha".equals(renamedA.name);
        assert idA.equals(renamedA.worldId) : "Rename must never alter worldId";
        assert origDirA.getCanonicalPath().equals(renamedA.worldDir.getCanonicalPath())
                : "Rename must never alter storage directory path";

        // Delete World A: World B must remain completely intact
        assert WorldSaveManager.deleteWorld(savesDir, idA);
        assert !origDirA.exists() : "Deleted world directory must be removed";
        assert WorldSaveManager.loadWorldById(savesDir, idA) == null;

        WorldSaveManager.SavedWorld intactB = WorldSaveManager.loadWorldById(savesDir, idB);
        assert intactB != null && "My World?".equals(intactB.name) && intactB.seed == 98765L;
        assert Math.abs(intactB.playerX - 1400.25f) < 1e-3f : "Deleting World A must not affect World B";

        // Re-open World B and confirm its region block modification survived
        WorldSession reopenB = new WorldSession();
        reopenB.enterWorld(savesDir, intactB.seed, intactB.name, intactB.biome, intactB, new Player(), new Camera(), null, settings, null);
        assert reopenB.getChunkManager().getBlockStateAt(1400, 81, 1450).is(Blocks.COBBLESTONE)
                : "World B region data must remain intact after World A deletion";
        assert reopenB.shutdown(new Player(), 18000.0).clean();

        System.out.println("PASSED");
    }

    /**
     * Issue 2: Executor rejection must immediately roll back beginSave() in-flight tracking
     * so chunks stay dirty and can be retried cleanly later.
     */
    private static void testExecutorRejectionRollsBackInFlightState(File tempDir) throws Exception {
        System.out.print("[WI-2] Executor rejection rolls back in-flight state (single & batch)... ");

        File worldDir = new File(tempDir, "reject_world");
        ExecutorService rejectingExecutor = new AbstractExecutorService() {
            @Override public void shutdown() {}
            @Override public List<Runnable> shutdownNow() { return List.of(); }
            @Override public boolean isShutdown() { return false; }
            @Override public boolean isTerminated() { return true; }
            @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
            @Override public void execute(Runnable command) {
                throw new RejectedExecutionException("Simulated executor saturation");
            }
        };

        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT, rejectingExecutor);
        try {
            Chunk c1 = new Chunk(1, 1);
            c1.setBlockState(2, 64, 2, Blocks.STONE.getDefaultState());
            long v1 = c1.getDataVersion();

            // Single-chunk async rejection
            CompletableFuture<Void> singleFuture = persistence.saveToDiskAsync(c1);
            assert singleFuture.isCompletedExceptionally() : "Rejected single save must complete exceptionally";
            assert c1.isDirty() : "Rejected chunk must remain dirty";
            assert c1.hasUnsnapshottedChanges() : "In-flight version must be rolled back immediately after rejection";
            assert persistence.getInFlightSaveCount() == 0 : "In-flight map must be empty after rollback";
            assert c1.beginSave(v1) : "Retrying the rejected version must succeed immediately";
            c1.completeSave(v1, false);

            // Batch async rejection
            Chunk c2 = new Chunk(2, 2);
            c2.setBlockState(3, 64, 3, Blocks.DIRT.getDefaultState());
            long v2 = c2.getDataVersion();

            CompletableFuture<Void> batchFuture = persistence.saveAllDirtyAsync(List.of(c1, c2));
            assert batchFuture.isCompletedExceptionally() : "Rejected batch save must complete exceptionally";
            assert c1.hasUnsnapshottedChanges() && c2.hasUnsnapshottedChanges()
                    : "All chunks in rejected batch must roll back in-flight tracking immediately";
            assert persistence.getInFlightSaveCount() == 0 : "In-flight map must stay empty after batch rollback";
            assert c2.beginSave(v2) : "Version v2 must be retryable immediately after batch rejection";
            c2.completeSave(v2, false);

            // Sync saveToDisk rejection must throw PersistenceException and roll back
            boolean syncThrew = false;
            try {
                persistence.saveToDisk(c1);
            } catch (ChunkPersistence.PersistenceException expected) {
                syncThrew = expected.getCause() instanceof RejectedExecutionException;
            }
            assert syncThrew : "Sync saveToDisk must throw PersistenceException wrapping RejectedExecutionException";
            assert c1.hasUnsnapshottedChanges() : "Sync saveToDisk rejection must also roll back in-flight state";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Issue 2 & 5: Submitting the exact same (chunk, version) while already in-flight must return
     * the existing in-flight future rather than falsely completing immediately.
     */
    private static void testDuplicateSubmissionAwaitsExistingInFlightSave(File tempDir) throws Exception {
        System.out.print("[WI-3] Duplicate submission awaits real in-flight save... ");

        File worldDir = new File(tempDir, "dup_await_world");
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        AtomicBoolean firstRun = new AtomicBoolean(true);

        ExecutorService singleExec = Executors.newSingleThreadExecutor();
        ExecutorService gatedExec = new ForwardingExecutor(singleExec, task -> {
            if (firstRun.compareAndSet(true, false)) {
                workerEntered.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            task.run();
        });

        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT, gatedExec);
        try {
            Chunk c = new Chunk(0, 0);
            c.setBlockState(4, 64, 4, Blocks.COBBLESTONE.getDefaultState());

            CompletableFuture<Void> f1 = persistence.saveToDiskAsync(c);
            assert workerEntered.await(5, TimeUnit.SECONDS) : "First save task did not enter worker";

            CompletableFuture<Void> f2 = persistence.saveToDiskAsync(c);
            assert f2 == f1 : "Duplicate saveToDiskAsync for same (chunk, version) must return the existing in-flight future";
            assert !f2.isDone() : "Duplicate future must NOT complete prematurely while write is still in-flight";

            releaseWorker.countDown();
            f2.get(5, TimeUnit.SECONDS);
            assert !c.isDirty() : "Chunk must be clean once the awaited save finishes";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Issue 3: Controlled shutdown must capture remaining dirty chunks, drain slow accepted writes
     * taking longer than the old 3-second cutoff, verify acknowledgements, sync, and close cleanly.
     */
    private static void testControlledShutdownDrainsSlowWritesBeyondThreeSeconds(File tempDir) throws Exception {
        System.out.print("[WI-4] Controlled shutdown drains slow writes (>3s) without abandoning... ");

        File worldDir = new File(tempDir, "slow_shutdown_world");
        ExecutorService singleExec = Executors.newSingleThreadExecutor();
        AtomicBoolean firstTaskDelayed = new AtomicBoolean(true);
        ExecutorService slowExec = new ForwardingExecutor(singleExec, task -> {
            if (firstTaskDelayed.compareAndSet(true, false)) {
                try {
                    Thread.sleep(3300L); // Intentionally longer than the old 3s shutdownNow() cutoff!
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Write task was prematurely interrupted!", e);
                }
            }
            task.run();
        });

        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT, slowExec);

        Chunk inFlightChunk = new Chunk(0, 0);
        inFlightChunk.setBlockState(1, 64, 1, Blocks.STONE.getDefaultState());
        CompletableFuture<Void> f1 = persistence.saveToDiskAsync(inFlightChunk);

        // Second dirty chunk not yet submitted before shutdown!
        Chunk unsubmittedDirty = new Chunk(1, 0);
        unsubmittedDirty.setBlockState(2, 64, 2, Blocks.OAK_LOG.getDefaultState());

        ChunkPersistence.ShutdownReport report = persistence.shutdownAndFlush(
                List.of(inFlightChunk, unsubmittedDirty), 10, TimeUnit.SECONDS);

        assert report.clean() : "Shutdown must drain both in-flight and remaining dirty chunks cleanly: " + report.summary();
        assert !report.timedOut() : "Shutdown must not time out when given adequate safety timeout";
        assert f1.isDone() && !f1.isCompletedExceptionally() : "Slow in-flight save must complete cleanly";
        assert !inFlightChunk.isDirty() && !unsubmittedDirty.isDirty() : "Both chunks must be clean after controlled shutdown";
        assert !persistence.isAcceptingSaves() : "Persistence must refuse new saves after shutdown starts";

        // Verify both chunks actually reached disk
        ChunkPersistence reopen = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        try {
            Chunk r0 = reopen.loadFromDisk(0, 0);
            Chunk r1 = reopen.loadFromDisk(1, 0);
            assert r0 != null && r0.getBlockState(1, 64, 1).is(Blocks.STONE) : "In-flight slow chunk must persist";
            assert r1 != null && r1.getBlockState(2, 64, 2).is(Blocks.OAK_LOG) : "Final dirty chunk must persist";
        } finally {
            reopen.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Issue 3 & 4: When a write fails or shutdown truly hits its safety timeout, ShutdownReport
     * must explicitly flag clean=false and report the offending chunks.
     */
    private static void testShutdownReportsUncleanOnFailureAndTimeout(File tempDir) throws Exception {
        System.out.print("[WI-5] Shutdown reports unclean status on write failure & safety timeout... ");

        // Case A: Write failure during shutdown (worldDir is a regular file)
        File blocker = new File(tempDir, "shutdown_blocker.lock");
        Files.writeString(blocker.toPath(), "lock");
        ChunkPersistence failing = new ChunkPersistence(blocker, WorldBounds.DEFAULT);
        Chunk dirtyFail = new Chunk(3, 4);
        dirtyFail.setBlockState(1, 64, 1, Blocks.SAND.getDefaultState());

        ChunkPersistence.ShutdownReport failReport = failing.shutdownAndFlush(List.of(dirtyFail), 5, TimeUnit.SECONDS);
        assert !failReport.clean() : "Shutdown with failing chunk write must report clean=false";
        assert !failReport.failedChunks().isEmpty() : "Shutdown report must list failed chunks";
        assert failReport.failedChunks().get(0).cx() == 3 && failReport.failedChunks().get(0).cz() == 4;
        assert failReport.stillDirtyChunks().contains(new ChunkPos(3, 4)) : "Failed chunk must appear in stillDirtyChunks";

        // Case B: Safety timeout during shutdown
        File timeoutDir = new File(tempDir, "shutdown_timeout_world");
        CountDownLatch stuckLatch = new CountDownLatch(1);
        ExecutorService stuckExec = Executors.newSingleThreadExecutor();
        ChunkPersistence timedOutPersistence = new ChunkPersistence(timeoutDir, WorldBounds.DEFAULT,
                new ForwardingExecutor(stuckExec, task -> {
                    try {
                        stuckLatch.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }));

        Chunk stuckChunk = new Chunk(5, 6);
        stuckChunk.setBlockState(0, 64, 0, Blocks.DIRT.getDefaultState());
        timedOutPersistence.saveToDiskAsync(stuckChunk);

        ChunkPersistence.ShutdownReport timeoutReport = timedOutPersistence.shutdownAndFlush(
                List.of(stuckChunk), 150, TimeUnit.MILLISECONDS);
        stuckLatch.countDown();
        assert !timeoutReport.clean() : "Timed-out shutdown must report clean=false";
        assert timeoutReport.timedOut() : "Shutdown report must set timedOut=true";
        assert !timeoutReport.unacknowledgedChunks().isEmpty() : "Unfinished chunk must be reported as unacknowledged";

        System.out.println("PASSED");
    }

    /**
     * Issue 4: Write failures must consistently complete async futures exceptionally with structured
     * chunk details, and throw PersistenceException on synchronous APIs.
     */
    private static void testConsistentFailurePropagationAcrossApis(File tempDir) throws Exception {
        System.out.print("[WI-6] Consistent failure propagation across async & sync APIs... ");

        File blocker = new File(tempDir, "api_fail.lock");
        Files.writeString(blocker.toPath(), "lock");

        ChunkPersistence persistence = new ChunkPersistence(blocker, WorldBounds.DEFAULT);
        try {
            Chunk c1 = new Chunk(7, 8);
            c1.setBlockState(1, 64, 1, Blocks.STONE.getDefaultState());

            // 1. saveToDiskAsync fails exceptionally with ChunkSaveException
            boolean singleAsyncFailed = false;
            try {
                persistence.saveToDiskAsync(c1).get(5, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                if (expected.getCause() instanceof ChunkPersistence.ChunkSaveException cse) {
                    singleAsyncFailed = cse.getFailure().cx() == 7 && cse.getFailure().cz() == 8;
                }
            }
            assert singleAsyncFailed : "saveToDiskAsync must fail exceptionally with ChunkSaveException";

            // 2. saveAllDirtyAsync fails exceptionally with BatchPersistenceException
            boolean batchAsyncFailed = false;
            try {
                persistence.saveAllDirtyAsync(List.of(c1)).get(5, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                if (expected.getCause() instanceof ChunkPersistence.BatchPersistenceException bpe) {
                    batchAsyncFailed = bpe.getFailures().size() == 1
                            && bpe.getFailures().get(0).cx() == 7
                            && bpe.getFailures().get(0).cz() == 8;
                }
            }
            assert batchAsyncFailed : "saveAllDirtyAsync must fail exceptionally with BatchPersistenceException listing failing chunk";

            // 3. sync saveToDisk throws PersistenceException
            boolean syncSingleFailed = false;
            try {
                persistence.saveToDisk(c1);
            } catch (ChunkPersistence.PersistenceException expected) {
                syncSingleFailed = true;
            }
            assert syncSingleFailed : "sync saveToDisk must throw PersistenceException instead of swallowing errors";

            // 4. sync saveAllDirty throws PersistenceException
            boolean syncBatchFailed = false;
            try {
                persistence.saveAllDirty(List.of(c1));
            } catch (ChunkPersistence.PersistenceException expected) {
                syncBatchFailed = true;
            }
            assert syncBatchFailed : "sync saveAllDirty must throw PersistenceException instead of swallowing errors";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Issue 5: Synchronous saveToDisk() must participate in beginSave()/completeSave() version ordering
     * so overlapping async v1 + sync v2 saves never corrupt dirty state or persistedVersion.
     */
    private static void testSyncSaveObeysBeginSaveAndVersionOrdering(File tempDir) throws Exception {
        System.out.print("[WI-7] Sync saveToDisk() obeys beginSave/completeSave & version ordering... ");

        File worldDir = new File(tempDir, "sync_version_world");
        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        try {
            List<Long> beganVersions = new ArrayList<>();
            List<String> completedEvents = new ArrayList<>();

            Chunk tracked = new Chunk(2, 3) {
                @Override
                public synchronized boolean beginSave(long version) {
                    boolean accepted = super.beginSave(version);
                    if (accepted) beganVersions.add(version);
                    return accepted;
                }

                @Override
                public synchronized void completeSave(long version, boolean succeeded) {
                    completedEvents.add(version + ":" + succeeded);
                    super.completeSave(version, succeeded);
                }
            };

            // Edit v1 and start async save
            tracked.setBlockState(3, 64, 3, Blocks.STONE.getDefaultState());
            long v1 = tracked.getDataVersion();
            CompletableFuture<Void> asyncV1 = persistence.saveToDiskAsync(tracked);

            // Edit v2 while v1 may still be in-flight, then save synchronously via saveToDisk()
            tracked.setBlockState(3, 65, 3, Blocks.COBBLESTONE.getDefaultState());
            long v2 = tracked.getDataVersion();
            assert v2 > v1;
            persistence.saveToDisk(tracked);

            asyncV1.get(5, TimeUnit.SECONDS);

            // Both v1 and v2 MUST have passed through beginSave/completeSave
            assert beganVersions.contains(v1) && beganVersions.contains(v2)
                    : "Both async v1 and sync v2 must pass through beginSave(): got " + beganVersions;
            assert tracked.getPersistedVersion() == v2 : "persistedVersion must be v2";
            assert !tracked.isDirty() : "Chunk must be clean after v2 persisted";

            // Even if a late v1 failure arrives afterwards, v2 state must stay intact and clean
            tracked.completeSave(v1, false);
            assert tracked.getPersistedVersion() == v2 : "Late v1 completion must not rewind persistedVersion";
            assert !tracked.isDirty() : "Late v1 completion must not re-dirty v2";

            // Verify disk holds v2 (both blocks)
            Chunk reloaded = persistence.loadFromDisk(2, 3);
            assert reloaded != null;
            assert reloaded.getBlockState(3, 64, 3).is(Blocks.STONE);
            assert reloaded.getBlockState(3, 65, 3).is(Blocks.COBBLESTONE);
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Review Check 1: Calling blocking saveToDisk(), saveAllDirty(), or flushPendingSaves()
     * from inside this ChunkPersistence's worker thread must fail fast instead of deadlocking.
     */
    private static void testReentrantPersistenceWorkerCallRejectedWithoutDeadlock(File tempDir) throws Exception {
        System.out.print("[WI-8] Re-entrant sync save from persistence worker fails fast (no deadlock)... ");

        File worldDir = new File(tempDir, "reentrant_guard_world");
        ChunkPersistence[] holder = new ChunkPersistence[1];
        AtomicBoolean saveToDiskBlocked = new AtomicBoolean(false);
        AtomicBoolean saveAllDirtyBlocked = new AtomicBoolean(false);
        AtomicBoolean flushBlocked = new AtomicBoolean(false);

        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        holder[0] = persistence;
        try {
            Chunk c = new Chunk(0, 0) {
                private final AtomicBoolean triggered = new AtomicBoolean(false);

                @Override
                public synchronized void completeSave(long version, boolean succeeded) {
                    super.completeSave(version, succeeded);
                    if (triggered.compareAndSet(false, true)) {
                        try {
                            holder[0].saveToDisk(this);
                        } catch (IllegalStateException expected) {
                            saveToDiskBlocked.set(true);
                        }
                        try {
                            holder[0].saveAllDirty(List.of(this));
                        } catch (IllegalStateException expected) {
                            saveAllDirtyBlocked.set(true);
                        }
                        try {
                            holder[0].flushPendingSaves();
                        } catch (IllegalStateException expected) {
                            flushBlocked.set(true);
                        }
                    }
                }
            };
            c.setBlockState(1, 64, 1, Blocks.STONE.getDefaultState());
            persistence.saveToDiskAsync(c).get(5, TimeUnit.SECONDS);

            assert saveToDiskBlocked.get() : "Re-entrant saveToDisk() on worker thread must throw IllegalStateException";
            assert saveAllDirtyBlocked.get() : "Re-entrant saveAllDirty() on worker thread must throw IllegalStateException";
            assert flushBlocked.get() : "Re-entrant flushPendingSaves() on worker thread must throw IllegalStateException";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Review Check 2: Fatal JVM Errors thrown during executor submission must roll back
     * in-flight tracking AND propagate directly as Error rather than being swallowed or converted.
     */
    private static void testFatalErrorIsRethrownAndRollsBackInFlightState(File tempDir) throws Exception {
        System.out.print("[WI-9] Fatal Error propagates directly & still rolls back in-flight state... ");

        File worldDir = new File(tempDir, "error_prop_world");
        AssertionError sentinelError = new AssertionError("Simulated fatal JVM Error");
        ExecutorService errorExecutor = new AbstractExecutorService() {
            @Override public void shutdown() {}
            @Override public List<Runnable> shutdownNow() { return List.of(); }
            @Override public boolean isShutdown() { return false; }
            @Override public boolean isTerminated() { return true; }
            @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
            @Override public void execute(Runnable command) {
                throw sentinelError;
            }
        };

        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT, errorExecutor);
        try {
            Chunk c = new Chunk(1, 2);
            c.setBlockState(2, 64, 2, Blocks.STONE.getDefaultState());

            boolean sawExactErrorSingle = false;
            try {
                persistence.saveToDiskAsync(c);
            } catch (AssertionError err) {
                sawExactErrorSingle = (err == sentinelError);
            }
            assert sawExactErrorSingle : "Fatal Error must propagate directly from saveToDiskAsync";
            assert c.hasUnsnapshottedChanges() : "In-flight state must be rolled back even on fatal Error";
            assert persistence.getInFlightSaveCount() == 0 : "In-flight map must be empty after Error rollback";

            boolean sawExactErrorBatch = false;
            try {
                persistence.saveAllDirtyAsync(List.of(c));
            } catch (AssertionError err) {
                sawExactErrorBatch = (err == sentinelError);
            }
            assert sawExactErrorBatch : "Fatal Error must propagate directly from saveAllDirtyAsync";
            assert c.hasUnsnapshottedChanges() : "Batch in-flight state must be rolled back even on fatal Error";
            assert persistence.getInFlightSaveCount() == 0 : "In-flight map must be empty after batch Error rollback";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    /**
     * Review Check 3A: Legacy migration preserves all data, is idempotent on repeated calls,
     * never overwrites an already-migrated world if legacy files reappear, and never destroys
     * a corrupt legacy save.
     */
    private static void testMigrationIdempotencyAndCorruptLegacyPreservation(File tempDir) throws Exception {
        System.out.print("[WI-10] Migration preserves data, is idempotent & preserves corrupt sources... ");

        // Case A: Corrupt legacy binary world.jmc must NOT be deleted or renamed
        File corruptSavesDir = new File(tempDir, "saves_corrupt_legacy");
        corruptSavesDir.mkdirs();
        File corruptLegacy = new File(corruptSavesDir, "world.jmc");
        byte[] garbage = new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07};
        Files.write(corruptLegacy.toPath(), garbage);

        WorldSaveManager.SavedWorld corruptResult = WorldSaveManager.migrateLegacyGlobalSave(corruptSavesDir);
        assert corruptResult == null : "Corrupt legacy save must return null";
        assert corruptLegacy.exists() : "Corrupt legacy world.jmc must remain intact on disk";
        assert java.util.Arrays.equals(garbage, Files.readAllBytes(corruptLegacy.toPath()))
                : "Corrupt legacy world.jmc contents must not be altered";

        // Case B: Corrupt legacy JSON alongside valid world must also remain untouched
        File corruptJsonDir = new File(tempDir, "saves_corrupt_json");
        corruptJsonDir.mkdirs();
        File corruptJson = new File(corruptJsonDir, "hardcore_world.json");
        String badJson = "{ not valid json !!!";
        Files.writeString(corruptJson.toPath(), badJson);
        assert WorldSaveManager.migrateLegacyGlobalSave(corruptJsonDir) == null;
        assert corruptJson.exists() && badJson.equals(Files.readString(corruptJson.toPath()))
                : "Corrupt legacy JSON must not be deleted or altered";

        // Case C: Valid legacy binary + regions + landmarks migration + double-run idempotency
        File migSavesDir = new File(tempDir, "saves_mig_idempotent");
        migSavesDir.mkdirs();
        WorldSaveManager.SavedWorld legacy = new WorldSaveManager.SavedWorld();
        legacy.formatVersion = 4;
        legacy.name = "Legacy Explorer";
        legacy.biome = "Taiga";
        legacy.seed = 55555L;
        legacy.worldTime = 9999.0;
        legacy.playerX = 1200.5f;
        legacy.playerY = 70.0f;
        legacy.playerZ = 1220.25f;
        legacy.hotbarBlocks[0] = Blocks.COBBLESTONE.getLegacyId();
        legacy.hotbarCounts[0] = 42;
        File legacyBin = new File(migSavesDir, "world.jmc");
        WorldSaveManager.saveBinaryDirect(legacy, legacyBin);
        File legacyLandmarks = new File(migSavesDir, "landmarks.json");
        Files.writeString(legacyLandmarks.toPath(), "{\"landmarks\":[\"test_lm\"]}");
        File legacyRegions = new File(migSavesDir, "regions");
        legacyRegions.mkdirs();
        File legacyRegionFile = new File(legacyRegions, "r.0.0.jmc");
        Files.writeString(legacyRegionFile.toPath(), "region-sentinel-bytes");

        // First migration
        WorldSaveManager.SavedWorld migrated = WorldSaveManager.migrateLegacyGlobalSave(migSavesDir);
        assert migrated != null : "First migration must succeed";
        String wid = migrated.worldId;
        assert "Legacy Explorer".equals(migrated.name);
        assert Math.abs(migrated.playerX - 1200.5f) < 1e-3f;
        assert migrated.hotbarCounts[0] == 42;
        assert new File(migrated.worldDir, "landmarks.json").exists() : "landmarks.json must be copied";
        assert new File(migrated.worldDir, "regions/r.0.0.jmc").exists() : "Region files must be copied";
        assert WorldSaveManager.listWorlds(migSavesDir).size() == 1 : "Expected exactly 1 world after migration";

        // Second migration call must be a clean no-op (no duplicate worlds)
        WorldSaveManager.SavedWorld second = WorldSaveManager.migrateLegacyGlobalSave(migSavesDir);
        assert second == null : "Second migration must return null once archived";
        assert WorldSaveManager.listWorlds(migSavesDir).size() == 1 : "Second migration must not duplicate worlds";

        // Simulate newer progress in migrated world, then re-introduce an older legacy copy:
        // migration must NOT overwrite the newer migrated world!
        migrated.playerX = 1555.0f;
        WorldSaveManager.saveBinaryDirect(migrated, new File(migrated.worldDir, "world.jmc"));
        WorldSaveManager.saveBinaryDirect(legacy, legacyBin); // older playerX=1200.5

        WorldSaveManager.SavedWorld nonOverwrite = WorldSaveManager.migrateLegacyGlobalSave(migSavesDir);
        assert nonOverwrite != null;
        assert Math.abs(nonOverwrite.playerX - 1555.0f) < 1e-3f
                : "Migration must NOT overwrite existing world progress! got playerX=" + nonOverwrite.playerX;
        assert WorldSaveManager.listWorlds(migSavesDir).size() == 1;

        System.out.println("PASSED");
    }

    /**
     * Review Check 3B: Malformed/traversal world IDs must be rejected, deleting one world must
     * never affect another (even with unusual display names), and renaming preserves UUID & region data.
     */
    private static void testDeletionSafetyAgainstMalformedIdsAndUnusualNames(File tempDir) throws Exception {
        System.out.print("[WI-11] Deletion safety (traversal/malformed IDs, unusual names) & rename integrity... ");

        File savesDir = new File(tempDir, "saves_delete_safety");
        savesDir.mkdirs();

        // Sibling outside savesDir that traversal attempts must NEVER touch
        File outsideDir = new File(tempDir, "do_not_delete_outside");
        outsideDir.mkdirs();
        File outsideSentinel = new File(outsideDir, "precious.txt");
        Files.writeString(outsideSentinel.toPath(), "safe");

        GameSettings settings = new GameSettings();
        settings.renderDistance = 2;

        // World 1 with unusual display name & region mutation
        WorldSession s1 = new WorldSession();
        Player p1 = new Player();
        s1.enterWorld(savesDir, 111L, "../../etc/passwd ..\\weird", "Plains", null, p1, new Camera(), null, settings, null);
        String id1 = s1.getWorldId();
        s1.getChunkManager().setBlockStateAt(1250, 64, 1250, Blocks.ANDESITE.getDefaultState());
        assert s1.shutdown(p1, 5000.0).clean();

        // World 2 with another unusual display name
        WorldSession s2 = new WorldSession();
        Player p2 = new Player();
        s2.enterWorld(savesDir, 222L, "   ...CON/NUL*?:|   ", "Desert", null, p2, new Camera(), null, settings, null);
        String id2 = s2.getWorldId();
        s2.getChunkManager().setBlockStateAt(1250, 64, 1250, Blocks.COBBLESTONE.getDefaultState());
        assert s2.shutdown(p2, 9000.0).clean();

        // Malformed / traversal IDs must all fail safely
        assert !WorldSaveManager.deleteWorld(savesDir, null);
        assert !WorldSaveManager.deleteWorld(savesDir, "");
        assert !WorldSaveManager.deleteWorld(savesDir, "   ");

        String[] badIds = {".", "..", "../do_not_delete_outside", "..\\do_not_delete_outside", "sub/dir", "sub\\dir", id1 + "/regions"};
        for (String badId : badIds) {
            boolean rejected = false;
            try {
                WorldSaveManager.deleteWorld(savesDir, badId);
            } catch (SecurityException expected) {
                rejected = true;
            }
            assert rejected : "deleteWorld must throw SecurityException for malformed ID: " + badId;
        }
        assert outsideSentinel.exists() : "Outside directory must remain untouched";
        assert WorldSaveManager.listWorlds(savesDir).size() == 2 : "Both worlds must remain untouched";

        // Renaming World 1 must keep UUID, directory, and region data intact
        File origDir1 = WorldSaveManager.loadWorldById(savesDir, id1).worldDir;
        assert WorldSaveManager.renameWorld(savesDir, id1, "Clean Renamed World");
        WorldSaveManager.SavedWorld renamed1 = WorldSaveManager.loadWorldById(savesDir, id1);
        assert renamed1 != null && "Clean Renamed World".equals(renamed1.name);
        assert id1.equals(renamed1.worldId);
        assert origDir1.getCanonicalPath().equals(renamed1.worldDir.getCanonicalPath());

        // Reopen renamed World 1 and confirm its mutated region block survived
        WorldSession reopen1 = new WorldSession();
        reopen1.enterWorld(savesDir, renamed1.seed, renamed1.name, renamed1.biome, renamed1, new Player(), new Camera(), null, settings, null);
        assert reopen1.getChunkManager().getBlockStateAt(1250, 64, 1250).is(Blocks.ANDESITE)
                : "Renaming world must not break region data";
        assert reopen1.shutdown(new Player(), 5000.0).clean();

        // Deleting World 2 leaves World 1 completely intact
        assert WorldSaveManager.deleteWorld(savesDir, id2);
        assert WorldSaveManager.loadWorldById(savesDir, id2) == null;
        assert WorldSaveManager.loadWorldById(savesDir, id1) != null;

        System.out.println("PASSED");
    }

    private static final class ForwardingExecutor extends AbstractExecutorService {
        private final ExecutorService delegate;
        private final java.util.function.Consumer<Runnable> runner;

        ForwardingExecutor(ExecutorService delegate, java.util.function.Consumer<Runnable> runner) {
            this.delegate = delegate;
            this.runner = runner;
        }

        @Override public void execute(Runnable command) { delegate.execute(() -> runner.accept(command)); }
        @Override public void shutdown() { delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow() { return delegate.shutdownNow(); }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        file.delete();
    }
}
