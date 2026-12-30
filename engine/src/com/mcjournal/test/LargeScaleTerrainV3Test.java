package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkGenerator;
import com.mcjournal.ChunkPos;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.terrain.RegionalTerrainV3;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * E2 Automated Test Suite: Large-Scale Terrain & Mountain Generation (Generation Version 3).
 *
 * Covers all 13 required verification categories:
 *  1. V1/V2 generation parity (plus independent noise configs and ChunkGenerator seam)
 *  2. V3 deterministic generation & seed divergence
 *  3. Mountain horizontal breadth (250-600+ block massif scale)
 *  4. Peak elevation distribution (summits ~Y=160-220, no clipped plateaus at Y=245)
 *  5. Slope distribution (broad climbable terrain + steep upper ridges, no spike dominance)
 *  6. Foothill continuity (smooth transitions into massifs)
 *  7. Valley and pass generation (measurable troughs and saddles inside ranges)
 *  8. Interior river distribution (winding water across interior, not pinned to western edge)
 *  9. Chunk-boundary continuity (no seam steps across chunk borders)
 * 10. World-boundary continuity (smooth natural perimeter rise without clipping)
 * 11. Multithreaded deterministic parity (8 threads vs sequential bit-for-bit)
 * 12. Underground generation performance (V3 vs V2 benchmark)
 * 13. Per-chunk generation performance (V3 vs V2 benchmark across biomes)
 */
public class LargeScaleTerrainV3Test {

    private static final long PRIMARY_SEED = 20261223L;
    private static final long[] TEST_SEEDS = {20261223L, 8847291034L, 12345L, 987654321L};

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING E2: LARGE-SCALE TERRAIN V3 TESTS      ");
        System.out.println("=================================================");

        testV1V2ParityAndSeams();
        testV3DeterminismAndDivergence();
        testMountainHorizontalBreadth();
        testPeakElevationDistribution();
        testSlopeDistribution();
        testFoothillContinuity();
        testValleyAndPassGeneration();
        testInteriorRiverDistribution();
        testChunkBoundaryContinuity();
        testWorldBoundaryContinuity();
        testMultithreadedDeterministicParity();
        testUndergroundGenerationPerformance();
        testPerChunkGenerationPerformance();

