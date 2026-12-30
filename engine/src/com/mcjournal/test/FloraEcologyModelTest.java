package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.terrain.FloraEcologyModel;
import com.mcjournal.world.terrain.FloraEcologyModel.*;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/**
 * E4 Phase 1 Unit Test Suite: Generation Version Gate (V4) & Pure {@link FloraEcologyModel}.
 */
public class FloraEcologyModelTest {

    private static final long PRIMARY_SEED = 20261223L;

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING E4 PHASE 1: FLORA ECOLOGY MODEL TESTS ");
        System.out.println("=================================================");

        testGenerationVersionGateAndPersistence();
        testParameterValidation();
        testDynamicTreelineAndSnowSafety();
        testMonotonicTreelineAndSpeciesSuitability();
        testSurfaceClassificationAndSlopeRules();
        testGroundFloraSuitabilityRules();
        testMacroDensityAndClearingField();
        testDeterminismOrderIndependenceAndConcurrency();
        testPhase1DoesNotAlterV1V2V3Output();

        System.out.println(">>> ALL E4 PHASE 1 FLORA ECOLOGY MODEL TESTS PASSED! <<<\n");
    }

    private static void testGenerationVersionGateAndPersistence() throws Exception {
        System.out.print("[E4-P1-01] Version constants & binary world.jmc round-trip (V1..V4)... ");

        assert WorldConfiguration.LEGACY_GENERATION_VERSION == 1;
        assert WorldConfiguration.VEGETATION_GENERATION_VERSION == 2;
        assert WorldConfiguration.TERRAIN_GENERATION_VERSION == 3;
        assert WorldConfiguration.ECOLOGY_GENERATION_VERSION == 4;
        assert WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION == 5;
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7;
        assert WorldConfiguration.DEFAULT_GENERATION_VERSION == 1;

        assert WorldConfiguration.createDefault(PRIMARY_SEED).generationVersion() == 1;
        assert WorldConfiguration.createCurrent(PRIMARY_SEED).generationVersion() == 7;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 2).generationVersion() == 2;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 3).generationVersion() == 3;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 4).generationVersion() == 4;

        File tempDir = Files.createTempDirectory("mcj_e4_p1_ver_").toFile();
        try {
            for (int ver : new int[]{1, 2, 3, 4}) {
                File f = new File(tempDir, "world_v" + ver + ".jmc");
                WorldSaveManager.SavedWorld sw = new WorldSaveManager.SavedWorld();
                sw.formatVersion = WorldSaveManager.FORMAT_VERSION;
                sw.worldId = UUID.randomUUID().toString();
                sw.name = "E4Ver" + ver;
                sw.seed = PRIMARY_SEED;
                sw.generationVersion = ver;
                WorldSaveManager.saveBinaryDirect(sw, f);

                WorldSaveManager.SavedWorld loaded = WorldSaveManager.loadWorld(f);
                assert loaded != null && loaded.generationVersion == ver
                    : "Binary round-trip mismatch for version " + ver;
                assert loaded.toWorldConfiguration().generationVersion() == ver;
            }
        } finally {
            deleteRecursive(tempDir);
        }

        System.out.println("PASSED");
    }

    private static void testParameterValidation() {
        System.out.print("[E4-P1-02] EcologyParameters validation & range invariants... ");

        expectIllegalArg(() -> new TreelineParams(62, 128, 150, 140, 0.9, 18, 6, 14, 24, 114, 14, 16, 158, 1.1, 22, 0.024, 10));
        expectIllegalArg(() -> new TreelineParams(62, 128, 98, 146, 0.9, 18, 6, 14, 0.0, 114, 14, 16, 158, 1.1, 22, 0.024, 10));
        expectIllegalArg(() -> new TreelineParams(300, 128, 98, 146, 0.9, 18, 6, 14, 24, 114, 14, 16, 158, 1.1, 22, 0.024, 10));
        expectIllegalArg(() -> new SpeciesAltitudeParams(104, 90, 98, 114, 106, 122, 78, 0.55));
        expectIllegalArg(() -> new SpeciesAltitudeParams(90, 104, 98, 114, 106, 122, 78, 1.5));
        expectIllegalArg(() -> new SurfaceSlopeParams(3, 2, -1, 1, 1, 0.72, 0.25, 0.35, 0.35, 0.25));
        expectIllegalArg(() -> new SurfaceSlopeParams(3, 2, 2, 1, 1, 1.2, 0.25, 0.35, 0.35, 0.25));
        expectIllegalArg(() -> new DensityClearingParams(0.0, 0.003, 38, 0.45, 1.25, 0.016, 0.009, 16, 0.18, 0.22, 0.36));
        expectIllegalArg(() -> new DensityClearingParams(0.0055, 0.003, 38, 1.5, 1.25, 0.016, 0.009, 16, 0.18, 0.22, 0.36));
        expectIllegalArg(() -> new DensityClearingParams(Double.NaN, 0.003, 38, 0.45, 1.25, 0.016, 0.009, 16, 0.18, 0.22, 0.36));

        System.out.println("PASSED");
    }

    private static void testDynamicTreelineAndSnowSafety() {
        System.out.print("[E4-P1-03] Dynamic treeline bounds & snowline clearance safety... ");

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        TreelineParams tp = model.getParameters().treeline();

        double[] temps = {-1.0, -0.5, 0.0, 0.5, 1.0};
        double[] moistures = {-1.0, 0.0, 1.0};
        double[] warps = {-10.0, 0.0, 10.0};

        for (double temp : temps) {
            for (double moist : moistures) {
                for (double warp : warps) {
                    ClimateParameters climate = new ClimateParameters(temp, moist, 0.3);
                    double effTemp = BiomeSampler.computeEffectiveTemperature(climate, 128);
                    double snowLine = model.computeSnowLine(warp, effTemp);
                    double treeLine = model.computeTreeLine(warp, climate, effTemp);

                    assert treeLine <= tp.maxTreeLine() + 1e-9
                        : "Treeline exceeded maxTreeLine: " + treeLine;
                    assert treeLine <= snowLine - tp.treeLineSnowClearance() + 1e-9
                        : "Treeline encroached on snowline: treeLine=" + treeLine + " snowLine=" + snowLine;
                }
            }
        }

        // Warmer / moister climate produces higher treeline than colder / drier (at equal warp)
        double coldTl = model.computeTreeLine(0.0, -0.6, -0.5, -0.6);
        double warmTl = model.computeTreeLine(0.0, 0.6, 0.6, 0.4);
        assert warmTl > coldTl : "Warm moist climate must have higher treeline than cold dry (" + warmTl + " vs " + coldTl + ")";

        System.out.printf("PASSED (coldTL=%.1f warmTL=%.1f)%n", coldTl, warmTl);
    }

    private static void testMonotonicTreelineAndSpeciesSuitability() {
        System.out.print("[E4-P1-04] Monotonic treeline taper & species altitude hierarchy... ");

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        double treeLine = 132.0;
        double taperWidth = model.getParameters().treeline().treeLineTaperWidth();

        // Overall treeline taper is strictly monotonic non-increasing across Y = 40..245
        double prev = model.computeTreeAltitudeSuitability(40, treeLine);
        assert prev == 1.0;
        for (int y = 41; y <= 245; y++) {
            double cur = model.computeTreeAltitudeSuitability(y, treeLine);
            assert cur >= 0.0 && cur <= 1.0;
            assert cur <= prev + 1e-12 : "Treeline taper increased at Y=" + y + " (" + prev + " -> " + cur + ")";
            if (y <= (int) Math.floor(treeLine - taperWidth)) {
                assert cur == 1.0 : "Expected full suitability below taperStart at Y=" + y;
            }
            if (y >= (int) Math.ceil(treeLine)) {
                assert cur == 0.0 : "Expected zero suitability at/above treeline at Y=" + y;
            }
            prev = cur;
        }

        // Broadleaf species strictly monotonic non-increasing across all elevations
        for (Biome.TreeSpecies sp : new Biome.TreeSpecies[]{Biome.TreeSpecies.DARK_OAK, Biome.TreeSpecies.OAK, Biome.TreeSpecies.BIRCH}) {
            double p = model.computeSpeciesAltitudeSuitability(sp, 64, treeLine);
            for (int y = 65; y <= 180; y++) {
                double c = model.computeSpeciesAltitudeSuitability(sp, y, treeLine);
                assert c <= p + 1e-12 : "Species " + sp + " suitability increased at Y=" + y;
                p = c;
            }
        }

        // Spruce strictly monotonic non-increasing across the treeline taper zone
        double spStart = treeLine - taperWidth;
        double pSpruce = model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.SPRUCE, (int) Math.floor(spStart), treeLine);
        for (int y = (int) Math.ceil(spStart); y <= 180; y++) {
            double c = model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.SPRUCE, y, treeLine);
            assert c <= pSpruce + 1e-12 : "Spruce taper increased at Y=" + y;
            pSpruce = c;
        }

        // Species upper altitude hierarchy: DARK_OAK < OAK < BIRCH < SPRUCE
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.DARK_OAK, 105, treeLine) == 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.OAK, 105, treeLine) > 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.OAK, 115, treeLine) == 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.BIRCH, 115, treeLine) > 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.BIRCH, 123, treeLine) == 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.SPRUCE, 123, treeLine) > 0.0;
        assert model.computeSpeciesAltitudeSuitability(Biome.TreeSpecies.SPRUCE, 132, treeLine) == 0.0;

        // Elevation-adjusted selection returns only surviving species and null above treeline
        Biome forest = BiomeRegistry.createV3Registry().get("forest");
        for (int i = 0; i < 100; i++) {
            double roll = i / 100.0;
            Biome.TreeSpecies highPick = model.selectElevationAdjustedSpecies(forest, 125, treeLine, roll);
            assert highPick == Biome.TreeSpecies.SPRUCE : "Expected only SPRUCE at Y=125, got " + highPick;
            assert model.selectElevationAdjustedSpecies(forest, 135, treeLine, roll) == null;
        }

        System.out.println("PASSED");
    }

    private static void testSurfaceClassificationAndSlopeRules() {
        System.out.print("[E4-P1-05] Surface classification & slope/coast/scree/river rules... ");

        assert FloraEcologyModel.classifySurface(Blocks.GRASS.getDefaultState()) == SurfaceMaterial.GRASS;
        assert FloraEcologyModel.classifySurface(Blocks.MOSS_BLOCK.getDefaultState()) == SurfaceMaterial.MOSS;
        assert FloraEcologyModel.classifySurface(Blocks.COARSE_DIRT.getDefaultState()) == SurfaceMaterial.COARSE_DIRT;
        assert FloraEcologyModel.classifySurface(Blocks.SNOW.getDefaultState()) == SurfaceMaterial.SNOW;
        assert FloraEcologyModel.classifySurface(Blocks.PACKED_ICE.getDefaultState()) == SurfaceMaterial.PACKED_ICE;
        assert FloraEcologyModel.classifySurface(Blocks.STONE.getDefaultState()) == SurfaceMaterial.ROCK;
        assert FloraEcologyModel.classifySurface(Blocks.ANDESITE.getDefaultState()) == SurfaceMaterial.ROCK;
        assert FloraEcologyModel.classifySurface(Blocks.WATER.getDefaultState()) == SurfaceMaterial.WATER;

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        double rockLine = 114.0;

        // Hostile surfaces always rejected
        for (SurfaceMaterial hostile : new SurfaceMaterial[]{
            SurfaceMaterial.SNOW, SurfaceMaterial.PACKED_ICE, SurfaceMaterial.WATER,
            SurfaceMaterial.ROCK, SurfaceMaterial.GRAVEL, SurfaceMaterial.OTHER
        }) {
            assert model.computeSurfaceAndSlopeSuitability("forest", hostile, 72, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;
            assert model.computeSurfaceAndSlopeSuitability("mountains", hostile, 96, 0, rockLine, 0.0, Biome.TreeSpecies.SPRUCE) == 0.0;
        }

        // Sea clearance & rockline enforcement
        assert model.computeSurfaceAndSlopeSuitability("plains", SurfaceMaterial.GRASS, 64, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;
        assert model.computeSurfaceAndSlopeSuitability("plains", SurfaceMaterial.GRASS, 65, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) == 1.0;
        assert model.computeSurfaceAndSlopeSuitability("mountains", SurfaceMaterial.GRASS, 114, 0, rockLine, 0.0, Biome.TreeSpecies.SPRUCE) == 0.0;

        // Slope caps (Dark Oak stricter than single-trunk trees)
        assert model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 72, 1, rockLine, 0.0, Biome.TreeSpecies.DARK_OAK) == 1.0;
        assert model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 72, 2, rockLine, 0.0, Biome.TreeSpecies.DARK_OAK) == 0.0;
        assert model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 72, 2, rockLine, 0.0, Biome.TreeSpecies.OAK) > 0.0;
        assert model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 72, 3, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;

        // Scree allows only sparse gentle spruce
        assert model.computeSurfaceAndSlopeSuitability("mountains", SurfaceMaterial.COARSE_DIRT, 102, 1, rockLine, 0.0, Biome.TreeSpecies.SPRUCE) > 0.0;
        assert model.computeSurfaceAndSlopeSuitability("mountains", SurfaceMaterial.COARSE_DIRT, 102, 1, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;
        assert model.computeSurfaceAndSlopeSuitability("mountains", SurfaceMaterial.COARSE_DIRT, 102, 2, rockLine, 0.0, Biome.TreeSpecies.SPRUCE) == 0.0;

        // Driftcoast back-dune sand rule
        assert model.computeSurfaceAndSlopeSuitability("driftcoast", SurfaceMaterial.SAND, 66, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;
        assert model.computeSurfaceAndSlopeSuitability("driftcoast", SurfaceMaterial.SAND, 67, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) > 0.0;
        assert model.computeSurfaceAndSlopeSuitability("desert", SurfaceMaterial.SAND, 72, 0, rockLine, 0.0, Biome.TreeSpecies.OAK) == 0.0;

        // Riverbank damping
        double dry = model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 70, 0, rockLine, 0.0, Biome.TreeSpecies.OAK);
        double wet = model.computeSurfaceAndSlopeSuitability("forest", SurfaceMaterial.GRASS, 70, 0, rockLine, 0.9, Biome.TreeSpecies.OAK);
        assert wet < dry && wet > 0.0;

        System.out.println("PASSED");
    }

    private static void testGroundFloraSuitabilityRules() {
        System.out.print("[E4-P1-06] Ground flora surface, slope & scree elevation rules... ");

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        double screeStart = 98.0;
        double rockLine = 114.0;

        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.SNOW, 100, 0, screeStart, rockLine, false, false) == 0.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.PACKED_ICE, 100, 0, screeStart, rockLine, false, false) == 0.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.ROCK, 80, 0, screeStart, rockLine, false, false) == 0.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.GRASS, 72, 2, screeStart, rockLine, false, false) == 0.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.GRASS, 72, 1, screeStart, rockLine, false, false) == 1.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.MOSS, 80, 0, screeStart, rockLine, true, false) == 1.0;

        // Dead bush restricted to sand/dirt/coarse dirt
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.SAND, 70, 0, screeStart, rockLine, false, true) == 1.0;
        assert model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.GRASS, 70, 0, screeStart, rockLine, false, true) == 0.0;

        // Ferns persist higher into upper scree edge than flowers
        double fernHigh = model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.MOSS, 108, 0, screeStart, rockLine, true, false);
        double flowerHigh = model.computeFloraSurfaceAndSlopeSuitability(SurfaceMaterial.MOSS, 108, 0, screeStart, rockLine, false, false);
        assert fernHigh > flowerHigh : "Expected ferns to persist higher than flowers (" + fernHigh + " vs " + flowerHigh + ")";

        System.out.println("PASSED");
    }

    private static void testMacroDensityAndClearingField() {
        System.out.print("[E4-P1-07] Macro-density & clearing field variance and biome ordering... ");

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        DensityClearingParams dp = model.getParameters().densityClearing();

        double minMacro = Double.MAX_VALUE, maxMacro = -Double.MAX_VALUE;
        double minClear = Double.MAX_VALUE, maxClear = -Double.MAX_VALUE;
        int clearingHits = 0, denseHits = 0;

        for (int wx = 400; wx <= 1800; wx += 13) {
            for (int wz = 400; wz <= 1800; wz += 13) {
                double m = model.sampleForestMacroDensity(wx, wz);
                double c = model.sampleClearingField(wx, wz);
                assert m >= dp.macroMinMultiplier() - 1e-9 && m <= dp.macroMaxMultiplier() + 1e-9;
                assert c >= 0.0 && c <= 1.0;
                minMacro = Math.min(minMacro, m);
                maxMacro = Math.max(maxMacro, m);
                minClear = Math.min(minClear, c);
                maxClear = Math.max(maxClear, c);
                double cf = model.computeClearingFactor(c, "forest");
                if (cf < 0.05) clearingHits++;
                if (cf > 0.95) denseHits++;
            }
        }

        assert (maxMacro - minMacro) > 0.35 : "Macro density lacks meaningful variation: " + minMacro + ".." + maxMacro;
        assert (maxClear - minClear) > 0.50 : "Clearing field lacks meaningful variation: " + minClear + ".." + maxClear;
        assert clearingHits > 0 && denseHits > 0 : "Expected both forest clearings and dense interiors";

        // Biome threshold ordering
        assert dp.clearingThresholdForBiome("stormwood") < dp.clearingThresholdForBiome("forest");
        assert dp.clearingThresholdForBiome("forest") < dp.clearingThresholdForBiome("lantern_valley");
        assert dp.clearingThresholdForBiome("lantern_valley") < dp.clearingThresholdForBiome("plains");
        assert dp.clearingThresholdForBiome("plains") < dp.clearingThresholdForBiome("static_moor");
        assert dp.clearingThresholdForBiome("desert") == 1.0;
        assert dp.clearingThresholdForBiome("ocean") == 1.0;

        System.out.printf("PASSED (macro=%.2f..%.2f clearings=%d dense=%d)%n",
            minMacro, maxMacro, clearingHits, denseHits);
    }

    private static void testDeterminismOrderIndependenceAndConcurrency() throws Exception {
        System.out.print("[E4-P1-08] Determinism, reverse order & 8-thread concurrent parity... ");

        FloraEcologyModel model = new FloraEcologyModel(PRIMARY_SEED);
        Biome forest = BiomeRegistry.createV3Registry().get("forest");
        ClimateParameters climate = new ClimateParameters(0.1, 0.4, 0.25);

        List<int[]> coords = new ArrayList<>();
        for (int wx = 1000; wx <= 1200; wx += 10) {
            for (int wz = 1000; wz <= 1200; wz += 10) {
                coords.add(new int[]{wx, wz});
            }
        }

        List<SuitabilityResult> forward = new ArrayList<>(coords.size());
        for (int[] c : coords) {
            double warp = model.sampleBandWarp(c[0], c[1]);
            ColumnContext ctx = new ColumnContext(c[0], c[1], 74, 0, forest, climate, 0.06,
                SurfaceMaterial.GRASS, TerrainContext.NEUTRAL, warp);
            forward.add(model.evaluateColumn(ctx));
        }

        // Reverse order must produce bit-identical results
        for (int i = coords.size() - 1; i >= 0; i--) {
            int[] c = coords.get(i);
            double warp = model.sampleBandWarp(c[0], c[1]);
            ColumnContext ctx = new ColumnContext(c[0], c[1], 74, 0, forest, climate, 0.06,
                SurfaceMaterial.GRASS, TerrainContext.NEUTRAL, warp);
            assert forward.get(i).equals(model.evaluateColumn(ctx))
                : "Reverse-order mismatch at (" + c[0] + "," + c[1] + ")";
        }

        // 8-thread concurrent evaluation must match sequentially computed results
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<SuitabilityResult>> futures = new ArrayList<>(coords.size());
            for (int[] c : coords) {
                futures.add(pool.submit(() -> {
                    double warp = model.sampleBandWarp(c[0], c[1]);
                    ColumnContext ctx = new ColumnContext(c[0], c[1], 74, 0, forest, climate, 0.06,
                        SurfaceMaterial.GRASS, TerrainContext.NEUTRAL, warp);
                    return model.evaluateColumn(ctx);
                }));
            }
            for (int i = 0; i < coords.size(); i++) {
                assert forward.get(i).equals(futures.get(i).get(15, TimeUnit.SECONDS))
                    : "Concurrent mismatch at index " + i;
            }
        } finally {
            pool.shutdownNow();
        }

        System.out.println("PASSED (" + coords.size() + " columns bit-identical)");
    }

    private static void testPhase1DoesNotAlterV1V2V3Output() {
        System.out.print("[E4-P1-09] Phase 1 non-integration check (V3 == V4 chunks verbatim)... ");

        TerrainGenerator genV3 = new TerrainGenerator(PRIMARY_SEED,
            new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, WorldConfiguration.TERRAIN_GENERATION_VERSION)));
        TerrainGenerator genV4 = new TerrainGenerator(PRIMARY_SEED,
            new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION)));

        int[][] chunks = {{78, 78}, {82, 74}, {52, 110}, {120, 30}};
        for (int[] cc : chunks) {
            Chunk c3 = genV3.generateChunk(cc[0], cc[1]);
            Chunk c4 = genV4.generateChunk(cc[0], cc[1]);
            assert Arrays.equals(c3.getStateIds(), c4.getStateIds())
                : "Phase 1 unexpectedly diverged V4 from V3 at chunk (" + cc[0] + "," + cc[1] + ")";
        }

        System.out.println("PASSED (Phase 1 model standalone; zero terrain/vegetation drift)");
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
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
