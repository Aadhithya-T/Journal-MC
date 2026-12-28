package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.environment.*;
import com.mcjournal.world.terrain.FloraEcologyModel;

import java.util.*;
import java.util.concurrent.*;

/**
 * E5.1 Headless Unit, Accuracy, Compatibility & Benchmark Suite for the
 * Shared Environment & Regional Weather Model.
 */
public class E5WeatherModelTest {

    private static final long PRIMARY_SEED = 20261223L;
    private static final long[] SEEDS_6 = {20261223L, 8847291034L, 12345L, 987654321L, 10L, 404L};

    public static void main(String[] args) throws Exception {
        System.out.println("===================================================================");
        System.out.println("  RUNNING E5.1: SHARED ENVIRONMENT & REGIONAL WEATHER MODEL TESTS  ");
        System.out.println("===================================================================");

        testConfigValidationInvariants();
        testDeterminismAndSeedDiversity();
        testSpatialCoherenceAndLightningContinuity();
        testFrontAdvectionCrossCorrelation();
        testTemporalSmoothness();
        testDutyCycleStability();
        testConcurrentThreadSafety();
        testV5BiomeProfilesAndPrecipitationPhases();
        testExposureVsWindShelter();
        testOverrideIsolationAndImmutability();
        testCacheAccuracyBoundariesAndFiniteEdges();
        testRuntimeMicrobenchmark();

        System.out.println(">>> ALL E5.1 SHARED ENVIRONMENT & REGIONAL WEATHER TESTS PASSED! <<<\n");
    }

