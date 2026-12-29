package com.mcjournal.client;

import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL31.*;
import static org.lwjgl.opengl.GL33.*;

/**
 * OpenGL 3.3 Core single-draw-call instanced renderer for E5.3 precipitation particles.
 *
 * <p>Consumes the pure CPU/headless {@link PrecipitationSystem} via read-only getters
 * without modifying E5.3a simulation code or adding LWJGL imports to it.</p>
 *
 * <p><strong>Key invariants:</strong></p>
 * <ul>
 *   <li><strong>Instance layout:</strong> 11 floats ({@code 44 bytes/instance}, {@code 105,600 B}
 *       ceiling for {@link PrecipitationSystem#MAX_PARTICLES}):
 *       loc 2 = {@code vec4 iPosWidth} (offset 0),
 *       loc 3 = {@code vec4 iVelLen} (offset 16),
 *       loc 4 = {@code vec3 iAlphaKindPhase} (offset 32), divisor = 1.</li>
 *   <li><strong>Zero per-frame heap allocations:</strong> Single pre-allocated direct
 *       {@link FloatBuffer} and persistent {@code GL_DYNAMIC_DRAW} VBO.</li>
 *   <li><strong>Actual GL state capture &amp; restore:</strong> Captures caller's real depth test,
 *       depth function, depth mask, blend enable, separate blend functions, face culling enable,
 *       cull face mode, array buffer binding, VAO binding, and active shader program, restoring
 *       every single one in {@code finally}.</li>
 *   <li><strong>Partial-init rollback:</strong> Any failure inside {@link #init()} runs
 *       {@link #cleanup()} so no shaders, VAOs, VBOs, or native buffers leak.</li>
 *   <li><strong>CPU-only timing telemetry:</strong> Records CPU packing, CPU driver upload
 *       submission, and CPU GL state/draw submission times. Does <em>not</em> measure GPU
 *       execution time (zero {@code glFinish()} calls in production).</li>
 * </ul>
 */
public final class PrecipitationRenderer {

    public static final int INSTANCE_FLOATS = 11; // posWidth(4) + velLen(4) + alphaKindPhase(3)
    private static final int MAX_FLOATS = PrecipitationSystem.MAX_PARTICLES * INSTANCE_FLOATS;

    private ShaderProgram shader;
    private int vao = 0;
    private int quadVbo = 0;
    private int instanceVbo = 0;
    private FloatBuffer instanceBuffer;

    // Separate CPU-side per-stage telemetry (nanoseconds; does NOT represent GPU execution time)
    private long lastCpuPackNanos = 0L;
    private long lastCpuUploadSubmitNanos = 0L;
    private long lastCpuDrawSubmitNanos = 0L;
    private int lastPackedCount = 0;
    private int lastDrawCalls = 0;

    public void init() {
        if (shader != null && vao != 0) {
            return;
        }
        try {
            shader = new ShaderProgram("/shaders/precipitation_vertex.glsl", "/shaders/precipitation_fragment.glsl");
            initGeometryAndBuffers();
        } catch (Throwable t) {
            cleanup();
            throw t;
        }
    }

    private void initGeometryAndBuffers() {
        // Centered unit quad (2 triangles = 6 vertices)
        float[] quad = {
            -0.5f, -0.5f, 0.0f, 0.0f,
             0.5f, -0.5f, 1.0f, 0.0f,
             0.5f,  0.5f, 1.0f, 1.0f,
            -0.5f, -0.5f, 0.0f, 0.0f,
             0.5f,  0.5f, 1.0f, 1.0f,
            -0.5f,  0.5f, 0.0f, 1.0f
        };

        instanceBuffer = MemoryUtil.memAllocFloat(MAX_FLOATS);
        if (instanceBuffer == null) {
            throw new IllegalStateException("Failed to allocate native instance FloatBuffer");
        }

        int prevVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int prevArrayBuf = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        try {
            vao = glGenVertexArrays();
            if (vao == 0) {
                throw new IllegalStateException("glGenVertexArrays returned 0");
            }
            glBindVertexArray(vao);

            quadVbo = glGenBuffers();
            if (quadVbo == 0) {
                throw new IllegalStateException("glGenBuffers (quadVbo) returned 0");
            }
            glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
            FloatBuffer qb = MemoryUtil.memAllocFloat(quad.length);
            try {
                qb.put(quad).flip();
                glBufferData(GL_ARRAY_BUFFER, qb, GL_STATIC_DRAW);
            } finally {
                MemoryUtil.memFree(qb);
            }
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 4 * Float.BYTES, 0);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(1, 2, GL_FLOAT, false, 4 * Float.BYTES, 2L * Float.BYTES);
            glEnableVertexAttribArray(1);

            instanceVbo = glGenBuffers();
            if (instanceVbo == 0) {
                throw new IllegalStateException("glGenBuffers (instanceVbo) returned 0");
            }
            glBindBuffer(GL_ARRAY_BUFFER, instanceVbo);
            glBufferData(GL_ARRAY_BUFFER, (long) MAX_FLOATS * Float.BYTES, GL_DYNAMIC_DRAW);

            int stride = INSTANCE_FLOATS * Float.BYTES; // 44 bytes
            glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 0);
            glEnableVertexAttribArray(2);
            glVertexAttribDivisor(2, 1);

