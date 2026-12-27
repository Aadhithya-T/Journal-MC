package com.mcjournal.noise;

/**
 * Minimal deterministic 2D/3D noise generator abstraction.
 *
 * <p>Implementations must be safe for concurrent read-only sampling across
 * chunk generation worker threads after construction.</p>
 */
public interface NoiseGenerator {
    /**
     * Samples deterministic 2D noise at coordinates (x, z), nominally in [-1.0, 1.0].
     */
    double noise2D(double x, double z);

    /**
     * Samples deterministic 3D noise at coordinates (x, y, z), nominally in [-1.0, 1.0].
     */
    double noise3D(double x, double y, double z);
}
