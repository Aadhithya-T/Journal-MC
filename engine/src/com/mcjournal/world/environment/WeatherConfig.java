package com.mcjournal.world.environment;

import com.mcjournal.world.time.WorldClock;

/**
 * Immutable, validated configuration for E5.1 regional weather simulation and
 * local environmental sampling. Defaults reflect the empirically validated
 * co-advected domain warp ({@code vWarp = 0.012}), {@code FINAL_3} duty-cycle
 * thresholds, and recalibrated {@code [-0.62, -0.44]} freezing band.
 */
public record WeatherConfig(
    double warpWavelength,
    double warpAmplitude,
    double warpSpeed,
    double primaryWavelength,
    double primaryDirX,
    double primaryDirZ,
    double primarySpeed,
    double primaryWeight,
    double secondaryWavelength,
    double secondaryDirX,
    double secondaryDirZ,
    double secondarySpeed,
    double secondaryWeight,
    double synopticPulsePeriodTicks,
    double synopticPulseAmplitude,
    double cloudLow,
    double cloudHigh,
    double overcastLow,
    double overcastHigh,
    double precipLow,
    double precipHigh,
    double stormLow,
    double stormHigh,
    double windCalm,
    double windStorm,
    double freezeTempLow,
    double freezeTempHigh,
    double snowLineBlendBelow,
    double snowLineSolidBelow,
    double lightningCellSize,
    double lightningWindowTicks,
    double lightningSpawnThreshold,
    double lightningInnerRadius,
    double lightningOuterRadius,
    double lightningStormGateLow,
    double lightningStormGateHigh,
    double windCaveFloor,
    double windSkyVisLow,
    double windSkyVisHigh
) {
    public static final WeatherConfig DEFAULT = new WeatherConfig(
        1800.0, 160.0, 0.012,
        1400.0, 0.860, 0.510, 0.012, 0.62,
         720.0, 0.620, 0.785, 0.020, 0.38,
        3.7 * WorldClock.TICKS_PER_DAY, 0.08,
        -0.14, 0.38,
         0.12, 0.48,
         0.26, 0.54,
         0.52, 0.78,
         0.75, 2.25,
        -0.62, -0.44,
        16.0, 4.0,
        640.0, 160.0, 0.88,
        120.0, 620.0,
        0.30, 0.55,
        0.08, 0.10, 0.85
    );

    public WeatherConfig {
        requirePositiveFinite(warpWavelength, "warpWavelength");
        requireNonNegativeFinite(warpAmplitude, "warpAmplitude");
        requireNonNegativeFinite(warpSpeed, "warpSpeed");
        requirePositiveFinite(primaryWavelength, "primaryWavelength");
        requirePositiveFinite(primarySpeed, "primarySpeed");
        requireNonNegativeFinite(primaryWeight, "primaryWeight");
        requirePositiveFinite(secondaryWavelength, "secondaryWavelength");
        requirePositiveFinite(secondarySpeed, "secondarySpeed");
        requireNonNegativeFinite(secondaryWeight, "secondaryWeight");
        requireFinite(primaryDirX, "primaryDirX");
        requireFinite(primaryDirZ, "primaryDirZ");
        requireFinite(secondaryDirX, "secondaryDirX");
        requireFinite(secondaryDirZ, "secondaryDirZ");
        if (Math.hypot(primaryDirX, primaryDirZ) < 1e-6) {
            throw new IllegalArgumentException("primary direction must be non-zero");
        }
        if (Math.hypot(secondaryDirX, secondaryDirZ) < 1e-6) {
            throw new IllegalArgumentException("secondary direction must be non-zero");
        }
        if (primaryWeight + secondaryWeight <= 0.0) {
            throw new IllegalArgumentException("front weights must sum to > 0");
        }
        requirePositiveFinite(synopticPulsePeriodTicks, "synopticPulsePeriodTicks");
        requireInRange(synopticPulseAmplitude, 0.0, 1.0, "synopticPulseAmplitude");

        requireIncreasing(cloudLow, cloudHigh, "cloud");
        requireIncreasing(overcastLow, overcastHigh, "overcast");
        requireIncreasing(precipLow, precipHigh, "precip");
        requireIncreasing(stormLow, stormHigh, "storm");

        requireNonNegativeFinite(windCalm, "windCalm");
        requireNonNegativeFinite(windStorm, "windStorm");
        if (windCalm > windStorm) {
            throw new IllegalArgumentException("windCalm must be <= windStorm");
        }
        requireIncreasing(freezeTempLow, freezeTempHigh, "freezeTemp");
        requireNonNegativeFinite(snowLineBlendBelow, "snowLineBlendBelow");
        requireNonNegativeFinite(snowLineSolidBelow, "snowLineSolidBelow");
        if (snowLineBlendBelow <= snowLineSolidBelow) {
            throw new IllegalArgumentException("snowLineBlendBelow must be > snowLineSolidBelow");
        }

        requirePositiveFinite(lightningCellSize, "lightningCellSize");
        requirePositiveFinite(lightningWindowTicks, "lightningWindowTicks");
        requireInRange(lightningSpawnThreshold, 0.0, 1.0, "lightningSpawnThreshold");
        requireIncreasing(lightningInnerRadius, lightningOuterRadius, "lightningRadius");
        if (lightningOuterRadius >= lightningCellSize) {
            throw new IllegalArgumentException(
                "lightningOuterRadius (" + lightningOuterRadius + ") must be < lightningCellSize (" + lightningCellSize + ") for 3x3 continuity"
            );
        }
        requireIncreasing(lightningStormGateLow, lightningStormGateHigh, "lightningStormGate");
        requireInRange(windCaveFloor, 0.0, 1.0, "windCaveFloor");
        requireIncreasing(windSkyVisLow, windSkyVisHigh, "windSkyVis");
    }

    private static void requireFinite(double v, String name) {
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException(name + " must be finite, got: " + v);
        }
    }

    private static void requirePositiveFinite(double v, String name) {
        if (!Double.isFinite(v) || v <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and > 0, got: " + v);
        }
    }

    private static void requireNonNegativeFinite(double v, String name) {
        if (!Double.isFinite(v) || v < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got: " + v);
        }
    }

    private static void requireInRange(double v, double lo, double hi, String name) {
        if (!Double.isFinite(v) || v < lo || v > hi) {
            throw new IllegalArgumentException(name + " must be in [" + lo + ", " + hi + "], got: " + v);
        }
    }

    private static void requireIncreasing(double lo, double hi, String name) {
        requireFinite(lo, name + ".low");
        requireFinite(hi, name + ".high");
        if (lo >= hi) {
            throw new IllegalArgumentException(name + " requires low < high, got: " + lo + " >= " + hi);
        }
    }
}
