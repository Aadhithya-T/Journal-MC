package com.mcjournal.test;

import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.EngineConstants;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.client.*;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;

import static org.lwjgl.glfw.Callbacks.glfwFreeCallbacks;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

/**
 * M0 Deterministic Visual Capture Harness for Phase 2.5.
 *
 * Uses a hidden offscreen GLFW OpenGL 3.3 Core context matching Window.init() state
 * and renders through the real GameRenderer + WorldSession pipeline at 1280x720
 * across 6 standardized canonical viewpoints on seed 20261223.
 *
 * Usage:
 *   VisualCaptureHarness <outputLabel> [compareAgainstLabel] [--verify-repro]
 *
 * Examples:
 *   VisualCaptureHarness m0_baseline --verify-repro
 *   VisualCaptureHarness m1_parity m0_baseline
 */
public class VisualCaptureHarness {

    public static final int WIDTH = 1280;
    public static final int HEIGHT = 720;
    public static final long SEED = 20261223L;
    public static final int RENDER_DISTANCE = 12;
    public static final float FOV = 70.0f;
    public static final int CHUNK_LOAD_RADIUS = 8; // 17x17 core around each camera (covers visible frustum cleanly)
    public static final int WARMUP_FRAMES = 10;
    public static final int TIMED_FRAMES = 25;

    private static final String TEMP_WORLD_NAME = "_visual_capture_tmp";
    private static final Path OUT_ROOT = Path.of("docs/screenshots/phase2.5");

    public record Viewpoint(
        String id,
        String description,
        float x,
        float y,
        float z,
        float yaw,
        float pitch,
        double timeTicks
    ) {}

    private record ShotStats(
        Viewpoint vp,
        Vector3f sunDir,
        double avgMs,
        double p50Ms,
        double p95Ms,
        double maxMs,
        int loadedChunks,
        int renderedChunks,
        String pngName
    ) {}

    private static final class OffscreenWindow extends com.mcjournal.client.Window {
        private final long offscreenHandle;

        OffscreenWindow(long handle) {
            super("VisualCaptureHarness", WIDTH, HEIGHT);
            this.offscreenHandle = handle;
        }

        @Override public long getHandle() { return offscreenHandle; }
        @Override public int getWidth() { return WIDTH; }
        @Override public int getHeight() { return HEIGHT; }
        @Override public int getFramebufferWidth() { return WIDTH; }
        @Override public int getFramebufferHeight() { return HEIGHT; }
        @Override public int getWindowWidth() { return WIDTH; }
        @Override public int getWindowHeight() { return HEIGHT; }
        @Override public float getAspectRatio() { return (float) WIDTH / (float) HEIGHT; }
        @Override public void lockCursor(boolean lock) {}
    }

