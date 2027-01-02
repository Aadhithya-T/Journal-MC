package com.mcjournal.client;

import com.mcjournal.client.fauna.FaunaRenderer;
import com.mcjournal.client.gui.FontRenderer;
import com.mcjournal.client.gui.GuiRenderer;
import com.mcjournal.client.gui.HudRenderer;
import com.mcjournal.client.gui.GuiScaleManager;
import com.mcjournal.world.environment.EnvironmentSampler;
import com.mcjournal.world.environment.MutableEnvironment;
import com.mcjournal.world.environment.WeatherConfig;
import com.mcjournal.world.environment.WeatherEvalContext;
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
    private BiomeTintMap biomeTintMap;

    private ShaderProgram chunkShader;
    private final FrustumCuller frustumCuller = new FrustumCuller();
    private final Vector3f effectiveSunDir = new Vector3f();
    private final BiomeVisualPalette.BlendedTints camBiomeTints = new BiomeVisualPalette.BlendedTints();
    private final Vector3f biomeZenith = new Vector3f();
    private final Vector3f biomeMidSky = new Vector3f();
    private final Vector3f biomeHorizon = new Vector3f();
    private final Vector3f biomeHorizonWarm = new Vector3f();
    private final Vector3f biomeAntiSolar = new Vector3f();
    private final Vector3f biomeFog = new Vector3f();
    private final org.joml.Vector2f biomeMapOriginVec = new org.joml.Vector2f();
    private final Vector3f handDirectLight = new Vector3f();
    private final Vector3f handSkyAmbient = new Vector3f();
    private final Vector3f handGroundAmbient = new Vector3f();
    private final Vector3f chunkDirectLight = new Vector3f();
    private final Vector3f chunkSkyAmbient = new Vector3f();
    private final Vector3f chunkGroundAmbient = new Vector3f();
    private final org.joml.Vector2f cloudOffsetVec = new org.joml.Vector2f();
    private final AtmosphereState atmosphereState = new AtmosphereState();
    private final PrecipitationSystem precipitationSystem = new PrecipitationSystem();
    private PrecipitationRenderer precipitationRenderer;
    private FaunaRenderer faunaRenderer;
    private boolean faunaInitFailed = false;
    private com.mcjournal.ChunkManager lastPrecipCm = null;
    private final MutableEnvironment scratchEnv = new MutableEnvironment();
    private WeatherEvalContext weatherEvalContext = WeatherEvalContext.NATURAL;
    private float lastShadowWind = 1.0f;
    private float lastMainWind = 1.0f;
    private int lastEyeSkyX = Integer.MIN_VALUE;
    private int lastEyeSkyY = Integer.MIN_VALUE;
    private int lastEyeSkyZ = Integer.MIN_VALUE;
    private com.mcjournal.ChunkManager lastEyeSkyCm = null;
    private float currentEyeSkyVis = 1.0f;

    public void init() {
        guiRenderer = new GuiRenderer();
        fontRenderer = new FontRenderer();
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

        biomeTintMap = new BiomeTintMap();
        biomeTintMap.init();

        PrecipitationRenderer pr = new PrecipitationRenderer();
        pr.init();
        precipitationRenderer = pr;

        tryInitFaunaRenderer();
    }

    private void tryInitFaunaRenderer() {
        if (faunaRenderer != null || faunaInitFailed || !RenderingConfig.faunaEnabled) {
            return;
        }
        FaunaRenderer fr = new FaunaRenderer();
        try {
            fr.init();
            faunaRenderer = fr;
        } catch (Throwable t) {
            faunaInitFailed = true;
            faunaRenderer = null;
            try {
                fr.cleanup();
            } catch (Throwable ignored) {}
            System.err.println("[GameRenderer] ERROR: FaunaRenderer initialization failed; fauna rendering disabled: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    public BiomeTintMap getBiomeTintMap() {
        return biomeTintMap;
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

    public FontRenderer setFontConfig(FontRenderer.FontConfig config) {
        if (config == null) return fontRenderer;
        if (fontRenderer != null && fontRenderer.getConfig() == config) {
            return fontRenderer;
        }
        FontRenderer.ACTIVE_CONFIG = config;
        FontRenderer next = new FontRenderer(config);
        if (fontRenderer != null) {
            fontRenderer.cleanup();
        }
        this.fontRenderer = next;
        return this.fontRenderer;
    }

    public AtmosphereState getAtmosphereState() {
        return atmosphereState;
    }

    public PrecipitationSystem getPrecipitationSystem() {
        return precipitationSystem;
    }

    public PrecipitationRenderer getPrecipitationRenderer() {
        return precipitationRenderer;
    }

    public FaunaRenderer getFaunaRenderer() {
        return faunaRenderer;
    }

    public void setWeatherEvalContext(WeatherEvalContext evalContext) {
        this.weatherEvalContext = (evalContext != null) ? evalContext : WeatherEvalContext.NATURAL;
    }

    public WeatherEvalContext getWeatherEvalContext() {
        return weatherEvalContext;
    }

    public float getLastShadowWind() {
        return lastShadowWind;
    }

    public float getLastMainWind() {
        return lastMainWind;
    }

    private static void applyOvercastSkyTint(Vector3f color, float overcast) {
        if (overcast <= 0.0001f) return;
        float lum = color.x * 0.2126f + color.y * 0.7152f + color.z * 0.0722f;
        float t = Math.clamp(overcast, 0.0f, 1.0f) * 0.72f;
        float dim = 1.0f - Math.clamp(overcast, 0.0f, 1.0f) * 0.34f;
        color.x = (color.x + (lum * 0.94f - color.x) * t) * dim;
        color.y = (color.y + (lum * 0.98f - color.y) * t) * dim;
        color.z = (color.z + (lum * 1.08f - color.z) * t) * dim;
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
            // M7 Smooth Biome Atmosphere & Tint Map update (zero per-frame work when stationary)
            boolean biomeEnabled = RenderingConfig.m7BiomeAtmosphereEnabled && !isUnderwater
                && worldSession.getChunkManager().getGenerator() != null;
            if (biomeEnabled) {
                com.mcjournal.TerrainGenerator gen = worldSession.getChunkManager().getGenerator();
                biomeTintMap.update(gen, eyePos.x, eyePos.z);
                BiomeVisualPalette.sampleBlended(gen, eyeBlockX, eyeBlockZ, camBiomeTints);
                float sunY = timeSystem.getSunDir().y;
                float tDay = Math.clamp((sunY + 0.15f) / 0.40f, 0.0f, 1.0f);
                float dayAtmoWeight = tDay * tDay * (3.0f - 2.0f * tDay);
                float atmoStrength = RenderingConfig.m7BiomeAtmosphereStrength * (0.40f + 0.60f * dayAtmoWeight);
                biomeZenith.set(timeSystem.getZenithColor());
                biomeMidSky.set(timeSystem.getMidSkyColor());
                biomeHorizon.set(timeSystem.getHorizonColor());
                biomeHorizonWarm.set(timeSystem.getHorizonWarmColor());
                biomeAntiSolar.set(timeSystem.getAntiSolarColor());
                camBiomeTints.applyToSky(biomeZenith, atmoStrength);
                camBiomeTints.applyToSky(biomeMidSky, atmoStrength * 0.90f);
                camBiomeTints.applyToFog(biomeHorizon, atmoStrength);
                camBiomeTints.applyToWarm(biomeHorizonWarm, atmoStrength * 0.85f);
                camBiomeTints.applyToSky(biomeAntiSolar, atmoStrength * 0.70f);
                biomeFog.set(biomeHorizon); // Exact horizon/fog parity
            } else {
                biomeZenith.set(timeSystem.getZenithColor());
                biomeMidSky.set(timeSystem.getMidSkyColor());
                biomeHorizon.set(timeSystem.getHorizonColor());
                biomeHorizonWarm.set(timeSystem.getHorizonWarmColor());
                biomeAntiSolar.set(timeSystem.getAntiSolarColor());
                biomeFog.set(isUnderwater ? timeSystem.getUnderwaterFogColor() : timeSystem.getHorizonColor());
            }
            // E5.2b Single per-frame environment sample & AtmosphereState update (zero per-frame allocations)
            EnvironmentSampler envSampler = worldSession.getEnvironmentSampler();
            MutableEnvironment sampledEnv = null;
            if (RenderingConfig.e5WeatherAtmosphereEnabled && !isUnderwater && envSampler != null) {
                envSampler.sample(timeSystem.getWorldTimeTicks(), eyePos.x, eyePos.y, eyePos.z,
                        worldSession.getChunkManager(), weatherEvalContext, scratchEnv);
                sampledEnv = scratchEnv;
            }
            boolean snapWeather = (weatherEvalContext != WeatherEvalContext.NATURAL);
            atmosphereState.update(deltaTime, worldSession.getCurrentSeed(), timeSystem.getWorldTimeTicks(),
                    RenderingConfig.fixedAnimationTime, sampledEnv,
                    RenderingConfig.e5WeatherAtmosphereEnabled, isUnderwater, snapWeather,
                    RenderingConfig.m5WindStrength);
            float weatherOvercast = atmosphereState.getOvercast();
            if (!isUnderwater && weatherOvercast > 0.0001f) {
                applyOvercastSkyTint(biomeZenith, weatherOvercast);
                applyOvercastSkyTint(biomeMidSky, weatherOvercast);
                applyOvercastSkyTint(biomeHorizon, weatherOvercast);
                applyOvercastSkyTint(biomeHorizonWarm, weatherOvercast * 0.90f);
                applyOvercastSkyTint(biomeAntiSolar, weatherOvercast);
                biomeFog.set(biomeHorizon); // Exact sky-horizon / fog parity under overcast
            }
            Vector3f curFogColor = biomeFog;
            float effectiveWindStrength = atmosphereState.getEffectiveWindStrength();
            lastShadowWind = effectiveWindStrength;
            lastMainWind = effectiveWindStrength;
            cloudOffsetVec.set(atmosphereState.getCloudOffsetX(), atmosphereState.getCloudOffsetZ());

            // 0. Render Directional Sun Shadow Map (skipped automatically at night or underwater; never skipped on weather)
            boolean shadowsActive = shadowMapRenderer.renderShadowPass(
                    chunkRenderer, atlas, camera, timeSystem.getSunDir(), curTime, isUnderwater,
                    window.getFramebufferWidth(), window.getFramebufferHeight(),
                    effectiveWindStrength, atmosphereState.getShadowWeatherScale()
            );

            // 1. Render Sky Gradient, Sun, Moon, Stars & Optional M2.2/E5.2b Clouds (shares exposure + tone mapping with chunk fog)
            if (isUnderwater) {
                skyRenderer.render(camera, timeSystem.getSunDir(),
                        timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(),
                        timeSystem.getUnderwaterFogColor(), timeSystem.getUnderwaterFogColor(), timeSystem.getSunColor(),
                        timeOfDayFraction, RenderingConfig.exposure, curTime, false, false, false);
            } else {
                skyRenderer.render(camera, timeSystem.getSunDir(),
                        biomeZenith, biomeMidSky, biomeHorizon,
                        biomeHorizonWarm, biomeAntiSolar, timeSystem.getSunColor(),
                        timeOfDayFraction, RenderingConfig.exposure, curTime,
                        RenderingConfig.m2StylizedSkyEnabled, RenderingConfig.m2CloudsEnabled,
                        RenderingConfig.m2AtmosphericFogEnabled,
                        atmosphereState.getCloudCover(), weatherOvercast,
                        cloudOffsetVec.x, cloudOffsetVec.y,
                        atmosphereState.getLightningFlash());
            }

            // 2. Render 3D Voxel World With Unified Lighting & Fresnel Water
            // Pass skyVisCurve=0.0f so chunk lightning fill is applied per-vertex inside chunk_fragment.glsl (cave-safe).
            atmosphereState.applyLighting(
                    timeSystem.getDirectLightColor(), timeSystem.getSkyAmbientColor(), timeSystem.getGroundAmbientColor(),
                    0.0f, chunkDirectLight, chunkSkyAmbient, chunkGroundAmbient
            );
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
            chunkShader.setUniform("uDirectLightColor", chunkDirectLight);
            chunkShader.setUniform("uSkyAmbientColor", chunkSkyAmbient);
            chunkShader.setUniform("uGroundAmbientColor", chunkGroundAmbient);
            chunkShader.setUniform("uFogColor", curFogColor);
            chunkShader.setUniform("uFogStart", curFogStart);
            chunkShader.setUniform("uFogEnd", curFogEnd);
            chunkShader.setUniform("uRawSunDir", sunDir);
            chunkShader.setUniform("uHorizonWarmColor", biomeHorizonWarm);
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
            chunkShader.setUniform("uZenithColor", biomeZenith);
            chunkShader.setUniform("uMidSkyColor", biomeMidSky);
            chunkShader.setUniform("uHorizonColor", biomeHorizon);
            chunkShader.setUniform("uWaterEdgeColor", RenderingConfig.M4_WATER_EDGE_COLOR);
            chunkShader.setUniform("uWaterFoamColor", RenderingConfig.M4_WATER_FOAM_COLOR);
            chunkShader.setUniform("uM4WaterFresnelF0", RenderingConfig.M4_WATER_FRESNEL_F0);
            chunkShader.setUniform("uM4WaterAbsorptionMu", RenderingConfig.M4_WATER_ABSORPTION_MU);
            chunkShader.setUniform("uM4WaterShallowColor", RenderingConfig.M4_WATER_SHALLOW_COLOR);
            chunkShader.setUniform("uM4WaterMidColor", RenderingConfig.M4_WATER_MID_COLOR);
            chunkShader.setUniform("uM4WaterDeepColor", RenderingConfig.M4_WATER_DEEP_COLOR);
            chunkShader.setUniform("uM5FoliageEnabled", RenderingConfig.m5FoliageEnabled ? 1 : 0);
            chunkShader.setUniform("uWindStrength", effectiveWindStrength);

            // E5.2b Dynamic Atmosphere uniforms (exact 7-uniform contract)
            chunkShader.setUniform("uCloudCover", atmosphereState.getCloudCover());
            chunkShader.setUniform("uOvercast", weatherOvercast);
            chunkShader.setUniform("uCloudOffset", cloudOffsetVec);
            chunkShader.setUniform("uLightningFlash", atmosphereState.getLightningFlash());
            chunkShader.setUniform("uMistStrength", atmosphereState.getMistStrength());
            chunkShader.setUniform("uMountainHaze", atmosphereState.getMountainHaze());
            chunkShader.setUniform("uWeatherFogScale", atmosphereState.getWeatherFogScale());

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

            // M7 Biome Tint Map (bound on texture unit 2) & Sky-Visibility Lighting uniforms
            biomeTintMap.bind(2);
            chunkShader.setUniform("uBiomeTintMap", 2);
            biomeMapOriginVec.set(biomeTintMap.getWorldOriginX(), biomeTintMap.getWorldOriginZ());
            chunkShader.setUniform("uBiomeMapOrigin", biomeMapOriginVec);
            chunkShader.setUniform("uBiomeMapInvSpan", biomeTintMap.getInvWorldSpan());
            chunkShader.setUniform("uM7BiomeEnabled", biomeEnabled ? 1 : 0);
            chunkShader.setUniform("uM7SkyEnabled", RenderingConfig.m7SkyVisibilityEnabled ? 1 : 0);
            chunkShader.setUniform("uCaveSkyFloor", RenderingConfig.m7CaveSkyAmbientFloor);
            chunkShader.setUniform("uCaveGroundFloor", RenderingConfig.m7CaveGroundAmbientFloor);
            chunkShader.setUniform("uSkyVisCurve", RenderingConfig.m7SkyVisCurvePower);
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

            chunkShader.unbind();
            biomeTintMap.unbind(2);
            shadowMapRenderer.unbindDepthTexture(1);
            atlas.bind(0);
            atlas.unbind();

            // 3.5 Render Articulated Biome Fauna & Ground Contact Shadows (before water so swimmers receive Beer-Lambert optics)
            if (RenderingConfig.faunaEnabled && faunaRenderer == null && !faunaInitFailed) {
                tryInitFaunaRenderer();
            }
            if (faunaRenderer != null && RenderingConfig.faunaEnabled && worldSession.getFaunaSystem() != null) {
                double todTicks = (worldSession.getWorldClock() != null)
                        ? worldSession.getWorldClock().getTimeOfDayTicks()
                        : (timeSystem.getWorldTimeTicks() % 24000.0);
                float stormInt = (sampledEnv != null) ? (float) sampledEnv.stormIntensity : 0.0f;
                faunaRenderer.render(
                        worldSession.getFaunaSystem(),
                        camera,
                        frustumCuller,
                        partialTick,
                        todTicks,
                        stormInt,
                        effectiveSunDir,
                        chunkDirectLight,
                        chunkSkyAmbient,
                        chunkGroundAmbient,
                        atmosphereState.getLightningFlash(),
                        curFogColor,
                        curFogStart,
                        curFogEnd,
                        atmosphereState.getWeatherFogScale(),
                        RenderingConfig.m2AtmosphericFogEnabled && !isUnderwater,
                        fogOff,
                        RenderingConfig.exposure,
                        shadowMapRenderer
                );
            }

            // 4. Render Water Geometry
            chunkShader.bind();
            atlas.bind(0);
            shadowMapRenderer.bindDepthTexture(1);
            biomeTintMap.bind(2);
            chunkShader.setUniform("uIsCutout", 0);
            chunkShader.setUniform("uIsFoliage", 0);
            chunkShader.setUniform("uIsWater", 1);
            chunkRenderer.renderWater(isUnderwater);

            chunkShader.unbind();
            biomeTintMap.unbind(2);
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

            // 4. Render Disintegration & M8 Ambient Environmental Particles
            worldSession.getParticleManager().setSunElevation(timeSystem.getSunDir().y);
            worldSession.getParticleManager().render(camera, curTime, curFogColor, curFogStart, curFogEnd, RenderingConfig.exposure);

            // 4.2 Update & Render E5.3 Precipitation (after M8 particles, before first-person hand depth clear)
            com.mcjournal.ChunkManager precipCm = worldSession.getChunkManager();
            if (precipCm != lastPrecipCm) {
                precipitationSystem.reset();
                lastPrecipCm = precipCm;
            }
            WeatherConfig weatherConfig = (worldSession.getWeatherModel() != null)
                    ? worldSession.getWeatherModel().getConfig()
                    : WeatherConfig.DEFAULT;
            boolean precipEnabled = RenderingConfig.e5PrecipitationEnabled && RenderingConfig.e5WeatherAtmosphereEnabled;
            double precipDt = screenManager.hasScreen() ? 0.0 : deltaTime;
            precipitationSystem.update(
                    precipDt,
                    worldSession.getCurrentSeed(),
                    RenderingConfig.fixedAnimationTime,
                    eyePos.x, eyePos.y, eyePos.z,
                    precipCm,
                    sampledEnv,
                    weatherConfig,
                    effectiveWindStrength,
                    precipEnabled,
                    isUnderwater,
                    snapWeather
            );
            if (precipitationRenderer != null) {
                // Uses chunkDirectLight / chunkSkyAmbient / chunkGroundAmbient (computed with skyVisCurve=0.0f)
                // so lightning flash is applied exactly once inside precipitation_fragment.glsl.
                precipitationRenderer.render(
                        precipitationSystem,
                        camera,
                        curTime,
                        chunkDirectLight,
                        chunkSkyAmbient,
                        chunkGroundAmbient,
                        atmosphereState.getLightningFlash(),
                        curFogColor,
                        curFogStart,
                        curFogEnd,
                        atmosphereState.getWeatherFogScale(),
                        RenderingConfig.m2AtmosphericFogEnabled && !isUnderwater,
                        fogOff,
                        RenderingConfig.exposure,
                        isUnderwater
                );
            }

            // 4.5 Render First-Person Hand & Viewmodel (attenuated by M7 camera sky visibility in caves)
            if (!screenManager.hasScreen()) {
                float handSkyVis = 1.0f;
                if (RenderingConfig.m7SkyVisibilityEnabled) {
                    com.mcjournal.ChunkManager cm = worldSession.getChunkManager();
                    if (cm != lastEyeSkyCm || eyeBlockX != lastEyeSkyX || eyeBlockY != lastEyeSkyY || eyeBlockZ != lastEyeSkyZ) {
                        currentEyeSkyVis = com.mcjournal.SkyVisibilityCalculator.samplePointSkyVisibility(cm, eyeBlockX, eyeBlockY, eyeBlockZ);
                        lastEyeSkyCm = cm;
                        lastEyeSkyX = eyeBlockX;
                        lastEyeSkyY = eyeBlockY;
                        lastEyeSkyZ = eyeBlockZ;
                    }
                    handSkyVis = currentEyeSkyVis;
                }
                float handCurve = (float) Math.pow(handSkyVis, RenderingConfig.m7SkyVisCurvePower);
                float handSkyScale = RenderingConfig.m7CaveSkyAmbientFloor + (1.0f - RenderingConfig.m7CaveSkyAmbientFloor) * handCurve;
                float handGroundScale = RenderingConfig.m7CaveGroundAmbientFloor + (1.0f - RenderingConfig.m7CaveGroundAmbientFloor) * handCurve;
                float td = Math.clamp(handSkyVis / 0.28f, 0.0f, 1.0f);
                float handDirectMask = td * td * (3.0f - 2.0f * td);
                atmosphereState.applyLighting(
                        timeSystem.getDirectLightColor(), timeSystem.getSkyAmbientColor(), timeSystem.getGroundAmbientColor(),
                        handCurve, handDirectLight, handSkyAmbient, handGroundAmbient
                );
                handDirectLight.mul(handDirectMask);
                handSkyAmbient.mul(handSkyScale);
                handGroundAmbient.mul(handGroundScale);

                handRenderer.update((float) deltaTime, player);
                handRenderer.render(camera, player, atlas, timeSystem.getSunDir(),
                        handDirectLight, handSkyAmbient,
                        handGroundAmbient, window.getAspectRatio(), RenderingConfig.exposure);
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
            if (lastPrecipCm != null) {
                precipitationSystem.reset();
                lastPrecipCm = null;
            }
            // Authentic Minecraft dirt background (Title / Menus), scaled to logical GUI resolution
            if (atlas != null) {
                GuiScaleManager scaleManager = screenManager.getScaleManager();
                scaleManager.update(window.getFramebufferWidth(), window.getFramebufferHeight(),
                        window.getWindowWidth(), window.getWindowHeight());
                guiRenderer.begin(scaleManager.getGuiWidth(), scaleManager.getGuiHeight(),
                        0, 0, window.getFramebufferWidth(), window.getFramebufferHeight(),
                        window.getFramebufferHeight());
                try {
                    guiRenderer.drawDirtBackground(atlas.getTextureId(), scaleManager.getGuiWidth(), scaleManager.getGuiHeight(), 32);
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
        if (faunaRenderer != null) {
            faunaRenderer.cleanup();
            faunaRenderer = null;
        }
        if (precipitationRenderer != null) {
            precipitationRenderer.cleanup();
            precipitationRenderer = null;
        }
        precipitationSystem.reset();
        lastPrecipCm = null;
        if (biomeTintMap != null) { biomeTintMap.cleanup(); biomeTintMap = null; }
        if (shadowMapRenderer != null) { shadowMapRenderer.cleanup(); shadowMapRenderer = null; }
        if (chunkShader != null) { chunkShader.cleanup(); chunkShader = null; }
        if (skyRenderer != null) { skyRenderer.cleanup(); skyRenderer = null; }
        if (atlas != null) { atlas.cleanup(); atlas = null; }
        if (chunkRenderer != null) { chunkRenderer.cleanup(); chunkRenderer = null; }
        if (guiRenderer != null) { guiRenderer.cleanup(); guiRenderer = null; }
        if (fontRenderer != null) { fontRenderer.cleanup(); fontRenderer = null; }
        if (blockSelectionRenderer != null) { blockSelectionRenderer.cleanup(); blockSelectionRenderer = null; }
        if (handRenderer != null) { handRenderer.cleanup(); handRenderer = null; }
        if (hudRenderer != null) { hudRenderer.cleanup(); hudRenderer = null; }
    }
}
