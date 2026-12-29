package com.mcjournal.client;

import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

public class SkyRenderer {
    private int skyVao = 0;
    private int skyVbo = 0;
    private ShaderProgram skyShader;
    private final org.joml.Vector2f cloudOffsetVec = new org.joml.Vector2f();

    // Cube vertices for sky box dome
    private static final float[] SKY_BOX_VERTICES = {
        -1.0f,  1.0f, -1.0f,
        -1.0f, -1.0f, -1.0f,
         1.0f, -1.0f, -1.0f,
         1.0f, -1.0f, -1.0f,
         1.0f,  1.0f, -1.0f,
        -1.0f,  1.0f, -1.0f,

        -1.0f, -1.0f,  1.0f,
        -1.0f, -1.0f, -1.0f,
        -1.0f,  1.0f, -1.0f,
        -1.0f,  1.0f, -1.0f,
        -1.0f,  1.0f,  1.0f,
        -1.0f, -1.0f,  1.0f,

         1.0f, -1.0f, -1.0f,
         1.0f, -1.0f,  1.0f,
         1.0f,  1.0f,  1.0f,
         1.0f,  1.0f,  1.0f,
         1.0f,  1.0f, -1.0f,
         1.0f, -1.0f, -1.0f,

        -1.0f, -1.0f,  1.0f,
        -1.0f,  1.0f,  1.0f,
         1.0f,  1.0f,  1.0f,
         1.0f,  1.0f,  1.0f,
         1.0f, -1.0f,  1.0f,
        -1.0f, -1.0f,  1.0f,

        -1.0f,  1.0f, -1.0f,
         1.0f,  1.0f, -1.0f,
         1.0f,  1.0f,  1.0f,
         1.0f,  1.0f,  1.0f,
        -1.0f,  1.0f,  1.0f,
        -1.0f,  1.0f, -1.0f,

        -1.0f, -1.0f, -1.0f,
        -1.0f, -1.0f,  1.0f,
         1.0f, -1.0f, -1.0f,
         1.0f, -1.0f, -1.0f,
        -1.0f, -1.0f,  1.0f,
         1.0f, -1.0f,  1.0f
    };

    public void init() {
        skyShader = new ShaderProgram("/shaders/sky_vertex.glsl", "/shaders/sky_fragment.glsl");

        skyVao = glGenVertexArrays();
        glBindVertexArray(skyVao);

        skyVbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, skyVbo);
        FloatBuffer buf = MemoryUtil.memAllocFloat(SKY_BOX_VERTICES.length);
        try {
            buf.put(SKY_BOX_VERTICES).flip();
            glBufferData(GL_ARRAY_BUFFER, buf, GL_STATIC_DRAW);
            glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, 0);
            glEnableVertexAttribArray(0);
        } finally {
            MemoryUtil.memFree(buf);
        }

        glBindVertexArray(0);
    }

    public void render(Camera camera, Vector3f sunDir, Vector3f zenithColor, Vector3f horizonColor, Vector3f sunColor, float timeOfDay) {
        render(camera, sunDir, zenithColor, horizonColor, sunColor, timeOfDay, RenderingConfig.exposure);
    }

    public void render(Camera camera, Vector3f sunDir, Vector3f zenithColor, Vector3f horizonColor, Vector3f sunColor, float timeOfDay, float exposure) {
        render(camera, sunDir, zenithColor, horizonColor, horizonColor, horizonColor, horizonColor, sunColor, timeOfDay, exposure, 0.0f, false, false, false);
    }

    public void render(Camera camera, Vector3f sunDir,
                       Vector3f zenithColor, Vector3f midSkyColor, Vector3f horizonColor,
                       Vector3f horizonWarmColor, Vector3f antiSolarColor, Vector3f sunColor,
                       float timeOfDay, float exposure, float time,
                       boolean stylizedSky, boolean cloudsEnabled, boolean atmosphericFogEnabled) {
        render(camera, sunDir, zenithColor, midSkyColor, horizonColor, horizonWarmColor, antiSolarColor, sunColor,
                timeOfDay, exposure, time, stylizedSky, cloudsEnabled, atmosphericFogEnabled,
                AtmosphereState.NEUTRAL_CLOUD_COVER, 0.0f,
                time * (float) AtmosphereState.BASE_CLOUD_DX, time * (float) AtmosphereState.BASE_CLOUD_DZ,
                0.0f);
    }

    public void render(Camera camera, Vector3f sunDir,
                       Vector3f zenithColor, Vector3f midSkyColor, Vector3f horizonColor,
                       Vector3f horizonWarmColor, Vector3f antiSolarColor, Vector3f sunColor,
                       float timeOfDay, float exposure, float time,
                       boolean stylizedSky, boolean cloudsEnabled, boolean atmosphericFogEnabled,
                       float cloudCover, float overcast, float cloudOffsetX, float cloudOffsetZ,
                       float lightningFlash) {
        if (skyVao == 0 || skyShader == null) return;

        // Render behind everything with depth func LEQUAL and blending disabled
        glDisable(GL_BLEND);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(false);

        skyShader.bind();
        skyShader.setUniform("uProjection", camera.getProjectionMatrix());
        skyShader.setUniform("uView", camera.getViewMatrix());
        skyShader.setUniform("uSunDir", sunDir);
        skyShader.setUniform("uZenithColor", zenithColor);
        skyShader.setUniform("uMidSkyColor", midSkyColor);
        skyShader.setUniform("uHorizonColor", horizonColor);
        skyShader.setUniform("uHorizonWarmColor", horizonWarmColor);
        skyShader.setUniform("uAntiSolarColor", antiSolarColor);
        skyShader.setUniform("uSunColor", sunColor);
        skyShader.setUniform("uTimeOfDay", timeOfDay);
        skyShader.setUniform("uExposure", exposure);
        skyShader.setUniform("uTime", time);
        skyShader.setUniform("uStylizedSky", stylizedSky ? 1 : 0);
        skyShader.setUniform("uCloudsEnabled", cloudsEnabled ? 1 : 0);
        skyShader.setUniform("uAtmosphericFogEnabled", atmosphericFogEnabled ? 1 : 0);
        skyShader.setUniform("uCloudCover", cloudCover);
        skyShader.setUniform("uOvercast", overcast);
        cloudOffsetVec.set(cloudOffsetX, cloudOffsetZ);
        skyShader.setUniform("uCloudOffset", cloudOffsetVec);
        skyShader.setUniform("uLightningFlash", lightningFlash);

        glBindVertexArray(skyVao);
        glDrawArrays(GL_TRIANGLES, 0, 36);
        glBindVertexArray(0);

        skyShader.unbind();

        glDepthMask(true);
        glDepthFunc(GL_LEQUAL);
    }

    public void cleanup() {
        if (skyShader != null) {
            skyShader.cleanup();
            skyShader = null;
        }
        if (skyVbo != 0) glDeleteBuffers(skyVbo);
        if (skyVao != 0) glDeleteVertexArrays(skyVao);
        skyVao = skyVbo = 0;
    }
}
