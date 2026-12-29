package com.mcjournal.client;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Directional sun shadow map renderer for OpenGL 3.3 Core (Phase 2.5 M6).
 *
 * Uses a single stabilized orthographic depth texture with light-space texel snapping
 * to eliminate swimming/shimmering during camera movement and rotation.
 * Nighttime moon illumination never uses daytime sun shadows (shadowFade drops to 0.0
 * strictly from rawSunDir.y <= 0.02, skipping the depth pass entirely).
 */
public class ShadowMapRenderer {
    public static final int MIN_RESOLUTION = 256;
    public static final int MAX_RESOLUTION = 4096;
    public static final float DEPTH_HALF_SPAN = 260.0f;
    public static final float SHADOW_FADE_START_Y = 0.02f;
    public static final float SHADOW_FADE_FULL_Y = 0.14f;
    public static final float MIN_PROJ_SUN_Y = 0.10f;

    private int fboId = 0;
    private int depthTextureId = 0;
    private int allocatedResolution = 0;
    private ShaderProgram shadowShader;

    private final FrustumCuller shadowCuller = new FrustumCuller();
    private final Matrix4f lightView = new Matrix4f();
    private final Matrix4f lightProjection = new Matrix4f();
    private final Matrix4f lightSpaceMatrix = new Matrix4f();

    private final Vector3f scratchSunDir = new Vector3f();
    private final Vector3f scratchEye = new Vector3f();
    private final Vector3f scratchCenter = new Vector3f();
    private final Vector3f scratchUp = new Vector3f();
    private final Vector3f scratchLookXZ = new Vector3f();
    private final Vector4f scratchFocusLS = new Vector4f();

    private float currentShadowFade = 0.0f;
    private int lastShadowChunks = 0;
    private double lastCpuPassMs = 0.0;

    public void init() {
        shadowShader = new ShaderProgram("/shaders/shadow_vertex.glsl", "/shaders/shadow_fragment.glsl");
        ensureAllocated(RenderingConfig.m6ShadowResolution);
    }

    public static int clampResolution(int requested) {
        return Math.clamp(requested, MIN_RESOLUTION, MAX_RESOLUTION);
    }

