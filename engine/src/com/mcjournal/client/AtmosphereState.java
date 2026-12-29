package com.mcjournal.client;

import com.mcjournal.world.environment.MutableEnvironment;
import com.mcjournal.world.time.WorldClock;
import org.joml.Vector3f;

/**
 * Pure CPU-side atmospheric modulation state for E5.2 (zero OpenGL, zero per-frame allocations).
 *
 * <p>Converts an E5.1 {@link MutableEnvironment} sample into smooth, temporally damped
 * sky, cloud, lighting, shadow, fog, mist, haze, wind, and lightning parameters while
 * guaranteeing exact clear-weather, disabled-toggle, and underwater parity.</p>
 *
 * <p><strong>Cloud drift contract:</strong></p>
 * <ul>
 *   <li>Cloud drift direction is intentionally fixed to the existing M2.2 sky baseline
 *       ({@code BASE_CLOUD_DX = 0.014}, {@code BASE_CLOUD_DZ = 0.006} UV/s) because E5.1
 *       models wind speed/strength rather than a dynamic wind-direction field.</li>
 *   <li>In runtime mode ({@code fixedAnimationTime < 0}), {@code runtimeCloudOffset} integrates
 *       monotonically using {@code deltaTime * baseDrift * cloudSpeedScale} (never jumping
 *       or rewinding when weather speed changes).</li>
 *   <li>In deterministic capture mode ({@code fixedAnimationTime >= 0}), a separate
 *       {@code captureCloudOffset} is derived purely from
 *       {@code (worldSeed, worldTimeTicks, fixedAnimationTime, weatherEnabled)} without
 *       modifying or resetting {@code runtimeCloudOffset}. Repeated captures and captures
 *       after different runtime histories therefore remain bit-identical and frame-rate
 *       independent.</li>
 *   <li><strong>Runtime &rarr; capture:</strong> Switches the active emitted offset to the
 *       isolated {@code captureCloudOffset} while preserving {@code runtimeCloudOffset}
 *       untouched.</li>
 *   <li><strong>Capture &rarr; runtime:</strong> Resumes emitting and integrating
 *       {@code runtimeCloudOffset} from its exact pre-capture value (zero loss or drift).</li>
 *   <li><strong>Precision / wrapping (deferred to E5.2b):</strong> Both offsets are currently
 *       unbounded doubles narrowed to {@code float} for shader export. During E5.2b shader
 *       integration, the actual cloud noise/texture coordinate period in
 *       {@code sky_fragment.glsl} and {@code chunk_fragment.glsl} must be inspected before
 *       introducing any modulo wrap.</li>
 * </ul>
 */
public final class AtmosphereState {

    /** Baseline M2.2 sky_fragment.glsl cloud UV velocity (UV units/second). */
    public static final double BASE_CLOUD_DX = 0.014;
    public static final double BASE_CLOUD_DZ = 0.006;

    /** Fixed baseline cloud UV travel per full 24,000-tick day in deterministic capture mode. */
    public static final double DETERMINISTIC_CLOUD_TRAVEL_PER_DAY = 1.25;

    /** Distinct per-output exponential smoothing rates (1/seconds). */
    public static final double RATE_LIGHTING = 1.80;
    public static final double RATE_CLOUDS = 0.70;
    public static final double RATE_FOG_MIST = 0.45;
    public static final double RATE_WIND = 1.20;

    /** Hard cap on effective foliage/shadow wind multiplier for stability. */
    public static final float MAX_EFFECTIVE_WIND = 2.80f;

    /** Neutral baseline cloud coverage reproducing M2.2's smoothstep(0.45, 0.64) appearance. */
    public static final float NEUTRAL_CLOUD_COVER = 0.35f;

    // Smoothed outputs (read directly by E5.2b renderers)
    private float cloudCover = NEUTRAL_CLOUD_COVER;
    private float overcast = 0.0f;
    private float storm = 0.0f;
    private float cloudSpeedScale = 1.0f;
    private float directLightScale = 1.0f;
    private float skyAmbientR = 1.0f, skyAmbientG = 1.0f, skyAmbientB = 1.0f;
    private float groundAmbientScale = 1.0f;
    private float shadowWeatherScale = 1.0f;
    private float weatherFogScale = 1.0f;
    private float mistStrength = 0.0f;
    private float mountainHaze = 0.0f;
    private float effectiveWindStrength = 1.0f;
    private float lightningFlash = 0.0f; // Unsmoothed: preserves E5.1 temporal pulse verbatim