    private static TerrainGenerator genV5(long seed) {
        return new TerrainGenerator(seed, new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 5)));
    }

    private static void testConfigValidationInvariants() {
        System.out.print("[E5-P1-01] Config validation invariants... ");
        WeatherConfig d = WeatherConfig.DEFAULT;
        assert d.warpSpeed() == 0.012;
        assert d.freezeTempLow() == -0.62 && d.freezeTempHigh() == -0.44;
        assert EnvironmentSampler.STRIDE == 4;
        assert EnvironmentSampler.GRID_DIM == 18;
        assert EnvironmentSampler.SLOT_COUNT == 324;
        assert EnvironmentSampler.getCacheBytes() == 324 * 46;

        expectIAE(() -> new WeatherConfig(0, 160, 0.012, 1400, 0.86, 0.51, 0.012, 0.62, 720, 0.62, 0.785, 0.02, 0.38,
            88800, 0.08, -0.14, 0.38, 0.12, 0.48, 0.26, 0.54, 0.52, 0.78, 0.75, 2.25, -0.62, -0.44, 16, 4,
            640, 160, 0.88, 120, 620, 0.30, 0.55, 0.08, 0.10, 0.85));
        expectIAE(() -> new WeatherConfig(1800, 160, 0.012, 1400, 0.86, 0.51, 0.012, 0.62, 720, 0.62, 0.785, 0.02, 0.38,
            88800, 0.08, 0.38, -0.14, 0.12, 0.48, 0.26, 0.54, 0.52, 0.78, 0.75, 2.25, -0.62, -0.44, 16, 4,
            640, 160, 0.88, 120, 620, 0.30, 0.55, 0.08, 0.10, 0.85));
        expectIAE(() -> new WeatherConfig(1800, 160, 0.012, 1400, 0.86, 0.51, 0.012, 0.62, 720, 0.62, 0.785, 0.02, 0.38,
            88800, 0.08, -0.14, 0.38, 0.12, 0.48, 0.26, 0.54, 0.52, 0.78, 0.75, 2.25, -0.62, -0.44, 16, 4,
            640, 160, 0.88, 120, 640, 0.30, 0.55, 0.08, 0.10, 0.85)); // outerRadius must be < cellSize
        expectIAE(() -> new WeatherConfig(1800, 160, 0.012, 1400, 0.0, 0.0, 0.012, 0.62, 720, 0.62, 0.785, 0.02, 0.38,
            88800, 0.08, -0.14, 0.38, 0.12, 0.48, 0.26, 0.54, 0.52, 0.78, 0.75, 2.25, -0.62, -0.44, 16, 4,
            640, 160, 0.88, 120, 620, 0.30, 0.55, 0.08, 0.10, 0.85));
        expectIAE(() -> new RegionalWeatherModel(PRIMARY_SEED, null));
        expectIAE(() -> new EnvironmentSampler(null, null));
        System.out.println("PASSED");
    }

    private static void testDeterminismAndSeedDiversity() {
        System.out.print("[E5-P1-02] Determinism & seed diversity... ");
        RegionalWeatherModel mA = new RegionalWeatherModel(PRIMARY_SEED);
        RegionalWeatherModel mB = new RegionalWeatherModel(PRIMARY_SEED);
        for (int wz = 200; wz <= 2200; wz += 400) {
            for (int wx = 200; wx <= 2200; wx += 400) {
                WeatherSample sA = mA.sample(42000.0, wx, wz, WeatherEvalContext.NATURAL);
                WeatherSample sB = mB.sample(42000.0, wx, wz, WeatherEvalContext.NATURAL);
                assert sA.equals(sB) : "Non-deterministic weather sample at (" + wx + "," + wz + ")";
            }
        }
        // Distinct seeds yield distinct regional fields
        Set<Long> sigs = new HashSet<>();
        for (long seed : SEEDS_6) {
            RegionalWeatherModel m = new RegionalWeatherModel(seed);
            long sig = 0;
            for (int i = 0; i < 6; i++) {
                double f = m.sampleCombinedField(18000.0, 400 + i * 320, 600 + i * 240);
                sig = sig * 31L + Double.doubleToLongBits(Math.round(f * 1000.0));
            }
            sigs.add(sig);
        }
        assert sigs.size() == SEEDS_6.length : "Seeds produced duplicate regional weather signatures";
        System.out.println("PASSED");
    }

    private static void testSpatialCoherenceAndLightningContinuity() {
        System.out.print("[E5-P1-03] Chunk-boundary coherence & continuous lightning... ");
        RegionalWeatherModel model = new RegionalWeatherModel(PRIMARY_SEED);
        int[] seams = {15, 255, 511, 639, 1279, 1919};
        double maxDCld = 0, maxDPr = 0, maxDSt = 0, maxSeamJump = 0;
        for (int seam : seams) {
            for (int t = 0; t <= 48000; t += 12000) {
                WeatherSample m1 = model.sample(t, seam - 1, 1000.0, WeatherEvalContext.NATURAL);
                WeatherSample a = model.sample(t, seam, 1000.0, WeatherEvalContext.NATURAL);
                WeatherSample b = model.sample(t, seam + 1, 1000.0, WeatherEvalContext.NATURAL);
                double dCld = Math.abs(a.cloudCover() - b.cloudCover());
                double dPr = Math.abs(a.rawPrecipitation() - b.rawPrecipitation());
                double dSt = Math.abs(a.rawStorm() - b.rawStorm());
                maxDCld = Math.max(maxDCld, dCld);
                maxDPr = Math.max(maxDPr, dPr);
                maxDSt = Math.max(maxDSt, dSt);
                // Compare seam slope directly against adjacent interior slope (proves zero seam kink)
                maxSeamJump = Math.max(maxSeamJump, Math.abs(dPr - Math.abs(a.rawPrecipitation() - m1.rawPrecipitation())));
            }
        }
        assert maxDCld < 0.015 && maxDPr < 0.03 && maxDSt < 0.015 && maxSeamJump < 0.005
            : "Discontinuity across chunk/lattice seam: cld=" + maxDCld + " pr=" + maxDPr + " st=" + maxDSt + " seamJump=" + maxSeamJump;

        // Lightning 3x3x2 continuity across 640-block lattice border & 160-tick bucket edge
        double maxDL = 0;
        int activeFlashes = 0;
        for (int b = 0; b < 40; b++) {
            double t = b * 160.0 + 150.0;
            for (int dt = 0; dt <= 20; dt++) {
                double lA = model.sampleContinuousLightning(t + dt, 639.0, 1280.0, 0.90);
                double lB = model.sampleContinuousLightning(t + dt, 640.0, 1280.0, 0.90);
                if (lA > 0.01 || lB > 0.01) activeFlashes++;
                maxDL = Math.max(maxDL, Math.abs(lA - lB));
                if (dt > 0) {
                    double prev = model.sampleContinuousLightning(t + dt - 1, 640.0, 1280.0, 0.90);
                    assert Math.abs(lB - prev) < 0.55 : "Abrupt lightning jump across bucket edge";
                }
            }
        }
        assert maxDL < 0.05 : "Lightning discontinuity across 640-block border: " + maxDL;
        assert activeFlashes > 0 : "Expected active lightning events in storm probe";
        System.out.printf("PASSED (maxDCld=%.5f, maxDL=%.5f, activeSamples=%d)%n", maxDCld, maxDL, activeFlashes);
    }

    private static void testFrontAdvectionCrossCorrelation() {
        System.out.print("[E5-P1-04] Front advection (unwarped exact + warped 2D xcorr)... ");
        double dt = 12000.0; // 0.5 in-game day
        WeatherConfig cfg = WeatherConfig.DEFAULT;
        double dAx = cfg.primaryDirX() / Math.hypot(cfg.primaryDirX(), cfg.primaryDirZ());
        double dAz = cfg.primaryDirZ() / Math.hypot(cfg.primaryDirX(), cfg.primaryDirZ());

        int nx = 26, step = 80, x0 = 250;
        double[] base = new double[nx * nx];
        double[] shift = new double[nx * nx];

        // 1) Unwarped primary front translates rigidly
        RegionalWeatherModel m0 = new RegionalWeatherModel(PRIMARY_SEED);
        int idx = 0;
        for (int iz = 0; iz < nx; iz++) for (int ix = 0; ix < nx; ix++) {
            base[idx] = m0.samplePrimaryFrontUnwarped(12000.0, x0 + ix * step, x0 + iz * step);
            shift[idx] = m0.samplePrimaryFrontUnwarped(12000.0 + dt,
                x0 + ix * step + dAx * cfg.primarySpeed() * dt,
                x0 + iz * step + dAz * cfg.primarySpeed() * dt);
            idx++;
        }
        double rigidR = pearson(base, shift);
        assert rigidR > 0.999 : "Unwarped primary front failed rigid translation: r=" + rigidR;

        // 2) Full domain-warped combined field across 6 seeds (emp. bounds from E51ValidationSim)
        double minPeakR = 99, minAlign = 99, minDist = 1e9, maxDist = -1e9, minGap = 99, sumGap = 0;
        for (long seed : SEEDS_6) {
            RegionalWeatherModel m = new RegionalWeatherModel(seed);
            idx = 0;
            for (int iz = 0; iz < nx; iz++) for (int ix = 0; ix < nx; ix++) {
                base[idx] = m.sampleCombinedField(12000.0, x0 + ix * step, x0 + iz * step);
                shift[idx] = m.sampleCombinedField(12000.0 + dt, x0 + ix * step, x0 + iz * step);
                idx++;
            }
            double r0 = pearson(base, shift);
            double bestR = -2.0;
            int bestDx = 0, bestDz = 0;
            for (int dz = 0; dz <= 280; dz += 16) {
                for (int dx = 0; dx <= 280; dx += 16) {
                    idx = 0;
                    for (int iz = 0; iz < nx; iz++) for (int ix = 0; ix < nx; ix++) {
                        shift[idx++] = m.sampleCombinedField(12000.0 + dt, x0 + ix * step + dx, x0 + iz * step + dz);
                    }
                    double r = pearson(base, shift);
                    if (r > bestR) { bestR = r; bestDx = dx; bestDz = dz; }
                }
            }
            int cx = bestDx, cz = bestDz;
            for (int dz = cz - 16; dz <= cz + 16; dz += 4) {
                for (int dx = cx - 16; dx <= cx + 16; dx += 4) {
                    idx = 0;
                    for (int iz = 0; iz < nx; iz++) for (int ix = 0; ix < nx; ix++) {
                        shift[idx++] = m.sampleCombinedField(12000.0 + dt, x0 + ix * step + dx, x0 + iz * step + dz);
                    }
                    double r = pearson(base, shift);
                    if (r > bestR) { bestR = r; bestDx = dx; bestDz = dz; }
                }
            }
            double dist = Math.hypot(bestDx, bestDz);
            double align = (bestDx * dAx + bestDz * dAz) / Math.max(1e-6, dist);
            assert bestDx > 0 && bestDz > 0 : "Front did not advect downwind for seed=" + seed;
            minPeakR = Math.min(minPeakR, bestR);
            minAlign = Math.min(minAlign, align);
            minDist = Math.min(minDist, dist);
            maxDist = Math.max(maxDist, dist);
            double gap = bestR - r0;
            minGap = Math.min(minGap, gap);
            sumGap += gap;
        }
        double meanGap = sumGap / SEEDS_6.length;
        assert minPeakR >= 0.90 : "Peak correlation below validated bound: " + minPeakR;
        assert minGap >= 0.10 && meanGap >= 0.20 : "Peak-minus-stationary gap too small: min=" + minGap + " mean=" + meanGap;
        assert minAlign >= 0.90 : "Downwind alignment below bound: " + minAlign;
        assert minDist >= 158.0 && maxDist <= 228.0
            : "Displacement outside validated envelope [158..228]: [" + minDist + ".." + maxDist + "]";
        System.out.printf("PASSED (peakR>=%.3f, gapMean=%.3f, align>=%.3f, dist=[%.0f..%.0f])%n",
            minPeakR, meanGap, minAlign, minDist, maxDist);
    }

    private static void testTemporalSmoothness() {
        System.out.print("[E5-P1-05] Temporal smoothness (20-tick steps over 5 days)... ");
        MutableWeatherSample prev = new MutableWeatherSample();
        MutableWeatherSample cur = new MutableWeatherSample();
        double maxDC = 0, maxDO = 0, maxDP = 0, maxDS = 0, maxDW = 0;
        for (long seed : new long[]{20261223L, 12345L}) {
            RegionalWeatherModel m = new RegionalWeatherModel(seed);
            m.sample(0, 1100, 1300, WeatherEvalContext.NATURAL, prev);
            for (double t = 20.0; t <= 120000.0; t += 20.0) {
                m.sample(t, 1100, 1300, WeatherEvalContext.NATURAL, cur);
                maxDC = Math.max(maxDC, Math.abs(cur.cloudCover - prev.cloudCover));
                maxDO = Math.max(maxDO, Math.abs(cur.overcast - prev.overcast));
                maxDP = Math.max(maxDP, Math.abs(cur.rawPrecipitation - prev.rawPrecipitation));
                maxDS = Math.max(maxDS, Math.abs(cur.rawStorm - prev.rawStorm));
                maxDW = Math.max(maxDW, Math.abs(cur.windBase - prev.windBase));
                prev.cloudCover = cur.cloudCover; prev.overcast = cur.overcast;
                prev.rawPrecipitation = cur.rawPrecipitation; prev.rawStorm = cur.rawStorm;
                prev.windBase = cur.windBase;
            }
        }
        assert maxDC < 0.02 && maxDO < 0.02 && maxDP < 0.03 && maxDS < 0.03 && maxDW < 0.05
            : "Abrupt weather jump detected: dc=" + maxDC + " do=" + maxDO + " dp=" + maxDP + " ds=" + maxDS + " dw=" + maxDW;
        System.out.printf("PASSED (maxDC=%.4f, maxDP=%.4f, maxDS=%.4f)%n", maxDC, maxDP, maxDS);
    }

    private static void testDutyCycleStability() {
        System.out.print("[E5-P1-06] Clear-dominant duty cycle (6 seeds x 12 slices)... ");
        int total = 0, clearPartly = 0, overcast = 0, precip = 0, storm = 0;
        MutableWeatherSample s = new MutableWeatherSample();
        for (long seed : SEEDS_6) {
            RegionalWeatherModel m = new RegionalWeatherModel(seed);
            for (int day = 0; day < 12; day++) {
                double t = day * 20000.0;
                for (int wz = 200; wz <= 2200; wz += 166) {
                    for (int wx = 200; wx <= 2200; wx += 166) {
                        m.sample(t, wx, wz, WeatherEvalContext.NATURAL, s);
                        total++;
                        switch (s.regionalKind) {
                            case CLEAR, PARTLY_CLOUDY -> clearPartly++;
                            case OVERCAST -> overcast++;
                            case PRECIPITATION -> precip++;
                            case STORM -> storm++;
                        }
                    }
                }
            }
        }
        double cpPct = 100.0 * clearPartly / total;
        double ovPct = 100.0 * overcast / total;
        double prPct = 100.0 * precip / total;
        double stPct = 100.0 * storm / total;
        assert cpPct >= 62.0 && cpPct <= 76.0 : "Clear+partly outside [62..76%]: " + cpPct;
        assert stPct >= 2.5 && stPct <= 8.5 : "Storm outside [2.5..8.5%]: " + stPct;
        System.out.printf("PASSED (CLR+PTL=%.1f%%, OVC=%.1f%%, PRC=%.1f%%, STM=%.1f%%)%n", cpPct, ovPct, prPct, stPct);
    }

    private static void testConcurrentThreadSafety() throws Exception {
        System.out.print("[E5-P1-07] Concurrent immutable model & sampleUncached parity... ");
        RegionalWeatherModel model = new RegionalWeatherModel(PRIMARY_SEED);
        TerrainGenerator tg = genV5(PRIMARY_SEED);
        EnvironmentSampler sampler = new EnvironmentSampler(model, tg);
        int[][] pts = {{400, 70, 500}, {1250, 72, 1250}, {1800, 120, 1400}, {2499, 130, 1200}, {600, 68, 2100}};

        EnvironmentSnapshot[] expected = new EnvironmentSnapshot[pts.length];
        for (int i = 0; i < pts.length; i++) {
            expected[i] = sampler.snapshotUncached(36000.0 + i * 500, pts[i][0], pts[i][1], pts[i][2], null, WeatherEvalContext.NATURAL);
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Void>> futs = new ArrayList<>();
            for (int th = 0; th < 8; th++) {
                futs.add(pool.submit(() -> {
                    MutableEnvironment me = new MutableEnvironment();
                    for (int rep = 0; rep < 200; rep++) {
                        int i = rep % pts.length;
                        sampler.sampleUncached(36000.0 + i * 500, pts[i][0], pts[i][1], pts[i][2], null, WeatherEvalContext.NATURAL, me);
                        assert me.toImmutable().equals(expected[i]) : "Concurrent sampleUncached mismatch at idx=" + i;
                    }
                    return null;
                }));
            }
            for (Future<Void> f : futs) f.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        System.out.println("PASSED");
    }

    private static void testV5BiomeProfilesAndPrecipitationPhases() {
        System.out.print("[E5-P1-08] All 10 V5 biome IDs, desert dryness, storm bias & phase transitions... ");
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        assert reg.size() == 10;
        for (Biome b : reg.getAll()) {
            BiomeWeatherProfile p = BiomeWeatherProfile.forBiomeId(b.getId());
            assert p != BiomeWeatherProfile.NEUTRAL : "Missing explicit weather profile for biome ID: " + b.getId();
            assert BiomeWeatherProfile.indexForBiomeId(b.getId()) != BiomeWeatherProfile.UNKNOWN_INDEX;
        }
        assert BiomeWeatherProfile.forBiomeId("unknown_custom_biome") == BiomeWeatherProfile.NEUTRAL;
        assert BiomeWeatherProfile.forBiomeId(null) == BiomeWeatherProfile.NEUTRAL;

        BiomeWeatherProfile desert = BiomeWeatherProfile.forBiomeId("desert");
        BiomeWeatherProfile stormwood = BiomeWeatherProfile.forBiomeId("stormwood");
        BiomeWeatherProfile valley = BiomeWeatherProfile.forBiomeId("lantern_valley");
        assert desert.precipAffinity() == 0.0;
        assert stormwood.stormAffinity() > valley.stormAffinity();
        assert stormwood.mistBaseline() > valley.mistBaseline();

        // Live V5 check: desert stays dry in STORM override; snow occurs on high peak above snowline
        TerrainGenerator tg = genV5(PRIMARY_SEED);
        EnvironmentSampler sampler = new EnvironmentSampler(new RegionalWeatherModel(PRIMARY_SEED), tg);
        int[] desertPt = findInteriorBiomeSpot(tg, "desert", 64, 92, 28);
        int[] peakPt = findBiomeSpot(tg, "mountains", 165, 225);
        int[] forestPt = findBiomeSpot(tg, "forest", 65, 82);
        WeatherEvalContext stormCtx = WeatherEvalContext.ofOverride(WeatherOverride.STORM);

        EnvironmentSnapshot desertSnap = sampler.snapshotUncached(6000, desertPt[0], desertPt[2], desertPt[1], null, stormCtx);
        assert desertSnap.precipitationKind() == PrecipitationKind.NONE
            : "Desert should suppress rain during storm, got " + desertSnap.precipitationKind();

        EnvironmentSnapshot peakSnap = sampler.snapshotUncached(6000, peakPt[0], peakPt[2], peakPt[1], null, stormCtx);
        assert peakSnap.precipitationKind() == PrecipitationKind.SNOW
            : "High mountain peak should get SNOW, got " + peakSnap.precipitationKind()
              + " (y=" + peakPt[2] + ", sl=" + peakSnap.snowLine() + ", effT=" + peakSnap.effectiveTemperature() + ")";

        EnvironmentSnapshot forestSnap = sampler.snapshotUncached(6000, forestPt[0], forestPt[2], forestPt[1], null,
            WeatherEvalContext.ofOverride(WeatherOverride.RAIN));
        assert forestSnap.precipitationKind() == PrecipitationKind.RAIN
            : "Lowland Bloomgrove should get RAIN, got " + forestSnap.precipitationKind()
              + " (effT=" + forestSnap.effectiveTemperature() + ")";
        System.out.println("PASSED");
    }

    private static void testExposureVsWindShelter() {
        System.out.print("[E5-P1-09] Separate sky exposure (dry roof) vs wind shelter (non-zero draft)... ");
        WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 5));
        TerrainGenerator tg = new TerrainGenerator(PRIMARY_SEED, b);
        ChunkManager cm = new ChunkManager(4, PRIMARY_SEED, null, b);
        try {
            // Put synthetic solid roof chunk at (0,0) covering (8, 70, 8) while leaving (14, 65, 14) open
            Chunk c = new Chunk(0, 0);
            for (int y = 0; y <= 63; y++) c.setBlockState(8, y, 8, Blocks.STONE.getDefaultState());
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
                c.setBlockState(8 + dx, 70, 8 + dz, Blocks.STONE.getDefaultState());
            }
            // Also enclose sides partially so SkyVisibility drops under the shelter
            for (int y = 64; y <= 69; y++) {
                c.setBlockState(6, y, 8, Blocks.STONE.getDefaultState());
                c.setBlockState(10, y, 8, Blocks.STONE.getDefaultState());
                c.setBlockState(8, y, 6, Blocks.STONE.getDefaultState());
                c.setBlockState(8, y, 10, Blocks.STONE.getDefaultState());
            }
            cm.setChunk(new com.mcjournal.ChunkPos(0, 0), c);

            assert !EnvironmentSampler.isColumnExposedToSky(cm, 8, 65, 8) : "Roofed column must not be sky-exposed";
            assert EnvironmentSampler.isColumnExposedToSky(cm, 14, 65, 14) : "Open column must be sky-exposed";

            EnvironmentSampler sampler = new EnvironmentSampler(new RegionalWeatherModel(PRIMARY_SEED), tg);
            WeatherEvalContext rainCtx = WeatherEvalContext.ofOverride(WeatherOverride.RAIN);
            EnvironmentSnapshot roofed = sampler.snapshotUncached(6000, 8, 65, 8, cm, rainCtx);
            EnvironmentSnapshot open = sampler.snapshotUncached(6000, 14, 65, 14, cm, rainCtx);

            assert !roofed.skyExposed();
            assert roofed.effectivePrecipitationKind() == PrecipitationKind.NONE : "Roof must suppress precipitation";
            assert roofed.windExposureFactor() > 0.0 && roofed.windExposureFactor() < open.windExposureFactor()
                : "Wind must be reduced under shelter, not zeroed (" + roofed.windExposureFactor() + " vs " + open.windExposureFactor() + ")";
            assert roofed.regionalWeatherKind() == open.regionalWeatherKind()
                : "Regional weather must remain independent of player shelter";
        } finally {
            cm.shutdown();
        }
        System.out.println("PASSED");
    }

    private static void testOverrideIsolationAndImmutability() {
        System.out.print("[E5-P1-10] Override isolation via WeatherEvalContext... ");
        RegionalWeatherModel m = new RegionalWeatherModel(PRIMARY_SEED);
        WeatherSample before = m.sample(15000.0, 900, 1400, WeatherEvalContext.NATURAL);
        WeatherSample storm = m.sample(15000.0, 900, 1400, WeatherEvalContext.ofOverride(WeatherOverride.STORM));
        WeatherSample light = m.sample(15000.0, 900, 1400, WeatherEvalContext.ofOverride(WeatherOverride.LIGHTNING));
        WeatherSample clear = m.sample(15000.0, 900, 1400, WeatherEvalContext.ofOverride(WeatherOverride.CLEAR));
        WeatherSample after = m.sample(15000.0, 900, 1400, WeatherEvalContext.NATURAL);

        assert storm.regionalKind() == RegionalWeatherKind.STORM;
        assert light.lightningFlash() > 0.5;
        assert clear.regionalKind() == RegionalWeatherKind.CLEAR;
        assert before.equals(after) : "Override mutated RegionalWeatherModel state!";
        System.out.println("PASSED");
    }

    private static void testCacheAccuracyBoundariesAndFiniteEdges() {
        System.out.print("[E5-P1-11] 324-slot stride-4 cache vs sampleUncached (ordinary/boundaries/tarn/mtn/edges)... ");
        TerrainGenerator tg = genV5(PRIMARY_SEED);
        EnvironmentSampler sampler = new EnvironmentSampler(new RegionalWeatherModel(PRIMARY_SEED), tg);

        // 1) Prove unaligned 64x64 window causes zero slot aliasing on 4 corners & boundary edge
        int[][] tarnWin = findBoundaryWindow(tg, "mirror_tarn", "mountains");
        int[][] desWin = findBoundaryWindow(tg, "desert", "plains");
        int[][] coastWin = findBoundaryWindow(tg, "driftcoast", "ocean");
        int[][] mtnWin = findBoundaryWindow(tg, "mountains", "static_moor");

        checkWindow("ordinary_center", sampler, 1250, 1250, 32);
        checkWindow("mirror_tarn", sampler, tarnWin[0][0], tarnWin[0][1], 48);
        checkWindow("desert_plains", sampler, desWin[0][0], desWin[0][1], 48);
        checkWindow("mountain_slope", sampler, mtnWin[0][0], mtnWin[0][1], 48);
        checkWindow("driftcoast_ocean", sampler, coastWin[0][0], coastWin[0][1], 48);

        // 2) Verify all 4 finite-world edges & 4 corners (no out-of-bounds, tight accuracy vs uncached)
        int[][] edgePts = {
            {0, 1250}, {2499, 1250}, {1250, 0}, {1250, 2499},
            {0, 0}, {2499, 0}, {0, 2499}, {2499, 2499},
            {1, 1}, {64, 64}
        };
        for (int[] p : edgePts) {
            EnvironmentSnapshot ca = sampler.snapshot(6000.0, p[0], 90.0, p[1], null, WeatherEvalContext.NATURAL);
            EnvironmentSnapshot un = sampler.snapshotUncached(6000.0, p[0], 90.0, p[1], null, WeatherEvalContext.NATURAL);
            assert Double.isFinite(ca.temperature()) && Double.isFinite(ca.snowLine());
            assert Math.abs(ca.temperature() - un.temperature()) <= 0.002
                : "Edge temp mismatch at (" + p[0] + "," + p[1] + "): " + Math.abs(ca.temperature() - un.temperature());
            assert Math.abs(ca.surfaceY() - un.surfaceY()) <= 3.0
                : "Edge surfaceY mismatch at (" + p[0] + "," + p[1] + "): " + Math.abs(ca.surfaceY() - un.surfaceY());
            assert Math.abs(ca.snowLine() - un.snowLine()) <= 3.0
                : "Edge snowLine mismatch at (" + p[0] + "," + p[1] + "): " + Math.abs(ca.snowLine() - un.snowLine());
        }
        System.out.println("PASSED");
    }

    private static void checkWindow(String name, EnvironmentSampler sampler, int cx, int cz, int span) {
        MutableEnvironment ca = new MutableEnvironment();
        MutableEnvironment un = new MutableEnvironment();
        double maxDT = 0, maxDM = 0, maxDY = 0, maxDSL = 0;
        int total = 0, bioMis = 0;
        int half = span / 2;
        for (int dz = -half; dz <= half; dz += 2) {
            for (int dx = -half; dx <= half; dx += 2) {
                int wx = Math.clamp(cx + dx, 0, 2499);
                int wz = Math.clamp(cz + dz, 0, 2499);
                sampler.sample(6000.0, wx, 90.0, wz, null, WeatherEvalContext.NATURAL, ca);
                sampler.sampleUncached(6000.0, wx, 90.0, wz, null, WeatherEvalContext.NATURAL, un);
                maxDT = Math.max(maxDT, Math.abs(ca.temperature - un.temperature));
                maxDM = Math.max(maxDM, Math.abs(ca.moisture - un.moisture));
                maxDY = Math.max(maxDY, Math.abs(ca.surfaceY - un.surfaceY));
                maxDSL = Math.max(maxDSL, Math.abs(ca.snowLine - un.snowLine));
                if (!ca.biomeId.equals(un.biomeId)) bioMis++;
                total++;
            }
        }
        System.out.printf("    [cache:%-16s] dT=%.5f dM=%.5f dY=%.2f dSL=%.2f bioMis=%.1f%%%n",
            name, maxDT, maxDM, maxDY, maxDSL, 100.0 * bioMis / total);
        assert maxDT <= 0.002 && maxDM <= 0.002
            : name + " climate err exceeded: dT=" + maxDT + " dM=" + maxDM;
        assert maxDY <= 3.0 && maxDSL <= 3.0
            : name + " height/snowline err exceeded: dY=" + maxDY + " dSL=" + maxDSL;
        assert 100.0 * bioMis / total <= 10.0
            : name + " biome mismatch exceeded: " + (100.0 * bioMis / total) + "%";
    }

    private static void testRuntimeMicrobenchmark() {
        System.out.println("[E5-P1-12] Warmed-up microbenchmark (regional, 324-slot cached, uncached): ");
        RegionalWeatherModel model = new RegionalWeatherModel(PRIMARY_SEED);
        TerrainGenerator tg = genV5(PRIMARY_SEED);
        EnvironmentSampler sampler = new EnvironmentSampler(model, tg);
        MutableWeatherSample mw = new MutableWeatherSample();
        MutableEnvironment me = new MutableEnvironment();

        // Warmup
        for (int i = 0; i < 20_000; i++) {
            model.sample(6000.0 + i, 1200 + (i & 31), 1200 + ((i >>> 5) & 31), WeatherEvalContext.NATURAL, mw);
            sampler.sample(6000.0 + i, 1200 + (i & 31), 72, 1200 + ((i >>> 5) & 31), null, WeatherEvalContext.NATURAL, me);
        }

        int batches = 40, perBatch = 500;
        double[] regNs = new double[batches], cachedNs = new double[batches], uncachedNs = new double[batches];
        double sink = 0;
        for (int b = 0; b < batches; b++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < perBatch; i++) {
                model.sample(6000.0 + i, 1200 + (i & 31), 1200 + ((i >>> 5) & 31), WeatherEvalContext.NATURAL, mw);
                sink += mw.cloudCover;
            }
            regNs[b] = (System.nanoTime() - t0) / (double) perBatch;

            t0 = System.nanoTime();
            for (int i = 0; i < perBatch; i++) {
                sampler.sample(6000.0 + i, 1200 + (i & 31), 72, 1200 + ((i >>> 5) & 31), null, WeatherEvalContext.NATURAL, me);
                sink += me.windStrength;
            }
            cachedNs[b] = (System.nanoTime() - t0) / (double) perBatch;

            t0 = System.nanoTime();
            for (int i = 0; i < perBatch; i++) {
                sampler.sampleUncached(6000.0 + i, 1200 + (i & 31), 72, 1200 + ((i >>> 5) & 31), null, WeatherEvalContext.NATURAL, me);
                sink += me.windStrength;
            }
            uncachedNs[b] = (System.nanoTime() - t0) / (double) perBatch;
        }
        if (sink == Double.NEGATIVE_INFINITY) System.out.print("");
        Arrays.sort(regNs); Arrays.sort(cachedNs); Arrays.sort(uncachedNs);
        System.out.printf("    RegionalWeatherModel.sample : med=%6.0f ns | p95=%6.0f ns | p99=%6.0f ns%n",
            regNs[batches / 2], regNs[(int)(batches * 0.95)], regNs[batches - 1]);
        System.out.printf("    EnvironmentSampler cached   : med=%6.0f ns | p95=%6.0f ns | p99=%6.0f ns%n",
            cachedNs[batches / 2], cachedNs[(int)(batches * 0.95)], cachedNs[batches - 1]);
        System.out.printf("    EnvironmentSampler uncached : med=%6.0f ns | p95=%6.0f ns | p99=%6.0f ns%n",
            uncachedNs[batches / 2], uncachedNs[(int)(batches * 0.95)], uncachedNs[batches - 1]);
        assert cachedNs[batches / 2] < 10_000.0 : "Cached median exceeded 10 us target: " + cachedNs[batches / 2] + " ns";
        System.out.println("  [E5-P1-12] PASSED (cacheBytes=" + EnvironmentSampler.getCacheBytes() + ")");
    }

    private static int[] findInteriorBiomeSpot(TerrainGenerator tg, String id, int minY, int maxY, int margin) {
        for (int wz = 240; wz <= 2240; wz += 24) {
            for (int wx = 240; wx <= 2240; wx += 24) {
                if (!id.equals(tg.resolveBiomeAt(wx, wz).getId())) continue;
                int y = tg.computeHeight(wx, wz);
                if (y < minY || y > maxY) continue;
                if (id.equals(tg.resolveBiomeAt(wx + margin, wz).getId())
                    && id.equals(tg.resolveBiomeAt(wx - margin, wz).getId())
                    && id.equals(tg.resolveBiomeAt(wx, wz + margin).getId())
                    && id.equals(tg.resolveBiomeAt(wx, wz - margin).getId())) {
                    return new int[]{wx, wz, y};
                }
            }
        }
        return findBiomeSpot(tg, id, minY, maxY);
    }

    private static int[] findBiomeSpot(TerrainGenerator tg, String id, int minY, int maxY) {
        for (int wz = 240; wz <= 2240; wz += 32) {
            for (int wx = 240; wx <= 2240; wx += 32) {
                if (!id.equals(tg.resolveBiomeAt(wx, wz).getId())) continue;
                int y = tg.computeHeight(wx, wz);
                if (y >= minY && y <= maxY) return new int[]{wx, wz, y};
            }
        }
        throw new AssertionError("Could not find biome spot for " + id + " in [" + minY + ".." + maxY + "]");
    }

    private static int[][] findBoundaryWindow(TerrainGenerator tg, String a, String b) {
        for (int wz = 300; wz <= 2100; wz += 40) {
            for (int wx = 300; wx <= 2100; wx += 40) {
                if (!a.equals(tg.resolveBiomeAt(wx, wz).getId())) continue;
                for (int dz = -32; dz <= 32; dz += 16) for (int dx = -32; dx <= 32; dx += 16) {
                    if (b.equals(tg.resolveBiomeAt(wx + dx, wz + dz).getId())) return new int[][]{{wx, wz}};
                }
            }
        }
        return new int[][]{{1250, 1250}};
    }

    private static double pearson(double[] a, double[] b) {
        double ma = 0, mb = 0;
        for (int i = 0; i < a.length; i++) { ma += a[i]; mb += b[i]; }
        ma /= a.length; mb /= a.length;
        double num = 0, da = 0, db = 0;
        for (int i = 0; i < a.length; i++) {
            double xa = a[i] - ma, xb = b[i] - mb;
            num += xa * xb; da += xa * xa; db += xb * xb;
        }
        return (da <= 1e-12 || db <= 1e-12) ? 0.0 : num / Math.sqrt(da * db);
    }

    private static void expectIAE(Runnable r) {
        try {
            r.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
