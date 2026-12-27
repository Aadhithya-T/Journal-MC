package com.mcjournal.client;

import org.joml.Vector3f;

/**
 * AtmosphericTimeSystem manages the continuous 24,000 tick Minecraft Day/Night Cycle,
 * astronomical solar orbital kinematics aligned with {@link com.mcjournal.world.time.WorldClock},
 * and dynamic atmospheric lighting interpolation.
 *
 * Tick semantics (matching WorldClock):
 * - 0      (dayFraction 0.00) = 06:00 Dawn / Sunrise
 * - 6,000  (dayFraction 0.25) = 12:00 Midday / High Noon
 * - 12,000 (dayFraction 0.50) = 18:00 Dusk / Sunset
 * - 18,000 (dayFraction 0.75) = 00:00 Midnight
 */
public class AtmosphericTimeSystem {
    private final com.mcjournal.world.time.WorldClock clock = new com.mcjournal.world.time.WorldClock(6000.0);
    private double worldTimeTicks = 6000.0; // Day 1 High Noon baseline

    private final Vector3f sunDir = new Vector3f();
    private final Vector3f directLightColor = new Vector3f();
    private final Vector3f skyAmbientColor = new Vector3f();
    private final Vector3f groundAmbientColor = new Vector3f();
    private final Vector3f zenithColor = new Vector3f();
    private final Vector3f midSkyColor = new Vector3f();
    private final Vector3f horizonColor = new Vector3f();
    private final Vector3f horizonWarmColor = new Vector3f();
    private final Vector3f antiSolarColor = new Vector3f();
    private final Vector3f sunColor = new Vector3f();
    private final Vector3f underwaterFogColor = new Vector3f();

    // Reusable scratch vectors (avoids per-frame allocations)
    private final Vector3f tmpDay = new Vector3f();
    private final Vector3f tmpSunset = new Vector3f();
    private final Vector3f tmpNight = new Vector3f();

    public AtmosphericTimeSystem() {
        update(0.0, true, true);
    }

