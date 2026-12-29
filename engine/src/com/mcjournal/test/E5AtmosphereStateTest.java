package com.mcjournal.test;

import com.mcjournal.ChunkManager;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.client.AtmosphereState;
import com.mcjournal.client.Camera;
import com.mcjournal.client.GameSettings;
import com.mcjournal.client.Player;
import com.mcjournal.client.WorldSession;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.environment.*;
import org.joml.Vector3f;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * E5.2a Headless CPU-side gate tests for {@link AtmosphereState}:
 * verifies clear/disabled/underwater exact parity, distinct per-output temporal smoothing,
 * unsmoothed lightning envelope pass-through, deterministic cloud-offset contract,
 * seamless deterministic->runtime handoff, wind clamping, and hot-path timing.
 */
public class E5AtmosphereStateTest {

    private static final long PRIMARY_SEED = 20261223L;

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("  RUNNING E5.2a: ATMOSPHERE STATE & CLOUD OFFSET CPU GATE TESTS  ");
        System.out.println("=================================================================");

        testExactClearWeatherParity();
        testDisabledAndUnderwaterParity();
        testDistinctPerOutputSmoothingRatesAndUnsmoothedLightning();
        testRuntimeCloudOffsetMonotonicity();
        testDeterministicCloudOffsetAndSeamlessHandoff();
        testDeterministicSeedAndAccumulatorIsolation();
        testOutdoorWindAndClampBounds();
        testStormReadabilityBounds();
        testWorldSessionFailedLoadCleanup();
        testCombinedFrameCpuMicrobenchmark();