    // Separate monotonic runtime accumulator and deterministic capture-only offset.
    // Intentionally unbounded in E5.2a; wrapping period must be verified against cloud shaders in E5.2b.
    private double runtimeCloudOffsetX = 0.0;
    private double runtimeCloudOffsetZ = 0.0;
    private double captureCloudOffsetX = 0.0;
    private double captureCloudOffsetZ = 0.0;
    private boolean initialized = false;
    private boolean captureModeActive = false;

    public AtmosphereState() {
        setNeutral(1.0f);
    }

    /**
     * Resets all weather modulations to exact V5 neutral parity.
     */
    public void setNeutral(float baseWindSetting) {
        cloudCover = NEUTRAL_CLOUD_COVER;
        overcast = 0.0f;
        storm = 0.0f;
        cloudSpeedScale = 1.0f;
        directLightScale = 1.0f;
        skyAmbientR = skyAmbientG = skyAmbientB = 1.0f;
        groundAmbientScale = 1.0f;
        shadowWeatherScale = 1.0f;
        weatherFogScale = 1.0f;
        mistStrength = 0.0f;
        mountainHaze = 0.0f;
        effectiveWindStrength = Math.max(0.0f, baseWindSetting);
        lightningFlash = 0.0f;
        initialized = true;
    }

    /**
     * Advances atmospheric modulation state from the latest per-frame E5.1 sample.
     * Zero heap allocations.
     *
     * @param deltaTime           elapsed frame seconds (clamped >= 0)
     * @param worldSeed           current world seed (used in deterministic cloud offset)
     * @param worldTimeTicks      current {@code WorldClock.getTotalTicks()}
     * @param fixedAnimationTime  {@code RenderingConfig.fixedAnimationTime} ({@code < 0} = runtime mode)
     * @param env                 latest E5.1 sample (nullable when unavailable)
     * @param weatherEnabled      validation switch ({@code RenderingConfig.e5WeatherAtmosphereEnabled})
     * @param isUnderwater        true when camera eye is submerged
     * @param snapImmediate       true when an explicit weather override is active
     * @param baseWindSetting     {@code RenderingConfig.m5WindStrength}
     */
    public void update(double deltaTime,
                       long worldSeed,
                       double worldTimeTicks,
                       float fixedAnimationTime,
                       MutableEnvironment env,
                       boolean weatherEnabled,
                       boolean isUnderwater,
                       boolean snapImmediate,
                       float baseWindSetting) {
        double dt = (Double.isFinite(deltaTime) && deltaTime > 0.0) ? Math.min(deltaTime, 0.25) : 0.0;
        boolean deterministic = fixedAnimationTime >= 0.0f;

        // Disabled toggle or underwater: guaranteed exact V5 baseline parity
        if (!weatherEnabled || isUnderwater || env == null) {
            setNeutral(baseWindSetting);
            updateCloudOffset(dt, worldSeed, worldTimeTicks, fixedAnimationTime, deterministic, 1.0, !weatherEnabled);
            return;
        }

        // Compute pure instantaneous targets from E5.1 environment
        double tgtCloud = clamp01(env.cloudCover);
        double tgtOver = clamp01(env.overcast);
        double tgtStorm = clamp01(env.stormIntensity);
        double tgtSpeed = lerp(1.0, 2.2, 0.35 * tgtOver + 0.65 * tgtStorm);

        double tgtDirect = computeDirectLightScale(tgtOver, tgtStorm);
        double skyCool = tgtOver * 0.65;
        double skyDim = lerp(1.0, 0.72, tgtStorm);
        double tgtSkyR = lerp(1.0, 0.88, skyCool) * skyDim;
        double tgtSkyG = lerp(1.0, 0.94, skyCool) * skyDim;
        double tgtSkyB = lerp(1.0, 1.06, skyCool) * skyDim;
        double tgtGround = computeGroundAmbientScale(tgtOver, tgtStorm);
        double tgtShadow = computeShadowWeatherScale(tgtOver, tgtStorm);
        double tgtFogScale = computeWeatherFogScale(tgtOver, tgtStorm);
        double tgtMist = clamp01(env.mistFactor * 0.65);
        double tgtHaze = computeMountainHaze(tgtOver, tgtStorm);
        // Use outdoorWindStrength so standing under a porch never freezes trees visible outside
        double tgtWind = Math.clamp(baseWindSetting * Math.max(0.0, env.outdoorWindStrength), 0.0, MAX_EFFECTIVE_WIND);

        boolean instant = !initialized || snapImmediate || deterministic;
        if (instant) {
            cloudCover = (float) tgtCloud;
            overcast = (float) tgtOver;
            storm = (float) tgtStorm;
            cloudSpeedScale = (float) tgtSpeed;
            directLightScale = (float) tgtDirect;
            skyAmbientR = (float) tgtSkyR;
            skyAmbientG = (float) tgtSkyG;
            skyAmbientB = (float) tgtSkyB;
            groundAmbientScale = (float) tgtGround;
            shadowWeatherScale = (float) tgtShadow;
            weatherFogScale = (float) tgtFogScale;
            mistStrength = (float) tgtMist;
            mountainHaze = (float) tgtHaze;
            effectiveWindStrength = (float) tgtWind;
            initialized = true;
        } else {
            double aCloud = smoothAlpha(RATE_CLOUDS, dt);
            double aLight = smoothAlpha(RATE_LIGHTING, dt);
            double aFog = smoothAlpha(RATE_FOG_MIST, dt);
            double aWind = smoothAlpha(RATE_WIND, dt);

            cloudCover = (float) lerp(cloudCover, tgtCloud, aCloud);
            overcast = (float) lerp(overcast, tgtOver, aLight);
            storm = (float) lerp(storm, tgtStorm, aLight);
            cloudSpeedScale = (float) lerp(cloudSpeedScale, tgtSpeed, aCloud);

            directLightScale = (float) lerp(directLightScale, tgtDirect, aLight);
            skyAmbientR = (float) lerp(skyAmbientR, tgtSkyR, aLight);
            skyAmbientG = (float) lerp(skyAmbientG, tgtSkyG, aLight);
            skyAmbientB = (float) lerp(skyAmbientB, tgtSkyB, aLight);
            groundAmbientScale = (float) lerp(groundAmbientScale, tgtGround, aLight);
            shadowWeatherScale = (float) lerp(shadowWeatherScale, tgtShadow, aLight);

            weatherFogScale = (float) lerp(weatherFogScale, tgtFogScale, aFog);
            mistStrength = (float) lerp(mistStrength, tgtMist, aFog);
            mountainHaze = (float) lerp(mountainHaze, tgtHaze, aFog);

            effectiveWindStrength = (float) lerp(effectiveWindStrength, tgtWind, aWind);
        }

        // Lightning is intentionally UNSMOOTHED to preserve E5.1's exact flash pulse envelope
        lightningFlash = (float) clamp01(env.lightningFlash);

        updateCloudOffset(dt, worldSeed, worldTimeTicks, fixedAnimationTime, deterministic, cloudSpeedScale, false);
    }

