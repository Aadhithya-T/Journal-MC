package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * PR 6 standalone headless performance baseline runner.
 * Intentionally NOT registered in MasterTestSuite so normal CI/test runs stay fast and deterministic.
 *
 * Categories:
 *   1. Microbenchmarks: isolated snapshot capture, 3x3 neighborhood construction, mesh building,
 *      revision-mismatch retry/discard contention, serialization, RegionFile writes (syncOnWrite
 *      true vs false), and ChunkPersistence batch saving.
 *   2. Sustained exploration simulation (headless): linear player travel across multiple regions
 *      with chunk loading/unloading, block edits, meshing, and syncOnWrite=true persistence.
 *      Does NOT exercise OpenGL rendering, GPU buffer uploads, shaders, or player physics.
 */
public class EnginePerformanceBaseline {

    private static final long SEED = 20261223L;
    private static final int WARMUP_MICRO = 20;
    private static final int MEASURE_SNAPSHOT = 200;
    private static final int MEASURE_NEIGHBORHOOD = 100;
    private static final int MEASURE_MESH = 100;
    private static final int MEASURE_SERIALIZE = 100;
    private static final int MEASURE_REGION_SYNC = 60;
    private static final int MEASURE_REGION_NOSYNC = 120;
    private static final int EXPLORATION_RENDER_DISTANCE = 4;
    private static final int EXPLORATION_STEPS = 48; // 48 chunk steps along +X crossing region boundaries

    /**
     * Thread-safe sample-collecting PipelineMetrics for exact percentile calculations.
     */
    private static final class SamplingMetrics implements PipelineMetrics {
        private final List<Double> meshBuildSamplesMs = Collections.synchronizedList(new ArrayList<>());
        private final List<Double> chunkSaveSamplesMs = Collections.synchronizedList(new ArrayList<>());

        private final AtomicLong meshPublished = new AtomicLong(0);
        private final AtomicLong meshRetries = new AtomicLong(0);
        private final AtomicLong meshStaleDiscards = new AtomicLong(0);
        private final AtomicLong meshSyncHandoffs = new AtomicLong(0);
        private final AtomicLong meshInterleavedBytes = new AtomicLong(0);

        private final AtomicLong saveTasksSubmitted = new AtomicLong(0);
        private final AtomicInteger saveTasksPending = new AtomicInteger(0);
        private final AtomicInteger saveTasksActive = new AtomicInteger(0);
        private final AtomicInteger savePeakPending = new AtomicInteger(0);
        private final AtomicLong chunksSaved = new AtomicLong(0);
        private final AtomicLong chunksFailed = new AtomicLong(0);
        private final AtomicLong logicalSaveBytes = new AtomicLong(0);

        void reset() {
            meshBuildSamplesMs.clear();
            chunkSaveSamplesMs.clear();
            meshPublished.set(0);
            meshRetries.set(0);
            meshStaleDiscards.set(0);
            meshSyncHandoffs.set(0);
            meshInterleavedBytes.set(0);
            saveTasksSubmitted.set(0);
            saveTasksPending.set(0);
            saveTasksActive.set(0);
            savePeakPending.set(0);
            chunksSaved.set(0);
            chunksFailed.set(0);
            logicalSaveBytes.set(0);
        }

        @Override
        public void recordMeshGenTime(double ms) {
            meshBuildSamplesMs.add(ms);
        }

        @Override
        public void recordMeshPublished(double ms, int interleavedBytes) {
            meshPublished.incrementAndGet();
            meshInterleavedBytes.addAndGet(Math.max(0, interleavedBytes));
        }

        @Override
        public void recordMeshRetry() {
            meshRetries.incrementAndGet();
        }

        @Override
        public void recordMeshStaleDiscard() {
            meshStaleDiscards.incrementAndGet();
        }

        @Override
        public void recordMeshSyncToAsyncHandoff() {
            meshSyncHandoffs.incrementAndGet();
        }

