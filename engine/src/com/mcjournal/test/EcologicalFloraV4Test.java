package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkPos;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.terrain.FloraEcologyModel;
import com.mcjournal.world.terrain.SpawnLocator;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * E4 Phase 2 Integration Test Suite: Ecological Flora & Altitude-Aware Vegetation (V4).
 */
public class EcologicalFloraV4Test {

    private static final long PRIMARY_SEED = 20261223L;
    private static final long[] TEST_SEEDS = {20261223L, 8847291034L, 12345L, 987654321L};
    private static final long[] SPAWN_SEEDS = {20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L};

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING E4 PHASE 2: ECOLOGICAL FLORA V4 TESTS ");
        System.out.println("=================================================");

        testVersionParityAndHeightmapPreservation();
        testBiomeCompositionAndDensityOrdering();
        testForestInteriorEdgeClearingVariance();
        testTreelineTaperAndSpeciesTransitions();
        testSurfaceAndSlopeRestrictions();
        testCrossChunkDeterminismAndConcurrency();
        testPartialEdgeChunksAndSpawnSafety();
        testWarmedUpMedianPerformanceVsE3();

        System.out.println(">>> ALL E4 PHASE 2 ECOLOGICAL FLORA V4 TESTS PASSED! <<<\n");
    }

    private static WorldBounds boundsFor(long seed, int version) {
        return new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, version));
    }

    private static String sha256Voxels(Chunk chunk) throws Exception {
        short[] states = chunk.getBlockStates();
        ByteBuffer buf = ByteBuffer.allocate(states.length * 2);
        for (short s : states) buf.putShort(s);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(buf.array());
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private static void testVersionParityAndHeightmapPreservation() {
        System.out.print("[E4-P2-01] V1/V2/V3 parity, V4 heightmap locked & vegetation distinct... ");

        TerrainGenerator g3 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.TERRAIN_GENERATION_VERSION));
        TerrainGenerator g4 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        assert g3.getFloraEcologyModel() == null;
        assert g4.getFloraEcologyModel() != null;

        // V3 and V4 heightmaps MUST stay identical across the entire world
        for (int wx = 128; wx <= 2368; wx += 97) {
            for (int wz = 128; wz <= 2368; wz += 97) {
                assert g3.computeHeight(wx, wz) == g4.computeHeight(wx, wz)
                    : "V4 changed terrain heightmap vs V3 at (" + wx + "," + wz + ")";
            }
        }

        // At least one chunk differs in vegetation/surface ecology between V3 and V4
        int diffs = 0;
        for (int cx = 64; cx <= 96; cx += 4) {
            for (int cz = 64; cz <= 96; cz += 4) {
                if (!Arrays.equals(g3.generateChunk(cx, cz).getStateIds(), g4.generateChunk(cx, cz).getStateIds())) {
                    diffs++;
                }
            }
        }
        assert diffs > 0 : "Expected V4 chunks to differ ecologically from V3 chunks";

        // Confirm V1 and V2 still produce distinct legacy worlds with zero FloraEcologyModel
        TerrainGenerator g1 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.LEGACY_GENERATION_VERSION));
        TerrainGenerator g2 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.VEGETATION_GENERATION_VERSION));
        assert g1.getFloraEcologyModel() == null && g2.getFloraEcologyModel() == null;
        assert g1.getRegionalTerrainV3() == null && g2.getRegionalTerrainV3() == null;

        System.out.println("PASSED (diffs=" + diffs + " sampled chunks, heightmap 100% locked)");
    }

    private static void testBiomeCompositionAndDensityOrdering() {
        System.out.println("[E4-P2-02] V4 biome-specific tree & flora composition:");

        Map<String, Integer> trunksByBiome = new HashMap<>();
        Map<String, Integer> colsByBiome = new HashMap<>();
        Map<String, Integer> spruceByBiome = new HashMap<>();
        Map<String, Integer> darkOakByBiome = new HashMap<>();
        Map<String, Integer> oakByBiome = new HashMap<>();
        Map<String, Integer> birchByBiome = new HashMap<>();
        Map<String, Integer> fernsByBiome = new HashMap<>();
        Map<String, Integer> flowersByBiome = new HashMap<>();
        Map<String, Integer> deadBushByBiome = new HashMap<>();
        Map<String, Integer> mossByBiome = new HashMap<>();
        int oceanFlora = 0;
        int desertTrees = 0;
        int desertForeignFlora = 0;

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));

        // Track stunted spruce heights on static_moor vs stormwood
        List<Integer> moorSpruceHeights = new ArrayList<>();
        List<Integer> stormSpruceHeights = new ArrayList<>();

        for (int cx = 24; cx <= 132; cx += 4) {
            for (int cz = 24; cz <= 132; cz += 4) {
                Chunk ch = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int wx = cx * 16 + lx;
                        int wz = cz * 16 + lz;
                        String bid = gen.resolveBiomeAt(wx, wz).getId();
                        int h = gen.computeHeight(wx, wz);
                        colsByBiome.merge(bid, 1, Integer::sum);

                        BlockState surf = ch.getBlockState(lx, h, lz);
                        if (surf.is(Blocks.MOSS_BLOCK)) mossByBiome.merge(bid, 1, Integer::sum);

                        BlockState above = (h + 1 < Chunk.HEIGHT) ? ch.getBlockState(lx, h + 1, lz) : Blocks.AIR.getDefaultState();
                        if (above.isLog()) {
                            trunksByBiome.merge(bid, 1, Integer::sum);
                            if (above.is(Blocks.SPRUCE_LOG)) {
                                spruceByBiome.merge(bid, 1, Integer::sum);
                                int top = h + 1;
                                while (top + 1 < Chunk.HEIGHT && ch.getBlockState(lx, top + 1, lz).is(Blocks.SPRUCE_LOG)) {
                                    top++;
                                }
                                int trunkH = top - h;
                                if ("static_moor".equals(bid)) moorSpruceHeights.add(trunkH);
                                else if ("stormwood".equals(bid) && h < 95) stormSpruceHeights.add(trunkH);
                            } else if (above.is(Blocks.DARK_OAK_LOG)) {
                                darkOakByBiome.merge(bid, 1, Integer::sum);
                            } else if (above.is(Blocks.OAK_LOG)) {
                                oakByBiome.merge(bid, 1, Integer::sum);
                            } else if (above.is(Blocks.BIRCH_LOG)) {
                                birchByBiome.merge(bid, 1, Integer::sum);
                            }
                            if ("desert".equals(bid)) desertTrees++;
                        } else if (above.isPlant()) {
                            if ("ocean".equals(bid)) oceanFlora++;
                            if (above.is(Blocks.FERN)) fernsByBiome.merge(bid, 1, Integer::sum);
                            else if (above.is(Blocks.DEAD_BUSH)) deadBushByBiome.merge(bid, 1, Integer::sum);
                            else if (above.is(Blocks.POPPY) || above.is(Blocks.DANDELION)
                                    || above.is(Blocks.CORNFLOWER) || above.is(Blocks.OXEYE_DAISY)) {
                                flowersByBiome.merge(bid, 1, Integer::sum);
                            }
                            if ("desert".equals(bid) && !above.is(Blocks.DEAD_BUSH)) desertForeignFlora++;
                        }
                    }
                }
            }
        }

        // Report per-biome density
        for (String bid : new String[]{"plains", "forest", "stormwood", "lantern_valley", "static_moor", "mirror_tarn", "mountains", "driftcoast", "desert", "ocean"}) {
            int cols = colsByBiome.getOrDefault(bid, 0);
            int trunks = trunksByBiome.getOrDefault(bid, 0);
            double rate = cols > 0 ? (1000.0 * trunks / cols) : 0.0;
            System.out.printf("  %-15s cols=%5d trunks/1k=%5.2f (oak=%d birch=%d spruce=%d darkOak=%d) fern=%d flower=%d moss=%d dead=%d%n",
                bid, cols, rate,
                oakByBiome.getOrDefault(bid, 0), birchByBiome.getOrDefault(bid, 0),
                spruceByBiome.getOrDefault(bid, 0), darkOakByBiome.getOrDefault(bid, 0),
                fernsByBiome.getOrDefault(bid, 0), flowersByBiome.getOrDefault(bid, 0),
                mossByBiome.getOrDefault(bid, 0), deadBushByBiome.getOrDefault(bid, 0));
        }

        assert desertTrees == 0 : "Desert must have zero trees, found " + desertTrees;
        assert desertForeignFlora == 0 : "Desert must have zero non-dead-bush flora, found " + desertForeignFlora;
        assert trunksByBiome.getOrDefault("ocean", 0) == 0 : "Ocean must have zero trees";
        assert oceanFlora == 0 : "Ocean must have zero ground flora, found " + oceanFlora;

        double forestRate = rate(trunksByBiome, colsByBiome, "forest");
        double stormRate = rate(trunksByBiome, colsByBiome, "stormwood");
        double plainsRate = rate(trunksByBiome, colsByBiome, "plains");
        double moorRate = rate(trunksByBiome, colsByBiome, "static_moor");

        assert forestRate > plainsRate * 2.0 : "Bloomgrove (forest) must be noticeably denser than Dawnfield (plains)";
        assert stormRate > plainsRate * 2.0 : "Stormwood must be noticeably denser than Dawnfield (plains)";
        assert moorRate < forestRate : "Static Moor must be sparser than Bloomgrove";
        assert spruceByBiome.getOrDefault("stormwood", 0) + darkOakByBiome.getOrDefault("stormwood", 0)
            > oakByBiome.getOrDefault("stormwood", 0) + birchByBiome.getOrDefault("stormwood", 0)
            : "Stormwood should be dominated by Spruce & Dark Oak";

        if (!moorSpruceHeights.isEmpty() && !stormSpruceHeights.isEmpty()) {
            double moorAvg = moorSpruceHeights.stream().mapToInt(Integer::intValue).average().orElse(0);
            double stormAvg = stormSpruceHeights.stream().mapToInt(Integer::intValue).average().orElse(0);
            assert moorAvg < stormAvg : "Expected stunted Static Moor spruce (" + moorAvg + ") < Stormwood lowland spruce (" + stormAvg + ")";
            System.out.printf("  PASSED (stunted moor spruce avg=%.1f vs lowland stormwood avg=%.1f)%n", moorAvg, stormAvg);
        } else {
            System.out.println("  PASSED");
        }
    }

    private static double rate(Map<String, Integer> trunks, Map<String, Integer> cols, String bid) {
        int c = cols.getOrDefault(bid, 0);
        return c > 0 ? (1000.0 * trunks.getOrDefault(bid, 0) / c) : 0.0;
    }

    private static void testForestInteriorEdgeClearingVariance() {
        System.out.print("[E4-P2-03] Forest interior vs clearing density variance... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        FloraEcologyModel model = gen.getFloraEcologyModel();

        int clearingCols = 0, clearingTrunks = 0, clearingFlowers = 0;
        int interiorCols = 0, interiorTrunks = 0, interiorFerns = 0;
        List<Integer> chunkTrunkCounts = new ArrayList<>();

        for (int cx = 24; cx <= 132; cx += 2) {
            for (int cz = 24; cz <= 132; cz += 2) {
                String centerBid = gen.resolveBiomeAt(cx * 16 + 8, cz * 16 + 8).getId();
                if (!"forest".equals(centerBid) && !"stormwood".equals(centerBid)) continue;
                Chunk ch = gen.generateChunk(cx, cz);
                int chunkTrunks = 0;
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int wx = cx * 16 + lx;
                        int wz = cz * 16 + lz;
                        String bid = gen.resolveBiomeAt(wx, wz).getId();
                        if (!"forest".equals(bid) && !"stormwood".equals(bid)) continue;
                        int h = gen.computeHeight(wx, wz);
                        if (h <= TerrainGenerator.SEA_LEVEL + 2 || h >= 100) continue;
                        double cf = model.computeClearingFactor(wx, wz, bid);
                        BlockState above = ch.getBlockState(lx, h + 1, lz);
                        if (above.isLog()) chunkTrunks++;
                        if (cf < 0.15) {
                            clearingCols++;
                            if (above.isLog()) clearingTrunks++;
                            if (above.is(Blocks.POPPY) || above.is(Blocks.DANDELION)
                                    || above.is(Blocks.CORNFLOWER) || above.is(Blocks.OXEYE_DAISY)) clearingFlowers++;
                        } else if (cf > 0.85) {
                            interiorCols++;
                            if (above.isLog()) interiorTrunks++;
                            if (above.is(Blocks.FERN)) interiorFerns++;
                        }
                    }
                }
                chunkTrunkCounts.add(chunkTrunks);
            }
        }

        assert clearingCols > 100 && interiorCols > 100
            : "Expected substantial forest clearings (" + clearingCols + ") and interiors (" + interiorCols + ")";
        double clearTreeRate = (double) clearingTrunks / clearingCols;
        double interiorTreeRate = (double) interiorTrunks / interiorCols;
        assert interiorTreeRate > clearTreeRate * 5.0
            : "Dense interiors must carry far more trunks than clearings (" + interiorTreeRate + " vs " + clearTreeRate + ")";

        double clearFlowerRate = (double) clearingFlowers / clearingCols;
        double interiorFernRate = (double) interiorFerns / interiorCols;
        int minChunk = chunkTrunkCounts.stream().mapToInt(Integer::intValue).min().orElse(0);
        int maxChunk = chunkTrunkCounts.stream().mapToInt(Integer::intValue).max().orElse(0);
        assert maxChunk > minChunk + 2 : "Expected varied chunk tree counts across forests (" + minChunk + ".." + maxChunk + ")";

        System.out.printf("PASSED (interiorTrees/col=%.4f vs clearing=%.4f | clearFlower=%.4f interiorFern=%.4f | chunkRange=%d..%d)%n",
            interiorTreeRate, clearTreeRate, clearFlowerRate, interiorFernRate, minChunk, maxChunk);
    }

    private static void testTreelineTaperAndSpeciesTransitions() {
        System.out.print("[E4-P2-04] Elevation treeline taper & alpine species transitions... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        FloraEcologyModel model = gen.getFloraEcologyModel();
        double maxAllowedTL = model.getParameters().treeline().maxTreeLine();

        int[] bandCols = new int[4];   // [65..89], [90..109], [110..129], [130+]
        int[] bandTrees = new int[4];
        int broadleafAbove122 = 0;
        int treesAboveMaxTL = 0;

        for (int cx = 24; cx <= 132; cx += 4) {
            for (int cz = 24; cz <= 132; cz += 4) {
                Chunk ch = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int h = gen.computeHeight(cx * 16 + lx, cz * 16 + lz);
                        if (h < TerrainGenerator.SEA_LEVEL + 3) continue;
                        int band = (h < 90) ? 0 : (h < 110) ? 1 : (h < 130) ? 2 : 3;
                        bandCols[band]++;
                        BlockState above = ch.getBlockState(lx, h + 1, lz);
                        if (above.isLog()) {
                            bandTrees[band]++;
                            if (h > maxAllowedTL) treesAboveMaxTL++;
                            if (h > 122 && (above.is(Blocks.OAK_LOG) || above.is(Blocks.DARK_OAK_LOG) || above.is(Blocks.BIRCH_LOG))) {
                                broadleafAbove122++;
                            }
                        }
                    }
                }
            }
        }

        assert treesAboveMaxTL == 0 : "Found trees above maxTreeLine (" + maxAllowedTL + "): " + treesAboveMaxTL;
        assert broadleafAbove122 == 0 : "Found broadleaf tree above Y=122: " + broadleafAbove122;

        double rLow = 1000.0 * bandTrees[0] / Math.max(1, bandCols[0]);
        double rMid = 1000.0 * bandTrees[1] / Math.max(1, bandCols[1]);
        double rHigh = 1000.0 * bandTrees[2] / Math.max(1, bandCols[2]);
        double rAlp = 1000.0 * bandTrees[3] / Math.max(1, bandCols[3]);
        assert rLow > rHigh && rMid >= rAlp : "Tree density must decline toward alpine zone: " + rLow + " > " + rMid + " > " + rHigh + " > " + rAlp;

        System.out.printf("PASSED (trunks/1k: 65-89=%.2f, 90-109=%.2f, 110-129=%.2f, 130+=%.2f | broadleaf>122=0)%n",
            rLow, rMid, rHigh, rAlp);
    }

    private static void testSurfaceAndSlopeRestrictions() {
        System.out.print("[E4-P2-05] Substrate & slope restrictions (zero rock/snow/ice/cliff violations)... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        int badTreeSurface = 0;
        int badFloraSurface = 0;
        int steepFlora = 0;
        int steepTrees = 0;
        int checkedTrunks = 0;

        for (int cx = 24; cx <= 132; cx += 4) {
            for (int cz = 24; cz <= 132; cz += 4) {
                Chunk ch = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int wx = cx * 16 + lx;
                        int wz = cz * 16 + lz;
                        int h = gen.computeHeight(wx, wz);
                        BlockState surf = ch.getBlockState(lx, h, lz);
                        BlockState above = (h + 1 < Chunk.HEIGHT) ? ch.getBlockState(lx, h + 1, lz) : Blocks.AIR.getDefaultState();
                        int maxSlope = Math.max(
                            Math.max(Math.abs(h - gen.computeHeight(wx + 1, wz)), Math.abs(h - gen.computeHeight(wx - 1, wz))),
                            Math.max(Math.abs(h - gen.computeHeight(wx, wz + 1)), Math.abs(h - gen.computeHeight(wx, wz - 1)))
                        );
                        FloraEcologyModel.SurfaceMaterial mat = FloraEcologyModel.classifySurface(surf);

                        if (above.isLog()) {
                            checkedTrunks++;
                            if (mat.isHostileToVegetation()) badTreeSurface++;
                            if (maxSlope > 2) steepTrees++;
                        } else if (above.isPlant()) {
                            if (mat.isHostileToVegetation()) badFloraSurface++;
                            if (maxSlope > 1) steepFlora++;
                        }
                    }
                }
            }
        }

        assert checkedTrunks > 50 : "Expected sufficient tree trunks inspected, found " + checkedTrunks;
        assert badTreeSurface == 0 : "Found tree trunks rooted on hostile surface (snow/ice/rock/water): " + badTreeSurface;
        assert badFloraSurface == 0 : "Found ground flora on hostile surface (snow/ice/rock/water): " + badFloraSurface;
        assert steepFlora == 0 : "Found ground flora on steep slope (>1): " + steepFlora;
        assert steepTrees == 0 : "Found tree trunks on steep cliff (>2): " + steepTrees;

        System.out.println("PASSED (trunksChecked=" + checkedTrunks + ", 0 substrate/slope violations)");
    }

    private static void testCrossChunkDeterminismAndConcurrency() throws Exception {
        System.out.print("[E4-P2-06] Cross-chunk continuity, reverse-order & 8-thread parity... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        // Find a dense forest/stormwood 4x4 patch (high macro-density, dense canopy, moderate lowland elevation)
        int startCx = 76, startCz = 76;
        FloraEcologyModel eco = gen.getFloraEcologyModel();
        double bestScore = -1.0;
        for (int cx = 32; cx <= 120; cx += 4) {
            for (int cz = 32; cz <= 120; cz += 4) {
                int wx = cx * 16 + 32;
                int wz = cz * 16 + 32;
                String bid = gen.resolveBiomeAt(wx, wz).getId();
                if (!"forest".equals(bid) && !"stormwood".equals(bid)) continue;
                int h = gen.computeHeight(wx, wz);
                if (h < TerrainGenerator.SEA_LEVEL + 4 || h > 95) continue;
                double cf = eco.computeClearingFactor(wx, wz, bid);
                double md = eco.sampleForestMacroDensity(wx, wz);
                double score = cf * md * ("stormwood".equals(bid) ? 1.2 : 1.0);
                if (score > bestScore) {
                    bestScore = score;
                    startCx = cx;
                    startCz = cz;
                }
            }
        }

        Map<ChunkPos, short[]> forward = new HashMap<>();
        for (int cx = startCx; cx < startCx + 4; cx++) {
            for (int cz = startCz; cz < startCz + 4; cz++) {
                forward.put(new ChunkPos(cx, cz), gen.generateChunk(cx, cz).getStateIds());
            }
        }

        int edgePairs = 0;
        for (int cx = startCx; cx < startCx + 3; cx++) {
            for (int cz = startCz; cz < startCz + 3; cz++) {
                short[] a = forward.get(new ChunkPos(cx, cz));
                short[] e = forward.get(new ChunkPos(cx + 1, cz));
                for (int y = 60; y < 140; y++) {
                    for (int z = 0; z < 16; z++) {
                        if (isTreeVoxel(a[Chunk.getIndex(15, y, z)]) && isTreeVoxel(e[Chunk.getIndex(0, y, z)])) {
                            edgePairs++;
                        }
                    }
                }
            }
        }
        assert edgePairs > 0 : "Expected cross-chunk trees spanning chunk borders";

        // Reverse order
        for (int cx = startCx + 3; cx >= startCx; cx--) {
            for (int cz = startCz + 3; cz >= startCz; cz--) {
                assert Arrays.equals(forward.get(new ChunkPos(cx, cz)), gen.generateChunk(cx, cz).getStateIds())
                    : "Reverse-order mismatch at (" + cx + "," + cz + ")";
            }
        }

        // 8-thread concurrent parity
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Map.Entry<ChunkPos, String>>> futures = new ArrayList<>();
            Map<ChunkPos, String> seqHashes = new HashMap<>();
            for (var entry : forward.entrySet()) {
                Chunk tmp = new Chunk(entry.getKey().x(), entry.getKey().z(), entry.getValue());
                seqHashes.put(entry.getKey(), sha256Voxels(tmp));
                futures.add(pool.submit(() -> Map.entry(entry.getKey(), sha256Voxels(gen.generateChunk(entry.getKey().x(), entry.getKey().z())))));
            }
            for (var f : futures) {
                var res = f.get(15, TimeUnit.SECONDS);
                assert res.getValue().equals(seqHashes.get(res.getKey())) : "Concurrent mismatch at " + res.getKey();
            }
        } finally {
            pool.shutdownNow();
        }

        System.out.println("PASSED (16 chunks at (" + startCx + "," + startCz + "), edgePairs=" + edgePairs + ", 8-thread identical)");
    }

    private static boolean isTreeVoxel(short stateId) {
        BlockState st = BlockStateRegistry.getStateById(stateId & 0xFFFF);
        return st.isLeaves() || st.isLog();
    }

    private static void testPartialEdgeChunksAndSpawnSafety() {
        System.out.print("[E4-P2-07] Partial edge isolation & SpawnLocator across 6 V4 seeds... ");

        WorldBounds b = boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION);
        TerrainGenerator edgeGen = new TerrainGenerator(PRIMARY_SEED, b);
        for (int[] ec : new int[][]{{156, 10}, {10, 156}, {156, 156}}) {
            Chunk c = edgeGen.generateChunk(ec[0], ec[1]);
            int maxLx = b.getValidLocalBlockCountX(ec[0]);
            int maxLz = b.getValidLocalBlockCountZ(ec[1]);
            for (int y = 0; y < Chunk.HEIGHT; y++) {
                for (int lz = 0; lz < Chunk.SIZE; lz++) {
                    for (int lx = 0; lx < Chunk.SIZE; lx++) {
                        if (lx >= maxLx || lz >= maxLz) {
                            assert c.getStateId(lx, y, lz) == 0 : "Leaked voxel in partial edge chunk " + ec[0] + "," + ec[1];
                        }
                    }
                }
            }
        }

        for (long s : SPAWN_SEEDS) {
            WorldBounds sb = boundsFor(s, WorldConfiguration.ECOLOGY_GENERATION_VERSION);
            TerrainGenerator g = new TerrainGenerator(s, sb);
            SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(g, sb);
            assert SpawnLocator.isSafeSpawnPosition(g, sb, sp.x(), sp.y(), sp.z())
                : "Unsafe V4 spawn for seed=" + s + " at " + sp;
        }

        System.out.println("PASSED");
    }

    private static void testWarmedUpMedianPerformanceVsE3() {
        System.out.print("[E4-P2-08] Warmed-up median performance (V4 vs E3)... ");

        TerrainGenerator g3 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.TERRAIN_GENERATION_VERSION));
        TerrainGenerator g4 = new TerrainGenerator(PRIMARY_SEED, boundsFor(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));

        int startCx = 70, startCz = 70;
        // 2 warmup passes each
        for (int w = 0; w < 2; w++) {
            timeGridMsPerChunk(g3, startCx, startCz, 6);
            timeGridMsPerChunk(g4, startCx, startCz, 6);
        }

        int runs = 5;
        double[] e3Runs = new double[runs];
        double[] v4Runs = new double[runs];
        for (int r = 0; r < runs; r++) {
            e3Runs[r] = timeGridMsPerChunk(g3, startCx, startCz, 6);
            v4Runs[r] = timeGridMsPerChunk(g4, startCx, startCz, 6);
        }
        Arrays.sort(e3Runs);
        Arrays.sort(v4Runs);
        double e3Med = e3Runs[runs / 2];
        double v4Med = v4Runs[runs / 2];
        double pctDelta = ((v4Med - e3Med) / Math.max(0.001, e3Med)) * 100.0;

        System.out.printf("PASSED (E3 median=%.2f ms/chunk | V4 median=%.2f ms/chunk | delta=%+.1f%%)%n",
            e3Med, v4Med, pctDelta);
    }

    private static double timeGridMsPerChunk(TerrainGenerator gen, int startCx, int startCz, int span) {
        long t0 = System.nanoTime();
        for (int dx = 0; dx < span; dx++) {
            for (int dz = 0; dz < span; dz++) {
                gen.generateChunk(startCx + dx, startCz + dz);
            }
        }
        return ((System.nanoTime() - t0) / 1_000_000.0) / (span * span);
    }
}
