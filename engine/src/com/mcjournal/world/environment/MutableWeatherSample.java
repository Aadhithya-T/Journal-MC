package com.mcjournal.world.environment;

/**
 * Caller-owned mutable target for zero-allocation regional weather sampling.
 */
public final class MutableWeatherSample {
    public double weatherField;
    public double cloudCover;
    public double overcast;
    public double rawPrecipitation;
    public double rawStorm;
    public double windBase;
    public double lightningFlash;
    public double mistBonus;
    public RegionalWeatherKind regionalKind = RegionalWeatherKind.CLEAR;

    public WeatherSample toImmutable() {
        return WeatherSample.from(this);
    }
}
