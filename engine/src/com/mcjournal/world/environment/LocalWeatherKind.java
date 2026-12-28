package com.mcjournal.world.environment;

/**
 * Final local outdoor weather classification after applying biome modifiers,
 * elevation lapse rate, and snowline precipitation phase resolution.
 * Remains independent of roof/cave shelter (see {@code skyExposed} and
 * {@code effectivePrecipitationKind} on {@link EnvironmentSnapshot}).
 */
public enum LocalWeatherKind {
    CLEAR,
    PARTLY_CLOUDY,
    OVERCAST,
    RAIN,
    SLEET,
    SNOW,
    STORM
}