    private void updateCloudOffset(double dt, long worldSeed, double worldTimeTicks,
                                   float fixedAnimationTime, boolean deterministic,
                                   double speedScale, boolean legacyBaselineFormula) {
        if (deterministic) {
            // Capture-only output: never reads, modifies, or resets runtimeCloudOffsetX/Z.
            if (legacyBaselineFormula) {
                // Exact M2.2 baseline parity when weather integration is disabled
                captureCloudOffsetX = fixedAnimationTime * BASE_CLOUD_DX;
                captureCloudOffsetZ = fixedAnimationTime * BASE_CLOUD_DZ;
            } else {
                // Deterministic function of worldSeed + worldTimeTicks + fixedAnimationTime (frame-rate independent)
                double seedFracX = (((worldSeed * 0x9E3779B97F4A7C15L) >>> 40) / (double) (1L << 24)) * 16.0;
                double seedFracZ = (((worldSeed * 0xBF58476D1CE4E5B9L) >>> 40) / (double) (1L << 24)) * 16.0;
                double safeTicks = (Double.isFinite(worldTimeTicks) && worldTimeTicks >= 0.0) ? worldTimeTicks : 0.0;
                double dayTravel = (safeTicks / WorldClock.TICKS_PER_DAY) * DETERMINISTIC_CLOUD_TRAVEL_PER_DAY;
                double dirNorm = Math.hypot(BASE_CLOUD_DX, BASE_CLOUD_DZ);
                double ux = BASE_CLOUD_DX / dirNorm;
                double uz = BASE_CLOUD_DZ / dirNorm;
                captureCloudOffsetX = seedFracX + dayTravel * ux + fixedAnimationTime * BASE_CLOUD_DX;
                captureCloudOffsetZ = seedFracZ + dayTravel * uz + fixedAnimationTime * BASE_CLOUD_DZ;
            }
            captureModeActive = true;
            return;
        }

        // Runtime mode: resume monotonically from the preserved runtime accumulator.
        captureModeActive = false;
        runtimeCloudOffsetX += dt * BASE_CLOUD_DX * speedScale;
        runtimeCloudOffsetZ += dt * BASE_CLOUD_DZ * speedScale;
    }

