package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.terrain.GeographyBiomeV6Config;
import com.mcjournal.world.terrain.RegionalTerrainV3;
import com.mcjournal.world.terrain.WorldGeographyField;
import com.mcjournal.world.terrain.WorldGeographyField.GeographySample;
import com.mcjournal.world.terrain.WorldGeographyField.SubmergedBasinMeta;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * E5.4 Stage 7 Test Suite: Comprehensive V6 geography &amp; biome acceptance suite.
 *
 * <p>Verifies all Rev 5.2.1 §6A hard invariants strictly across all 6 canonical seeds on
 * the exact {@code 251x251 = 63,001} geography grid (378,006 columns total), and reports
 * every §6B calibration objective transparently without weakening thresholds or hiding
 * unresolved follow-ups from Stage 5.</p>
 *
 * <p><strong>Scope:</strong> Verifies frozen V6 ({@code GEOGRAPHY_BIOME_GENERATION_VERSION == 6};
 * {@code CURRENT_GENERATION_VERSION == 7} as of E5.5 Stage 7). Does not run Stage 8 visual/performance benchmarks.</p>
 */
public class GeographyBiomeV6Test {

    private static final long[] CANONICAL_SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };

    private static final List<String> BIOME_IDS = GeographyBiomeV6Config.CANONICAL_BIOME_IDS;
    private static final int NUM_BIOMES = BIOME_IDS.size();
    private static final int GRID_DIM = 251;
    private static final int GRID_CELLS = GRID_DIM * GRID_DIM; // 63,001
    private static final int MIN_NINE_BIOME_CELLS = (int) Math.ceil(GRID_CELLS * 0.0025); // 158
    private static final int MIN_LARGEST_COMP = 16;

    private static final int IDX_PLAINS = 0;
    private static final int IDX_FOREST = 1;
    private static final int IDX_MOUNTAINS = 2;
    private static final int IDX_DESERT = 3;
    private static final int IDX_OCEAN = 4;
    private static final int IDX_DRIFTCOAST = 5;
    private static final int IDX_STATIC_MOOR = 6;
    private static final int IDX_STORMWOOD = 7;
    private static final int IDX_LANTERN_VALLEY = 8;
    private static final int IDX_MIRROR_TARN = 9;

    private static final int[][] DIRS4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public static void main(String[] args) throws Exception {
        System.out.println("==================================================================");
        System.out.println("  RUNNING E5.4 STAGE 7: GEOGRAPHY & BIOME V6 ACCEPTANCE SUITE     ");
        System.out.println("==================================================================");

        testVersionGateMemoryAndStage5Config();
        testDeterminismGeographyBiomeGridAndThreads();
        testSeed20261223SecondarySeasNonAdjacent();
        testSixSeedHardInvariantsAndCalibrationReport();

        System.out.println(">>> ALL STAGE 7 GEOGRAPHY & BIOME V6 HARD INVARIANTS PASSED! <<<\n");
    }

    private static void testVersionGateMemoryAndStage5Config() {
        System.out.print("[S7-01] Version gate (CURRENT==7, V6==6), memory payload & Stage 5 config... ");
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7
            : "CURRENT_GENERATION_VERSION must be 7 after E5.5 Stage 7 activation";
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert MIN_NINE_BIOME_CELLS == 158 : "Expected ceil(63001 * 0.0025) == 158, got " + MIN_NINE_BIOME_CELLS;

        GeographyBiomeV6Config.BiomeScoringWeights tarn = GeographyBiomeV6Config.DEFAULT.biomes().get(IDX_MIRROR_TARN);
        assert "mirror_tarn".equals(tarn.biomeId());
        assert Math.abs(tarn.wBonus() - 1.80) < 1e-12 : "Expected approved Stage 5 mirror_tarn wBonus=1.80";
        assert Math.abs(tarn.maxTotalBonus() - 1.80) < 1e-12 : "Expected approved Stage 5 mirror_tarn maxTotalBonus=1.80";

        long expectedBytes = (long) GRID_CELLS * 51L; // 3,213,051 B
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        TerrainGenerator gen = new TerrainGenerator(20261223L, b6);
        WorldGeographyField gf = gen.getGeographyField();
        assert gf != null;
        assert gf.getGridWidth() == GRID_DIM && gf.getGridDepth() == GRID_DIM;
        assert gf.getCellCount() == GRID_CELLS;
        assert gf.estimatedArrayBytes() == expectedBytes
            : "Expected " + expectedBytes + " B, got " + gf.estimatedArrayBytes();
        System.out.printf("PASSED (%d bytes / %.2f MiB)%n", expectedBytes, expectedBytes / (1024.0 * 1024.0));
    }

    private static void testDeterminismGeographyBiomeGridAndThreads() throws Exception {
        System.out.print("[S7-02] Determinism (geography, 251x251 biome grid & 8-thread chunks)... ");
        long seed = 20261223L;
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
        TerrainGenerator g1 = new TerrainGenerator(seed, b6);
        TerrainGenerator g2 = new TerrainGenerator(seed, b6);

        String geoHash1 = g1.getGeographyField().computeSha256();
        String geoHash2 = g2.getGeographyField().computeSha256();
        assert geoHash1.equals(geoHash2) : "Geography field SHA-256 mismatch across identical builds";

        String biomeHash1 = hashBiomeGrid(g1);
        String biomeHash2 = hashBiomeGrid(g2);
        assert biomeHash1.equals(biomeHash2) : "251x251 biome grid SHA-256 mismatch across identical builds";

        int[][] coords = {
            {20, 20}, {40, 60}, {60, 40}, {78, 78},
            {90, 50}, {50, 100}, {110, 80}, {70, 120}
        };
        String[] seqHashes = new String[coords.length];
        for (int i = 0; i < coords.length; i++) {
            seqHashes[i] = hashChunk(g1.generateChunk(coords[i][0], coords[i][1]));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int[] cc : coords) {
                tasks.add(() -> hashChunk(g2.generateChunk(cc[0], cc[1])));
            }
            List<Future<String>> futures = pool.invokeAll(tasks);
            for (int i = 0; i < coords.length; i++) {
                String parHash = futures.get(i).get();
                assert seqHashes[i].equals(parHash)
                    : "8-thread chunk hash mismatch at (" + coords[i][0] + "," + coords[i][1] + ")";
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.printf("PASSED (geo=%s.., grid=%s..)%n", geoHash1.substring(0, 10), biomeHash1.substring(0, 10));
    }

    private static void testSeed20261223SecondarySeasNonAdjacent() {
        System.out.print("[S7-03] Seed 20261223 qualifying marine basins are non-adjacent... ");
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        TerrainGenerator gen = new TerrainGenerator(20261223L, b6);
        WorldGeographyField gf = gen.getGeographyField();

        int adjViolations = 0;
        for (int iz = 0; iz < GRID_DIM; iz++) {
            for (int ix = 0; ix < GRID_DIM; ix++) {
                byte f = gf.getFlagsAtCell(ix, iz);
                if ((f & WorldGeographyField.QUALIFYING_OCEAN_MASK) == 0) continue;
                short id = gf.getSubmergedBasinIdAtCell(ix, iz);
                if (ix + 1 < GRID_DIM) {
                    byte fn = gf.getFlagsAtCell(ix + 1, iz);
                    if ((fn & WorldGeographyField.QUALIFYING_OCEAN_MASK) != 0
                            && gf.getSubmergedBasinIdAtCell(ix + 1, iz) != id) {
                        adjViolations++;
                    }
                }
                if (iz + 1 < GRID_DIM) {
                    byte fn = gf.getFlagsAtCell(ix, iz + 1);
                    if ((fn & WorldGeographyField.QUALIFYING_OCEAN_MASK) != 0
                            && gf.getSubmergedBasinIdAtCell(ix, iz + 1) != id) {
                        adjViolations++;
                    }
                }
            }
        }
        assert adjViolations == 0 : "Found " + adjViolations + " adjacent distinct qualifying ocean edges";
        assert gf.getSecondaryOceanCount() > 0 : "Expected qualifying secondary seas on seed 20261223";
        System.out.printf("PASSED (secondarySeas=%d, adjacentEdges=0)%n", gf.getSecondaryOceanCount());
    }

    private static void testSixSeedHardInvariantsAndCalibrationReport() {
        System.out.println("[S7-04] Exhaustive 6-seed 251x251 (378,006 cols) hard invariants & §6B metrics:");

        // Aggregate counters for §6B calibration report
        int[] aggCounts = new int[NUM_BIOMES];
        int[] aggTotalComps = new int[NUM_BIOMES];
        int[] aggTinyComps = new int[NUM_BIOMES];
        int aggGentleShoreTotal = 0, aggGentleShoreCoast = 0;
        int aggCoastTotal = 0, aggCoastWithin60 = 0;
        int aggColdTier3 = 0, aggTarnCaptured = 0;
        int aggValleyTotal = 0, aggValleySheltered = 0, aggValleyFlat = 0;
        int aggMoorTotal = 0, aggMoorDry = 0, aggMoorSteep = 0;
        int aggDesertTotal = 0, aggDesertSub = 0;
        int aggHighAltTotal = 0, aggHighAltMtn = 0;
        List<Integer> aggStormY = new ArrayList<>();

        int totalMismatch = 0;
        int totalDryOcean = 0;
        int totalCoastOver80 = 0;
        int totalBadTarn = 0;

        float[] weights = new float[NUM_BIOMES];

        for (long seed : CANONICAL_SEEDS) {
            WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            TerrainGenerator gen = new TerrainGenerator(seed, b6);
            WorldGeographyField gf = gen.getGeographyField();
            ClimateSampler cs = gen.getClimateSampler();
            BiomeSampler bs = gen.getBiomeSampler();

            int[] gridBiome = new int[GRID_CELLS];
            int[] seedCounts = new int[NUM_BIOMES];
            int seedMismatch = 0, seedDryOcean = 0, seedCoastOver80 = 0, seedBadTarn = 0;
            int seedColdTier3 = 0, seedTarnCaptured = 0;
            int seedGentleTotal = 0, seedGentleCoast = 0;
            int seedCoastWithin60 = 0;
            int seedHighAlt = 0, seedHighAltMtn = 0;

            for (int iz = 0; iz < GRID_DIM; iz++) {
                int wz = iz * 10;
                for (int ix = 0; ix < GRID_DIM; ix++) {
                    int wx = ix * 10;
                    int cell = iz * GRID_DIM + ix;

                    GeographySample gs = gf.sample(wx, wz);
                    ClimateParameters climate = cs.sample(wx, wz);
                    RegionalTerrainV3.SampleDetail detail = gen.sampleDetailV3(wx, wz);
                    double preRiverY = Math.clamp(
                        gen.getModifierPipeline().applyHeightModifiers(wx, wz, detail.preRiverRawHeight()), 40.0, 245.0
                    );
                    double effTemp = BiomeSampler.computeEffectiveTemperature(climate, (int) Math.round(preRiverY));

                    Biome resolved = gen.resolveBiomeAt(wx, wz);
                    int bIdx = bs.indexOf(resolved);
                    assert bIdx >= 0 && bIdx < NUM_BIOMES : "Unregistered biome returned: " + resolved;
                    gridBiome[cell] = bIdx;
                    seedCounts[bIdx]++;
                    aggCounts[bIdx]++;

                    // Visual-weight consistency invariant (argmaxFirst == authoritative biome)
                    gen.sampleBiomeVisualWeights(wx, wz, weights);
                    int wMax = BiomeSampler.argmaxFirst(weights);
                    if (wMax != bIdx) {
                        seedMismatch++;
                        totalMismatch++;
                    }

                    boolean isQualOcean = gs.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK);
                    boolean effectiveMarine = isQualOcean && preRiverY <= TerrainGenerator.SEA_LEVEL;
                    boolean isTier3 = gs.hasFlag(WorldGeographyField.FLAG_ALPINE_BASIN_COHERENT)
                        && effTemp <= -0.05 && gs.slope() <= 0.70f;
                    if (isTier3 && !effectiveMarine) {
                        seedColdTier3++;
                        aggColdTier3++;
                        if (bIdx == IDX_MIRROR_TARN) {
                            seedTarnCaptured++;
                            aggTarnCaptured++;
                        }
                    }

                    // Hard bounds
                    if (bIdx == IDX_OCEAN && !effectiveMarine) {
                        seedDryOcean++;
                        totalDryOcean++;
                    }
                    if (bIdx == IDX_DRIFTCOAST && gs.distQualifyingOcean() > 80.0f) {
                        seedCoastOver80++;
                        totalCoastOver80++;
                    }
                    if (bIdx == IDX_MIRROR_TARN && (!isTier3 || effectiveMarine)) {
                        seedBadTarn++;
                        totalBadTarn++;
                    }

                    // §6B Calibration metrics
                    if (!effectiveMarine && gs.distQualifyingOcean() > 0.0f && gs.distQualifyingOcean() <= 15.0f
                            && preRiverY >= 63.0 && preRiverY <= 72.0 && gs.slope() <= 0.45f) {
                        seedGentleTotal++;
                        aggGentleShoreTotal++;
                        if (bIdx == IDX_DRIFTCOAST) {
                            seedGentleCoast++;
                            aggGentleShoreCoast++;
                        }
                    }
                    if (bIdx == IDX_DRIFTCOAST) {
                        aggCoastTotal++;
                        if (gs.distQualifyingOcean() <= 60.0f) {
                            seedCoastWithin60++;
                            aggCoastWithin60++;
                        }
                    }
                    if (bIdx == IDX_LANTERN_VALLEY) {
                        aggValleyTotal++;
                        if (gs.hasFlag(WorldGeographyField.FLAG_VALLEY_SHELTERED)) aggValleySheltered++;
                        if (gs.slope() < 0.25f) aggValleyFlat++;
                    }
                    if (bIdx == IDX_STATIC_MOOR) {
                        aggMoorTotal++;
                        if (climate.moisture() < 0.0) aggMoorDry++;
                        if (gs.slope() > 0.40f) aggMoorSteep++;
                    }
                    if (bIdx == IDX_STORMWOOD) {
                        aggStormY.add((int) Math.round(preRiverY));
                    }
                    if (bIdx == IDX_DESERT) {
                        aggDesertTotal++;
                        if (preRiverY <= TerrainGenerator.SEA_LEVEL) aggDesertSub++;
                    }
                    if (!effectiveMarine && preRiverY >= 126.0) {
                        seedHighAlt++;
                        aggHighAltTotal++;
                        if (bIdx == IDX_MOUNTAINS) {
                            seedHighAltMtn++;
                            aggHighAltMtn++;
                        }
                    }
                }
            }

            // Assert hard invariants per seed
            assert seedMismatch == 0 : "seed=" + seed + " had visual-weight mismatches: " + seedMismatch;
            assert seedDryOcean == 0 : "seed=" + seed + " had dry/non-marine ocean cells: " + seedDryOcean;
            assert seedCoastOver80 == 0 : "seed=" + seed + " had driftcoast > 80m: " + seedCoastOver80;
            assert seedBadTarn == 0 : "seed=" + seed + " had mirror_tarn outside Tier-3: " + seedBadTarn;

            // Conditional Mirror Tarn rule
            if (seedColdTier3 == 0) {
                assert seedCounts[IDX_MIRROR_TARN] == 0
                    : "seed=" + seed + " has 0 cold Tier-3 cells yet emitted mirror_tarn=" + seedCounts[IDX_MIRROR_TARN];
            }

            // Connected components per biome (4-connected on 251x251 grid)
            int[] maxComp = new int[NUM_BIOMES];
            int[] compCount = new int[NUM_BIOMES];
            int[] tinyComp = new int[NUM_BIOMES];
            computeComponents(gridBiome, compCount, tinyComp, maxComp);
            for (int b = 0; b < NUM_BIOMES; b++) {
                aggTotalComps[b] += compCount[b];
                aggTinyComps[b] += tinyComp[b];
            }

            // Check 9-biome presence (excl. mirror_tarn): >= 158 cells (0.25%) AND >= 1 comp >= 16 cells
            List<String> presenceMisses = new ArrayList<>();
            for (int b = 0; b < NUM_BIOMES; b++) {
                if (b == IDX_MIRROR_TARN) continue;
                if (seedCounts[b] < MIN_NINE_BIOME_CELLS || maxComp[b] < MIN_LARGEST_COMP) {
                    presenceMisses.add(BIOME_IDS.get(b) + "(" + seedCounts[b] + "c,max=" + maxComp[b] + ")");
                }
            }

            // Ocean metadata
            SubmergedBasinMeta pri = null;
            int secArea = 0;
            for (SubmergedBasinMeta m : gf.getSubmergedBasins()) {
                if (m.roleFlag() == WorldGeographyField.FLAG_MAIN_OCEAN) pri = m;
                else if (m.roleFlag() == WorldGeographyField.FLAG_SECONDARY_OCEAN) secArea += m.area();
            }
            double secPri = (pri != null && pri.area() > 0) ? (double) secArea / pri.area() : 0.0;

            System.out.printf(
                "  seed=%-10d | mismatch=%d | pri=%d(sec=%d,r=%.2f,q=%.3f,shoreC=%.3f) | coast<=60=%.1f%% gShore=%.1f%% | tarn=%d/%d | mtn126=%.1f%% | 9bMiss=%s%n",
                seed, seedMismatch,
                pri != null ? pri.area() : 0, gf.getSecondaryOceanCount(), secPri,
                pri != null ? pri.isoQ() : 0.0, gf.getMeanShoreCont(),
                pct(seedCoastWithin60, seedCounts[IDX_DRIFTCOAST]),
                pct(seedGentleCoast, seedGentleTotal),
                seedTarnCaptured, seedColdTier3,
                pct(seedHighAltMtn, seedHighAlt),
                presenceMisses.isEmpty() ? "NONE" : presenceMisses.toString()
            );

            assert presenceMisses.isEmpty()
                : "seed=" + seed + " failed 9-biome presence (>=158 cells & maxComp>=16): " + presenceMisses;
        }

        // §6B Aggregate Calibration Objectives Summary (reported honestly)
        Collections.sort(aggStormY);
        int stormMedianY = aggStormY.isEmpty() ? 0 : aggStormY.get(aggStormY.size() / 2);

        System.out.println("\n  --- §6B Aggregate Calibration Summary (6 seeds, 378,006 cells) ---");
        System.out.printf("  driftcoast gentle-shore capture : %5.2f%% (%d/%d) [obj >= 70%%]%n",
            pct(aggGentleShoreCoast, aggGentleShoreTotal), aggGentleShoreCoast, aggGentleShoreTotal);
        System.out.printf("  driftcoast within 60m           : %5.2f%% (%d/%d) [obj >= 90%%]%n",
            pct(aggCoastWithin60, aggCoastTotal), aggCoastWithin60, aggCoastTotal);
        System.out.printf("  mirror_tarn cold Tier-3 capture : %5.2f%% (%d/%d) [Stage 5 1.80 approved]%n",
            pct(aggTarnCaptured, aggColdTier3), aggTarnCaptured, aggColdTier3);
        System.out.printf("  lantern_valley sheltered / flat : %5.2f%% / %5.2f%% [obj >= 65%% / < 15%%]%n",
            pct(aggValleySheltered, aggValleyTotal), pct(aggValleyFlat, aggValleyTotal));
        System.out.printf("  static_moor dry / steep         : %5.2f%% / %5.2f%% [obj < 5%% / < 15%%]%n",
            pct(aggMoorDry, aggMoorTotal), pct(aggMoorSteep, aggMoorTotal));
        System.out.printf("  stormwood median preRiverY      : %d [obj >= 80]%n", stormMedianY);
        System.out.printf("  desert submerged (<=62)         : %5.2f%% (%d/%d) [obj < 5%%]%n",
            pct(aggDesertSub, aggDesertTotal), aggDesertSub, aggDesertTotal);
        System.out.printf("  mountains dominance (Y >= 126)  : %5.2f%% (%d/%d) [obj >= 90%%]%n",
            pct(aggHighAltMtn, aggHighAltTotal), aggHighAltMtn, aggHighAltTotal);
        System.out.println("  Per-biome coverage & tiny-component (area <= 3) rate:");
        int totalCellsAll = GRID_CELLS * CANONICAL_SEEDS.length;
        for (int b = 0; b < NUM_BIOMES; b++) {
            System.out.printf("    %-14s : %6.2f%% (%6d) | comps=%5d | tiny=%5.1f%%%n",
                BIOME_IDS.get(b), pct(aggCounts[b], totalCellsAll), aggCounts[b],
                aggTotalComps[b], pct(aggTinyComps[b], aggTotalComps[b]));
        }

        // Global hard assertions summary
        assert totalMismatch == 0 && totalDryOcean == 0 && totalCoastOver80 == 0 && totalBadTarn == 0;
        System.out.println("  PASSED (0 mismatches, 0 dry oceans, 0 coast>80m, 0 invalid tarns, 6/6 seeds 9-biome presence)");
    }

    private static void computeComponents(int[] gridBiome, int[] compCount, int[] tinyComp, int[] maxComp) {
        boolean[] vis = new boolean[GRID_CELLS];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int iz = 0; iz < GRID_DIM; iz++) {
            for (int ix = 0; ix < GRID_DIM; ix++) {
                int start = iz * GRID_DIM + ix;
                if (vis[start]) continue;
                int b = gridBiome[start];
                int size = 0;
                vis[start] = true;
                q.add(start);
                while (!q.isEmpty()) {
                    int u = q.poll();
                    size++;
                    int ux = u % GRID_DIM, uz = u / GRID_DIM;
                    for (int[] d : DIRS4) {
                        int nx = ux + d[0], nz = uz + d[1];
                        if (nx < 0 || nx >= GRID_DIM || nz < 0 || nz >= GRID_DIM) continue;
                        int v = nz * GRID_DIM + nx;
                        if (!vis[v] && gridBiome[v] == b) {
                            vis[v] = true;
                            q.add(v);
                        }
                    }
                }
                compCount[b]++;
                if (size <= 3) tinyComp[b]++;
                if (size > maxComp[b]) maxComp[b] = size;
            }
        }
    }

    private static String hashBiomeGrid(TerrainGenerator gen) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteBuffer buf = ByteBuffer.allocate(GRID_CELLS * 4);
        BiomeSampler bs = gen.getBiomeSampler();
        for (int iz = 0; iz < GRID_DIM; iz++) {
            int wz = iz * 10;
            for (int ix = 0; ix < GRID_DIM; ix++) {
                int wx = ix * 10;
                buf.putInt(bs.indexOf(gen.resolveBiomeAt(wx, wz)));
            }
        }
        md.update(buf.array());
        return toHex(md.digest());
    }

    private static String hashChunk(Chunk chunk) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteBuffer buf = ByteBuffer.allocate(Chunk.SIZE * Chunk.HEIGHT * Chunk.SIZE * 4);
        for (int y = 0; y < Chunk.HEIGHT; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    buf.putInt(chunk.getStateId(x, y, z));
                }
            }
        }
        md.update(buf.array());
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static double pct(int a, int b) {
        return b > 0 ? 100.0 * a / b : 0.0;
    }
}
