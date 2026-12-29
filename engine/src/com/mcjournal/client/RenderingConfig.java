package com.mcjournal.client;

import org.joml.Vector3f;

/**
 * Centralized rendering configuration for the Minecraft Journal native OpenGL engine.
 * Eliminates scattered magic numbers and provides clean physical & artistic calibration parameters.
 */
public class RenderingConfig {

    // ==========================================
    // 1. COLOR MANAGEMENT & TONE MAPPING
    // ==========================================
    public static final float GAMMA = 2.2f;
    public static final float INV_GAMMA = 1.0f / GAMMA;
    public static final float TONE_MAP_WHITE_POINT = 1.8f;
    public static float exposure = 1.0f;

    /**
     * Optional animation time override for deterministic visual capture harnesses.
     * Negative values (default) use real-time GLFW elapsed time during normal gameplay.
     */
    public static float fixedAnimationTime = -1.0f;

    // ==========================================
    // 1b. PHASE 2.5 M2 INDEPENDENT FEATURE TOGGLES
    // ==========================================
    /** Enables M2.1 stylized sky dome (multi-stop gradient, sunset transitions, natural night sky). False preserves M1 sky verbatim. */
    public static boolean m2StylizedSkyEnabled = true;
    /** Enables M2.2 drifting analytical procedural clouds on a curved sky layer. */
    public static boolean m2CloudsEnabled = true;
    /** Enables M2.3 atmospheric distance fog (aerial perspective, sun in-scattering, valley mist). */
    public static boolean m2AtmosphericFogEnabled = true;
    /** Enables M3 subtle world-space low-frequency tonal & strata variation on solid/cutout terrain. */
    public static boolean m3SurfaceVariationEnabled = true;
    /** Enables M4 stylized water overhaul (rotated anti-aliased waves, shoreline foam, 4-stop depth, analytical sky/cloud reflection). */
    public static boolean m4StylizedWaterEnabled = true;
    /** Enables M5 foliage wind sway, species translucency, and canopy/root AO. */
    public static boolean m5FoliageEnabled = true;
    /** Global multiplier for foliage wind amplitude (1.0 = default gentle breeze, 0.0 = static). */
    public static float m5WindStrength = 1.0f;

    // ==========================================
    // 1c. PHASE 2.5 M6 DIRECTIONAL SHADOW MAPPING
    // ==========================================
    /** Enables real-time directional sun shadow mapping (OpenGL 3.3 Core depth FBO). */
    public static boolean m6ShadowsEnabled = true;
    /** Square shadow map depth texture resolution (e.g., 1024, 2048, 4096). */
    public static int m6ShadowResolution = 2048;
    /** Orthographic shadow frustum half-extent in blocks (72 = 144x144 block coverage). */
    public static float m6ShadowDistance = 72.0f;
    /** Direct-sunlight attenuation strength inside cast shadows (ambient sky light remains intact). */
    public static float m6ShadowStrength = 0.85f;
    /** PCF filtering mode: 0 = 1-tap hardware bilinear, 1 = 3x3 PCF, 2 = 5x5 PCF. */
    public static int m6ShadowPcfMode = 1;
    /** Minimum constant depth bias (prevents acne without peter-panning). */
    public static float m6ShadowBiasMin = 0.00035f;
    /** Slope-scaled depth bias multiplied by (1 - dot(N, L)). */
    public static float m6ShadowBiasSlope = 0.0014f;
    /** Receiver normal offset in blocks to prevent self-shadow acne tightly at voxel corners. */
    public static float m6ShadowNormalOffset = 0.042f;
    /** Shadow pass polygon offset factor/units for watertight voxel faces. */
    public static float m6ShadowPolyOffsetFactor = 1.6f;
    public static float m6ShadowPolyOffsetUnits = 2.0f;

    // ==========================================
    // 1d. PHASE 2.5 M7 BIOME ATMOSPHERE & SKY-VISIBILITY LIGHTING
    // ==========================================
    /** Enables M7 biome-dependent grass, foliage, water, and atmospheric fog/sky tinting. False restores M6 palette. */
    public static boolean m7BiomeAtmosphereEnabled = true;
    /** Enables M7 snapshot-derived sky-visibility darkening in caves, overhangs, and dense canopies. False restores M6 ambient. */
    public static boolean m7SkyVisibilityEnabled = true;
    /** Minimum sky ambient fraction preserved in deeply enclosed caves (skyVis = 0). */
    public static float m7CaveSkyAmbientFloor = 0.08f;
    /** Minimum ground bounce ambient fraction preserved in deeply enclosed caves (readable silhouette, never pure black). */
    public static float m7CaveGroundAmbientFloor = 0.19f;
    /** Response exponent shaping sky-visibility falloff from exposed sky to deep caves. */
    public static float m7SkyVisCurvePower = 1.15f;
    /** Strength multiplier for biome-dependent atmospheric fog and sky color modulation. */
    public static float m7BiomeAtmosphereStrength = 0.72f;

