package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.terrain.HybridTerrainV5Config;
import com.mcjournal.world.terrain.RegionalTerrainV3;
import com.mcjournal.world.terrain.SpawnLocator;

import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * V5 Phase 2 Integration Test Suite:
 * verifies live Hybrid V5 terrain/biome integration, elevated ocean guard, pre-river biome decoupling,
 * determinism, reverse/concurrent order invariance, cross-chunk continuity, edge chunks, spawn suitability,
 * and frozen V1–V4 parity.
 */
public class HybridTerrainV5IntegrationTest {

    private static final long PRIMARY_SEED = 20261223L;
    private static final long[] SEEDS = {20261223L, 8847291034L, 12345L, 987654321L, 10L, 404L};

    public static void main(String[] args) throws Exception {
        System.out.println("=========================================================");
        System.out.println("  RUNNING V5 PHASE 2: HYBRID TERRAIN INTEGRATION TESTS   ");
        System.out.println("=========================================================");

        testConfigWiringAndVersionIsolation();
        testElevatedOceanGuardAndLowOceanPreserved();
        testPreRiverBiomeDecoupling();
        testDeterminismReverseOrderAndConcurrency();
        testCrossChunkContinuityAndPartialEdgeChunks();
        testSpawnSuitabilityAndAllBiomesPresent();

        System.out.println(">>> ALL V5 PHASE 2 HYBRID INTEGRATION TESTS PASSED! <<<\n");
    }

