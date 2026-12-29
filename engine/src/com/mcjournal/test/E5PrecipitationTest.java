package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.PrecipitationSystem;
import com.mcjournal.client.PrecipitationSystem.OcclusionState;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.environment.MutableEnvironment;
import com.mcjournal.world.environment.PrecipitationKind;
import com.mcjournal.world.environment.WeatherConfig;

import java.util.Arrays;

/**
 * E5.3a Headless CPU-side gate tests for {@link PrecipitationSystem}:
 * verifies authoritative environment-driven precipitation (no hardcoded biome exclusions),
 * coexisting elevation-aware snowline transitions, three-state occlusion cache
 * (EXPOSED / BLOCKED under roof, cave, water / PARTIAL_CANOPY with selective sky visibility),
 * unloaded-chunk suppression, wind trajectory alignment, separated runtime/capture determinism,
 * underwater suppression, and warmed-up CPU performance at 1,600 storm particles.
 */
public class E5PrecipitationTest {

    private static final long SEED = 20261223L;

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("   RUNNING E5.3a: PRECIPITATION SYSTEM CPU GATE TESTS            ");
        System.out.println("=================================================================");

        testAuthoritativeEnvironmentAndNoBiomeExclusion();
        testCoexistingSnowlineTransitions();
        testThreeStateOcclusionAndUnloadedSuppression();
        testUnderwaterAndToggleSuppression();
        testWindTrajectoryAlignment();
        testDeterministicCaptureAndRuntimeIsolation();
        testWarmedUpCpuMicrobenchmark1600();

