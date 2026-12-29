package com.mcjournal.test;

import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.EngineConstants;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.client.*;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.terrain.SpawnLocator;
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
        boolean m6Suite = false;
        boolean m7Suite = false;
        boolean m8Suite = false;
        boolean v1Suite = false;
        boolean v2Suite = false;
        boolean v3Suite = false;
        boolean e3Suite = false;
        boolean e4Suite = false;
        boolean v5Suite = false;
        boolean e52bSuite = false;
        Boolean e5WeatherOverride = null;
        String weatherOverrideArg = null;
        int genVersion = WorldConfiguration.CURRENT_GENERATION_VERSION;
        int benchRuns = 1;
        float fixedAnimTime = 0.0f;
        Float aoOverride = null;
        Boolean m2SkyOverride = null;
        Boolean m2CloudsOverride = null;
        Boolean m2FogOverride = null;
        Boolean m3VariationOverride = null;
        Boolean m4WaterOverride = null;
        Boolean m5FoliageOverride = null;
        Boolean m6ShadowsOverride = null;
        Boolean m7BiomeOverride = null;
        Boolean m7SkyOverride = null;
        Boolean m8ParticlesOverride = null;
        Integer m8DensityOverride = null;
        Integer shadowResOverride = null;
        Float shadowDistOverride = null;
        Float shadowStrengthOverride = null;
        Integer shadowPcfOverride = null;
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
            } else if ("--m6-suite".equalsIgnoreCase(arg)) {
                m6Suite = true;
            } else if ("--m7-suite".equalsIgnoreCase(arg)) {
                m7Suite = true;
            } else if ("--m8-suite".equalsIgnoreCase(arg)) {
                m8Suite = true;
            } else if ("--v1-suite".equalsIgnoreCase(arg)) {
                v1Suite = true;
            } else if ("--v2-suite".equalsIgnoreCase(arg)) {
                v2Suite = true;
            } else if ("--v3-suite".equalsIgnoreCase(arg)) {
                v3Suite = true;
            } else if ("--e3-suite".equalsIgnoreCase(arg)) {
                e3Suite = true;
            } else if ("--e4-suite".equalsIgnoreCase(arg)) {
                e4Suite = true;
            } else if ("--v5-suite".equalsIgnoreCase(arg)) {
                v5Suite = true;
            } else if ("--e52b-suite".equalsIgnoreCase(arg)) {
                e52bSuite = true;
            } else if ("--e5-weather".equalsIgnoreCase(arg) && i + 1 < args.length) {
                e5WeatherOverride = parseToggle(args[++i], "--e5-weather");
            } else if ("--weather".equalsIgnoreCase(arg) && i + 1 < args.length) {
                weatherOverrideArg = args[++i];
            } else if ("--gen-version".equalsIgnoreCase(arg) && i + 1 < args.length) {
                genVersion = Math.max(1, Integer.parseInt(args[++i]));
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
            } else if ("--m6-shadows".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m6ShadowsOverride = parseToggle(args[++i], "--m6-shadows");
            } else if ("--m7-biome".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m7BiomeOverride = parseToggle(args[++i], "--m7-biome");
            } else if ("--m7-sky".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m7SkyOverride = parseToggle(args[++i], "--m7-sky");
            } else if ("--m8-particles".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m8ParticlesOverride = parseToggle(args[++i], "--m8-particles");
            } else if ("--m8-density".equalsIgnoreCase(arg) && i + 1 < args.length) {
                m8DensityOverride = Integer.parseInt(args[++i]);
            } else if ("--shadow-res".equalsIgnoreCase(arg) && i + 1 < args.length) {
                shadowResOverride = Integer.parseInt(args[++i]);
            } else if ("--shadow-dist".equalsIgnoreCase(arg) && i + 1 < args.length) {
                shadowDistOverride = Float.parseFloat(args[++i]);
            } else if ("--shadow-strength".equalsIgnoreCase(arg) && i + 1 < args.length) {
                shadowStrengthOverride = Float.parseFloat(args[++i]);
            } else if ("--shadow-pcf".equalsIgnoreCase(arg) && i + 1 < args.length) {
                shadowPcfOverride = Integer.parseInt(args[++i]);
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
        boolean prevM6Shadows = RenderingConfig.m6ShadowsEnabled;
        boolean prevM7Biome = RenderingConfig.m7BiomeAtmosphereEnabled;
        boolean prevM7Sky = RenderingConfig.m7SkyVisibilityEnabled;
        boolean prevM8Particles = RenderingConfig.m8AmbientParticlesEnabled;
        int prevM8Density = RenderingConfig.m8ParticleDensity;
        boolean prevE5Weather = RenderingConfig.e5WeatherAtmosphereEnabled;
        int prevShadowRes = RenderingConfig.m6ShadowResolution;
        float prevShadowDist = RenderingConfig.m6ShadowDistance;
        float prevShadowStrength = RenderingConfig.m6ShadowStrength;
        int prevShadowPcf = RenderingConfig.m6ShadowPcfMode;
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
        if (m6ShadowsOverride != null) {
            RenderingConfig.m6ShadowsEnabled = m6ShadowsOverride;
        }
        if (m7BiomeOverride != null) {
            RenderingConfig.m7BiomeAtmosphereEnabled = m7BiomeOverride;
        }
        if (m7SkyOverride != null) {
            RenderingConfig.m7SkyVisibilityEnabled = m7SkyOverride;
        }
        if (m8ParticlesOverride != null) {
            RenderingConfig.m8AmbientParticlesEnabled = m8ParticlesOverride;
        }
        if (m8DensityOverride != null) {
            RenderingConfig.m8ParticleDensity = m8DensityOverride;
        }
        if (e5WeatherOverride != null) {
            RenderingConfig.e5WeatherAtmosphereEnabled = e5WeatherOverride;
        }
        if (shadowResOverride != null) {
            RenderingConfig.m6ShadowResolution = shadowResOverride;
        }
        if (shadowDistOverride != null) {
            RenderingConfig.m6ShadowDistance = shadowDistOverride;
        }
        if (shadowStrengthOverride != null) {
            RenderingConfig.m6ShadowStrength = shadowStrengthOverride;
        }
        if (shadowPcfOverride != null) {
            RenderingConfig.m6ShadowPcfMode = shadowPcfOverride;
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
            + " | m6Shadows=" + RenderingConfig.m6ShadowsEnabled
            + " (res=" + RenderingConfig.m6ShadowResolution + ", dist=" + RenderingConfig.m6ShadowDistance
            + ", str=" + RenderingConfig.m6ShadowStrength + ", pcf=" + RenderingConfig.m6ShadowPcfMode + ")"
            + " | m7Biome=" + RenderingConfig.m7BiomeAtmosphereEnabled
            + " | m7Sky=" + RenderingConfig.m7SkyVisibilityEnabled
            + " | m8Particles=" + RenderingConfig.m8AmbientParticlesEnabled
            + "(den=" + RenderingConfig.m8ParticleDensity + ")"
            + " | e5Weather=" + RenderingConfig.e5WeatherAtmosphereEnabled
            + (weatherOverrideArg != null ? "(" + weatherOverrideArg + ")" : "")
            + " | genVersion=" + genVersion
            + " | benchRuns=" + benchRuns
            + (e52bSuite ? " | suite=E5.2b" : v5Suite ? " | suite=V5" : e4Suite ? " | suite=E4" : e3Suite ? " | suite=E3" : v3Suite ? " | suite=V3" : v2Suite ? " | suite=V2" : v1Suite ? " | suite=V1" : m8Suite ? " | suite=M8" : m7Suite ? " | suite=M7" : m6Suite ? " | suite=M6" : m5Suite ? " | suite=M5" : m4Suite ? " | suite=M4" : " | suite=canonical"));
        System.out.println("=========================================================================");

        // Discover viewpoints deterministically using TerrainGenerator
        List<Viewpoint> viewpoints = e52bSuite ? resolveE52bViewpoints()
            : v5Suite ? resolveV5Viewpoints()
            : e4Suite ? resolveE4Viewpoints()
            : e3Suite ? resolveE3Viewpoints()
            : v3Suite ? resolveV3Viewpoints()
            : v2Suite ? resolveV2Viewpoints()
            : v1Suite ? resolveV1Viewpoints()
            : m8Suite ? resolveM8Viewpoints()
            : m7Suite ? resolveM7Viewpoints()
            : m6Suite ? resolveM6ShadowViewpoints()
            : m5Suite ? resolveM5FoliageViewpoints()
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
            WorldSaveManager.SavedWorld versionOverride = null;
            if (genVersion != WorldConfiguration.CURRENT_GENERATION_VERSION) {
                WorldConfiguration vCfg = WorldConfiguration.createWithGenerationVersion(SEED, genVersion);
                SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(new TerrainGenerator(SEED, new WorldBounds(vCfg)), new WorldBounds(vCfg));
                versionOverride = new WorldSaveManager.SavedWorld();
                versionOverride.formatVersion = WorldSaveManager.FORMAT_VERSION;
                versionOverride.worldId = WorldSaveManager.createNewWorldId();
                versionOverride.name = TEMP_WORLD_NAME;
                versionOverride.biome = "Plains";
                versionOverride.seed = SEED;
                versionOverride.worldTime = 6000.0;
                versionOverride.playerX = sp.x() + 0.5f;
                versionOverride.playerY = (float) sp.y();
                versionOverride.playerZ = sp.z() + 0.5f;
                versionOverride.worldWidth = vCfg.width();
                versionOverride.worldDepth = vCfg.depth();
                versionOverride.worldHeight = vCfg.height();
                versionOverride.generationVersion = genVersion;
                versionOverride.boundaryType = vCfg.boundaryType().name();
                versionOverride.spawnX = sp.x();
                versionOverride.spawnY = sp.y();
                versionOverride.spawnZ = sp.z();
                versionOverride.isLegacy = false;
            }
            session.enterWorld(SEED, TEMP_WORLD_NAME, "Plains", versionOverride, player, camera, renderer.getChunkRenderer(), settings, timeSystem);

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
            if (v2Suite) {
                placeV2MaterialShowcase(cm, viewpoints.get(1));
                cm.processGpuUploads(renderer.getChunkRenderer());
                while (cm.hasPendingUploads()) {
                    cm.processGpuUploads(renderer.getChunkRenderer());
                }
            }
            if (m6Suite) {
                placeM6ContactTestStructure(cm, viewpoints.get(6));
                cm.processGpuUploads(renderer.getChunkRenderer());
                while (cm.hasPendingUploads()) {
                    cm.processGpuUploads(renderer.getChunkRenderer());
                }
            }
            if (m7Suite) {
                placeM7CaveEntranceCutawayIfNeeded(cm, viewpoints.get(5));
                cm.processGpuUploads(renderer.getChunkRenderer());
                while (cm.hasPendingUploads()) {
                    cm.processGpuUploads(renderer.getChunkRenderer());
                }
            }
            System.out.println("  [PRELOAD] Total loaded chunks: " + cm.getLoadedChunkCount());

            // Capture Run 1 (primary baseline / milestone output)
            List<ShotStats> stats = new ArrayList<>();
            Map<String, BufferedImage> run1Images = new LinkedHashMap<>();

            for (Viewpoint vp : viewpoints) {
                com.mcjournal.world.environment.WeatherEvalContext wCtx = resolveWeatherContext(weatherOverrideArg, vp.id, e52bSuite);
                renderer.setWeatherEvalContext(wCtx);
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
            RenderingConfig.m6ShadowsEnabled = prevM6Shadows;
            RenderingConfig.m7BiomeAtmosphereEnabled = prevM7Biome;
            RenderingConfig.m7SkyVisibilityEnabled = prevM7Sky;
            RenderingConfig.m8AmbientParticlesEnabled = prevM8Particles;
            RenderingConfig.m8ParticleDensity = prevM8Density;
            RenderingConfig.e5WeatherAtmosphereEnabled = prevE5Weather;
            RenderingConfig.m6ShadowResolution = prevShadowRes;
            RenderingConfig.m6ShadowDistance = prevShadowDist;
            RenderingConfig.m6ShadowStrength = prevShadowStrength;
            RenderingConfig.m6ShadowPcfMode = prevShadowPcf;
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

    private static List<Viewpoint> resolveM6ShadowViewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        int[] mtn = findHighestSlopeSpot(gen, bs, cx0, cz0, 1000);
        int mtnStandY = Math.max(TerrainGenerator.SEA_LEVEL + 12, gen.computeHeight(mtn[0], mtn[1]) + 10);
        float mtnYaw = yawToward(mtn[2] - mtn[0], mtn[3] - mtn[1]);

        // Structure contact-shadow test pavilion anchored on dry flat land well away from m6_01/m6_06
        int[] structSpot = findFlatDrySpot(gen, bs, plains[0] + 96, plains[1] - 96, 420);
        int sx = structSpot[0];
        int sz = structSpot[1];
        int sy = Math.max(TerrainGenerator.SEA_LEVEL + 2, gen.computeHeight(sx, sz));
        // Stand diagonally south-west looking across sunlit pavilion, pillar, leaf pergola, and cast ground shadows
        float structCamX = sx - 10.5f;
        float structCamZ = sz + 12.5f;
        int structCamGround = Math.max(sy, gen.computeHeight((int) Math.floor(structCamX), (int) Math.floor(structCamZ)));
        float structCamY = structCamGround + 5.8f;
        float structYaw = yawToward((sx + 2.2f) - structCamX, (sz + 0.5f) - structCamZ);

        // Land/tree-rich overlooks for dramatic long golden sunset & sunrise shadows
        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11450.0); // sunY ~ 0.17 (full shadowFade, golden long shadows)
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        int[] sunsetSpot = findLandShadowSpot(gen, bs, cx0, cz0, 750, -sunsetDir.x, -sunsetDir.z);
        int sunsetY = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(sunsetSpot[0], sunsetSpot[1]) + 8);
        // Look slightly perpendicular/across the sun direction so long tree/hill shadows stretch diagonally across frame
        float sunsetYaw = yawToward(-sunsetDir.z * 0.7f - sunsetDir.x * 0.7f, sunsetDir.x * 0.7f - sunsetDir.z * 0.7f);

        tmpTime.setWorldTimeTicks(520.0); // sunY ~ 0.16 (crisp early morning sunrise shadows)
        tmpTime.update(0.0, true, true);
        Vector3f sunriseDir = new Vector3f(tmpTime.getSunDir());
        int[] sunriseSpot = findLandShadowSpot(gen, bs, cx0, cz0, 750, -sunriseDir.x, -sunriseDir.z);
        int sunriseY = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(sunriseSpot[0], sunriseSpot[1]) + 8);
        float sunriseYaw = yawToward(sunriseDir.z * 0.7f - sunriseDir.x * 0.7f, -sunriseDir.x * 0.7f - sunriseDir.z * 0.7f);

        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);

        // Find a natural exposed cliff overhang / cave entrance with unobstructed open-air sightline
        int[] overhang = findOverhangSpot(gen, cx0, cz0, 720);

        return List.of(
            new Viewpoint("m6_01_plains_noon", "Open plains at high noon (acne & shadow contact check)",
                plains[0] + 0.5f, plainsY + 6.0f, plains[1] + 0.5f, 35.0f, 10.0f, 6000.0),
            new Viewpoint("m6_02_forest_shadows", "Forest canopy casting perforated shadows (mid-morning sun)",
                forest[0] + 0.5f, forestY + 5.5f, forest[1] + 0.5f, 120.0f, 12.0f, 3200.0),
            new Viewpoint("m6_03_mountain_terrain", "Mountain ridges with angled directional cross-lighting",
                mtn[0] + 0.5f, mtnStandY, mtn[1] + 0.5f, mtnYaw, -2.0f, 3600.0),
            new Viewpoint("m6_04_sunset_long", "Golden sunset with long directional terrain/tree shadows (tick 11450)",
                sunsetSpot[0] + 0.5f, sunsetY, sunsetSpot[1] + 0.5f, sunsetYaw, 11.0f, 11450.0),
            new Viewpoint("m6_05_sunrise", "Early sunrise with warm directional terrain/tree shadows (tick 520)",
                sunriseSpot[0] + 0.5f, sunriseY, sunriseSpot[1] + 0.5f, sunriseYaw, 11.0f, 520.0),
            new Viewpoint("m6_06_night_atmosphere", "Night moonlit scene confirming zero daytime sun shadows",
                plains[0] + 0.5f, plainsY + 4.0f, plains[1] + 0.5f, nightYaw, -18.0f, 22200.0),
            new Viewpoint("m6_07_structure_contact", "Harness pavilion: stone plinth, pillars, roof overhang & leaf pergola",
                structCamX, structCamY, structCamZ, structYaw, 15.0f, 3200.0),
            new Viewpoint("m6_08_overhang_cave", "Natural terrain overhang/cave shadow transition",
                overhang[0] + 0.5f, overhang[1] + 0.5f, overhang[2] + 0.5f, overhang[3], 6.0f, 4500.0)
        );
    }

    private static List<Viewpoint> resolveV1Viewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        int[] desert = findBiomeSpot(gen, bs, "desert", cx0, cz0, 1000, 16, TerrainGenerator.SEA_LEVEL + 2, 90);
        int desertY = gen.computeHeight(desert[0], desert[1]);

        int[] mtn = findHighestSlopeSpot(gen, bs, cx0, cz0, 1000);
        int mtnGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(mtn[0], mtn[1]));
        float mtnYaw = yawToward(mtn[2] - mtn[0], mtn[3] - mtn[1]);

        // Deterministic canopy underside look inside V2 forest (shared coords across genVersion 1 & 2)
        TerrainGenerator genV2 = new TerrainGenerator(SEED, new WorldBounds(WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.VEGETATION_GENERATION_VERSION)));
        int[] canopy = findDenseCanopySpot(genV2, forest[0], forest[1]);

        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11450.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);

        return List.of(
            new Viewpoint("v1_01_plains_meadow", "Plains meadow (oak/birch & wildflowers)",
                plains[0] + 0.5f, plainsY + 5.5f, plains[1] + 0.5f, 35.0f, 10.0f, 6000.0),
            new Viewpoint("v1_02_forest_canopy", "Forest multi-species canopies & ferns",
                forest[0] + 0.5f, forestY + 12.0f, forest[1] + 0.5f, 120.0f, 16.0f, 5200.0),
            new Viewpoint("v1_03_canopy_underside", "Under canopy looking up at branches & AO",
                canopy[0] + 0.5f, canopy[1] + 1.0f, canopy[2] + 0.5f, 45.0f, -28.0f, 5500.0),
            new Viewpoint("v1_04_mountain_spruce", "Mountain slopes with alpine spruce",
                mtn[0] + 0.5f, mtnGroundY + 10.0f, mtn[1] + 0.5f, mtnYaw, 6.0f, 6500.0),
            new Viewpoint("v1_05_desert_scrub", "Desert dunes with sparse dead bushes",
                desert[0] + 0.5f, desertY + 4.5f, desert[1] + 0.5f, 25.0f, 12.0f, 6000.0),
            new Viewpoint("v1_06_sunset_backlight", "Forest edge sunset translucency & cast shadows",
                forest[0] + 0.5f, forestY + 6.5f, forest[1] + 0.5f, sunsetYaw, -2.0f, 11450.0)
        );
    }

    private static List<Viewpoint> resolveV2Viewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        int[] mtn = findHighestSlopeSpot(gen, bs, cx0, cz0, 1000);
        int mtnStandY = Math.max(TerrainGenerator.SEA_LEVEL + 12, gen.computeHeight(mtn[0], mtn[1]) + 10);
        float mtnYaw = yawToward(mtn[2] - mtn[0], mtn[3] - mtn[1]);

        int[] trans = findBiomeTransitionSpot(gen, bs, cx0, cz0, 950, false);
        int transGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 4, gen.computeHeight(trans[0], trans[1]));

        // Dedicated V2 material gallery placed on flat dry land well away from plains/forest spots
        int[] showSpot = findFlatDrySpot(gen, bs, plains[0] + 96, plains[1] - 96, 420);
        int sx = showSpot[0];
        int sz = showSpot[1];
        int sy = Math.max(TerrainGenerator.SEA_LEVEL + 2, gen.computeHeight(sx, sz));
        float showCamX = sx + 5.5f;
        float showCamY = sy + 4.4f;
        float showCamZ = sz + 11.2f;
        float showYaw = yawToward((sx + 5.5f) - showCamX, (sz + 1.0f) - showCamZ);

        // Locate a clear Birch log inside V2 forest so oak/birch shot displays both species cleanly
        TerrainGenerator genV2 = new TerrainGenerator(SEED, new WorldBounds(WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.VEGETATION_GENERATION_VERSION)));
        int[] birchSpot = findTreeLogSpot(genV2, forest[0], forest[1], com.mcjournal.block.Blocks.BIRCH_LOG);
        int[] spruceSpot = findTreeLogSpot(genV2, forest[0], forest[1], com.mcjournal.block.Blocks.SPRUCE_LOG);

        return List.of(
            new Viewpoint("v2_01_grass_dirt_transition", "Grass terrain, drooping side fringes & dirt slope transitions",
                trans[0] + 0.5f, transGroundY + 5.5f, trans[1] + 0.5f, yawToward(trans[2] - trans[0], trans[3] - trans[1]), 18.0f, 5600.0),
            new Viewpoint("v2_02_material_showcase", "Close-up gallery: terrain, stone family, log axes/caps, leaves & flora",
                showCamX, showCamY, showCamZ, showYaw, 15.0f, 4800.0),
            new Viewpoint("v2_03_stone_formation", "Mountain stone cliffs, andesite & diorite cohesion",
                mtn[0] + 0.5f, mtnStandY, mtn[1] + 0.5f, mtnYaw, -2.0f, 5400.0),
            new Viewpoint("v2_04_oak_birch_trees", "Oak & birch bark, foliage & grass ground transition",
                birchSpot[0] - 6.5f, birchSpot[1] + 3.2f, birchSpot[2] + 7.5f, yawToward(6.5f, -7.5f), 2.0f, 5200.0),
            new Viewpoint("v2_05_spruce_darkoak_trees", "Spruce & dark oak bark, dense canopies & cutout flora",
                spruceSpot[0] - 8.5f, spruceSpot[1] + 4.5f, spruceSpot[2] + 9.5f, yawToward(8.5f, -9.5f), -2.0f, 5200.0),
            new Viewpoint("v2_06_biome_transition", "Biome transition, transparent/cutout vegetation & distant tiling",
                plains[0] + 0.5f, plainsY + 6.5f, plains[1] + 0.5f, 35.0f, 10.0f, 6000.0)
        );
    }

    private static int[] findTreeLogSpot(TerrainGenerator gen, int anchorX, int anchorZ, com.mcjournal.block.BlockType logType) {
        int acx = Math.floorDiv(anchorX, 16);
        int acz = Math.floorDiv(anchorZ, 16);
        for (int r = 0; r <= 5; r++) {
            for (int cz = acz - r; cz <= acz + r; cz++) {
                for (int cx = acx - r; cx <= acx + r; cx++) {
                    if (Math.abs(cx - acx) != r && Math.abs(cz - acz) != r) continue;
                    com.mcjournal.Chunk ch = gen.generateChunk(cx, cz);
                    for (int lz = 2; lz <= 13; lz++) {
                        for (int lx = 2; lx <= 13; lx++) {
                            int wx = cx * 16 + lx;
                            int wz = cz * 16 + lz;
                            int surf = gen.computeHeight(wx, wz);
                            if (surf < TerrainGenerator.SEA_LEVEL + 2 || surf > 105) continue;
                            if (ch.getBlockState(lx, surf + 2, lz).is(logType)) {
                                return new int[]{wx, surf + 1, wz};
                            }
                        }
                    }
                }
            }
        }
        return new int[]{anchorX, gen.computeHeight(anchorX, anchorZ) + 1, anchorZ};
    }

    /**
     * Discovers canonical V3 large-scale terrain viewpoints (seed 20261223):
     * mountain range panorama, massif summit, gradual foothills, valley/pass corridor,
     * interior winding river, and high aerial terrain overview.
     */
    private static List<Viewpoint> resolveV3Viewpoints() {
        WorldBounds v3Bounds = new WorldBounds(
            WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.TERRAIN_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(SEED, v3Bounds);

        // 1. Locate highest interior massif summit (away from world borders)
        int peakX = 1250, peakZ = 1250, peakH = -1;
        for (int wx = 320; wx <= 2180; wx += 16) {
            for (int wz = 320; wz <= 2180; wz += 16) {
                int h = gen.computeHeight(wx, wz);
                if (h > peakH) {
                    peakH = h;
                    peakX = wx;
                    peakZ = wz;
                }
            }
        }
        // Refine peak within +-16 blocks
        for (int dx = -16; dx <= 16; dx += 2) {
            for (int dz = -16; dz <= 16; dz += 2) {
                int h = gen.computeHeight(peakX + dx, peakZ + dz);
                if (h > peakH) {
                    peakH = h;
                    peakX += dx;
                    peakZ += dz;
                }
            }
        }

        // 2. Find open low-to-mid vantage ~150..200 blocks from peak for sweeping mountain range panorama
        int vistaX = peakX + 160, vistaZ = peakZ, vistaH = Integer.MAX_VALUE;
        for (int a = 0; a < 32; a++) {
            double ang = a * (Math.PI * 2.0 / 32.0);
            for (int r = 135; r <= 195; r += 20) {
                int cx = Math.clamp((int) Math.round(peakX + Math.cos(ang) * r), 260, 2240);
                int cz = Math.clamp((int) Math.round(peakZ + Math.sin(ang) * r), 260, 2240);
                int h = gen.computeHeight(cx, cz);
                if (h < vistaH) {
                    vistaH = h;
                    vistaX = cx;
                    vistaZ = cz;
                }
            }
        }
        float rangeYaw = yawToward(peakX - vistaX, peakZ - vistaZ);
        float rangeCamY = Math.max(vistaH + 28.0f, peakH - 65.0f);

        // 3. Find gradual foothill transition (elevation 76..98 with clear view uphill toward peak)
        int footX = vistaX, footZ = vistaZ, footH = vistaH;
        double bestFootScore = Double.MAX_VALUE;
        for (int a = 0; a < 24; a++) {
            double ang = a * (Math.PI * 2.0 / 24.0);
            for (int r = 150; r <= 290; r += 20) {
                int cx = Math.clamp((int) Math.round(peakX + Math.cos(ang) * r), 260, 2240);
                int cz = Math.clamp((int) Math.round(peakZ + Math.sin(ang) * r), 260, 2240);
                int h = gen.computeHeight(cx, cz);
                if (h >= 72 && h <= 100) {
                    // Check uphill slope 40 blocks toward peak isn't blocking camera immediately
                    int aheadX = (int) Math.round(cx + (peakX - cx) * (35.0 / r));
                    int aheadZ = (int) Math.round(cz + (peakZ - cz) * (35.0 / r));
                    if (gen.computeHeight(aheadX, aheadZ) - h > 16) continue;
                    double score = Math.abs(h - 84.0);
                    if (score < bestFootScore) {
                        bestFootScore = score;
                        footX = cx;
                        footZ = cz;
                        footH = h;
                    }
                }
            }
        }
        float footYaw = yawToward(peakX - footX, peakZ - footZ);

        // 4. Find interior valley/pass within mountain massif (aiming along the valley corridor)
        int valX = peakX, valZ = peakZ, valH = peakH;
        double bestValScore = -1.0;
        for (int wx = 320; wx <= 2180; wx += 24) {
            for (int wz = 320; wz <= 2180; wz += 24) {
                var d = gen.sampleDetailV3(wx, wz);
                if (d.regionalMassif() >= 0.45 && (d.valleyDepth() >= 16.0 || d.passMultiplier() <= 0.58)) {
                    double score = d.valleyDepth() + (1.0 - d.passMultiplier()) * 40.0;
                    if (score > bestValScore) {
                        bestValScore = score;
                        valX = wx;
                        valZ = wz;
                        valH = gen.computeHeight(wx, wz);
                    }
                }
            }
        }
        // Aim valley camera toward a clear corridor ~60 blocks out where terrain stays low while flanks rise
        int lookValX = valX + 60, lookValZ = valZ, bestCorridorH = Integer.MAX_VALUE;
        for (int a = 0; a < 16; a++) {
            double ang = a * (Math.PI * 2.0 / 16.0);
            int tx = Math.clamp((int) Math.round(valX + Math.cos(ang) * 56.0), 260, 2240);
            int tz = Math.clamp((int) Math.round(valZ + Math.sin(ang) * 56.0), 260, 2240);
            int h = gen.computeHeight(tx, tz);
            if (h < bestCorridorH) {
                bestCorridorH = h;
                lookValX = tx;
                lookValZ = tz;
            }
        }
        float valYaw = yawToward(lookValX - valX, lookValZ - valZ);

        // 5. Find scenic INLAND river channel (strictly non-ocean biome with dry grassy banks on BOTH sides)
        int rivX = 1250, rivZ = 1250;
        double bestRivScore = Double.MAX_VALUE;
        for (int wx = 320; wx <= 2180; wx += 16) {
            for (int wz = 320; wz <= 2180; wz += 16) {
                var climate = gen.getClimateSampler().sample(wx, wz);
                if (climate.continentalness() < 0.08) continue;
                var biome = gen.getBiomeSampler().getBiome(climate);
                if ("ocean".equals(biome.getId())) continue;
                var d = gen.sampleDetailV3(wx, wz);
                if (!d.insideRiverChannel() || d.riverStrength() < 0.70) continue;
                if (gen.computeHeight(wx, wz) > TerrainGenerator.SEA_LEVEL - 3) continue;

                // Confirm dry banks (>= SEA_LEVEL + 2) exist on opposite sides within 28 blocks
                int drySides = 0;
                int[][] card = {{26, 0}, {-26, 0}, {0, 26}, {0, -26}};
                for (int[] c : card) {
                    if (gen.computeHeight(wx + c[0], wz + c[1]) >= TerrainGenerator.SEA_LEVEL + 2) {
                        drySides++;
                    }
                }
                if (drySides < 2) continue;

                double score = d.riverChannelDistance() * 1000.0 + Math.abs(drySides - 2) * 5.0;
                if (score < bestRivScore) {
                    bestRivScore = score;
                    rivX = wx;
                    rivZ = wz;
                }
            }
        }
        // Orient river camera downstream along neighboring river channel column
        int rivNextX = rivX + 24, rivNextZ = rivZ;
        for (int a = 0; a < 24; a++) {
            double ang = a * (Math.PI * 2.0 / 24.0);
            int tx = Math.clamp((int) Math.round(rivX + Math.cos(ang) * 40.0), 300, 2200);
            int tz = Math.clamp((int) Math.round(rivZ + Math.sin(ang) * 40.0), 300, 2200);
            if (gen.computeHeight(tx, tz) <= TerrainGenerator.SEA_LEVEL - 2 && gen.sampleDetailV3(tx, tz).insideRiverChannel()) {
                rivNextX = tx;
                rivNextZ = tz;
                break;
            }
        }
        float rivYaw = yawToward(rivNextX - rivX, rivNextZ - rivZ);

        // 6. Summit flank overlook looking slightly across connected ridge & valley
        float summitCamX = peakX + (float) Math.cos(Math.toRadians(rangeYaw + 110.0)) * 92.0f;
        float summitCamZ = peakZ + (float) Math.sin(Math.toRadians(rangeYaw + 110.0)) * 92.0f;
        float summitYaw = yawToward(peakX - summitCamX, peakZ - summitCamZ);

        return List.of(
            new Viewpoint("v3_01_mountain_range", "Sweeping V3 mountain range & connected ridgeline (peak Y=" + peakH + ")",
                vistaX + 0.5f, rangeCamY, vistaZ + 0.5f, rangeYaw, 4.0f, 4600.0),
            new Viewpoint("v3_02_massif_summit", "Broad massif summit & rocky alpine strata (peak Y=" + peakH + ")",
                summitCamX, peakH + 12.0f, summitCamZ, summitYaw, 8.0f, 4200.0),
            new Viewpoint("v3_03_foothills_transition", "Gradual foothills rising into upper mountain slopes",
                footX + 0.5f, footH + 18.0f, footZ + 0.5f, footYaw, -4.0f, 5200.0),
            new Viewpoint("v3_04_valley_pass", "Deep alpine valley & mountain pass flanked by ridges",
                valX + 0.5f, valH + 26.0f, valZ + 0.5f, valYaw, 8.0f, 5000.0),
            new Viewpoint("v3_05_interior_river", "Winding interior river meandering through lowlands",
                rivX + 0.5f, TerrainGenerator.SEA_LEVEL + 18.0f, rivZ + 0.5f, rivYaw, 18.0f, 5800.0),
            new Viewpoint("v3_06_aerial_overview", "High aerial overview of mountain massif & breadth",
                vistaX + 0.5f, Math.max(peakH + 58.0f, 224.0f), vistaZ + 0.5f, rangeYaw, 26.0f, 4800.0)
        );
    }

    /**
     * Discovers representative E3 biome & elevation-ecology viewpoints (seed 20261223):
     * Skyreach snowline/peaks, Mirror Tarn alpine glacier basin, Static Moor/Stormwood uplands,
     * Lantern Valley meadow, Driftcoast shoreline, and Dawnfield/Bloomgrove lowlands.
     */
    private static List<Viewpoint> resolveE3Viewpoints() {
        WorldBounds v3Bounds = new WorldBounds(
            WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.TERRAIN_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(SEED, v3Bounds);

        int[] skySpot = findE3BiomeSpot(gen, "mountains", 160, 230, 1250, 1250);
        int skyH = gen.computeHeight(skySpot[0], skySpot[1]);
        int[] skyLook = findHigherOrLowerLook(gen, skySpot[0], skySpot[1], true, 64);

        int[] tarnSpot = findE3BiomeSpot(gen, "mirror_tarn", 60, 185, 1250, 1250);
        int tarnH = gen.computeHeight(tarnSpot[0], tarnSpot[1]);

        int[] moorSpot = findE3BiomeSpot(gen, "static_moor", 74, 124, 1250, 1250);
        int moorH = gen.computeHeight(moorSpot[0], moorSpot[1]);

        int[] stormSpot = findE3BiomeSpot(gen, "stormwood", 68, 120, 1250, 1250);
        int stormH = gen.computeHeight(stormSpot[0], stormSpot[1]);

        int[] valleySpot = findE3BiomeSpot(gen, "lantern_valley", 64, 96, 1250, 1250);
        int valleyH = gen.computeHeight(valleySpot[0], valleySpot[1]);

        int[] coastSpot = findE3BiomeSpot(gen, "driftcoast", 62, 76, 1250, 1250);
        int coastH = gen.computeHeight(coastSpot[0], coastSpot[1]);

        // Stand on the open lower vantage looking uphill toward the snow-capped Skyreach peak
        float skyCamX = skyLook[0] + (skyLook[0] - skySpot[0]) * 0.45f;
        float skyCamZ = skyLook[1] + (skyLook[1] - skySpot[1]) * 0.45f;
        float skyYaw = yawToward(skySpot[0] - skyCamX, skySpot[1] - skyCamZ);

        return List.of(
            new Viewpoint("e3_01_skyreach_snowline", "Skyreach snow-capped peak, scree band & rock ribs (Y=" + skyH + ")",
                skyCamX + 0.5f, Math.max(skyH - 22.0f, 130.0f), skyCamZ + 0.5f, skyYaw, -6.0f, 4600.0),
            new Viewpoint("e3_02_mirror_tarn", "Mirror Tarn cold alpine basin & glacial surface (Y=" + tarnH + ")",
                tarnSpot[0] + 0.5f, tarnH + 22.0f, tarnSpot[1] + 0.5f, 35.0f, 16.0f, 4800.0),
            new Viewpoint("e3_03_static_moor", "Static Moor mossy windswept uplands & coarse dirt (Y=" + moorH + ")",
                moorSpot[0] + 0.5f, moorH + 12.0f, moorSpot[1] + 0.5f, 120.0f, 12.0f, 5200.0),
            new Viewpoint("e3_04_stormwood", "Stormwood cool misty spruce & dark-oak woodland (Y=" + stormH + ")",
                stormSpot[0] + 0.5f, stormH + 15.0f, stormSpot[1] + 0.5f, 210.0f, 14.0f, 5400.0),
            new Viewpoint("e3_05_lantern_valley", "Lantern Valley warm sheltered meadows & groves (Y=" + valleyH + ")",
                valleySpot[0] + 0.5f, valleyH + 12.0f, valleySpot[1] + 0.5f, 45.0f, 10.0f, 5600.0),
            new Viewpoint("e3_06_driftcoast", "Driftcoast sandy coastal transition zone (Y=" + coastH + ")",
                coastSpot[0] + 0.5f, Math.max(coastH, TerrainGenerator.SEA_LEVEL) + 14.0f, coastSpot[1] + 0.5f, 160.0f, 14.0f, 5800.0)
        );
    }

    private static com.mcjournal.world.environment.WeatherEvalContext resolveWeatherContext(
            String cliWeather, String vpId, boolean e52bSuite) {
        String key = (cliWeather != null && !cliWeather.isBlank()) ? cliWeather.trim().toLowerCase(java.util.Locale.ROOT) : null;
        if (key == null && e52bSuite) {
            if (vpId.contains("_clear")) key = "clear";
            else if (vpId.contains("_overcast")) key = "overcast";
            else if (vpId.contains("_storm")) key = "storm";
            else if (vpId.contains("_lightning")) key = "lightning";
            else if (vpId.contains("_mist") || vpId.contains("valley")) key = "mist";
            else if (vpId.contains("mountain")) key = "overcast";
        }
        if (key == null || "natural".equals(key)) return com.mcjournal.world.environment.WeatherEvalContext.NATURAL;
        return switch (key) {
            case "clear" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.CLEAR);
            case "partly" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.PARTLY_CLOUDY);
            case "overcast" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.OVERCAST);
            case "mist" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.MIST);
            case "rain" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.RAIN);
            case "snow" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.SNOW);
            case "storm" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.STORM);
            case "lightning" -> com.mcjournal.world.environment.WeatherEvalContext.ofOverride(com.mcjournal.world.environment.WeatherOverride.LIGHTNING);
            default -> com.mcjournal.world.environment.WeatherEvalContext.NATURAL;
        };
    }

    /**
     * E5.2b dynamic atmosphere verification suite (V5 world):
     * clear, overcast, storm clouds, lightning, sunset (clear/overcast), night (clear/overcast),
     * cave under lightning, underwater under storm, mountain haze, valley mist, and water reflection sync.
     */
    private static List<Viewpoint> resolveE52bViewpoints() {
        WorldBounds v5Bounds = new WorldBounds(
            WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(SEED, v5Bounds);

        int[] plainsSpot = findE4BiomeInteriorSpot(gen, "plains", 64, 80, 0.0);
        int plainsH = gen.computeHeight(plainsSpot[0], plainsSpot[1]);
        float plainsYaw = yawTowardBiomeCenter(gen, "plains", plainsSpot[0], plainsSpot[1], 64);

        int[] oceanSpot = findE4BiomeInteriorSpot(gen, "ocean", 40, 60, 0.0);
        float oceanYaw = yawTowardBiomeCenter(gen, "driftcoast", oceanSpot[0], oceanSpot[1], 64);
        int[] deepOceanSpot = findE4BiomeInteriorSpot(gen, "ocean", 32, TerrainGenerator.SEA_LEVEL - 8, 0.0);

        int[] skyPeak = findE3BiomeSpot(gen, "mountains", 150, 225, 1250, 1250);
        int[] skyBase = findHigherOrLowerLook(gen, skyPeak[0], skyPeak[1], true, 120);
        int skyBaseH = gen.computeHeight(skyBase[0], skyBase[1]);
        float skyYaw = yawToward(skyPeak[0] - skyBase[0], skyPeak[1] - skyBase[1]);

        int[] valleySpot = findE4BiomeInteriorSpot(gen, "lantern_valley", 64, 92, 0.0);
        int valleyH = gen.computeHeight(valleySpot[0], valleySpot[1]);
        float valleyYaw = yawTowardBiomeCenter(gen, "lantern_valley", valleySpot[0], valleySpot[1], 48);

        int[] deepCave = findDeepCaveSpot(gen, EngineConstants.DEFAULT_SPAWN_X, EngineConstants.DEFAULT_SPAWN_Z, 480);

        return List.of(
            new Viewpoint("e52b_01_clear_plains", "E5.2b Clear plains & sky",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -12.0f, 5200.0),
            new Viewpoint("e52b_02_overcast_plains", "E5.2b Overcast plains & sky",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -12.0f, 5200.0),
            new Viewpoint("e52b_03_storm_clouds", "E5.2b Storm cloud deck",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -12.0f, 5200.0),
            new Viewpoint("e52b_04_lightning_open", "E5.2b Distant lightning flash (open)",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -12.0f, 5200.0),
            new Viewpoint("e52b_05_sunset_clear", "E5.2b Sunset clear",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -6.0f, 12150.0),
            new Viewpoint("e52b_06_sunset_overcast", "E5.2b Sunset overcast",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -6.0f, 12150.0),
            new Viewpoint("e52b_07_night_clear", "E5.2b Night clear stars & Milky Way",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -18.0f, 18000.0),
            new Viewpoint("e52b_08_night_overcast", "E5.2b Night overcast veiled sky",
                plainsSpot[0] + 0.5f, plainsH + 10.0f, plainsSpot[1] + 0.5f, plainsYaw, -18.0f, 18000.0),
            new Viewpoint("e52b_09_cave_lightning", "E5.2b Deep cave under lightning (must stay dark)",
                deepCave[0] + 0.5f, deepCave[1] + 1.6f, deepCave[2] + 0.5f, deepCave[3], 4.0f, 5200.0),
            new Viewpoint("e52b_10_underwater_storm", "E5.2b Underwater under storm (fog preserved)",
                deepOceanSpot[0] + 0.5f, TerrainGenerator.SEA_LEVEL - 3.0f, deepOceanSpot[1] + 0.5f, oceanYaw, 6.0f, 5200.0),
            new Viewpoint("e52b_11_mountain_haze", "E5.2b Mountain alpine haze (overcast)",
                skyBase[0] + 0.5f, Math.max(skyBaseH, 88) + 28.0f, skyBase[1] + 0.5f, skyYaw, 4.0f, 4700.0),
            new Viewpoint("e52b_12_valley_mist", "E5.2b Lantern Valley low mist",
                valleySpot[0] + 0.5f, valleyH + 11.0f, valleySpot[1] + 0.5f, valleyYaw, 10.0f, 5600.0),
            new Viewpoint("e52b_13_water_clear", "E5.2b Ocean water reflection (clear)",
                oceanSpot[0] + 0.5f, TerrainGenerator.SEA_LEVEL + 16.0f, oceanSpot[1] + 0.5f, oceanYaw, 10.0f, 5300.0),
            new Viewpoint("e52b_14_water_overcast", "E5.2b Ocean water reflection (overcast)",
                oceanSpot[0] + 0.5f, TerrainGenerator.SEA_LEVEL + 16.0f, oceanSpot[1] + 0.5f, oceanYaw, 10.0f, 5300.0)
        );
    }

    /**
     * V5 Phase 2 canonical viewpoints (V5 generationVersion=5):
     * Broad plains, forest clearing & interior, Stormwood, Lantern Valley, Static Moor,
     * Mirror Tarn, Skyreach timberline, Driftcoast, Ocean coastline, Arid Dunes, and world edge.
     */
    private static List<Viewpoint> resolveV5Viewpoints() {
        WorldBounds v5Bounds = new WorldBounds(
            WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(SEED, v5Bounds);
        com.mcjournal.world.terrain.FloraEcologyModel eco = gen.getFloraEcologyModel();

        int[] plainsSpot = findE4BiomeInteriorSpot(gen, "plains", 64, 80, 0.0);
        int plainsH = gen.computeHeight(plainsSpot[0], plainsSpot[1]);
        float plainsYaw = yawTowardBiomeCenter(gen, "plains", plainsSpot[0], plainsSpot[1], 64);

        int[] forestClearSpot = findE4ForestSpot(gen, eco, "forest", true);
        int forestClearH = gen.computeHeight(forestClearSpot[0], forestClearSpot[1]);
        float forestClearYaw = yawTowardHigherClearing(gen, eco, "forest", forestClearSpot[0], forestClearSpot[1], false);

        int[] forestIntSpot = findE4ForestSpot(gen, eco, "forest", false);
        int forestIntH = gen.computeHeight(forestIntSpot[0], forestIntSpot[1]);
        float forestIntYaw = yawTowardHigherClearing(gen, eco, "forest", forestIntSpot[0], forestIntSpot[1], false);

        int[] stormSpot = findE4ForestSpot(gen, eco, "stormwood", false);
        int stormH = gen.computeHeight(stormSpot[0], stormSpot[1]);
        float stormYaw = yawTowardBiomeCenter(gen, "stormwood", stormSpot[0], stormSpot[1], 48);

        int[] valleySpot = findE4BiomeInteriorSpot(gen, "lantern_valley", 64, 92, 0.0);
        int valleyH = gen.computeHeight(valleySpot[0], valleySpot[1]);
        float valleyYaw = yawTowardBiomeCenter(gen, "lantern_valley", valleySpot[0], valleySpot[1], 48);

        int[] moorSpot = findE4BiomeInteriorSpot(gen, "static_moor", 76, 110, 0.0);
        int moorH = gen.computeHeight(moorSpot[0], moorSpot[1]);
        float moorYaw = yawTowardBiomeCenter(gen, "static_moor", moorSpot[0], moorSpot[1], 48);

        int[] tarnSpot = findE4BiomeInteriorSpot(gen, "mirror_tarn", 66, 128, 0.0);
        int tarnH = gen.computeHeight(tarnSpot[0], tarnSpot[1]);
        float tarnYaw = yawTowardBiomeCenter(gen, "mirror_tarn", tarnSpot[0], tarnSpot[1], 40);

        int[] skyPeak = findE3BiomeSpot(gen, "mountains", 150, 225, 1250, 1250);
        int[] skyBase = findHigherOrLowerLook(gen, skyPeak[0], skyPeak[1], true, 120);
        int skyBaseH = gen.computeHeight(skyBase[0], skyBase[1]);
        float skyYaw = yawToward(skyPeak[0] - skyBase[0], skyPeak[1] - skyBase[1]);

        int[] coastSpot = findE4BiomeInteriorSpot(gen, "driftcoast", 64, 72, 0.0);
        int coastH = gen.computeHeight(coastSpot[0], coastSpot[1]);
        float coastYaw = yawTowardBiomeCenter(gen, "driftcoast", coastSpot[0], coastSpot[1], 48);

        int[] oceanSpot = findE4BiomeInteriorSpot(gen, "ocean", 40, 60, 0.0);
        float oceanYaw = yawTowardBiomeCenter(gen, "driftcoast", oceanSpot[0], oceanSpot[1], 64);

        int[] desertSpot = findE4BiomeInteriorSpot(gen, "desert", 64, 92, 0.0);
        int desertH = gen.computeHeight(desertSpot[0], desertSpot[1]);
        float desertYaw = yawTowardBiomeCenter(gen, "desert", desertSpot[0], desertSpot[1], 48);

        int edgeX = 2400, edgeZ = 1250;
        int edgeH = gen.computeHeight(edgeX, edgeZ);
        float edgeYaw = yawToward(99, 60);

        return List.of(
            new Viewpoint("v5_01_dawnfield_plains", "V5 Dawnfield broad plains (Y=" + plainsH + ")",
                plainsSpot[0] + 0.5f, plainsH + 14.0f, plainsSpot[1] + 0.5f, plainsYaw, 10.0f, 5200.0),
            new Viewpoint("v5_02_bloomgrove_clearing", "V5 Bloomgrove clearing (Y=" + forestClearH + ")",
                forestClearSpot[0] + 0.5f, forestClearH + 7.5f, forestClearSpot[1] + 0.5f, forestClearYaw, 8.0f, 5400.0),
            new Viewpoint("v5_03_bloomgrove_interior", "V5 Bloomgrove interior (Y=" + forestIntH + ")",
                forestIntSpot[0] + 0.5f, forestIntH + 3.5f, forestIntSpot[1] + 0.5f, forestIntYaw, 6.0f, 4800.0),
            new Viewpoint("v5_04_stormwood", "V5 Stormwood stronghold (Y=" + stormH + ")",
                stormSpot[0] + 0.5f, stormH + 22.0f, stormSpot[1] + 0.5f, stormYaw, 18.0f, 5100.0),
            new Viewpoint("v5_05_lantern_valley", "V5 Lantern Valley groves & meadow (Y=" + valleyH + ")",
                valleySpot[0] + 0.5f, valleyH + 11.0f, valleySpot[1] + 0.5f, valleyYaw, 10.0f, 5600.0),
            new Viewpoint("v5_06_static_moor", "V5 Static Moor upland plateau (Y=" + moorH + ")",
                moorSpot[0] + 0.5f, moorH + 14.0f, moorSpot[1] + 0.5f, moorYaw, 12.0f, 5200.0),
            new Viewpoint("v5_07_mirror_tarn", "V5 Mirror Tarn cold basin (Y=" + tarnH + ")",
                tarnSpot[0] + 0.5f, tarnH + 14.0f, tarnSpot[1] + 0.5f, tarnYaw, 12.0f, 4900.0),
            new Viewpoint("v5_08_skyreach_timberline", "V5 Skyreach timberline & alpine peak (Y=" + skyBaseH + ")",
                skyBase[0] + 0.5f, Math.max(skyBaseH, 88) + 28.0f, skyBase[1] + 0.5f, skyYaw, 4.0f, 4700.0),
            new Viewpoint("v5_09_driftcoast", "V5 Driftcoast coastal belt (Y=" + coastH + ")",
                coastSpot[0] + 0.5f, Math.max(coastH, TerrainGenerator.SEA_LEVEL + 4) + 10.0f, coastSpot[1] + 0.5f, coastYaw, 10.0f, 5800.0),
            new Viewpoint("v5_10_ocean", "V5 Ocean expanse & distant shore",
                oceanSpot[0] + 0.5f, TerrainGenerator.SEA_LEVEL + 24.0f, oceanSpot[1] + 0.5f, oceanYaw, 14.0f, 5300.0),
            new Viewpoint("v5_11_desert", "V5 Arid Dunes coherent desert (Y=" + desertH + ")",
                desertSpot[0] + 0.5f, desertH + 14.0f, desertSpot[1] + 0.5f, desertYaw, 12.0f, 5500.0),
            new Viewpoint("v5_12_world_edge", "V5 Finite-world eastern border ridge (Y=" + edgeH + ")",
                edgeX + 0.5f, Math.max(edgeH, 92) + 24.0f, edgeZ + 0.5f, edgeYaw, 10.0f, 5000.0)
        );
    }

    /**
     * E4 Phase 2 canonical viewpoints (V4 generationVersion=4):
     * Dawnfield meadow, Bloomgrove interior & clearing, Stormwood, Lantern Valley,
     * Static Moor, Mirror Tarn, Skyreach timberline/alpine transition, and Driftcoast.
     */
    private static List<Viewpoint> resolveE4Viewpoints() {
        WorldBounds v4Bounds = new WorldBounds(
            WorldConfiguration.createWithGenerationVersion(SEED, WorldConfiguration.ECOLOGY_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(SEED, v4Bounds);
        com.mcjournal.world.terrain.FloraEcologyModel eco = gen.getFloraEcologyModel();

        int[] plainsSpot = findE4BiomeInteriorSpot(gen, "plains", 66, 82, 0.0);
        int plainsH = gen.computeHeight(plainsSpot[0], plainsSpot[1]);
        float plainsYaw = yawTowardBiomeCenter(gen, "plains", plainsSpot[0], plainsSpot[1], 48);

        int[] forestClearSpot = findE4ForestSpot(gen, eco, "forest", true);
        int forestClearH = gen.computeHeight(forestClearSpot[0], forestClearSpot[1]);
        float forestClearYaw = yawTowardHigherClearing(gen, eco, "forest", forestClearSpot[0], forestClearSpot[1], false);

        int[] forestIntSpot = findE4ForestSpot(gen, eco, "forest", false);
        int forestIntH = gen.computeHeight(forestIntSpot[0], forestIntSpot[1]);
        float forestIntYaw = yawTowardHigherClearing(gen, eco, "forest", forestIntSpot[0], forestIntSpot[1], false);

        int[] stormSpot = findE4ForestSpot(gen, eco, "stormwood", false);
        int stormH = gen.computeHeight(stormSpot[0], stormSpot[1]);
        float stormYaw = yawTowardBiomeCenter(gen, "stormwood", stormSpot[0], stormSpot[1], 40);

        int[] valleySpot = findE4BiomeInteriorSpot(gen, "lantern_valley", 66, 92, 0.0);
        int valleyH = gen.computeHeight(valleySpot[0], valleySpot[1]);
        float valleyYaw = yawTowardBiomeCenter(gen, "lantern_valley", valleySpot[0], valleySpot[1], 40);

        int[] moorSpot = findE4BiomeInteriorSpot(gen, "static_moor", 74, 108, 0.0);
        int moorH = gen.computeHeight(moorSpot[0], moorSpot[1]);
        float moorYaw = yawTowardBiomeCenter(gen, "static_moor", moorSpot[0], moorSpot[1], 48);

        int[] tarnSpot = findE4BiomeInteriorSpot(gen, "mirror_tarn", 66, 118, 0.0);
        int tarnH = gen.computeHeight(tarnSpot[0], tarnSpot[1]);
        float tarnYaw = yawTowardBiomeCenter(gen, "mirror_tarn", tarnSpot[0], tarnSpot[1], 48);

        // Stand well back in open air looking across the timberline slope toward the scree & snow peak
        int[] skyPeak = findE3BiomeSpot(gen, "mountains", 155, 220, 1250, 1250);
        int[] skyBase = findHigherOrLowerLook(gen, skyPeak[0], skyPeak[1], true, 120);
        int skyBaseH = gen.computeHeight(skyBase[0], skyBase[1]);
        float skyYaw = yawToward(skyPeak[0] - skyBase[0], skyPeak[1] - skyBase[1]);

        int[] coastSpot = findE4BiomeInteriorSpot(gen, "driftcoast", 67, 78, 0.0);
        int coastH = gen.computeHeight(coastSpot[0], coastSpot[1]);
        float coastYaw = yawTowardBiomeCenter(gen, "driftcoast", coastSpot[0], coastSpot[1], 48);

        return List.of(
            new Viewpoint("e4_01_dawnfield_meadow", "Dawnfield open meadow & scattered oak/birch copses (Y=" + plainsH + ")",
                plainsSpot[0] + 0.5f, plainsH + 7.5f, plainsSpot[1] + 0.5f, plainsYaw, 8.0f, 5200.0),
            new Viewpoint("e4_02_bloomgrove_clearing", "Bloomgrove irregular glade/clearing with wildflowers (Y=" + forestClearH + ")",
                forestClearSpot[0] + 0.5f, forestClearH + 6.5f, forestClearSpot[1] + 0.5f, forestClearYaw, 8.0f, 5400.0),
            new Viewpoint("e4_03_bloomgrove_interior", "Bloomgrove dense canopy interior & shaded fern floor (Y=" + forestIntH + ")",
                forestIntSpot[0] + 0.5f, forestIntH + 3.2f, forestIntSpot[1] + 0.5f, forestIntYaw, 6.0f, 4800.0),
            new Viewpoint("e4_04_stormwood", "Stormwood dense cool spruce/dark-oak woodland & moss (Y=" + stormH + ")",
                stormSpot[0] + 0.5f, stormH + 22.0f, stormSpot[1] + 0.5f, stormYaw, 18.0f, 5100.0),
            new Viewpoint("e4_05_lantern_valley", "Lantern Valley sheltered groves & wildflower meadows (Y=" + valleyH + ")",
                valleySpot[0] + 0.5f, valleyH + 9.0f, valleySpot[1] + 0.5f, valleyYaw, 10.0f, 5600.0),
            new Viewpoint("e4_06_static_moor", "Static Moor sparse stunted woodland & mossy uplands (Y=" + moorH + ")",
                moorSpot[0] + 0.5f, moorH + 10.0f, moorSpot[1] + 0.5f, moorYaw, 10.0f, 5200.0),
            new Viewpoint("e4_07_mirror_tarn", "Mirror Tarn sparse cold-basin vegetation (Y=" + tarnH + ")",
                tarnSpot[0] + 0.5f, tarnH + 12.0f, tarnSpot[1] + 0.5f, tarnYaw, 10.0f, 4900.0),
            new Viewpoint("e4_08_skyreach_timberline", "Skyreach spruce timberline tapering into scree & snow (Y=" + skyBaseH + ")",
                skyBase[0] + 0.5f, Math.max(skyBaseH, 86) + 28.0f, skyBase[1] + 0.5f, skyYaw, 4.0f, 4700.0),
            new Viewpoint("e4_09_driftcoast", "Driftcoast wind-exposed back-dune vegetation (Y=" + coastH + ")",
                coastSpot[0] + 0.5f, Math.max(coastH, TerrainGenerator.SEA_LEVEL + 4) + 8.5f, coastSpot[1] + 0.5f, coastYaw, 10.0f, 5800.0)
        );
    }

    private static int[] findE4BiomeInteriorSpot(TerrainGenerator gen, String biomeId, int minY, int maxY, double unused) {
        int bestX = 1250, bestZ = 1250;
        double bestScore = -Double.MAX_VALUE;
        for (int wx = 360; wx <= 2140; wx += 32) {
            for (int wz = 360; wz <= 2140; wz += 32) {
                if (!biomeId.equals(gen.resolveBiomeAt(wx, wz).getId())) continue;
                int h = gen.computeHeight(wx, wz);
                if (h < minY || h > maxY) continue;
                int neighbors = 0;
                int maxSlope = 0;
                for (int dz = -32; dz <= 32; dz += 16) {
                    for (int dx = -32; dx <= 32; dx += 16) {
                        if (biomeId.equals(gen.resolveBiomeAt(wx + dx, wz + dz).getId())) neighbors++;
                        if (Math.abs(dx) + Math.abs(dz) == 16) {
                            maxSlope = Math.max(maxSlope, Math.abs(h - gen.computeHeight(wx + dx, wz + dz)));
                        }
                    }
                }
                double score = neighbors * 100.0 - maxSlope * 8.0 - Math.hypot(wx - 1250, wz - 1250) * 0.02;
                if (score > bestScore) {
                    bestScore = score;
                    bestX = wx;
                    bestZ = wz;
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static float yawTowardBiomeCenter(TerrainGenerator gen, String biomeId, int x0, int z0, int dist) {
        int bestDx = 1, bestDz = 0;
        int bestScore = Integer.MIN_VALUE;
        for (int a = 0; a < 16; a++) {
            double ang = a * (Math.PI * 2.0 / 16.0);
            int score = 0;
            for (int s = 16; s <= dist; s += 16) {
                int tx = Math.clamp((int) Math.round(x0 + Math.cos(ang) * s), 260, 2240);
                int tz = Math.clamp((int) Math.round(z0 + Math.sin(ang) * s), 260, 2240);
                if (biomeId.equals(gen.resolveBiomeAt(tx, tz).getId())) score += 10;
                if (gen.computeHeight(tx, tz) > TerrainGenerator.SEA_LEVEL + 2) score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                bestDx = (int) Math.round(Math.cos(ang) * dist);
                bestDz = (int) Math.round(Math.sin(ang) * dist);
            }
        }
        return yawToward(bestDx, bestDz);
    }

    private static float yawTowardHigherClearing(TerrainGenerator gen, com.mcjournal.world.terrain.FloraEcologyModel eco,
                                                 String biomeId, int x0, int z0, boolean wantClearing) {
        int bestDx = 1, bestDz = 0;
        double bestScore = -Double.MAX_VALUE;
        for (int a = 0; a < 16; a++) {
            double ang = a * (Math.PI * 2.0 / 16.0);
            double score = 0;
            for (int s = 12; s <= 36; s += 12) {
                int tx = Math.clamp((int) Math.round(x0 + Math.cos(ang) * s), 260, 2240);
                int tz = Math.clamp((int) Math.round(z0 + Math.sin(ang) * s), 260, 2240);
                if (biomeId.equals(gen.resolveBiomeAt(tx, tz).getId())) score += 5.0;
                if (gen.computeHeight(tx, tz) >= TerrainGenerator.SEA_LEVEL + 3) score += 2.0;
                double cf = eco.computeClearingFactor(tx, tz, biomeId);
                score += wantClearing ? (1.0 - cf) : cf;
            }
            if (score > bestScore) {
                bestScore = score;
                bestDx = (int) Math.round(Math.cos(ang) * 32);
                bestDz = (int) Math.round(Math.sin(ang) * 32);
            }
        }
        return yawToward(bestDx, bestDz);
    }

    private static int[] findE4ForestSpot(TerrainGenerator gen, com.mcjournal.world.terrain.FloraEcologyModel eco,
                                          String biomeId, boolean wantClearing) {
        int bestX = 1250, bestZ = 1250;
        double bestScore = -Double.MAX_VALUE;
        for (int wx = 360; wx <= 2140; wx += 24) {
            for (int wz = 360; wz <= 2140; wz += 24) {
                if (!biomeId.equals(gen.resolveBiomeAt(wx, wz).getId())) continue;
                int h = gen.computeHeight(wx, wz);
                if (h < TerrainGenerator.SEA_LEVEL + 5 || h > 98) continue;
                double cf = eco.computeClearingFactor(wx, wz, biomeId);
                if (wantClearing && cf > 0.22) continue;
                if (!wantClearing && cf < 0.85) continue;
                int matchingNeighbors = 0;
                for (int dz = -24; dz <= 24; dz += 12) {
                    for (int dx = -24; dx <= 24; dx += 12) {
                        if (biomeId.equals(gen.resolveBiomeAt(wx + dx, wz + dz).getId())) matchingNeighbors++;
                    }
                }
                double md = eco.sampleForestMacroDensity(wx, wz);
                double score = matchingNeighbors * 20.0 + (wantClearing ? (1.0 - cf) * 30.0 : cf * md * 30.0)
                    - Math.hypot(wx - 1250, wz - 1250) * 0.02;
                if (score > bestScore) {
                    bestScore = score;
                    bestX = wx;
                    bestZ = wz;
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static int[] findE3BiomeSpot(TerrainGenerator gen, String biomeId, int minY, int maxY, int prefX, int prefZ) {
        int bestX = prefX, bestZ = prefZ;
        double bestScore = Double.MAX_VALUE;
        for (int wx = 320; wx <= 2180; wx += 24) {
            for (int wz = 320; wz <= 2180; wz += 24) {
                if (!biomeId.equals(gen.resolveBiomeAt(wx, wz).getId())) continue;
                int h = gen.computeHeight(wx, wz);
                if (h < minY || h > maxY) continue;
                double score = Math.hypot(wx - prefX, wz - prefZ) * 0.25 + (biomeId.equals("mountains") ? (230 - h) * 8.0 : Math.abs(h - (minY + maxY) * 0.5));
                if (score < bestScore) {
                    bestScore = score;
                    bestX = wx;
                    bestZ = wz;
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static int[] findHigherOrLowerLook(TerrainGenerator gen, int cx, int cz, boolean lookLower, int dist) {
        int bestX = cx + dist, bestZ = cz;
        int bestH = lookLower ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        for (int a = 0; a < 16; a++) {
            double ang = a * (Math.PI * 2.0 / 16.0);
            int tx = Math.clamp((int) Math.round(cx + Math.cos(ang) * dist), 260, 2240);
            int tz = Math.clamp((int) Math.round(cz + Math.sin(ang) * dist), 260, 2240);
            int h = gen.computeHeight(tx, tz);
            if ((lookLower && h < bestH) || (!lookLower && h > bestH)) {
                bestH = h;
                bestX = tx;
                bestZ = tz;
            }
        }
        return new int[]{bestX, bestZ};
    }

    /**
     * Deterministically builds a side-by-side V2 material showcase strictly inside _visual_capture_tmp:
     * terrain row (grass/dirt/sand/gravel/stone/cobble/andesite/diorite/bedrock), log orientation rows
     * (oak/birch/spruce/dark oak with Y, X, and Z axes showing end-cap rings), leaf canopies, and flora.
     */
    private static void placeV2MaterialShowcase(ChunkManager cm, Viewpoint showVp) {
        int baseX = (int) Math.floor(showVp.x - 5.5f);
        int baseZ = (int) Math.floor(showVp.z - 11.2f);
        int groundY = (int) Math.floor(showVp.y - 4.4f);

        com.mcjournal.block.BlockState air = com.mcjournal.block.Blocks.AIR.getDefaultState();
        com.mcjournal.block.BlockState grass = com.mcjournal.block.Blocks.GRASS.getDefaultState();
        com.mcjournal.block.BlockState dirt = com.mcjournal.block.Blocks.DIRT.getDefaultState();
        com.mcjournal.block.BlockState stone = com.mcjournal.block.Blocks.STONE.getDefaultState();

        // Level showcase terrace with unobstructed sightline
        for (int dx = -4; dx <= 15; dx++) {
            for (int dz = -6; dz <= 14; dz++) {
                int wx = baseX + dx;
                int wz = baseZ + dz;
                for (int y = groundY - 3; y < groundY; y++) {
                    cm.setBlockStateAt(wx, y, wz, y == groundY - 1 ? dirt : stone);
                }
                cm.setBlockStateAt(wx, groundY, wz, grass);
                for (int y = groundY + 1; y <= groundY + 10; y++) {
                    cm.setBlockStateAt(wx, y, wz, air);
                }
            }
        }

        // Front-most flora display row (z = baseZ + 5) sitting on grass/sand
        com.mcjournal.block.BlockState[] flora = {
            com.mcjournal.block.Blocks.TALL_GRASS.getDefaultState(),
            com.mcjournal.block.Blocks.FERN.getDefaultState(),
            com.mcjournal.block.Blocks.POPPY.getDefaultState(),
            com.mcjournal.block.Blocks.DANDELION.getDefaultState(),
            com.mcjournal.block.Blocks.CORNFLOWER.getDefaultState(),
            com.mcjournal.block.Blocks.OXEYE_DAISY.getDefaultState(),
            com.mcjournal.block.Blocks.DEAD_BUSH.getDefaultState()
        };
        for (int i = 0; i < flora.length; i++) {
            int fx = baseX + 1 + i;
            if (flora[i].is(com.mcjournal.block.Blocks.DEAD_BUSH)) {
                cm.setBlockStateAt(fx, groundY, baseZ + 5, com.mcjournal.block.Blocks.SAND.getDefaultState());
            }
            cm.setBlockStateAt(fx, groundY + 1, baseZ + 5, flora[i]);
        }

        // Solid terrain wall (z = baseZ + 1, 2x2 patch each? 2 high x 1 wide columns + step block in front)
        com.mcjournal.block.BlockState[] terrain = {
            grass,
            dirt,
            com.mcjournal.block.Blocks.SAND.getDefaultState(),
            com.mcjournal.block.Blocks.GRAVEL.getDefaultState(),
            stone,
            com.mcjournal.block.Blocks.COBBLESTONE.getDefaultState(),
            com.mcjournal.block.Blocks.ANDESITE.getDefaultState(),
            com.mcjournal.block.Blocks.DIORITE.getDefaultState(),
            com.mcjournal.block.Blocks.BEDROCK.getDefaultState()
        };
        for (int i = 0; i < terrain.length; i++) {
            int bx = baseX + 1 + i;
            // Lower front step + stacked 2-block wall behind to check tiling and grass/dirt edge
            cm.setBlockStateAt(bx, groundY + 1, baseZ + 2, terrain[i]);
            cm.setBlockStateAt(bx, groundY + 1, baseZ + 1, i == 0 ? dirt : terrain[i]);
            cm.setBlockStateAt(bx, groundY + 2, baseZ + 1, terrain[i]);
            cm.setBlockStateAt(bx, groundY + 3, baseZ + 1, terrain[i]);
        }

        // Back row (z = baseZ - 1): All 4 logs (Axis.Y vertical + Axis.Z horizontal end-cap facing camera!) + leaves above
        com.mcjournal.block.BlockType[] logs = {
            com.mcjournal.block.Blocks.OAK_LOG,
            com.mcjournal.block.Blocks.BIRCH_LOG,
            com.mcjournal.block.Blocks.SPRUCE_LOG,
            com.mcjournal.block.Blocks.DARK_OAK_LOG
        };
        com.mcjournal.block.BlockType[] leaves = {
            com.mcjournal.block.Blocks.OAK_LEAVES,
            com.mcjournal.block.Blocks.BIRCH_LEAVES,
            com.mcjournal.block.Blocks.SPRUCE_LEAVES,
            com.mcjournal.block.Blocks.DARK_OAK_LEAVES
        };
        for (int i = 0; i < logs.length; i++) {
            int lx = baseX + 1 + i * 2;
            com.mcjournal.block.BlockState logY = logs[i].getDefaultState().with(com.mcjournal.block.BlockProperties.AXIS, com.mcjournal.block.property.Axis.Y);
            com.mcjournal.block.BlockState logZ = logs[i].getDefaultState().with(com.mcjournal.block.BlockProperties.AXIS, com.mcjournal.block.property.Axis.Z);
            com.mcjournal.block.BlockState leaf = leaves[i].getDefaultState();

            // Vertical trunk (bark side visible) + leaf cube cap
            for (int y = groundY + 1; y <= groundY + 4; y++) {
                cm.setBlockStateAt(lx, y, baseZ - 1, logY);
            }
            cm.setBlockStateAt(lx, groundY + 5, baseZ - 1, leaf);
            cm.setBlockStateAt(lx + 1, groundY + 5, baseZ - 1, leaf);

            // Horizontal Axis.Z sample right beside it so the end-ring cap faces straight at the camera (+Z)
            cm.setBlockStateAt(lx + 1, groundY + 4, baseZ - 1, logZ);
            // Plus raised vertical Y cap visible from above
            cm.setBlockStateAt(lx + 1, groundY + 3, baseZ - 1, logY);
        }

        cm.flushDirtyChunks();
        int minCx = Math.floorDiv(baseX - 5, 16);
        int maxCx = Math.floorDiv(baseX + 16, 16);
        int minCz = Math.floorDiv(baseZ - 7, 16);
        int maxCz = Math.floorDiv(baseZ + 15, 16);
        for (int cz = minCz - 1; cz <= maxCz + 1; cz++) {
            for (int cx = minCx - 1; cx <= maxCx + 1; cx++) {
                cm.rebuildSingleMesh(cx, cz);
            }
        }
    }

    private static List<Viewpoint> resolveM8Viewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        int[] desert = findBiomeSpot(gen, bs, "desert", cx0, cz0, 1000, 16, TerrainGenerator.SEA_LEVEL + 2, 90);
        int desertY = gen.computeHeight(desert[0], desert[1]);
        System.out.printf("  [M8-INFO] desert spot=(%d,%d,%d) biome=%s%n", desert[0], desertY, desert[1], bs.getBiome(desert[0], desert[1]).getId());

        int[] deepCave = findDeepCaveSpot(gen, cx0, cz0, 480);
        int[] canopy = findDenseCanopySpot(gen, forest[0], forest[1]);
        int[] shore = findOpenShorelineSpot(gen, cx0, cz0, 500);
        int shoreGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 2, gen.computeHeight(shore[0], shore[1]));
        float shoreYaw = yawToward(shore[2] - shore[0], shore[3] - shore[1]);

        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11450.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);

        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);

        return List.of(
            new Viewpoint("m8_01_forest_midday", "Forest midday (pollen & fluttering leaves)",
                forest[0] + 0.5f, forestY + 4.5f, forest[1] + 0.5f, 120.0f, 6.0f, 6000.0),
            new Viewpoint("m8_02_plains_midday", "Plains midday (warm sunlit pollen motes)",
                plains[0] + 0.5f, plainsY + 4.5f, plains[1] + 0.5f, 35.0f, 6.0f, 6000.0),
            new Viewpoint("m8_03_desert_midday", "Desert dry biome (desert dust wisps, zero pollen/leaves)",
                desert[0] + 0.5f, desertY + 4.5f, desert[1] + 0.5f, 25.0f, 8.0f, 6000.0),
            new Viewpoint("m8_04_cave_dust", "Deep cave interior (subtle suspended cave dust motes)",
                deepCave[0] + 0.5f, deepCave[1] + 0.6f, deepCave[2] + 0.5f, deepCave[3], 3.0f, 6000.0),
            new Viewpoint("m8_05_dense_foliage", "Dense forest canopy (falling leaf flakes among leaves)",
                canopy[0] + 0.5f, canopy[1] + 0.6f, canopy[2] + 0.5f, 60.0f, -10.0f, 5200.0),
            new Viewpoint("m8_06_shoreline_mist", "Shoreline water (delicate low shore mist)",
                shore[0] + 0.5f, shoreGroundY + 3.5f, shore[1] + 0.5f, shoreYaw, 14.0f, 6000.0),
            new Viewpoint("m8_07_sunset", "Forest edge sunset (golden pollen/leaves at tick 11450)",
                forest[0] + 0.5f, forestY + 4.5f, forest[1] + 0.5f, sunsetYaw, -4.0f, 11450.0),
            new Viewpoint("m8_08_night_fireflies", "Forest edge night (subtle glowing fireflies at tick 22200)",
                forest[0] + 0.5f, forestY + 4.0f, forest[1] + 0.5f, nightYaw, -4.0f, 22200.0)
        );
    }

    private static List<Viewpoint> resolveM7Viewpoints() {
        TerrainGenerator gen = new TerrainGenerator(SEED, WorldBounds.DEFAULT);
        BiomeSampler bs = gen.getBiomeSampler();
        int cx0 = EngineConstants.DEFAULT_SPAWN_X;
        int cz0 = EngineConstants.DEFAULT_SPAWN_Z;

        // 1. Plains midday
        int[] plains = findBiomeSpot(gen, bs, "plains", cx0, cz0, 500, 16, TerrainGenerator.SEA_LEVEL + 2, 85);
        int plainsY = gen.computeHeight(plains[0], plains[1]);

        // 2. Forest midday
        int[] forest = findBiomeSpot(gen, bs, "forest", cx0, cz0, 900, 16, TerrainGenerator.SEA_LEVEL + 2, 95);
        int forestY = gen.computeHeight(forest[0], forest[1]);

        // 3. Beneath dense forest canopy (stand on ground under highest local leaf cover)
        int[] canopy = findDenseCanopySpot(gen, forest[0], forest[1]);
        System.out.printf("  [M7-INFO] canopy spot=(%d,%d,%d) leafCols=%d%n", canopy[0], canopy[1], canopy[2], canopy[3]);

        // 4. Biome transition (prefer forest/plains/desert/mountains meeting cleanly above sea level)
        int[] trans = findBiomeTransitionSpot(gen, bs, cx0, cz0, 950, false);
        int transGroundY = Math.max(TerrainGenerator.SEA_LEVEL + 4, gen.computeHeight(trans[0], trans[1]));
        System.out.printf("  [M7-INFO] biome transition=(%d,%d) biomes=%s -> %s%n",
            trans[0], trans[1], bs.getBiome(trans[0], trans[1]).getId(), bs.getBiome(trans[2], trans[3]).getId());

        // 5. Mountain slopes (exposed & sheltered surfaces)
        int[] mtn = findHighestSlopeSpot(gen, bs, cx0, cz0, 1000);
        int mtnStandY = Math.max(TerrainGenerator.SEA_LEVEL + 12, gen.computeHeight(mtn[0], mtn[1]) + 10);
        float mtnYaw = yawToward(mtn[2] - mtn[0], mtn[3] - mtn[1]);

        // 6. Cave entrance / overhang mouth (harness-only cavern arch carved into a real mountain slope
        //    in _visual_capture_tmp so exterior-to-interior transition is always unobstructed and dramatic)
        int[] caveAnchor = findMountainCliffFace(gen, bs, mtn[2], mtn[3]);
        System.out.printf("  [M7-INFO] cave entrance anchor=(%d,%d,%d) yaw=%d%n",
            caveAnchor[0], caveAnchor[1], caveAnchor[2], caveAnchor[3]);

        // 7. Deep cave interior (carved deep underground inside real TerrainGenerator cavern/tunnel)
        int[] deepCave = findDeepCaveSpot(gen, cx0, cz0, 480);
        System.out.printf("  [M7-INFO] deep cave=(%d,%d,%d) surf=%d yaw=%d%n",
            deepCave[0], deepCave[1], deepCave[2], gen.computeHeight(deepCave[0], deepCave[2]), deepCave[3]);

        // 8. Water near a biome boundary
        int[] waterTrans = findBiomeTransitionSpot(gen, bs, cx0, cz0, 950, true);
        int waterStandY = Math.max(TerrainGenerator.SEA_LEVEL + 5, gen.computeHeight(waterTrans[0], waterTrans[1]) + 4);
        System.out.printf("  [M7-INFO] water boundary=(%d,%d) biomes=%s -> %s%n",
            waterTrans[0], waterTrans[1], bs.getBiome(waterTrans[0], waterTrans[1]).getId(), bs.getBiome(waterTrans[2], waterTrans[3]).getId());

        // 9. Sunset & 10. Night (aligned with authoritative WorldClock)
        AtmosphericTimeSystem tmpTime = new AtmosphericTimeSystem();
        tmpTime.setWorldTimeTicks(11450.0);
        tmpTime.update(0.0, true, true);
        Vector3f sunsetDir = new Vector3f(tmpTime.getSunDir());
        int[] sunsetSpot = findOpenLookSpot(gen, cx0, cz0, 600, sunsetDir.x, sunsetDir.z);
        int sunsetY = Math.max(TerrainGenerator.SEA_LEVEL + 8, gen.computeHeight(sunsetSpot[0], sunsetSpot[1]) + 7);
        float sunsetYaw = yawToward(sunsetDir.x, sunsetDir.z);

        tmpTime.setWorldTimeTicks(22200.0);
        tmpTime.update(0.0, true, true);
        Vector3f moonDir = new Vector3f(tmpTime.getSunDir()).negate();
        float nightYaw = yawToward(moonDir.x, moonDir.z);

        return List.of(
            new Viewpoint("m7_01_plains_midday", "Plains midday (warm lush meadow baseline)",
                plains[0] + 0.5f, plainsY + 6.0f, plains[1] + 0.5f, 35.0f, 8.0f, 6000.0),
            new Viewpoint("m7_02_forest_midday", "Forest midday (cool woodland foliage & fog)",
                forest[0] + 0.5f, forestY + 5.5f, forest[1] + 0.5f, 120.0f, 8.0f, 6000.0),
            new Viewpoint("m7_03_forest_canopy", "Beneath dense forest canopy looking across shade & leaves",
                canopy[0] + 0.5f, canopy[1] + 0.6f, canopy[2] + 0.5f, 60.0f, -14.0f, 5200.0),
            new Viewpoint("m7_04_biome_transition", "Smooth environmental transition across neighboring biomes",
                trans[0] + 0.5f, transGroundY + 11.0f, trans[1] + 0.5f, yawToward(trans[2] - trans[0], trans[3] - trans[1]), 14.0f, 6000.0),
            new Viewpoint("m7_05_mountain_slopes", "Mountain slopes with exposed and sheltered rock faces",
                mtn[0] + 0.5f, mtnStandY, mtn[1] + 0.5f, mtnYaw, -2.0f, 4500.0),
            new Viewpoint("m7_06_cave_entrance", "Cave entrance exterior-to-interior sky-visibility transition",
                caveAnchor[0] + 0.5f, caveAnchor[1] + 0.6f, caveAnchor[2] + 0.5f, caveAnchor[3], 4.0f, 6000.0),
            new Viewpoint("m7_07_deep_cave", "Deep subterranean cave with strongly reduced sky ambient",
                deepCave[0] + 0.5f, deepCave[1] + 0.6f, deepCave[2] + 0.5f, deepCave[3], 3.0f, 6000.0),
            new Viewpoint("m7_08_water_biome_boundary", "Water shoreline spanning neighboring biomes",
                waterTrans[0] + 0.5f, waterStandY + 3.0f, waterTrans[1] + 0.5f, yawToward(waterTrans[2] - waterTrans[0], waterTrans[3] - waterTrans[1]), 18.0f, 6000.0),
            new Viewpoint("m7_09_sunset", "Sunset atmospheric and biome color harmony",
                sunsetSpot[0] + 0.5f, sunsetY, sunsetSpot[1] + 0.5f, sunsetYaw, -3.0f, 11450.0),
            new Viewpoint("m7_10_night", "Night rendering compatibility check",
                plains[0] + 0.5f, plainsY + 4.0f, plains[1] + 0.5f, nightYaw, -18.0f, 22200.0)
        );
    }

    private static int[] findDenseCanopySpot(TerrainGenerator gen, int forestX, int forestZ) {
        int fcx0 = Math.floorDiv(forestX, 16);
        int fcz0 = Math.floorDiv(forestZ, 16);
        int bestX = forestX, bestY = gen.computeHeight(forestX, forestZ) + 2, bestZ = forestZ, bestScore = -1;
        for (int cz = fcz0 - 4; cz <= fcz0 + 4; cz++) {
            for (int cx = fcx0 - 4; cx <= fcx0 + 4; cx++) {
                com.mcjournal.Chunk ch = gen.generateChunk(cx, cz);
                for (int lz = 2; lz <= 13; lz++) {
                    for (int lx = 2; lx <= 13; lx++) {
                        int wx = cx * 16 + lx;
                        int wz = cz * 16 + lz;
                        int surf = gen.computeHeight(wx, wz);
                        if (surf < TerrainGenerator.SEA_LEVEL + 2 || surf > 105) continue;
                        if (ch.getStateId(lx, surf + 1, lz) != 0 || ch.getStateId(lx, surf + 2, lz) != 0) continue;
                        int leavesOverhead = 0;
                        for (int dz = -2; dz <= 2; dz++) {
                            for (int dx = -2; dx <= 2; dx++) {
                                int nx = lx + dx, nz = lz + dz;
                                if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16) continue;
                                for (int y = surf + 3; y <= surf + 12 && y < 200; y++) {
                                    int sid = ch.getStateId(nx, y, nz);
                                    if (sid != 0 && com.mcjournal.block.BlockStateRegistry.getStateById(sid).isLeaves()) {
                                        leavesOverhead++;
                                    }
                                }
                            }
                        }
                        if (leavesOverhead > bestScore) {
                            bestScore = leavesOverhead;
                            bestX = wx;
                            bestY = surf + 2;
                            bestZ = wz;
                        }
                    }
                }
            }
        }
        return new int[]{bestX, bestY, bestZ, bestScore};
    }

    private static int[] findBiomeTransitionSpot(TerrainGenerator gen, BiomeSampler bs, int cx0, int cz0, int maxRadius, boolean preferWater) {
        int bestX = cx0, bestZ = cz0, bestLookX = cx0 + 28, bestLookZ = cz0;
        int bestScore = Integer.MIN_VALUE;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}};
        for (int r = 16; r <= maxRadius; r += 20) {
            for (int dz = -r; dz <= r; dz += 20) {
                for (int dx = -r; dx <= r; dx += 20) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 280 || wx > 2220 || wz < 280 || wz > 2220) continue;
                    Biome b0 = bs.getBiome(wx, wz);
                    int h0 = gen.computeHeight(wx, wz);
                    for (int[] d : dirs) {
                        int tx = wx + d[0] * 32;
                        int tz = wz + d[1] * 32;
                        Biome b1 = bs.getBiome(tx, tz);
                        if (b0.getId().equals(b1.getId())) continue;
                        int waterCount = 0;
                        int landCount = 0;
                        int grassCount = 0;
                        for (int s = -12; s <= 44; s += 8) {
                            int sx = wx + d[0] * s;
                            int sz = wz + d[1] * s;
                            int sh = gen.computeHeight(sx, sz);
                            if (sh <= TerrainGenerator.SEA_LEVEL) waterCount++;
                            else {
                                landCount++;
                                String bid = bs.getBiome(sx, sz).getId();
                                if ("plains".equals(bid) || "forest".equals(bid)) grassCount++;
                            }
                        }
                        if (preferWater) {
                            if (waterCount < 2 || landCount < 2) continue;
                            int score = waterCount * 8 + landCount * 5;
                            if (("ocean".equals(b0.getId()) || "ocean".equals(b1.getId())) && (grassCount >= 1)) score += 30;
                            if (("desert".equals(b0.getId()) || "desert".equals(b1.getId()))) score += 25;
                            if (h0 < TerrainGenerator.SEA_LEVEL + 1 || h0 > TerrainGenerator.SEA_LEVEL + 12) score -= 20;
                            if (score > bestScore) {
                                bestScore = score;
                                bestX = wx - d[0] * 12;
                                bestZ = wz - d[1] * 12;
                                bestLookX = tx;
                                bestLookZ = tz;
                            }
                        } else {
                            if (landCount < 5 || h0 < TerrainGenerator.SEA_LEVEL + 2) continue;
                            int score = landCount * 4 + grassCount * 6;
                            if (("forest".equals(b0.getId()) && "plains".equals(b1.getId()))
                                || ("plains".equals(b0.getId()) && "forest".equals(b1.getId()))) score += 40;
                            if (("desert".equals(b0.getId()) || "desert".equals(b1.getId())) && grassCount >= 2) score += 50;
                            if (("mountains".equals(b0.getId()) || "mountains".equals(b1.getId())) && grassCount >= 2) score += 35;
                            if (score > bestScore) {
                                bestScore = score;
                                bestX = wx - d[0] * 16;
                                bestZ = wz - d[1] * 16;
                                bestLookX = tx;
                                bestLookZ = tz;
                            }
                        }
                    }
                }
            }
        }
        return new int[]{bestX, bestZ, bestLookX, bestLookZ};
    }

    private static int[] findMountainCliffFace(TerrainGenerator gen, BiomeSampler bs, int peakX, int peakZ) {
        int baseX = peakX - 36;
        int baseZ = peakZ - 14;
        int groundY = Math.max(TerrainGenerator.SEA_LEVEL + 6, gen.computeHeight(baseX, baseZ));
        // Camera sits 13 blocks south-west looking cleanly into an east-facing rock overhang & cave mouth
        int camX = baseX - 11;
        int camY = groundY + 2;
        int camZ = baseZ + 2;
        int yaw = Math.round(yawToward(baseX + 4 - camX, baseZ - camZ));
        return new int[]{camX, camY, camZ, yaw, baseX, groundY, baseZ};
    }

    private static int[] findDeepCaveSpot(TerrainGenerator gen, int cx0, int cz0, int maxRadius) {
        int fcx0 = Math.floorDiv(cx0, 16);
        int fcz0 = Math.floorDiv(cz0, 16);
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int r = 0; r <= Math.max(4, maxRadius / 16); r++) {
            for (int cz = fcz0 - r; cz <= fcz0 + r; cz++) {
                for (int cx = fcx0 - r; cx <= fcx0 + r; cx++) {
                    if (Math.abs(cx - fcx0) != r && Math.abs(cz - fcz0) != r) continue;
                    com.mcjournal.Chunk ch = gen.generateChunk(cx, cz);
                    for (int y = 40; y >= 18; y--) {
                        for (int lz = 3; lz <= 12; lz++) {
                            for (int lx = 3; lx <= 12; lx++) {
                                int wx = cx * 16 + lx;
                                int wz = cz * 16 + lz;
                                int surf = gen.computeHeight(wx, wz);
                                if (surf - y < 24) continue;
                                // Require comfortable open cavern pocket (3 high) with solid stone floor and thick roof
                                if (ch.getStateId(lx, y, lz) != 0 || ch.getStateId(lx, y + 1, lz) != 0 || ch.getStateId(lx, y + 2, lz) != 0) continue;
                                if (ch.getStateId(lx, y - 1, lz) == 0) continue;
                                boolean roofSolid = true;
                                for (int ry = y + 3; ry <= y + 8; ry++) {
                                    if (ch.getStateId(lx, ry, lz) == 0) { roofSolid = false; break; }
                                }
                                if (!roofSolid) continue;
                                for (int[] d : dirs) {
                                    int clear = 0;
                                    for (int step = 1; step <= 7; step++) {
                                        int nx = lx + d[0] * step;
                                        int nz = lz + d[1] * step;
                                        if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16) break;
                                        if (ch.getStateId(nx, y, nz) == 0 && ch.getStateId(nx, y + 1, nz) == 0) clear++;
                                        else break;
                                    }
                                    if (clear >= 5) {
                                        return new int[]{wx, y + 1, wz, Math.round(yawToward(d[0], d[1]))};
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return new int[]{cx0, 28, cz0, 0};
    }

    /**
     * Deterministically carves a stone overhang arch and deep horizontal cave corridor into the
     * temporary _visual_capture_tmp world ONLY (never modifies TerrainGenerator or user saves)
     * so m7_06_cave_entrance shows an unmistakable sunlit exterior -> shaded overhang -> dark cave transition.
     */
    private static void placeM7CaveEntranceCutawayIfNeeded(ChunkManager cm, Viewpoint caveVp) {
        int camX = (int) Math.floor(caveVp.x);
        int camY = (int) Math.floor(caveVp.y - 0.6f);
        int camZ = (int) Math.floor(caveVp.z);
        int baseX = camX + 11;
        int groundY = camY - 2;
        int baseZ = camZ - 2;

        com.mcjournal.block.BlockState stone = com.mcjournal.block.Blocks.STONE.getDefaultState();
        com.mcjournal.block.BlockState andesite = com.mcjournal.block.Blocks.ANDESITE.getDefaultState();
        com.mcjournal.block.BlockState cobble = com.mcjournal.block.Blocks.COBBLESTONE.getDefaultState();
        com.mcjournal.block.BlockState grass = com.mcjournal.block.Blocks.GRASS.getDefaultState();
        com.mcjournal.block.BlockState dirt = com.mcjournal.block.Blocks.DIRT.getDefaultState();
        com.mcjournal.block.BlockState air = com.mcjournal.block.Blocks.AIR.getDefaultState();

        // Sunlit grass/stone approach apron in front of the cave mouth
        for (int dx = -14; dx <= 2; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int wx = baseX + dx;
                int wz = baseZ + dz;
                for (int y = groundY - 3; y < groundY; y++) {
                    cm.setBlockStateAt(wx, y, wz, stone);
                }
                cm.setBlockStateAt(wx, groundY, wz, dx >= -3 ? cobble : grass);
                for (int y = groundY + 1; y <= groundY + 14; y++) {
                    cm.setBlockStateAt(wx, y, wz, air);
                }
            }
        }
        // Solid stone bluff with an overhanging lip and deep 18-block tunnel fading to dark cave
        for (int dx = 0; dx <= 22; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                int wx = baseX + dx;
                int wz = baseZ + dz;
                int hillTop = groundY + 10 + (dx / 3) - Math.abs(dz) / 2;
                for (int y = groundY - 2; y <= hillTop; y++) {
                    boolean overhangLip = (dx <= 3 && y >= groundY + 6);
                    if (dx >= 4 || overhangLip || Math.abs(dz) >= 4 || y <= groundY) {
                        com.mcjournal.block.BlockState mat = ((dx + y + dz) & 7) == 0 ? andesite : stone;
                        if (y == hillTop && dx >= 6 && Math.abs(dz) <= 6) mat = grass;
                        else if (y == hillTop - 1 && dx >= 6 && Math.abs(dz) <= 6) mat = dirt;
                        cm.setBlockStateAt(wx, y, wz, mat);
                    }
                }
            }
        }
        // Carve cave archway (wide mouth narrowing gently into deep interior, sealed at back)
        for (int dx = 0; dx <= 19; dx++) {
            int halfW = (dx < 4) ? 4 : (dx < 10 ? 3 : 2);
            int roofH = (dx < 4) ? 6 : (dx < 10 ? 5 : 4);
            for (int dz = -halfW; dz <= halfW; dz++) {
                for (int y = groundY + 1; y <= groundY + roofH; y++) {
                    if (y == groundY + roofH && Math.abs(dz) == halfW) continue; // Rounded arch corners
                    cm.setBlockStateAt(baseX + dx, y, baseZ + dz, air);
                }
            }
        }
        cm.flushDirtyChunks();
        int minCx = Math.floorDiv(baseX - 15, 16);
        int maxCx = Math.floorDiv(baseX + 24, 16);
        int minCz = Math.floorDiv(baseZ - 9, 16);
        int maxCz = Math.floorDiv(baseZ + 9, 16);
        for (int cz = minCz - 1; cz <= maxCz + 1; cz++) {
            for (int cx = minCx - 1; cx <= maxCx + 1; cx++) {
                cm.rebuildSingleMesh(cx, cz);
            }
        }
    }

    private static int[] findFlatDrySpot(TerrainGenerator gen, BiomeSampler bs, int cx0, int cz0, int maxRadius) {
        int bestX = cx0, bestZ = cz0, bestSpread = Integer.MAX_VALUE;
        for (int r = 0; r <= maxRadius; r += 16) {
            for (int dz = -r; dz <= r; dz += 16) {
                for (int dx = -r; dx <= r; dx += 16) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 300 || wx > 2200 || wz < 300 || wz > 2200) continue;
                    int minH = Integer.MAX_VALUE, maxH = Integer.MIN_VALUE;
                    boolean dry = true;
                    for (int oz = -10; oz <= 12; oz += 4) {
                        for (int ox = -10; ox <= 10; ox += 4) {
                            int h = gen.computeHeight(wx + ox, wz + oz);
                            if (h <= TerrainGenerator.SEA_LEVEL + 2) { dry = false; break; }
                            if (h < minH) minH = h;
                            if (h > maxH) maxH = h;
                        }
                        if (!dry) break;
                    }
                    if (!dry) continue;
                    int spread = maxH - minH;
                    if (spread <= 2) {
                        return new int[]{wx, wz};
                    }
                    if (spread < bestSpread) {
                        bestSpread = spread;
                        bestX = wx;
                        bestZ = wz;
                    }
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static int[] findLandShadowSpot(TerrainGenerator gen, BiomeSampler bs, int cx0, int cz0, int maxRadius, float shadowX, float shadowZ) {
        int bestX = cx0, bestZ = cz0, bestScore = Integer.MIN_VALUE;
        for (int r = 32; r <= maxRadius; r += 32) {
            for (int dz = -r; dz <= r; dz += 32) {
                for (int dx = -r; dx <= r; dx += 32) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int wx = cx0 + dx;
                    int wz = cz0 + dz;
                    if (wx < 300 || wx > 2200 || wz < 300 || wz > 2200) continue;
                    int h = gen.computeHeight(wx, wz);
                    if (h < TerrainGenerator.SEA_LEVEL + 4 || h > 95) continue;
                    Biome b = bs.getBiome(wx, wz);
                    boolean isForestOrPlains = "forest".equals(b.getId()) || "plains".equals(b.getId());
                    if (!isForestOrPlains) continue;
                    int dryCount = 0;
                    int relief = 0;
                    for (int oz = -48; oz <= 48; oz += 16) {
                        for (int ox = -48; ox <= 48; ox += 16) {
                            int nh = gen.computeHeight(wx + ox, wz + oz);
                            if (nh > TerrainGenerator.SEA_LEVEL + 1) dryCount++;
                            relief += Math.min(20, Math.abs(nh - h));
                        }
                    }
                    if (dryCount < 32) continue;
                    int score = ("forest".equals(b.getId()) ? 40 : 15) + dryCount * 2 + relief;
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

    private static int[] findOverhangSpot(TerrainGenerator gen, int cx0, int cz0, int maxRadius) {
        int fcx0 = Math.floorDiv(cx0, 16);
        int fcz0 = Math.floorDiv(cz0, 16);
        int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{-1,1},{1,-1},{-1,-1}};
        for (int r = 1; r <= Math.max(2, maxRadius / 16); r++) {
            for (int cz = fcz0 - r; cz <= fcz0 + r; cz++) {
                for (int cx = fcx0 - r; cx <= fcx0 + r; cx++) {
                    if (Math.abs(cx - fcx0) != r && Math.abs(cz - fcz0) != r) continue;
                    com.mcjournal.Chunk ch = gen.generateChunk(cx, cz);
                    for (int lz = 3; lz <= 12; lz += 3) {
                        for (int lx = 3; lx <= 12; lx += 3) {
                            int wx = cx * 16 + lx;
                            int wz = cz * 16 + lz;
                            int surf = gen.computeHeight(wx, wz);
                            if (surf <= TerrainGenerator.SEA_LEVEL + 8 || surf > 135) continue;
                            for (int y = surf - 2; y >= TerrainGenerator.SEA_LEVEL + 3; y--) {
                                int roofId = ch.getStateId(lx, y + 2, lz);
                                boolean solidRoof = roofId != 0 && !com.mcjournal.block.BlockStateRegistry.getStateById(roofId).isLeaves();
                                boolean airPocket = ch.getStateId(lx, y + 1, lz) == 0 && ch.getStateId(lx, y, lz) == 0
                                        && ch.getStateId(lx, y - 1, lz) == 0 && ch.getStateId(lx, y - 2, lz) == 0;
                                boolean solidFloor = y - 3 > 1 && ch.getStateId(lx, y - 3, lz) != 0;
                                if (!solidRoof || !airPocket || !solidFloor) continue;
                                for (int[] d : dirs) {
                                    // Require completely open air ray from camera (9 blocks away) right into cave mouth
                                    boolean clearSightline = true;
                                    for (int step = 3; step <= 10; step++) {
                                        int sx = wx + d[0] * step;
                                        int sz = wz + d[1] * step;
                                        if (gen.computeHeight(sx, sz) > y - 1) {
                                            clearSightline = false;
                                            break;
                                        }
                                    }
                                    if (!clearSightline) continue;
                                    int ox = wx + d[0] * 10;
                                    int oz = wz + d[1] * 10;
                                    int camY = Math.max(y, gen.computeHeight(ox, oz) + 2);
                                    if (camY <= y + 2) {
                                        return new int[]{ox, camY, oz, (int) yawToward(wx - ox, wz - oz)};
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Fallback: steep mountain valley cliff shadow framing
        int[] mtn = findHighestSlopeSpot(gen, gen.getBiomeSampler(), cx0, cz0, 900);
        int standY = Math.max(TerrainGenerator.SEA_LEVEL + 14, gen.computeHeight(mtn[0], mtn[1]) + 6);
        return new int[]{mtn[0], standY, mtn[1], (int) yawToward(mtn[2] - mtn[0], mtn[3] - mtn[1])};
    }

    /**
     * Deterministically builds a small cobblestone, oak-log, and leaf-pergola shelter in the
     * temporary capture world ONLY (never modifies TerrainGenerator or user saves) so M6.5 can
     * inspect pillar/wall contact shadows, roof overhangs, doorway depth, and cutout pergola shadows.
     */
    private static void placeM6ContactTestStructure(ChunkManager cm, Viewpoint structVp) {
        int baseX = (int) Math.floor(structVp.x + 10.5f);
        int baseZ = (int) Math.floor(structVp.z - 12.5f);
        int groundY = (int) Math.floor(structVp.y - 5.8f);
        com.mcjournal.block.BlockState cobble = com.mcjournal.block.Blocks.COBBLESTONE.getDefaultState();
        com.mcjournal.block.BlockState stone = com.mcjournal.block.Blocks.STONE.getDefaultState();
        com.mcjournal.block.BlockState oakLog = com.mcjournal.block.Blocks.OAK_LOG.getDefaultState();
        com.mcjournal.block.BlockState oakLeaves = com.mcjournal.block.Blocks.OAK_LEAVES.getDefaultState();
        com.mcjournal.block.BlockState air = com.mcjournal.block.Blocks.AIR.getDefaultState();

        // Ensure surrounding plaza (including camera line of sight) is clear & level grass/cobble
        com.mcjournal.block.BlockState grass = com.mcjournal.block.Blocks.GRASS.getDefaultState();
        for (int dx = -12; dx <= 10; dx++) {
            for (int dz = -6; dz <= 14; dz++) {
                int wx = baseX + dx;
                int wz = baseZ + dz;
                for (int y = groundY - 4; y <= groundY; y++) {
                    if (dx >= -4 && dx <= 8 && dz >= -4 && dz <= 6 && y == groundY) {
                        cm.setBlockStateAt(wx, y, wz, (dx >= -3 && dx <= 3 && dz >= -3 && dz <= 3) ? cobble : grass);
                    } else if (y < groundY) {
                        cm.setBlockStateAt(wx, y, wz, stone);
                    } else {
                        cm.setBlockStateAt(wx, y, wz, grass);
                    }
                }
                for (int y = groundY + 1; y <= groundY + 9; y++) {
                    cm.setBlockStateAt(wx, y, wz, air);
                }
            }
        }
        // Shelter walls (7x7 footprint, front doorway open toward camera)
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                boolean isCorner = Math.abs(dx) == 3 && Math.abs(dz) == 3;
                boolean isEdge = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                if (!isEdge) continue;
                for (int y = groundY + 1; y <= groundY + 4; y++) {
                    boolean doorGap = (dz == 3 && dx >= -1 && dx <= 1 && y <= groundY + 3);
                    boolean windowGap = ((dx == -3 || dx == 3) && dz == 0 && y == groundY + 2);
                    if (doorGap || windowGap) continue;
                    cm.setBlockStateAt(baseX + dx, y, baseZ + dz, isCorner ? oakLog : cobble);
                }
            }
        }
        // Overhanging flat cobblestone + stone trim roof (+1 block eaves for clear contact shadow band)
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                cm.setBlockStateAt(baseX + dx, groundY + 5, baseZ + dz,
                        (Math.abs(dx) == 4 || Math.abs(dz) == 4) ? cobble : stone);
            }
        }
        // Adjacent oak leaf pergola casting perforated cutout shadows onto sunlit ground
        for (int y = groundY + 1; y <= groundY + 4; y++) {
            cm.setBlockStateAt(baseX + 7, y, baseZ - 2, oakLog);
            cm.setBlockStateAt(baseX + 7, y, baseZ + 2, oakLog);
        }
        for (int dx = 4; dx <= 8; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                cm.setBlockStateAt(baseX + dx, groundY + 5, baseZ + dz, oakLeaves);
            }
        }
        // Free-standing stone pillar in front for crisp ground shadow check
        for (int y = groundY + 1; y <= groundY + 4; y++) {
            cm.setBlockStateAt(baseX - 3, y, baseZ + 5, stone);
        }
        cm.flushDirtyChunks();
        // Rebuild dirty chunks synchronously so contact structure renders immediately
        int minCx = Math.floorDiv(baseX - 13, 16);
        int maxCx = Math.floorDiv(baseX + 11, 16);
        int minCz = Math.floorDiv(baseZ - 7, 16);
        int maxCz = Math.floorDiv(baseZ + 15, 16);
        for (int cz = minCz - 1; cz <= maxCz + 1; cz++) {
            for (int cx = minCx - 1; cx <= maxCx + 1; cx++) {
                cm.rebuildSingleMesh(cx, cz);
            }
        }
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

        // Deterministic M8 ambient particles (immediately clears pool when disabled or density=0)
        session.getParticleManager().populateDeterministic(
            SEED, cm, camera.getPosition(), camera.getLookDirection(), sunDir.y,
            Math.max(0.0f, RenderingConfig.fixedAnimationTime)
        );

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
            ShadowMapRenderer smr = renderer.getShadowMapRenderer();
            ParticleManager pm = session.getParticleManager();
            System.out.printf("  [SHOT] %-22s avg=%.2fms p50=%.2fms p95=%.2fms chunks=%d/%d sh=%d(%.2fms) amb=%d(dc=%d,%.3fms) sunY=%.3f%n",
                vp.id, avgMs, p50Ms, p95Ms,
                renderer.getChunkRenderer().getLastRenderedChunks(),
                cm.getLoadedChunkCount(),
                smr != null ? smr.getLastShadowChunks() : 0,
                smr != null ? smr.getLastCpuPassMs() : 0.0,
                pm != null ? pm.getAmbientCount() : 0,
                pm != null ? pm.getLastAmbientDrawCalls() : 0,
                pm != null ? (pm.getLastAmbientUpdateNanos() / 1_000_000.0) : 0.0,
                sunDir.y);
            AtmosphereState atm = renderer.getAtmosphereState();
            if (Math.abs(renderer.getLastMainWind() - renderer.getLastShadowWind()) > 1e-6f) {
                throw new IllegalStateException("Main/shadow wind mismatch: main=" + renderer.getLastMainWind() + " shadow=" + renderer.getLastShadowWind());
            }
            if (RenderingConfig.e5WeatherAtmosphereEnabled || vp.id.startsWith("e52b_")) {
                System.out.printf("         [E5.2b] cover=%.2f over=%.2f stm=%.2f mist=%.2f haze=%.2f fogS=%.2f wind=%.2f(sync=OK) lt=%.2f cOff=(%.3f,%.3f)%n",
                    atm.getCloudCover(), atm.getOvercast(), atm.getStorm(), atm.getMistStrength(),
                    atm.getMountainHaze(), atm.getWeatherFogScale(), atm.getEffectiveWindStrength(),
                    atm.getLightningFlash(), atm.getCloudOffsetX(), atm.getCloudOffsetZ());
            }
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
        sb.append("- **M2–M7 Feature Toggles:** `sky=").append(RenderingConfig.m2StylizedSkyEnabled)
          .append("` | `clouds=").append(RenderingConfig.m2CloudsEnabled)
          .append("` | `fog=").append(RenderingConfig.m2AtmosphericFogEnabled)
          .append("` | `m3Var=").append(RenderingConfig.m3SurfaceVariationEnabled)
          .append("` | `m4Water=").append(RenderingConfig.m4StylizedWaterEnabled)
          .append("` | `m5Foliage=").append(RenderingConfig.m5FoliageEnabled)
          .append("` | `m6Shadows=").append(RenderingConfig.m6ShadowsEnabled)
          .append(" (res=").append(RenderingConfig.m6ShadowResolution)
          .append(", dist=").append(RenderingConfig.m6ShadowDistance)
          .append(", str=").append(RenderingConfig.m6ShadowStrength)
          .append(", pcf=").append(RenderingConfig.m6ShadowPcfMode).append(")`")
          .append(" | `m7Biome=").append(RenderingConfig.m7BiomeAtmosphereEnabled)
          .append("` | `m7Sky=").append(RenderingConfig.m7SkyVisibilityEnabled)
          .append("` | `m8Particles=").append(RenderingConfig.m8AmbientParticlesEnabled)
          .append("(den=").append(RenderingConfig.m8ParticleDensity).append(")`\n");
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
