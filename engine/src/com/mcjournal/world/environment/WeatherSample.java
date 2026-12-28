package com.mcjournal.world.environment;

/**
 * Immutable pure regional weather sample at {@code (totalTicks, wx, wz)}
 * prior to local biome, elevation, snowline, and shelter modifiers.
 */
public record WeatherSample(
    double weatherField,
    double cloudCover,
    double overcast,
    double rawPrecipitation,
    double rawStorm,
    double windBase,
    double lightningFlash,
    double mistBonus,
    RegionalWeatherKind regionalKind
) {
    public static WeatherSample from(MutableWeatherSample m) {
        return new WeatherSample(
            m.weatherField,
            m.cloudCover,
            m.overcast,
            m.rawPrecipitation,
            m.rawStorm,
            m.windBase,
            m.lightningFlash,
            m.mistBonus,
            m.regionalKind
        );
    }
}
