package com.mcjournal.noise;

import com.mcjournal.SimplexNoise;

/**
 * Default {@link NoiseGenerator} adapter backed directly by Journal-MC's existing
 * {@link SimplexNoise} implementation. Preserves exact bit-for-bit v1 output.
 */
public final class SimplexNoiseGenerator implements NoiseGenerator {
    private final SimplexNoise simplex;

    public SimplexNoiseGenerator(long seed) {
        this.simplex = new SimplexNoise(seed);
    }

    public SimplexNoiseGenerator(SimplexNoise simplex) {
        this.simplex = simplex;
    }

    @Override
    public double noise2D(double x, double z) {
        return simplex.noise2D(x, z);
    }

    @Override
    public double noise3D(double x, double y, double z) {
        return simplex.noise3D(x, y, z);
    }
}
