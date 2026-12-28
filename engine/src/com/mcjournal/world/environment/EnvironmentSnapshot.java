package com.mcjournal.world.environment;

/**
 * Immutable read-only environmental snapshot combining regional weather with
 * local climate, biome profile, elevation lapse rate, snowline phase resolution,
 * sky exposure, and wind shelter.
 */
public record EnvironmentSnapshot(
    RegionalWeatherKind regionalWeatherKind,
    LocalWeatherKind localWeatherKind,
    PrecipitationKind precipitationKind,
    PrecipitationKind effectivePrecipitationKind,
    double weatherField,
    double cloudCover,
    double overcast,
    double precipitationIntensity,
    double stormIntensity,
    double mistFactor,
    double outdoorWindStrength,
    double windStrength,
    double windExposureFactor,
    double lightningFlash,
    double temperature,
    double effectiveTemperature,
    double moisture,
    double continentalness,
    double surfaceY,
    double snowLine,
    String biomeId,
    boolean skyExposed,
    float localSkyVisibility
) {
    public static EnvironmentSnapshot from(MutableEnvironment m) {
        return new EnvironmentSnapshot(
            m.regionalWeatherKind,
            m.localWeatherKind,
            m.precipitationKind,
            m.effectivePrecipitationKind,
            m.weatherField,
            m.cloudCover,
            m.overcast,
            m.precipitationIntensity,
            m.stormIntensity,
            m.mistFactor,
            m.outdoorWindStrength,
            m.windStrength,
            m.windExposureFactor,
            m.lightningFlash,
            m.temperature,
            m.effectiveTemperature,
            m.moisture,
            m.continentalness,
            m.surfaceY,
            m.snowLine,
            m.biomeId,
            m.skyExposed,
            m.localSkyVisibility
        );
    }
}