        @Override
        public int recordSaveTaskEnqueuing() {
            return saveTasksPending.incrementAndGet();
        }

        @Override
        public void recordSaveTaskAccepted(int pendingAtEnqueue) {
            saveTasksSubmitted.incrementAndGet();
            savePeakPending.accumulateAndGet(Math.max(0, pendingAtEnqueue), Math::max);
        }

        @Override
        public void recordSaveTaskRejected() {
            saveTasksPending.decrementAndGet();
        }

        @Override
        public void recordSaveTaskStarted() {
            saveTasksPending.decrementAndGet();
            saveTasksActive.incrementAndGet();
        }

        @Override
        public void recordSaveTaskFinished() {
            saveTasksActive.decrementAndGet();
        }

        @Override
        public void recordChunkSave(double ms, long logicalPayloadBytes, boolean succeeded) {
            chunkSaveSamplesMs.add(ms);
            if (succeeded) {
                chunksSaved.incrementAndGet();
                logicalSaveBytes.addAndGet(Math.max(0L, logicalPayloadBytes));
            } else {
                chunksFailed.incrementAndGet();
            }
        }
    }

    private record Stats(int count, double avg, double p50, double p95, double max, double total) {
        static Stats compute(List<Double> raw) {
            if (raw == null || raw.isEmpty()) {
                return new Stats(0, 0, 0, 0, 0, 0);
            }
            double[] arr = new double[raw.size()];
            double sum = 0;
            synchronized (raw) {
                for (int i = 0; i < raw.size(); i++) {
                    double v = raw.get(i);
                    arr[i] = v;
                    sum += v;
                }
            }
            Arrays.sort(arr);
            return new Stats(
                    arr.length,
                    sum / arr.length,
                    percentile(arr, 0.50),
                    percentile(arr, 0.95),
                    arr[arr.length - 1],
                    sum
            );
        }

        private static double percentile(double[] sorted, double p) {
            if (sorted.length == 1) return sorted[0];
            double rank = p * (sorted.length - 1);
            int low = (int) Math.floor(rank);
            int high = Math.min(sorted.length - 1, low + 1);
            double frac = rank - low;
            return sorted[low] + (sorted[high] - sorted[low]) * frac;
        }

