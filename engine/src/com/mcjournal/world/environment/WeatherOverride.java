package com.mcjournal.world.environment;

/**
 * Immutable deterministic weather override passed via {@link WeatherEvalContext}
 * for automated tests and visual capture harnesses. Never stored mutably inside
 * {@link RegionalWeatherModel}.
 */
public record WeatherOverride(
    double weatherField,
    double cloudCover,
    double overcast,
    double rawPrecipitation,
    double rawStorm,
    double windBase,
    double lightningFlash,
    double mistBonus
) {
    public static final WeatherOverride CLEAR = new WeatherOverride(
        -0.65, 0.08, 0.0, 0.0, 0.0, 0.80, 0.0, 0.0
    );
    public static final WeatherOverride PARTLY_CLOUDY = new WeatherOverride(
        0.02, 0.42, 0.0, 0.0, 0.0, 0.90, 0.0, 0.0
    );
    public static final WeatherOverride OVERCAST = new WeatherOverride(
        0.30, 0.86, 0.68, 0.0, 0.0, 1.15, 0.0, 0.12
    );
    public static final WeatherOverride MIST = new WeatherOverride(
        0.22, 0.64, 0.42, 0.0, 0.0, 0.85, 0.0, 0.32
    );
    public static final WeatherOverride RAIN = new WeatherOverride(
        0.48, 0.96, 0.88, 0.78, 0.0, 1.45, 0.0, 0.18
    );
    public static final WeatherOverride SNOW = new WeatherOverride(
        0.48, 0.94, 0.84, 0.76, 0.0, 1.35, 0.0, 0.20
    );
    public static final WeatherOverride STORM = new WeatherOverride(
        0.82, 1.0, 1.0, 1.0, 0.90, 2.20, 0.0, 0.24
    );
    public static final WeatherOverride LIGHTNING = new WeatherOverride(
        0.86, 1.0, 1.0, 1.0, 0.95, 2.25, 0.85, 0.24
    );

    public WeatherOverride {
        weatherField = clamp(weatherField, -1.0, 1.0);
        cloudCover = clamp(cloudCover, 0.0, 1.0);
        overcast = clamp(overcast, 0.0, 1.0);
        rawPrecipitation = clamp(rawPrecipitation, 0.0, 1.0);
        rawStorm = clamp(rawStorm, 0.0, 1.0);
        windBase = Double.isFinite(windBase) ? Math.max(0.0, windBase) : 1.0;
        lightningFlash = clamp(lightningFlash, 0.0, 1.0);
        mistBonus = clamp(mistBonus, 0.0, 1.0);
    }

    private static double clamp(double v, double lo, double hi) {
        if (!Double.isFinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }
}
