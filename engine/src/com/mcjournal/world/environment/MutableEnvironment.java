package com.mcjournal.world.environment;

/**
 * Caller-owned reusable environmental query output for zero-allocation hot paths.
 */
public final class MutableEnvironment {
    public RegionalWeatherKind regionalWeatherKind = RegionalWeatherKind.CLEAR;
    public LocalWeatherKind localWeatherKind = LocalWeatherKind.CLEAR;
    public PrecipitationKind precipitationKind = PrecipitationKind.NONE;
    public PrecipitationKind effectivePrecipitationKind = PrecipitationKind.NONE;
    public double weatherField;
    public double cloudCover;
    public double overcast;
    public double precipitationIntensity;
    public double stormIntensity;
    public double mistFactor;
    public double outdoorWindStrength;
    public double windStrength;
    public double windExposureFactor = 1.0;
    public double lightningFlash;
    public double temperature;
    public double effectiveTemperature;
    public double moisture;
    public double continentalness;
    public double surfaceY;
    public double snowLine;
    public String biomeId = "plains";
    public boolean skyExposed = true;
    public float localSkyVisibility = 1.0f;

    public EnvironmentSnapshot toImmutable() {
        return EnvironmentSnapshot.from(this);
    }
}