    /**
     * Smoothly fades directional sun shadows based strictly on astronomical raw sun elevation.
     * Guarantees zero shadows during dusk/night moon lighting (rawSunDir.y <= 0.02).
     */
    public static float computeShadowFade(float rawSunY) {
        float t = Math.clamp((rawSunY - SHADOW_FADE_START_Y) / (SHADOW_FADE_FULL_Y - SHADOW_FADE_START_Y), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Computes a stable, texel-snapped orthographic light-space matrix from raw sun direction.
     * Pure math helper (headless-safe for unit testing).
     */
    public static void computeLightSpaceMatrices(
            Vector3f rawSunDir,
            Vector3f cameraPos,
            Vector3f cameraLookDir,
            float halfExtent,
            int resolution,
            Matrix4f outView,
            Matrix4f outProj,
            Matrix4f outLightSpace,
            Vector3f tmpDir,
            Vector3f tmpUp,
            Vector3f tmpLookXZ,
            Vector4f tmpFocusLS) {

        float safeHalfExtent = Math.max(16.0f, halfExtent);
        int safeRes = clampResolution(resolution);

        // Gently clamp near-horizon elevation so sunrise/sunset matrices stay bounded & stable
        // while shadowFade smoothly attenuates visibility between 0.14 and 0.02.
        tmpDir.set(rawSunDir);
        if (tmpDir.lengthSquared() < 1e-6f) {
            tmpDir.set(0.0f, 1.0f, 0.35f);
        }
        tmpDir.normalize();
        if (tmpDir.y < MIN_PROJ_SUN_Y) {
            float horizLen = (float) Math.hypot(tmpDir.x, tmpDir.z);
            if (horizLen < 1e-4f) {
                tmpDir.set(0.0f, MIN_PROJ_SUN_Y, 1.0f).normalize();
            } else {
                float targetHoriz = (float) Math.sqrt(Math.max(0.0f, 1.0f - MIN_PROJ_SUN_Y * MIN_PROJ_SUN_Y));
                float s = targetHoriz / horizLen;
                tmpDir.set(tmpDir.x * s, MIN_PROJ_SUN_Y, tmpDir.z * s);
            }
        }

        // Guard against collinear up vector at high noon
        if (Math.abs(tmpDir.y) > 0.95f) {
            tmpUp.set(0.0f, 0.0f, -1.0f);
        } else {
            tmpUp.set(0.0f, 1.0f, 0.0f);
        }

        // Origin-anchored rotation prevents rotation-induced swimming when combined with texel snapping
        outView.identity().lookAt(tmpDir.x * 10.0f, tmpDir.y * 10.0f, tmpDir.z * 10.0f, 0.0f, 0.0f, 0.0f, tmpUp.x, tmpUp.y, tmpUp.z);

        // Bias focus slightly forward along horizontal look direction for better near/mid coverage
        tmpLookXZ.set(cameraLookDir.x, 0.0f, cameraLookDir.z);
        float lookLen = tmpLookXZ.length();
        float forwardOffset = safeHalfExtent * 0.35f;
        float focusX = cameraPos.x;
        float focusY = cameraPos.y;
        float focusZ = cameraPos.z;
        if (lookLen > 1e-3f) {
            focusX += (tmpLookXZ.x / lookLen) * forwardOffset;
            focusZ += (tmpLookXZ.z / lookLen) * forwardOffset;
        }

        tmpFocusLS.set(focusX, focusY, focusZ, 1.0f).mul(outView);

        float worldUnitsPerTexel = (2.0f * safeHalfExtent) / (float) safeRes;
        float snappedX = (float) Math.floor(tmpFocusLS.x / worldUnitsPerTexel) * worldUnitsPerTexel;
        float snappedY = (float) Math.floor(tmpFocusLS.y / worldUnitsPerTexel) * worldUnitsPerTexel;
        float snappedZ = (float) Math.floor(tmpFocusLS.z / worldUnitsPerTexel) * worldUnitsPerTexel;

        float left = snappedX - safeHalfExtent;
        float right = snappedX + safeHalfExtent;
        float bottom = snappedY - safeHalfExtent;
        float top = snappedY + safeHalfExtent;
        float zNear = -snappedZ - DEPTH_HALF_SPAN;
        float zFar = -snappedZ + DEPTH_HALF_SPAN;

        outProj.identity().ortho(left, right, bottom, top, zNear, zFar);
        outLightSpace.set(outProj).mul(outView);
    }

    public void ensureAllocated(int requestedResolution) {
        int res = clampResolution(requestedResolution);
        if (fboId != 0 && depthTextureId != 0 && allocatedResolution == res) {
            return;
        }

        if (depthTextureId != 0) {
            glDeleteTextures(depthTextureId);
            depthTextureId = 0;
        }
        if (fboId != 0) {
            glDeleteFramebuffers(fboId);
            fboId = 0;
        }

        depthTextureId = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, depthTextureId);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, res, res, 0, GL_DEPTH_COMPONENT, GL_FLOAT, (java.nio.FloatBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_BORDER);
        glTexParameterfv(GL_TEXTURE_2D, GL_TEXTURE_BORDER_COLOR, new float[]{1.0f, 1.0f, 1.0f, 1.0f});

        fboId = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, fboId);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depthTextureId, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);

        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glBindTexture(GL_TEXTURE_2D, 0);
            glDeleteFramebuffers(fboId);
            glDeleteTextures(depthTextureId);
            fboId = 0;
            depthTextureId = 0;
            allocatedResolution = 0;
            throw new IllegalStateException("Shadow map framebuffer incomplete: status=0x" + Integer.toHexString(status));
        }

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glBindTexture(GL_TEXTURE_2D, 0);
        allocatedResolution = res;
    }

    /**
     * Renders solid and alpha-tested cutout foliage geometry into the directional shadow depth map.
     * Water is intentionally excluded so transparent lakes never cast solid-block shadows.
     *
     * @return true if the shadow map was updated this frame; false if skipped (disabled, underwater, or night).
     */
    public boolean renderShadowPass(
            ChunkRenderer chunkRenderer,
            TextureAtlas atlas,
            Camera camera,
            Vector3f rawSunDir,
            float curTime,
            boolean isUnderwater,
            int restoreWidth,
            int restoreHeight) {
        return renderShadowPass(chunkRenderer, atlas, camera, rawSunDir, curTime, isUnderwater,
                restoreWidth, restoreHeight, RenderingConfig.m5WindStrength, 1.0f);
    }

    /**
     * Weather-aware directional shadow pass sharing the exact {@code effectiveWindStrength}
     * with the main chunk pass so foliage shadows stay locked to swaying leaves.
     * Does not skip the shadow pass based on weather fade (only astronomical elevation/disabled/underwater).
     */
    public boolean renderShadowPass(
            ChunkRenderer chunkRenderer,
            TextureAtlas atlas,
            Camera camera,
            Vector3f rawSunDir,
            float curTime,
            boolean isUnderwater,
            int restoreWidth,
            int restoreHeight,
            float effectiveWindStrength,
            float shadowWeatherScale) {

        long t0 = System.nanoTime();
        if (!RenderingConfig.m6ShadowsEnabled || isUnderwater || chunkRenderer == null || shadowShader == null) {
            currentShadowFade = 0.0f;
            lastShadowChunks = 0;
            lastCpuPassMs = 0.0;
            return false;
        }

        float astroFade = computeShadowFade(rawSunDir.y);
        if (astroFade <= 0.001f) {
            currentShadowFade = 0.0f;
            lastShadowChunks = 0;
            lastCpuPassMs = 0.0;
            return false;
        }
        currentShadowFade = astroFade * Math.clamp(shadowWeatherScale, 0.0f, 1.0f);

        ensureAllocated(RenderingConfig.m6ShadowResolution);

        // Compute light-space matrix & update independent shadow frustum culler
        scratchEye.set(camera.getLookDirection());
        computeLightSpaceMatrices(
                rawSunDir,
                camera.getPosition(),
                scratchEye,
                RenderingConfig.m6ShadowDistance,
                allocatedResolution,
                lightView,
                lightProjection,
                lightSpaceMatrix,
                scratchSunDir,
                scratchUp,
                scratchLookXZ,
                scratchFocusLS
        );
        shadowCuller.update(lightProjection, lightView);
        lastShadowChunks = chunkRenderer.updateShadowVisibility(shadowCuller);

        // Bind depth FBO & clear depth buffer
        glBindFramebuffer(GL_FRAMEBUFFER, fboId);
        glViewport(0, 0, allocatedResolution, allocatedResolution);
        glClear(GL_DEPTH_BUFFER_BIT);
        glColorMask(false, false, false, false);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(true);
        glEnable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(RenderingConfig.m6ShadowPolyOffsetFactor, RenderingConfig.m6ShadowPolyOffsetUnits);

        shadowShader.bind();
        shadowShader.setUniform("uLightSpaceMatrix", lightSpaceMatrix);
        shadowShader.setUniform("uTime", curTime);
        shadowShader.setUniform("uM5FoliageEnabled", RenderingConfig.m5FoliageEnabled ? 1 : 0);
        shadowShader.setUniform("uWindStrength", effectiveWindStrength);
        if (atlas != null) {
            atlas.bind(0);
            shadowShader.setUniform("uAtlas", 0);
        }

        // 1. Solid opaque shadow casters (terrain, logs, stone, structures)
        shadowShader.setUniform("uIsCutout", 0);
        shadowShader.setUniform("uIsFoliage", 0);
        chunkRenderer.renderShadowSolid();

        // 2. Cutout foliage shadow casters (leaves, tall grass, flowers) with matching M5 wind sway
        shadowShader.setUniform("uIsCutout", 1);
        shadowShader.setUniform("uIsFoliage", 1);
        chunkRenderer.renderShadowCutout();

        shadowShader.unbind();
        if (atlas != null) {
            atlas.unbind();
        }

        // Restore main framebuffer & pipeline state
        glDisable(GL_POLYGON_OFFSET_FILL);
        glColorMask(true, true, true, true);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, restoreWidth, restoreHeight);

        lastCpuPassMs = (System.nanoTime() - t0) / 1_000_000.0;
        return true;
    }

    public void bindDepthTexture(int unit) {
        if (depthTextureId == 0) return;
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, depthTextureId);
    }

    public void unbindDepthTexture(int unit) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, 0);
    }

    public Matrix4f getLightSpaceMatrix() {
        return lightSpaceMatrix;
    }

    public float getCurrentShadowFade() {
        return currentShadowFade;
    }

    public int getAllocatedResolution() {
        return allocatedResolution;
    }

    public float getTexelSize() {
        return (allocatedResolution > 0) ? (1.0f / (float) allocatedResolution) : 0.0f;
    }

    public int getLastShadowChunks() {
        return lastShadowChunks;
    }

    public double getLastCpuPassMs() {
        return lastCpuPassMs;
    }

    public void cleanup() {
        if (shadowShader != null) {
            shadowShader.cleanup();
            shadowShader = null;
        }
        if (depthTextureId != 0) {
            glDeleteTextures(depthTextureId);
            depthTextureId = 0;
        }
        if (fboId != 0) {
            glDeleteFramebuffers(fboId);
            fboId = 0;
        }
        allocatedResolution = 0;
        currentShadowFade = 0.0f;
        lastShadowChunks = 0;
    }
}