        System.out.println(">>> ALL E5.2a ATMOSPHERE STATE CPU GATE TESTS PASSED! <<<\n");
    }

    private static MutableEnvironment makeEnv(double cloud, double overcast, double storm,
                                              double mist, double outdoorWind, double localWind,
                                              double lightning) {
        MutableEnvironment env = new MutableEnvironment();
        env.cloudCover = cloud;
        env.overcast = overcast;
        env.stormIntensity = storm;
        env.mistFactor = mist;
        env.outdoorWindStrength = outdoorWind;
        env.windStrength = localWind;
        env.lightningFlash = lightning;
        return env;
    }

    private static void testExactClearWeatherParity() {
        System.out.print("[E5-2A-01] Exact clear-weather lighting/fog/shadow parity... ");
        AtmosphereState st = new AtmosphereState();
        MutableEnvironment clear = makeEnv(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, clear, true, false, true, 1.0f);

        assert st.getDirectLightScale() == 1.0f;
        assert st.getSkyAmbientR() == 1.0f && st.getSkyAmbientG() == 1.0f && st.getSkyAmbientB() == 1.0f;
        assert st.getGroundAmbientScale() == 1.0f;
        assert st.getShadowWeatherScale() == 1.0f;
        assert st.getWeatherFogScale() == 1.0f;
        assert st.getLightningFlash() == 0.0f;

        Vector3f baseD = new Vector3f(0.62f, 0.58f, 0.52f);
        Vector3f baseS = new Vector3f(0.25f, 0.30f, 0.37f);
        Vector3f baseG = new Vector3f(0.16f, 0.15f, 0.13f);
        Vector3f outD = new Vector3f(), outS = new Vector3f(), outG = new Vector3f();
        st.applyLighting(baseD, baseS, baseG, 1.0f, outD, outS, outG);
        assert outD.equals(baseD) && outS.equals(baseS) && outG.equals(baseG)
            : "Clear weather altered baseline lighting colors";
        System.out.println("PASSED");
    }

    private static void testDisabledAndUnderwaterParity() {
        System.out.print("[E5-2A-02] Disabled toggle & underwater exact parity... ");
        AtmosphereState st = new AtmosphereState();
        MutableEnvironment storm = makeEnv(1.0, 1.0, 1.0, 1.0, 2.5, 0.2, 0.9);

        // Disabled switch
        st.update(0.016, PRIMARY_SEED, 6000.0, 0.0f, storm, false, false, true, 1.0f);
        assert st.getOvercast() == 0.0f && st.getStorm() == 0.0f && st.getLightningFlash() == 0.0f;
        assert st.getDirectLightScale() == 1.0f && st.getShadowWeatherScale() == 1.0f;
        assert st.getWeatherFogScale() == 1.0f && st.getMistStrength() == 0.0f;
        assert st.getCloudCover() == AtmosphereState.NEUTRAL_CLOUD_COVER;
        // Legacy baseline cloud offset formula when disabled
        st.update(0.016, PRIMARY_SEED, 6000.0, 10.0f, storm, false, false, true, 1.0f);
        assert Math.abs(st.getCloudOffsetX() - (10.0f * (float) AtmosphereState.BASE_CLOUD_DX)) < 1e-6f;
        assert Math.abs(st.getCloudOffsetZ() - (10.0f * (float) AtmosphereState.BASE_CLOUD_DZ)) < 1e-6f;

        // Underwater parity even with weather enabled
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, storm, true, true, true, 1.0f);
        assert st.getOvercast() == 0.0f && st.getStorm() == 0.0f && st.getLightningFlash() == 0.0f;
        assert st.getDirectLightScale() == 1.0f && st.getWeatherFogScale() == 1.0f && st.getMistStrength() == 0.0f;
        System.out.println("PASSED");
    }

    private static void testDistinctPerOutputSmoothingRatesAndUnsmoothedLightning() {
        System.out.print("[E5-2A-03] Distinct smoothing rates & unsmoothed lightning pulse... ");
        AtmosphereState st = new AtmosphereState();
        MutableEnvironment clear = makeEnv(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, clear, true, false, true, 1.0f);

        // Step 0.5 seconds into full storm + lightning flash = 0.85
        MutableEnvironment storm = makeEnv(1.0, 1.0, 1.0, 1.0, 2.0, 2.0, 0.85);
        st.update(0.5, PRIMARY_SEED, 6010.0, -1.0f, storm, true, false, false, 1.0f);

        // Check normalized progress: lighting > wind > clouds > fog/mist
        double pLight = st.getOvercast();
        double pWind = (st.getEffectiveWindStrength() - 1.0) / (2.0 - 1.0);
        double pCloud = st.getCloudCover();
        double pMist = st.getMistStrength() / 0.65;

        assert pLight > pWind && pWind > pCloud && pCloud > pMist
            : String.format("Expected lighting>wind>cloud>mist progress, got %.3f > %.3f > %.3f > %.3f",
                pLight, pWind, pCloud, pMist);
        // Lightning MUST pass through unsmoothed instantaneously
        assert st.getLightningFlash() == 0.85f : "Lightning must not be damped, got " + st.getLightningFlash();
        // Next frame lightning drops to 0.0 instantly
        storm.lightningFlash = 0.0;
        st.update(0.016, PRIMARY_SEED, 6011.0, -1.0f, storm, true, false, false, 1.0f);
        assert st.getLightningFlash() == 0.0f : "Lightning decay must not lag";
        System.out.printf("PASSED (progress L=%.2f W=%.2f C=%.2f M=%.2f)%n", pLight, pWind, pCloud, pMist);
    }

    private static void testRuntimeCloudOffsetMonotonicity() {
        System.out.print("[E5-2A-04] Monotonic runtime cloud offset across speed spikes... ");
        AtmosphereState st = new AtmosphereState();
        MutableEnvironment env = makeEnv(0.2, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, env, true, false, true, 1.0f);
        double prevX = st.getCloudOffsetXDouble(), prevZ = st.getCloudOffsetZDouble();

        for (int i = 0; i < 60; i++) {
            double wave = (i < 30) ? i / 30.0 : (60 - i) / 30.0; // ramp up to storm & back down
            env.overcast = wave;
            env.stormIntensity = wave;
            st.update(0.05, PRIMARY_SEED, 6000.0 + i, -1.0f, env, true, false, false, 1.0f);
            double x = st.getCloudOffsetXDouble(), z = st.getCloudOffsetZDouble();
            assert x > prevX && z > prevZ : "Cloud offset moved backward or stalled at frame " + i;
            assert (x - prevX) < 0.05 : "Cloud offset teleported at frame " + i + ": dx=" + (x - prevX);
            prevX = x; prevZ = z;
        }
        System.out.println("PASSED");
    }

    private static void testDeterministicCloudOffsetAndSeamlessHandoff() {
        System.out.print("[E5-2A-05] Deterministic cloud offset & separated runtime/capture handoff... ");
        AtmosphereState a = new AtmosphereState();
        AtmosphereState b = new AtmosphereState();
        MutableEnvironment env = makeEnv(0.8, 0.7, 0.4, 0.3, 1.8, 1.8, 0.0);

        // Advance b in runtime mode first so we verify capture never overwrites it
        for (int i = 0; i < 20; i++) {
            b.update(0.050, PRIMARY_SEED, 6000.0 + i, -1.0f, env, true, false, false, 1.0f);
        }
        double savedRuntimeX = b.getRuntimeCloudOffsetXDouble();
        double savedRuntimeZ = b.getRuntimeCloudOffsetZDouble();
        assert savedRuntimeX > 0.0 && savedRuntimeZ > 0.0 : "Runtime accumulator should have advanced";

        // Simulate 1 frame at 100ms vs 10 frames at 10ms — MUST produce identical capture offset!
        a.update(0.100, PRIMARY_SEED, 12000.0, 0.0f, env, true, false, false, 1.0f);
        for (int i = 0; i < 10; i++) {
            b.update(0.010, PRIMARY_SEED, 12000.0, 0.0f, env, true, false, false, 1.0f);
        }
        assert a.isCaptureModeActive() && b.isCaptureModeActive();
        assert a.getCloudOffsetXDouble() == b.getCloudOffsetXDouble();
        assert a.getCloudOffsetZDouble() == b.getCloudOffsetZDouble();
        assert a.getCaptureCloudOffsetXDouble() == b.getCaptureCloudOffsetXDouble();
        assert a.getCaptureCloudOffsetZDouble() == b.getCaptureCloudOffsetZDouble();
        // Runtime accumulator MUST remain completely untouched by deterministic capture
        assert b.getRuntimeCloudOffsetXDouble() == savedRuntimeX
            && b.getRuntimeCloudOffsetZDouble() == savedRuntimeZ
            : "Deterministic capture mutated runtime cloud accumulator";

        // Different worldTimeTicks produces deterministic forward capture offset
        b.update(0.016, PRIMARY_SEED, 36000.0, 0.0f, env, true, false, false, 1.0f);
        assert b.getCaptureCloudOffsetXDouble() > a.getCaptureCloudOffsetXDouble();
        assert b.getRuntimeCloudOffsetXDouble() == savedRuntimeX
            && b.getRuntimeCloudOffsetZDouble() == savedRuntimeZ;

        // Capture -> runtime: resumes from exact pre-capture runtime offset with small forward step
        b.update(0.016, PRIMARY_SEED, 36001.0, -1.0f, env, true, false, false, 1.0f);
        assert !b.isCaptureModeActive();
        double dx = b.getCloudOffsetXDouble() - savedRuntimeX;
        double dz = b.getCloudOffsetZDouble() - savedRuntimeZ;
        assert dx > 0.0 && dx < 0.002 && dz > 0.0 && dz < 0.002
            : "Runtime accumulator did not resume cleanly after capture: dx=" + dx + " dz=" + dz;
        System.out.println("PASSED");
    }

    private static void testDeterministicSeedAndAccumulatorIsolation() {
        System.out.print("[E5-2A-05b] Seed diversity, repeated captures & runtime history independence... ");
        MutableEnvironment env = makeEnv(0.5, 0.4, 0.2, 0.1, 1.3, 1.3, 0.0);

        // Two instances with very different runtime histories
        AtmosphereState histA = new AtmosphereState();
        AtmosphereState histB = new AtmosphereState();
        for (int i = 0; i < 5; i++) {
            histA.update(0.016, PRIMARY_SEED, 1000.0 + i, -1.0f, env, true, false, false, 1.0f);
        }
        for (int i = 0; i < 500; i++) {
            histB.update(0.100, PRIMARY_SEED, 1000.0 + i, -1.0f, env, true, false, false, 1.0f);
        }
        double preA_X = histA.getRuntimeCloudOffsetXDouble();
        double preA_Z = histA.getRuntimeCloudOffsetZDouble();
        double preB_X = histB.getRuntimeCloudOffsetXDouble();
        double preB_Z = histB.getRuntimeCloudOffsetZDouble();
        assert preB_X > preA_X && preB_Z > preA_Z : "Runtime histories should differ";

        // Identical capture inputs after different runtime histories -> bit-identical capture output
        histA.update(0.016, 424242L, 18000.0, 2.5f, env, true, false, false, 1.0f);
        histB.update(0.200, 424242L, 18000.0, 2.5f, env, true, false, false, 1.0f);
        assert histA.getCloudOffsetXDouble() == histB.getCloudOffsetXDouble()
            && histA.getCloudOffsetZDouble() == histB.getCloudOffsetZDouble()
            : "Deterministic capture depended on prior runtime accumulator";

        // Repeated identical capture inputs remain bit-identical
        double capX1 = histA.getCaptureCloudOffsetXDouble();
        double capZ1 = histA.getCaptureCloudOffsetZDouble();
        histA.update(0.033, 424242L, 18000.0, 2.5f, env, true, false, false, 1.0f);
        assert histA.getCaptureCloudOffsetXDouble() == capX1
            && histA.getCaptureCloudOffsetZDouble() == capZ1
            : "Repeated identical capture changed output";

        // Different world seeds produce different deterministic offsets
        AtmosphereState otherSeed = new AtmosphereState();
        otherSeed.update(0.016, 987654321L, 18000.0, 2.5f, env, true, false, false, 1.0f);
        assert otherSeed.getCaptureCloudOffsetXDouble() != capX1
            || otherSeed.getCaptureCloudOffsetZDouble() != capZ1
            : "Different world seeds produced identical deterministic cloud offsets";

        // Both original runtime accumulators remained untouched throughout captures
        assert histA.getRuntimeCloudOffsetXDouble() == preA_X
            && histA.getRuntimeCloudOffsetZDouble() == preA_Z;
        assert histB.getRuntimeCloudOffsetXDouble() == preB_X
            && histB.getRuntimeCloudOffsetZDouble() == preB_Z;
        System.out.println("PASSED");
    }

    private static void testWorldSessionFailedLoadCleanup() {
        System.out.print("[E5-2A-09] WorldSession failed-load cleanup & prior-session safety... ");
        Path tempRoot = null;
        try {
            tempRoot = Files.createTempDirectory("mcj_e52a_fail_cleanup_");
            File savesDir = tempRoot.toFile();
            GameSettings settings = new GameSettings();
            settings.renderDistance = 2;

            // Case A: Fresh session fails late in enterWorld (after ChunkManager/weatherModel/environmentSampler creation)
            // Note: do not call fresh.init() in headless mode (item/particle renderers require an OpenGL context).
            WorldSession fresh = new WorldSession();
            boolean threwFresh = false;
            try {
                fresh.enterWorld(savesDir, PRIMARY_SEED, "FailFresh", "Plains", null,
                    new Player(), null, null, settings, null);
            } catch (NullPointerException expected) {
                threwFresh = true;
            }
            assert threwFresh : "Expected NullPointerException when camera is null during enterWorld";
            assert !fresh.isInWorld() : "Failed enterWorld must not mark session inWorld";
            assert fresh.getChunkManager() == null : "Partial ChunkManager must not remain attached";
            assert fresh.getWeatherModel() == null : "Partial RegionalWeatherModel must not remain attached";
            assert fresh.getEnvironmentSampler() == null : "Partial EnvironmentSampler must not remain attached";

            // Case B: Previously valid session's chunk/weather/sampler references remain intact if a subsequent call fails
            WorldSession valid = new WorldSession();
            Player p = new Player();
            Camera cam = new Camera();
            valid.enterWorld(savesDir, PRIMARY_SEED, "ValidWorld", "Plains", null,
                p, cam, null, settings, null);
            ChunkManager origCm = valid.getChunkManager();
            RegionalWeatherModel origWm = valid.getWeatherModel();
            EnvironmentSampler origEs = valid.getEnvironmentSampler();
            assert valid.isInWorld() && origCm != null && origWm != null && origEs != null;

            boolean threwSecond = false;
            try {
                valid.enterWorld(savesDir, 99999L, "FailSecond", "Plains", null,
                    new Player(), null, null, settings, null);
            } catch (NullPointerException expected) {
                threwSecond = true;
            }
            assert threwSecond : "Expected second enterWorld failure when camera is null";
            assert valid.getChunkManager() == origCm : "Failed enterWorld replaced previous ChunkManager";
            assert valid.getWeatherModel() == origWm : "Failed enterWorld replaced previous RegionalWeatherModel";
            assert valid.getEnvironmentSampler() == origEs : "Failed enterWorld replaced previous EnvironmentSampler";

            WorldSession.WorldShutdownReport report = valid.saveAndQuit(p, 6000.0);
            assert report != null && report.clean() : "Normal saveAndQuit must remain clean after rollback";
            assert !valid.isInWorld() && valid.getChunkManager() == null
                && valid.getWeatherModel() == null && valid.getEnvironmentSampler() == null;
            System.out.println("PASSED");
        } catch (Exception e) {
            throw new RuntimeException("WorldSession failed-load cleanup test failed", e);
        } finally {
            if (tempRoot != null) {
                try (Stream<Path> walk = Files.walk(tempRoot)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
                } catch (Exception ignored) {}
            }
        }
    }

    private static void testOutdoorWindAndClampBounds() {
        System.out.print("[E5-2A-06] Outdoor wind shelter isolation & max clamp... ");
        AtmosphereState st = new AtmosphereState();
        // Player under a cave roof: local wind is tiny (0.15), outdoor wind is strong (1.9)
        MutableEnvironment sheltered = makeEnv(0.9, 0.9, 0.8, 0.4, 1.9, 0.15, 0.0);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, sheltered, true, false, true, 1.0f);
        assert Math.abs(st.getEffectiveWindStrength() - 1.9f) < 1e-4f
            : "Foliage/shadow wind must follow outdoorWindStrength, got " + st.getEffectiveWindStrength();

        MutableEnvironment extreme = makeEnv(1.0, 1.0, 1.0, 1.0, 10.0, 10.0, 0.0);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, extreme, true, false, true, 1.0f);
        assert st.getEffectiveWindStrength() == AtmosphereState.MAX_EFFECTIVE_WIND;
        System.out.println("PASSED");
    }

    private static void testStormReadabilityBounds() {
        System.out.print("[E5-2A-07] Storm readability & cave-safe lightning fill... ");
        AtmosphereState st = new AtmosphereState();
        MutableEnvironment storm = makeEnv(1.0, 1.0, 1.0, 1.0, 2.2, 2.2, 0.9);
        st.update(0.016, PRIMARY_SEED, 6000.0, -1.0f, storm, true, false, true, 1.0f);

        assert st.getDirectLightScale() >= 0.27f && st.getDirectLightScale() <= 0.30f;
        assert st.getGroundAmbientScale() >= 0.67f && st.getGroundAmbientScale() <= 0.70f;
        assert st.getShadowWeatherScale() >= 0.14f && st.getShadowWeatherScale() <= 0.16f;
        assert st.getWeatherFogScale() >= 1.64f && st.getWeatherFogScale() <= 1.66f;

        Vector3f base = new Vector3f(0.25f, 0.30f, 0.37f);
        Vector3f outD = new Vector3f(), outCaveS = new Vector3f(), outOpenS = new Vector3f(), outG = new Vector3f();
        st.applyLighting(base, base, base, 0.0f, outD, outCaveS, outG);
        st.applyLighting(base, base, base, 1.0f, outD, outOpenS, outG);
        assert outOpenS.z > outCaveS.z : "Lightning must brighten open sky ambient more than deep caves";
        System.out.println("PASSED");
    }

    private static void testCombinedFrameCpuMicrobenchmark() {
        System.out.print("[E5-2A-08] Combined frame CPU benchmark (EnvironmentSampler + AtmosphereState)... ");
        TerrainGenerator tg = new TerrainGenerator(PRIMARY_SEED,
            new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 5)));
        EnvironmentSampler sampler = new EnvironmentSampler(new RegionalWeatherModel(PRIMARY_SEED), tg);
        AtmosphereState state = new AtmosphereState();
        MutableEnvironment env = new MutableEnvironment();

        // Warmup
        for (int i = 0; i < 10_000; i++) {
            sampler.sample(6000.0 + i, 1250 + (i & 31), 72, 1250 + ((i >>> 5) & 31), null, WeatherEvalContext.NATURAL, env);
            state.update(0.016, PRIMARY_SEED, 6000.0 + i, -1.0f, env, true, false, false, 1.0f);
        }

        int batches = 40, perBatch = 500;
        double[] ns = new double[batches];
        float sink = 0;
        for (int b = 0; b < batches; b++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < perBatch; i++) {
                sampler.sample(6000.0 + i, 1250 + (i & 31), 72, 1250 + ((i >>> 5) & 31), null, WeatherEvalContext.NATURAL, env);
                state.update(0.016, PRIMARY_SEED, 6000.0 + i, -1.0f, env, true, false, false, 1.0f);
                sink += state.getDirectLightScale() + state.getCloudOffsetX();
            }
            ns[b] = (System.nanoTime() - t0) / (double) perBatch;
        }
        if (sink == Float.NEGATIVE_INFINITY) System.out.print("");
        Arrays.sort(ns);
        double med = ns[batches / 2], p95 = ns[(int) (batches * 0.95)], p99 = ns[batches - 1];
        assert med < 20_000.0 : "Combined CPU median exceeded 20 us budget: " + med + " ns";
        System.out.printf("PASSED (med=%.0f ns, p95=%.0f ns, p99=%.0f ns)%n", med, p95, p99);
    }
}