    public void update(double deltaTime, boolean inWorld, boolean isPaused) {
        if (inWorld && !isPaused) {
            clock.advanceTime(deltaTime);
            worldTimeTicks = clock.getTotalTicks();
        }

        float dayFraction = (float) ((worldTimeTicks % 24000.0) / 24000.0);

        // Solar orbital angle aligned with WorldClock (0 = dawn 06:00, 6000 = noon 12:00, 12000 = dusk 18:00, 18000 = midnight 00:00)
        float sunAngle = dayFraction * 2.0f * (float) Math.PI;
        float sinElev = (float) Math.sin(sunAngle);
        float cosElev = (float) Math.cos(sunAngle);

        sunDir.set(cosElev * 0.75f, sinElev, 0.35f).normalize();
        float sunElevation = sunDir.y;

        // Smooth continuous interpolation between Day, Sunset, and Night states
        float dayWeight = smoothstep(0.05f, 0.35f, sunElevation);

        float twilightWeight = (1.0f - Math.abs(sunElevation - 0.05f) / 0.30f);
        twilightWeight = Math.clamp(twilightWeight, 0.0f, 1.0f);
        twilightWeight = smoothstep(0.0f, 1.0f, twilightWeight) * (1.0f - dayWeight);

        float nightWeight = Math.clamp(1.0f - dayWeight - twilightWeight, 0.0f, 1.0f);

        // 1. Direct Sun / Moon Illuminance
        tmpDay.set(RenderingConfig.DAY_SUN_COLOR).mul(RenderingConfig.DAY_SUN_INTENSITY);
        tmpSunset.set(RenderingConfig.SUNSET_SUN_COLOR).mul(RenderingConfig.SUNSET_SUN_INTENSITY);
        tmpNight.set(RenderingConfig.NIGHT_MOON_COLOR).mul(RenderingConfig.NIGHT_MOON_INTENSITY);

        directLightColor.set(
            tmpDay.x * dayWeight + tmpSunset.x * twilightWeight + tmpNight.x * nightWeight,
            tmpDay.y * dayWeight + tmpSunset.y * twilightWeight + tmpNight.y * nightWeight,
            tmpDay.z * dayWeight + tmpSunset.z * twilightWeight + tmpNight.z * nightWeight
        );

        // 2. Hemisphere Sky Ambient
        tmpDay.set(RenderingConfig.DAY_SKY_AMBIENT_COLOR).mul(RenderingConfig.DAY_SKY_AMBIENT_STRENGTH);
        tmpSunset.set(RenderingConfig.SUNSET_SKY_AMBIENT_COLOR).mul(RenderingConfig.SUNSET_SKY_AMBIENT_STRENGTH);
        tmpNight.set(RenderingConfig.NIGHT_SKY_AMBIENT_COLOR).mul(RenderingConfig.NIGHT_SKY_AMBIENT_STRENGTH);

        skyAmbientColor.set(
            tmpDay.x * dayWeight + tmpSunset.x * twilightWeight + tmpNight.x * nightWeight,
            tmpDay.y * dayWeight + tmpSunset.y * twilightWeight + tmpNight.y * nightWeight,
            tmpDay.z * dayWeight + tmpSunset.z * twilightWeight + tmpNight.z * nightWeight
        );

        // 3. Hemisphere Ground Ambient
        tmpDay.set(RenderingConfig.DAY_GROUND_AMBIENT_COLOR).mul(RenderingConfig.DAY_GROUND_AMBIENT_STRENGTH);
        tmpSunset.set(RenderingConfig.SUNSET_GROUND_AMBIENT_COLOR).mul(RenderingConfig.SUNSET_GROUND_AMBIENT_STRENGTH);
        tmpNight.set(RenderingConfig.NIGHT_GROUND_AMBIENT_COLOR).mul(RenderingConfig.NIGHT_GROUND_AMBIENT_STRENGTH);

        groundAmbientColor.set(
            tmpDay.x * dayWeight + tmpSunset.x * twilightWeight + tmpNight.x * nightWeight,
            tmpDay.y * dayWeight + tmpSunset.y * twilightWeight + tmpNight.y * nightWeight,
            tmpDay.z * dayWeight + tmpSunset.z * twilightWeight + tmpNight.z * nightWeight
        );

        // 4. Sky Dome Zenith, Mid-Sky, Horizon & Scattering Colors
        // Keep M1 constants untouched when m2StylizedSkyEnabled is false for exact baseline parity.
        if (RenderingConfig.m2StylizedSkyEnabled) {
            blendSkyPalette(zenithColor, RenderingConfig.M2_DAY_ZENITH_COLOR, RenderingConfig.M2_SUNSET_ZENITH_COLOR, RenderingConfig.M2_NIGHT_ZENITH_COLOR, dayWeight, twilightWeight, nightWeight);
            blendSkyPalette(midSkyColor, RenderingConfig.M2_DAY_MID_COLOR, RenderingConfig.M2_SUNSET_MID_COLOR, RenderingConfig.M2_NIGHT_MID_COLOR, dayWeight, twilightWeight, nightWeight);
            blendSkyPalette(horizonColor, RenderingConfig.M2_DAY_HORIZON_COLOR, RenderingConfig.M2_SUNSET_HORIZON_COLOR, RenderingConfig.M2_NIGHT_HORIZON_COLOR, dayWeight, twilightWeight, nightWeight);
            blendSkyPalette(horizonWarmColor, RenderingConfig.M2_DAY_HORIZON_WARM_COLOR, RenderingConfig.M2_SUNSET_HORIZON_WARM_COLOR, RenderingConfig.M2_NIGHT_HORIZON_WARM_COLOR, dayWeight, twilightWeight, nightWeight);
            blendSkyPalette(antiSolarColor, RenderingConfig.M2_DAY_ANTI_SOLAR_COLOR, RenderingConfig.M2_SUNSET_ANTI_SOLAR_COLOR, RenderingConfig.M2_NIGHT_ANTI_SOLAR_COLOR, dayWeight, twilightWeight, nightWeight);
        } else {
            blendSkyPalette(zenithColor, RenderingConfig.DAY_ZENITH_COLOR, RenderingConfig.SUNSET_ZENITH_COLOR, RenderingConfig.NIGHT_ZENITH_COLOR, dayWeight, twilightWeight, nightWeight);
            blendSkyPalette(horizonColor, RenderingConfig.DAY_HORIZON_COLOR, RenderingConfig.SUNSET_HORIZON_COLOR, RenderingConfig.NIGHT_HORIZON_COLOR, dayWeight, twilightWeight, nightWeight);
            midSkyColor.set(horizonColor);
            horizonWarmColor.set(horizonColor);
            antiSolarColor.set(horizonColor);
        }

        sunColor.set(
            RenderingConfig.DAY_SUN_COLOR.x * dayWeight + RenderingConfig.SUNSET_SUN_COLOR.x * twilightWeight + RenderingConfig.NIGHT_MOON_COLOR.x * nightWeight,
            RenderingConfig.DAY_SUN_COLOR.y * dayWeight + RenderingConfig.SUNSET_SUN_COLOR.y * twilightWeight + RenderingConfig.NIGHT_MOON_COLOR.y * nightWeight,
            RenderingConfig.DAY_SUN_COLOR.z * dayWeight + RenderingConfig.SUNSET_SUN_COLOR.z * twilightWeight + RenderingConfig.NIGHT_MOON_COLOR.z * nightWeight
        );

        underwaterFogColor.set(
            RenderingConfig.UNDERWATER_DAY_FOG_COLOR.x * dayWeight + RenderingConfig.UNDERWATER_SUNSET_FOG_COLOR.x * twilightWeight + RenderingConfig.UNDERWATER_NIGHT_FOG_COLOR.x * nightWeight,
            RenderingConfig.UNDERWATER_DAY_FOG_COLOR.y * dayWeight + RenderingConfig.UNDERWATER_SUNSET_FOG_COLOR.y * twilightWeight + RenderingConfig.UNDERWATER_NIGHT_FOG_COLOR.y * nightWeight,
            RenderingConfig.UNDERWATER_DAY_FOG_COLOR.z * dayWeight + RenderingConfig.UNDERWATER_SUNSET_FOG_COLOR.z * twilightWeight + RenderingConfig.UNDERWATER_NIGHT_FOG_COLOR.z * nightWeight
        );

        // Dynamic exposure adaptation: slightly higher at night to preserve silhouette readability
        RenderingConfig.exposure = 1.0f * dayWeight + 1.15f * twilightWeight + 1.35f * nightWeight;
    }

