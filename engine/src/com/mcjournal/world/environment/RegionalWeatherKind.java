package com.mcjournal.world.environment;

/**
 * Pure regional weather classification before local biome, elevation,
 * freezing/snowline, or sky-exposure modifiers are applied.
 */
public enum RegionalWeatherKind {
    CLEAR,
    PARTLY_CLOUDY,
    OVERCAST,
    PRECIPITATION,
    STORM
}
