package com.mcjournal.client.fauna;

import com.mcjournal.client.Camera;
import com.mcjournal.client.FrustumCuller;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.client.ShaderProgram;
import com.mcjournal.world.fauna.FaunaEntity;
import com.mcjournal.world.fauna.FaunaPalette;
import com.mcjournal.world.fauna.FaunaSpecies;
import com.mcjournal.world.fauna.FaunaSystem;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.Collection;
import java.util.List;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * OpenGL 3.3 Core batched dynamic renderer for articulated 3D biome fauna and
 * soft elliptical ground contact shadows.
 *
 * <p>Follows the repository's E5 resource &amp; state invariants:</p>
 * <ul>
 *   <li><strong>Vertex layout:</strong> 12 floats ({@code 48 bytes/vertex}):
 *       loc 0 {@code vec3 aPos}, loc 1 {@code vec3 aNormal}, loc 2 {@code vec3 aColor} (linear RGB),
 *       loc 3 {@code float aEmissive}, loc 4 {@code float aSkyVis}, loc 5 {@code float aAlpha}.</li>
 *   <li><strong>Zero per-frame heap allocations:</strong> Single pre-allocated direct
 *       {@link FloatBuffer}, reusable joint matrix pool, and persistent {@code GL_DYNAMIC_DRAW} VBO.
 *       Flushes automatically if a frame ever exceeds {@link #MAX_BATCH_VERTICES}.</li>
 *   <li><strong>Actual GL state capture &amp; restore:</strong> Captures and restores caller's real
 *       OpenGL flags, blend functions, depth mask/func, cull mode, VAO, VBO, and program in {@code finally}.</li>
 *   <li><strong>Partial-init rollback &amp; 3x idempotent {@link #cleanup()}.</strong></li>
 * </ul>
 */
public final class FaunaRenderer {

    public static final int VERTEX_FLOATS = 12;
    public static final int VERTEX_BYTES = VERTEX_FLOATS * Float.BYTES; // 48 bytes
    public static final int MAX_BATCH_VERTICES = 65_536;
    private static final int MAX_BATCH_FLOATS = MAX_BATCH_VERTICES * VERTEX_FLOATS;
    private static final int MAX_SHADOW_ENTITIES = 512;
    private static final int MAX_SHADOW_FLOATS = MAX_SHADOW_ENTITIES * 6 * VERTEX_FLOATS;

    private static final float SHADOW_Y_OFFSET = 0.035f;
    private static final float SHADOW_MAX_HEIGHT = 12.0f;

    private ShaderProgram shader;
    private int vao = 0;
    private int vbo = 0;
    private FloatBuffer geomBuffer;
    private FloatBuffer shadowBuffer;

    private final FaunaPoseEvaluator poseEvaluator = new FaunaPoseEvaluator();
    private final float[] jointMatrices = new float[FaunaPoseEvaluator.MAX_PARTS * 16];

    // CPU-side timing telemetry (nanoseconds; does NOT measure async GPU execution)
    private long lastCpuPackNanos = 0L;
    private long lastCpuDrawSubmitNanos = 0L;
    private int lastRenderedEntities = 0;
    private int lastEmittedVertices = 0;
    private int lastShadowQuads = 0;
    private int lastDrawCalls = 0;

    // Reusable per-vertex emission state
    private float curColorR, curColorG, curColorB;
    private float curEmissive;
    private float curSkyVis;
    private float curAlpha;

    public void init() {
        if (shader != null && vao != 0) {
            return;
        }
        try {
            shader = new ShaderProgram("/shaders/fauna_vertex.glsl", "/shaders/fauna_fragment.glsl");
            initBuffers();
        } catch (Throwable t) {
            cleanup();
            throw t;
        }
    }

    private void initBuffers() {
        geomBuffer = MemoryUtil.memAllocFloat(MAX_BATCH_FLOATS);
        if (geomBuffer == null) {
            throw new IllegalStateException("Failed to allocate native fauna geometry buffer");
        }
        shadowBuffer = MemoryUtil.memAllocFloat(MAX_SHADOW_FLOATS);
        if (shadowBuffer == null) {
            throw new IllegalStateException("Failed to allocate native fauna shadow buffer");
        }

        int prevVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int prevArrayBuf = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        try {
            vao = glGenVertexArrays();
            if (vao == 0) {
                throw new IllegalStateException("glGenVertexArrays returned 0 for FaunaRenderer");
            }
            glBindVertexArray(vao);

            vbo = glGenBuffers();
            if (vbo == 0) {
                throw new IllegalStateException("glGenBuffers returned 0 for FaunaRenderer");
            }
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, (long) MAX_BATCH_FLOATS * Float.BYTES, GL_DYNAMIC_DRAW);

            glVertexAttribPointer(0, 3, GL_FLOAT, false, VERTEX_BYTES, 0L);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(1, 3, GL_FLOAT, false, VERTEX_BYTES, 3L * Float.BYTES);
            glEnableVertexAttribArray(1);
            glVertexAttribPointer(2, 3, GL_FLOAT, false, VERTEX_BYTES, 6L * Float.BYTES);
            glEnableVertexAttribArray(2);
            glVertexAttribPointer(3, 1, GL_FLOAT, false, VERTEX_BYTES, 9L * Float.BYTES);
            glEnableVertexAttribArray(3);
            glVertexAttribPointer(4, 1, GL_FLOAT, false, VERTEX_BYTES, 10L * Float.BYTES);
            glEnableVertexAttribArray(4);
            glVertexAttribPointer(5, 1, GL_FLOAT, false, VERTEX_BYTES, 11L * Float.BYTES);
            glEnableVertexAttribArray(5);
        } finally {
            glBindBuffer(GL_ARRAY_BUFFER, prevArrayBuf);
            glBindVertexArray(prevVao);
        }
    }

    /**
     * Renders all visible fauna from a {@link FaunaSystem}, matching {@code chunk_fragment.glsl}
     * and {@code precipitation_fragment.glsl} linear HDR lighting, fog, exposure, and tone mapping.
     */
    public void render(FaunaSystem system,
                       Camera camera,
                       FrustumCuller frustumCuller,
                       float partialTick,
                       double timeOfDayTicks,
                       float stormIntensity,
                       Vector3f sunDir,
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
                       float exposure) {
        if (!RenderingConfig.faunaEnabled || system == null) {
            resetTelemetry();
            return;
        }
        renderEntities(system.getEntities(), camera, frustumCuller, partialTick,
                timeOfDayTicks, stormIntensity, sunDir, directLightColor, skyAmbientColor,
                groundAmbientColor, lightningFlash, fogColor, fogStart, fogEnd,
                weatherFogScale, atmosphericFogEnabled, fogOff, exposure,
                RenderingConfig.faunaContactShadowsEnabled);
    }

    /**
     * Renders an arbitrary collection of {@link FaunaEntity} instances.
     * Useful for both live world rendering and deterministic GL showcase / integration tests.
     */
    public void renderEntities(Collection<FaunaEntity> entities,
                               Camera camera,
                               FrustumCuller frustumCuller,
                               float partialTick,
                               double timeOfDayTicks,
                               float stormIntensity,
                               Vector3f sunDir,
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
                               boolean drawContactShadows) {
        resetTelemetry();
        if (entities == null || entities.isEmpty() || camera == null || shader == null
                || vao == 0 || vbo == 0 || geomBuffer == null || shadowBuffer == null
                || sunDir == null || directLightColor == null || skyAmbientColor == null
                || groundAmbientColor == null || fogColor == null) {
            return;
        }

        // Capture actual caller OpenGL state before changing pipeline flags or bindings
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

        long tStart = System.nanoTime();
        long packNanos = 0L;
        long drawNanos = 0L;
        boolean stateConfigured = false;

        try {
            geomBuffer.clear();
            shadowBuffer.clear();
            int geomVerts = 0;
            int shadowVerts = 0;

            FaunaPartShape.VertexConsumer consumer = this::putGeomVertex;

            for (FaunaEntity entity : entities) {
                if (entity == null) {
                    continue;
                }
                float alpha = entity.lerpFadeAlpha(partialTick);
                if (alpha <= 0.01f) {
                    continue;
                }
                FaunaSpecies species = entity.getSpecies();
                if (species == null) {
                    continue;
                }
                FaunaModelDef model = FaunaModelLibrary.getModel(species.id());
                if (model == null) {
                    continue;
                }

                float scale = entity.getScale();
                float ex = (float) entity.lerpX(partialTick);
                float ey = (float) entity.lerpY(partialTick);
                float ez = (float) entity.lerpZ(partialTick);
                float cullRadius = Math.max(model.boundingRadius(), Math.max(species.width(), species.height())) * scale + 0.5f;

                if (frustumCuller != null && !frustumCuller.isBoxInFrustum(
                        ex - cullRadius, ey - 0.5f, ez - cullRadius,
                        ex + cullRadius, ey + cullRadius * 1.4f, ez + cullRadius)) {
                    continue;
                }

                // Compute vertex budget for this entity; flush current batch if needed
                int entityVerts = model.partCount() * 36;
                if (geomVerts > 0 && geomVerts + entityVerts > MAX_BATCH_VERTICES) {
                    long tp = System.nanoTime();
                    packNanos += (tp - tStart);
                    if (!stateConfigured) {
                        configureCommonShaderState(camera, sunDir, directLightColor, skyAmbientColor,
                                groundAmbientColor, lightningFlash, fogColor, fogStart, fogEnd,
                                weatherFogScale, atmosphericFogEnabled, fogOff, exposure);
                        stateConfigured = true;
                    }
                    flushGeometryBatch(geomVerts);
                    drawNanos += (System.nanoTime() - tp);
                    tStart = System.nanoTime();
                    geomBuffer.clear();
                    geomVerts = 0;
                }

                float yaw = entity.lerpYaw(partialTick);
                float pitch = entity.lerpPitch(partialTick);
                float roll = entity.lerpRoll(partialTick);
                float animPhase = entity.lerpAnimPhase(partialTick);
                float skyVis = entity.getSkyVisibility();
                float effectiveEmissive = species.getEffectiveEmissive(timeOfDayTicks, stormIntensity, skyVis);

                poseEvaluator.evaluate(
                        model,
                        ex, ey, ez,
                        yaw, pitch, roll, scale,
                        entity.getState().name(),
                        species.locomotion().name(),
                        animPhase,
                        entity.getAnimSpeed(),
                        entity.getAgeSeconds(),
                        entity.getAlertLookYaw(),
                        entity.getAlertLookPitch(),
                        stormIntensity,
                        jointMatrices
                );

                FaunaPalette pal = species.palette();
                List<FaunaPartDef> parts = model.parts();
                curSkyVis = skyVis;
                curAlpha = alpha;

                for (int i = 0, n = parts.size(); i < n; i++) {
                    FaunaPartDef part = parts.get(i);
                    float shade = part.shadeMultiplier();
                    applyRoleColor(pal, part.colorRole(), shade);
                    curEmissive = part.emissiveFactor() * effectiveEmissive;
                    part.shape().emitTriangles(part, jointMatrices, i * 16, consumer);
                    geomVerts += part.shape().vertexCount();
                }

                lastRenderedEntities++;

                // Queue soft ground contact shadow quad (skip underwater swimmers far below surface)
                if (drawContactShadows && !entity.isInWater() && (shadowVerts / 6) < MAX_SHADOW_ENTITIES) {
                    float groundY = entity.getGroundY();
                    float heightAbove = Math.max(0.0f, ey - groundY);
                    if (heightAbove < SHADOW_MAX_HEIGHT) {
                        float heightFade = 1.0f - (heightAbove / SHADOW_MAX_HEIGHT);
                        heightFade = heightFade * heightFade;
                        float shadowAlpha = 0.42f * alpha * heightFade;
                        if (shadowAlpha > 0.02f) {
                            float sr = Math.max(species.shadowRadius(), model.defaultShadowRadius())
                                    * scale * (0.95f + 0.15f * (1.0f - heightFade));
                            float sy = groundY + SHADOW_Y_OFFSET;
                            emitShadowQuad(ex, sy, ez, sr, sr * 1.15f, yaw, shadowAlpha);
                            shadowVerts += 6;
                            lastShadowQuads++;
                        }
                    }
                }
            }

            long tp = System.nanoTime();
            packNanos += (tp - tStart);

            if (geomVerts > 0 || shadowVerts > 0) {
                if (!stateConfigured) {
                    configureCommonShaderState(camera, sunDir, directLightColor, skyAmbientColor,
                            groundAmbientColor, lightningFlash, fogColor, fogStart, fogEnd,
                            weatherFogScale, atmosphericFogEnabled, fogOff, exposure);
                    stateConfigured = true;
                }
                if (geomVerts > 0) {
                    flushGeometryBatch(geomVerts);
                }
                if (shadowVerts > 0) {
                    flushShadowBatch(shadowVerts);
                }
                drawNanos += (System.nanoTime() - tp);
            }

            lastCpuPackNanos = packNanos;
            lastCpuDrawSubmitNanos = drawNanos;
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

    private void configureCommonShaderState(Camera camera,
                                            Vector3f sunDir,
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
                                            float exposure) {
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

        shader.bind();
        shader.setUniform("uProjection", camera.getProjectionMatrix());
        shader.setUniform("uView", camera.getViewMatrix());
        shader.setUniform("uCameraPos", camera.getPosition());
        shader.setUniform("uSunDir", sunDir);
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
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
    }

    private void flushGeometryBatch(int vertexCount) {
        if (vertexCount <= 0) return;
        geomBuffer.flip();
        glDepthMask(true);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        shader.setUniform("uIsShadowPass", 0);
        glBufferSubData(GL_ARRAY_BUFFER, 0L, geomBuffer);
        glDrawArrays(GL_TRIANGLES, 0, vertexCount);
        lastEmittedVertices += vertexCount;
        lastDrawCalls++;
    }

    private void flushShadowBatch(int vertexCount) {
        if (vertexCount <= 0) return;
        shadowBuffer.flip();
        glDepthMask(false);
        glDisable(GL_CULL_FACE);
        shader.setUniform("uIsShadowPass", 1);
        glBufferSubData(GL_ARRAY_BUFFER, 0L, shadowBuffer);
        glDrawArrays(GL_TRIANGLES, 0, vertexCount);
        lastDrawCalls++;
    }

    private void putGeomVertex(float px, float py, float pz, float nx, float ny, float nz) {
        geomBuffer.put(px).put(py).put(pz)
                  .put(nx).put(ny).put(nz)
                  .put(curColorR).put(curColorG).put(curColorB)
                  .put(curEmissive).put(curSkyVis).put(curAlpha);
    }

    private void emitShadowQuad(float cx, float cy, float cz, float rx, float rz, float yaw, float alpha) {
        float s = (float) Math.sin(yaw);
        float c = (float) Math.cos(yaw);
        // Right vector (+X rotated by yaw): (c, -s); Forward vector (+Z rotated by yaw): (s, c)
        float x0 = cx - rx * c - rz * s, z0 = cz + rx * s - rz * c;
        float x1 = cx + rx * c - rz * s, z1 = cz - rx * s - rz * c;
        float x2 = cx + rx * c + rz * s, z2 = cz - rx * s + rz * c;
        float x3 = cx - rx * c + rz * s, z3 = cz + rx * s + rz * c;

        putShadowVertex(x0, cy, z0, -1f, -1f, alpha);
        putShadowVertex(x2, cy, z2,  1f,  1f, alpha);
        putShadowVertex(x1, cy, z1,  1f, -1f, alpha);

        putShadowVertex(x0, cy, z0, -1f, -1f, alpha);
        putShadowVertex(x3, cy, z3, -1f,  1f, alpha);
        putShadowVertex(x2, cy, z2,  1f,  1f, alpha);
    }

    private void putShadowVertex(float px, float py, float pz, float uvX, float uvY, float alpha) {
        shadowBuffer.put(px).put(py).put(pz)
                    .put(uvX).put(uvY).put(0f)
                    .put(0f).put(0f).put(0f)
                    .put(0f).put(1f).put(alpha);
    }

    private void applyRoleColor(FaunaPalette pal, FaunaColorRole role, float shade) {
        switch (role) {
            case PRIMARY -> { curColorR = pal.pr() * shade; curColorG = pal.pg() * shade; curColorB = pal.pb() * shade; }
            case SECONDARY -> { curColorR = pal.sr() * shade; curColorG = pal.sg() * shade; curColorB = pal.sb() * shade; }
            case ACCENT -> { curColorR = pal.ar() * shade; curColorG = pal.ag() * shade; curColorB = pal.ab() * shade; }
            case BELLY -> { curColorR = pal.br() * shade; curColorG = pal.bg() * shade; curColorB = pal.bb() * shade; }
            case DETAIL -> { curColorR = pal.dr() * shade; curColorG = pal.dg() * shade; curColorB = pal.db() * shade; }
            case EYE -> { curColorR = pal.er() * shade; curColorG = pal.eg() * shade; curColorB = pal.eb() * shade; }
            case EMISSIVE -> { curColorR = pal.mr() * shade; curColorG = pal.mg() * shade; curColorB = pal.mb() * shade; }
        }
    }

    public void cleanup() {
        if (shader != null) {
            shader.cleanup();
            shader = null;
        }
        if (vbo != 0) {
            glDeleteBuffers(vbo);
            vbo = 0;
        }
        if (vao != 0) {
            glDeleteVertexArrays(vao);
            vao = 0;
        }
        if (geomBuffer != null) {
            MemoryUtil.memFree(geomBuffer);
            geomBuffer = null;
        }
        if (shadowBuffer != null) {
            MemoryUtil.memFree(shadowBuffer);
            shadowBuffer = null;
        }
        resetTelemetry();
    }

    private void resetTelemetry() {
        lastCpuPackNanos = 0L;
        lastCpuDrawSubmitNanos = 0L;
        lastRenderedEntities = 0;
        lastEmittedVertices = 0;
        lastShadowQuads = 0;
        lastDrawCalls = 0;
    }

    public long getLastCpuPackNanos() { return lastCpuPackNanos; }
    public long getLastCpuDrawSubmitNanos() { return lastCpuDrawSubmitNanos; }
    public int getLastRenderedEntities() { return lastRenderedEntities; }
    public int getLastEmittedVertices() { return lastEmittedVertices; }
    public int getLastShadowQuads() { return lastShadowQuads; }
    public int getLastDrawCalls() { return lastDrawCalls; }
    public boolean isInitialized() { return shader != null && vao != 0 && vbo != 0; }
}
