package com.mcjournal.world.environment;

/**
 * Caller-supplied evaluation context keeping {@link RegionalWeatherModel}
 * strictly immutable and free of shared mutable override state.
 */
public record WeatherEvalContext(
    WeatherOverride override,
    boolean allowLightning
) {
    public static final WeatherEvalContext NATURAL = new WeatherEvalContext(null, true);
    public static final WeatherEvalContext NATURAL_NO_LIGHTNING = new WeatherEvalContext(null, false);

    public static WeatherEvalContext ofOverride(WeatherOverride override) {
        return new WeatherEvalContext(override, override == null || override.lightningFlash() > 0.0);
    }
}