    private static void blendSkyPalette(Vector3f out, Vector3f day, Vector3f sunset, Vector3f night,
                                        float dayWeight, float twilightWeight, float nightWeight) {
        out.set(
            day.x * dayWeight + sunset.x * twilightWeight + night.x * nightWeight,
            day.y * dayWeight + sunset.y * twilightWeight + night.y * nightWeight,
            day.z * dayWeight + sunset.z * twilightWeight + night.z * nightWeight
        );
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    public boolean isDay() {
        double cycle = worldTimeTicks % 24000.0;
        return cycle >= 0.0 && cycle < 12000.0;
    }

    public double getWorldTimeTicks() {
        return worldTimeTicks;
    }

    public void setWorldTimeTicks(double worldTimeTicks) {
        this.worldTimeTicks = worldTimeTicks;
        this.clock.setTotalTicks(worldTimeTicks);
    }

    public com.mcjournal.world.time.WorldClock getClock() {
        return clock;
    }

    public Vector3f getSunDir() {
        return sunDir;
    }

    public Vector3f getDirectLightColor() {
        return directLightColor;
    }

    public Vector3f getSkyAmbientColor() {
        return skyAmbientColor;
    }

    public Vector3f getGroundAmbientColor() {
        return groundAmbientColor;
    }

    public Vector3f getZenithColor() {
        return zenithColor;
    }

    public Vector3f getMidSkyColor() {
        return midSkyColor;
    }

    public Vector3f getHorizonColor() {
        return horizonColor;
    }

    public Vector3f getHorizonWarmColor() {
        return horizonWarmColor;
    }

    public Vector3f getAntiSolarColor() {
        return antiSolarColor;
    }

    public Vector3f getSunColor() {
        return sunColor;
    }

    public Vector3f getUnderwaterFogColor() {
        return underwaterFogColor;
    }
}