    /** Exact pure blend helpers (unit-tested for clear-weather parity). */
    public static double computeDirectLightScale(double overcast, double storm) {
        return lerp(1.0, 0.28, clamp01(overcast * 0.72 + storm * 0.28));
    }

    public static double computeGroundAmbientScale(double overcast, double storm) {
        return lerp(1.0, 0.68, clamp01(overcast * 0.50 + storm * 0.50));
    }

    public static double computeShadowWeatherScale(double overcast, double storm) {
        return lerp(1.0, 0.15, clamp01(overcast * 0.85 + storm * 0.15));
    }

    public static double computeWeatherFogScale(double overcast, double storm) {
        return lerp(1.0, 1.65, clamp01(overcast * 0.55 + storm * 0.45));
    }

    public static double computeMountainHaze(double overcast, double storm) {
        return lerp(0.08, 0.26, clamp01(overcast * 0.60 + storm * 0.40));
    }

    /**
     * Applies weather-modulated direct, sky-ambient, and ground-ambient colors into caller scratch vectors.
     * Guarantees exact identity when {@code overcast == 0, storm == 0, lightningFlash == 0}.
     */
    public void applyLighting(Vector3f baseDirect, Vector3f baseSkyAmb, Vector3f baseGroundAmb,
                              float skyVisCurve,
                              Vector3f outDirect, Vector3f outSkyAmb, Vector3f outGroundAmb) {
        outDirect.set(baseDirect).mul(directLightScale);
        outSkyAmb.set(baseSkyAmb.x * skyAmbientR, baseSkyAmb.y * skyAmbientG, baseSkyAmb.z * skyAmbientB);
        outGroundAmb.set(baseGroundAmb).mul(groundAmbientScale);
        if (lightningFlash > 0.0f) {
            float lScale = lightningFlash * Math.clamp(skyVisCurve, 0.0f, 1.0f);
            outSkyAmb.add(0.18f * lScale, 0.24f * lScale, 0.36f * lScale);
        }
    }

    private static double smoothAlpha(double ratePerSec, double dt) {
        return 1.0 - Math.exp(-ratePerSec * dt);
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v) || v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    // Read-only getters
    public float getCloudCover() { return cloudCover; }
    public float getOvercast() { return overcast; }
    public float getStorm() { return storm; }
    public float getCloudSpeedScale() { return cloudSpeedScale; }
    public float getDirectLightScale() { return directLightScale; }
    public float getSkyAmbientR() { return skyAmbientR; }
    public float getSkyAmbientG() { return skyAmbientG; }
    public float getSkyAmbientB() { return skyAmbientB; }
    public float getGroundAmbientScale() { return groundAmbientScale; }
    public float getShadowWeatherScale() { return shadowWeatherScale; }
    public float getWeatherFogScale() { return weatherFogScale; }
    public float getMistStrength() { return mistStrength; }
    public float getMountainHaze() { return mountainHaze; }
    public float getEffectiveWindStrength() { return effectiveWindStrength; }
    public float getLightningFlash() { return lightningFlash; }
    public boolean isCaptureModeActive() { return captureModeActive; }
    public float getCloudOffsetX() { return (float) getCloudOffsetXDouble(); }
    public float getCloudOffsetZ() { return (float) getCloudOffsetZDouble(); }
    public double getCloudOffsetXDouble() { return captureModeActive ? captureCloudOffsetX : runtimeCloudOffsetX; }
    public double getCloudOffsetZDouble() { return captureModeActive ? captureCloudOffsetZ : runtimeCloudOffsetZ; }
    public float getRuntimeCloudOffsetX() { return (float) runtimeCloudOffsetX; }
    public float getRuntimeCloudOffsetZ() { return (float) runtimeCloudOffsetZ; }
    public double getRuntimeCloudOffsetXDouble() { return runtimeCloudOffsetX; }
    public double getRuntimeCloudOffsetZDouble() { return runtimeCloudOffsetZ; }
    public float getCaptureCloudOffsetX() { return (float) captureCloudOffsetX; }
    public float getCaptureCloudOffsetZ() { return (float) captureCloudOffsetZ; }
    public double getCaptureCloudOffsetXDouble() { return captureCloudOffsetX; }
    public double getCaptureCloudOffsetZDouble() { return captureCloudOffsetZ; }
}
