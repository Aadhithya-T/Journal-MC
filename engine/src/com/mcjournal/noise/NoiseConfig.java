package com.mcjournal.noise;

/**
 * Immutable noise backend configuration for terrain and climate generation.
 *
 * <p>Engine-owned enums decouple callers from third-party APIs such as FastNoise Lite.
 * {@link #DEFAULT} selects {@link Backend#SIMPLEX} to preserve exact existing
 * generationVersion = 1 output and seed compatibility.</p>
 */
public record NoiseConfig(
    Backend backend,
    NoiseType noiseType,
    FractalType fractalType,
    DomainWarpType domainWarpType,
    float frequency,
    int octaves,
    float lacunarity,
    float gain,
    float domainWarpAmplitude,
    float domainWarpFrequency
) {
    public enum Backend {
        SIMPLEX,
        FAST_NOISE_LITE
    }

    public enum NoiseType {
        OPEN_SIMPLEX_2,
        OPEN_SIMPLEX_2S,
        PERLIN,
        VALUE,
        VALUE_CUBIC,
        CELLULAR
    }

    public enum FractalType {
        NONE,
        FBM,
        RIDGED,
        PING_PONG
    }

    public enum DomainWarpType {
        NONE,
        OPEN_SIMPLEX_2,
        OPEN_SIMPLEX_2_REDUCED,
        BASIC_GRID
    }

    public static final NoiseConfig DEFAULT = new NoiseConfig(
        Backend.SIMPLEX,
        NoiseType.OPEN_SIMPLEX_2,
        FractalType.NONE,
        DomainWarpType.NONE,
        1.0f,
        1,
        2.0f,
        0.5f,
        0.0f,
        0.5f
    );

    public NoiseConfig {
        if (backend == null) backend = Backend.SIMPLEX;
        if (noiseType == null) noiseType = NoiseType.OPEN_SIMPLEX_2;
        if (fractalType == null) fractalType = FractalType.NONE;
        if (domainWarpType == null) domainWarpType = DomainWarpType.NONE;
        if (frequency <= 0.0f || Float.isNaN(frequency) || Float.isInfinite(frequency)) {
            throw new IllegalArgumentException("frequency must be finite and > 0, got: " + frequency);
        }
        if (octaves < 1 || octaves > 16) {
            throw new IllegalArgumentException("octaves must be in [1, 16], got: " + octaves);
        }
        if (lacunarity <= 0.0f || Float.isNaN(lacunarity) || Float.isInfinite(lacunarity)) {
            throw new IllegalArgumentException("lacunarity must be finite and > 0, got: " + lacunarity);
        }
        if (Float.isNaN(gain) || Float.isInfinite(gain)) {
            throw new IllegalArgumentException("gain must be finite, got: " + gain);
        }
        if (domainWarpAmplitude < 0.0f || Float.isNaN(domainWarpAmplitude) || Float.isInfinite(domainWarpAmplitude)) {
            throw new IllegalArgumentException("domainWarpAmplitude must be finite and >= 0, got: " + domainWarpAmplitude);
        }
        if (domainWarpFrequency <= 0.0f || Float.isNaN(domainWarpFrequency) || Float.isInfinite(domainWarpFrequency)) {
            throw new IllegalArgumentException("domainWarpFrequency must be finite and > 0, got: " + domainWarpFrequency);
        }
    }

    public static NoiseConfig defaultSimplex() {
        return DEFAULT;
    }

    public static NoiseConfig defaultFastNoiseLite() {
        return new NoiseConfig(
            Backend.FAST_NOISE_LITE,
            NoiseType.OPEN_SIMPLEX_2,
            FractalType.NONE,
            DomainWarpType.NONE,
            1.0f,
            1,
            2.0f,
            0.5f,
            0.0f,
            0.5f
        );
    }

    public static NoiseConfig fastNoiseLite(NoiseType noiseType, FractalType fractalType, int octaves) {
        return new NoiseConfig(
            Backend.FAST_NOISE_LITE,
            noiseType,
            fractalType,
            DomainWarpType.NONE,
            1.0f,
            octaves,
            2.0f,
            0.5f,
            0.0f,
            0.5f
        );
    }

    public static NoiseConfig fastNoiseLiteWithDomainWarp(
        NoiseType noiseType,
        FractalType fractalType,
        int octaves,
        DomainWarpType warpType,
        float warpAmplitude,
        float warpFrequency
    ) {
        return new NoiseConfig(
            Backend.FAST_NOISE_LITE,
            noiseType,
            fractalType,
            warpType,
            1.0f,
            octaves,
            2.0f,
            0.5f,
            warpAmplitude,
            warpFrequency
        );
    }

    public boolean isSimplex() {
        return backend == Backend.SIMPLEX;
    }

    /**
     * Instantiates a thread-safe {@link NoiseGenerator} for the given 64-bit seed.
     */
    public NoiseGenerator createGenerator(long seed) {
        if (backend == Backend.SIMPLEX) {
            return new SimplexNoiseGenerator(seed);
        }
        return new FastNoiseLiteGenerator(seed, this);
    }
}
