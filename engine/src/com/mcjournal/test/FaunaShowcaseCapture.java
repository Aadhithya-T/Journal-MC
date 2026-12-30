package com.mcjournal.test;

import com.mcjournal.client.Camera;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.client.fauna.FaunaModelDef;
import com.mcjournal.client.fauna.FaunaModelLibrary;
import com.mcjournal.client.fauna.FaunaRenderer;
import com.mcjournal.world.fauna.FaunaEntity;
import com.mcjournal.world.fauna.FaunaRegistry;
import com.mcjournal.world.fauna.FaunaSpecies;
import com.mcjournal.world.fauna.FaunaState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.Callbacks.glfwFreeCallbacks;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Standalone visual showcase capture harness for all 20 articulated 3D fauna species.
 *
 * <p>Renders 4 crisp 1280x720 PNGs using the real {@link FaunaRenderer},
 * {@code fauna_vertex.glsl}, {@code fauna_fragment.glsl}, and {@code FaunaPoseEvaluator}:</p>
 * <ul>
 *   <li>{@code build/fauna_showcase/fauna_showcase_day_1.png} — Biomes 1–5 (10 species, 2×5 stage)</li>
 *   <li>{@code build/fauna_showcase/fauna_showcase_day_2.png} — Biomes 6–10 (10 species, 2×5 stage)</li>
 *   <li>{@code build/fauna_showcase/fauna_showcase_twilight.png} — Dramatic dusk/midnight hero showcase</li>
 *   <li>{@code build/fauna_showcase/fauna_showcase_closeups.png} — 3×2 close-up inspection grid of 6 hero species</li>
 * </ul>
 */
public final class FaunaShowcaseCapture {

    public static final int WIDTH = 1280;
    public static final int HEIGHT = 720;
    private static final Path OUT_DIR = Path.of("build", "fauna_showcase");

    private static final String SKY_VERT = """
            #version 330 core
            out vec2 vUv;
            void main() {
                vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                gl_Position = vec4(pos, 0.9999, 1.0);
                vUv = pos * 0.5 + 0.5;
            }
            """;

    private static final String SKY_FRAG = """
            #version 330 core
            in vec2 vUv;
            uniform vec3 uZenithColor;
            uniform vec3 uHorizonColor;
            uniform vec3 uLowerColor;
            uniform vec3 uGlowDirColor;
            uniform vec2 uGlowPos;
            uniform float uGlowSize;
            uniform float uExposure;
            out vec4 fragColor;

            void main() {
                float h = clamp(vUv.y, 0.0, 1.0);
                vec3 sky = (h >= 0.44)
                    ? mix(uHorizonColor, uZenithColor, pow(clamp((h - 0.44) / 0.56, 0.0, 1.0), 0.72))
                    : mix(uLowerColor, uHorizonColor, smoothstep(0.0, 0.44, h));

                float d = length((vUv - uGlowPos) * vec2(1.777, 1.0));
                float glow = exp(-d * d / max(uGlowSize * uGlowSize, 0.0001));
                sky += uGlowDirColor * glow;

                vec3 exposed = max(sky * max(uExposure, 0.0), vec3(0.0));
                const float W = 1.8;
                vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
                vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));
                fragColor = vec4(displayColor, 1.0);
            }
            """;

    private static final String GROUND_VERT = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec3 aNormal;
            layout (location = 2) in vec3 aColor;
            layout (location = 3) in float aCheckerScale;

            uniform mat4 uProjection;
            uniform mat4 uView;
            uniform vec3 uCameraPos;

            out vec3 vWorldPos;
            out vec3 vNormal;
            out vec3 vColor;
            out float vCheckerScale;
            out float vFogDist;

            void main() {
                gl_Position = uProjection * uView * vec4(aPos, 1.0);
                vWorldPos = aPos;
                vNormal = aNormal;
                vColor = aColor;
                vCheckerScale = aCheckerScale;
                vFogDist = length(aPos - uCameraPos);
            }
            """;

    private static final String GROUND_FRAG = """
            #version 330 core
            in vec3 vWorldPos;
            in vec3 vNormal;
            in vec3 vColor;
            in float vCheckerScale;
            in float vFogDist;

            uniform vec3 uSunDir;
            uniform vec3 uDirectLightColor;
            uniform vec3 uSkyAmbientColor;
            uniform vec3 uGroundAmbientColor;
            uniform float uLightningFlash;
            uniform vec3 uFogColor;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform float uExposure;
            out vec4 fragColor;

