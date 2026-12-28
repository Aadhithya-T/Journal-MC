package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockTextureSlots;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.BiomeVisualPalette;
import com.mcjournal.client.ProceduralTextureGenerator;
import com.mcjournal.client.TextureAtlas;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.terrain.SpawnLocator;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * E3 Automated Test Suite: Biome Diversity & Natural Elevation Ecology.
 */
public class BiomeEcologyV3Test {

    private static final long PRIMARY_SEED = 20261223L;
    private static final long[] TEST_SEEDS = {20261223L, 8847291034L, 12345L, 987654321L};
    private static final long[] SPAWN_SEEDS = {20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L};

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING E3: BIOME ECOLOGY & ELEVATION TESTS   ");
        System.out.println("=================================================");

        testBiomeRegistryAndLegacyCompatibility();
        testBiomeDistributionAcrossSeeds();
        testElevationEcologyOrdering();
        testVisualPaletteAndSmoothTransitions();
        testAlpineScreeSnowAndIceSurfaceEcology();
        testNonFoliageGreenMaskSafety();
        testSpawnLocatorSuitabilityOnV3();
        testDeterminismAndMultithreadedParity();
        testGenerationPerformanceVsE2();

        System.out.println(">>> ALL E3 BIOME ECOLOGY TESTS PASSED! <<<\n");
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