    // ==========================================
    // 1e. PHASE 2.5 M8 ENVIRONMENTAL PARTICLES & AMBIENT EFFECTS
    // ==========================================
    /** Master toggle for M8 subtle biome/sky/time-aware ambient particles. False restores M7 exactly. */
    public static boolean m8AmbientParticlesEnabled = true;
    /** Ambient particle density: 0 = Off, 1 = Low (64 cap), 2 = Medium/Default (144 cap), 3 = High (256 cap). */
    public static int m8ParticleDensity = 2;
    /** Maximum spawn radius around the camera in blocks. */
    public static float m8ParticleRadius = 18.0f;

    // ==========================================
    // 1f. E5.2 WEATHER & ATMOSPHERE VALIDATION SWITCH
    // ==========================================
    /**
     * Temporary validation switch for comparing E5.2 dynamic atmosphere against the V5 baseline.
     * Not intended as a permanent parallel rendering architecture.
     */
    public static boolean e5WeatherAtmosphereEnabled = true;

    // ==========================================
    // 1g. E5.3 PRECIPITATION PARTICLES (TUNABLE BENCHMARK TARGETS)
    // ==========================================
    /** Master validation toggle for E5.3 precipitation particles (false preserves exact E5.2 parity). */
    public static boolean e5PrecipitationEnabled = true;
    /** Initial rain/storm benchmark cap (to be tuned visually at 800/1200/1600/2400 in E5.3b). */
    public static int e5RainMaxParticles = 1600;
    /** Initial sleet benchmark cap. */
    public static int e5SleetMaxParticles = 1000;
    /** Initial snow benchmark cap. */
    public static int e5SnowMaxParticles = 750;

    // ==========================================
    // 1h. BIOME FAUNA SYSTEM
    // ==========================================
    /** Master toggle for biome fauna simulation & rendering. */
    public static boolean faunaEnabled = true;
    /** Maximum active fauna entities around the player. */
    public static int faunaMaxEntities = 140;
    /** Minimum distance from player for new fauna spawns (blocks). */
    public static float faunaMinSpawnRadius = 14.0f;
    /** Maximum distance from player for new fauna spawns (blocks). */
    public static float faunaMaxSpawnRadius = 88.0f;
    /** Distance beyond which fauna smoothly fade out and despawn (blocks). */
    public static float faunaDespawnRadius = 116.0f;
    /** Toggle soft elliptical ground contact shadows under fauna. */
    public static boolean faunaContactShadowsEnabled = true;

    // ==========================================
    // 2. DAYLIGHT BASELINE ILLUMINATION (M1 BASELINE — UNTOUCHED)
    // ==========================================
    public static final Vector3f DAY_SUN_COLOR = new Vector3f(1.08f, 1.00f, 0.90f);
    public static final float DAY_SUN_INTENSITY = 0.58f;

    public static final Vector3f DAY_SKY_AMBIENT_COLOR = new Vector3f(0.55f, 0.65f, 0.80f);
    public static final float DAY_SKY_AMBIENT_STRENGTH = 0.46f;

    public static final Vector3f DAY_GROUND_AMBIENT_COLOR = new Vector3f(0.38f, 0.36f, 0.32f);
    public static final float DAY_GROUND_AMBIENT_STRENGTH = 0.42f;

    public static final Vector3f DAY_ZENITH_COLOR = new Vector3f(0.24f, 0.62f, 1.45f);
    public static final Vector3f DAY_HORIZON_COLOR = new Vector3f(0.90f, 1.12f, 1.42f);

    // ==========================================
    // 3. SUNSET / SUNRISE (M1 BASELINE — UNTOUCHED)
    // ==========================================
    public static final Vector3f SUNSET_SUN_COLOR = new Vector3f(1.15f, 0.62f, 0.26f);
    public static final float SUNSET_SUN_INTENSITY = 0.48f;