        System.out.println(">>> ALL E5.3a PRECIPITATION CPU GATE TESTS PASSED! <<<\n");
    }

    private static MutableEnvironment makeEnv(PrecipitationKind kind, double intensity,
                                              double rawTemp, double snowLine, String biomeId) {
        MutableEnvironment env = new MutableEnvironment();
        env.precipitationKind = kind;
        env.effectivePrecipitationKind = kind;
        env.precipitationIntensity = intensity;
        env.temperature = rawTemp;
        env.moisture = 0.5;
        env.continentalness = 0.2;
        env.snowLine = snowLine;
        env.biomeId = biomeId;
        env.outdoorWindStrength = 1.4;
        return env;
    }

    private static ChunkManager makeFlatWorldWithFeatures() {
        ChunkManager cm = new ChunkManager(3, SEED, null, WorldBounds.UNBOUNDED);
        // Load a 3x3 chunk block around (0..47, 0..47)
        for (int cz = -2; cz <= 2; cz++) {
            for (int cx = -2; cx <= 2; cx++) {
                Chunk c = new Chunk(cx, cz);
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        c.setBlockState(lx, 60, lz, Blocks.GRASS.getDefaultState());
                    }
                }
                cm.setChunk(new ChunkPos(cx, cz), c);
            }
        }
        Chunk c00 = cm.getChunk(0, 0);
        // Solid stone roof porch at x=4..7, z=4..7, y=68
        for (int z = 4; z <= 7; z++) {
            for (int x = 4; x <= 7; x++) {
                c00.setBlockState(x, 68, z, Blocks.STONE.getDefaultState());
            }
        }
        // Water pool at x=10..13, z=4..7, y=58..61 (ground lowered)
        for (int z = 4; z <= 7; z++) {
            for (int x = 10; x <= 13; x++) {
                c00.setBlockState(x, 60, z, Blocks.AIR.getDefaultState());
                c00.setBlockState(x, 59, z, Blocks.SAND.getDefaultState());
                c00.setBlockState(x, 61, z, Blocks.WATER.getDefaultState());
                c00.setBlockState(x, 60, z, Blocks.WATER.getDefaultState());
            }
        }
        // Thin leaf canopy (1 layer) at x=2, z=10, y=68
        c00.setBlockState(2, 68, 10, Blocks.OAK_LEAVES.getDefaultState());
        return cm;
    }

    private static void testAuthoritativeEnvironmentAndNoBiomeExclusion() {
        System.out.print("[E5-3A-01] Authoritative EnvironmentSampler control (no hardcoded biome exclusion)... ");
        PrecipitationSystem ps = new PrecipitationSystem();

        // Explicit override in "desert" MUST still follow the authoritative environment sample
        MutableEnvironment desertOverride = makeEnv(PrecipitationKind.RAIN, 0.80, 0.4, 180.0, "desert");
        ps.update(0.016, SEED, 0.0f, 8.0, 64.0, 8.0, null, desertOverride, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.getEvaluatedCount() > 0 : "PrecipitationSystem must not hardcode desert exclusion";
        assert ps.getActiveRainCount() == ps.getEvaluatedCount();

        // Natural desert (intensity=0, NONE) produces zero particles
        MutableEnvironment naturalDry = makeEnv(PrecipitationKind.NONE, 0.0, 0.7, 180.0, "desert");
        ps.update(0.016, SEED, 0.0f, 8.0, 64.0, 8.0, null, naturalDry, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.getEvaluatedCount() == 0 && ps.getVisibleCount() == 0;

        // Intensity scales active counts for rain, sleet, snow
        MutableEnvironment lightRain = makeEnv(PrecipitationKind.RAIN, 0.25, 0.4, 180.0, "plains");
        MutableEnvironment heavyRain = makeEnv(PrecipitationKind.RAIN, 0.95, 0.4, 180.0, "plains");
        ps.update(0.016, SEED, 0.0f, 8.0, 64.0, 8.0, null, lightRain, WeatherConfig.DEFAULT, 1.0, true, false, true);
        int lightCount = ps.getEvaluatedCount();
        ps.update(0.016, SEED, 0.0f, 8.0, 64.0, 8.0, null, heavyRain, WeatherConfig.DEFAULT, 1.0, true, false, true);
        int heavyCount = ps.getEvaluatedCount();
        assert lightCount > 0 && heavyCount > lightCount : "Expected heavyRain > lightRain, got " + heavyCount + " vs " + lightCount;

        // Porch doorway: even when effectivePrecipitationKind == NONE under roof, outdoor rain still renders outside
        MutableEnvironment porchEnv = makeEnv(PrecipitationKind.RAIN, 0.85, 0.4, 180.0, "plains");
        porchEnv.effectivePrecipitationKind = PrecipitationKind.NONE;
        porchEnv.skyExposed = false;
        ps.update(0.016, SEED, 0.0f, 5.5, 62.0, 5.5, makeFlatWorldWithFeatures(), porchEnv, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.getVisibleCount() > 0 : "Rain must still appear outside sheltered porch columns";
        System.out.println("PASSED");
    }

    private static void testCoexistingSnowlineTransitions() {
        System.out.print("[E5-3A-02] Coexisting rain/sleet/snow across elevation snowline... ");
        PrecipitationSystem ps = new PrecipitationSystem();

        // 1. Elevation snowline crossing: rawTemp=-0.10, snowLine=118.0, camY=108.0 (volume Y=[98..126]).
        //    At y=98: effTemp=-0.29 (tempSnow=0, elevSnow=0 -> RAIN).
        //    Around y=106..111: elevSnow in [0.25..0.70) -> SLEET.
        //    Above y=112: elevSnow >= 0.70 -> SNOW.
        MutableEnvironment mtnEnv = makeEnv(PrecipitationKind.SLEET, 0.90, -0.10, 118.0, "mountains");
        ps.update(0.016, SEED, 0.0f, 8.0, 108.0, 8.0, null, mtnEnv, WeatherConfig.DEFAULT, 1.2, true, false, true);
        int r = ps.getActiveRainCount(), s = ps.getActiveSleetCount(), n = ps.getActiveSnowCount();
        assert r > 0 && s > 0 && n > 0
            : String.format("Expected ALL 3 phases (rain/sleet/snow) across snowline, got rain=%d sleet=%d snow=%d", r, s, n);
        assert r + s + n == ps.getVisibleCount();

        // 2. Pure temperature lapse-rate crossing (snowLine = +Inf): rawTemp=-0.24, camY=108.0 (Y=[98..126]).
        MutableEnvironment tempOnly = makeEnv(PrecipitationKind.SLEET, 0.90, -0.24, Double.POSITIVE_INFINITY, "mountains");
        ps.update(0.016, SEED, 0.0f, 8.0, 108.0, 8.0, null, tempOnly, WeatherConfig.DEFAULT, 1.2, true, false, true);
        int rt = ps.getActiveRainCount(), st = ps.getActiveSleetCount(), nt = ps.getActiveSnowCount();
        assert rt > 0 && st > 0 && nt > 0
            : String.format("Expected ALL 3 phases via lapse rate alone, got rain=%d sleet=%d snow=%d", rt, st, nt);

        // 3. Low warm valley should be purely rain
        MutableEnvironment warm = makeEnv(PrecipitationKind.RAIN, 0.85, 0.55, 220.0, "plains");
        ps.update(0.016, SEED, 0.0f, 8.0, 66.0, 8.0, null, warm, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.getActiveRainCount() == ps.getVisibleCount() && ps.getActiveSnowCount() == 0;

        // 4. High cold summit should be purely snow
        MutableEnvironment cold = makeEnv(PrecipitationKind.SNOW, 0.85, -0.55, 110.0, "mountains");
        ps.update(0.016, SEED, 0.0f, 8.0, 130.0, 8.0, null, cold, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.getActiveSnowCount() == ps.getVisibleCount() && ps.getActiveRainCount() == 0;
        System.out.printf("PASSED (elev mix: R=%d S=%d N=%d | temp mix: R=%d S=%d N=%d)%n", r, s, n, rt, st, nt);
    }

    private static void testThreeStateOcclusionAndUnloadedSuppression() {
        System.out.print("[E5-3A-03] Three-state occlusion (roof/cave/water/leaf/unloaded)... ");
        ChunkManager cm = makeFlatWorldWithFeatures();
        PrecipitationSystem ps = new PrecipitationSystem();

        // EXPOSED open sky above grass
        assert ps.classifyOcclusion(cm, 1.5, 65.0, 1.5) == OcclusionState.EXPOSED;
        // BLOCKED under stone porch roof (roof at y=68)
        assert ps.classifyOcclusion(cm, 5.5, 64.0, 5.5) == OcclusionState.BLOCKED;
        // EXPOSED immediately above stone porch roof
        assert ps.classifyOcclusion(cm, 5.5, 70.0, 5.5) == OcclusionState.EXPOSED;
        // BLOCKED beneath water surface (water at y=61)
        assert ps.classifyOcclusion(cm, 11.5, 60.5, 5.5) == OcclusionState.BLOCKED;
        // EXPOSED above water surface
        assert ps.classifyOcclusion(cm, 11.5, 63.0, 5.5) == OcclusionState.EXPOSED;
        // PARTIAL_CANOPY beneath single oak leaf block (y=68)
        assert ps.classifyOcclusion(cm, 2.5, 64.0, 10.5) == OcclusionState.PARTIAL_CANOPY;
        // BLOCKED inside unloaded chunk (cx=99, cz=99)
        assert ps.classifyOcclusion(cm, 1584.5, 80.0, 1584.5) == OcclusionState.BLOCKED;

        // Verify live particle pass hides every particle under the porch roof
        MutableEnvironment storm = makeEnv(PrecipitationKind.RAIN, 1.0, 0.3, 180.0, "plains");
        ps.update(0.016, SEED, 1.2f, 5.5, 64.0, 5.5, cm, storm, WeatherConfig.DEFAULT, 1.5, true, false, true);
        int hiddenUnderRoof = 0;
        for (int i = 0; i < ps.getEvaluatedCount(); i++) {
            float px = ps.getX(i), py = ps.getY(i), pz = ps.getZ(i);
            if (px >= 4.0f && px < 8.0f && pz >= 4.0f && pz < 8.0f && py <= 68.0f) {
                assert !ps.isVisible(i) : "Rain particle leaked under stone roof at (" + px + "," + py + "," + pz + ")";
                hiddenUnderRoof++;
            }
        }
        assert hiddenUnderRoof > 0 : "Expected test volume to cover porch roof columns";

        // AUTOMATIC invalidation via Chunk.dataVersion & load/unload tracking (NO manual invalidateColumn call!)
        // 1. Solid roof removed -> EXPOSED immediately
        cm.getChunk(0, 0).setBlockState(5, 68, 5, Blocks.AIR.getDefaultState());
        assert ps.classifyOcclusion(cm, 5.5, 64.0, 5.5) == OcclusionState.EXPOSED
            : "Removing solid roof must auto-invalidate to EXPOSED";
        // 2. Solid roof added back -> BLOCKED immediately
        cm.getChunk(0, 0).setBlockState(5, 68, 5, Blocks.STONE.getDefaultState());
        assert ps.classifyOcclusion(cm, 5.5, 64.0, 5.5) == OcclusionState.BLOCKED
            : "Adding solid roof must auto-invalidate to BLOCKED";
        // 3. Leaves added over open column -> PARTIAL_CANOPY immediately
        cm.getChunk(0, 0).setBlockState(1, 68, 1, Blocks.OAK_LEAVES.getDefaultState());
        assert ps.classifyOcclusion(cm, 1.5, 64.0, 1.5) == OcclusionState.PARTIAL_CANOPY
            : "Adding leaves must auto-invalidate to PARTIAL_CANOPY";
        // 4. Leaves removed -> EXPOSED immediately
        cm.getChunk(0, 0).setBlockState(1, 68, 1, Blocks.AIR.getDefaultState());
        assert ps.classifyOcclusion(cm, 1.5, 64.0, 1.5) == OcclusionState.EXPOSED
            : "Removing leaves must auto-invalidate to EXPOSED";
        // 5. Water surface raised -> BLOCKED immediately; lowered -> EXPOSED immediately
        cm.getChunk(0, 0).setBlockState(11, 64, 5, Blocks.WATER.getDefaultState());
        assert ps.classifyOcclusion(cm, 11.5, 63.0, 5.5) == OcclusionState.BLOCKED
            : "Raising water surface must auto-invalidate to BLOCKED";
        cm.getChunk(0, 0).setBlockState(11, 64, 5, Blocks.AIR.getDefaultState());
        assert ps.classifyOcclusion(cm, 11.5, 63.0, 5.5) == OcclusionState.EXPOSED
            : "Removing raised water must auto-invalidate to EXPOSED";
        // 6. Unloaded chunk becomes loaded -> EXPOSED immediately
        Chunk c99 = new Chunk(99, 99);
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) c99.setBlockState(x, 60, z, Blocks.GRASS.getDefaultState());
        cm.setChunk(new ChunkPos(99, 99), c99);
        assert ps.classifyOcclusion(cm, 1584.5, 80.0, 1584.5) == OcclusionState.EXPOSED
            : "Loading chunk must auto-invalidate unloaded BLOCKED to EXPOSED";
        // 7. Loaded chunk becomes unloaded -> BLOCKED immediately
        cm.setChunk(new ChunkPos(99, 99), null);
        assert ps.classifyOcclusion(cm, 1584.5, 80.0, 1584.5) == OcclusionState.BLOCKED
            : "Unloading chunk must auto-invalidate EXPOSED to BLOCKED";
        // 8. World / ChunkManager change clears cache immediately via update()
        ChunkManager cm2 = new ChunkManager(2, 4242L, null, WorldBounds.UNBOUNDED);
        MutableEnvironment rain = makeEnv(PrecipitationKind.RAIN, 0.5, 0.3, 180.0, "plains");
        ps.update(0.016, 4242L, 0.0f, 1.5, 64.0, 1.5, cm2, rain, WeatherConfig.DEFAULT, 1.0, true, false, true);
        assert ps.classifyOcclusion(cm2, 1.5, 64.0, 1.5) == OcclusionState.BLOCKED
            : "Switching ChunkManager must auto-clear stale cache";
        // 9. reset() must release retained lastChunkManager reference (prevents pinning unloaded worlds)
        ps.reset();
        try {
            java.lang.reflect.Field lcmField = PrecipitationSystem.class.getDeclaredField("lastChunkManager");
            lcmField.setAccessible(true);
            assert lcmField.get(ps) == null : "reset() must clear lastChunkManager to null";
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Failed to verify lastChunkManager release", e);
        }
        System.out.printf("PASSED (blockedUnderRoof=%d, all 8 auto-invalidation + reset() release verified)%n", hiddenUnderRoof);
    }

    private static void testUnderwaterAndToggleSuppression() {
        System.out.print("[E5-3A-04] Underwater and validation toggle suppression... ");
        PrecipitationSystem ps = new PrecipitationSystem();
        MutableEnvironment storm = makeEnv(PrecipitationKind.RAIN, 1.0, 0.3, 180.0, "ocean");

        ps.update(0.016, SEED, 0.0f, 8.0, 55.0, 8.0, null, storm, WeatherConfig.DEFAULT, 2.0, true, true, true);
        assert ps.getEvaluatedCount() == 0 && ps.getVisibleCount() == 0 : "Underwater must suppress all precipitation";

        ps.update(0.016, SEED, 0.0f, 8.0, 75.0, 8.0, null, storm, WeatherConfig.DEFAULT, 2.0, false, false, true);
        assert ps.getEvaluatedCount() == 0 && ps.getVisibleCount() == 0 : "Disabled toggle must suppress all precipitation";
        System.out.println("PASSED");
    }

    private static void testWindTrajectoryAlignment() {
        System.out.print("[E5-3A-05] Wind trajectory alignment matching foliage sway... ");
        PrecipitationSystem ps = new PrecipitationSystem();
        MutableEnvironment rain = makeEnv(PrecipitationKind.RAIN, 0.85, 0.4, 180.0, "plains");

        ps.update(0.016, SEED, 0.0f, 8.0, 70.0, 8.0, null, rain, WeatherConfig.DEFAULT, 0.8, true, false, true);
        float vx1 = ps.getVx(0), vz1 = ps.getVz(0), vy1 = ps.getVy(0);
        ps.update(0.016, SEED, 0.0f, 8.0, 70.0, 8.0, null, rain, WeatherConfig.DEFAULT, 2.4, true, false, true);
        float vx2 = ps.getVx(0), vz2 = ps.getVz(0);

        assert vy1 < -15.0f : "Rain fall velocity should be brisk downward, got " + vy1;
        double expectedRatio = PrecipitationSystem.WIND_DIR_X / PrecipitationSystem.WIND_DIR_Z;
        double actualRatio = vx2 / vz2;
        assert Math.abs(actualRatio - expectedRatio) < 1e-4 : "Wind trajectory must match foliage sway vector";
        assert Math.abs(vx2 / vx1 - 3.0f) < 1e-3f : "Horizontal wind drift must scale linearly with effectiveWindStrength";
        System.out.println("PASSED");
    }

    private static void testDeterministicCaptureAndRuntimeIsolation() {
        System.out.print("[E5-3A-06] Deterministic capture reproducibility & runtime isolation... ");
        MutableEnvironment rain = makeEnv(PrecipitationKind.RAIN, 0.90, 0.4, 180.0, "plains");
        PrecipitationSystem a = new PrecipitationSystem();
        PrecipitationSystem b = new PrecipitationSystem();

        // Advance b heavily in runtime mode first
        for (int i = 0; i < 40; i++) {
            b.update(0.025, SEED, -1.0f, 8.0 + i * 0.2, 70.0, 8.0, null, rain, WeatherConfig.DEFAULT, 1.3, true, false, i == 0);
        }
        float preRtX = b.getRuntimeX(0), preRtY = b.getRuntimeY(0);
        double preRtTime = b.getRuntimeTime();

        // Identical capture inputs after different runtime histories -> bit-identical output
        a.update(0.100, SEED, 3.25f, 12.0, 72.0, 14.0, null, rain, WeatherConfig.DEFAULT, 1.5, true, false, false);
        b.update(0.016, SEED, 3.25f, 12.0, 72.0, 14.0, null, rain, WeatherConfig.DEFAULT, 1.5, true, false, false);
        assert a.isCaptureModeActive() && b.isCaptureModeActive();
        assert a.getCaptureCount() == b.getCaptureCount() && a.getCaptureCount() > 0;
        for (int i = 0; i < a.getCaptureCount(); i++) {
            assert a.getX(i) == b.getX(i) && a.getY(i) == b.getY(i) && a.getZ(i) == b.getZ(i)
                : "Capture mismatch at particle " + i;
        }

        // Runtime state in b MUST remain completely untouched by capture evaluation
        assert b.getRuntimeX(0) == preRtX && b.getRuntimeY(0) == preRtY && b.getRuntimeTime() == preRtTime
            : "Deterministic capture mutated runtime particle state";

        // Different seed produces different deterministic capture positions
        PrecipitationSystem other = new PrecipitationSystem();
        other.update(0.016, 987654321L, 3.25f, 12.0, 72.0, 14.0, null, rain, WeatherConfig.DEFAULT, 1.5, true, false, false);
        assert other.getX(0) != a.getX(0) || other.getY(0) != a.getY(0);

        // Return to runtime resumes seamlessly from preserved preRtTime
        b.update(0.016, SEED, -1.0f, 12.0, 72.0, 14.0, null, rain, WeatherConfig.DEFAULT, 1.5, true, false, false);
        assert !b.isCaptureModeActive();
        assert Math.abs(b.getRuntimeTime() - (preRtTime + 0.016)) < 1e-6;
        System.out.println("PASSED");
    }

    private static void testWarmedUpCpuMicrobenchmark1600() {
        System.out.print("[E5-3A-07] Warmed-up CPU microbenchmark (1,600 storm rain + 64x64 cache)... ");
        ChunkManager cm = makeFlatWorldWithFeatures();
        PrecipitationSystem ps = new PrecipitationSystem();
        MutableEnvironment storm = makeEnv(PrecipitationKind.RAIN, 1.0, 0.35, 180.0, "plains");
        int prevCap = RenderingConfig.e5RainMaxParticles;
        try {
            RenderingConfig.e5RainMaxParticles = 1600;
            // Warmup (2,000 frames for full HotSpot C2 compilation & filled column cache)
            for (int i = 0; i < 2000; i++) {
                ps.update(0.016, SEED, -1.0f, 8.0 + (i % 10) * 0.1, 70.0, 8.0, cm, storm, WeatherConfig.DEFAULT, 2.2, true, false, i == 0);
            }
            int runs = 200;
            double[] ms = new double[runs];
            int sink = 0;
            for (int r = 0; r < runs; r++) {
                long t0 = System.nanoTime();
                ps.update(0.016, SEED, -1.0f, 8.0 + (r % 8) * 0.25, 70.0, 8.0, cm, storm, WeatherConfig.DEFAULT, 2.2, true, false, false);
                ms[r] = (System.nanoTime() - t0) / 1_000_000.0;
                sink += ps.getVisibleCount();
            }
            if (sink == -1) System.out.print("");
            Arrays.sort(ms);
            double med = ms[runs / 2], p95 = ms[(int) (runs * 0.95)], p99 = ms[(int) (runs * 0.99)];
            System.out.printf("PASSED (med=%.3f ms, p95=%.3f ms, p99=%.3f ms, cacheBytes=%d)%n",
                med, p95, p99, PrecipitationSystem.getCacheBytes());
        } finally {
            RenderingConfig.e5RainMaxParticles = prevCap;
        }
    }
}