            glVertexAttribPointer(3, 4, GL_FLOAT, false, stride, 4L * Float.BYTES);
            glEnableVertexAttribArray(3);
            glVertexAttribDivisor(3, 1);

            glVertexAttribPointer(4, 3, GL_FLOAT, false, stride, 8L * Float.BYTES);
            glEnableVertexAttribArray(4);
            glVertexAttribDivisor(4, 1);
        } finally {
            glBindBuffer(GL_ARRAY_BUFFER, prevArrayBuf);
            glBindVertexArray(prevVao);
        }
    }

    /**
     * Packs visible precipitation particles and submits a single instanced draw call.
     * Matches {@code chunk_fragment.glsl} linear HDR lighting, fog, exposure, and tone mapping.
     * Captures and restores actual caller OpenGL state without assuming defaults.
     */
    public void render(PrecipitationSystem system,
                       Camera camera,
                       float time,
                       Vector3f directLightColor,
                       Vector3f skyAmbientColor,
                       Vector3f groundAmbientColor,
                       float lightningFlash,
                       Vector3f fogColor,
                       float fogStart,
                       float fogEnd,
                       float weatherFogScale,
                       boolean atmosphericFogEnabled,
                       boolean fogOff,
                       float exposure,
                       boolean isUnderwater) {
        lastCpuPackNanos = 0L;
        lastCpuUploadSubmitNanos = 0L;
        lastCpuDrawSubmitNanos = 0L;
        lastPackedCount = 0;
        lastDrawCalls = 0;

        if (!RenderingConfig.e5PrecipitationEnabled || isUnderwater
                || system == null || camera == null || shader == null || vao == 0
                || instanceVbo == 0 || instanceBuffer == null
                || directLightColor == null || skyAmbientColor == null
                || groundAmbientColor == null || fogColor == null) {
            return;
        }
        int evaluated = system.getEvaluatedCount();
        if (evaluated <= 0 || system.getVisibleCount() <= 0) {
            return;
        }

        // 1. CPU packing (visible instances only; zero heap allocations)
        long tPack0 = System.nanoTime();
        instanceBuffer.clear();
        int packed = 0;
        for (int i = 0; i < evaluated && packed < PrecipitationSystem.MAX_PARTICLES; i++) {
            if (!system.isVisible(i)) {
                continue;
            }
            instanceBuffer.put(system.getX(i))
                          .put(system.getY(i))
                          .put(system.getZ(i))
                          .put(system.getWidth(i));
            instanceBuffer.put(system.getVx(i))
                          .put(system.getVy(i))
                          .put(system.getVz(i))
                          .put(system.getLength(i));
            instanceBuffer.put(system.getAlpha(i))
                          .put((float) system.getKind(i))
                          .put(system.getPhase(i));
            packed++;
        }
        instanceBuffer.flip();
        lastCpuPackNanos = System.nanoTime() - tPack0;
        lastPackedCount = packed;
        if (packed <= 0) {
            return;
        }

        // Capture actual caller OpenGL state before modifying bindings or pipeline flags
        boolean prevDepthTest = glIsEnabled(GL_DEPTH_TEST);
        int prevDepthFunc = glGetInteger(GL_DEPTH_FUNC);
        boolean prevDepthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean prevBlend = glIsEnabled(GL_BLEND);
        int prevBlendSrcRgb = glGetInteger(GL_BLEND_SRC_RGB);
        int prevBlendDstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int prevBlendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
        int prevBlendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        boolean prevCullFace = glIsEnabled(GL_CULL_FACE);
        int prevCullMode = glGetInteger(GL_CULL_FACE_MODE);
        int prevArrayBuf = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        int prevVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int prevProgram = glGetInteger(GL_CURRENT_PROGRAM);

        try {
            // 2. CPU-side driver upload submission (active slice only; NOT async GPU DMA time)
            long tUpload0 = System.nanoTime();
            glBindBuffer(GL_ARRAY_BUFFER, instanceVbo);
            glBufferSubData(GL_ARRAY_BUFFER, 0, instanceBuffer);
            glBindBuffer(GL_ARRAY_BUFFER, prevArrayBuf);
            lastCpuUploadSubmitNanos = System.nanoTime() - tUpload0;

            // 3. CPU-side GL state setup, uniform upload & single instanced draw submission (NOT GPU exec time)
            long tDraw0 = System.nanoTime();
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LEQUAL);
            glDepthMask(false);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glDisable(GL_CULL_FACE);

            shader.bind();
            shader.setUniform("uProjection", camera.getProjectionMatrix());
            shader.setUniform("uView", camera.getViewMatrix());
            shader.setUniform("uCameraPos", camera.getPosition());
            shader.setUniform("uTime", time);

            shader.setUniform("uDirectLightColor", directLightColor);
            shader.setUniform("uSkyAmbientColor", skyAmbientColor);
            shader.setUniform("uGroundAmbientColor", groundAmbientColor);
            shader.setUniform("uLightningFlash", lightningFlash);

            shader.setUniform("uFogColor", fogColor);
            shader.setUniform("uFogStart", fogStart);
            shader.setUniform("uFogEnd", fogEnd);
            shader.setUniform("uWeatherFogScale", weatherFogScale);
            shader.setUniform("uAtmosphericFogEnabled", atmosphericFogEnabled ? 1 : 0);
            shader.setUniform("uFogOff", fogOff ? 1 : 0);
            shader.setUniform("uExposure", exposure);

            glBindVertexArray(vao);
            glDrawArraysInstanced(GL_TRIANGLES, 0, 6, packed);
            lastDrawCalls = 1;
            lastCpuDrawSubmitNanos = System.nanoTime() - tDraw0;
        } finally {
            glBindVertexArray(prevVao);
            glBindBuffer(GL_ARRAY_BUFFER, prevArrayBuf);
            glUseProgram(prevProgram);
            glDepthMask(prevDepthMask);
            glDepthFunc(prevDepthFunc);
            if (prevDepthTest) glEnable(GL_DEPTH_TEST); else glDisable(GL_DEPTH_TEST);
            glBlendFuncSeparate(prevBlendSrcRgb, prevBlendDstRgb, prevBlendSrcAlpha, prevBlendDstAlpha);
            if (prevBlend) glEnable(GL_BLEND); else glDisable(GL_BLEND);
            glCullFace(prevCullMode);
            if (prevCullFace) glEnable(GL_CULL_FACE); else glDisable(GL_CULL_FACE);
        }
    }

    public void cleanup() {
        if (shader != null) {
            shader.cleanup();
            shader = null;
        }
        if (instanceVbo != 0) {
            glDeleteBuffers(instanceVbo);
            instanceVbo = 0;
        }
        if (quadVbo != 0) {
            glDeleteBuffers(quadVbo);
            quadVbo = 0;
        }
        if (vao != 0) {
            glDeleteVertexArrays(vao);
            vao = 0;
        }
        if (instanceBuffer != null) {
            MemoryUtil.memFree(instanceBuffer);
            instanceBuffer = null;
        }
        lastPackedCount = 0;
        lastDrawCalls = 0;
    }

    // Separate CPU-side telemetry getters (do NOT represent asynchronous GPU execution time)
    public long getLastCpuPackNanos() { return lastCpuPackNanos; }
    public long getLastCpuUploadSubmitNanos() { return lastCpuUploadSubmitNanos; }
    public long getLastCpuDrawSubmitNanos() { return lastCpuDrawSubmitNanos; }
    public int getLastPackedCount() { return lastPackedCount; }
    public int getLastDrawCalls() { return lastDrawCalls; }
    public static int getMaxVboBytes() { return MAX_FLOATS * Float.BYTES; }
}
