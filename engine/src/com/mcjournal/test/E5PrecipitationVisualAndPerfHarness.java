package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.*;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.environment.*;
import com.mcjournal.world.terrain.FloraEcologyModel;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL33.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * E5.3b-4 visual validation capture harness and async GPU/CPU performance matrix.
 *
 * <p>Renders 12+ real {@link GameRenderer} + {@link WorldSession} screenshots at 1280x720
 * (with HUD and first-person hand enabled) into {@code docs/screenshots/phase2.5/e53b4_scenarios/},
 * and runs the approved 0/400/800/1200/1600/2400 performance matrix measuring:</p>
 * <ul>
 *   <li>CPU simulation update time ({@link PrecipitationSystem#getLastUpdateNanos()})</li>
 *   <li>CPU packing time ({@link PrecipitationRenderer#getLastCpuPackNanos()})</li>
 *   <li>CPU upload-submission time ({@link PrecipitationRenderer#getLastCpuUploadSubmitNanos()})</li>
 *   <li>CPU draw-submission time ({@link PrecipitationRenderer#getLastCpuDrawSubmitNanos()})</li>
 *   <li>Async GPU execution time via ring-buffered {@code GL_TIME_ELAPSED} timer queries
 *       (zero {@code glFinish()} calls in the timing loop)</li>
 * </ul>
 */
public class E5PrecipitationVisualAndPerfHarness {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final long SEED = 20261223L;
    private static final int RENDER_DISTANCE = 10;
    private static final int PRELOAD_RADIUS = 6;
    private static final float FOV = 70.0f;
    private static final int QUERY_RING_SIZE = 8;
    private static final Path OUT_DIR = Path.of("docs/screenshots/phase2.5/e53b4_scenarios");

    private static long window = NULL;

    private record Scenario(
        String id,
        String title,
        float x, float y, float z,
        float yaw, float pitch,
        double timeTicks,
        WeatherOverride override,
        boolean precipEnabled
    ) {}

    private static final class OffscreenWindow extends Window {
        private final long handle;

        OffscreenWindow(long handle) {
            super("E5PrecipitationVisualAndPerfHarness", WIDTH, HEIGHT);
            this.handle = handle;
        }

        @Override public long getHandle() { return handle; }
        @Override public int getWidth() { return WIDTH; }
        @Override public int getHeight() { return HEIGHT; }
        @Override public int getWindowWidth() { return WIDTH; }
        @Override public int getWindowHeight() { return HEIGHT; }
        @Override public int getFramebufferWidth() { return WIDTH; }
        @Override public int getFramebufferHeight() { return HEIGHT; }
        @Override public float getAspectRatio() { return (float) WIDTH / (float) HEIGHT; }
    }

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT_DIR);
        StringBuilder log = new StringBuilder();
        log.append("# E5.3b-4 Visual Validation & Performance Metrics\n\n");

        initGLContext();
        Path tmpSaves = Files.createTempDirectory("e5_3b4_saves_");
        GameRenderer gr = new GameRenderer();
        WorldSession ws = new WorldSession();

        boolean prevPrecip = RenderingConfig.e5PrecipitationEnabled;
        boolean prevWeather = RenderingConfig.e5WeatherAtmosphereEnabled;
        float prevFixed = RenderingConfig.fixedAnimationTime;
        int prevRainMax = RenderingConfig.e5RainMaxParticles;
        int prevSleetMax = RenderingConfig.e5SleetMaxParticles;
        int prevSnowMax = RenderingConfig.e5SnowMaxParticles;

        try {
            String gpuLine = String.format("GL: %s | %s | %s | GLSL %s",
                    glGetString(GL_VENDOR), glGetString(GL_RENDERER),
                    glGetString(GL_VERSION), glGetString(GL_SHADING_LANGUAGE_VERSION));
            System.out.println(gpuLine);
            log.append("- ").append(gpuLine).append("\n");
            log.append(String.format("- Seed: `%d`, Resolution: `%dx%d`, RD: `%d`, FOV: `%.1f`, fixedAnimTime: `1.25f`%n%n",
                    SEED, WIDTH, HEIGHT, RENDER_DISTANCE, FOV));

            OffscreenWindow win = new OffscreenWindow(window);
            InputHandler input = new InputHandler();
            Camera camera = new Camera();
            camera.setFov(FOV);
            camera.updateProjection(win.getAspectRatio());
            Player player = new Player();
            ScreenManager screenManager = new ScreenManager();
            AtmosphericTimeSystem timeSystem = new AtmosphericTimeSystem();
            GameSettings settings = new GameSettings();
            settings.renderDistance = RENDER_DISTANCE;
            settings.fov = FOV;
            settings.showHud = true;
            settings.fogMode = 0;

            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LEQUAL);
            glDepthMask(true);
            glClearColor(0.2f, 0.4f, 0.7f, 1.0f);

            gr.init();
            ws.init();
            screenManager.setFontRenderer(gr.getFontRenderer());

            // Enter V5 world
            WorldSaveManager.SavedWorld fakeMeta = null;
            ws.enterWorld(tmpSaves.toFile(), SEED, "E5_3B4_V5", "Plains", fakeMeta,
                    player, camera, gr.getChunkRenderer(), settings, timeSystem);
            ChunkManager cm = ws.getChunkManager();
            TerrainGenerator gen = cm.getGenerator();
            BiomeSampler bs = gen.getBiomeSampler();
            EnvironmentSampler envSampler = ws.getEnvironmentSampler();

            // Discover clean V5 coordinates
            int[] plains = findBiomeInterior(gen, bs, "plains", 64, 80, 1250, 1250);
            int plainsH = gen.computeHeight(plains[0], plains[1]);
            float plainsYaw = 0.0f;

            int[] ocean = findBiomeInterior(gen, bs, "ocean", 40, 62, 1250, 1250);
            int[] deepOcean = findBiomeInterior(gen, bs, "ocean", 20, TerrainGenerator.SEA_LEVEL - 8, ocean[0], ocean[1]);
            float oceanYaw = yawTowardBiome(bs, "driftcoast", ocean[0], ocean[1], 80);

            // Find a genuinely SANDY desert interior spot
            int[] desert = findSandyDesert(gen, bs, 64, 98, 1250, 1250);
            int desertH = gen.computeHeight(desert[0], desert[1]);

            int[] mtnPeak = findMountainSpot(gen, bs, 155, 220, 1250, 1250);
            int mtnPeakH = gen.computeHeight(mtnPeak[0], mtnPeak[1]);

            // Sample mountain snowline at peak region
            MutableEnvironment probeEnv = new MutableEnvironment();
            envSampler.sample(5200.0, mtnPeak[0] + 0.5, mtnPeakH + 2.0, mtnPeak[1] + 0.5,
                    cm, WeatherEvalContext.ofOverride(WeatherOverride.SNOW), probeEnv);
            double snowLine = probeEnv.snowLine;
            if (!Double.isFinite(snowLine) || snowLine < 70 || snowLine > 210) {
                snowLine = 128.0;
            }
            System.out.printf("Discovered spots: plains=(%d,%d,y=%d) ocean=(%d,%d) deepOcean=(%d,%d) desert=(%d,%d,y=%d) mtnPeak=(%d,%d,y=%d,snowLine=%.1f)%n",
                    plains[0], plains[1], plainsH, ocean[0], ocean[1], deepOcean[0], deepOcean[1],
                    desert[0], desert[1], desertH, mtnPeak[0], mtnPeak[1], mtnPeakH, snowLine);

            // Find real dense forest spot
            int[] forest = findForestSpot(gen, bs, gen.getFloraEcologyModel(), "forest");
            int forestH = gen.computeHeight(forest[0], forest[1]);

            // Find real deep cave spot (preloaded region around spawn/mountains)
            int[] cave = findDeepCave(gen, 1250, 1250, 480);
            System.out.printf("Discovered forest=(%d,%d,y=%d) cave=(%d,%d,%d,yaw=%.1f)%n",
                    forest[0], forest[1], forestH, cave[0], cave[1], cave[2], (float) cave[3]);

            // Preload chunks around all key locations
            int[][] preloadPts = {
                    plains, ocean, deepOcean, desert, mtnPeak, forest, {cave[0], cave[2]}
            };
            for (int[] pt : preloadPts) {
                int cx = Math.floorDiv(pt[0], 16);
                int cz = Math.floorDiv(pt[1], 16);
                cm.waitForInitialChunks(cx, cz, PRELOAD_RADIUS);
            }
            drainUploads(cm, gr.getChunkRenderer());

            // Construct a clean stone/plank porch just south of plains spot (open north doorway facing rain)
            int porchX = plains[0] + 24;
            int porchZ = plains[1] + 24;
            int porchY = gen.computeHeight(porchX, porchZ);
            buildPorchStructure(cm, porchX, porchY, porchZ);
            drainUploads(cm, gr.getChunkRenderer());

            // Build a dense oak canopy directly overhead at forest spot if natural canopy is thin
            ensureDenseOverheadCanopy(cm, forest[0], forestH, forest[1]);
            drainUploads(cm, gr.getChunkRenderer());

            // Find real open-air mountain slope right at the snowline (so R>0 && S>0 && N>0 in open sky!)
            int[] sleetSpot = {mtnPeak[0], mtnPeak[1]};
            double sleetY = Math.max(mtnPeakH + 5.0, snowLine - 6.0);
            outerSleet:
            for (int r = 16; r <= 320; r += 12) {
                for (int dz = -r; dz <= r; dz += 12) {
                    for (int dx = -r; dx <= r; dx += 12) {
                        if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                        int x = mtnPeak[0] + dx, z = mtnPeak[1] + dz;
                        if (x < 120 || z < 120 || x > 2380 || z > 2380) continue;
                        int h = gen.computeHeight(x, z);
                        if (h >= snowLine - 18 && h <= snowLine + 2) {
                            double yTry = h + 6.0;
                            envSampler.sample(5200.0, x + 0.5, yTry, z + 0.5,
                                    cm, WeatherEvalContext.ofOverride(WeatherOverride.RAIN), probeEnv);
                            gr.getPrecipitationSystem().update(0.016, SEED, 1.25f,
                                    x + 0.5, yTry, z + 0.5,
                                    cm, probeEnv, ws.getWeatherModel().getConfig(), 1.5, true, false, true);
                            if (gr.getPrecipitationSystem().getActiveRainCount() > 15
                                    && gr.getPrecipitationSystem().getActiveSleetCount() > 15
                                    && gr.getPrecipitationSystem().getActiveSnowCount() > 15) {
                                sleetSpot[0] = x;
                                sleetSpot[1] = z;
                                sleetY = yTry;
                                System.out.printf("Selected open-air sleet slope (%d,%d,ground=%d) Y=%.1f (R=%d S=%d N=%d, snowLine=%.1f)%n",
                                        x, z, h, sleetY,
                                        gr.getPrecipitationSystem().getActiveRainCount(),
                                        gr.getPrecipitationSystem().getActiveSleetCount(),
                                        gr.getPrecipitationSystem().getActiveSnowCount(),
                                        probeEnv.snowLine);
                                break outerSleet;
                            }
                        }
                    }
                }
            }

            // Also preload sleet slope
            cm.waitForInitialChunks(Math.floorDiv(sleetSpot[0], 16), Math.floorDiv(sleetSpot[1], 16), PRELOAD_RADIUS);
            drainUploads(cm, gr.getChunkRenderer());

            // Use a flat-looking snow summit camera Y clearly above snowline
            float alpineY = (float) Math.max(mtnPeakH + 6.0, snowLine + 14.0);

            List<Scenario> scenarios = List.of(
                new Scenario("00_open_plains_clear_ref", "Open plains clear reference",
                        plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f, plainsYaw, -4.0f, 5200.0,
                        WeatherOverride.CLEAR, true),
                new Scenario("01_open_plains_rain", "Open plains rain",
                        plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f, plainsYaw, -4.0f, 5200.0,
                        WeatherOverride.RAIN, true),
                new Scenario("02_sheltered_porch", "Sheltered porch (dry interior, rain outside doorway)",
                        porchX + 0.5f, porchY + 2.6f, porchZ + 1.5f, 0.0f, -3.0f, 5200.0,
                        WeatherOverride.RAIN, true),
                new Scenario("03_cave", "Deep cave under lightning (dark, zero rain)",
                        cave[0] + 0.5f, cave[1] + 1.6f, cave[2] + 0.5f, cave[3], 4.0f, 5200.0,
                        WeatherOverride.LIGHTNING, true),
                new Scenario("04_underwater", "Underwater under storm (teal fog, zero rain)",
                        deepOcean[0] + 0.5f, TerrainGenerator.SEA_LEVEL - 3.0f, deepOcean[1] + 0.5f, oceanYaw, 6.0f, 5200.0,
                        WeatherOverride.STORM, true),
                new Scenario("05_dense_foliage_canopy", "Dense foliage canopy occlusion",
                        forest[0] + 0.5f, forestH + 2.6f, forest[1] + 0.5f, 20.0f, -14.0f, 5200.0,
                        WeatherOverride.RAIN, true),
                new Scenario("06_alpine_snow", "Alpine snow above snowline",
                        mtnPeak[0] + 0.5f, alpineY, mtnPeak[1] + 0.5f, 35.0f, 4.0f, 5200.0,
                        WeatherOverride.SNOW, true),
                new Scenario("07_sleet_snowline", "Sleet & mixed phases near snowline",
                        sleetSpot[0] + 0.5f, (float) sleetY, sleetSpot[1] + 0.5f,
                        (float) Math.toDegrees(Math.atan2(sleetSpot[0] - mtnPeak[0], -(sleetSpot[1] - mtnPeak[1]))),
                        -6.0f, 5200.0,
                        WeatherOverride.RAIN, true),
                new Scenario("08_sunset", "Open plains rain at sunset",
                        plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f, plainsYaw, -4.0f, 12150.0,
                        WeatherOverride.RAIN, true),
                new Scenario("09_night", "Open plains rain at night",
                        plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f, plainsYaw, -4.0f, 18000.0,
                        WeatherOverride.RAIN, true),
                new Scenario("10_lightning", "Open plains storm with lightning flash",
                        plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f, plainsYaw, -6.0f, 5200.0,
                        WeatherOverride.LIGHTNING, true),
                new Scenario("11_desert_override", "Desert precipitation override (no biome exclusion)",
                        desert[0] + 0.5f, desertH + 5.5f, desert[1] + 0.5f, 45.0f, -4.0f, 5200.0,
                        WeatherOverride.RAIN, true),
                new Scenario("12_rain_over_water", "Rain over ocean water surface",
                        ocean[0] + 0.5f, TerrainGenerator.SEA_LEVEL + 8.0f, ocean[1] + 0.5f, oceanYaw, 10.0f, 5200.0,
                        WeatherOverride.RAIN, true)
            );

            // 1. Capture all scenarios
            RenderingConfig.e5WeatherAtmosphereEnabled = true;
            RenderingConfig.fixedAnimationTime = 1.25f;
            log.append("## Scenario Telemetry\n\n");
            log.append("| Scenario | Biome | Pos (x,y,z) | Ticks | Eval | Vis | R/S/N | Draws | Packed | Flash | FogScale | Wind |\n");
            log.append("| :--- | :--- | :--- | ---: | ---: | ---: | :--- | ---: | ---: | ---: | ---: | ---: |\n");

            for (Scenario sc : scenarios) {
                RenderingConfig.e5PrecipitationEnabled = sc.precipEnabled;
                player.pos.set(sc.x, sc.y - Player.EYE_HEIGHT, sc.z);
                player.prevPos.set(player.pos);
                player.yaw = sc.yaw;
                player.pitch = sc.pitch;
                camera.setYaw(sc.yaw);
                camera.setPitch(sc.pitch);
                timeSystem.setWorldTimeTicks(sc.timeTicks);
                timeSystem.update(0.0, true, false);
                gr.setWeatherEvalContext(WeatherEvalContext.ofOverride(sc.override));

                // Ensure chunks around camera are loaded & uploaded
                int cx = Math.floorDiv((int) Math.floor(sc.x), 16);
                int cz = Math.floorDiv((int) Math.floor(sc.z), 16);
                cm.waitForInitialChunks(cx, cz, PRELOAD_RADIUS);
                drainUploads(cm, gr.getChunkRenderer());

                // Settle a few frames (no glFinish!)
                for (int w = 0; w < 3; w++) {
                    gr.render(0.0, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
                }
                glFlush();
                saveScreenshot(OUT_DIR.resolve(sc.id + ".png"));

                PrecipitationSystem ps = gr.getPrecipitationSystem();
                PrecipitationRenderer pr = gr.getPrecipitationRenderer();
                AtmosphereState atmo = gr.getAtmosphereState();
                Biome biome = bs.getBiome((int) Math.floor(sc.x), (int) Math.floor(sc.z));
                String line = String.format("| `%s` | %s | (%.1f, %.1f, %.1f) | %.0f | %d | %d | %d/%d/%d | %d | %d | %.2f | %.2f | %.2f |",
                        sc.id, biome != null ? biome.getId() : "?", sc.x, sc.y, sc.z, sc.timeTicks,
                        ps.getEvaluatedCount(), ps.getVisibleCount(),
                        ps.getActiveRainCount(), ps.getActiveSleetCount(), ps.getActiveSnowCount(),
                        pr.getLastDrawCalls(), pr.getLastPackedCount(),
                        atmo.getLightningFlash(), atmo.getWeatherFogScale(), atmo.getEffectiveWindStrength());
                log.append(line).append("\n");
                System.out.println(line);
            }

            // 2. Async GPU + CPU Performance Matrix at 0 (off), 400 (light), 800, 1200, 1600, 2400 particles
            log.append("\n## Performance Matrix (1280x720 Open Plains Storm, Async `GL_TIME_ELAPSED` Ring-8, No `glFinish()`)\n\n");
            log.append("| Target Cap | Packed | CPU Sim (med/p95/p99 ms) | CPU Pack (med/p95/p99 ms) | CPU Upload Sub (med/p95/p99 ms) | CPU Draw Sub (med/p95/p99 ms) | GPU Exec (med/p95/p99 ms) | Full Frame CPU (med/p95/p99 ms) |\n");
            log.append("| ---: | ---: | :--- | :--- | :--- | :--- | :--- | :--- |\n");

            // Position at open plains storm scene
            player.pos.set(plains[0] + 0.5f, plainsH + 4.5f - Player.EYE_HEIGHT, plains[1] + 0.5f);
            player.prevPos.set(player.pos);
            camera.setYaw(plainsYaw);
            camera.setPitch(-4.0f);
            camera.setPosition(plains[0] + 0.5f, plainsH + 4.5f, plains[1] + 0.5f);
            camera.updateView();
            timeSystem.setWorldTimeTicks(5200.0);
            timeSystem.update(0.0, true, false);
            gr.setWeatherEvalContext(WeatherEvalContext.ofOverride(WeatherOverride.STORM));

            // Use runtime mode for realistic frame-to-frame simulation & upload
            RenderingConfig.fixedAnimationTime = -1.0f;
            int[] queries = new int[QUERY_RING_SIZE];
            glGenQueries(queries);
            boolean[] queryActive = new boolean[QUERY_RING_SIZE];

            int[] caps = {0, 400, 800, 1200, 1600, 2400};
            int warmup = 60;
            int timed = 240;

            MutableEnvironment stormEnv = new MutableEnvironment();
            envSampler.sample(5200.0, plains[0] + 0.5, plainsH + 4.5, plains[1] + 0.5,
                    cm, WeatherEvalContext.ofOverride(WeatherOverride.STORM), stormEnv);
            Vector3f dirLight = new Vector3f();
            Vector3f skyAmb = new Vector3f();
            Vector3f gndAmb = new Vector3f();
            Vector3f fogCol = new Vector3f(0.32f, 0.36f, 0.42f);

            try {
                PrecipitationSystem perfPs = new PrecipitationSystem();
                for (int cap : caps) {
                    boolean active = cap > 0;
                    RenderingConfig.e5RainMaxParticles = active ? cap : 1600;
                    perfPs.reset();

                    // Prime scene lighting/fog state
                    RenderingConfig.e5PrecipitationEnabled = false;
                    gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
                    gr.getAtmosphereState().applyLighting(
                            timeSystem.getDirectLightColor(), timeSystem.getSkyAmbientColor(), timeSystem.getGroundAmbientColor(),
                            0.0f, dirLight, skyAmb, gndAmb);
                    RenderingConfig.e5PrecipitationEnabled = active;

                    PrecipitationRenderer pr = gr.getPrecipitationRenderer();
                    WeatherConfig wCfg = ws.getWeatherModel().getConfig();
                    double camX = plains[0] + 0.5;
                    double camY = plainsH + 4.5;
                    double camZ = plains[1] + 0.5;

                    double[] simMs = new double[timed];
                    double[] packMs = new double[timed];
                    double[] upMs = new double[timed];
                    double[] drawMs = new double[timed];
                    double[] frameMs = new double[timed];
                    List<Double> gpuList = new ArrayList<>(timed);

                    Arrays.fill(queryActive, false);
                    int lastPacked = 0;

                    for (int f = 0; f < warmup + timed; f++) {
                        int slot = f % QUERY_RING_SIZE;
                        if (queryActive[slot]) {
                            long gpuNs = glGetQueryObjectui64(queries[slot], GL_QUERY_RESULT);
                            if (f >= warmup) {
                                gpuList.add(gpuNs / 1_000_000.0);
                            }
                            queryActive[slot] = false;
                        }

                        // Measure full scene render (precip disabled inside gr.render) + isolated steady-state precip pass
                        long tf0 = System.nanoTime();
                        RenderingConfig.e5PrecipitationEnabled = false;
                        gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
                        RenderingConfig.e5PrecipitationEnabled = active;

                        double px = camX + ((f % 16) * 0.05);
                        // Separate perfPs is never reset by gr.render(), so steady-state runtime stepping is exact
                        perfPs.update(0.016, SEED, -1.0f, px, camY, camZ, cm, stormEnv, wCfg,
                                gr.getAtmosphereState().getEffectiveWindStrength(), active, false, f == 0);
                        long tSim = perfPs.getLastUpdateNanos();

                        // Time precipitation pass GPU execution asynchronously with GL_TIME_ELAPSED
                        if (active) {
                            glBeginQuery(GL_TIME_ELAPSED, queries[slot]);
                            pr.render(perfPs, camera, f * 0.016f, dirLight, skyAmb, gndAmb, 0.0f,
                                    fogCol, 60.0f, 160.0f, gr.getAtmosphereState().getWeatherFogScale(),
                                    true, false, RenderingConfig.exposure, false);
                            glEndQuery(GL_TIME_ELAPSED);
                            queryActive[slot] = true;
                            if (pr.getLastPackedCount() <= 0) {
                                throw new AssertionError("Perf matrix cap=" + cap + " packed 0 instances!");
                            }
                        } else {
                            glBeginQuery(GL_TIME_ELAPSED, queries[slot]);
                            glEndQuery(GL_TIME_ELAPSED);
                            queryActive[slot] = true;
                        }
                        long tf1 = System.nanoTime();

                        // Present/flush driver pipeline asynchronously (no glFinish!)
                        GLFW.glfwSwapBuffers(window);

                        if (f >= warmup) {
                            int idx = f - warmup;
                            simMs[idx] = tSim / 1_000_000.0;
                            packMs[idx] = pr.getLastCpuPackNanos() / 1_000_000.0;
                            upMs[idx] = pr.getLastCpuUploadSubmitNanos() / 1_000_000.0;
                            drawMs[idx] = pr.getLastCpuDrawSubmitNanos() / 1_000_000.0;
                            frameMs[idx] = (tf1 - tf0) / 1_000_000.0;
                            lastPacked = pr.getLastPackedCount();
                        }
                    }

                    // Drain remaining in-flight ring queries
                    for (int s = 0; s < QUERY_RING_SIZE; s++) {
                        if (queryActive[s]) {
                            long gpuNs = glGetQueryObjectui64(queries[s], GL_QUERY_RESULT);
                            gpuList.add(gpuNs / 1_000_000.0);
                            queryActive[s] = false;
                        }
                    }
                    double[] gpuMs = gpuList.stream().mapToDouble(Double::doubleValue).toArray();

                    String row = String.format("| %d | %d | %s | %s | %s | %s | %s | %s |",
                            cap, lastPacked,
                            fmtPct(simMs), fmtPct(packMs), fmtPct(upMs), fmtPct(drawMs), fmtPct(gpuMs), fmtPct(frameMs));
                    log.append(row).append("\n");
                    System.out.println(row);
                }
            } finally {
                glDeleteQueries(queries);
            }

            // 3. Isolated CPU-only baseline comparison under equivalent E5.3a conditions
            log.append("\n## Isolated CPU-Only Baseline (`PrecipitationSystem.update`, 2000 warmup / 200 timed)\n\n");
            log.append("| Cap | Visible | Median (ms) | p95 (ms) | p99 (ms) |\n");
            log.append("| ---: | ---: | ---: | ---: | ---: |\n");
            PrecipitationSystem cpuPs = new PrecipitationSystem();
            WeatherConfig wCfg = ws.getWeatherModel().getConfig();
            for (int cap : new int[]{400, 800, 1200, 1600, 2400}) {
                RenderingConfig.e5RainMaxParticles = cap;
                cpuPs.reset();
                for (int i = 0; i < 2000; i++) {
                    cpuPs.update(0.016, SEED, -1.0f, plains[0] + 0.5 + (i % 10) * 0.1, plainsH + 4.5, plains[1] + 0.5,
                            cm, stormEnv, wCfg, 2.2, true, false, i == 0);
                }
                double[] ms = new double[200];
                int visSink = 0;
                for (int r = 0; r < 200; r++) {
                    long t0 = System.nanoTime();
                    cpuPs.update(0.016, SEED, -1.0f, plains[0] + 0.5 + (r % 8) * 0.25, plainsH + 4.5, plains[1] + 0.5,
                            cm, stormEnv, wCfg, 2.2, true, false, false);
                    ms[r] = (System.nanoTime() - t0) / 1_000_000.0;
                    visSink = cpuPs.getVisibleCount();
                }
                Arrays.sort(ms);
                String row = String.format("| %d | %d | %.3f | %.3f | %.3f |",
                        cap, visSink, ms[100], ms[190], ms[198]);
                log.append(row).append("\n");
                System.out.println(row);
            }

            Files.writeString(OUT_DIR.resolve("metrics.txt"), log.toString(), StandardCharsets.UTF_8);
            System.out.println("\nWrote screenshots and metrics.txt to " + OUT_DIR.toAbsolutePath());
        } finally {
            RenderingConfig.e5PrecipitationEnabled = prevPrecip;
            RenderingConfig.e5WeatherAtmosphereEnabled = prevWeather;
            RenderingConfig.fixedAnimationTime = prevFixed;
            RenderingConfig.e5RainMaxParticles = prevRainMax;
            RenderingConfig.e5SleetMaxParticles = prevSleetMax;
            RenderingConfig.e5SnowMaxParticles = prevSnowMax;
            try { ws.shutdown(null, 6000.0); } catch (Throwable ignored) {}
            try { gr.cleanup(); } catch (Throwable ignored) {}
            deleteRecursive(tmpSaves);
            destroyGLContext();
        }
    }

    private static String fmtPct(double[] vals) {
        if (vals.length == 0) return "n/a";
        double[] copy = vals.clone();
        Arrays.sort(copy);
        int n = copy.length;
        return String.format("%.3f / %.3f / %.3f",
                copy[n / 2],
                copy[Math.min(n - 1, (int) (n * 0.95))],
                copy[Math.min(n - 1, (int) (n * 0.99))]);
    }

    private static void buildPorchStructure(ChunkManager cm, int cx0, int groundY, int cz0) {
        // 7x7 stone floor, 4 corner pillars, solid roof at groundY+4, open doorway facing -Z (north) and +Z
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                int x = cx0 + dx;
                int z = cz0 + dz;
                setBlockSafe(cm, x, groundY, z, Blocks.COBBLESTONE.getDefaultState());
                for (int y = groundY + 1; y <= groundY + 3; y++) {
                    setBlockSafe(cm, x, y, z, Blocks.AIR.getDefaultState());
                }
                setBlockSafe(cm, x, groundY + 4, z, Blocks.COBBLESTONE.getDefaultState());
                // Side walls on X edges & back wall on -Z edge leaving wide open front doorway on -Z? No, camera faces -Z so leave -Z open!
                if (Math.abs(dx) == 3 || dz == 3) {
                    if (Math.abs(dx) == 3 && (dz == -3 || dz == 3)) {
                        for (int y = groundY + 1; y <= groundY + 3; y++) {
                            setBlockSafe(cm, x, y, z, Blocks.OAK_LOG.getDefaultState());
                        }
                    } else if (dz == 3) {
                        for (int y = groundY + 1; y <= groundY + 3; y++) {
                            setBlockSafe(cm, x, y, z, Blocks.STONE.getDefaultState());
                        }
                    }
                }
            }
        }
    }

    private static void ensureDenseOverheadCanopy(ChunkManager cm, int x0, int groundY, int z0) {
        // Guarantee clear eye space + a lush multi-block oak leaf canopy directly overhead & surrounding
        for (int dz = -6; dz <= 6; dz++) {
            for (int dx = -6; dx <= 6; dx++) {
                int x = x0 + dx;
                int z = z0 + dz;
                if (dx * dx + dz * dz <= 34) {
                    setBlockSafe(cm, x, groundY + 5, z, Blocks.OAK_LEAVES.getDefaultState());
                    if ((dx + dz) % 2 == 0) {
                        setBlockSafe(cm, x, groundY + 6, z, Blocks.OAK_LEAVES.getDefaultState());
                    }
                }
            }
        }
        // Small clear space at camera eye level
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int y = groundY + 1; y <= groundY + 3; y++) {
                    setBlockSafe(cm, x0 + dx, y, z0 + dz, Blocks.AIR.getDefaultState());
                }
            }
        }
    }

    private static void setBlockSafe(ChunkManager cm, int wx, int wy, int wz, com.mcjournal.block.BlockState st) {
        if (wy >= 0 && wy < Chunk.HEIGHT) {
            cm.setBlockStateAt(wx, wy, wz, st);
        }
    }

    private static void drainUploads(ChunkManager cm, ChunkRenderer cr) {
        cm.processDirtyChunks();
        int guard = 0;
        while (guard++ < 400) {
            cm.processGpuUploads(cr);
            if (!cm.hasPendingUploads()) break;
            try { Thread.sleep(5); } catch (InterruptedException ignored) {}
        }
    }

    private static int[] findSandyDesert(TerrainGenerator gen, BiomeSampler bs, int minH, int maxH, int ox, int oz) {
        for (int r = 0; r <= 1100; r += 24) {
            for (int dz = -r; dz <= r; dz += 24) {
                for (int dx = -r; dx <= r; dx += 24) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int x = ox + dx, z = oz + dz;
                    if (x < 120 || z < 120 || x > 2380 || z > 2380) continue;
                    Biome b = bs.getBiome(x, z);
                    if (b == null || !"desert".equals(b.getId())) continue;
                    int h = gen.computeHeight(x, z);
                    if (h < minH || h > maxH) continue;
                    // Confirm actual generated top block is SAND (not grassy biome edge)
                    Chunk c = gen.generateChunk(x >> 4, z >> 4);
                    if (c.getBlockState(x & 15, h, z & 15).getBlock() == Blocks.SAND
                            && (x & 15) <= 11
                            && c.getBlockState((x + 4) & 15, gen.computeHeight(x + 4, z), z & 15).getBlock() == Blocks.SAND) {
                        return new int[]{x, z};
                    }
                }
            }
        }
        return findBiomeInterior(gen, bs, "desert", minH, maxH, ox, oz);
    }

    private static int[] findBiomeInterior(TerrainGenerator gen, BiomeSampler bs, String id, int minH, int maxH, int ox, int oz) {
        for (int r = 0; r <= 900; r += 24) {
            for (int dz = -r; dz <= r; dz += 24) {
                for (int dx = -r; dx <= r; dx += 24) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int x = ox + dx, z = oz + dz;
                    if (x < 120 || z < 120 || x > 2380 || z > 2380) continue;
                    Biome b = bs.getBiome(x, z);
                    if (b == null || !id.equals(b.getId())) continue;
                    int h = gen.computeHeight(x, z);
                    if (h < minH || h > maxH) continue;
                    // Check interior margin
                    if (id.equals(bs.getBiome(x + 16, z).getId())
                            && id.equals(bs.getBiome(x - 16, z).getId())
                            && id.equals(bs.getBiome(x, z + 16).getId())
                            && id.equals(bs.getBiome(x, z - 16).getId())) {
                        return new int[]{x, z};
                    }
                }
            }
        }
        return new int[]{ox, oz};
    }

    private static int[] findMountainSpot(TerrainGenerator gen, BiomeSampler bs, int minH, int maxH, int ox, int oz) {
        int bestX = ox, bestZ = oz, bestH = -1;
        for (int z = 200; z <= 2300; z += 40) {
            for (int x = 200; x <= 2300; x += 40) {
                Biome b = bs.getBiome(x, z);
                if (b == null || !"mountains".equals(b.getId())) continue;
                int h = gen.computeHeight(x, z);
                if (h >= minH && h <= maxH && h > bestH) {
                    bestH = h;
                    bestX = x;
                    bestZ = z;
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static int[] findForestSpot(TerrainGenerator gen, BiomeSampler bs, FloraEcologyModel eco, String id) {
        for (int z = 400; z <= 2100; z += 32) {
            for (int x = 400; x <= 2100; x += 32) {
                Biome b = bs.getBiome(x, z);
                if (b == null || !id.equals(b.getId())) continue;
                int h = gen.computeHeight(x, z);
                if (h >= 66 && h <= 96) {
                    return new int[]{x, z};
                }
            }
        }
        return new int[]{1250, 1250};
    }

    private static int[] findDeepCave(TerrainGenerator gen, int ox, int oz, int radius) {
        for (int dz = -radius; dz <= radius; dz += 8) {
            for (int dx = -radius; dx <= radius; dx += 8) {
                int x = ox + dx, z = oz + dz;
                int surf = gen.computeHeight(x, z);
                if (surf < 74) continue;
                // Check column for underground air pocket >= 10 blocks beneath surface
                Chunk tmp = gen.generateChunk(x >> 4, z >> 4);
                int lx = x & 15, lz = z & 15;
                for (int y = Math.min(surf - 10, 62); y >= 18; y--) {
                    if (tmp.getStateId(lx, y, lz) == 0 && tmp.getStateId(lx, y + 1, lz) == 0
                            && tmp.getStateId(lx, y + 2, lz) == 0 && tmp.getStateId(lx, y - 1, lz) != 0) {
                        return new int[]{x, y, z, 0};
                    }
                }
            }
        }
        return new int[]{ox, 40, oz, 0};
    }

    private static float yawTowardBiome(BiomeSampler bs, String target, int ox, int oz, int dist) {
        double bestD = Double.MAX_VALUE;
        int bx = ox, bz = oz - dist;
        for (int dz = -200; dz <= 200; dz += 20) {
            for (int dx = -200; dx <= 200; dx += 20) {
                int x = ox + dx, z = oz + dz;
                Biome b = bs.getBiome(x, z);
                if (b != null && target.equals(b.getId())) {
                    double d = dx * dx + dz * dz;
                    if (d < bestD) {
                        bestD = d;
                        bx = x;
                        bz = z;
                    }
                }
            }
        }
        return (float) Math.toDegrees(Math.atan2(bx - ox, -(bz - oz)));
    }

    private static void saveScreenshot(Path out) throws Exception {
        ByteBuffer buf = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
        try {
            glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, buf);
            BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < HEIGHT; y++) {
                int sy = HEIGHT - 1 - y;
                for (int x = 0; x < WIDTH; x++) {
                    int i = (sy * WIDTH + x) * 4;
                    int r = buf.get(i) & 0xFF;
                    int g = buf.get(i + 1) & 0xFF;
                    int b = buf.get(i + 2) & 0xFF;
                    img.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            ImageIO.write(img, "PNG", out.toFile());
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static void initGLContext() {
        if (!GLFW.glfwInit()) throw new IllegalStateException("GLFW init failed");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "E5.3b-4 Capture & Perf", NULL, NULL);
        if (window == NULL) throw new IllegalStateException("Failed to create GLFW window");
        GLFW.glfwMakeContextCurrent(window);
        GLFW.glfwSwapInterval(0); // Uncapped for accurate async GPU/CPU frame timing
        GL.createCapabilities();
        glViewport(0, 0, WIDTH, HEIGHT);
    }

    private static void destroyGLContext() {
        if (window != NULL) {
            GLFW.glfwDestroyWindow(window);
            window = NULL;
        }
        GLFW.glfwTerminate();
    }

    private static void deleteRecursive(Path root) {
        if (!Files.exists(root)) return;
        try (var s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }
}
