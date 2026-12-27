package com.mcjournal.noise;

/**
 * Thread-safe {@link NoiseGenerator} adapter wrapping the vendored MIT-licensed
 * {@link FastNoiseLite} implementation (Auburn/FastNoiseLite commit
 * {@code 785f37a9ad76e283586a379675085f2063ae03f7}).
 *
 * <p>All configuration occurs during construction; sampling methods are strictly
 * read-only and use per-call coordinate structs when domain warping is enabled.</p>
 */
public final class FastNoiseLiteGenerator implements NoiseGenerator {
    private final FastNoiseLite noise;
    private final FastNoiseLite domainWarper;

    public FastNoiseLiteGenerator(long seed, NoiseConfig config) {
        int seed32 = foldSeed(seed);

        FastNoiseLite fnl = new FastNoiseLite(seed32);
        fnl.SetNoiseType(mapNoiseType(config.noiseType()));
        fnl.SetFrequency(config.frequency());
        fnl.SetFractalType(mapFractalType(config.fractalType()));
        if (config.fractalType() != NoiseConfig.FractalType.NONE) {
            fnl.SetFractalOctaves(config.octaves());
            fnl.SetFractalLacunarity(config.lacunarity());
            fnl.SetFractalGain(config.gain());
        }
        this.noise = fnl;

        if (config.domainWarpType() != NoiseConfig.DomainWarpType.NONE && config.domainWarpAmplitude() > 0.0f) {
            FastNoiseLite warper = new FastNoiseLite(seed32 ^ 0x5F3759DF);
            warper.SetDomainWarpType(mapDomainWarpType(config.domainWarpType()));
            warper.SetDomainWarpAmp(config.domainWarpAmplitude());
            warper.SetFrequency(config.domainWarpFrequency());
            this.domainWarper = warper;
        } else {
            this.domainWarper = null;
        }
    }

    /**
     * Folds a 64-bit world seed into a deterministic 32-bit FastNoise Lite seed
     * so seeds differing only in the upper 32 bits still diverge.
     */
    public static int foldSeed(long seed) {
        return (int) (seed ^ (seed >>> 32));
    }

    @Override
    public double noise2D(double x, double z) {
        float fx = (float) x;
        float fz = (float) z;
        if (domainWarper != null) {
            FastNoiseLite.Vector2 v = new FastNoiseLite.Vector2(fx, fz);
            domainWarper.DomainWarp(v);
            fx = v.x;
            fz = v.y;
        }
        return clampUnit(noise.GetNoise(fx, fz));
    }

    @Override
    public double noise3D(double x, double y, double z) {
        float fx = (float) x;
        float fy = (float) y;
        float fz = (float) z;
        if (domainWarper != null) {
            FastNoiseLite.Vector3 v = new FastNoiseLite.Vector3(fx, fy, fz);
            domainWarper.DomainWarp(v);
            fx = v.x;
            fy = v.y;
            fz = v.z;
        }
        return clampUnit(noise.GetNoise(fx, fy, fz));
    }

    private static double clampUnit(float value) {
        if (value < -1.0f) return -1.0;
        if (value > 1.0f) return 1.0;
        return value;
    }

    private static FastNoiseLite.NoiseType mapNoiseType(NoiseConfig.NoiseType type) {
        return switch (type) {
            case OPEN_SIMPLEX_2 -> FastNoiseLite.NoiseType.OpenSimplex2;
            case OPEN_SIMPLEX_2S -> FastNoiseLite.NoiseType.OpenSimplex2S;
            case PERLIN -> FastNoiseLite.NoiseType.Perlin;
            case VALUE -> FastNoiseLite.NoiseType.Value;
            case VALUE_CUBIC -> FastNoiseLite.NoiseType.ValueCubic;
            case CELLULAR -> FastNoiseLite.NoiseType.Cellular;
        };
    }

    private static FastNoiseLite.FractalType mapFractalType(NoiseConfig.FractalType type) {
        return switch (type) {
            case NONE -> FastNoiseLite.FractalType.None;
            case FBM -> FastNoiseLite.FractalType.FBm;
            case RIDGED -> FastNoiseLite.FractalType.Ridged;
            case PING_PONG -> FastNoiseLite.FractalType.PingPong;
        };
    }

    private static FastNoiseLite.DomainWarpType mapDomainWarpType(NoiseConfig.DomainWarpType type) {
        return switch (type) {
            case OPEN_SIMPLEX_2 -> FastNoiseLite.DomainWarpType.OpenSimplex2;
            case OPEN_SIMPLEX_2_REDUCED -> FastNoiseLite.DomainWarpType.OpenSimplex2Reduced;
            case BASIC_GRID -> FastNoiseLite.DomainWarpType.BasicGrid;
            case NONE -> throw new IllegalArgumentException("DomainWarpType.NONE cannot be mapped");
        };
    }
}