        String formatMs() {
            return String.format("n=%d | avg=%.3f ms | p50=%.3f ms | p95=%.3f ms | max=%.3f ms",
                    count, avg, p50, p95, max);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("             JOURNAL-MC PR 6 — PERFORMANCE BASELINE REPORT                     ");
        System.out.println("===============================================================================");
        printEnvironment();

        File tempDir = Files.createTempDirectory("mcj_pr6_perf_").toFile();
        try {
            // Prepare a deterministic 3x3 chunk fixture near spawn (chunks 70..72)
            ChunkManager fixtureMgr = new ChunkManager(2, SEED, null, WorldBounds.DEFAULT);
            int centerCx = 71;
            int centerCz = 71;
            fixtureMgr.waitForInitialChunks(centerCx, centerCz, 1);
            Chunk centerChunk = fixtureMgr.getChunk(centerCx, centerCz);

            System.out.println("\n--- CATEGORY 1: MICROBENCHMARKS ---");
            runMemoryAndArrayBreakdown(centerChunk, fixtureMgr);
            runSnapshotAndNeighborhoodMicro(centerChunk, fixtureMgr);
            runMeshingMicro(centerChunk, fixtureMgr);
            runMeshingContentionMicro();
            runSerializationMicro(centerChunk);
            runRegionFileMicro(tempDir, centerChunk);
            runPersistenceBatchMicro(tempDir, fixtureMgr);
            fixtureMgr.shutdown();

            System.out.println("\n--- CATEGORY 2: SUSTAINED EXPLORATION SIMULATION (HEADLESS) ---");
            runSustainedExplorationSimulation(tempDir);

            System.out.println("\n===============================================================================");
            System.out.println("                          BASELINE RUN COMPLETE                                ");
            System.out.println("===============================================================================");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    private static void printEnvironment() {
        RuntimeMXBean rt = ManagementFactory.getRuntimeMXBean();
        Runtime r = Runtime.getRuntime();
        String gcNames = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName)
                .collect(Collectors.joining(", "));
        String jvmFlags = rt.getInputArguments().isEmpty() ? "(default)" : String.join(" ", rt.getInputArguments());

        System.out.printf("OS:            %s %s (%s)%n",
                System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("os.arch"));
        System.out.printf("CPU Cores:     %d logical processors%n", r.availableProcessors());
        System.out.printf("JVM:           %s %s (%s)%n",
                System.getProperty("java.vm.name"), System.getProperty("java.version"), System.getProperty("java.vendor"));
        System.out.printf("Heap Max:      %.1f MiB (initial %.1f MiB)%n",
                r.maxMemory() / (1024.0 * 1024.0), r.totalMemory() / (1024.0 * 1024.0));
        System.out.printf("GC:            %s%n", gcNames);
        System.out.printf("JVM Flags:     %s%n", jvmFlags);
        System.out.printf("Seed:          %d%n", SEED);
        System.out.printf("Warmup / Iter: micro warmup=%d, snapshot=%d, neighborhood=%d, mesh=%d, serialize=%d%n",
                WARMUP_MICRO, MEASURE_SNAPSHOT, MEASURE_NEIGHBORHOOD, MEASURE_MESH, MEASURE_SERIALIZE);
        System.out.printf("Disk Sync:     RegionFile syncOnWrite=true (production) and false (comparison), clearly labeled%n");
    }

    private static void runMemoryAndArrayBreakdown(Chunk center, ChunkManager mgr) {
        System.out.println("\n[M1] Memory Breakdown (exact array payloads vs JVM estimates)");
        long chunkArrayBytes = (long) Chunk.TOTAL_VOXELS * Short.BYTES;
        long neighborhoodArrayBytes = 9L * chunkArrayBytes;

        ChunkNeighborhood nb = ChunkNeighborhood.of(center, mgr);
        ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(nb);

        long interleavedBytes = mesh.getTotalBytes();
        long solidLegacyBytes = arrayBytes(mesh.solidPositions) + arrayBytes(mesh.solidNormals)
                + arrayBytes(mesh.solidUvs) + arrayBytes(mesh.solidColors);
        long cutoutLegacyBytes = arrayBytes(mesh.cutoutPositions) + arrayBytes(mesh.cutoutNormals)
                + arrayBytes(mesh.cutoutUvs) + arrayBytes(mesh.cutoutColors);
        long waterLegacyBytes = arrayBytes(mesh.waterPositions) + arrayBytes(mesh.waterNormals)
                + arrayBytes(mesh.waterUvs) + arrayBytes(mesh.waterColors);
        long totalLegacyBytes = solidLegacyBytes + cutoutLegacyBytes + waterLegacyBytes;
        long totalMeshPayloadBytes = interleavedBytes + totalLegacyBytes;

        System.out.printf("  [EXACT] Chunk.stateIds (short[%d]):          %,d bytes (%.2f KiB)%n",
                Chunk.TOTAL_VOXELS, chunkArrayBytes, chunkArrayBytes / 1024.0);
        System.out.printf("  [EXACT] VoxelSnapshot payload (1 chunk):         %,d bytes (%.2f KiB)%n",
                chunkArrayBytes, chunkArrayBytes / 1024.0);
        System.out.printf("  [EXACT] ChunkNeighborhood payload (9 chunks):    %,d bytes (%.2f MiB)%n",
                neighborhoodArrayBytes, neighborhoodArrayBytes / (1024.0 * 1024.0));
        System.out.printf("  [EXACT] MeshData interleaved (getTotalBytes()):  %,d bytes (%.2f KiB)%n",
                interleavedBytes, interleavedBytes / 1024.0);
        System.out.printf("  [EXACT]   solid=%d B, cutout=%d B, water=%d B%n",
                arrayBytes(mesh.solidVertices) + arrayBytes(mesh.solidIndices),
                arrayBytes(mesh.cutoutVertices) + arrayBytes(mesh.cutoutIndices),
                arrayBytes(mesh.waterVertices) + arrayBytes(mesh.waterIndices));
        System.out.printf("  [EXACT] MeshData legacy arrays (12 retained):    %,d bytes (%.2f KiB) [NOT in getTotalBytes()]%n",
                totalLegacyBytes, totalLegacyBytes / 1024.0);
        System.out.printf("  [EXACT]   solid=%d B, cutout=%d B, water=%d B%n",
                solidLegacyBytes, cutoutLegacyBytes, waterLegacyBytes);
        System.out.printf("  [EXACT] Total MeshData array payload:            %,d bytes (%.2f KiB) (legacy = %.1f%% of total)%n",
                totalMeshPayloadBytes, totalMeshPayloadBytes / 1024.0,
                totalMeshPayloadBytes > 0 ? (100.0 * totalLegacyBytes / totalMeshPayloadBytes) : 0.0);
        System.out.println("  [ESTIMATE] Typical HotSpot array/object header overhead: ~16 B per array/object + 8 B alignment (JVM-dependent, excluded from exact totals above).");
    }

    private static void runSnapshotAndNeighborhoodMicro(Chunk center, ChunkManager mgr) {
        System.out.println("\n[M2] Snapshot & Neighborhood Capture Latency");
        for (int i = 0; i < WARMUP_MICRO; i++) {
            center.createSnapshot();
            ChunkNeighborhood.of(center, mgr);
        }

        List<Double> snapSamples = new ArrayList<>(MEASURE_SNAPSHOT);
        for (int i = 0; i < MEASURE_SNAPSHOT; i++) {
            long t0 = System.nanoTime();
            Chunk.VoxelSnapshot snap = center.createSnapshot();
            snapSamples.add((System.nanoTime() - t0) / 1_000_000.0);
            if (snap.version() < 0) throw new AssertionError();
        }
        System.out.println("  createSnapshot() (1x 128 KiB copy):   " + Stats.compute(snapSamples).formatMs());

        List<Double> nbSamples = new ArrayList<>(MEASURE_NEIGHBORHOOD);
        for (int i = 0; i < MEASURE_NEIGHBORHOOD; i++) {
            long t0 = System.nanoTime();
            ChunkNeighborhood nb = ChunkNeighborhood.of(center, mgr);
            nbSamples.add((System.nanoTime() - t0) / 1_000_000.0);
            if (nb.getCenterCx() < 0) throw new AssertionError();
        }
        System.out.println("  ChunkNeighborhood.of() (9x 128 KiB):  " + Stats.compute(nbSamples).formatMs());
    }

    private static void runMeshingMicro(Chunk center, ChunkManager mgr) {
        System.out.println("\n[M3] Isolated Mesh Generation Latency (center chunk 71,71)");
        ChunkNeighborhood prebuilt = ChunkNeighborhood.of(center, mgr);
        for (int i = 0; i < WARMUP_MICRO; i++) {
            ChunkMeshBuilder.buildMesh(prebuilt);
            ChunkMeshBuilder.buildMesh(center, mgr);
        }

        List<Double> meshOnlySamples = new ArrayList<>(MEASURE_MESH);
        for (int i = 0; i < MEASURE_MESH; i++) {
            long t0 = System.nanoTime();
            ChunkMeshBuilder.MeshData md = ChunkMeshBuilder.buildMesh(prebuilt);
            meshOnlySamples.add((System.nanoTime() - t0) / 1_000_000.0);
            if (md.getTotalBytes() < 0) throw new AssertionError();
        }
        System.out.println("  buildMesh(prebuilt neighborhood):     " + Stats.compute(meshOnlySamples).formatMs());

        List<Double> meshFullSamples = new ArrayList<>(MEASURE_MESH);
        for (int i = 0; i < MEASURE_MESH; i++) {
            long t0 = System.nanoTime();
            ChunkMeshBuilder.MeshData md = ChunkMeshBuilder.buildMesh(center, mgr);
            meshFullSamples.add((System.nanoTime() - t0) / 1_000_000.0);
            if (md.getTotalBytes() < 0) throw new AssertionError();
        }
        System.out.println("  buildMesh(chunk, mgr) [incl. 3x3]:    " + Stats.compute(meshFullSamples).formatMs());
    }

    private static void runMeshingContentionMicro() throws Exception {
        System.out.println("\n[M4] Meshing Retry & Stale Discard Under Concurrent Edits (500 ms window)");
        ChunkManager mgr = new ChunkManager(1, SEED, null, WorldBounds.DEFAULT);
        SamplingMetrics sm = new SamplingMetrics();
        mgr.getMesher().setMetrics(sm);
        mgr.waitForInitialChunks(71, 71, 1);
        Chunk target = mgr.getChunk(71, 71);
        ChunkPos pos = target.getPos();

        sm.reset();
        AtomicBoolean stop = new AtomicBoolean(false);
        Thread mutator = new Thread(() -> {
            int i = 0;
            while (!stop.get()) {
                target.setBlockState(8, 64 + (i & 3), 8, (i & 1) == 0 ? Blocks.STONE.getDefaultState() : Blocks.COBBLESTONE.getDefaultState());
                i++;
                try { Thread.sleep(1); } catch (InterruptedException e) { break; }
            }
        }, "PerfMutator");
        mutator.start();

        int syncCalls = 30;
        for (int i = 0; i < syncCalls; i++) {
            mgr.rebuildSingleMesh(pos);
        }
        stop.set(true);
        mutator.join(2000);
        mgr.shutdown();

        System.out.printf("  syncCalls=%d | published=%d | retries=%d | staleDiscards=%d | syncToAsyncHandoffs=%d%n",
                syncCalls, sm.meshPublished.get(), sm.meshRetries.get(),
                sm.meshStaleDiscards.get(), sm.meshSyncHandoffs.get());
    }

    private static void runSerializationMicro(Chunk center) throws Exception {
        System.out.println("\n[M5] ChunkSerializer V3 Serialization (single chunk 71,71)");
        Chunk.VoxelSnapshot snap = center.createSnapshot();
        int payloadBytes = 0;
        for (int i = 0; i < WARMUP_MICRO; i++) {
            payloadBytes = ChunkSerializer.serialize(snap).length;
        }
        List<Double> samples = new ArrayList<>(MEASURE_SERIALIZE);
        for (int i = 0; i < MEASURE_SERIALIZE; i++) {
            long t0 = System.nanoTime();
            byte[] data = ChunkSerializer.serialize(snap);
            samples.add((System.nanoTime() - t0) / 1_000_000.0);
            payloadBytes = data.length;
        }
        System.out.println("  serialize(snapshot):                  " + Stats.compute(samples).formatMs());
        System.out.printf("  [EXACT] Raw voxel bytes: %,d B | Serialized V3 payload: %,d B (ratio %.2fx)%n",
                Chunk.TOTAL_VOXELS * Short.BYTES, payloadBytes,
                payloadBytes > 0 ? (Chunk.TOTAL_VOXELS * Short.BYTES) / (double) payloadBytes : 0.0);
    }

    private static void runRegionFileMicro(File tempDir, Chunk center) throws Exception {
        System.out.println("\n[M6] RegionFile Write Latency & Disk Overhead (PR 5 COW + JMCR V2 + Journal)");
        byte[] payload = ChunkSerializer.serialize(center);

        // Production mode: syncOnWrite = true
        File syncFile = new File(tempDir, "r.perf_sync.jmc");
        File syncJournal = new File(tempDir, "r.perf_sync.jmc.journal");
        List<Double> syncSamples = new ArrayList<>(MEASURE_REGION_SYNC);
        long syncWallStart;
        try (RegionFile rf = new RegionFile(syncFile, true)) {
            for (int i = 0; i < 5; i++) rf.writeChunkData(i, 0, payload);
            syncWallStart = System.nanoTime();
            for (int i = 0; i < MEASURE_REGION_SYNC; i++) {
                long t0 = System.nanoTime();
                rf.writeChunkData(i & 7, (i >> 3) & 3, payload);
                syncSamples.add((System.nanoTime() - t0) / 1_000_000.0);
            }
        }
        double syncWallSec = (System.nanoTime() - syncWallStart) / 1_000_000_000.0;
        long syncLogicalTotal = (long) MEASURE_REGION_SYNC * payload.length;
        long syncDiskTotal = syncFile.length() + syncJournal.length();
        System.out.println("  writeChunkData (syncOnWrite=true):    " + Stats.compute(syncSamples).formatMs());
        System.out.printf("    throughput=%.1f chunks/s (%.2f KiB/s logical) | logical=%d B/chunk | disk: .jmc=%,d B + .journal=%,d B = %,d B%n",
                MEASURE_REGION_SYNC / syncWallSec, (syncLogicalTotal / 1024.0) / syncWallSec,
                payload.length, syncFile.length(), syncJournal.length(), syncDiskTotal);

        // Comparison mode: syncOnWrite = false
        File nosyncFile = new File(tempDir, "r.perf_nosync.jmc");
        File nosyncJournal = new File(tempDir, "r.perf_nosync.jmc.journal");
        List<Double> nosyncSamples = new ArrayList<>(MEASURE_REGION_NOSYNC);
        long nosyncWallStart;
        try (RegionFile rf = new RegionFile(nosyncFile, false)) {
            for (int i = 0; i < 10; i++) rf.writeChunkData(i, 0, payload);
            nosyncWallStart = System.nanoTime();
            for (int i = 0; i < MEASURE_REGION_NOSYNC; i++) {
                long t0 = System.nanoTime();
                rf.writeChunkData(i & 7, (i >> 3) & 3, payload);
                nosyncSamples.add((System.nanoTime() - t0) / 1_000_000.0);
            }
            rf.sync();
        }
        double nosyncWallSec = (System.nanoTime() - nosyncWallStart) / 1_000_000_000.0;
        long nosyncLogicalTotal = (long) MEASURE_REGION_NOSYNC * payload.length;
        System.out.println("  writeChunkData (syncOnWrite=false):   " + Stats.compute(nosyncSamples).formatMs());
        System.out.printf("    throughput=%.1f chunks/s (%.2f MiB/s logical) | disk: .jmc=%,d B + .journal=%,d B = %,d B%n",
                MEASURE_REGION_NOSYNC / nosyncWallSec, (nosyncLogicalTotal / (1024.0 * 1024.0)) / nosyncWallSec,
                nosyncFile.length(), nosyncJournal.length(), nosyncFile.length() + nosyncJournal.length());
    }

    private static void runPersistenceBatchMicro(File tempDir, ChunkManager mgr) throws Exception {
        System.out.println("\n[M7] ChunkPersistence Batch Async Save (syncOnWrite=true, 25 dirty chunks)");
        File worldDir = new File(tempDir, "batch_world");
        ChunkPersistence persistence = new ChunkPersistence(worldDir, WorldBounds.DEFAULT);
        SamplingMetrics sm = new SamplingMetrics();
        persistence.setMetrics(sm);

        List<Chunk> batch = new ArrayList<>();
        for (int dz = 0; dz < 5; dz++) {
            for (int dx = 0; dx < 5; dx++) {
                Chunk c = new Chunk(70 + dx, 70 + dz);
                c.setBlockState(4, 64, 4, Blocks.COBBLESTONE.getDefaultState());
                batch.add(c);
            }
        }

        // Submit 5 staggered batches of 5 chunks to observe pending queue depth
        long t0 = System.nanoTime();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (int b = 0; b < 5; b++) {
            List<Chunk> sub = batch.subList(b * 5, (b + 1) * 5);
            futures.add(persistence.saveAllDirtyAsync(sub));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(30, TimeUnit.SECONDS);
        double wallMs = (System.nanoTime() - t0) / 1_000_000.0;
        persistence.close();

        long diskBytes = dirSizeBytes(new File(worldDir, "regions"));
        System.out.println("  per-chunk save (incl. serialize):     " + Stats.compute(sm.chunkSaveSamplesMs).formatMs());
        System.out.printf("  tasks: submitted=%d | active=%d | pending=%d | peakPending=%d | saved=%d | failed=%d%n",
                sm.saveTasksSubmitted.get(), sm.saveTasksActive.get(), sm.saveTasksPending.get(),
                sm.savePeakPending.get(), sm.chunksSaved.get(), sm.chunksFailed.get());
        System.out.printf("  wall=%.1f ms | throughput=%.1f chunks/s | logicalPayload=%,d B | diskTotal=%,d B (overhead %.2fx)%n",
                wallMs, sm.chunksSaved.get() / (wallMs / 1000.0),
                sm.logicalSaveBytes.get(), diskBytes,
                sm.logicalSaveBytes.get() > 0 ? (double) diskBytes / sm.logicalSaveBytes.get() : 0.0);
    }

    private static void runSustainedExplorationSimulation(File tempDir) throws Exception {
        System.out.println("  Scope: HEADLESS simulation of linear travel (+X) across " + EXPLORATION_STEPS
                + " chunks (renderDistance=" + EXPLORATION_RENDER_DISTANCE + ", unloadDistance="
                + (EXPLORATION_RENDER_DISTANCE + ChunkManager.UNLOAD_PADDING) + ").");
        System.out.println("  Exercises: TerrainGenerator, ChunkStreamer, chunk loading/unloading, block edits, ChunkMesher, syncOnWrite=true persistence.");
        System.out.println("  Excludes:  OpenGL rendering, GPU buffer upload, shaders, player physics, input, audio.");

        File worldDir = new File(tempDir, "exploration_world");
        ChunkManager mgr = new ChunkManager(EXPLORATION_RENDER_DISTANCE, SEED, worldDir, WorldBounds.DEFAULT);
        SamplingMetrics sm = new SamplingMetrics();
        mgr.getMesher().setMetrics(sm);
        mgr.getPersistence().setMetrics(sm);

        int startCx = 40;
        int cz = 64;

        // Warmup at spawn
        mgr.waitForInitialChunks(startCx, cz, EXPLORATION_RENDER_DISTANCE);
        sm.reset();

        long heapBefore = measuredUsedHeapAfterGc();
        long peakHeap = heapBefore;
        int totalUnloads = 0;
        int totalEdits = 0;
        int maxLoadedChunks = mgr.getLoadedChunkCount();

        long t0 = System.nanoTime();
        for (int step = 0; step < EXPLORATION_STEPS; step++) {
            int cx = startCx + step;
            mgr.updatePlayerPosition(cx, cz, 1.0f, 0.0f);

            // Simulate light continuous world edits (1 edit per step at player chunk)
            int wx = cx * 16 + 8;
            int wz = cz * 16 + 8;
            if (mgr.isChunkLoaded(cx, cz)) {
                mgr.setBlockStateAt(wx, 70, wz, (step & 1) == 0 ? Blocks.COBBLESTONE.getDefaultState() : Blocks.OAK_LOG.getDefaultState());
                totalEdits++;
            }

            mgr.processDirtyChunks();
            totalUnloads += mgr.processGpuUnloads(null);
            mgr.processGpuUploads(null);

            // Periodic save every 8 chunk steps (plus unload saves triggered automatically)
            if (step > 0 && step % 8 == 0) {
                mgr.saveAllModifiedChunksAsync();
            }

            // Allow background workers a realistic brief slice (~40ms per chunk step at sprint speed)
            Thread.sleep(40);
            maxLoadedChunks = Math.max(maxLoadedChunks, mgr.getLoadedChunkCount());
            if (step % 12 == 0) {
                peakHeap = Math.max(peakHeap, usedHeapRaw());
            }
        }

        // Flush remaining dirty chunks & drain unload queue cleanly
        mgr.saveAllModifiedChunksAsync().get(60, TimeUnit.SECONDS);
        mgr.processGpuUnloads(null);
        mgr.getPersistence().flushPendingSaves();
        double wallSec = (System.nanoTime() - t0) / 1_000_000_000.0;

        int endLoaded = mgr.getLoadedChunkCount();
        long heapAfter = measuredUsedHeapAfterGc();
        long regionBytes = dirSizeBytes(new File(worldDir, "regions"));
        File[] regionFiles = new File(worldDir, "regions").listFiles();
        int jmcCount = 0;
        int journalCount = 0;
        if (regionFiles != null) {
            for (File f : regionFiles) {
                if (f.getName().endsWith(".jmc")) jmcCount++;
                else if (f.getName().endsWith(".jmc.journal")) journalCount++;
            }
        }

        mgr.shutdown();

        System.out.printf("  Duration:      %.2f s | edits=%d | unloads=%d | loaded(end=%d, max=%d)%n",
                wallSec, totalEdits, totalUnloads, endLoaded, maxLoadedChunks);
        System.out.println("  Meshing:       " + Stats.compute(sm.meshBuildSamplesMs).formatMs());
        System.out.printf("    published=%d | retries=%d | staleDiscards=%d | syncHandoffs=%d | interleavedBytes=%,d B%n",
                sm.meshPublished.get(), sm.meshRetries.get(), sm.meshStaleDiscards.get(),
                sm.meshSyncHandoffs.get(), sm.meshInterleavedBytes.get());
        System.out.println("  Persistence:   " + Stats.compute(sm.chunkSaveSamplesMs).formatMs());
        System.out.printf("    tasks: submitted=%d | pending=%d | active=%d | peakPending=%d | saved=%d | failed=%d%n",
                sm.saveTasksSubmitted.get(), sm.saveTasksPending.get(), sm.saveTasksActive.get(),
                sm.savePeakPending.get(), sm.chunksSaved.get(), sm.chunksFailed.get());
        System.out.printf("    logicalPayload=%,d B | diskTotal=%,d B (%d .jmc, %d .jmc.journal)%n",
                sm.logicalSaveBytes.get(), regionBytes, jmcCount, journalCount);
        System.out.printf("  [MEASURED] Heap (GC-dependent): before=%.1f MiB | sampledPeak=%.1f MiB | after=%.1f MiB (delta=%+.1f MiB)%n",
                heapBefore / (1024.0 * 1024.0), peakHeap / (1024.0 * 1024.0),
                heapAfter / (1024.0 * 1024.0), (heapAfter - heapBefore) / (1024.0 * 1024.0));
    }

    private static long arrayBytes(float[] arr) {
        return arr == null ? 0L : (long) arr.length * Float.BYTES;
    }

    private static long arrayBytes(int[] arr) {
        return arr == null ? 0L : (long) arr.length * Integer.BYTES;
    }

    private static long dirSizeBytes(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        long total = 0L;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                total += f.isDirectory() ? dirSizeBytes(f) : f.length();
            }
        }
        return total;
    }

    private static long usedHeapRaw() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    private static long measuredUsedHeapAfterGc() throws InterruptedException {
        System.gc();
        Thread.sleep(50);
        System.gc();
        Thread.sleep(50);
        return usedHeapRaw();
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
