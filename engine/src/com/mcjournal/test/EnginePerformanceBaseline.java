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
 *      revision-mismatch retry/discard contention (execution vs end-to-end latency), serialization,
 *      RegionFile writes (syncOnWrite true vs false), and ChunkPersistence batch saving (split
 *      batch-level vs chunk-level queue metrics).
 *   2. Sustained exploration simulation (headless, 3 repeated seeded runs): linear player travel
 *      across multiple regions with chunk loading/unloading, block edits, meshing, and
 *      syncOnWrite=true persistence. Reports per-run stats and min/avg/max across run-level values
 *      (never averaging percentiles into a synthetic overall percentile).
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
    private static final int EXPLORATION_RUNS = 3;
    private static final int EXPLORATION_RENDER_DISTANCE = 4;
    private static final int EXPLORATION_STEPS = 48; // 48 chunk steps along +X crossing region boundaries

    /**
     * Thread-safe sample-collecting PipelineMetrics for exact percentile calculations.
     */
    private static final class SamplingMetrics implements PipelineMetrics {
        private final List<Double> meshExecSamplesMs = Collections.synchronizedList(new ArrayList<>());
        private final List<Double> meshE2eSamplesMs = Collections.synchronizedList(new ArrayList<>());
        private final List<Double> meshQueueWaitSamplesMs = Collections.synchronizedList(new ArrayList<>());
        private final List<Double> chunkSaveSamplesMs = Collections.synchronizedList(new ArrayList<>());

        private final AtomicLong meshRequests = new AtomicLong(0);
        private final AtomicLong meshCoalesced = new AtomicLong(0);
        private final AtomicLong meshScheduled = new AtomicLong(0);
        private final AtomicInteger meshPeakQueueDepth = new AtomicInteger(0);
        private final AtomicLong meshUploads = new AtomicLong(0);
        private final AtomicLong meshBuildAttempts = new AtomicLong(0);
        private final AtomicLong meshPublished = new AtomicLong(0);
        private final AtomicLong meshRetries = new AtomicLong(0);
        private final AtomicLong meshStaleDiscards = new AtomicLong(0);
        private final AtomicLong meshSyncHandoffs = new AtomicLong(0);
        private final AtomicLong meshInterleavedBytes = new AtomicLong(0);

        private final AtomicLong e2ePublished = new AtomicLong(0);
        private final AtomicLong e2eStaleDiscarded = new AtomicLong(0);
        private final AtomicLong e2eCancelled = new AtomicLong(0);
        private final AtomicLong e2eFailed = new AtomicLong(0);

        private final AtomicLong batchesSubmitted = new AtomicLong(0);
        private final AtomicLong rejectedBatches = new AtomicLong(0);
        private final AtomicInteger pendingBatches = new AtomicInteger(0);
        private final AtomicInteger activeBatches = new AtomicInteger(0);
        private final AtomicInteger peakPendingBatches = new AtomicInteger(0);

        private final AtomicLong chunksSubmitted = new AtomicLong(0);
        private final AtomicInteger pendingChunks = new AtomicInteger(0);
        private final AtomicInteger peakPendingChunks = new AtomicInteger(0);
        private final AtomicLong chunksCompleted = new AtomicLong(0);
        private final AtomicLong chunksFailed = new AtomicLong(0);
        private final AtomicLong logicalSaveBytes = new AtomicLong(0);

        void reset() {
            meshExecSamplesMs.clear();
            meshE2eSamplesMs.clear();
            meshQueueWaitSamplesMs.clear();
            chunkSaveSamplesMs.clear();
            meshRequests.set(0);
            meshCoalesced.set(0);
            meshScheduled.set(0);
            meshPeakQueueDepth.set(0);
            meshUploads.set(0);
            meshBuildAttempts.set(0);
            meshPublished.set(0);
            meshRetries.set(0);
            meshStaleDiscards.set(0);
            meshSyncHandoffs.set(0);
            meshInterleavedBytes.set(0);
            e2ePublished.set(0);
            e2eStaleDiscarded.set(0);
            e2eCancelled.set(0);
            e2eFailed.set(0);
            batchesSubmitted.set(0);
            rejectedBatches.set(0);
            pendingBatches.set(0);
            activeBatches.set(0);
            peakPendingBatches.set(0);
            chunksSubmitted.set(0);
            pendingChunks.set(0);
            peakPendingChunks.set(0);
            chunksCompleted.set(0);
            chunksFailed.set(0);
            logicalSaveBytes.set(0);
        }

        @Override
        public void recordMeshBuildAttempt(double execMs) {
            meshBuildAttempts.incrementAndGet();
            meshExecSamplesMs.add(execMs);
        }

        @Override
        public void recordMeshPublished(double execMs, int interleavedBytes) {
            meshPublished.incrementAndGet();
            meshInterleavedBytes.addAndGet(Math.max(0, interleavedBytes));
        }

        @Override
        public void recordMeshEndToEnd(double e2eMs, MeshOutcome outcome) {
            meshE2eSamplesMs.add(e2eMs);
            switch (outcome) {
                case PUBLISHED -> e2ePublished.incrementAndGet();
                case STALE_DISCARDED -> e2eStaleDiscarded.incrementAndGet();
                case CANCELLED -> e2eCancelled.incrementAndGet();
                case FAILED -> e2eFailed.incrementAndGet();
            }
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
        public void recordMeshRequest() {
            meshRequests.incrementAndGet();
        }

        @Override
        public void recordMeshCoalesced() {
            meshCoalesced.incrementAndGet();
        }

        @Override
        public void recordMeshScheduled() {
            meshScheduled.incrementAndGet();
        }

        @Override
        public void recordMeshQueueDepth(int depth) {
            meshPeakQueueDepth.accumulateAndGet(Math.max(0, depth), Math::max);
        }

        @Override
        public void recordMeshQueueWait(double waitMs) {
            meshQueueWaitSamplesMs.add(waitMs);
        }

        @Override
        public void recordMeshUpload() {
            meshUploads.incrementAndGet();
        }

        @Override
        public long recordSaveBatchEnqueuing(int chunkCount) {
            int pb = pendingBatches.incrementAndGet();
            int pc = pendingChunks.addAndGet(Math.max(0, chunkCount));
            return PipelineMetrics.packPending(pb, pc);
        }

        @Override
        public void recordSaveBatchAccepted(int chunkCount, long packedPendingAtEnqueue) {
            batchesSubmitted.incrementAndGet();
            chunksSubmitted.addAndGet(Math.max(0, chunkCount));
            peakPendingBatches.accumulateAndGet(
                    Math.max(0, PipelineMetrics.unpackPendingBatches(packedPendingAtEnqueue)), Math::max);
            peakPendingChunks.accumulateAndGet(
                    Math.max(0, PipelineMetrics.unpackPendingChunks(packedPendingAtEnqueue)), Math::max);
        }

        @Override
        public void recordSaveBatchRejected(int chunkCount) {
            pendingBatches.decrementAndGet();
            pendingChunks.addAndGet(-Math.max(0, chunkCount));
            rejectedBatches.incrementAndGet();
        }

        @Override
        public void recordSaveBatchStarted() {
            pendingBatches.decrementAndGet();
            activeBatches.incrementAndGet();
        }

        @Override
        public void recordSaveBatchFinished() {
            activeBatches.decrementAndGet();
        }

        @Override
        public void recordChunkSaveFinished(double ms, long logicalPayloadBytes, boolean succeeded) {
            pendingChunks.decrementAndGet();
            chunkSaveSamplesMs.add(ms);
            if (succeeded) {
                chunksCompleted.incrementAndGet();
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
            double[] arr;
            double sum = 0;
            synchronized (raw) {
                arr = new double[raw.size()];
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

    private record ExplorationRunResult(
            int runIndex,
            double wallSec,
            int edits,
            int unloadsDuringSim,
            int unloadsFinalDrain,
            int maxDuringSim,
            int loadedAfterDrain,
            int loadedAfterUnload,
            Stats meshExec,
            Stats meshE2e,
            Stats meshQueueWait,
            long meshRequests,
            long meshCoalesced,
            long meshScheduled,
            int meshPeakQueueDepth,
            long meshUploads,
            long meshAttempts,
            long meshPublished,
            long meshRetries,
            long meshStaleDiscards,
            long meshSyncHandoffs,
            long e2ePublished,
            long e2eStale,
            long e2eCancelled,
            long e2eFailed,
            long interleavedBytes,
            Stats saveLatency,
            double saveThroughputChunksPerSec,
            long batchesSubmitted,
            long rejectedBatches,
            int peakPendingBatches,
            long chunksSubmitted,
            int peakPendingChunks,
            long chunksCompleted,
            long chunksFailed,
            long logicalSaveBytes,
            long diskBytes,
            int jmcFiles,
            int journalFiles,
            double heapBeforeMiB,
            double heapPeakMiB,
            double heapAfterMiB
    ) {}

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("             JOURNAL-MC PR 6 — PERFORMANCE BASELINE REPORT                     ");
        System.out.println("===============================================================================");
        printEnvironment();

        File tempDir = Files.createTempDirectory("mcj_pr6_perf_").toFile();
        try {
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
            runPersistenceBatchMicro(tempDir);
            fixtureMgr.shutdown();

            System.out.println("\n--- CATEGORY 2: SUSTAINED EXPLORATION SIMULATION (HEADLESS, " + EXPLORATION_RUNS + " RUNS) ---");
            System.out.println("  Scope: HEADLESS simulation of linear travel (+X) across " + EXPLORATION_STEPS
                    + " chunks (renderDistance=" + EXPLORATION_RENDER_DISTANCE + ", unloadDistance="
                    + (EXPLORATION_RENDER_DISTANCE + ChunkManager.UNLOAD_PADDING) + ").");
            System.out.println("  Exercises: TerrainGenerator, ChunkStreamer, chunk loading/unloading, block edits, ChunkMesher, syncOnWrite=true persistence.");
            System.out.println("  Excludes:  OpenGL rendering, GPU buffer upload, shaders, player physics, input, audio.");
            System.out.println("  Queue def: A chunk enters pendingChunks when its batch is accepted by saveExecutor and leaves when its individual save finishes.");

            List<ExplorationRunResult> runs = new ArrayList<>();
            for (int r = 1; r <= EXPLORATION_RUNS; r++) {
                File runDir = new File(tempDir, "exploration_run_" + r);
                ExplorationRunResult res = runSingleExploration(runDir, r);
                runs.add(res);
                printExplorationRun(res);
            }
            printExplorationSummary(runs);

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
        System.out.printf("Warmup / Iter: micro warmup=%d, snapshot=%d, neighborhood=%d, mesh=%d, serialize=%d, explorationRuns=%d%n",
                WARMUP_MICRO, MEASURE_SNAPSHOT, MEASURE_NEIGHBORHOOD, MEASURE_MESH, MEASURE_SERIALIZE, EXPLORATION_RUNS);
        System.out.printf("Disk Sync:     RegionFile syncOnWrite=true (production) and false (comparison), clearly labeled%n");
    }

    private static void runMemoryAndArrayBreakdown(Chunk center, ChunkManager mgr) {
        System.out.println("\n[M1] Memory Breakdown (exact array payloads vs JVM estimates)");
        long chunkArrayBytes = (long) Chunk.TOTAL_VOXELS * Short.BYTES;
        long neighborhoodArrayBytes = 9L * chunkArrayBytes;

        ChunkNeighborhood nb = ChunkNeighborhood.of(center, mgr);
        ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(nb);

        long interleavedBytes = mesh.getTotalBytes();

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
        System.out.printf("  [EXACT] MeshData legacy arrays (removed):        0 bytes (0.00 KiB)%n");
        System.out.printf("  [EXACT] Total MeshData array payload:            %,d bytes (%.2f KiB) (100.0%% accounted by getTotalBytes())%n",
                interleavedBytes, interleavedBytes / 1024.0);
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
        System.out.println("\n[M4] Meshing Retry & Stale Discard Under Concurrent Edits");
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

        System.out.printf("  syncCalls=%d | attempts=%d | published=%d | retries=%d | staleDiscards=%d | syncToAsyncHandoffs=%d%n",
                syncCalls, sm.meshBuildAttempts.get(), sm.meshPublished.get(),
                sm.meshRetries.get(), sm.meshStaleDiscards.get(), sm.meshSyncHandoffs.get());
        System.out.println("  exec time:    " + Stats.compute(sm.meshExecSamplesMs).formatMs());
        System.out.printf("  end-to-end:   %s | outcomes(pub=%d, stale=%d, cancel=%d, fail=%d)%n",
                Stats.compute(sm.meshE2eSamplesMs).formatMs(),
                sm.e2ePublished.get(), sm.e2eStaleDiscarded.get(), sm.e2eCancelled.get(), sm.e2eFailed.get());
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

    private static void runPersistenceBatchMicro(File tempDir) throws Exception {
        System.out.println("\n[M7] ChunkPersistence Batch Async Save (syncOnWrite=true, 25 dirty chunks in 5 batches of 5)");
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
        System.out.printf("  batches: submitted=%d | rejected=%d | active=%d | pending=%d | peakPendingBatches=%d%n",
                sm.batchesSubmitted.get(), sm.rejectedBatches.get(), sm.activeBatches.get(),
                sm.pendingBatches.get(), sm.peakPendingBatches.get());
        System.out.printf("  chunks:  submitted=%d | pending=%d | peakPendingChunks=%d | completed=%d | failed=%d%n",
                sm.chunksSubmitted.get(), sm.pendingChunks.get(), sm.peakPendingChunks.get(),
                sm.chunksCompleted.get(), sm.chunksFailed.get());
        System.out.printf("  wall=%.1f ms | throughput=%.1f chunks/s | logicalPayload=%,d B | diskTotal=%,d B (overhead %.2fx)%n",
                wallMs, sm.chunksCompleted.get() / (wallMs / 1000.0),
                sm.logicalSaveBytes.get(), diskBytes,
                sm.logicalSaveBytes.get() > 0 ? (double) diskBytes / sm.logicalSaveBytes.get() : 0.0);
    }

    private static ExplorationRunResult runSingleExploration(File worldDir, int runIndex) throws Exception {
        ChunkManager mgr = new ChunkManager(EXPLORATION_RENDER_DISTANCE, SEED, worldDir, WorldBounds.DEFAULT);
        SamplingMetrics sm = new SamplingMetrics();
        mgr.getMesher().setMetrics(sm);
        mgr.getPersistence().setMetrics(sm);

        int startCx = 40;
        int cz = 64;

        mgr.waitForInitialChunks(startCx, cz, EXPLORATION_RENDER_DISTANCE);
        sm.reset();

        long heapBefore = measuredUsedHeapAfterGc();
        long peakHeap = heapBefore;
        int unloadsDuringSim = 0;
        int totalEdits = 0;
        int maxDuringSim = mgr.getLoadedChunkCount();

        long t0 = System.nanoTime();
        for (int step = 0; step < EXPLORATION_STEPS; step++) {
            int cx = startCx + step;
            mgr.updatePlayerPosition(cx, cz, 1.0f, 0.0f);

            int wx = cx * 16 + 8;
            int wz = cz * 16 + 8;
            if (mgr.isChunkLoaded(cx, cz)) {
                mgr.setBlockStateAt(wx, 70, wz, (step & 1) == 0 ? Blocks.COBBLESTONE.getDefaultState() : Blocks.OAK_LOG.getDefaultState());
                totalEdits++;
            }

            mgr.processDirtyChunks();
            unloadsDuringSim += mgr.processGpuUnloads(null);
            mgr.processGpuUploads(null);

            if (step > 0 && step % 8 == 0) {
                mgr.saveAllModifiedChunksAsync();
            }

            Thread.sleep(40);
            maxDuringSim = Math.max(maxDuringSim, mgr.getLoadedChunkCount());
            if (step % 12 == 0) {
                peakHeap = Math.max(peakHeap, usedHeapRaw());
            }
        }

        // Phase 1 drain: wait for workers to finish & flush pending saves
        mgr.saveAllModifiedChunksAsync().get(60, TimeUnit.SECONDS);
        mgr.getPersistence().flushPendingSaves();
        int loadedAfterDrain = mgr.getLoadedChunkCount();

        // Phase 2 unload completion: drain any remaining unload queue & flush triggered unload saves
        int unloadsFinalDrain = mgr.processGpuUnloads(null);
        mgr.getPersistence().flushPendingSaves();
        double wallSec = (System.nanoTime() - t0) / 1_000_000_000.0;

        int loadedAfterUnload = mgr.getLoadedChunkCount();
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

        Stats saveStats = Stats.compute(sm.chunkSaveSamplesMs);
        double saveThroughput = wallSec > 0 ? sm.chunksCompleted.get() / wallSec : 0.0;

        return new ExplorationRunResult(
                runIndex, wallSec, totalEdits, unloadsDuringSim, unloadsFinalDrain,
                maxDuringSim, loadedAfterDrain, loadedAfterUnload,
                Stats.compute(sm.meshExecSamplesMs),
                Stats.compute(sm.meshE2eSamplesMs),
                Stats.compute(sm.meshQueueWaitSamplesMs),
                sm.meshRequests.get(), sm.meshCoalesced.get(), sm.meshScheduled.get(),
                sm.meshPeakQueueDepth.get(), sm.meshUploads.get(),
                sm.meshBuildAttempts.get(), sm.meshPublished.get(),
                sm.meshRetries.get(), sm.meshStaleDiscards.get(), sm.meshSyncHandoffs.get(),
                sm.e2ePublished.get(), sm.e2eStaleDiscarded.get(), sm.e2eCancelled.get(), sm.e2eFailed.get(),
                sm.meshInterleavedBytes.get(),
                saveStats, saveThroughput,
                sm.batchesSubmitted.get(), sm.rejectedBatches.get(), sm.peakPendingBatches.get(),
                sm.chunksSubmitted.get(), sm.peakPendingChunks.get(),
                sm.chunksCompleted.get(), sm.chunksFailed.get(),
                sm.logicalSaveBytes.get(), regionBytes, jmcCount, journalCount,
                heapBefore / (1024.0 * 1024.0),
                peakHeap / (1024.0 * 1024.0),
                heapAfter / (1024.0 * 1024.0)
        );
    }

    private static void printExplorationRun(ExplorationRunResult r) {
        System.out.printf("%n  [Run %d] wall=%.2f s | edits=%d | unloads(sim=%d, final=%d)%n",
                r.runIndex, r.wallSec, r.edits, r.unloadsDuringSim, r.unloadsFinalDrain);
        System.out.printf("    loaded:          maxDuringSim=%d | loadedAfterDrain=%d | loadedAfterUnload=%d%n",
                r.maxDuringSim, r.loadedAfterDrain, r.loadedAfterUnload);
        System.out.println("    mesh exec:       " + r.meshExec.formatMs());
        System.out.println("    mesh end-to-end: " + r.meshE2e.formatMs());
        System.out.println("    mesh queue wait: " + r.meshQueueWait.formatMs() + " | peakQueueDepth=" + r.meshPeakQueueDepth);
        System.out.printf("      requests=%d | coalesced=%d | scheduled=%d | uploads=%d | staleRate=%.1f%%%n",
                r.meshRequests, r.meshCoalesced, r.meshScheduled, r.meshUploads,
                r.meshAttempts > 0 ? (100.0 * r.meshStaleDiscards / r.meshAttempts) : 0.0);
        System.out.printf("      attempts=%d | published=%d | retries=%d | staleDiscards=%d | syncHandoffs=%d | interleavedBytes=%,d B%n",
                r.meshAttempts, r.meshPublished, r.meshRetries, r.meshStaleDiscards, r.meshSyncHandoffs, r.interleavedBytes);
        System.out.printf("      e2e outcomes:  published=%d | stale=%d | cancelled=%d | failed=%d%n",
                r.e2ePublished, r.e2eStale, r.e2eCancelled, r.e2eFailed);
        System.out.println("    save latency:    " + r.saveLatency.formatMs());
        System.out.printf("      batches: submitted=%d | rejected=%d | peakPendingBatches=%d%n",
                r.batchesSubmitted, r.rejectedBatches, r.peakPendingBatches);
        System.out.printf("      chunks:  submitted=%d | peakPendingChunks=%d | completed=%d | failed=%d | throughput=%.2f chunks/s%n",
                r.chunksSubmitted, r.peakPendingChunks, r.chunksCompleted, r.chunksFailed, r.saveThroughputChunksPerSec);
        System.out.printf("      bytes:   logicalPayload=%,d B | diskTotal=%,d B (%d .jmc, %d .jmc.journal)%n",
                r.logicalSaveBytes, r.diskBytes, r.jmcFiles, r.journalFiles);
        System.out.printf("    [MEASURED] Heap (GC-dependent): before=%.1f MiB | sampledPeak=%.1f MiB | after=%.1f MiB (delta=%+.1f MiB)%n",
                r.heapBeforeMiB, r.heapPeakMiB, r.heapAfterMiB, r.heapAfterMiB - r.heapBeforeMiB);
    }

    private static void printExplorationSummary(List<ExplorationRunResult> runs) {
        System.out.println("\n  [3-Run Variability Summary — min / avg / max of run-level values]");
        System.out.println("  (Run-level p50/p95 are summarized as min/avg/max across runs, NOT pooled into a synthetic overall percentile.)");
        printMinAvgMax("wall (s)", runs.stream().mapToDouble(ExplorationRunResult::wallSec).toArray());
        printMinAvgMax("mesh exec avg (ms)", runs.stream().mapToDouble(r -> r.meshExec.avg).toArray());
        printMinAvgMax("mesh exec p50 (ms)", runs.stream().mapToDouble(r -> r.meshExec.p50).toArray());
        printMinAvgMax("mesh exec p95 (ms)", runs.stream().mapToDouble(r -> r.meshExec.p95).toArray());
        printMinAvgMax("mesh e2e avg (ms)", runs.stream().mapToDouble(r -> r.meshE2e.avg).toArray());
        printMinAvgMax("mesh e2e p50 (ms)", runs.stream().mapToDouble(r -> r.meshE2e.p50).toArray());
        printMinAvgMax("mesh e2e p95 (ms)", runs.stream().mapToDouble(r -> r.meshE2e.p95).toArray());
        printMinAvgMax("mesh queue wait avg (ms)", runs.stream().mapToDouble(r -> r.meshQueueWait.avg).toArray());
        printMinAvgMax("mesh queue wait p95 (ms)", runs.stream().mapToDouble(r -> r.meshQueueWait.p95).toArray());
        printMinAvgMax("mesh requests", runs.stream().mapToDouble(r -> r.meshRequests).toArray());
        printMinAvgMax("mesh coalesced", runs.stream().mapToDouble(r -> r.meshCoalesced).toArray());
        printMinAvgMax("mesh scheduled", runs.stream().mapToDouble(r -> r.meshScheduled).toArray());
        printMinAvgMax("mesh peakQueueDepth", runs.stream().mapToDouble(r -> r.meshPeakQueueDepth).toArray());
        printMinAvgMax("mesh uploads", runs.stream().mapToDouble(r -> r.meshUploads).toArray());
        printMinAvgMax("mesh attempts", runs.stream().mapToDouble(r -> r.meshAttempts).toArray());
        printMinAvgMax("mesh retries", runs.stream().mapToDouble(r -> r.meshRetries).toArray());
        printMinAvgMax("mesh stale discards", runs.stream().mapToDouble(r -> r.meshStaleDiscards).toArray());
        printMinAvgMax("mesh stale rate (%)", runs.stream().mapToDouble(r -> r.meshAttempts > 0 ? (100.0 * r.meshStaleDiscards / r.meshAttempts) : 0.0).toArray());
        printMinAvgMax("save latency avg (ms)", runs.stream().mapToDouble(r -> r.saveLatency.avg).toArray());
        printMinAvgMax("save latency p95 (ms)", runs.stream().mapToDouble(r -> r.saveLatency.p95).toArray());
        printMinAvgMax("save throughput (chunks/s)", runs.stream().mapToDouble(ExplorationRunResult::saveThroughputChunksPerSec).toArray());
        printMinAvgMax("peakPendingBatches", runs.stream().mapToDouble(r -> r.peakPendingBatches).toArray());
        printMinAvgMax("peakPendingChunks", runs.stream().mapToDouble(r -> r.peakPendingChunks).toArray());
        printMinAvgMax("heap sampledPeak (MiB)", runs.stream().mapToDouble(ExplorationRunResult::heapPeakMiB).toArray());
        printMinAvgMax("heap delta (MiB)", runs.stream().mapToDouble(r -> r.heapAfterMiB - r.heapBeforeMiB).toArray());
    }

    private static void printMinAvgMax(String label, double[] values) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        double sum = 0.0;
        for (double v : values) {
            min = Math.min(min, v);
            max = Math.max(max, v);
            sum += v;
        }
        double avg = values.length > 0 ? sum / values.length : 0.0;
        System.out.printf("    %-28s min=%.2f | avg=%.2f | max=%.2f%n", label, min, avg, max);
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