    private static void testBiomeRegistryAndLegacyCompatibility() {
        System.out.print("[E3-01] BiomeRegistry (10/10), legacy IDs & block/slot invariants... ");

        BiomeRegistry legacy = BiomeRegistry.createDefaultRegistry();
        assert legacy.size() == 5 : "V1/V2 default registry must stay frozen at 5 biomes";
        assert legacy.hasBiome("plains") && legacy.hasBiome("forest") && legacy.hasBiome("mountains")
            && legacy.hasBiome("desert") && legacy.hasBiome("ocean");

        BiomeRegistry v3 = BiomeRegistry.createV3Registry();
        assert v3.size() == BiomeRegistry.MAX_BIOMES : "V3 registry must hold exactly MAX_BIOMES=10, got " + v3.size();

        // All 5 legacy IDs preserved
        for (String id : new String[]{"plains", "forest", "mountains", "desert", "ocean"}) {
            assert v3.hasBiome(id) : "Missing preserved legacy biome ID: " + id;
        }
        // Display names mapped cleanly
        assert "Dawnfield".equals(v3.get("plains").getDisplayName());
        assert "Bloomgrove".equals(v3.get("forest").getDisplayName());
        assert "Skyreach".equals(v3.get("mountains").getDisplayName());
        assert v3.hasBiome("driftcoast") && "Driftcoast".equals(v3.get("driftcoast").getDisplayName());
        assert v3.hasBiome("static_moor") && "Static Moor".equals(v3.get("static_moor").getDisplayName());
        assert v3.hasBiome("stormwood") && "Stormwood".equals(v3.get("stormwood").getDisplayName());
        assert v3.hasBiome("lantern_valley") && "Lantern Valley".equals(v3.get("lantern_valley").getDisplayName());
        assert v3.hasBiome("mirror_tarn") && "Mirror Tarn".equals(v3.get("mirror_tarn").getDisplayName());

        // New block IDs >= 27 and atlas slots >= 33
        assert (Blocks.SNOW.getLegacyId() & 0xFF) == 27 && BlockTextureSlots.SNOW == 33;
        assert (Blocks.PACKED_ICE.getLegacyId() & 0xFF) == 28 && BlockTextureSlots.PACKED_ICE == 34;
        assert (Blocks.MOSS_BLOCK.getLegacyId() & 0xFF) == 29 && BlockTextureSlots.MOSS_BLOCK == 35;
        assert (Blocks.COARSE_DIRT.getLegacyId() & 0xFF) == 30 && BlockTextureSlots.COARSE_DIRT == 36;

        // V1 & V2 TerrainGenerators still default to 5-biome legacy registry
        TerrainGenerator gV1 = new TerrainGenerator(PRIMARY_SEED, new WorldBounds(WorldConfiguration.createDefault(PRIMARY_SEED)));
        TerrainGenerator gV2 = new TerrainGenerator(PRIMARY_SEED, new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 2)));
        TerrainGenerator gV3 = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        assert gV1.getBiomeRegistry().size() == 5;
        assert gV2.getBiomeRegistry().size() == 5;
        assert gV3.getBiomeRegistry().size() == 10;

        System.out.println("PASSED");
    }

    private static void testBiomeDistributionAcrossSeeds() {
        System.out.println("[E3-02] Biome distribution across 4 seeds:");
        Map<String, Integer> totalCounts = new LinkedHashMap<>();
        int grandTotal = 0;

        for (long seed : TEST_SEEDS) {
            TerrainGenerator gen = new TerrainGenerator(seed, v3Bounds(seed));
            Map<String, Integer> seedCounts = new LinkedHashMap<>();
            for (Biome b : gen.getBiomeRegistry().getAll()) seedCounts.put(b.getId(), 0);
            int samples = 0;
            for (int wx = 240; wx <= 2240; wx += 40) {
                for (int wz = 240; wz <= 2240; wz += 40) {
                    String id = gen.resolveBiomeAt(wx, wz).getId();
                    seedCounts.merge(id, 1, Integer::sum);
                    totalCounts.merge(id, 1, Integer::sum);
                    samples++;
                    grandTotal++;
                }
            }
            System.out.print("  seed=" + seed + ": ");
            List<String> parts = new ArrayList<>();
            for (var e : seedCounts.entrySet()) {
                parts.add(String.format("%s=%.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
            }
            System.out.println(String.join(" | ", parts));
        }

        // All 10 biomes must naturally appear across the 4-seed sample, and no single biome may dominate >50%
        int present = 0;
        for (var e : totalCounts.entrySet()) {
            double pct = 100.0 * e.getValue() / grandTotal;
            if (e.getValue() > 0) present++;
            assert pct < 50.0 : "Single biome dominates unfairly: " + e.getKey() + " = " + pct + "%";
        }
        assert present == 10 : "Expected all 10 V3 biomes to appear across 4 seeds, got " + present + " -> " + totalCounts;
        System.out.println("  PASSED (10/10 biomes present naturally across seeds)");
    }

    private static void testElevationEcologyOrdering() {
        System.out.print("[E3-03] Elevation ecology ordering (ocean < lowlands < uplands < alpine)... ");

        Map<String, Long> sumY = new HashMap<>();
        Map<String, Integer> count = new HashMap<>();

        for (long seed : TEST_SEEDS) {
            TerrainGenerator gen = new TerrainGenerator(seed, v3Bounds(seed));
            for (int wx = 260; wx <= 2220; wx += 40) {
                for (int wz = 260; wz <= 2220; wz += 40) {
                    int h = gen.computeHeight(wx, wz);
                    String id = gen.resolveBiomeAt(wx, wz).getId();
                    sumY.merge(id, (long) h, Long::sum);
                    count.merge(id, 1, Integer::sum);
                }
            }
        }

        double avgOcean = avg(sumY, count, "ocean");
        double avgCoast = avg(sumY, count, "driftcoast");
        double avgPlains = avg(sumY, count, "plains");
        double avgValley = avg(sumY, count, "lantern_valley");
        double avgMoor = avg(sumY, count, "static_moor");
        double avgMtn = avg(sumY, count, "mountains");

        assert avgOcean < TerrainGenerator.SEA_LEVEL : "Ocean avg must be below sea level: " + avgOcean;
        assert avgCoast < avgMoor : "Driftcoast must sit below Static Moor: " + avgCoast + " vs " + avgMoor;
        assert avgPlains < avgMtn : "Dawnfield (plains) must sit well below Skyreach (mountains): " + avgPlains + " vs " + avgMtn;
        assert avgValley < avgMtn : "Lantern Valley must sit well below Skyreach: " + avgValley + " vs " + avgMtn;
        assert avgMoor < avgMtn : "Static Moor foothills must sit below Skyreach peaks: " + avgMoor + " vs " + avgMtn;

        // Effective temperature lapse rate strictly decreases with altitude
        var warmLow = new com.mcjournal.world.biome.ClimateParameters(0.4, 0.2, 0.3);
        assert BiomeSampler.computeEffectiveTemperature(warmLow, 190) < BiomeSampler.computeEffectiveTemperature(warmLow, 64) - 0.5;

        System.out.printf("PASSED (ocean=%.1f coast=%.1f plains=%.1f valley=%.1f moor=%.1f skyreach=%.1f)%n",
            avgOcean, avgCoast, avgPlains, avgValley, avgMoor, avgMtn);
    }

    private static double avg(Map<String, Long> sum, Map<String, Integer> cnt, String key) {
        int c = cnt.getOrDefault(key, 0);
        return c > 0 ? (double) sum.getOrDefault(key, 0L) / c : 0.0;
    }

    private static void testVisualPaletteAndSmoothTransitions() {
        System.out.print("[E3-04] BiomeVisualPalette coverage & smooth blending across 10 biomes... ");

        BiomeRegistry v3 = BiomeRegistry.createV3Registry();
        Set<BiomeVisualPalette.TintSet> uniqueSets = new HashSet<>();
        for (Biome b : v3.getAll()) {
            BiomeVisualPalette.TintSet t = BiomeVisualPalette.getForBiome(b);
            assert !t.equals(BiomeVisualPalette.TintSet.NEUTRAL) : "Biome missing custom visual palette: " + b.getId();
            uniqueSets.add(t);
            assert t.grassR() >= 0.65f && t.grassR() <= 1.35f;
            assert t.foliageG() >= 0.65f && t.foliageG() <= 1.35f;
            assert t.waterB() >= 0.65f && t.waterB() <= 1.35f;
            assert t.fogB() >= 0.65f && t.fogB() <= 1.35f;
        }
        assert uniqueSets.size() == 10 : "Expected 10 distinct BiomeVisualPalette entries";

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        BiomeVisualPalette.BlendedTints prev = new BiomeVisualPalette.BlendedTints();
        BiomeVisualPalette.BlendedTints cur = new BiomeVisualPalette.BlendedTints();
        BiomeVisualPalette.sampleBlended(gen.getBiomeSampler(), 400, 1200, prev);
        float maxStep = 0.0f;
        for (int wx = 402; wx <= 2000; wx += 2) {
            BiomeVisualPalette.sampleBlended(gen.getBiomeSampler(), wx, 1200, cur);
            maxStep = Math.max(maxStep, Math.abs(cur.grassR - prev.grassR));
            maxStep = Math.max(maxStep, Math.abs(cur.waterB - prev.waterB));
            maxStep = Math.max(maxStep, Math.abs(cur.fogB - prev.fogB));
            var tmp = prev; prev = cur; cur = tmp;
        }
        assert maxStep < 0.06f : "Abrupt visual palette jump across biome transition: maxStep=" + maxStep;

        System.out.printf("PASSED (10 unique palettes, maxStep=%.4f)%n", maxStep);
    }

    private static void testAlpineScreeSnowAndIceSurfaceEcology() {
        System.out.print("[E3-05] Alpine snowline, glacial ice, scree transition & moss cover... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int snowId = Blocks.SNOW.getDefaultState().getStateId();
        int iceId = Blocks.PACKED_ICE.getDefaultState().getStateId();
        int mossId = Blocks.MOSS_BLOCK.getDefaultState().getStateId();
        int coarseId = Blocks.COARSE_DIRT.getDefaultState().getStateId();

        // Find highest summit chunk, a moor/stormwood chunk, and a mirror_tarn/cold chunk
        int peakX = 1250, peakZ = 1250, peakH = -1;
        int mossCx = -1, mossCz = -1;
        for (int wx = 320; wx <= 2180; wx += 24) {
            for (int wz = 320; wz <= 2180; wz += 24) {
                int h = gen.computeHeight(wx, wz);
                if (h > peakH) { peakH = h; peakX = wx; peakZ = wz; }
                if (mossCx < 0) {
                    String bid = gen.resolveBiomeAt(wx, wz).getId();
                    if ("static_moor".equals(bid) || "stormwood".equals(bid)) {
                        mossCx = Math.floorDiv(wx, 16);
                        mossCz = Math.floorDiv(wz, 16);
                    }
                }
            }
        }

        int snowCount = 0, iceCount = 0, coarseCount = 0, mossCount = 0;
        int peakCx = Math.floorDiv(peakX, 16), peakCz = Math.floorDiv(peakZ, 16);
        // Sample broad massif ring around peak (captures summit snow/ice AND mid-slope scree!)
        for (int dx = -12; dx <= 12; dx += 2) {
            for (int dz = -12; dz <= 12; dz += 2) {
                Chunk ch = gen.generateChunk(peakCx + dx, peakCz + dz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int h = gen.computeHeight((peakCx + dx) * 16 + lx, (peakCz + dz) * 16 + lz);
                        int id = ch.getStateId(lx, h, lz);
                        if (id == snowId) snowCount++;
                        else if (id == iceId) iceCount++;
                        else if (id == coarseId) coarseCount++;
                        else if (id == mossId) mossCount++;
                    }
                }
            }
        }
        if (mossCx >= 0) {
            Chunk mc = gen.generateChunk(mossCx, mossCz);
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    int h = gen.computeHeight(mossCx * 16 + lx, mossCz * 16 + lz);
                    if (mc.getStateId(lx, h, lz) == mossId) mossCount++;
                }
            }
        }

        assert snowCount > 50 : "Expected snow-capped Skyreach summit blocks, found " + snowCount;
        assert iceCount > 0 : "Expected glacial packed ice on high cold peak/shelf, found " + iceCount;
        assert coarseCount > 30 : "Expected coarse dirt scree transition band, found " + coarseCount;
        assert mossCount > 20 : "Expected moss block ground cover in moor/stormwood, found " + mossCount;

        // Verify snow does not form on warm lowland plains (height <= 75)
        int lowlandSnow = 0;
        for (int cx = 76; cx <= 80; cx++) {
            for (int cz = 76; cz <= 80; cz++) {
                Chunk ch = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int h = gen.computeHeight(cx * 16 + lx, cz * 16 + lz);
                        if (h <= 80 && ch.getStateId(lx, h, lz) == snowId) lowlandSnow++;
                    }
                }
            }
        }
        assert lowlandSnow == 0 : "Snow must not appear on warm lowlands (Y<=80), found " + lowlandSnow;

        System.out.printf("PASSED (snow=%d ice=%d coarseDirt=%d moss=%d, lowlandSnow=0)%n",
            snowCount, iceCount, coarseCount, mossCount);
    }

    private static void testNonFoliageGreenMaskSafety() {
        System.out.print("[E3-06] Non-foliage tint-mask safety (snow, ice, stone, coarse_dirt)... ");

        int grid = TextureAtlas.ATLAS_GRID;
        int tile = ProceduralTextureGenerator.TILE_SIZE;
        int atlasSize = grid * tile;
        ByteBuffer buf = ByteBuffer.allocateDirect(atlasSize * atlasSize * 4);
        ProceduralTextureGenerator.generateAtlas(buf, grid);

        int[] neutralSlots = {
            BlockTextureSlots.SNOW,
            BlockTextureSlots.PACKED_ICE,
            BlockTextureSlots.COARSE_DIRT,
            BlockTextureSlots.STONE,
            BlockTextureSlots.ANDESITE,
            BlockTextureSlots.DIORITE,
            BlockTextureSlots.COBBLESTONE,
            BlockTextureSlots.GRAVEL,
            BlockTextureSlots.SAND,
            BlockTextureSlots.DIRT
        };

        for (int slot : neutralSlots) {
            int col = slot % grid;
            int row = slot / grid;
            int slotX = col * tile;
            int slotY = ((grid - 1) - row) * tile;
            double maxScore = -1.0;
            for (int y = 0; y < tile; y++) {
                for (int x = 0; x < tile; x++) {
                    int off = ((slotY + y) * atlasSize + (slotX + x)) * 4;
                    int a = buf.get(off + 3) & 0xFF;
                    assert a == 255 : "Solid terrain slot " + slot + " must be opaque";
                    double lr = Math.pow((buf.get(off) & 0xFF) / 255.0, 2.2);
                    double lg = Math.pow((buf.get(off + 1) & 0xFF) / 255.0, 2.2);
                    double lb = Math.pow((buf.get(off + 2) & 0xFF) / 255.0, 2.2);
                    double score = lg - Math.max(lr, lb * 0.90) * 1.05;
                    if (score > maxScore) maxScore = score;
                }
            }
            assert maxScore < 0.006 : "Non-foliage slot " + slot + " triggers chunk shader green tint mask! maxScore=" + maxScore;
        }

        System.out.println("PASSED (" + neutralSlots.length + " solid non-foliage slots verified 0% green-mask bleed)");
    }

    private static void testSpawnLocatorSuitabilityOnV3() {
        System.out.print("[E3-07] SpawnLocator suitability across 6 V3 seeds... ");

        for (long seed : SPAWN_SEEDS) {
            WorldBounds bounds = v3Bounds(seed);
            TerrainGenerator gen = new TerrainGenerator(seed, bounds);
            SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(gen, bounds);
            assert SpawnLocator.isSafeSpawnPosition(gen, bounds, sp.x(), sp.y(), sp.z())
                : "Unsafe V3 spawn for seed=" + seed + " at " + sp;
            int groundY = sp.y() - 1;
            assert groundY >= TerrainGenerator.SEA_LEVEL + 1 && groundY <= 115
                : "V3 spawn ground elevation unsuitable for seed=" + seed + ": Y=" + groundY;
            String bid = gen.resolveBiomeAt(sp.x(), sp.z()).getId();
            assert !"ocean".equals(bid) && !"mirror_tarn".equals(bid)
                : "V3 spawn should avoid ocean/mirror_tarn for seed=" + seed + ", got " + bid;
        }

        System.out.println("PASSED (6/6 seeds safe, dry, non-extreme elevation)");
    }

    private static void testDeterminismAndMultithreadedParity() throws Exception {
        System.out.print("[E3-08] V3+E3 determinism & 8-thread concurrent parity... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        int[][] coords = {{78, 78}, {82, 74}, {52, 110}, {120, 30}, {40, 82}, {156, 10}, {156, 156}};
        Map<String, String> seq = new HashMap<>();
        for (int[] c : coords) seq.put(c[0] + "," + c[1], sha256Voxels(gen.generateChunk(c[0], c[1])));

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int[] c : coords) {
                final int cx = c[0], cz = c[1];
                futures.add(pool.submit(() -> sha256Voxels(gen.generateChunk(cx, cz))));
            }
            for (int i = 0; i < coords.length; i++) {
                String k = coords[i][0] + "," + coords[i][1];
                assert futures.get(i).get(15, TimeUnit.SECONDS).equals(seq.get(k))
                    : "Concurrent parity mismatch at " + k;
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("PASSED (" + coords.length + " chunks bit-identical across 8 threads)");
    }

    private static void testGenerationPerformanceVsE2() {
        System.out.print("[E3-09] E3 generation performance check... ");

        TerrainGenerator gen = new TerrainGenerator(PRIMARY_SEED, v3Bounds(PRIMARY_SEED));
        for (int i = 0; i < 8; i++) gen.generateChunk(70 + i, 70);

        int n = 36;
        long t0 = System.nanoTime();
        for (int dx = 0; dx < 6; dx++) {
            for (int dz = 0; dz < 6; dz++) {
                gen.generateChunk(70 + dx, 70 + dz);
            }
        }
        double avgMs = ((System.nanoTime() - t0) / 1_000_000.0) / n;
        assert avgMs < 25.0 : "E3 per-chunk generation exceeded budget: " + avgMs + " ms";
        System.out.printf("PASSED (6x6 grid avg=%.2f ms/chunk)%n", avgMs);
    }
}
