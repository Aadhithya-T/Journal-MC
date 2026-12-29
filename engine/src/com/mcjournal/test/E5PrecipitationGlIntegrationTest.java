package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.*;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.environment.*;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL33.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * E5.3b-3 live OpenGL 3.3 Core integration and shader verification suite.
 *
 * <p>Covers:</p>
 * <ol>
 *   <li>Live compile &amp; link of {@code precipitation_vertex.glsl} and {@code precipitation_fragment.glsl}</li>
 *   <li>Exact active uniform enumeration (all 15 uniforms, types, valid locations)</li>
 *   <li>Exact vertex &amp; instance attribute layout (locations 0..4, sizes, strides, offsets, divisors, VBO bindings, buffer capacity)</li>
 *   <li>Separate ground ambient, sky ambient, and direct light with lightning flash applied exactly once</li>
 *   <li>OpenGL state capture &amp; restoration across all 13 tracked state items (both polarities)</li>
 *   <li>Init failure rollback, idempotent double init, and repeated cleanup</li>
 *   <li>Full {@link GameRenderer} + {@link WorldSession} lifecycle: world switching (both via title and direct),
 *       underwater suppression, live rain/snow draw, first-person hand rendering after precipitation, and shutdown</li>
 * </ol>
 */
public class E5PrecipitationGlIntegrationTest {

    private static final int WIDTH = 640;
    private static final int HEIGHT = 360;
    private static long window = NULL;

    private static final class OffscreenWindow extends Window {
        private final long handle;

        OffscreenWindow(long handle) {
            super("E5PrecipitationGlIntegrationTest", WIDTH, HEIGHT);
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

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("   RUNNING E5.3b-3: LIVE OPENGL 3.3 & GAMERENDERER INTEGRATION   ");
        System.out.println("=================================================================");

        boolean prevPrecip = RenderingConfig.e5PrecipitationEnabled;
        boolean prevWeather = RenderingConfig.e5WeatherAtmosphereEnabled;
        float prevFixedTime = RenderingConfig.fixedAnimationTime;
        int prevDebug = RenderingConfig.currentDebugMode;
        int prevRainMax = RenderingConfig.e5RainMaxParticles;
        int prevSnowMax = RenderingConfig.e5SnowMaxParticles;

        initGLContext();
        try {
            System.out.printf("GL Context: vendor='%s' renderer='%s' version='%s' glsl='%s'%n",
                    glGetString(GL_VENDOR), glGetString(GL_RENDERER),
                    glGetString(GL_VERSION), glGetString(GL_SHADING_LANGUAGE_VERSION));
            clearGlErrors();

            testShaderCompileLinkAndUniforms();
            testInstanceAttributeLayoutAndBuffers();
            testSeparateLightingAndSingleLightningFlash();
            testOpenGlStateRestorationBothPolarities();
            testInitFailureRollbackAndRepeatedCleanup();
            testGameRendererFullLifecycle();

            System.out.println("\n>>> ALL E5.3b-3 LIVE OPENGL 3.3 INTEGRATION TESTS PASSED! <<<\n");
        } finally {
            RenderingConfig.e5PrecipitationEnabled = prevPrecip;
            RenderingConfig.e5WeatherAtmosphereEnabled = prevWeather;
            RenderingConfig.fixedAnimationTime = prevFixedTime;
            RenderingConfig.currentDebugMode = prevDebug;
            RenderingConfig.e5RainMaxParticles = prevRainMax;
            RenderingConfig.e5SnowMaxParticles = prevSnowMax;
            destroyGLContext();
        }
    }

    private static void initGLContext() {
        if (!GLFW.glfwInit()) {
            throw new IllegalStateException("Failed to initialize GLFW");
        }
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);

        window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "E5.3b-3 GL Test", NULL, NULL);
        if (window == NULL) {
            throw new IllegalStateException("Failed to create hidden GLFW OpenGL 3.3 window");
        }
        GLFW.glfwMakeContextCurrent(window);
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

    private static void clearGlErrors() {
        while (glGetError() != GL_NO_ERROR) {
            // drain
        }
    }

    private static void assertNoGlError(String stage) {
        int err = glGetError();
        if (err != GL_NO_ERROR) {
            throw new AssertionError("OpenGL error 0x" + Integer.toHexString(err) + " at " + stage);
        }
    }