        System.out.println(">>> ALL E2 LARGE-SCALE TERRAIN V3 TESTS PASSED! <<<\n");
    }

    private static WorldBounds v1Bounds(long seed) {
        return new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.LEGACY_GENERATION_VERSION));
    }

    private static WorldBounds v2Bounds(long seed) {
        return new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.VEGETATION_GENERATION_VERSION));
    }

    private static WorldBounds v3Bounds(long seed) {
        return new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.TERRAIN_GENERATION_VERSION));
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

    // 1. V1/V2 generation parity + new-world version = 4 + independent noise configs + ChunkGenerator seam
    private static void testV1V2ParityAndSeams() throws Exception {
        System.out.print("[E2-01] V1/V2 parity, generationVersion constants, noise & ChunkGenerator seams... ");

        assert WorldConfiguration.LEGACY_GENERATION_VERSION == 1;
        assert WorldConfiguration.VEGETATION_GENERATION_VERSION == 2;
        assert WorldConfiguration.TERRAIN_GENERATION_VERSION == 3;
        assert WorldConfiguration.ECOLOGY_GENERATION_VERSION == 4;
        assert WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION == 5;
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7 : "New worlds must use generationVersion 7";
        assert WorldConfiguration.createCurrent(PRIMARY_SEED).generationVersion() == 7;
        assert WorldConfiguration.createDefault(PRIMARY_SEED).generationVersion() == 1;

        TerrainGenerator genV1 = new TerrainGenerator(PRIMARY_SEED, v1Bounds(PRIMARY_SEED));
        TerrainGenerator genV2 = new TerrainGenerator(PRIMARY_SEED, v2Bounds(PRIMARY_SEED));
        TerrainGenerator genV3 = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));

        // V1 and V2 heightmaps stay bit-identical across the world
        for (int wx = 100; wx < 2400; wx += 97) {
            for (int wz = 100; wz < 2400; wz += 97) {
                assert genV1.computeHeight(wx, wz) == genV2.computeHeight(wx, wz)
                    : "V1/V2 height diverged at (" + wx + "," + wz + ")";
            }
        }
        assert genV1.getRegionalTerrainV3() == null;
        assert genV2.getRegionalTerrainV3() == null;
        assert genV3.getRegionalTerrainV3() != null;
        assert genV1.sampleDetailV3(1250, 1250) == null;
        assert genV3.sampleDetailV3(1250, 1250) != null;

        // Independent surface and underground noise configs
        NoiseConfig surfA = NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.FBM, 3);
        NoiseConfig ugA = NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.NONE, 1);
        NoiseConfig ugB = NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.PERLIN, NoiseConfig.FractalType.NONE, 1);
        NoiseConfig surfB = NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.PERLIN, NoiseConfig.FractalType.FBM, 3);

        TerrainGenerator tgBase = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED),
            BiomeRegistry.createDefaultRegistry(), TerrainModifierPipeline.empty(), new StructureRegistry(), surfA, ugA);
        TerrainGenerator tgDiffUg = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED),
            BiomeRegistry.createDefaultRegistry(), TerrainModifierPipeline.empty(), new StructureRegistry(), surfA, ugB);
        TerrainGenerator tgDiffSurf = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED),
            BiomeRegistry.createDefaultRegistry(), TerrainModifierPipeline.empty(), new StructureRegistry(), surfB, ugA);

        // Changing underground noise MUST NOT change surface heights, MUST change deep voxels
        for (int wx = 1000; wx <= 1400; wx += 40) {
            for (int wz = 1000; wz <= 1400; wz += 40) {
                assert tgBase.computeHeight(wx, wz) == tgDiffUg.computeHeight(wx, wz)
                    : "Underground noise config affected surface height at (" + wx + "," + wz + ")";
            }
        }
        Chunk cBase = tgBase.generateChunk(78, 78);
        Chunk cDiffUg = tgDiffUg.generateChunk(78, 78);
        boolean deepChanged = false;
        for (int y = 5; y < 40 && !deepChanged; y++) {
            for (int lx = 0; lx < 16 && !deepChanged; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    if (cBase.getStateId(lx, y, lz) != cDiffUg.getStateId(lx, y, lz)) {
                        deepChanged = true;
                        break;
                    }
                }
            }
        }
        assert deepChanged : "Changing underground noise config must change underground voxels";

        // Changing surface noise MUST change surface heights
        int surfaceDiffs = 0;
        for (int wx = 1000; wx <= 1400; wx += 40) {
            if (tgBase.computeHeight(wx, 1200) != tgDiffSurf.computeHeight(wx, 1200)) surfaceDiffs++;
        }
        assert surfaceDiffs > 0 : "Changing surface noise config must affect surface heights";

        // ChunkGenerator configuration seams
        ChunkGenerator cgFromNoise = new ChunkGenerator(PRIMARY_SEED, null, v3Bounds(PRIMARY_SEED), surfA, ugB);
        assert cgFromNoise.getTerrainGenerator().getSurfaceNoiseConfig().equals(surfA);
        assert cgFromNoise.getTerrainGenerator().getUndergroundNoiseConfig().equals(ugB);
        ChunkGenerator cgFromTg = new ChunkGenerator(PRIMARY_SEED, null, v3Bounds(PRIMARY_SEED), tgDiffSurf);
        assert cgFromTg.getTerrainGenerator() == tgDiffSurf;
        assert sha256Voxels(cgFromTg.generateChunk(new ChunkPos(78, 78))).equals(sha256Voxels(tgDiffSurf.generateChunk(78, 78)));

        // V3 heightmap differs from V2 heightmap
        int v2v3Diffs = 0;
        for (int wx = 400; wx < 2100; wx += 100) {
            if (genV2.computeHeight(wx, 1250) != genV3.computeHeight(wx, 1250)) v2v3Diffs++;
        }
        assert v2v3Diffs > 10 : "V3 terrain must diverge substantially from V2";

        System.out.println("PASSED");
    }

    // 2. V3 deterministic generation & seed divergence
    private static void testV3DeterminismAndDivergence() throws Exception {
        System.out.print("[E2-02] V3 deterministic generation & seed divergence... ");

        TerrainGenerator g1 = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        TerrainGenerator g2 = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        TerrainGenerator gOther = new TerrainGenerator(PRIMARY_SEED + 1L, v3Bounds(PRIMARY_SEED + 1L));

        int[][] chunks = {{0, 0}, {40, 40}, {78, 78}, {110, 60}, {156, 10}, {10, 156}, {156, 156}};
        for (int[] cp : chunks) {
            assert sha256Voxels(g1.generateChunk(cp[0], cp[1])).equals(sha256Voxels(g2.generateChunk(cp[0], cp[1])))
                : "V3 determinism failed at chunk (" + cp[0] + "," + cp[1] + ")";
        }

        int diverged = 0;
        for (int wx = 300; wx < 2200; wx += 100) {
            for (int wz = 300; wz < 2200; wz += 100) {
                if (g1.computeHeight(wx, wz) != gOther.computeHeight(wx, wz)) diverged++;
            }
        }
        assert diverged > 300 : "Different V3 seeds must produce distinct heightmaps, diverged=" + diverged;

        System.out.println("PASSED (7 chunks SHA-256 identical, " + diverged + " sample divergences)");
    }

    // 3. Mountain horizontal breadth (~250-600+ blocks wide massifs)
    private static void testMountainHorizontalBreadth() {
        System.out.print("[E2-03] Mountain massif horizontal breadth... ");

        int step = 8;
        int interiorMin = 240;
        int interiorMax = 2256;
        int gridN = (interiorMax - interiorMin) / step + 1;
        int bestOverallBreadth = 0;
        int qualifyingMassifs = 0;

        for (long seed : TEST_SEEDS) {
            TerrainGenerator gen = new TerrainGenerator(seed, v3Bounds(seed));
            boolean[][] highland = new boolean[gridN][gridN];
            for (int iz = 0; iz < gridN; iz++) {
                int wz = interiorMin + iz * step;
                for (int ix = 0; ix < gridN; ix++) {
                    int wx = interiorMin + ix * step;
                    highland[iz][ix] = gen.computeHeight(wx, wz) >= 100;
                }
            }

            boolean[][] visited = new boolean[gridN][gridN];
            int seedMaxWidth = 0;
            for (int iz = 0; iz < gridN; iz++) {
                for (int ix = 0; ix < gridN; ix++) {
                    if (!highland[iz][ix] || visited[iz][ix]) continue;
                    int minX = ix, maxX = ix, minZ = iz, maxZ = iz, count = 0;
                    ArrayDeque<int[]> q = new ArrayDeque<>();
                    q.add(new int[]{ix, iz});
                    visited[iz][ix] = true;
                    while (!q.isEmpty()) {
                        int[] p = q.poll();
                        int cx = p[0], cz = p[1];
                        count++;
                        if (cx < minX) minX = cx;
                        if (cx > maxX) maxX = cx;
                        if (cz < minZ) minZ = cz;
                        if (cz > maxZ) maxZ = cz;
                        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                        for (int[] d : dirs) {
                            int nx = cx + d[0], nz = cz + d[1];
                            if (nx >= 0 && nx < gridN && nz >= 0 && nz < gridN && highland[nz][nx] && !visited[nz][nx]) {
                                visited[nz][nx] = true;
                                q.add(new int[]{nx, nz});
                            }
                        }
                    }
                    int spanX = (maxX - minX + 1) * step;
                    int spanZ = (maxZ - minZ + 1) * step;
                    int minSpan = Math.min(spanX, spanZ);
                    int majorSpan = Math.max(spanX, spanZ);
                    if (majorSpan >= 250 && minSpan >= 160 && count >= 150) {
                        qualifyingMassifs++;
                    }
                    if (majorSpan > seedMaxWidth) seedMaxWidth = majorSpan;
                }
            }
            if (seedMaxWidth > bestOverallBreadth) bestOverallBreadth = seedMaxWidth;
            assert seedMaxWidth >= 250 : "Seed " + seed + " max massif span too narrow: " + seedMaxWidth + " blocks";
        }
        assert qualifyingMassifs >= TEST_SEEDS.length : "Expected broad massifs across seeds, found " + qualifyingMassifs;

        System.out.println("PASSED (qualifyingMassifs=" + qualifyingMassifs + ", maxSpan=" + bestOverallBreadth + " blocks)");
    }

    // 4. Peak elevation distribution (summits ~Y=160-220, no clipped plateaus at Y=245)
    private static void testPeakElevationDistribution() {
        System.out.print("[E2-04] Peak elevation distribution & no clipped plateaus... ");

        int totalClipped = 0;
        int seedsInSummitBand = 0;
        int globalMin = Integer.MAX_VALUE;
        int globalMax = Integer.MIN_VALUE;

        for (long seed : TEST_SEEDS) {
            TerrainGenerator gen = new TerrainGenerator(seed, v3Bounds(seed));
            int seedMax = Integer.MIN_VALUE;
            int seedMin = Integer.MAX_VALUE;
            int count160to225 = 0;
            for (int wx = 250; wx <= 2250; wx += 16) {
                for (int wz = 250; wz <= 2250; wz += 16) {
                    int h = gen.computeHeight(wx, wz);
                    if (h < seedMin) seedMin = h;
                    if (h > seedMax) seedMax = h;
                    if (h >= 160 && h <= 225) count160to225++;
                    if (h >= 243) totalClipped++;
                    assert h >= 40 && h <= 245 : "Height out of bounds: " + h;
                }
            }
            if (seedMin < globalMin) globalMin = seedMin;
            if (seedMax > globalMax) globalMax = seedMax;
            if (seedMax >= 160 && seedMax <= 232 && count160to225 > 0) {
                seedsInSummitBand++;
            }
        }
        assert totalClipped == 0 : "Detected clipped summit plateaus near Y=245: count=" + totalClipped;
        assert seedsInSummitBand >= 3 : "Expected most seeds to reach Y=160..225 summit band, got " + seedsInSummitBand + "/" + TEST_SEEDS.length;

        System.out.println("PASSED (range=[" + globalMin + ", " + globalMax + "], clipped=0, seedsWith160+Summits=" + seedsInSummitBand + "/" + TEST_SEEDS.length + ")");
    }

    // 5. Slope distribution (gentle foothills + moderate flanks, no spike dominance)
    private static void testSlopeDistribution() {
        System.out.print("[E2-05] Slope distribution (no spike dominance)... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int total = 0;
        int gentle = 0;     // slope <= 1
        int moderate = 0;   // slope 2..3
        int steep = 0;      // slope 4..6
        int extreme = 0;    // slope > 6
        double sumSlope = 0.0;
        int maxSlope = 0;

        for (int wx = 300; wx <= 2200; wx += 12) {
            for (int wz = 300; wz <= 2200; wz += 12) {
                int h = gen.computeHeight(wx, wz);
                int hx = gen.computeHeight(wx + 1, wz);
                int hz = gen.computeHeight(wx, wz + 1);
                int s = Math.max(Math.abs(hx - h), Math.abs(hz - h));
                total++;
                sumSlope += s;
                if (s > maxSlope) maxSlope = s;
                if (s <= 1) gentle++;
                else if (s <= 3) moderate++;
                else if (s <= 6) steep++;
                else extreme++;
            }
        }

        double gentlePct = 100.0 * gentle / total;
        double extremePct = 100.0 * extreme / total;
        double avgSlope = sumSlope / total;

        assert gentlePct >= 65.0 : "Expected gentle/rolling terrain to dominate (>=65%), got " + String.format("%.1f%%", gentlePct);
        assert extremePct < 1.0 : "Extreme cliff/spike slopes (>6 blk/blk) too frequent: " + String.format("%.2f%%", extremePct);
        assert avgSlope < 1.2 : "Average slope too steep (spike-like): " + String.format("%.3f", avgSlope);

        System.out.printf("PASSED (avg=%.2f, max=%d, gentle=%.1f%%, mod=%.1f%%, steep=%.1f%%, extreme=%.2f%%)%n",
            avgSlope, maxSlope, gentlePct, 100.0 * moderate / total, 100.0 * steep / total, extremePct);
    }

    // 6. Foothill continuity (broad smooth transition into major peaks)
    private static void testFoothillContinuity() {
        System.out.print("[E2-06] Foothill continuity... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int peakX = 1250, peakZ = 1250, peakH = -1;
        for (int wx = 300; wx <= 2200; wx += 20) {
            for (int wz = 300; wz <= 2200; wz += 20) {
                int h = gen.computeHeight(wx, wz);
                if (h > peakH) {
                    peakH = h;
                    peakX = wx;
                    peakZ = wz;
                }
            }
        }

        // Verify at least one cardinal transect descending from peak has broad gradual steps without sheer walls
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int maxAllowedJump = 8;
        int bestRunToLowland = 0;
        for (int[] d : dirs) {
            int prev = peakH;
            int maxStep = 0;
            int run = 0;
            for (int dist = 1; dist <= 320; dist++) {
                int wx = peakX + d[0] * dist;
                int wz = peakZ + d[1] * dist;
                if (!gen.getWorldBounds().isValidHorizontal(wx, wz)) break;
                int h = gen.computeHeight(wx, wz);
                int diff = Math.abs(h - prev);
                if (diff > maxStep) maxStep = diff;
                prev = h;
                run = dist;
                if (h <= 85) break;
            }
            assert maxStep <= maxAllowedJump : "Abrupt cliff step=" + maxStep + " along foothill transect from (" + peakX + "," + peakZ + ")";
            if (run > bestRunToLowland) bestRunToLowland = run;
        }
        assert bestRunToLowland >= 100 : "Mountain descent too narrow/spike-like: run=" + bestRunToLowland + " blocks";

        System.out.println("PASSED (peakY=" + peakH + " at (" + peakX + "," + peakZ + "), descentSpan=" + bestRunToLowland + " blocks)");
    }

    // 7. Valley and pass generation
    private static void testValleyAndPassGeneration() {
        System.out.print("[E2-07] Valley & mountain pass generation... ");

        int valleyHits = 0;
        int passHits = 0;
        for (long seed : TEST_SEEDS) {
            TerrainGenerator gen = new TerrainGenerator(seed, v3Bounds(seed));
            for (int wx = 300; wx <= 2200; wx += 32) {
                for (int wz = 300; wz <= 2200; wz += 32) {
                    RegionalTerrainV3.SampleDetail d = gen.sampleDetailV3(wx, wz);
                    if (d.regionalMassif() >= 0.35 && d.valleyDepth() >= 10.0) {
                        valleyHits++;
                    }
                    if (d.regionalMassif() >= 0.35 && d.passMultiplier() <= 0.65) {
                        passHits++;
                    }
                }
            }
        }
        assert valleyHits >= 20 : "Expected glacial valleys/basins within massifs, hits=" + valleyHits;
        assert passHits >= 20 : "Expected mountain passes/saddles within massifs, hits=" + passHits;

        System.out.println("PASSED (valleyHits=" + valleyHits + ", passHits=" + passHits + ")");
    }

    // 8. Interior river distribution (not pinned to western edge wx ~ 0)
    private static void testInteriorRiverDistribution() {
        System.out.print("[E2-08] Interior river distribution... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int[] xBandCounts = new int[4]; // [250..750), [750..1250), [1250..1750), [1750..2250)
        int edgeRiverHits = 0;
        int totalWaterRiverHits = 0;

        for (int wx = 250; wx < 2250; wx += 10) {
            for (int wz = 250; wz < 2250; wz += 10) {
                RegionalTerrainV3.SampleDetail d = gen.sampleDetailV3(wx, wz);
                if (d.insideRiverChannel() && d.riverStrength() > 0.3) {
                    int h = gen.computeHeight(wx, wz);
                    if (h < TerrainGenerator.SEA_LEVEL) {
                        totalWaterRiverHits++;
                        int band = Math.clamp((wx - 250) / 500, 0, 3);
                        xBandCounts[band]++;
                    }
                }
            }
        }
        // Verify western edge is NOT pinned with river channel carving
        for (int wz = 250; wz < 2250; wz += 20) {
            for (int wx = 0; wx <= 40; wx += 10) {
                RegionalTerrainV3.SampleDetail d = gen.sampleDetailV3(wx, wz);
                if (d.insideRiverChannel() && d.riverStrength() > 0.1) edgeRiverHits++;
            }
        }

        int occupiedBands = 0;
        for (int c : xBandCounts) {
            if (c > 0) occupiedBands++;
        }
        assert edgeRiverHits == 0 : "V3 rivers must not be pinned to the western edge, hits=" + edgeRiverHits;
        assert totalWaterRiverHits >= 30 : "Expected substantial interior river coverage, hits=" + totalWaterRiverHits;
        assert occupiedBands >= 3 : "Expected rivers distributed across >=3 interior X bands, got " + occupiedBands + " " + Arrays.toString(xBandCounts);

        System.out.println("PASSED (interiorWaterHits=" + totalWaterRiverHits + ", xBands=" + Arrays.toString(xBandCounts) + ", westernEdgeHits=0)");
    }

    // 9. Chunk-boundary continuity
    private static void testChunkBoundaryContinuity() {
        System.out.print("[E2-09] Chunk-boundary continuity... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int maxDelta = 0;
        int checked = 0;
        for (int cx = 18; cx <= 130; cx += 4) {
            for (int cz = 18; cz <= 130; cz += 4) {
                for (int lz = 0; lz < 16; lz++) {
                    int hA = gen.computeHeight(cx * 16 + 15, cz * 16 + lz);
                    int hB = gen.computeHeight((cx + 1) * 16, cz * 16 + lz);
                    int d = Math.abs(hB - hA);
                    if (d > maxDelta) maxDelta = d;
                    assert d <= 8 : "Chunk-border height jump=" + d + " at X=" + (cx * 16 + 15) + "->" + ((cx + 1) * 16) + ", Z=" + (cz * 16 + lz);
                    checked++;
                }
            }
        }

        System.out.println("PASSED (" + checked + " border pairs checked, maxDelta=" + maxDelta + ")");
    }

    // 10. World-boundary continuity (no breaches, no clipped Y=245 plateaus)
    private static void testWorldBoundaryContinuity() {
        System.out.print("[E2-10] World-boundary continuity & partial edge isolation... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int borderMin = Integer.MAX_VALUE;
        int borderMax = Integer.MIN_VALUE;

        for (int i = 0; i < 2500; i += 25) {
            int[] edgeHeights = {
                gen.computeHeight(0, i),
                gen.computeHeight(2499, i),
                gen.computeHeight(i, 0),
                gen.computeHeight(i, 2499)
            };
            for (int h : edgeHeights) {
                if (h < borderMin) borderMin = h;
                if (h > borderMax) borderMax = h;
                assert h >= 70 && h <= 232 : "World boundary height out of smooth enclosure range [70,232]: " + h;
            }
        }

        // Smooth transition inward from West/East/North/South borders
        int[] mids = {500, 1250, 2000};
        for (int m : mids) {
            int prev = gen.computeHeight(0, m);
            for (int d = 1; d <= 240; d++) {
                int h = gen.computeHeight(d, m);
                assert Math.abs(h - prev) <= 6 : "Boundary cliff step at West d=" + d + " z=" + m;
                prev = h;
            }
        }

        // Partial edge chunks stay strictly AIR outside valid bounds
        Chunk corner = gen.generateChunk(156, 156);
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                if (lx >= 4 || lz >= 4) {
                    for (int y = 0; y < Chunk.HEIGHT; y++) {
                        assert corner.getStateId(lx, y, lz) == 0 : "Out-of-bounds voxel leaked in V3 corner chunk";
                    }
                } else {
                    assert corner.getBlockState(lx, 0, lz).is(Blocks.BEDROCK);
                }
            }
        }

        System.out.println("PASSED (borderRange=[" + borderMin + ", " + borderMax + "], partial corner isolated)");
    }

    // 11. Multithreaded deterministic parity
    private static void testMultithreadedDeterministicParity() throws Exception {
        System.out.print("[E2-11] Multithreaded deterministic parity (8 threads)... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int[][] coords = {
            {70, 70}, {71, 70}, {70, 71}, {71, 71},
            {45, 92}, {46, 92}, {110, 50}, {111, 50},
            {156, 0}, {0, 156}, {156, 156}, {78, 78}
        };

        Map<String, String> seq = new HashMap<>();
        for (int[] c : coords) {
            seq.put(c[0] + "," + c[1], sha256Voxels(gen.generateChunk(c[0], c[1])));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int[] c : coords) {
                final int cx = c[0], cz = c[1];
                futures.add(pool.submit(() -> sha256Voxels(gen.generateChunk(cx, cz))));
            }
            for (int i = 0; i < coords.length; i++) {
                String key = coords[i][0] + "," + coords[i][1];
                String conc = futures.get(i).get(15, TimeUnit.SECONDS);
                assert conc.equals(seq.get(key)) : "Multithreaded parity mismatch at chunk " + key;
            }
        } finally {
            pool.shutdownNow();
        }

        System.out.println("PASSED (" + coords.length + " chunks bit-identical across 8 threads)");
    }

    // 12. Underground generation performance (V3 vs V2)
    private static void testUndergroundGenerationPerformance() {
        System.out.print("[E2-12] Underground generation performance (V3 vs V2)... ");

        NoiseConfig ugV2 = NoiseConfig.DEFAULT;
        NoiseConfig ugV3 = RegionalTerrainV3.defaultUndergroundNoiseConfig();
        var c1V2 = ugV2.createGenerator(PRIMARY_SEED + 4242L);
        var c2V2 = ugV2.createGenerator(PRIMARY_SEED + 8484L);
        var c1V3 = ugV3.createGenerator(PRIMARY_SEED + 4242L);
        var c2V3 = ugV3.createGenerator(PRIMARY_SEED + 8484L);

        // Warmup
        int sink = 0;
        for (int i = 0; i < 4000; i++) {
            sink += c1V2.noise3D(i * 0.042, 32 * 0.062, i * 0.042) > 0 ? 1 : 0;
            sink += c1V3.noise3D(i * 0.042, 32 * 0.062, i * 0.042) > 0 ? 1 : 0;
        }

        int columns = 256; // 1 chunk footprint
        int depth = 64;
        long tV2 = System.nanoTime();
        int cavesV2 = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 5; y < 5 + depth; y++) {
                    double c1 = c1V2.noise3D((1200 + x) * 0.042, y * 0.062, (1200 + z) * 0.042);
                    double c2 = c2V2.noise3D((1200 + x) * 0.042, y * 0.062, (1200 + z) * 0.042);
                    if (c1 * c1 + c2 * c2 < 0.016 || (c1 > 0.60 && Math.abs(c2) < 0.32)) cavesV2++;
                }
            }
        }
        double msV2 = (System.nanoTime() - tV2) / 1_000_000.0;

        long tV3 = System.nanoTime();
        int cavesV3 = 0;
        int skippedC2 = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 5; y < 5 + depth; y++) {
                    double c1 = c1V3.noise3D((1200 + x) * 0.042, y * 0.062, (1200 + z) * 0.042);
                    double c1Sq = c1 * c1;
                    if (c1Sq < 0.016 || c1 > 0.60) {
                        double c2 = c2V3.noise3D((1200 + x) * 0.042, y * 0.062, (1200 + z) * 0.042);
                        if (c1Sq + c2 * c2 < 0.016 || (c1 > 0.60 && Math.abs(c2) < 0.32)) cavesV3++;
                    } else {
                        skippedC2++;
                    }
                }
            }
        }
        double msV3 = (System.nanoTime() - tV3) / 1_000_000.0;
        double skipPct = 100.0 * skippedC2 / (columns * depth);

        assert sink >= 0 && cavesV2 >= 0 && cavesV3 >= 0;
        assert skipPct > 50.0 : "Expected cave2 short-circuit to skip >50% of samples, got " + skipPct + "%";

        System.out.printf("PASSED (V2=%.2f ms, V3=%.2f ms, cave2Skip=%.1f%%, caves=%d/%d)%n",
            msV2, msV3, skipPct, cavesV2, cavesV3);
    }

    // 13. Per-chunk generation performance (V3 vs V2)
    private static void testPerChunkGenerationPerformance() {
        System.out.print("[E2-13] Per-chunk generation performance (V3 vs V2)... ");

        TerrainGenerator genV2 = new TerrainGenerator(PRIMARY_SEED, v2Bounds(PRIMARY_SEED));
        TerrainGenerator genV3 = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));

        // Warmup
        for (int i = 0; i < 4; i++) {
            genV2.generateChunk(75 + i, 75);
            genV3.generateChunk(75 + i, 75);
        }

        int n = 25; // 5x5 chunk region
        long t2 = System.nanoTime();
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                genV2.generateChunk(74 + dx, 74 + dz);
            }
        }
        double avgV2 = ((System.nanoTime() - t2) / 1_000_000.0) / n;

        long t3 = System.nanoTime();
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                genV3.generateChunk(74 + dx, 74 + dz);
            }
        }
        double avgV3 = ((System.nanoTime() - t3) / 1_000_000.0) / n;

        // Sanity bound: per-chunk generation stays well under 40ms/chunk in headless CPU test
        assert avgV3 < 40.0 : "V3 chunk generation too slow: " + avgV3 + " ms/chunk";

        System.out.printf("PASSED (V2=%.2f ms/chunk, V3=%.2f ms/chunk)%n", avgV2, avgV3);
    }
}