    private static TerrainGenerator gen(long seed, int ver) {
        return new TerrainGenerator(seed, new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, ver)));
    }

    private static void testConfigWiringAndVersionIsolation() throws Exception {
        System.out.print("[V5-P2-01] V5 config wiring & frozen V1..V4 isolation... ");

        for (int ver : new int[]{1, 2, 3, 4}) {
            TerrainGenerator g = gen(PRIMARY_SEED, ver);
            assert g.getHybridTerrainV5Config() == null : "V" + ver + " must not instantiate V5 config";
        }
        TerrainGenerator g5 = gen(PRIMARY_SEED, 5);
        assert g5.getHybridTerrainV5Config() == HybridTerrainV5Config.CAL_FINAL_UPL;
        assert g5.getRegionalTerrainV3() != null;
        assert g5.getFloraEcologyModel() != null;

        // V5 output must differ from V4 on terrain/biome structure
        TerrainGenerator g4 = gen(PRIMARY_SEED, 4);
        int diffs = 0;
        for (int wx = 400; wx <= 2000; wx += 160) {
            for (int wz = 400; wz <= 2000; wz += 160) {
                if (g4.computeHeight(wx, wz) != g5.computeHeight(wx, wz)
                    || !g4.resolveBiomeAt(wx, wz).getId().equals(g5.resolveBiomeAt(wx, wz).getId())) {
                    diffs++;
                }
            }
        }
        assert diffs > 20 : "Expected significant V4 vs V5 terrain/biome divergence, got diffs=" + diffs;
        System.out.println("PASSED");
    }

    private static void testElevatedOceanGuardAndLowOceanPreserved() {
        System.out.print("[V5-P2-02] Elevated ocean guard (elev>=72) & low ocean intact... ");

        int lowOcean = 0;
        for (long seed : SEEDS) {
            TerrainGenerator g5 = gen(seed, 5);
            // Scan all 4 finite-world edges every 10 blocks
            for (int side = 0; side < 4; side++) {
                for (int p = 0; p <= 2499; p += 10) {
                    int wx = (side == 0) ? 0 : (side == 1) ? 2499 : p;
                    int wz = (side == 2) ? 0 : (side == 3) ? 2499 : p;
                    int y = g5.computeHeight(wx, wz);
                    String id = g5.resolveBiomeAt(wx, wz).getId();
                    assert !("ocean".equals(id) && y >= 72)
                        : "Elevated ocean escaped guard at seed=" + seed + " (" + wx + "," + wz + ") y=" + y;
                }
            }
            // Confirm legitimate low-elevation ocean remains plentiful in interior
            for (int wz = 240; wz <= 2240; wz += 80) {
                for (int wx = 240; wx <= 2240; wx += 80) {
                    int y = g5.computeHeight(wx, wz);
                    String id = g5.resolveBiomeAt(wx, wz).getId();
                    if ("ocean".equals(id) && y <= 62) lowOcean++;
                }
            }
        }
        assert lowOcean > 400 : "Expected plentiful low-elevation ocean in V5, got " + lowOcean;
        System.out.println("PASSED (lowOcean=" + lowOcean + ", elevatedEdgeOcean=0)");
    }

    private static void testPreRiverBiomeDecoupling() {
        System.out.print("[V5-P2-03] Pre-river elevation decouples biome from carved riverbeds... ");

        TerrainGenerator g5 = gen(PRIMARY_SEED, 5);
        int tested = 0;
        int oceanInCarvedRiver = 0;
        for (int wz = 300; wz <= 2200; wz += 20) {
            for (int wx = 300; wx <= 2200; wx += 20) {
                RegionalTerrainV3.SampleDetail d = g5.sampleDetailV3(wx, wz);
                if (d.insideRiverChannel() && d.preRiverRawHeight() >= 64.0) {
                    tested++;
                    Biome b = g5.resolveBiomeAt(wx, wz);
                    if ("ocean".equals(b.getId())) oceanInCarvedRiver++;
                }
            }
        }
        assert tested > 100 : "Expected >100 inland carved river channel samples, got " + tested;
        assert oceanInCarvedRiver == 0
            : "Carved inland riverbeds must not flip into ocean biome (found " + oceanInCarvedRiver + "/" + tested + ")";
        System.out.println("PASSED (riverSamples=" + tested + ", oceanStripes=0)");
    }

    private static void testDeterminismReverseOrderAndConcurrency() throws Exception {
        System.out.print("[V5-P2-04] V5 determinism, reverse-order, and multithreaded parity... ");

        int[][] coords = {{40, 40}, {41, 40}, {40, 41}, {78, 78}, {110, 65}, {156, 78}};
        TerrainGenerator fwd = gen(PRIMARY_SEED, 5);
        Map<String, String> baseline = new LinkedHashMap<>();
        for (int[] c : coords) {
            baseline.put(c[0] + "," + c[1], hashChunk(fwd.generateChunk(c[0], c[1])));
        }

        TerrainGenerator rev = gen(PRIMARY_SEED, 5);
        for (int i = coords.length - 1; i >= 0; i--) {
            int[] c = coords[i];
            String h = hashChunk(rev.generateChunk(c[0], c[1]));
            assert baseline.get(c[0] + "," + c[1]).equals(h)
                : "Reverse-order mismatch at chunk (" + c[0] + "," + c[1] + ")";
        }

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            TerrainGenerator conc = gen(PRIMARY_SEED, 5);
            List<Future<String>> futs = new ArrayList<>();
            for (int[] c : coords) {
                final int cx = c[0], cz = c[1];
                futs.add(pool.submit(() -> cx + "," + cz + "=" + hashChunk(conc.generateChunk(cx, cz))));
            }
            for (Future<String> f : futs) {
                String[] parts = f.get(30, TimeUnit.SECONDS).split("=");
                assert baseline.get(parts[0]).equals(parts[1])
                    : "Concurrent generation mismatch at chunk " + parts[0];
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("PASSED");
    }

    private static void testCrossChunkContinuityAndPartialEdgeChunks() {
        System.out.print("[V5-P2-05] Cross-chunk boundary continuity & partial edge chunks... ");

        TerrainGenerator g5 = gen(PRIMARY_SEED, 5);
        // Check seam height continuity between adjacent chunks (40,40) and (41,40)
        Chunk cA = g5.generateChunk(40, 40);
        Chunk cB = g5.generateChunk(41, 40);
        for (int lz = 0; lz < Chunk.SIZE; lz++) {
            int yA = findTopSolidY(cA, Chunk.SIZE - 1, lz);
            int yB = findTopSolidY(cB, 0, lz);
            assert Math.abs(yA - yB) <= 6 : "Seam cliff between (40,40) and (41,40) at lz=" + lz + ": " + yA + " vs " + yB;
        }
        // Partial edge chunks at world boundary (2500 = 156 * 16 + 4)
        Chunk east = g5.generateChunk(156, 78);
        Chunk corner = g5.generateChunk(156, 156);
        assert east != null && corner != null;
        for (int lx = 4; lx < Chunk.SIZE; lx++) {
            for (int lz = 0; lz < Chunk.SIZE; lz++) {
                assert east.getBlockState(lx, 64, lz).isAir() : "Out-of-bounds east partial chunk cell not air";
                assert corner.getBlockState(lx, 64, lz).isAir() : "Out-of-bounds corner partial chunk cell not air";
            }
        }
        System.out.println("PASSED");
    }

    private static void testSpawnSuitabilityAndAllBiomesPresent() {
        System.out.print("[V5-P2-06] Spawn suitability & all 10 biomes present... ");

        Set<String> seen = new HashSet<>();
        for (long seed : new long[]{20261223L, 8847291034L, 12345L}) {
            WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 5));
            TerrainGenerator g5 = new TerrainGenerator(seed, b);
            SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(g5, b);
            assert b.isValidHorizontal(sp.x(), sp.z()) : "Spawn out of bounds for seed=" + seed;
            assert sp.y() >= TerrainGenerator.SEA_LEVEL && sp.y() <= 140
                : "Unexpected spawn Y=" + sp.y() + " for seed=" + seed;

            for (int wz = 240; wz <= 2240; wz += 40) {
                for (int wx = 240; wx <= 2240; wx += 40) {
                    seen.add(g5.resolveBiomeAt(wx, wz).getId());
                }
            }
        }
        assert seen.size() == 10 : "Expected all 10 biomes in V5, found " + seen.size() + ": " + seen;
        System.out.println("PASSED");
    }

    private static int findTopSolidY(Chunk chunk, int lx, int lz) {
        for (int y = Chunk.HEIGHT - 1; y >= 0; y--) {
            if (!chunk.getBlockState(lx, y, lz).isAir() && !chunk.getBlockState(lx, y, lz).isFluid()) {
                return y;
            }
        }
        return 0;
    }

    private static String hashChunk(Chunk chunk) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (short s : chunk.getBlockStates()) {
            md.update((byte) (s & 0xFF));
            md.update((byte) ((s >>> 8) & 0xFF));
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
