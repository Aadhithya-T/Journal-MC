package com.mcjournal.client;

import com.mcjournal.client.gui.FontRenderer;
import com.mcjournal.client.gui.GuiRenderer;
import com.mcjournal.client.gui.HudRenderer;
import com.mcjournal.client.gui.GuiScaleManager;
import org.joml.Vector3f;

import static org.lwjgl.glfw.GLFW.glfwGetTime;
import static org.lwjgl.opengl.GL11.*;

/**
 * GameRenderer orchestrates the multi-pass 3D and 2D rendering pipeline:
 * sky atmosphere, solid/cutout/water voxel geometry, dropped 3D items,
 * selection outline, particle effects, first-person hand viewmodel,
 * in-game HUD & hurt vignette, and menu background.
 */
public class GameRenderer {
    private TextureAtlas atlas;
    private ChunkRenderer chunkRenderer;
    private SkyRenderer skyRenderer;
    private GuiRenderer guiRenderer;
    private FontRenderer fontRenderer;
    private HudRenderer hudRenderer;
    private BlockSelectionRenderer blockSelectionRenderer;
    private FirstPersonHandRenderer handRenderer;
    private ShadowMapRenderer shadowMapRenderer;

    private ShaderProgram chunkShader;
    private final FrustumCuller frustumCuller = new FrustumCuller();
    private final Vector3f effectiveSunDir = new Vector3f();

    public void init() {
        guiRenderer = new GuiRenderer();
        fontRenderer = new FontRenderer();
        fontRenderer.init();
        hudRenderer = new HudRenderer();
        hudRenderer.init();

        skyRenderer = new SkyRenderer();
        skyRenderer.init();

        blockSelectionRenderer = new BlockSelectionRenderer();
        blockSelectionRenderer.init();

        handRenderer = new FirstPersonHandRenderer();
        handRenderer.init();

        atlas = new TextureAtlas();
        chunkRenderer = new ChunkRenderer();

        chunkShader = new ShaderProgram("/shaders/chunk_vertex.glsl", "/shaders/chunk_fragment.glsl");
        atlas.init();

        shadowMapRenderer = new ShadowMapRenderer();
        shadowMapRenderer.init();
    }

    public ShadowMapRenderer getShadowMapRenderer() {
        return shadowMapRenderer;
    }

    public HudRenderer getHudRenderer() { return hudRenderer; }

    public TextureAtlas getAtlas() {
        return atlas;
    }

    public ChunkRenderer getChunkRenderer() {
        return chunkRenderer;
    }

    public FirstPersonHandRenderer getHandRenderer() {
        return handRenderer;
    }

    public GuiRenderer getGuiRenderer() {
        return guiRenderer;
    }

    public FontRenderer getFontRenderer() {
        return fontRenderer;
    }