            void main() {
                vec3 N = normalize(vNormal);
                vec3 L = normalize(uSunDir);

                vec3 baseColor = vColor;
                if (vCheckerScale > 0.01 && N.y > 0.5) {
                    float cx = floor(vWorldPos.x * vCheckerScale);
                    float cz = floor(vWorldPos.z * vCheckerScale);
                    float checker = mod(cx + cz, 2.0);
                    float tint = mix(0.91, 1.07, checker);
                    baseColor *= tint;
                }

                float upFactor = 0.5 + 0.5 * N.y;
                vec3 ambient = mix(uGroundAmbientColor, uSkyAmbientColor, upFactor);
                float rawDot = dot(N, L);
                float NdotL = max(0.0, rawDot);
                float wrapL = max(0.0, (rawDot + 0.35) / 1.35);
                vec3 lit = baseColor * (ambient + uDirectLightColor * mix(NdotL, wrapL, 0.35));

                float flash = max(uLightningFlash, 0.0);
                if (flash > 0.001) {
                    lit += baseColor * ((uSkyAmbientColor * 0.2 + vec3(0.75)) * flash);
                }

                float fogFactor = smoothstep(uFogStart, max(uFogEnd, uFogStart + 0.001), vFogDist);
                vec3 sceneLinear = mix(lit, uFogColor, fogFactor);

                vec3 exposed = max(sceneLinear * max(uExposure, 0.0), vec3(0.0));
                const float W = 1.8;
                vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
                vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));
                fragColor = vec4(displayColor, 1.0);
            }
            """;

    private record LightingPreset(
            Vector3f zenithColor,
            Vector3f horizonColor,
            Vector3f lowerColor,
            Vector3f glowColor,
            float glowX,
            float glowY,
            float glowSize,
            Vector3f sunDir,
            Vector3f directLightColor,
            Vector3f skyAmbientColor,
            Vector3f groundAmbientColor,
            float lightningFlash,
            Vector3f fogColor,
            float fogStart,
            float fogEnd,
            float exposure,
            double timeOfDayTicks,
            float stormIntensity,
            float skyVisibility
    ) {}

    private record SpecPlacement(
            String speciesId,
            float x,
            float groundY,
            float entityY,
            float z,
            float yaw,
            float pitch,
            float roll,
            float scale,
            FaunaState state,
            float animPhase,
            float animSpeed,
            float ageSeconds,
            float alertLookYaw,
            float alertLookPitch,
            boolean inWater,
            int tileTopHex,
            int tileSideHex,
            float tileHalfW,
            float tileHalfD,
            float checkerScale,
            float labelOffsetY
    ) {}

    private record LabelItem(
            String text,
            String subText,
            int screenX,
            int screenY,
            boolean alignCenter
    ) {}

    private int skyProgram = 0;
    private int skyVao = 0;
    private int groundProgram = 0;
    private int groundVao = 0;
    private int groundVbo = 0;
    private FloatBuffer groundBuffer;
    private FaunaRenderer faunaRenderer;
    private FaunaRegistry registry;

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT_DIR);
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();

        if (!glfwInit()) {
            throw new IllegalStateException("Failed to initialize GLFW");
        }

        long window = 0L;
        FaunaShowcaseCapture app = new FaunaShowcaseCapture();
        boolean prevFaunaEnabled = RenderingConfig.faunaEnabled;
        boolean prevShadowsEnabled = RenderingConfig.faunaContactShadowsEnabled;

        try {
            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_RESIZABLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);

            window = glfwCreateWindow(WIDTH, HEIGHT, "FaunaShowcaseCapture", 0L, 0L);
            if (window == 0L) {
                throw new IllegalStateException("Failed to create hidden OpenGL 3.3 Core GLFW window");
            }
            glfwMakeContextCurrent(window);
            glfwSwapInterval(0);
            GL.createCapabilities();

            RenderingConfig.faunaEnabled = true;
            RenderingConfig.faunaContactShadowsEnabled = true;

            app.init();

            Path outDay1 = OUT_DIR.resolve("fauna_showcase_day_1.png").toAbsolutePath();
            Path outDay2 = OUT_DIR.resolve("fauna_showcase_day_2.png").toAbsolutePath();
            Path outTwilight = OUT_DIR.resolve("fauna_showcase_twilight.png").toAbsolutePath();
            Path outCloseups = OUT_DIR.resolve("fauna_showcase_closeups.png").toAbsolutePath();

            app.captureDay1(outDay1);
            app.captureDay2(outDay2);
            app.captureTwilight(outTwilight);
            app.captureCloseups(outCloseups);

            System.out.println("[FaunaShowcaseCapture] Completed 4 showcase captures:");
            System.out.println("  - " + outDay1);
            System.out.println("  - " + outDay2);
            System.out.println("  - " + outTwilight);
            System.out.println("  - " + outCloseups);
        } finally {
            RenderingConfig.faunaEnabled = prevFaunaEnabled;
            RenderingConfig.faunaContactShadowsEnabled = prevShadowsEnabled;
            app.cleanup();
            if (window != 0L) {
                glfwFreeCallbacks(window);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
            errorCallback.free();
        }
    }

    private void init() {
        registry = FaunaRegistry.createDefaultRegistry();
        faunaRenderer = new FaunaRenderer();
        faunaRenderer.init();

        skyProgram = compileProgram(SKY_VERT, SKY_FRAG);
        skyVao = glGenVertexArrays();

        groundProgram = compileProgram(GROUND_VERT, GROUND_FRAG);
        groundVao = glGenVertexArrays();
        groundVbo = glGenBuffers();
        groundBuffer = MemoryUtil.memAllocFloat(64 * 36 * 10);

        glBindVertexArray(groundVao);
        glBindBuffer(GL_ARRAY_BUFFER, groundVbo);
        glBufferData(GL_ARRAY_BUFFER, (long) groundBuffer.capacity() * Float.BYTES, GL_DYNAMIC_DRAW);
        int stride = 10 * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0L);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 3L * Float.BYTES);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 3, GL_FLOAT, false, stride, 6L * Float.BYTES);
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(3, 1, GL_FLOAT, false, stride, 9L * Float.BYTES);
        glEnableVertexAttribArray(3);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
    }

    private void cleanup() {
        if (faunaRenderer != null) {
            faunaRenderer.cleanup();
            faunaRenderer = null;
        }
        if (groundBuffer != null) {
            MemoryUtil.memFree(groundBuffer);
            groundBuffer = null;
        }
        if (groundVbo != 0) {
            glDeleteBuffers(groundVbo);
            groundVbo = 0;
        }
        if (groundVao != 0) {
            glDeleteVertexArrays(groundVao);
            groundVao = 0;
        }
        if (groundProgram != 0) {
            glDeleteProgram(groundProgram);
            groundProgram = 0;
        }
        if (skyVao != 0) {
            glDeleteVertexArrays(skyVao);
            skyVao = 0;
        }
        if (skyProgram != 0) {
            glDeleteProgram(skyProgram);
            skyProgram = 0;
        }
    }

    private LightingPreset dayLighting() {
        return new LightingPreset(
                srgbToLinear(0x3B7BC2),
                srgbToLinear(0xBFD9EC),
                srgbToLinear(0x8EA8A0),
                srgbToLinear(0xFFF3D4).mul(0.55f),
                0.78f, 0.80f, 0.19f,
                new Vector3f(0.46f, 0.72f, 0.52f).normalize(),
                new Vector3f(1.25f, 1.15f, 0.98f),
                new Vector3f(0.46f, 0.56f, 0.72f),
                new Vector3f(0.26f, 0.27f, 0.22f),
                0.0f,
                srgbToLinear(0xBFD9EC),
                32.0f, 95.0f,
                1.0f,
                5400.0,
                0.0f,
                1.0f
        );
    }

    private LightingPreset twilightLighting() {
        return new LightingPreset(
                srgbToLinear(0x0B1328),
                srgbToLinear(0x1E2F57),
                srgbToLinear(0x0E172D),
                srgbToLinear(0x8DB0E8).mul(0.42f),
                0.24f, 0.78f, 0.16f,
                new Vector3f(-0.38f, 0.62f, 0.68f).normalize(),
                new Vector3f(0.32f, 0.42f, 0.68f),
                new Vector3f(0.14f, 0.19f, 0.34f),
                new Vector3f(0.06f, 0.08f, 0.14f),
                0.14f,
                srgbToLinear(0x1A284A),
                20.0f, 70.0f,
                1.08f,
                18000.0,
                0.58f,
                0.92f
        );
    }

    private void captureDay1(Path outPath) throws Exception {
        LightingPreset light = dayLighting();

        // 2 rows x 5 columns; elevated back terrace keeps silhouettes & labels completely clear
        float[] xs = {-6.8f, -3.4f, 0.0f, 3.4f, 6.8f};
        float frontZ = 2.9f;
        float backZ = -2.8f;
        float frontGroundY = 0.0f;
        float backGroundY = 2.15f;

        List<SpecPlacement> specs = List.of(
                // Row 1 (front): plains, forest, mountains
                new SpecPlacement("meadow_hare", xs[0], frontGroundY, frontGroundY + 0.0f, frontZ,
                        0.72f, 0f, 0f, 1.14f, FaunaState.WANDER, 0.65f, 1.0f, 0.5f, 0.12f, -0.05f,
                        false, 0x7FA858, 0x5B7A3E, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("amber_stag", xs[1], frontGroundY, frontGroundY + 0.0f, frontZ,
                        0.76f, 0f, 0f, 1.0f, FaunaState.WANDER, 0.85f, 0.72f, 0.6f, -0.10f, -0.04f,
                        false, 0x82AB5B, 0x5E7E41, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("rust_fox", xs[2], frontGroundY, frontGroundY + 0.0f, frontZ,
                        -0.76f, 0f, 0f, 1.12f, FaunaState.WANDER, 0.90f, 0.95f, 0.7f, 0.15f, -0.04f,
                        false, 0x5D8648, 0x426134, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("canopy_owl", xs[3], frontGroundY, frontGroundY + 0.62f, frontZ,
                        0.46f, 0.04f, -0.04f, 1.12f, FaunaState.SOAR, 0.22f, 0.85f, 0.5f, -0.15f, 0.04f,
                        false, 0x5A8247, 0x405E33, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("crag_ibex", xs[4], frontGroundY, frontGroundY + 0.0f, frontZ,
                        -0.78f, 0f, 0f, 1.0f, FaunaState.WANDER, 0.78f, 0.75f, 0.9f, 0.08f, -0.05f,
                        false, 0x8D9297, 0x62676C, 1.44f, 1.50f, 1.5f, -0.26f),

                // Row 2 (back, elevated): mountains, desert, ocean
                new SpecPlacement("ridge_eagle", xs[0], backGroundY, backGroundY + 0.95f, backZ,
                        0.52f, 0.06f, 0.05f, 1.05f, FaunaState.SOAR, 0.18f, 0.90f, 0.4f, -0.12f, 0.04f,
                        false, 0x898F96, 0x5F656C, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("dune_fennec", xs[1], backGroundY, backGroundY + 0.0f, backZ,
                        0.72f, 0f, 0f, 1.12f, FaunaState.WANDER, 0.62f, 0.95f, 0.6f, 0.10f, -0.05f,
                        false, 0xD8BC87, 0xA88E5E, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("sand_strider", xs[2], backGroundY, backGroundY + 0.0f, backZ,
                        -0.84f, 0f, 0f, 0.92f, FaunaState.WANDER, 0.92f, 0.80f, 0.5f, 0.12f, -0.02f,
                        false, 0xD6B982, 0xA68B5A, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("tide_dolphin", xs[3], backGroundY, backGroundY + 0.78f, backZ,
                        1.05f, -0.12f, 0.04f, 1.05f, FaunaState.LEAP, 0.35f, 0.95f, 0.8f, 0f, 0f,
                        false, 0x3D8FB8, 0x286280, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("reef_ray", xs[4], backGroundY, backGroundY + 0.62f, backZ,
                        -0.68f, -0.12f, 0.10f, 1.0f, FaunaState.SWIM, 0.85f, 0.95f, 0.7f, 0f, 0f,
                        false, 0x3582AA, 0x235875, 1.44f, 1.50f, 1.5f, -0.26f)
        );

        Camera cam = makeCamera(0.0f, 4.95f, 16.0f, 0.0f, 11.4f, 40.0f);
        renderStageToPng(
                outPath, cam, light, specs,
                "FAUNA SHOWCASE 1 / 2  —  Biomes 1–5 (Day)",
                "Plains  •  Forest  •  Mountains  •  Desert  •  Ocean   |   Real FaunaRenderer + fauna_vertex/fragment.glsl"
        );
    }

    private void captureDay2(Path outPath) throws Exception {
        LightingPreset light = dayLighting();

        float[] xs = {-6.8f, -3.4f, 0.0f, 3.4f, 6.8f};
        float frontZ = 2.9f;
        float backZ = -2.8f;
        float frontGroundY = 0.0f;
        float backGroundY = 2.15f;

        List<SpecPlacement> specs = List.of(
                // Row 1 (front): driftcoast, static_moor, stormwood
                new SpecPlacement("salt_gull", xs[0], frontGroundY, frontGroundY + 0.78f, frontZ,
                        0.55f, 0.04f, -0.05f, 1.15f, FaunaState.SOAR, 0.24f, 0.85f, 0.6f, -0.12f, 0.02f,
                        false, 0x8BA5B2, 0x5E727D, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("pebble_crab", xs[1], frontGroundY, frontGroundY + 0.0f, frontZ,
                        0.32f, 0f, 0f, 1.18f, FaunaState.ALERT, 0.60f, 0.80f, 0.24f, 0f, 0f,
                        false, 0xB8A68C, 0x877863, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("heather_ox", xs[2], frontGroundY, frontGroundY + 0.0f, frontZ,
                        0.82f, 0f, 0f, 0.96f, FaunaState.WANDER, 0.76f, 0.70f, 0.8f, -0.10f, -0.03f,
                        false, 0x7A725E, 0x575142, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("moor_raven", xs[3], frontGroundY, frontGroundY + 0.72f, frontZ,
                        -0.52f, 0.04f, 0.06f, 1.12f, FaunaState.SOAR, 0.16f, 0.90f, 0.5f, 0.10f, 0.04f,
                        false, 0x756F63, 0x524D45, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("moss_boar", xs[4], frontGroundY, frontGroundY + 0.0f, frontZ,
                        -0.78f, 0f, 0f, 1.08f, FaunaState.WANDER, 0.88f, 0.85f, 0.6f, 0.08f, -0.04f,
                        false, 0x516846, 0x394A31, 1.44f, 1.50f, 1.5f, -0.26f),

                // Row 2 (back, elevated): stormwood, lantern_valley, mirror_tarn
                new SpecPlacement("storm_wolf", xs[0], backGroundY, backGroundY + 0.0f, backZ,
                        0.82f, 0f, 0f, 1.05f, FaunaState.WANDER, 0.90f, 0.88f, 0.7f, -0.12f, -0.05f,
                        false, 0x4E604A, 0x374434, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("lantern_moth", xs[1], backGroundY, backGroundY + 0.86f, backZ,
                        0.30f, 0.52f, 0.03f, 1.25f, FaunaState.SOAR, 0.18f, 0.85f, 0.8f, 0f, 0f,
                        false, 0x547A6A, 0x3B574B, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("sunbill_crane", xs[2], backGroundY, backGroundY + 0.0f, backZ,
                        -0.72f, 0f, 0f, 1.0f, FaunaState.WANDER, 0.68f, 0.62f, 0.9f, 0.14f, -0.04f,
                        false, 0x628A6C, 0x46634D, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("frost_leopard", xs[3], backGroundY, backGroundY + 0.0f, backZ,
                        0.92f, 0f, 0f, 1.02f, FaunaState.WANDER, 0.84f, 0.85f, 0.6f, -0.18f, -0.05f,
                        false, 0xB8C7D2, 0x84919B, 1.44f, 1.50f, 1.5f, -0.26f),
                new SpecPlacement("tarn_swan", xs[4], backGroundY, backGroundY + 0.72f, backZ,
                        -0.60f, 0.02f, 0.04f, 1.02f, FaunaState.SOAR, 0.18f, 0.80f, 0.5f, 0.10f, 0f,
                        false, 0x5D8FA8, 0x426678, 1.44f, 1.50f, 1.5f, -0.26f)
        );

        Camera cam = makeCamera(0.0f, 4.95f, 16.0f, 0.0f, 11.4f, 40.0f);
        renderStageToPng(
                outPath, cam, light, specs,
                "FAUNA SHOWCASE 2 / 2  —  Biomes 6–10 (Day)",
                "Driftcoast  •  Static Moor  •  Stormwood  •  Lantern Valley  •  Mirror Tarn   |   Real FaunaRenderer + fauna_vertex/fragment.glsl"
        );
    }

    private void captureTwilight(Path outPath) throws Exception {
        LightingPreset light = twilightLighting();

        // Non-overlapping pedestals (tileHalfW = 1.04 => 2.08 wide vs 2.48 spacing => clean 0.40 gaps)
        List<SpecPlacement> specs = List.of(
                new SpecPlacement("lantern_moth", -4.96f, 0.0f, 1.05f, 0.20f,
                        0.28f, 0.58f, 0.04f, 1.28f, FaunaState.SOAR, 0.16f, 0.90f, 0.7f, 0f, 0f,
                        false, 0x1D363A, 0x132426, 1.04f, 1.28f, 1.6f, -0.22f),
                new SpecPlacement("storm_wolf", -2.48f, 0.0f, 0.0f, 0.10f,
                        0.96f, 0f, 0f, 1.14f, FaunaState.HOWL, 0.35f, 0.0f, 0.45f, 0f, 0f,
                        false, 0x222938, 0x171C27, 1.04f, 1.28f, 1.6f, -0.22f),
                new SpecPlacement("canopy_owl", 0.00f, 0.0f, 0.94f, 0.25f,
                        -0.28f, 0.04f, -0.05f, 1.15f, FaunaState.SOAR, 0.22f, 0.90f, 0.5f, 0.12f, 0.04f,
                        false, 0x222C2A, 0x171F1E, 1.04f, 1.28f, 1.6f, -0.22f),
                new SpecPlacement("frost_leopard", 2.48f, 0.0f, 0.0f, 0.05f,
                        -1.02f, 0f, 0f, 1.06f, FaunaState.ALERT, 0.55f, 0.40f, 0.8f, 0.24f, -0.06f,
                        false, 0x3A475B, 0x27303E, 1.04f, 1.28f, 1.6f, -0.22f),
                new SpecPlacement("tarn_swan", 4.96f, 0.0f, 0.04f, 0.20f,
                        -0.84f, 0f, 0f, 1.12f, FaunaState.SWIM, 0.40f, 0.35f, 0.6f, 0.16f, -0.03f,
                        false, 0x1E364D, 0x142536, 1.04f, 1.28f, 1.6f, -0.22f)
        );

        Camera cam = makeCamera(0.0f, 2.55f, 10.6f, 0.0f, 9.6f, 40.0f);
        renderStageToPng(
                outPath, cam, light, specs,
                "FAUNA SHOWCASE  —  Twilight & Bioluminescence",
                "Midnight (18000t)  •  Storm 0.58  •  Lightning Flash 0.14  •  Lantern Moth, Storm Wolf, Canopy Owl, Frost Leopard, Tarn Swan"
        );
    }

    private void captureCloseups(Path outPath) throws Exception {
        LightingPreset light = dayLighting();

        List<SpecPlacement> heroes = List.of(
                new SpecPlacement("amber_stag", 0f, 0f, 0f, 0f,
                        0.72f, 0f, 0f, 1.0f, FaunaState.ALERT, 0.4f, 0.0f, 0.4f, -0.18f, -0.05f,
                        false, 0x82AB5B, 0x5E7E41, 2.2f, 2.2f, 1.6f, 0f),
                new SpecPlacement("sand_strider", 0f, 0f, 0f, 0f,
                        -0.86f, 0f, 0f, 1.0f, FaunaState.WANDER, 0.80f, 0.65f, 0.5f, 0.14f, -0.02f,
                        false, 0xD6B982, 0xA68B5A, 2.2f, 2.2f, 1.6f, 0f),
                new SpecPlacement("pebble_crab", 0f, 0f, 0f, 0f,
                        0.38f, 0f, 0f, 1.0f, FaunaState.ALERT, 0.55f, 0.60f, 0.24f, 0f, 0f,
                        false, 0xB8A68C, 0x877863, 2.2f, 2.2f, 1.6f, 0f),
                new SpecPlacement("tide_dolphin", 0f, 0f, 0.58f, 0f,
                        1.15f, -0.10f, 0.04f, 1.0f, FaunaState.LEAP, 0.35f, 0.90f, 0.6f, 0f, 0f,
                        false, 0x3D8FB8, 0x286280, 2.2f, 2.2f, 1.6f, 0f),
                new SpecPlacement("ridge_eagle", 0f, 0f, 0.72f, 0f,
                        0.58f, 0.08f, -0.06f, 1.0f, FaunaState.SOAR, 0.20f, 0.85f, 0.4f, -0.12f, 0.04f,
                        false, 0x898F96, 0x5F656C, 2.2f, 2.2f, 1.6f, 0f),
                new SpecPlacement("heather_ox", 0f, 0f, 0f, 0f,
                        0.76f, 0f, 0f, 1.0f, FaunaState.WANDER, 0.72f, 0.55f, 0.7f, -0.10f, -0.03f,
                        false, 0x7A725E, 0x575142, 2.2f, 2.2f, 1.6f, 0f)
        );

        // Tight per-hero camera parameters (camY, camZ, pitchDeg, fovDeg)
        float[][] camParams = {
                {1.75f, 5.45f, 5.0f,  38f},  // amber_stag (full antlers + hooves)
                {1.95f, 5.05f, 10.0f, 38f},  // sand_strider (saddle hump & neck)
                {0.92f, 1.95f, 19.5f, 35f},  // pebble_crab (pincers & eyestalks)
                {1.25f, 4.10f, 7.5f,  37f},  // tide_dolphin (snout, dorsal, tail fluke)
                {1.32f, 3.85f, 9.0f,  38f},  // ridge_eagle (beak, crown, wings)
                {1.62f, 4.95f, 9.5f,  37f}   // heather_ox (horns, muzzle, hooves)
        };

        int cols = 3;
        int rows = 2;
        int cellW = WIDTH / cols;
        int cellH = HEIGHT / rows;

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(0.08f, 0.11f, 0.15f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        glEnable(GL_SCISSOR_TEST);

        List<LabelItem> labels = new ArrayList<>();
        for (int i = 0; i < heroes.size(); i++) {
            SpecPlacement sp = heroes.get(i);
            FaunaSpecies species = registry.getSpecies(sp.speciesId);
            int col = i % cols;
            int rowTop = i / cols; // 0 = top row, 1 = bottom row
            int glY = HEIGHT - (rowTop + 1) * cellH;
            int glX = col * cellW;
            // Small crisp 2px divider gutter
            int vx = glX + 2;
            int vy = glY + 2;
            int vw = cellW - 4;
            int vh = cellH - 4;

            glViewport(vx, vy, vw, vh);
            glScissor(vx, vy, vw, vh);
            glClear(GL_DEPTH_BUFFER_BIT);

            float[] cp = camParams[i];
            Camera cam = new Camera();
            cam.setPosition(0.0f, cp[0], cp[1]);
            cam.setYaw(0.0f);
            cam.setPitch(cp[2]);
            cam.setFov(cp[3]);
            cam.updateProjection((float) vw / (float) vh);
            cam.updateView();

            drawSky(light);
            drawGroundSlabs(cam, light, List.of(sp));
            FaunaEntity entity = createEntity(i + 1L, species, sp);
            faunaRenderer.renderEntities(
                    List.of(entity), cam, null, 0.0f,
                    light.timeOfDayTicks, light.stormIntensity,
                    light.sunDir, light.directLightColor, light.skyAmbientColor,
                    light.groundAmbientColor, light.lightningFlash,
                    light.fogColor, light.fogStart, light.fogEnd,
                    1.0f, false, false, light.exposure, true
            );

            labels.add(new LabelItem(
                    species.displayName(),
                    species.homeBiomeId() + "  •  " + sp.state.name(),
                    glX + 14,
                    rowTop * cellH + cellH - 18,
                    false
            ));
        }

        glDisable(GL_SCISSOR_TEST);
        glViewport(0, 0, WIDTH, HEIGHT);

        BufferedImage img = readFramebuffer();
        drawOverlay(img,
                "FAUNA SHOWCASE  —  Hero Close-Ups",
                "Detail inspection: antlers, hooves, pincers, beaks, fins & horns",
                labels, true);
        writePng(img, outPath);
    }

    private void renderStageToPng(Path outPath,
                                  Camera cam,
                                  LightingPreset light,
                                  List<SpecPlacement> specs,
                                  String title,
                                  String subtitle) throws Exception {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, WIDTH, HEIGHT);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

        drawSky(light);
        drawGroundSlabs(cam, light, specs);

        List<FaunaEntity> entities = new ArrayList<>(specs.size());
        long nextId = 1L;
        for (SpecPlacement sp : specs) {
            FaunaSpecies species = registry.getSpecies(sp.speciesId);
            if (species == null) {
                throw new IllegalStateException("Unknown species: " + sp.speciesId);
            }
            entities.add(createEntity(nextId++, species, sp));
        }

        faunaRenderer.renderEntities(
                entities, cam, null, 0.0f,
                light.timeOfDayTicks, light.stormIntensity,
                light.sunDir, light.directLightColor, light.skyAmbientColor,
                light.groundAmbientColor, light.lightningFlash,
                light.fogColor, light.fogStart, light.fogEnd,
                1.0f, false, false, light.exposure, true
        );

        Matrix4f vp = new Matrix4f(cam.getProjectionMatrix()).mul(cam.getViewMatrix());
        List<LabelItem> labels = new ArrayList<>(specs.size());
        for (SpecPlacement sp : specs) {
            FaunaSpecies species = registry.getSpecies(sp.speciesId);
            Vector4f clip = new Vector4f(sp.x, sp.groundY + sp.labelOffsetY, sp.z + sp.tileHalfD * 0.92f, 1.0f);
            vp.transform(clip);
            if (clip.w > 0.001f) {
                float ndcX = clip.x / clip.w;
                float ndcY = clip.y / clip.w;
                int sx = Math.round((ndcX * 0.5f + 0.5f) * WIDTH);
                int sy = Math.round((1.0f - (ndcY * 0.5f + 0.5f)) * HEIGHT);
                sy = Math.min(HEIGHT - 14, Math.max(58, sy + 14));
                labels.add(new LabelItem(
                        species.displayName(),
                        species.homeBiomeId() + " (" + sp.state.name().toLowerCase() + ")",
                        sx, sy, true
                ));
            }
        }

        BufferedImage img = readFramebuffer();
        drawOverlay(img, title, subtitle, labels, false);
        writePng(img, outPath);
    }

    private FaunaEntity createEntity(long id, FaunaSpecies species, SpecPlacement sp) {
        FaunaModelDef model = FaunaModelLibrary.getModel(species.id());
        if (model == null) {
            throw new IllegalStateException("Missing FaunaModelDef for " + species.id());
        }
        // Allow showcase scaling outside species spawn clamp if requested for tiny critters
        FaunaEntity e = new FaunaEntity(id, species, sp.x, sp.entityY, sp.z, sp.yaw, sp.scale, (int) (id * 37));
        e.setPitch(sp.pitch);
        e.setRoll(sp.roll);
        e.setState(sp.state);
        e.setAnimPhase(sp.animPhase);
        e.setAnimSpeed(sp.animSpeed);
        e.setAgeSeconds(sp.ageSeconds);
        e.setAlertLookYaw(sp.alertLookYaw);
        e.setAlertLookPitch(sp.alertLookPitch);
        e.setGroundY(sp.groundY);
        e.setOnGround(!sp.inWater && Math.abs(sp.entityY - sp.groundY) < 0.02f);
        e.setInWater(sp.inWater);
        e.setSkyVisibility(0.96f);
        e.setFadeAlpha(1.0f);
        e.snapPrevious();
        return e;
    }

    private Camera makeCamera(float x, float y, float z, float yawDeg, float pitchDeg, float fovDeg) {
        Camera cam = new Camera();
        cam.setPosition(x, y, z);
        cam.setYaw(yawDeg);
        cam.setPitch(pitchDeg);
        cam.setFov(fovDeg);
        cam.updateProjection((float) WIDTH / (float) HEIGHT);
        cam.updateView();
        return cam;
    }

    private void drawSky(LightingPreset light) {
        glDisable(GL_DEPTH_TEST);
        glDepthMask(false);
        glDisable(GL_CULL_FACE);
        glDisable(GL_BLEND);

        glUseProgram(skyProgram);
        setUniformVec3(skyProgram, "uZenithColor", light.zenithColor);
        setUniformVec3(skyProgram, "uHorizonColor", light.horizonColor);
        setUniformVec3(skyProgram, "uLowerColor", light.lowerColor);
        setUniformVec3(skyProgram, "uGlowDirColor", light.glowColor);
        glUniform2f(glGetUniformLocation(skyProgram, "uGlowPos"), light.glowX, light.glowY);
        glUniform1f(glGetUniformLocation(skyProgram, "uGlowSize"), light.glowSize);
        glUniform1f(glGetUniformLocation(skyProgram, "uExposure"), light.exposure);

        glBindVertexArray(skyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
        glUseProgram(0);
        glDepthMask(true);
    }

    private void drawGroundSlabs(Camera cam, LightingPreset light, List<SpecPlacement> specs) {
        groundBuffer.clear();
        int verts = 0;
        float slabThick = 0.24f;
        for (SpecPlacement sp : specs) {
            Vector3f topCol = srgbToLinear(sp.tileTopHex);
            Vector3f sideCol = srgbToLinear(sp.tileSideHex);
            verts += emitBox(
                    sp.x - sp.tileHalfW, sp.groundY - slabThick, sp.z - sp.tileHalfD,
                    sp.x + sp.tileHalfW, sp.groundY, sp.z + sp.tileHalfD,
                    topCol, sideCol, sp.checkerScale
            );
        }
        groundBuffer.flip();

        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(true);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glDisable(GL_BLEND);

        glUseProgram(groundProgram);
        setUniformMat4(groundProgram, "uProjection", cam.getProjectionMatrix());
        setUniformMat4(groundProgram, "uView", cam.getViewMatrix());
        setUniformVec3(groundProgram, "uCameraPos", cam.getPosition());
        setUniformVec3(groundProgram, "uSunDir", light.sunDir);
        setUniformVec3(groundProgram, "uDirectLightColor", light.directLightColor);
        setUniformVec3(groundProgram, "uSkyAmbientColor", light.skyAmbientColor);
        setUniformVec3(groundProgram, "uGroundAmbientColor", light.groundAmbientColor);
        glUniform1f(glGetUniformLocation(groundProgram, "uLightningFlash"), light.lightningFlash);
        setUniformVec3(groundProgram, "uFogColor", light.fogColor);
        glUniform1f(glGetUniformLocation(groundProgram, "uFogStart"), light.fogStart);
        glUniform1f(glGetUniformLocation(groundProgram, "uFogEnd"), light.fogEnd);
        glUniform1f(glGetUniformLocation(groundProgram, "uExposure"), light.exposure);

        glBindVertexArray(groundVao);
        glBindBuffer(GL_ARRAY_BUFFER, groundVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0L, groundBuffer);
        glDrawArrays(GL_TRIANGLES, 0, verts);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
        glUseProgram(0);
    }

    private int emitBox(float x0, float y0, float z0, float x1, float y1, float z1,
                        Vector3f topCol, Vector3f sideCol, float checkerScale) {
        // Top (+Y)
        putQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0, topCol, checkerScale);
        // Bottom (-Y)
        putQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0, sideCol, 0f);
        // Front (+Z)
        putQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, sideCol, 0f);
        // Back (-Z)
        putQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, sideCol, 0f);
        // Right (+X)
        putQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, sideCol, 0f);
        // Left (-X)
        putQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, sideCol, 0f);
        return 36;
    }

    private void putQuad(float ax, float ay, float az,
                         float bx, float by, float bz,
                         float cx, float cy, float cz,
                         float dx, float dy, float dz,
                         float nx, float ny, float nz,
                         Vector3f col, float checkerScale) {
        putGroundVert(ax, ay, az, nx, ny, nz, col, checkerScale);
        putGroundVert(bx, by, bz, nx, ny, nz, col, checkerScale);
        putGroundVert(cx, cy, cz, nx, ny, nz, col, checkerScale);
        putGroundVert(ax, ay, az, nx, ny, nz, col, checkerScale);
        putGroundVert(cx, cy, cz, nx, ny, nz, col, checkerScale);
        putGroundVert(dx, dy, dz, nx, ny, nz, col, checkerScale);
    }

    private void putGroundVert(float x, float y, float z, float nx, float ny, float nz,
                               Vector3f col, float checkerScale) {
        groundBuffer.put(x).put(y).put(z)
                    .put(nx).put(ny).put(nz)
                    .put(col.x).put(col.y).put(col.z)
                    .put(checkerScale);
    }

    private BufferedImage readFramebuffer() {
        ByteBuffer pixels = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
        try {
            glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < HEIGHT; y++) {
                int srcRow = (HEIGHT - 1 - y) * WIDTH * 4;
                for (int x = 0; x < WIDTH; x++) {
                    int idx = srcRow + x * 4;
                    int r = pixels.get(idx) & 0xFF;
                    int g = pixels.get(idx + 1) & 0xFF;
                    int b = pixels.get(idx + 2) & 0xFF;
                    image.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            return image;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private void drawOverlay(BufferedImage img,
                             String title,
                             String subtitle,
                             List<LabelItem> labels,
                             boolean gridMode) {
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            // Header bar (compact auto-sized pill centered at top in grid close-up mode)
            if (gridMode) {
                g.setFont(new Font("SansSerif", Font.BOLD, 13));
                String compact = title + "   |   antlers, hooves, pincers, beaks, fins & horns";
                FontMetrics fm = g.getFontMetrics();
                int pw = fm.stringWidth(compact) + 28;
                g.setColor(new Color(10, 14, 22, 185));
                g.fillRoundRect((WIDTH - pw) / 2, 6, pw, 26, 8, 8);
                g.setColor(new Color(245, 248, 252));
                g.drawString(compact, (WIDTH - fm.stringWidth(compact)) / 2, 23);
            } else {
                g.setColor(new Color(10, 14, 22, 170));
                g.fillRect(0, 0, WIDTH, 50);
                g.setFont(new Font("SansSerif", Font.BOLD, 18));
                g.setColor(new Color(245, 248, 252));
                g.drawString(title, 18, 24);
                g.setFont(new Font("SansSerif", Font.PLAIN, 12));
                g.setColor(new Color(185, 202, 224));
                g.drawString(subtitle, 18, 41);
            }

            Font nameFont = new Font("SansSerif", Font.BOLD, 13);
            Font subFont = new Font("SansSerif", Font.PLAIN, 10);
            FontMetrics fmName = g.getFontMetrics(nameFont);
            FontMetrics fmSub = g.getFontMetrics(subFont);

            for (LabelItem item : labels) {
                int w = Math.max(fmName.stringWidth(item.text), fmSub.stringWidth(item.subText)) + 16;
                int h = 30;
                int boxX = item.alignCenter ? (item.screenX - w / 2) : item.screenX;
                int boxY = item.screenY - h + 6;
                boxX = Math.max(4, Math.min(WIDTH - w - 4, boxX));
                boxY = Math.max(54, Math.min(HEIGHT - h - 4, boxY));

                g.setColor(new Color(12, 16, 24, 178));
                g.fillRoundRect(boxX, boxY, w, h, 7, 7);
                g.setColor(new Color(255, 255, 255, 34));
                g.drawRoundRect(boxX, boxY, w, h, 7, 7);

                g.setFont(nameFont);
                g.setColor(new Color(246, 248, 252));
                int tx = item.alignCenter ? (boxX + (w - fmName.stringWidth(item.text)) / 2) : (boxX + 8);
                g.drawString(item.text, tx, boxY + 13);

                g.setFont(subFont);
                g.setColor(new Color(176, 198, 222));
                int sx = item.alignCenter ? (boxX + (w - fmSub.stringWidth(item.subText)) / 2) : (boxX + 8);
                g.drawString(item.subText, sx, boxY + 25);
            }
        } finally {
            g.dispose();
        }
    }

    private static void writePng(BufferedImage img, Path outPath) throws Exception {
        File file = outPath.toFile();
        ImageIO.write(img, "PNG", file);
    }

    private static Vector3f srgbToLinear(int rgbHex) {
        float r = ((rgbHex >> 16) & 0xFF) / 255.0f;
        float g = ((rgbHex >> 8) & 0xFF) / 255.0f;
        float b = (rgbHex & 0xFF) / 255.0f;
        return new Vector3f(
                (float) Math.pow(r, 2.2),
                (float) Math.pow(g, 2.2),
                (float) Math.pow(b, 2.2)
        );
    }

    private static int compileProgram(String vertSrc, String fragSrc) {
        int vs = compileShader(GL_VERTEX_SHADER, vertSrc);
        int fs = compileShader(GL_FRAGMENT_SHADER, fragSrc);
        int prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        if (glGetProgrami(prog, GL_LINK_STATUS) == 0) {
            String log = glGetProgramInfoLog(prog, 1024);
            glDeleteShader(vs);
            glDeleteShader(fs);
            glDeleteProgram(prog);
            throw new IllegalStateException("Shader link error: " + log);
        }
        glDetachShader(prog, vs);
        glDetachShader(prog, fs);
        glDeleteShader(vs);
        glDeleteShader(fs);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int s = glCreateShader(type);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
            String log = glGetShaderInfoLog(s, 1024);
            glDeleteShader(s);
            throw new IllegalStateException("Shader compile error: " + log);
        }
        return s;
    }

    private static void setUniformVec3(int prog, String name, Vector3f v) {
        glUniform3f(glGetUniformLocation(prog, name), v.x, v.y, v.z);
    }

    private static void setUniformMat4(int prog, String name, Matrix4f m) {
        float[] arr = new float[16];
        m.get(arr);
        glUniformMatrix4fv(glGetUniformLocation(prog, name), false, arr);
    }
}