    public static void main(String[] args) throws Exception {
        String label = (args.length > 0 && !args[0].startsWith("--")) ? args[0] : "m0_baseline";
        String compareLabel = (args.length > 1 && !args[1].startsWith("--")) ? args[1] : null;
        boolean verifyRepro = false;
        boolean extraSunrise = false;
        boolean m4Suite = false;
        boolean m5Suite = false;
        int benchRuns = 1;
        float fixedAnimTime = 0.0f;
        Float aoOverride = null;
        Boolean m2SkyOverride = null;
        Boolean m2CloudsOverride = null;
        Boolean m2FogOverride = null;
        Boolean m3VariationOverride = null;
        Boolean m4WaterOverride = null;
        Boolean m5FoliageOverride = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--verify-repro".equalsIgnoreCase(arg)) {
                verifyRepro = true;
            } else if ("--extra-sunrise".equalsIgnoreCase(arg)) {
                extraSunrise = true;
            } else if ("--m4-suite".equalsIgnoreCase(arg)) {
                m4Suite = true;
            } else if ("--m5-suite".equalsIgnoreCase(arg)) {
                m5Suite = true;
            } else if ("--bench-runs".equalsIgnoreCase(arg) && i + 1 < args.length) {
                benchRuns = Math.max(1, Integer.parseInt(args[++i]));
            } else if ("--anim-time".equalsIgnoreCase(arg) && i + 1 < args.length) {
                fixedAnimTime = Float.parseFloat(args[++i]);
            } else if ("--ao".equalsIgnoreCase(arg) && i + 1 < args.length) {
                aoOverride = Float.parseFloat(args[++i]);
            } else if ("--m1-baseline".equalsIgnoreCase(arg)) {
                m2SkyOverride = false;
                m2CloudsOverride = false;
                m2FogOverride = false;
            } else if ("--m2-sky".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m2SkyOverride = parseToggle(args[++i], "--m2-sky");
            } else if ("--m2-clouds".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m2CloudsOverride = parseToggle(args[++i], "--m2-clouds");
            } else if ("--m2-fog".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m2FogOverride = parseToggle(args[++i], "--m2-fog");
            } else if ("--m3-variation".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m3VariationOverride = parseToggle(args[++i], "--m3-variation");
            } else if ("--m4-water".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m4WaterOverride = parseToggle(args[++i], "--m4-water");
            } else if ("--m5-foliage".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m5FoliageOverride = parseToggle(args[++i], "--m5-foliage");
            }
        }
        float prevAo = RenderingConfig.aoMinClamp;
        float prevFixedTime = RenderingConfig.fixedAnimationTime;
        boolean prevM2Sky = RenderingConfig.m2StylizedSkyEnabled;
        boolean prevM2Clouds = RenderingConfig.m2CloudsEnabled;
        boolean prevM2Fog = RenderingConfig.m2AtmosphericFogEnabled;
        boolean prevM3Var = RenderingConfig.m3SurfaceVariationEnabled;
        boolean prevM4Water = RenderingConfig.m4StylizedWaterEnabled;
        boolean prevM5Foliage = RenderingConfig.m5FoliageEnabled;
        if (aoOverride != null) {
            RenderingConfig.aoMinClamp = aoOverride;
        }
        if (m2SkyOverride != null) {
            RenderingConfig.m2StylizedSkyEnabled = m2SkyOverride;
        }
        if (m2CloudsOverride != null) {
            RenderingConfig.m2CloudsEnabled = m2CloudsOverride;
        }
        if (m2FogOverride != null) {
            RenderingConfig.m2AtmosphericFogEnabled = m2FogOverride;
        }
        if (m3VariationOverride != null) {
            RenderingConfig.m3SurfaceVariationEnabled = m3VariationOverride;
        }
        if (m4WaterOverride != null) {
            RenderingConfig.m4StylizedWaterEnabled = m4WaterOverride;
        }
        if (m5FoliageOverride != null) {
            RenderingConfig.m5FoliageEnabled = m5FoliageOverride;
        }
        RenderingConfig.fixedAnimationTime = fixedAnimTime; // Freeze animation clock for pixel-identical captures

        Path outDir = OUT_ROOT.resolve(label);
        Files.createDirectories(outDir);

        System.out.println("=========================================================================");
        System.out.println("  JOURNAL-MC PHASE 2.5 VISUAL CAPTURE HARNESS (label=" + label + ")");
        System.out.println("  Seed=" + SEED + " | " + WIDTH + "x" + HEIGHT + " | RD=" + RENDER_DISTANCE
            + " | FOV=" + FOV + " | aoMinClamp=" + RenderingConfig.aoMinClamp + " | fixedTime=" + fixedAnimTime);
        System.out.println("  Toggles: sky=" + RenderingConfig.m2StylizedSkyEnabled
            + " | clouds=" + RenderingConfig.m2CloudsEnabled
            + " | fog=" + RenderingConfig.m2AtmosphericFogEnabled
            + " | m3Var=" + RenderingConfig.m3SurfaceVariationEnabled
            + " | m4Water=" + RenderingConfig.m4StylizedWaterEnabled
            + " | m5Foliage=" + RenderingConfig.m5FoliageEnabled
            + " | benchRuns=" + benchRuns
            + (m5Suite ? " | suite=M5" : m4Suite ? " | suite=M4" : " | suite=canonical"));
        System.out.println("=========================================================================");

        // Discover viewpoints deterministically using TerrainGenerator
        List<Viewpoint> viewpoints = m5Suite ? resolveM5FoliageViewpoints()
            : m4Suite ? resolveM4WaterViewpoints()
            : resolveCanonicalViewpoints();
        for (Viewpoint vp : viewpoints) {
            System.out.printf("  [VP] %-22s pos=(%.1f, %.1f, %.1f) yaw=%.1f pitch=%.1f tick=%.0f%n",
                vp.id, vp.x, vp.y, vp.z, vp.yaw, vp.pitch, vp.timeTicks);
        }

        long glfwHandle = 0;
        GameRenderer renderer = null;
        WorldSession session = null;
        try {
            glfwHandle = initHiddenOpenGlWindow();
            OffscreenWindow window = new OffscreenWindow(glfwHandle);

            GameSettings settings = new GameSettings();
            settings.renderDistance = RENDER_DISTANCE;
            settings.fov = FOV;
            settings.fogMode = 0; // Fancy
            settings.showHud = false;
            settings.showCrosshair = false;
            settings.showFps = false;
            settings.showCoordinates = false;

            Camera camera = new Camera();
            camera.setFov(FOV);
            camera.updateProjection(window.getAspectRatio());

            Player player = new Player();
            InputHandler input = new InputHandler();
            ScreenManager screenManager = new ScreenManager();
            AtmosphericTimeSystem timeSystem = new AtmosphericTimeSystem();

            renderer = new GameRenderer();
            renderer.init();
            screenManager.setFontRenderer(renderer.getFontRenderer());

            session = new WorldSession();
            session.init();
            session.enterWorld(SEED, TEMP_WORLD_NAME, "Plains", null, player, camera, renderer.getChunkRenderer(), settings, timeSystem);

            // Pre-load ALL 6 canonical viewpoint chunk rings before Pass 1 so Pass 1 and Pass 2
            // observe identical loaded chunk sets for strict reproducibility.
            System.out.println("\n--- Pre-loading chunk rings for all 6 canonical viewpoints ---");
            ChunkManager cm = session.getChunkManager();
            for (Viewpoint vp : viewpoints) {
                int camCx = Math.floorDiv((int) Math.floor(vp.x), 16);
                int camCz = Math.floorDiv((int) Math.floor(vp.z), 16);
                cm.waitForInitialChunks(camCx, camCz, CHUNK_LOAD_RADIUS);
            }
            cm.processGpuUploads(renderer.getChunkRenderer());
            while (cm.hasPendingUploads()) {
                cm.processGpuUploads(renderer.getChunkRenderer());
            }
            System.out.println("  [PRELOAD] Total loaded chunks: " + cm.getLoadedChunkCount());

            // Capture Run 1 (primary baseline / milestone output)
            List<ShotStats> stats = new ArrayList<>();
            Map<String, BufferedImage> run1Images = new LinkedHashMap<>();

            for (Viewpoint vp : viewpoints) {
                ShotStats st = captureViewpoint(
                    vp, session, renderer, timeSystem, player, camera, screenManager, window, input, settings,
                    outDir, run1Images, benchRuns
                );
                stats.add(st);
            }

            // Optional reproducibility verification (Run 2 at same camera/time)
            List<String> reproLines = new ArrayList<>();
            if (verifyRepro) {
                System.out.println("\n--- Reproducibility Check (Pass 2 vs Pass 1) ---");
                Map<String, BufferedImage> run2Images = new LinkedHashMap<>();
                for (Viewpoint vp : viewpoints) {
                    captureViewpoint(
                        vp, session, renderer, timeSystem, player, camera, screenManager, window, input, settings,
                        null, run2Images, 1
                    );
                }
                for (Viewpoint vp : viewpoints) {
                    BufferedImage a = run1Images.get(vp.id);
                    BufferedImage b = run2Images.get(vp.id);
                    DiffMetrics dm = compareImages(a, b);
                    String line = String.format("| `%s` | %.4f | %d | %.2f%% |",
                        vp.id, dm.meanAbsError, dm.maxChannelDiff, dm.identicalPct);
                    reproLines.add(line);
                    System.out.printf("  [REPRO] %-22s MAE=%.4f maxDiff=%d identical=%.2f%%%n",
                        vp.id, dm.meanAbsError, dm.maxChannelDiff, dm.identicalPct);
                }
            }

            // Optional side-by-side comparison sheets against previous milestone
            if (compareLabel != null) {
                Path compareDir = OUT_ROOT.resolve(compareLabel);
                if (Files.isDirectory(compareDir)) {
                    for (Viewpoint vp : viewpoints) {
                        Path beforePath = compareDir.resolve(vp.id + ".png");
                        if (Files.exists(beforePath)) {
                            BufferedImage before = ImageIO.read(beforePath.toFile());
                            BufferedImage after = run1Images.get(vp.id);
                            writeSideBySide(before, after, compareLabel, label, vp,
                                outDir.resolve("compare_" + vp.id + ".png"));
                        }
                    }
                }
            }

            // Optional sunrise inspection shot (does not alter the 6 standardized canonical shots)
            if (extraSunrise) {
                AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
                tmpTime.setWorldTimeTicks(350.0);
                tmpTime.update(0.0, true, true);
                Vector3f sunriseDir = new Vector3f(tmpTime.getSunDir());
                float sunriseYaw = yawToward(sunriseDir.x, sunriseDir.z);
                TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
                int[] spot = findOpenLookSpot(gen, EngineConstants.DEFAULT_SPAWN_X, EngineConstants.DEFAULT_SPAWN_Z, 500, sunriseDir.x, sunriseDir.z);
                int sy = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(spot[0], spot[1]) + 7);
                int scx = Math.floorDiv(spot[0], 16);
                int scz = Math.floorDiv(spot[1], 16);
                cm.waitForInitialChunks(scx, scz, CHUNK_LOAD_RADIUS);
                cm.processGpuUploads(renderer.getChunkRenderer());
                while (cm.hasPendingUploads()) {
                    cm.processGpuUploads(renderer.getChunkRenderer());
                }
                Viewpoint sunriseVp = new Viewpoint("extra_sunrise", "Open sunrise horizon check (tick 350)",
                    spot[0] + 0.5f, sy, spot[1] + 0.5f, sunriseYaw, -3.0f, 350.0);
                captureViewpoint(sunriseVp, session, renderer, timeSystem, player, camera, screenManager, window, input, settings,
                    outDir, new LinkedHashMap<>(), benchRuns);
            }

            writeReport(outDir.resolve("CAPTURE_REPORT.md"), label, stats, reproLines);
            System.out.println("\n>>> Capture complete: " + outDir.toAbsolutePath());
        } finally {
            if (session != null) {
                try { session.shutdown(new Player(), 6000.0); } catch (Throwable ignored) {}
            }
            if (renderer != null) {
                try { renderer.cleanup(); } catch (Throwable ignored) {}
            }
            if (glfwHandle != 0) {
                glfwFreeCallbacks(glfwHandle);
                glfwDestroyWindow(glfwHandle);
                glfwTerminate();
                GLFWErrorCallback cb = glfwSetErrorCallback(null);
                if (cb != null) cb.free();
            }
            RenderingConfig.aoMinClamp = prevAo;
            RenderingConfig.fixedAnimationTime = prevFixedTime;
            RenderingConfig.m2StylizedSkyEnabled = prevM2Sky;
            RenderingConfig.m2CloudsEnabled = prevM2Clouds;
            RenderingConfig.m2AtmosphericFogEnabled = prevM2Fog;
            RenderingConfig.m3SurfaceVariationEnabled = prevM3Var;
            RenderingConfig.m4StylizedWaterEnabled = prevM4Water;
            RenderingConfig.m5FoliageEnabled = prevM5Foliage;
            deleteDirectory(new File("saves/" + TEMP_WORLD_NAME));
        }
    }

    private static boolean parseToggle(String value, String flag) {
        if ("on".equalsIgnoreCase(value) || "true".equalsIgnoreCase(value) || "1".equals(value)) return true;
        if ("off".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value) || "0".equals(value)) return false;
        throw new IllegalArgumentException("Expected on/off for " + flag + ", got: " + value);
    }

    private static long initHiddenOpenGlWindow() {
        GLFWErrorCallback.createPrint(System.err).set();
        if (!glfwInit()) {
            throw new IllegalStateException("Unable to initialize GLFW for VisualCaptureHarness");
        }
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);

        long handle = glfwCreateWindow(WIDTH, HEIGHT, "VisualCaptureHarness", 0, 0);
        if (handle == 0) {
            throw new RuntimeException("Failed to create hidden OpenGL 3.3 Core window");
        }

        glfwMakeContextCurrent(handle);
        glfwSwapInterval(0); // Uncapped timing for accurate frame-time measurement
        GL.createCapabilities();

        // Match Window.init() exact initial OpenGL state
        glViewport(0, 0, WIDTH, HEIGHT);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glClearColor(0.47f, 0.65f, 1.0f, 1.0f);

        System.out.println("  [GL] Renderer: " + glGetString(GL_RENDERER) + " | Version: " + glGetString(GL_VERSION));
        return handle;
    }

    private static List<Viewpoint> resolveCanonicalViewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();

        int cx0 = EngineConstants.DEFAULT_SPAWN_X; // 1250
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z; // 1250

        // 1. Plains meadow (search outward around spawn for dry plains above sea level)
        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        // 2. Forest edge / canopy
        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        // 3. Open shoreline / river overlooking shallow & deep water with clear sky sightline
        int[] shore = findOpenShorelineSpot(gen, cx0, cz0, 500);
        int shoreGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 2, gen.computeHeight(shore[0], shore[1]));
        float shoreYaw = yawToward(shore[2] - shore[0], shore[3] - shore[1]);

        // 4. Mountain / cliff vista (stepped back for peak silhouette + sky + valley depth)
        int[] mtn = findHighestSlopeSpot(gen, bs, cx0, cz0, 1000);
        int mtnLookX = mtn[2], mtnLookZ = mtn[3];
        int mtnStandY = Math.max(TerrainGenerator.SEA_LEVEL + 12, gen.computeHeight(mtn[0], mtn[1]) + 10);
        float mtnYaw = yawToward(mtnLookX - mtn[0], mtnLookZ - mtn[1]);

        // Align ticks to authoritative WorldClock semantics (0=06:00 dawn, 6000=12:00 noon, 12000=18:00 dusk, 18000=00:00 midnight)
        // Matching exact sunDir.y values of M0 baseline (old tick - 6000 mod 24000):
        //   12000 -> 6000 (sunY=0.944), 17700 -> 11700 (sunY=0.095), 4200 -> 22200 (sunY=-0.516),
        //   10000 -> 4000 (sunY=0.860), 13000 -> 7000 (sunY=0.924)
        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11700.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);
        int[] sunsetSpot = findOpenLookSpot(gen, cx0, cz0, 500, sunsetDir.x, sunsetDir.z);
        int sunsetY = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(sunsetSpot[0], sunsetSpot[1]) + 7);

        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);

        return List.of(
            new Viewpoint("01_plains_day", "Open meadow, river, trees, sky horizon & fog (noon)",
                plains[0] + 0.5f, plainsY + 6.0f, plains[1] + 0.5f, 35.0f, 8.0f, 6000.0),
            new Viewpoint("02_golden_hour", "Open sunset horizon, sun disc, water & terrain silhouette",
                sunsetSpot[0] + 0.5f, sunsetY, sunsetSpot[1] + 0.5f, sunsetYaw, -3.0f, 11700.0),
            new Viewpoint("03_night_atmosphere", "Stars, moon disc, night fog & held viewmodel",
                plains[0] + 0.5f, plainsY + 4.0f, plains[1] + 0.5f, nightYaw, -18.0f, 22200.0),
            new Viewpoint("04_forest_foliage", "Forest canopy, leaf cutout, tall grass & AO",
                forest[0] + 0.5f, forestY + 4.0f, forest[1] + 0.5f, 120.0f, 6.0f, 4000.0),
            new Viewpoint("05_shoreline_water", "Open sandy shoreline, shallow riverbed & deep water",
                shore[0] + 0.5f, shoreGroundY + 5.0f, shore[1] + 0.5f, shoreYaw, 20.0f, 6000.0),
            new Viewpoint("06_mountain_cave_edge", "Craggy mountain peaks, ridge silhouette & valley depth",
                mtn[0] + 0.5f, mtnStandY, mtn[1] + 0.5f, mtnYaw, -2.0f, 7000.0)
        );
    }

    private static List<Viewpoint> resolveM4WaterViewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        // Open sandy shoreline cove
        int[] shore = findOpenShorelineSpot(gen, cx0, cz0, 500);
        int shoreGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 2, gen.computeHeight(shore[0], shore[1]));
        float shoreYaw = yawToward(shore[2] - shore[0], shore[3] - shore[1]);

        // Sunset & night directions aligned with WorldClock
        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11700.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);
        int[] sunsetSpot = findOpenLookSpot(gen, cx0, cz0, 500, sunsetDir.x, sunsetDir.z);
        int sunsetY = Math.max(TerrainGenerator.SEA_LEVEL + 7, gen.computeHeight(sunsetSpot[0], sunsetSpot[1]) + 6);

        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);
        int[] nightSpot = findOpenLookSpot(gen, cx0, cz0, 500, moonDir.x, moonDir.z);
        int nightY = Math.max(TerrainGenerator.SEA_LEVEL + 6, gen.computeHeight(nightSpot[0], nightSpot[1]) + 5);

        // Shallow sandy bed close-up right next to shore
        int shallowX = shore[0];
        int shallowZ = shore[1];
        int shallowY = shoreGroundY + 2;

        // Open deep ocean spot for horizon moire/aliasing & reflection validation
        int[] deep = findDeepOceanSpot(gen, cx0, cz0, 900);
        int[] uw = findDeepOceanSpot(gen, cx0, cz0, 900);

        return List.of(
            new Viewpoint("m4_01_shoreline_day", "Daytime shoreline cove, foam & depth gradient (noon)",
                shore[0] + 0.5f, shoreGroundY + 5.0f, shore[1] + 0.5f, shoreYaw, 20.0f, 6000.0),
            new Viewpoint("m4_02_shoreline_sunset", "Sunset shoreline, warm horizon reflection & sun shimmer",
                sunsetSpot[0] + 0.5f, sunsetY, sunsetSpot[1] + 0.5f, sunsetYaw, -2.0f, 11700.0),
            new Viewpoint("m4_03_shoreline_night", "Night shoreline, moon glint & dark sapphire water",
                nightSpot[0] + 0.5f, nightY, nightSpot[1] + 0.5f, nightYaw, 4.0f, 22200.0),
            new Viewpoint("m4_04_shallow_water", "Close shallow sandy cove, foam tendrils & Beer-Lambert clarity",
                shallowX + 0.5f, shallowY, shallowZ + 0.5f, shoreYaw, 28.0f, 6000.0),
            new Viewpoint("m4_05_deep_water", "Open deep ocean toward horizon (anti-aliasing & sky reflection)",
                deep[0] + 0.5f, TerrainGenerator.SEA_LEVEL + 6.5f, deep[1] + 0.5f, 135.0f, 8.0f, 6000.0),
            new Viewpoint("m4_06_underwater", "Submerged underwater view checking fog parity & water underside",
                uw[0] + 0.5f, TerrainGenerator.SEA_LEVEL - 2.0f, uw[1] + 0.5f, shoreYaw, -12.0f, 6000.0)
        );
    }

    private static int[] findDeepOceanSpot(TerrainGenerator gen, int cx0, int cz0, int maxRadius) {
        int bestX = cx0, bestZ = cz0, bestScore = Integer.MIN_VALUE;
        for (int r = 40; r <= maxRadius; r += 24) {
            for (int dz = -r; dz <= r; dz += 24) {
                for (int dx = -r; dx <= r; dx += 24) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 300 || wx > 2200 || wz < 300 || wz > 2200) continue;
                    int h = gen.computeHeight(wx, wz);
                    if (h > TerrainGenerator.SEA_LEVEL - 5) continue;
                    int deepCount = 0;
                    int maxNearby = h;
                    for (int oz = -48; oz <= 48; oz += 16) {
                        for (int ox = -48; ox <= 48; ox += 16) {
                            int nh = gen.computeHeight(wx + ox, wz + oz);
                            if (nh > maxNearby) maxNearby = nh;
                            if (nh <= TerrainGenerator.SEA_LEVEL - 5) deepCount++;
                        }
                    }
                    if (maxNearby >= TerrainGenerator.SEA_LEVEL) continue;
                    int score = deepCount * 4 + (TerrainGenerator.SEA_LEVEL - h);
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = wx;
                        bestZ = wz;
                    }
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static List<Viewpoint> resolveM5FoliageViewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        // 1. Canonical forest spot (same anchor as 04_forest_foliage)
        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        // 2. Dense forest chunk (max leaf count in a 7x7 search around forest anchor)
        int fcx0 = Math.floorDiv(forest[0], 16);
        int fcz0 = Math.floorDiv(forest[1], 16);
        int bestLeafCount = -1;
        int denseX = forest[0], denseZ = forest[1];
        for (int cz = fcz0 - 4; cz <= fcz0 + 4; cz++) {
            for (int cx = fcx0 - 4; cx <= fcx0 + 4; cx++) {
                com.mcjournal.Chunk ch = gen.generateChunk(cx, cz);
                int leafCount = 0;
                for (int y = TerrainGenerator.SEA_LEVEL + 2; y < 120; y++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            int sid = ch.getStateId(lx, y, lz);
                            if (sid != 0 && com.mcjournal.block.BlockStateRegistry.getStateById(sid).isLeaves()) {
                                leafCount++;
                            }
                        }
                    }
                }
                if (leafCount > bestLeafCount) {
                    bestLeafCount = leafCount;
                    denseX = cx * 16 + 8;
                    denseZ = cz * 16 + 8;
                }
            }
        }
        int denseY = gen.computeHeight(denseX, denseZ);

        // 3. Plains tall-grass meadow spot (canonical forest edge grass shelf has lush flowers & grass)
        int[] grassSpot = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int grassY = gen.computeHeight(grassSpot[0], grassSpot[1]);

        // Compute sun direction for backlit sunset forest shot
        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11700.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);

        // Compute daytime low-angle sun for canopy backlight translucency check (tick 10800 -> ~16:48)
        tmpTime.setWorldTimeTicks(10800.0);
        tmpTime.update(0.0, true, true);
        Vector3f lateDayDir = new Vector3f(tmpTime.getSunDir());
        float lateDayYaw = yawToward(lateDayDir.x, lateDayDir.z);

        // Night moon angle
        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);

        return List.of(
            new Viewpoint("m5_01_plains_grass", "Plains/meadow tall grass, flowers & wind bend (noon)",
                grassSpot[0] + 0.5f, grassY + 2.6f, grassSpot[1] + 0.5f, 120.0f, 12.0f, 6000.0),
            new Viewpoint("m5_02_forest_exterior", "Forest exterior canopies against daytime sky",
                forest[0] + 0.5f, forestY + 4.0f, forest[1] + 0.5f, 120.0f, 2.0f, 5000.0),
            new Viewpoint("m5_03_forest_interior", "Under dense forest canopy looking through backlit leaves",
                denseX + 0.5f, denseY + 2.5f, denseZ + 0.5f, lateDayYaw, -24.0f, 10800.0),
            new Viewpoint("m5_04_forest_sunset", "Forest edge backlit at golden hour sunset",
                forest[0] + 0.5f, forestY + 4.5f, forest[1] + 0.5f, sunsetYaw, -6.0f, 11700.0),
            new Viewpoint("m5_05_forest_night", "Forest edge under midnight sky & moon",
                forest[0] + 0.5f, forestY + 4.5f, forest[1] + 0.5f, nightYaw, -10.0f, 22200.0),
            new Viewpoint("m5_06_foliage_closeup", "Close-up of grass roots, flowers, and canopy AO depth",
                forest[0] + 2.5f, forestY + 2.2f, forest[1] - 1.5f, 145.0f, 4.0f, 5500.0)
        );
    }

    private static int[] findBiomeSpot(TerrainGenerator gen, BiomeSampler bs, String targetId,
                                       int cx0, int cz0, int maxRadius, int step, int minH, int maxH) {
        for (int r = 0; r <= maxRadius; r += step) {
            for (int dz = -r; dz <= r; dz += step) {
                for (int dx = -r; dx <= r; dx += step) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 250 || wx > 2250 || wz < 250 || wz > 2250) continue;
                    Biome b = bs.getBiome(wx, wz);
                    if (targetId.equals(b.getId())) {
                        int h = gen.computeHeight(wx, wz);
                        if (h >= minH && h <= maxH) {
                            return new int[]{wx, wz};
                        }
                    }
                }
            }
        }
        return new int[]{cx0, cz0};
    }

    private static int[] findOpenShorelineSpot(TerrainGenerator gen, int cx0, int cz0, int maxRadius) {
        int bestX = cx0, bestZ = cz0, bestWaterX = cx0 + 16, bestWaterZ = cz0;
        int bestScore = Integer.MIN_VALUE;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}};
        for (int r = 0; r <= maxRadius; r += 12) {
            for (int dz = -r; dz <= r; dz += 12) {
                for (int dx = -r; dx <= r; dx += 12) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 250 || wx > 2250 || wz < 250 || wz > 2250) continue;
                    int h = gen.computeHeight(wx, wz);
                    if (h < TerrainGenerator.SEA_LEVEL + 1 || h > TerrainGenerator.SEA_LEVEL + 4) continue;
                    for (int[] d : dirs) {
                        int waterCount = 0;
                        int deepCount = 0;
                        int maxAlongRay = 0;
                        for (int dist = 4; dist <= 64; dist += 4) {
                            int wh = gen.computeHeight(wx + d[0] * dist, wz + d[1] * dist);
                            if (wh > maxAlongRay) maxAlongRay = wh;
                            if (wh < TerrainGenerator.SEA_LEVEL) {
                                waterCount++;
                                if (wh <= TerrainGenerator.SEA_LEVEL - 4) deepCount++;
                            }
                        }
                        // Reject enclosed cliff pits — prefer open sandy shore with gentle horizon
                        if (maxAlongRay > TerrainGenerator.SEA_LEVEL + 12) continue;
                        int score = waterCount * 3 + deepCount * 4 - Math.abs(maxAlongRay - (TerrainGenerator.SEA_LEVEL + 4));
                        if (score > bestScore && waterCount >= 6) {
                            bestScore = score;
                            bestX = wx;
                            bestZ = wz;
                            bestWaterX = wx + d[0] * 24;
                            bestWaterZ = wz + d[1] * 24;
                        }
                    }
                }
            }
        }
        return new int[]{bestX, bestZ, bestWaterX, bestWaterZ};
    }

    private static int[] findOpenLookSpot(TerrainGenerator gen, int cx0, int cz0, int maxRadius, float dirX, float dirZ) {
        float len = (float) Math.hypot(dirX, dirZ);
        float ndx = dirX / Math.max(len, 1e-4f);
        float ndz = dirZ / Math.max(len, 1e-4f);
        int bestX = cx0, bestZ = cz0;
        int bestScore = Integer.MIN_VALUE;
        for (int r = 0; r <= maxRadius; r += 20) {
            for (int dz = -r; dz <= r; dz += 20) {
                for (int dx = -r; dx <= r; dx += 20) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 300 || wx > 2200 || wz < 300 || wz > 2200) continue;
                    int h = gen.computeHeight(wx, wz);
                    if (h < TerrainGenerator.SEA_LEVEL + 1 || h > TerrainGenerator.SEA_LEVEL + 10) continue;
                    int maxAhead = 0;
                    int waterAhead = 0;
                    for (int dist = 12; dist <= 120; dist += 12) {
                        int sh = gen.computeHeight(Math.round(wx + ndx * dist), Math.round(wz + ndz * dist));
                        if (sh > maxAhead) maxAhead = sh;
                        if (sh <= TerrainGenerator.SEA_LEVEL) waterAhead++;
                    }
                    if (maxAhead > h + 14) continue; // Ensure unobstructed view of setting sun
                    int score = waterAhead * 5 - (maxAhead - h);
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = wx;
                        bestZ = wz;
                    }
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static int[] findHighestSlopeSpot(TerrainGenerator gen, BiomeSampler bs, int cx0, int cz0, int maxRadius) {
        int peakX = cx0, peakZ = cz0, peakH = -1;
        for (int r = 0; r <= maxRadius; r += 24) {
            for (int dz = -r; dz <= r; dz += 24) {
                for (int dx = -r; dx <= r; dx += 24) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 300 || wx > 2200 || wz < 300 || wz > 2200) continue;
                    int h = gen.computeHeight(wx, wz);
                    if (h > peakH) {
                        peakH = h;
                        peakX = wx;
                        peakZ = wz;
                    }
                }
            }
        }
        // Step back ~76 blocks so peak silhouette, sky, and valley depth are framed together
        int standX = peakX - 68;
        int standZ = peakZ - 34;
        return new int[]{standX, standZ, peakX, peakZ};
    }

    private static float yawToward(float dx, float dz) {
        return (float) Math.toDegrees(Math.atan2(dx, -dz));
    }

    private static ShotStats captureViewpoint(
        Viewpoint vp,
        WorldSession session,
        GameRenderer renderer,
        AtmosphericTimeSystem timeSystem,
        Player player,
        Camera camera,
        ScreenManager screenManager,
        OffscreenWindow window,
        InputHandler input,
        GameSettings settings,
        Path outDir,
        Map<String, BufferedImage> imageStore,
        int benchRuns
    ) throws IOException {
        ChunkManager cm = session.getChunkManager();

        // Exact deterministic camera, player & time state (chunks already pre-loaded before Pass 1)
        player.pos.set(vp.x, vp.y - Player.EYE_HEIGHT, vp.z);
        player.prevPos.set(player.pos);
        player.yaw = vp.yaw;
        player.pitch = vp.pitch;

        camera.setPosition(vp.x, vp.y, vp.z);
        camera.setYaw(vp.yaw);
        camera.setPitch(vp.pitch);
        camera.setRoll(0.0f);
        camera.updateView();

        timeSystem.setWorldTimeTicks(vp.timeTicks);
        timeSystem.update(0.0, true, true);
        Vector3f sunDir = new Vector3f(timeSystem.getSunDir());

        // Warmup frames (deltaTime=0.0 freezes hand idle breathing bob for pixel-identical captures)
        for (int i = 0; i < WARMUP_FRAMES; i++) {
            renderer.render(0.0, 1.0f, session, timeSystem, player, camera, screenManager, window, input, 60, settings);
        }
        glFinish();

        // Timed frames (CPU + GPU wall time via glFinish across benchRuns warmed-up passes)
        int totalSamples = TIMED_FRAMES * Math.max(1, benchRuns);
        long[] samples = new long[totalSamples];
        int idx = 0;
        for (int run = 0; run < Math.max(1, benchRuns); run++) {
            for (int i = 0; i < TIMED_FRAMES; i++) {
                long t0 = System.nanoTime();
                renderer.render(0.0, 1.0f, session, timeSystem, player, camera, screenManager, window, input, 60, settings);
                glFinish();
                samples[idx++] = System.nanoTime() - t0;
            }
        }
        Arrays.sort(samples);
        double avgMs = Arrays.stream(samples).average().orElse(0.0) / 1_000_000.0;
        double p50Ms = samples[totalSamples / 2] / 1_000_000.0;
        double p95Ms = samples[Math.min(totalSamples - 1, (int) Math.floor(totalSamples * 0.95))] / 1_000_000.0;
        double maxMs = samples[totalSamples - 1] / 1_000_000.0;

        // Read final frame buffer into BufferedImage
        BufferedImage img = readFramebuffer();
        imageStore.put(vp.id, img);

        String pngName = vp.id + ".png";
        if (outDir != null) {
            ImageIO.write(img, "PNG", outDir.resolve(pngName).toFile());
            System.out.printf("  [SHOT] %-22s avg=%.2fms p50=%.2fms p95=%.2fms chunks=%d/%d sunY=%.3f%n",
                vp.id, avgMs, p50Ms, p95Ms,
                renderer.getChunkRenderer().getLastRenderedChunks(),
                cm.getLoadedChunkCount(),
                sunDir.y);
        }

        return new ShotStats(
            vp, sunDir, avgMs, p50Ms, p95Ms, maxMs,
            cm.getLoadedChunkCount(),
            renderer.getChunkRenderer().getLastRenderedChunks(),
            pngName
        );
    }

    private static BufferedImage readFramebuffer() {
        ByteBuffer pixels = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
        try {
            glReadBuffer(GL_BACK);
            glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int src = ((HEIGHT - 1 - y) * WIDTH + x) * 4;
                    int r = pixels.get(src) & 0xFF;
                    int g = pixels.get(src + 1) & 0xFF;
                    int b = pixels.get(src + 2) & 0xFF;
                    int a = 0xFF;
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            return image;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private record DiffMetrics(double meanAbsError, int maxChannelDiff, double identicalPct) {}

    private static DiffMetrics compareImages(BufferedImage a, BufferedImage b) {
        long sum = 0;
        int maxDiff = 0;
        long identical = 0;
        long totalPixels = (long) WIDTH * HEIGHT;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int pa = a.getRGB(x, y);
                int pb = b.getRGB(x, y);
                int dr = Math.abs(((pa >> 16) & 255) - ((pb >> 16) & 255));
                int dg = Math.abs(((pa >> 8) & 255) - ((pb >> 8) & 255));
                int db = Math.abs((pa & 255) - (pb & 255));
                int m = Math.max(dr, Math.max(dg, db));
                if (m > maxDiff) maxDiff = m;
                if (m == 0) identical++;
                sum += dr + dg + db;
            }
        }
        double mae = sum / (double) (totalPixels * 3);
        double pct = (identical * 100.0) / totalPixels;
        return new DiffMetrics(mae, maxDiff, pct);
    }

    private static void writeSideBySide(BufferedImage before, BufferedImage after,
                                        String beforeLabel, String afterLabel,
                                        Viewpoint vp, Path outFile) throws IOException {
        int header = 30;
        int halfW = WIDTH / 2;
        int halfH = HEIGHT / 2;
        BufferedImage sheet = new BufferedImage(halfW * 2 + 8, halfH + header, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(new Color(22, 24, 28));
        g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(before, 0, header, halfW, halfH, null);
        g.drawImage(after, halfW + 8, header, halfW, halfH, null);
        g.setColor(Color.WHITE);
        g.setFont(new Font("SansSerif", Font.BOLD, 13));
        g.drawString(beforeLabel + " — " + vp.id, 10, 20);
        g.drawString(afterLabel + " — " + vp.id, halfW + 18, 20);
        g.dispose();
        ImageIO.write(sheet, "PNG", outFile.toFile());
    }

    private static void writeReport(Path path, String label, List<ShotStats> stats, List<String> reproLines) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Phase 2.5 Visual Capture Report — `").append(label).append("`\n\n");
        sb.append("- **Seed:** `").append(SEED).append("`\n");
        sb.append("- **Resolution:** `").append(WIDTH).append("×").append(HEIGHT).append("` | **Render Distance:** `").append(RENDER_DISTANCE)
          .append("` | **FOV:** `").append(FOV).append("°` | **Fog Mode:** `Fancy`\n");
        sb.append("- **Load Radius:** `").append(CHUNK_LOAD_RADIUS).append("` chunks synchronously meshed/uploaded before each shot\n");
        sb.append("- **Timing:** `").append(WARMUP_FRAMES).append("` warmup + `").append(TIMED_FRAMES).append("` timed frames (`glFinish()`)\n");
        sb.append("- **AO Min Clamp:** `").append(RenderingConfig.aoMinClamp).append("` | **Fixed Animation Time:** `").append(RenderingConfig.fixedAnimationTime).append("`\n");
        sb.append("- **M2–M5 Feature Toggles:** `sky=").append(RenderingConfig.m2StylizedSkyEnabled)
          .append("` | `clouds=").append(RenderingConfig.m2CloudsEnabled)
          .append("` | `fog=").append(RenderingConfig.m2AtmosphericFogEnabled)
          .append("` | `m3Var=").append(RenderingConfig.m3SurfaceVariationEnabled)
          .append("` | `m4Water=").append(RenderingConfig.m4StylizedWaterEnabled)
          .append("` | `m5Foliage=").append(RenderingConfig.m5FoliageEnabled).append("`\n");
        sb.append("- **GL Renderer:** `").append(glGetString(GL_RENDERER)).append("` (`").append(glGetString(GL_VERSION)).append("`)\n\n");

        sb.append("## Canonical Viewpoints & Frame Times\n\n");
        sb.append("| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |\n");
        sb.append("| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |\n");
        for (ShotStats s : stats) {
            sb.append(String.format(
                "| `%s` | `(%.1f, %.1f, %.1f)` | `%.1f° / %.1f°` | `%.0f` (`%.3f`) | `%.2f` | `%.2f` | `%.2f` | `%.2f` | `%d / %d` |\n",
                s.vp.id, s.vp.x, s.vp.y, s.vp.z, s.vp.yaw, s.vp.pitch, s.vp.timeTicks, s.sunDir.y,
                s.avgMs, s.p50Ms, s.p95Ms, s.maxMs, s.renderedChunks, s.loadedChunks
            ));
        }

        if (!reproLines.isEmpty()) {
            sb.append("\n## Reproducibility Check (Pass 2 vs Pass 1)\n\n");
            sb.append("| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |\n");
            sb.append("| :--- | :---: | :---: | :---: |\n");
            for (String line : reproLines) {
                sb.append(line).append('\n');
            }
            sb.append("\n*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*\n");
        }

        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void deleteDirectory(File dir) {
        if (!dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) deleteDirectory(c);
        }
        dir.delete();
    }
}