    public void render(double deltaTime, float partialTick,
                       WorldSession worldSession, AtmosphericTimeSystem timeSystem,
                       Player player, Camera camera, ScreenManager screenManager,
                       Window window, InputHandler input, int currentFps, GameSettings settings) {
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

        if (worldSession != null && worldSession.isInWorld() && worldSession.getChunkManager() != null) {
            worldSession.prepareRender(chunkRenderer);

            int renderDist = worldSession.getChunkManager().getRenderDistance();
            float requiredFar = Math.max(350.0f, renderDist * 16.0f + 96.0f);
            if (Math.abs(camera.getFar() - requiredFar) > 0.5f) {
                camera.setFar(requiredFar);
                camera.updateProjection(window.getAspectRatio());
            }

            Vector3f eyePos = player.getEyePosition(partialTick);
            camera.setPosition(eyePos.x, eyePos.y, eyePos.z);
            camera.setRoll(0.0f);
            camera.updateView();
            frustumCuller.update(camera.getProjectionMatrix(), camera.getViewMatrix());
            chunkRenderer.updateVisibility(frustumCuller, eyePos.x, eyePos.z, renderDist);

            float curTime = (RenderingConfig.fixedAnimationTime >= 0.0f)
                ? RenderingConfig.fixedAnimationTime
                : (float) glfwGetTime();
            float timeOfDayFraction = (float) (timeSystem.getWorldTimeTicks() / 24000.0);

            // Check if player's camera eye position is submerged in water
            int eyeBlockX = (int) Math.floor(eyePos.x);
            int eyeBlockY = (int) Math.floor(eyePos.y);
            int eyeBlockZ = (int) Math.floor(eyePos.z);
            boolean isUnderwater = worldSession.getChunkManager().getBlockStateAt(eyeBlockX, eyeBlockY, eyeBlockZ).isWater();

            // Calibrate atmospheric horizon fog (respects GameSettings.fogMode)
            float curFogStart;
            float curFogEnd;
            if (isUnderwater) {
                curFogStart = RenderingConfig.UNDERWATER_FOG_START;
                curFogEnd = RenderingConfig.UNDERWATER_FOG_END;
            } else if (settings != null && settings.fogMode == 2) {
                // Fog OFF: push beyond camera far plane
                curFogStart = requiredFar + 100.0f;
                curFogEnd = requiredFar + 200.0f;
            } else if (settings != null && settings.fogMode == 1) {
                // Fast fog: slightly closer start/end
                curFogStart = Math.max(24.0f, (renderDist - 3.5f) * 16.0f);
                curFogEnd = Math.max(curFogStart + 16.0f, (renderDist - 1.0f) * 16.0f);
            } else {
                // Fancy fog (default)
                curFogStart = Math.max(32.0f, (renderDist - 2.5f) * 16.0f);
                curFogEnd = Math.max(curFogStart + 16.0f, (renderDist - 0.5f) * 16.0f);
            }
            Vector3f curFogColor = isUnderwater ? timeSystem.getUnderwaterFogColor() : timeSystem.getHorizonColor();

            // 0. Render Directional Sun Shadow Map (skipped automatically at night or underwater)
            boolean shadowsActive = shadowMapRenderer.renderShadowPass(
                    chunkRenderer, atlas, camera, timeSystem.getSunDir(), curTime, isUnderwater,
                    window.getFramebufferWidth(), window.getFramebufferHeight()
            );

            // 1. Render Sky Gradient, Sun, Moon, Stars & Optional M2.2 Clouds (shares exposure + tone mapping with chunk fog)
            if (isUnderwater) {
                skyRenderer.render(camera, timeSystem.getSunDir(),
                        timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(),
                        timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(), timeSystem.getSunColor(),
                        timeOfDayFraction, RenderingConfig.exposure, curTime, false, false, false);
            } else {
                skyRenderer.render(camera, timeSystem.getSunDir(),
                        timeSystem.getZenithColor(), timeSystem.getMidSkyColor(), timeSystem.getHorizonColor(),
                        timeSystem.getHorizonWarmColor(), timeSystem.getAntiSolarColor(), timeSystem.getSunColor(),
                        timeOfDayFraction, RenderingConfig.exposure, curTime,
                        RenderingConfig.m2StylizedSkyEnabled, RenderingConfig.m2CloudsEnabled,
                        RenderingConfig.m2AtmosphericFogEnabled);
            }

            // 2. Render 3D Voxel World With Unified Lighting & Fresnel Water
            chunkShader.bind();
            atlas.bind(0);
            chunkShader.setUniform("uAtlas", 0);
            chunkShader.setUniform("uProjection", camera.getProjectionMatrix());
            chunkShader.setUniform("uView", camera.getViewMatrix());
            Vector3f sunDir = timeSystem.getSunDir();
            if (sunDir.y >= -0.05f) {
                effectiveSunDir.set(sunDir);
            } else {
                effectiveSunDir.set(sunDir).negate();
            }
            chunkShader.setUniform("uSunDir", effectiveSunDir);
            chunkShader.setUniform("uDirectLightColor", timeSystem.getDirectLightColor());
            chunkShader.setUniform("uSkyAmbientColor", timeSystem.getSkyAmbientColor());
            chunkShader.setUniform("uGroundAmbientColor", timeSystem.getGroundAmbientColor());
            chunkShader.setUniform("uFogColor", curFogColor);
            chunkShader.setUniform("uFogStart", curFogStart);
            chunkShader.setUniform("uFogEnd", curFogEnd);
            chunkShader.setUniform("uRawSunDir", sunDir);
            chunkShader.setUniform("uHorizonWarmColor", timeSystem.getHorizonWarmColor());
            boolean fogOff = (settings != null && settings.fogMode == 2);
            boolean fogFancy = (settings == null || settings.fogMode == 0);
            chunkShader.setUniform("uAtmosphericFogEnabled", (RenderingConfig.m2AtmosphericFogEnabled && !isUnderwater) ? 1 : 0);
            chunkShader.setUniform("uFogFancy", fogFancy ? 1 : 0);
            chunkShader.setUniform("uFogOff", fogOff ? 1 : 0);
            chunkShader.setUniform("uCameraPos", camera.getPosition());
            chunkShader.setUniform("uTime", curTime);
            chunkShader.setUniform("uExposure", RenderingConfig.exposure);
            chunkShader.setUniform("uDebugMode", RenderingConfig.currentDebugMode);
            chunkShader.setUniform("uIsUnderwater", isUnderwater ? 1 : 0);

            // Water parameters from RenderingConfig
            chunkShader.setUniform("uWaterShallowColor", RenderingConfig.WATER_SHALLOW_COLOR);
            chunkShader.setUniform("uWaterMidColor", RenderingConfig.WATER_MID_COLOR);
            chunkShader.setUniform("uWaterDeepColor", RenderingConfig.WATER_DEEP_COLOR);
            chunkShader.setUniform("uWaterFresnelF0", RenderingConfig.WATER_FRESNEL_F0);
            chunkShader.setUniform("uWaterSpecularPower", RenderingConfig.WATER_SPECULAR_POWER);
            chunkShader.setUniform("uWaterSpecularStrength", RenderingConfig.WATER_SPECULAR_STRENGTH);
            chunkShader.setUniform("uWaterAbsorptionMu", RenderingConfig.WATER_ABSORPTION_MU);
            chunkShader.setUniform("uAoMinClamp", RenderingConfig.aoMinClamp);
            chunkShader.setUniform("uM3SurfaceVariation", RenderingConfig.m3SurfaceVariationEnabled ? 1 : 0);
            chunkShader.setUniform("uM4StylizedWater", RenderingConfig.m4StylizedWaterEnabled ? 1 : 0);
            chunkShader.setUniform("uCloudsEnabled", RenderingConfig.m2CloudsEnabled ? 1 : 0);
            chunkShader.setUniform("uZenithColor", timeSystem.getZenithColor());
            chunkShader.setUniform("uMidSkyColor", timeSystem.getMidSkyColor());
            chunkShader.setUniform("uHorizonColor", timeSystem.getHorizonColor());
            chunkShader.setUniform("uWaterEdgeColor", RenderingConfig.M4_WATER_EDGE_COLOR);
            chunkShader.setUniform("uWaterFoamColor", RenderingConfig.M4_WATER_FOAM_COLOR);
            chunkShader.setUniform("uM4WaterFresnelF0", RenderingConfig.M4_WATER_FRESNEL_F0);
            chunkShader.setUniform("uM4WaterAbsorptionMu", RenderingConfig.M4_WATER_ABSORPTION_MU);
            chunkShader.setUniform("uM4WaterShallowColor", RenderingConfig.M4_WATER_SHALLOW_COLOR);
            chunkShader.setUniform("uM4WaterMidColor", RenderingConfig.M4_WATER_MID_COLOR);
            chunkShader.setUniform("uM4WaterDeepColor", RenderingConfig.M4_WATER_DEEP_COLOR);
            chunkShader.setUniform("uM5FoliageEnabled", RenderingConfig.m5FoliageEnabled ? 1 : 0);
            chunkShader.setUniform("uWindStrength", RenderingConfig.m5WindStrength);

            // M6 Directional Shadow Map uniforms (bound on texture unit 1; atlas stays on unit 0)
            chunkShader.setUniform("uShadowsEnabled", shadowsActive ? 1 : 0);
            chunkShader.setUniform("uLightSpaceMatrix", shadowMapRenderer.getLightSpaceMatrix());
            chunkShader.setUniform("uShadowFade", shadowMapRenderer.getCurrentShadowFade());
            chunkShader.setUniform("uShadowStrength", RenderingConfig.m6ShadowStrength);
            chunkShader.setUniform("uShadowTexelSize", shadowMapRenderer.getTexelSize());
            chunkShader.setUniform("uShadowPcfMode", RenderingConfig.m6ShadowPcfMode);
            chunkShader.setUniform("uShadowBiasMin", RenderingConfig.m6ShadowBiasMin);
            chunkShader.setUniform("uShadowBiasSlope", RenderingConfig.m6ShadowBiasSlope);
            chunkShader.setUniform("uShadowNormalOffset", RenderingConfig.m6ShadowNormalOffset);
            shadowMapRenderer.bindDepthTexture(1);
            chunkShader.setUniform("uShadowMap", 1);
            atlas.bind(0);

            // 1. Render Solid Geometry
            chunkShader.setUniform("uIsWater", 0);
            chunkShader.setUniform("uIsCutout", 0);
            chunkShader.setUniform("uIsFoliage", 0);
            chunkRenderer.renderSolid();

            // 2. Render Cutout Geometry (chunk leaves, tall grass, flowers)
            chunkShader.setUniform("uIsCutout", 1);
            chunkShader.setUniform("uIsFoliage", 1);
            chunkRenderer.renderCutout();

            // 3. Render Dropped 3D Item Entities (keep cutout alpha discard active, disable foliage sway/SSS)
            chunkShader.setUniform("uIsFoliage", 0);
            chunkShader.setUniform("uIsCutout", 1);
            worldSession.getItemEntityManager().render(chunkShader, camera, partialTick);

            // 4. Render Water Geometry
            chunkShader.setUniform("uIsCutout", 0);
            chunkShader.setUniform("uIsFoliage", 0);
            chunkShader.setUniform("uIsWater", 1);
            chunkRenderer.renderWater(isUnderwater);

            chunkShader.unbind();
            shadowMapRenderer.unbindDepthTexture(1);
            atlas.bind(0);
            atlas.unbind();

            // 3. Render Block Selection Outline
            if (!screenManager.hasScreen()) {
                Raycast.Hit hit = worldSession.getBlockPlacementManager().getCurrentHit();
                if (hit != null) {
                    blockSelectionRenderer.render(camera, hit.bx, hit.by, hit.bz);
                }
            }

            // 4. Render Disintegration Particles
            worldSession.getParticleManager().render(camera);

            // 4.5 Render First-Person Hand & Viewmodel
            if (!screenManager.hasScreen()) {
                handRenderer.update((float) deltaTime, player);
                handRenderer.render(camera, player, atlas, timeSystem.getSunDir(),
                        timeSystem.getDirectLightColor(), timeSystem.getSkyAmbientColor(),
                        timeSystem.getGroundAmbientColor(), window.getAspectRatio(), RenderingConfig.exposure);
            }

            // 5. In-Game HUD (Rendered in logical GUI coordinates)
            if (!screenManager.hasScreen() && settings.showHud && hudRenderer != null) {
                GuiScaleManager scaleManager = screenManager.getScaleManager();
                scaleManager.update(window.getFramebufferWidth(), window.getFramebufferHeight(),
                                     window.getWindowWidth(), window.getWindowHeight());

                guiRenderer.begin(scaleManager.getGuiWidth(), scaleManager.getGuiHeight(),
                        scaleManager.getViewportX(), scaleManager.getViewportY(),
                        scaleManager.getViewportWidth(), scaleManager.getViewportHeight(),
                        scaleManager.getFramebufferHeight());
                try {
                    int renderedCount = (chunkRenderer != null) ? chunkRenderer.getLastRenderedChunks() : 0;
                    int loadedCount = (chunkRenderer != null) ? chunkRenderer.getLoadedMeshCount() : 0;
                    Raycast.Hit currentHit = worldSession.getBlockPlacementManager().getCurrentHit();

                    hudRenderer.getContext().update(
                            player, worldSession, timeSystem, settings,
                            currentHit,
                            worldSession.getCurrentBiome(),
                            atlas != null ? atlas.getTextureId() : 0,
                            currentFps, renderedCount, loadedCount, (float) partialTick,
                            scaleManager.getGuiWidth(), scaleManager.getGuiHeight()
                    );
                    hudRenderer.render(guiRenderer, fontRenderer, hudRenderer.getContext());
                } finally {
                    guiRenderer.end();
                }
            }
        } else {
            // Authentic Minecraft dirt background (Title / Menus)
            if (atlas != null) {
                guiRenderer.begin(window.getFramebufferWidth(), window.getFramebufferHeight());
                try {
                    guiRenderer.drawDirtBackground(atlas.getTextureId(), window.getFramebufferWidth(), window.getFramebufferHeight());
                } finally {
                    guiRenderer.end();
                }
            }
        }

        // 6. Active Screen Menu Overlay
        screenManager.render(guiRenderer, fontRenderer, input, (float) deltaTime,
                window.getFramebufferWidth(), window.getFramebufferHeight(),
                window.getWindowWidth(), window.getWindowHeight());

        // Latch frame statistics for the debug overlay
        EngineMetrics.getInstance().endFrame();
    }

    public void cleanup() {
        if (shadowMapRenderer != null) shadowMapRenderer.cleanup();
        if (chunkShader != null) chunkShader.cleanup();
        if (skyRenderer != null) skyRenderer.cleanup();
        if (atlas != null) atlas.cleanup();
        if (chunkRenderer != null) chunkRenderer.cleanup();
        if (guiRenderer != null) guiRenderer.cleanup();
        if (fontRenderer != null) fontRenderer.cleanup();
        if (blockSelectionRenderer != null) blockSelectionRenderer.cleanup();
        if (handRenderer != null) handRenderer.cleanup();
        if (hudRenderer != null) hudRenderer.cleanup();
    }
}