    public static final Vector3f SUNSET_SKY_AMBIENT_COLOR = new Vector3f(0.46f, 0.38f, 0.52f);
    public static final float SUNSET_SKY_AMBIENT_STRENGTH = 0.40f;

    public static final Vector3f SUNSET_GROUND_AMBIENT_COLOR = new Vector3f(0.32f, 0.26f, 0.22f);
    public static final float SUNSET_GROUND_AMBIENT_STRENGTH = 0.35f;

    public static final Vector3f SUNSET_ZENITH_COLOR = new Vector3f(0.18f, 0.22f, 0.52f);
    public static final Vector3f SUNSET_HORIZON_COLOR = new Vector3f(0.92f, 0.56f, 0.34f);

    // ==========================================
    // 4. NIGHT (M1 BASELINE — UNTOUCHED)
    // ==========================================
    public static final Vector3f NIGHT_MOON_COLOR = new Vector3f(0.55f, 0.70f, 0.95f);
    public static final float NIGHT_MOON_INTENSITY = 0.28f;

    public static final Vector3f NIGHT_SKY_AMBIENT_COLOR = new Vector3f(0.14f, 0.18f, 0.32f);
    public static final float NIGHT_SKY_AMBIENT_STRENGTH = 0.35f;

    public static final Vector3f NIGHT_GROUND_AMBIENT_COLOR = new Vector3f(0.08f, 0.10f, 0.18f);
    public static final float NIGHT_GROUND_AMBIENT_STRENGTH = 0.30f;

    public static final Vector3f NIGHT_ZENITH_COLOR = new Vector3f(0.04f, 0.06f, 0.14f);
    public static final Vector3f NIGHT_HORIZON_COLOR = new Vector3f(0.10f, 0.14f, 0.24f);

    // ==========================================
    // 4b. M2 STYLIZED SKY DOME PALETTE (LINEAR HDR, CALIBRATED FOR REINHARD W=1.8)
    // ==========================================
    // Day: vibrant cobalt zenith (#357DD6) -> airy azure mid (#63A5E4) -> crisp cyan-blue horizon (#A3CBEE)
    public static final Vector3f M2_DAY_ZENITH_COLOR = new Vector3f(0.032f, 0.240f, 1.050f);
    public static final Vector3f M2_DAY_MID_COLOR = new Vector3f(0.135f, 0.500f, 1.280f);
    public static final Vector3f M2_DAY_HORIZON_COLOR = new Vector3f(0.480f, 0.900f, 1.460f);
    public static final Vector3f M2_DAY_HORIZON_WARM_COLOR = new Vector3f(0.950f, 0.910f, 0.840f);
    public static final Vector3f M2_DAY_ANTI_SOLAR_COLOR = new Vector3f(0.360f, 0.680f, 1.260f);

    // Sunset / Dawn: deep twilight indigo (#2B4380) -> dusky rose-violet (#976488) -> glowing apricot-coral (#E9935A)
    public static final Vector3f M2_SUNSET_ZENITH_COLOR = new Vector3f(0.018f, 0.048f, 0.220f);
    public static final Vector3f M2_SUNSET_MID_COLOR = new Vector3f(0.340f, 0.120f, 0.260f);
    public static final Vector3f M2_SUNSET_HORIZON_COLOR = new Vector3f(1.180f, 0.320f, 0.095f);
    public static final Vector3f M2_SUNSET_HORIZON_WARM_COLOR = new Vector3f(1.450f, 0.560f, 0.080f);
    public static final Vector3f M2_SUNSET_ANTI_SOLAR_COLOR = new Vector3f(0.240f, 0.155f, 0.360f);

    // Night: velvet midnight navy (#0F152A) -> deep indigo mid (#1A233C) -> misty sapphire horizon (#28344E)
    public static final Vector3f M2_NIGHT_ZENITH_COLOR = new Vector3f(0.0014f, 0.0030f, 0.0145f);
    public static final Vector3f M2_NIGHT_MID_COLOR = new Vector3f(0.0048f, 0.0095f, 0.0320f);
    public static final Vector3f M2_NIGHT_HORIZON_COLOR = new Vector3f(0.0125f, 0.0230f, 0.0580f);
    public static final Vector3f M2_NIGHT_HORIZON_WARM_COLOR = new Vector3f(0.0380f, 0.0600f, 0.1250f);
    public static final Vector3f M2_NIGHT_ANTI_SOLAR_COLOR = new Vector3f(0.0080f, 0.0140f, 0.0420f);