    private static Object getField(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Reflection failed for field " + name, e);
        }
    }

    private static String glTypeName(int type) {
        return switch (type) {
            case GL_FLOAT -> "float";
            case GL_FLOAT_VEC2 -> "vec2";
            case GL_FLOAT_VEC3 -> "vec3";
            case GL_FLOAT_VEC4 -> "vec4";
            case GL_INT -> "int";
            case GL_FLOAT_MAT4 -> "mat4";
            default -> "0x" + Integer.toHexString(type);
        };
    }

    private static void testShaderCompileLinkAndUniforms() {
        System.out.print("[E5-3B3-01] Shader compile/link & 15 active uniforms verification... ");
        ShaderProgram shader = new ShaderProgram("/shaders/precipitation_vertex.glsl", "/shaders/precipitation_fragment.glsl");
        try {
            int programId = (int) getField(shader, "programId");
            assert programId > 0 : "programId must be > 0";
            assert glGetProgrami(programId, GL_LINK_STATUS) == GL_TRUE : "Shader link status must be GL_TRUE";
            String log = glGetProgramInfoLog(programId, 1024).trim();
            assert log.isEmpty() : "Unexpected shader program info log: " + log;
            assertNoGlError("shader compile/link");

            Map<String, Integer> expected = new LinkedHashMap<>();
            expected.put("uProjection", GL_FLOAT_MAT4);
            expected.put("uView", GL_FLOAT_MAT4);
            expected.put("uCameraPos", GL_FLOAT_VEC3);
            expected.put("uTime", GL_FLOAT);
            expected.put("uDirectLightColor", GL_FLOAT_VEC3);
            expected.put("uSkyAmbientColor", GL_FLOAT_VEC3);
            expected.put("uGroundAmbientColor", GL_FLOAT_VEC3);
            expected.put("uLightningFlash", GL_FLOAT);
            expected.put("uFogColor", GL_FLOAT_VEC3);
            expected.put("uFogStart", GL_FLOAT);
            expected.put("uFogEnd", GL_FLOAT);
            expected.put("uWeatherFogScale", GL_FLOAT);
            expected.put("uAtmosphericFogEnabled", GL_INT);
            expected.put("uFogOff", GL_INT);
            expected.put("uExposure", GL_FLOAT);

            int activeCount = glGetProgrami(programId, GL_ACTIVE_UNIFORMS);
            Map<String, Integer> actual = new TreeMap<>();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer pSize = stack.mallocInt(1);
                IntBuffer pType = stack.mallocInt(1);
                for (int i = 0; i < activeCount; i++) {
                    String name = glGetActiveUniform(programId, i, pSize, pType);
                    actual.put(name, pType.get(0));
                    assert pSize.get(0) == 1 : "Unexpected array size for uniform " + name;
                }
            }

            if (actual.size() != expected.size()) {
                throw new AssertionError("Expected " + expected.size() + " active uniforms, got " + actual.size() + ": " + actual.keySet());
            }
            for (var entry : expected.entrySet()) {
                String name = entry.getKey();
                int expType = entry.getValue();
                Integer actType = actual.get(name);
                if (actType == null) {
                    throw new AssertionError("Missing active uniform: " + name);
                }
                if (actType != expType) {
                    throw new AssertionError("Uniform " + name + " type mismatch: expected "
                            + glTypeName(expType) + " got " + glTypeName(actType));
                }
                int loc = shader.getUniformLocation(name);
                assert loc >= 0 : "Uniform location < 0 for " + name;
            }
            assertNoGlError("uniform inspection");
            System.out.println("PASSED (15/15 uniforms active with exact types)");
        } finally {
            shader.cleanup();
        }
    }

    private static void testInstanceAttributeLayoutAndBuffers() {
        System.out.print("[E5-3B3-02] Vertex & instance attribute layout (locs 0..4, 44B stride, divisor=1)... ");
        PrecipitationRenderer pr = new PrecipitationRenderer();
        try {
            pr.init();
            ShaderProgram shader = (ShaderProgram) getField(pr, "shader");
            int programId = (int) getField(shader, "programId");
            int vao = (int) getField(pr, "vao");
            int quadVbo = (int) getField(pr, "quadVbo");
            int instanceVbo = (int) getField(pr, "instanceVbo");
            FloatBuffer instanceBuffer = (FloatBuffer) getField(pr, "instanceBuffer");

            assert vao > 0 && quadVbo > 0 && instanceVbo > 0 && instanceBuffer != null;
            assert instanceBuffer.capacity() == PrecipitationSystem.MAX_PARTICLES * 11
                    : "Expected capacity " + (PrecipitationSystem.MAX_PARTICLES * 11) + " got " + instanceBuffer.capacity();

            // Verify GLSL active attributes
            record AttrSpec(String name, int loc, int size, int type, int stride, long offset, int divisor, int buffer) {}
            List<AttrSpec> specs = List.of(
                    new AttrSpec("aQuadPos", 0, 2, GL_FLOAT_VEC2, 16, 0L, 0, quadVbo),
                    new AttrSpec("aQuadUV", 1, 2, GL_FLOAT_VEC2, 16, 8L, 0, quadVbo),
                    new AttrSpec("iPosWidth", 2, 4, GL_FLOAT_VEC4, 44, 0L, 1, instanceVbo),
                    new AttrSpec("iVelLen", 3, 4, GL_FLOAT_VEC4, 44, 16L, 1, instanceVbo),
                    new AttrSpec("iAlphaKindPhase", 4, 3, GL_FLOAT_VEC3, 44, 32L, 1, instanceVbo)
            );

            int activeAttrs = glGetProgrami(programId, GL_ACTIVE_ATTRIBUTES);
            assert activeAttrs == specs.size() : "Expected " + specs.size() + " active attrs, got " + activeAttrs;

            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer pSize = stack.mallocInt(1);
                IntBuffer pType = stack.mallocInt(1);
                Map<String, Integer> attrTypes = new HashMap<>();
                for (int i = 0; i < activeAttrs; i++) {
                    String name = glGetActiveAttrib(programId, i, pSize, pType);
                    attrTypes.put(name, pType.get(0));
                }

                glBindVertexArray(vao);
                for (AttrSpec s : specs) {
                    Integer t = attrTypes.get(s.name());
                    assert t != null && t == s.type() : "Attribute type mismatch for " + s.name();
                    int boundLoc = glGetAttribLocation(programId, s.name());
                    assert boundLoc == s.loc() : "Attribute location mismatch for " + s.name() + ": " + boundLoc;

                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_ENABLED) == GL_TRUE : s.name() + " not enabled";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_SIZE) == s.size() : s.name() + " size mismatch";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_TYPE) == GL_FLOAT : s.name() + " type != GL_FLOAT";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_NORMALIZED) == GL_FALSE : s.name() + " normalized";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_STRIDE) == s.stride() : s.name() + " stride mismatch";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_DIVISOR) == s.divisor() : s.name() + " divisor mismatch";
                    assert glGetVertexAttribi(s.loc(), GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING) == s.buffer() : s.name() + " buffer mismatch";
                    long offset = glGetVertexAttribPointer(s.loc(), GL_VERTEX_ATTRIB_ARRAY_POINTER);
                    assert offset == s.offset() : s.name() + " offset mismatch: expected " + s.offset() + " got " + offset;
                }
                glBindVertexArray(0);
            }

            // Verify GPU buffer sizes
            glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
            int quadBytes = glGetBufferParameteri(GL_ARRAY_BUFFER, GL_BUFFER_SIZE);
            assert quadBytes == 6 * 4 * Float.BYTES : "quadVbo size mismatch: " + quadBytes;

            glBindBuffer(GL_ARRAY_BUFFER, instanceVbo);
            int instBytes = glGetBufferParameteri(GL_ARRAY_BUFFER, GL_BUFFER_SIZE);
            assert instBytes == PrecipitationRenderer.getMaxVboBytes() && instBytes == 105_600
                    : "instanceVbo size mismatch: " + instBytes;
            glBindBuffer(GL_ARRAY_BUFFER, 0);

            assertNoGlError("attribute & buffer inspection");
            System.out.println("PASSED (5/5 attrs, instanceVbo=105,600 B, quadVbo=96 B)");
        } finally {
            pr.cleanup();
        }
    }

    private static float[] renderSingleSnowPixel(PrecipitationRenderer pr, Camera cam,
                                                 Vector3f direct, Vector3f sky, Vector3f ground,
                                                 float lightning) {
        int fbo = glGenFramebuffers();
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        assert glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;

        int[] prevVp = new int[4];
        glGetIntegerv(GL_VIEWPORT, prevVp);
        glViewport(0, 0, 64, 64);
        glClearColor(0f, 0f, 0f, 1f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

        // Use a synthetic PrecipitationSystem with a single centered snow flake via reflection
        // to test exact shader math without modifying PrecipitationSystem.
        // Instead, render a real large-flake snow field directly via PrecipitationRenderer's shader/VAO!
        ShaderProgram shader = (ShaderProgram) getField(pr, "shader");
        int vao = (int) getField(pr, "vao");
        int instanceVbo = (int) getField(pr, "instanceVbo");
        FloatBuffer buf = (FloatBuffer) getField(pr, "instanceBuffer");
        buf.clear();
        // Centered directly in front of camera at (0, 0, -4), huge width=6.0 so center pixel is guaranteed opaque core
        buf.put(0f).put(0f).put(-4f).put(6.0f);   // iPosWidth
        buf.put(0f).put(-1f).put(0f).put(0.0f);   // iVelLen (length=0 => snow)
        buf.put(1.0f).put(2.0f).put(0.0f);        // iAlphaKindPhase (alpha=1, kind=2 snow, phase=0)
        buf.flip();

        glBindBuffer(GL_ARRAY_BUFFER, instanceVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buf);
        glBindBuffer(GL_ARRAY_BUFFER, 0);

        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

        shader.bind();
        shader.setUniform("uProjection", cam.getProjectionMatrix());
        shader.setUniform("uView", cam.getViewMatrix());
        shader.setUniform("uCameraPos", cam.getPosition());
        shader.setUniform("uTime", 0.0f);
        shader.setUniform("uDirectLightColor", direct);
        shader.setUniform("uSkyAmbientColor", sky);
        shader.setUniform("uGroundAmbientColor", ground);
        shader.setUniform("uLightningFlash", lightning);
        shader.setUniform("uFogColor", new Vector3f(0f, 0f, 0f));
        shader.setUniform("uFogStart", 100f);
        shader.setUniform("uFogEnd", 200f);
        shader.setUniform("uWeatherFogScale", 1.0f);
        shader.setUniform("uAtmosphericFogEnabled", 0);
        shader.setUniform("uFogOff", 1);
        shader.setUniform("uExposure", 1.0f);

        glBindVertexArray(vao);
        glDrawArraysInstanced(GL_TRIANGLES, 0, 6, 1);
        glBindVertexArray(0);
        shader.unbind();
        glDisable(GL_BLEND);

        ByteBuffer px = MemoryUtil.memAlloc(4);
        try {
            glReadPixels(32, 32, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
            return new float[] {
                (px.get(0) & 0xFF) / 255.0f,
                (px.get(1) & 0xFF) / 255.0f,
                (px.get(2) & 0xFF) / 255.0f,
                (px.get(3) & 0xFF) / 255.0f
            };
        } finally {
            MemoryUtil.memFree(px);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
            glDeleteTextures(tex);
            glDeleteFramebuffers(fbo);
        }
    }

    private static float[] expectedSnowSrgb(Vector3f direct, Vector3f sky, Vector3f ground, float lightning) {
        float ex = (ground.x * 0.28f + sky.x * 0.72f + direct.x * 0.38f + (lightning > 0.001f ? 0.18f * lightning : 0f)) * 0.90f;
        float ey = (ground.y * 0.28f + sky.y * 0.72f + direct.y * 0.38f + (lightning > 0.001f ? 0.24f * lightning : 0f)) * 0.94f;
        float ez = (ground.z * 0.28f + sky.z * 0.72f + direct.z * 0.38f + (lightning > 0.001f ? 0.36f * lightning : 0f)) * 1.00f;
        float w2 = 1.8f * 1.8f;
        float[] out = new float[3];
        float[] lin = {ex, ey, ez};
        for (int i = 0; i < 3; i++) {
            float v = Math.max(lin[i], 0f);
            float tm = (v * (1f + v / w2)) / (v + 1f);
            out[i] = (float) Math.pow(Math.max(tm, 0f), 1.0 / 2.2);
        }
        return out;
    }

    private static void assertRgbClose(String label, float[] actual, float[] expected, float tol) {
        for (int i = 0; i < 3; i++) {
            if (Math.abs(actual[i] - expected[i]) > tol) {
                throw new AssertionError(String.format("%s channel %d mismatch: actual=%.4f expected=%.4f (tol=%.4f)",
                        label, i, actual[i], expected[i], tol));
            }
        }
    }

    private static void testSeparateLightingAndSingleLightningFlash() {
        System.out.print("[E5-3B3-03] Separate ground/sky/direct light & single lightning flash... ");
        // Part A: AtmosphereState contract used by GameRenderer (skyVisCurve = 0.0f => zero lightning in light vectors)
        AtmosphereState atmo = new AtmosphereState();
        MutableEnvironment env = new MutableEnvironment();
        env.cloudCover = 1.0; env.overcast = 1.0; env.stormIntensity = 1.0; env.lightningFlash = 1.0;
        atmo.update(0.016, 123L, 6000.0, 0.0f, env, true, false, true, 1.0f);
        Vector3f baseD = new Vector3f(0.6f, 0.5f, 0.4f);
        Vector3f baseS = new Vector3f(0.2f, 0.3f, 0.5f);
        Vector3f baseG = new Vector3f(0.1f, 0.1f, 0.1f);
        Vector3f outD0 = new Vector3f(), outS0 = new Vector3f(), outG0 = new Vector3f();
        Vector3f outD1 = new Vector3f(), outS1 = new Vector3f(), outG1 = new Vector3f();
        atmo.applyLighting(baseD, baseS, baseG, 0.0f, outD0, outS0, outG0);
        atmo.applyLighting(baseD, baseS, baseG, 1.0f, outD1, outS1, outG1);
        assert outD0.equals(outD1, 1e-6f) && outG0.equals(outG1, 1e-6f);
        assert Math.abs((outS1.x - outS0.x) - 0.18f) < 1e-5f;
        assert Math.abs((outS1.y - outS0.y) - 0.24f) < 1e-5f;
        assert Math.abs((outS1.z - outS0.z) - 0.36f) < 1e-5f;
        // Verify zero lightning baked into outS0 vs lightningFlash=0
        env.lightningFlash = 0.0;
        atmo.update(0.016, 123L, 6000.0, 0.0f, env, true, false, true, 1.0f);
        Vector3f outDNoL = new Vector3f(), outSNoL = new Vector3f(), outGNoL = new Vector3f();
        atmo.applyLighting(baseD, baseS, baseG, 0.0f, outDNoL, outSNoL, outGNoL);
        assert outS0.equals(outSNoL, 1e-6f) : "chunkSkyAmbient must NOT contain lightning when skyVisCurve=0";

        // Part B: Live GPU shader verification of separate channels and EXACTLY 1x lightning flash
        PrecipitationRenderer pr = new PrecipitationRenderer();
        Camera cam = new Camera();
        cam.setPosition(0f, 0f, 0f);
        cam.setYaw(0f);
        cam.setPitch(0f);
        cam.updateProjection(1.0f);
        cam.updateView();

        try {
            pr.init();
            Vector3f zero = new Vector3f(0f, 0f, 0f);

            // Only lightning (1x vs 2x check)
            float[] pxDark = renderSingleSnowPixel(pr, cam, zero, zero, zero, 0.0f);
            float[] px1x = renderSingleSnowPixel(pr, cam, zero, zero, zero, 1.0f);
            float[] exp1x = expectedSnowSrgb(zero, zero, zero, 1.0f);
            float[] exp2x = expectedSnowSrgb(zero, zero, zero, 2.0f);
            assertRgbClose("dark", pxDark, new float[]{0f, 0f, 0f}, 0.015f);
            assertRgbClose("lightning_1x", px1x, exp1x, 0.02f);
            assert Math.abs(px1x[2] - exp2x[2]) > 0.08f : "1x lightning should be clearly distinct from 2x double-flash";

            // Ground ambient alone
            Vector3f gOnly = new Vector3f(0.8f, 0.2f, 0.1f);
            assertRgbClose("ground_only", renderSingleSnowPixel(pr, cam, zero, zero, gOnly, 0.0f),
                    expectedSnowSrgb(zero, zero, gOnly, 0.0f), 0.02f);

            // Sky ambient alone
            Vector3f sOnly = new Vector3f(0.1f, 0.4f, 0.9f);
            assertRgbClose("sky_only", renderSingleSnowPixel(pr, cam, zero, sOnly, zero, 0.0f),
                    expectedSnowSrgb(zero, sOnly, zero, 0.0f), 0.02f);

            // Direct light alone
            Vector3f dOnly = new Vector3f(0.9f, 0.7f, 0.2f);
            assertRgbClose("direct_only", renderSingleSnowPixel(pr, cam, dOnly, zero, zero, 0.0f),
                    expectedSnowSrgb(dOnly, zero, zero, 0.0f), 0.02f);

            assertNoGlError("lighting & lightning verification");
            System.out.printf("PASSED (1x blue=%.3f, exp1x=%.3f, exp2x=%.3f)%n", px1x[2], exp1x[2], exp2x[2]);
        } finally {
            pr.cleanup();
        }
    }

    private static void testOpenGlStateRestorationBothPolarities() {
        System.out.print("[E5-3B3-04] OpenGL state restoration (13 tracked items, both polarities)... ");
        PrecipitationRenderer pr = new PrecipitationRenderer();
        PrecipitationSystem ps = new PrecipitationSystem();
        ShaderProgram dummyProg = new ShaderProgram("/shaders/precipitation_vertex.glsl", "/shaders/precipitation_fragment.glsl");
        int dummyVao = glGenVertexArrays();
        int dummyVbo = glGenBuffers();

        Camera cam = new Camera();
        cam.setPosition(0f, 70f, 0f);
        cam.updateProjection((float) WIDTH / HEIGHT);
        cam.updateView();

        MutableEnvironment rain = new MutableEnvironment();
        rain.precipitationKind = PrecipitationKind.RAIN;
        rain.effectivePrecipitationKind = PrecipitationKind.RAIN;
        rain.precipitationIntensity = 0.9;
        rain.temperature = 0.35;
        rain.snowLine = 180.0;
        rain.outdoorWindStrength = 1.4;
        ps.update(0.016, 4242L, 0.5f, 0, 70, 0, null, rain, WeatherConfig.DEFAULT, 1.4, true, false, true);
        assert ps.getVisibleCount() > 100;

        try {
            pr.init();
            for (boolean polarity : new boolean[]{false, true}) {
                if (polarity) {
                    glEnable(GL_DEPTH_TEST);
                    glDepthMask(true);
                    glEnable(GL_BLEND);
                    glDisable(GL_CULL_FACE);
                } else {
                    glDisable(GL_DEPTH_TEST);
                    glDepthMask(false);
                    glDisable(GL_BLEND);
                    glEnable(GL_CULL_FACE);
                }
                glDepthFunc(GL_GREATER);
                glBlendFuncSeparate(GL_DST_COLOR, GL_ONE, GL_SRC_ALPHA, GL_ONE);
                glCullFace(GL_FRONT);
                glBindVertexArray(dummyVao);
                glBindBuffer(GL_ARRAY_BUFFER, dummyVbo);
                dummyProg.bind();
                int expProg = glGetInteger(GL_CURRENT_PROGRAM);

                pr.render(ps, cam, 1.0f,
                        new Vector3f(0.5f), new Vector3f(0.3f, 0.4f, 0.5f), new Vector3f(0.2f),
                        0.2f, new Vector3f(0.2f, 0.3f, 0.4f), 32f, 160f, 1.2f, true, false, 1.0f, false);
                assert pr.getLastDrawCalls() == 1 : "Expected 1 draw call";
                assert pr.getLastPackedCount() > 100 : "Expected >100 packed instances";

                assert glIsEnabled(GL_DEPTH_TEST) == polarity : "GL_DEPTH_TEST not restored";
                assert glGetInteger(GL_DEPTH_FUNC) == GL_GREATER : "GL_DEPTH_FUNC not restored";
                assert glGetBoolean(GL_DEPTH_WRITEMASK) == polarity : "GL_DEPTH_WRITEMASK not restored";
                assert glIsEnabled(GL_BLEND) == polarity : "GL_BLEND not restored";
                assert glGetInteger(GL_BLEND_SRC_RGB) == GL_DST_COLOR : "GL_BLEND_SRC_RGB not restored";
                assert glGetInteger(GL_BLEND_DST_RGB) == GL_ONE : "GL_BLEND_DST_RGB not restored";
                assert glGetInteger(GL_BLEND_SRC_ALPHA) == GL_SRC_ALPHA : "GL_BLEND_SRC_ALPHA not restored";
                assert glGetInteger(GL_BLEND_DST_ALPHA) == GL_ONE : "GL_BLEND_DST_ALPHA not restored";
                assert glIsEnabled(GL_CULL_FACE) == !polarity : "GL_CULL_FACE not restored";
                assert glGetInteger(GL_CULL_FACE_MODE) == GL_FRONT : "GL_CULL_FACE_MODE not restored";
                assert glGetInteger(GL_VERTEX_ARRAY_BINDING) == dummyVao : "GL_VERTEX_ARRAY_BINDING not restored";
                assert glGetInteger(GL_ARRAY_BUFFER_BINDING) == dummyVbo : "GL_ARRAY_BUFFER_BINDING not restored";
                assert glGetInteger(GL_CURRENT_PROGRAM) == expProg : "GL_CURRENT_PROGRAM not restored";
                assertNoGlError("state restoration polarity=" + polarity);
            }
            System.out.println("PASSED (13/13 states exact on both polarities)");
        } finally {
            glUseProgram(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindVertexArray(0);
            glDeleteBuffers(dummyVbo);
            glDeleteVertexArrays(dummyVao);
            dummyProg.cleanup();
            pr.cleanup();
        }
    }

    private static void testInitFailureRollbackAndRepeatedCleanup() {
        System.out.print("[E5-3B3-05] Init failure rollback, idempotency & repeated cleanup... ");
        PrecipitationRenderer pr = new PrecipitationRenderer();

        // 1. Trigger genuine init failure with no current OpenGL context
        GLFW.glfwMakeContextCurrent(NULL);
        boolean threw = false;
        try {
            pr.init();
        } catch (Throwable expected) {
            threw = true;
        } finally {
            GLFW.glfwMakeContextCurrent(window);
        }
        assert threw : "init() must throw when OpenGL context is missing";
        assert getField(pr, "shader") == null : "shader must be null after failed init";
        assert (int) getField(pr, "vao") == 0 : "vao must be 0 after failed init";
        assert (int) getField(pr, "quadVbo") == 0 : "quadVbo must be 0 after failed init";
        assert (int) getField(pr, "instanceVbo") == 0 : "instanceVbo must be 0 after failed init";
        assert getField(pr, "instanceBuffer") == null : "instanceBuffer must be null after failed init";

        // 2. Repeated cleanup after failed init is safe
        pr.cleanup();
        pr.cleanup();
        assertNoGlError("cleanup after failed init");

        // 3. Recovery: valid init after failure succeeds cleanly
        pr.init();
        int vao1 = (int) getField(pr, "vao");
        int instVbo1 = (int) getField(pr, "instanceVbo");
        assert vao1 > 0 && instVbo1 > 0;

        // 4. Idempotent second init keeps exact same handles
        pr.init();
        assert (int) getField(pr, "vao") == vao1;
        assert (int) getField(pr, "instanceVbo") == instVbo1;

        // 5. Repeated cleanup (3x) leaves zero handles and zero GL errors
        pr.cleanup();
        pr.cleanup();
        pr.cleanup();
        assert getField(pr, "shader") == null && (int) getField(pr, "vao") == 0
                && (int) getField(pr, "quadVbo") == 0 && (int) getField(pr, "instanceVbo") == 0
                && getField(pr, "instanceBuffer") == null;
        assertNoGlError("repeated cleanup 3x");
        System.out.println("PASSED");
    }

    private static void deleteRecursive(Path root) {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    private static byte[] readViewportRgb() {
        ByteBuffer buf = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
        try {
            glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, buf);
            byte[] out = new byte[WIDTH * HEIGHT * 3];
            for (int i = 0; i < WIDTH * HEIGHT; i++) {
                out[i * 3] = buf.get(i * 4);
                out[i * 3 + 1] = buf.get(i * 4 + 1);
                out[i * 3 + 2] = buf.get(i * 4 + 2);
            }
            return out;
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static void testGameRendererFullLifecycle() {
        System.out.print("[E5-3B3-06] GameRenderer lifecycle (world switch, underwater, snow, hand, shutdown)... ");
        Path tmpSaves = null;
        GameRenderer gr = new GameRenderer();
        WorldSession ws = new WorldSession();
        try {
            tmpSaves = Files.createTempDirectory("e5_3b3_gl_saves_");
            OffscreenWindow win = new OffscreenWindow(window);
            InputHandler input = new InputHandler();
            Camera camera = new Camera();
            Player player = new Player();
            ScreenManager screenManager = new ScreenManager();
            AtmosphericTimeSystem timeSystem = new AtmosphericTimeSystem();
            GameSettings settings = new GameSettings();
            settings.renderDistance = 4;
            settings.showHud = false;
            settings.fogMode = 0;

            RenderingConfig.e5WeatherAtmosphereEnabled = true;
            RenderingConfig.e5PrecipitationEnabled = true;
            RenderingConfig.fixedAnimationTime = 1.0f;

            // Default GL state matching Window.init()
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LEQUAL);
            glDepthMask(true);
            glClearColor(0.2f, 0.4f, 0.7f, 1.0f);

            gr.init();
            ws.init();
            screenManager.setFontRenderer(gr.getFontRenderer());
            assert gr.getPrecipitationRenderer() != null : "GameRenderer must initialize PrecipitationRenderer";
            assert gr.getPrecipitationSystem() != null : "GameRenderer must own PrecipitationSystem";
            assertNoGlError("GameRenderer.init");

            File savesDir = tmpSaves.toFile();

            // 1. Enter World A (seed 1111) with storm + lightning
            ws.enterWorld(savesDir, 1111L, "WorldA", "Plains", null, player, camera, gr.getChunkRenderer(), settings, timeSystem);
            timeSystem.setWorldTimeTicks(6000.0);
            timeSystem.update(0.0, true, false);
            player.pos.set(player.pos.x, 90.0f, player.pos.z);
            player.prevPos.set(player.pos);
            camera.setPitch(0.0f);
            camera.setYaw(0.0f);
            camera.updateProjection(win.getAspectRatio());

            // Frame with storm lightning -> rain drawn in 1 draw call
            gr.setWeatherEvalContext(WeatherEvalContext.ofOverride(WeatherOverride.LIGHTNING));
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 1 : "Expected 1 precipitation draw call under storm";
            assert gr.getPrecipitationRenderer().getLastPackedCount() > 0 : "Expected packed precipitation instances under storm";
            assert gr.getAtmosphereState().getLightningFlash() > 0.5f : "Expected active lightning flash";
            assertNoGlError("World A storm frame");

            // 2. First-person hand rendering verification (rain ON vs rain OFF, arm frozen via dt=0.0 so idle breath doesn't shift edge pixels)
            RenderingConfig.e5PrecipitationEnabled = false;
            gr.render(0.0, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            byte[] imgNoRain = readViewportRgb();
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 0;

            RenderingConfig.e5PrecipitationEnabled = true;
            gr.render(0.0, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            byte[] imgWithRain = readViewportRgb();
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 1;

            // Compute exact first-person hand pixel mask over a magenta sentinel background (no color heuristics!)
            glClearColor(1.0f, 0.0f, 1.0f, 1.0f);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            gr.getHandRenderer().render(camera, player, gr.getAtlas(), timeSystem.getSunDir(),
                    new Vector3f(0.5f), new Vector3f(0.5f), new Vector3f(0.5f),
                    win.getAspectRatio(), RenderingConfig.exposure);
            byte[] handMaskImg = readViewportRgb();
            glClearColor(0.2f, 0.4f, 0.7f, 1.0f);

            int handRegionPixels = 0;
            int matchingHandPixels = 0;
            int bgDiffPixels = 0;
            for (int i = 0; i < WIDTH * HEIGHT; i++) {
                int idx = i * 3;
                int mr = handMaskImg[idx] & 0xFF, mg = handMaskImg[idx + 1] & 0xFF, mb = handMaskImg[idx + 2] & 0xFF;
                boolean isHand = !(mr > 240 && mg < 15 && mb > 240);
                int r0 = imgNoRain[idx] & 0xFF, g0 = imgNoRain[idx + 1] & 0xFF, b0 = imgNoRain[idx + 2] & 0xFF;
                int r1 = imgWithRain[idx] & 0xFF, g1 = imgWithRain[idx + 1] & 0xFF, b1 = imgWithRain[idx + 2] & 0xFF;
                boolean same = Math.abs(r0 - r1) <= 2 && Math.abs(g0 - g1) <= 2 && Math.abs(b0 - b1) <= 2;
                if (isHand) {
                    handRegionPixels++;
                    if (same) {
                        matchingHandPixels++;
                    }
                } else if (!same) {
                    bgDiffPixels++;
                }
            }
            assert handRegionPixels > 500 : "Expected visible first-person arm pixels, got " + handRegionPixels;
            assert bgDiffPixels > 0 : "Expected precipitation to modify background pixels outside the hand";
            double handParity = (double) matchingHandPixels / handRegionPixels;
            assert handParity == 1.0 : String.format("First-person arm altered by precipitation pass: parity=%.4f (%d/%d)",
                    handParity, matchingHandPixels, handRegionPixels);
            assertNoGlError("first-person hand check");

            // Check GL depth mask left clean after full render (not stuck false)
            assert glGetBoolean(GL_DEPTH_WRITEMASK) : "GL_DEPTH_WRITEMASK must remain true after render";

            // 3. Underwater handling: submerge camera eye into a WATER block under active storm
            int ex = (int) Math.floor(player.pos.x);
            int ey = (int) Math.floor(player.pos.y + Player.EYE_HEIGHT);
            int ez = (int) Math.floor(player.pos.z);
            Chunk eyeChunk = ws.getChunkManager().getChunk(ex >> 4, ez >> 4);
            assert eyeChunk != null;
            var prevBlock = eyeChunk.getBlockState(ex & 15, ey, ez & 15);
            eyeChunk.setBlockState(ex & 15, ey, ez & 15, Blocks.WATER.getDefaultState());
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationSystem().getEvaluatedCount() == 0 : "Underwater must yield 0 evaluated particles";
            assert gr.getPrecipitationSystem().getVisibleCount() == 0 : "Underwater must yield 0 visible particles";
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 0 : "Underwater must submit 0 draw calls";
            assert gr.getPrecipitationRenderer().getLastPackedCount() == 0 : "Underwater must pack 0 instances";
            // Resurface
            eyeChunk.setBlockState(ex & 15, ey, ez & 15, prevBlock);
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 1 : "Resurfacing must immediately resume precipitation";
            assertNoGlError("underwater toggle");

            // 4. World switch via quit-to-title frame (checks else-branch reset)
            RenderingConfig.fixedAnimationTime = -1.0f;
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationSystem().getRuntimeCount() > 0;
            ws.saveAndQuit(player, timeSystem.getWorldTimeTicks());
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationSystem().getRuntimeCount() == 0 : "Title frame must reset runtime precipitation count";
            assert gr.getPrecipitationSystem().getEvaluatedCount() == 0 : "Title frame must reset evaluated count";
            assert gr.getPrecipitationSystem().getRuntimeTime() == 0.0 : "Title frame must reset runtime time";

            // 5. Enter World B (seed 2222) and verify direct world switch to World C (seed 3333) without title frame
            ws.enterWorld(savesDir, 2222L, "WorldB", "Plains", null, player, camera, gr.getChunkRenderer(), settings, timeSystem);
            player.pos.set(player.pos.x, 90.0f, player.pos.z);
            player.prevPos.set(player.pos);
            gr.setWeatherEvalContext(WeatherEvalContext.ofOverride(WeatherOverride.RAIN));
            for (int i = 0; i < 5; i++) {
                gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            }
            double timeInB = gr.getPrecipitationSystem().getRuntimeTime();
            assert timeInB > 0.05 : "Expected World B runtime time > 0.05, got " + timeInB;
            ws.saveAndQuit(player, timeSystem.getWorldTimeTicks());

            // Enter World C WITHOUT rendering a title frame in between
            ws.enterWorld(savesDir, 3333L, "WorldC", "Plains", null, player, camera, gr.getChunkRenderer(), settings, timeSystem);
            player.pos.set(player.pos.x, 90.0f, player.pos.z);
            player.prevPos.set(player.pos);
            gr.setWeatherEvalContext(WeatherEvalContext.ofOverride(WeatherOverride.CLEAR));
            gr.render(0.016, 1.0f, ws, timeSystem, player, camera, screenManager, win, input, 60, settings);
            assert gr.getPrecipitationSystem().getRuntimeTime() == 0.0 : "Direct world switch must reset runtime time";
            assert gr.getPrecipitationSystem().getRuntimeCount() == 0 : "World C clear weather must have 0 rain";
            assert gr.getPrecipitationRenderer().getLastDrawCalls() == 0;
            assertNoGlError("world switching");

            // 6. Shutdown & repeated cleanup on GameRenderer
            ws.shutdown(player, timeSystem.getWorldTimeTicks());
            gr.cleanup();
            assert gr.getPrecipitationRenderer() == null : "GameRenderer.cleanup() must null precipitationRenderer";
            assert gr.getPrecipitationSystem().getEvaluatedCount() == 0;
            assert gr.getPrecipitationSystem().getRuntimeCount() == 0;
            assertNoGlError("GameRenderer first cleanup");
            gr.cleanup();
            assertNoGlError("GameRenderer second cleanup");
            assert gr.getPrecipitationRenderer() == null : "GameRenderer.cleanup() must keep precipitationRenderer null";
            assert gr.getPrecipitationSystem().getEvaluatedCount() == 0;
            assert gr.getPrecipitationSystem().getRuntimeCount() == 0;

            System.out.printf("PASSED (handParity=%.4f over %d px, world switch/underwater/shutdown clean)%n",
                    handParity, handRegionPixels);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            try { ws.shutdown(null, 6000.0); } catch (Throwable ignored) {}
            try { gr.cleanup(); } catch (Throwable ignored) {}
            if (tmpSaves != null) deleteRecursive(tmpSaves);
        }
    }
}