    // ==========================================
    // 5. ATMOSPHERIC & UNDERWATER FOG
    // ==========================================
    public static final float FOG_START = 75.0f;
    public static final float FOG_END = 240.0f;

    public static final float UNDERWATER_FOG_START = 1.0f;
    public static final float UNDERWATER_FOG_END = 28.0f;
    public static final Vector3f UNDERWATER_DAY_FOG_COLOR = new Vector3f(0.015f, 0.160f, 0.420f);   // Linear rich aquatic blue
    public static final Vector3f UNDERWATER_SUNSET_FOG_COLOR = new Vector3f(0.008f, 0.090f, 0.280f);
    public static final Vector3f UNDERWATER_NIGHT_FOG_COLOR = new Vector3f(0.001f, 0.025f, 0.100f);  // Dark abyss blue

    // ==========================================
    // 6. STYLIZED WATER OPTICS & ABSORPTION
    // ==========================================
    public static final Vector3f WATER_SHALLOW_COLOR = new Vector3f(0.012f, 0.140f, 0.420f); // Pure crystal cyan-azure
    public static final Vector3f WATER_MID_COLOR = new Vector3f(0.005f, 0.065f, 0.380f);     // Vibrant natural cobalt
    public static final Vector3f WATER_DEEP_COLOR = new Vector3f(0.001f, 0.022f, 0.260f);    // Saturated rich sapphire
    public static final float WATER_FRESNEL_F0 = 0.02f;                                       // Dielectric water IOR ~ 1.333
    public static final float WATER_SPECULAR_POWER = 36.0f;                                   // Soft broad glisten
    public static final float WATER_SPECULAR_STRENGTH = 0.32f;
    public static final float WATER_ABSORPTION_MU = 0.42f;                                    // Beer-Lambert transmission rate

    // M4 stylized water palette (linear HDR, tuned for M2 sky + Reinhard W=1.8)
    public static final Vector3f M4_WATER_EDGE_COLOR = new Vector3f(0.036f, 0.250f, 0.430f);    // Bright crystal turquoise-mint lip
    public static final Vector3f M4_WATER_SHALLOW_COLOR = new Vector3f(0.015f, 0.175f, 0.415f); // Clear turquoise-azure shallows
    public static final Vector3f M4_WATER_MID_COLOR = new Vector3f(0.006f, 0.075f, 0.345f);     // Natural coastal cobalt
    public static final Vector3f M4_WATER_DEEP_COLOR = new Vector3f(0.002f, 0.022f, 0.200f);    // Rich velvety deep sapphire
    public static final Vector3f M4_WATER_FOAM_COLOR = new Vector3f(0.860f, 0.920f, 0.950f);    // Soft stylized seafoam (lit by scene light)
    public static final float M4_WATER_FRESNEL_F0 = 0.03f;
    public static final float M4_WATER_ABSORPTION_MU = 0.36f;

    // ==========================================
    // 7. AMBIENT OCCLUSION & FOLIAGE
    // ==========================================
    // Calibrated in Phase 2.5 M1: 0.0 removes artificial double-clamp so GreedySliceMesher's
    // AO_CURVE [1.0, 0.78, 0.58, 0.42] provides crisp contact depth without crushing blacks.
    public static float aoMinClamp = 0.0f;
    public static final float AO_MIN_CLAMP = 0.0f;
    public static final float LEAF_ALPHA_CUTOFF = 0.50f;

    // ==========================================
    // 8. DEBUG VISUALIZATION MODES
    // ==========================================
    public static final int DEBUG_MODE_NORMAL = 0;
    public static final int DEBUG_MODE_ALBEDO = 1;
    public static final int DEBUG_MODE_NORMALS = 2;
    public static final int DEBUG_MODE_DIRECT_LIGHT = 3;
    public static final int DEBUG_MODE_AMBIENT_LIGHT = 4;
    public static final int DEBUG_MODE_AO = 5;
    public static final int DEBUG_MODE_TOTAL_LIGHT = 6;
    public static final int DEBUG_MODE_PRE_TONEMAP = 7;
    public static final int DEBUG_MODE_FOG = 8;

    // Water-Specific Debug Modes
    public static final int DEBUG_MODE_WATER_ALBEDO = 11;
    public static final int DEBUG_MODE_WATER_DEPTH = 12;
    public static final int DEBUG_MODE_WATER_TRANSMISSION = 13;

    public static int currentDebugMode = DEBUG_MODE_NORMAL;
}
