package com.mcjournal.world.biome;

import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;

/**
 * Thread-safe, deterministic climate sampler.
 * Computes temperature, moisture, and continentalness at world coordinates (wx, wz)
 * using octave-based noise derived from the world seed.
 * Defaults to {@link NoiseConfig#DEFAULT} (SimplexNoise) for exact v1 compatibility.
 */
public class ClimateSampler {

    private final NoiseGenerator tempBaseNoise;
    private final NoiseGenerator tempDetailNoise;
    private final NoiseGenerator moistBaseNoise;
    private final NoiseGenerator moistDetailNoise;
    private final NoiseGenerator contBaseNoise;
    private final NoiseGenerator contDetailNoise;

    public ClimateSampler(long seed) {
        this(seed, NoiseConfig.DEFAULT);
    }

    public ClimateSampler(long seed, NoiseConfig noiseConfig) {
        NoiseConfig cfg = (noiseConfig != null) ? noiseConfig : NoiseConfig.DEFAULT;
        this.tempBaseNoise = cfg.createGenerator(seed + 101L);
        this.tempDetailNoise = cfg.createGenerator(seed + 102L);
        this.moistBaseNoise = cfg.createGenerator(seed + 201L);
        this.moistDetailNoise = cfg.createGenerator(seed + 202L);
        this.contBaseNoise = cfg.createGenerator(seed + 301L);
        this.contDetailNoise = cfg.createGenerator(seed + 302L);
    }

    /**
     * Samples climate parameters at world coordinate (wx, wz).
     * Output values are strictly within [-1.0, 1.0].
     */
    public ClimateParameters sample(int wx, int wz) {
        // Temperature: large climate zones (~650 blocks) + detail variation
        double tempBase = tempBaseNoise.noise2D(wx * 0.0015, wz * 0.0015);
        double tempDetail = tempDetailNoise.noise2D(wx * 0.0050, wz * 0.0050);
        double temp = tempBase * 0.80 + tempDetail * 0.20;

        // Moisture: humidity distribution (~550 blocks) + detail variation
        double moistBase = moistBaseNoise.noise2D(wx * 0.0018, wz * 0.0018);
        double moistDetail = moistDetailNoise.noise2D(wx * 0.0060, wz * 0.0060);
        double moist = moistBase * 0.80 + moistDetail * 0.20;

        // Continentalness: ocean vs inland landmass (~800 blocks) + coastal detail
        double contBase = contBaseNoise.noise2D(wx * 0.0012, wz * 0.0012);
        double contDetail = contDetailNoise.noise2D(wx * 0.0040, wz * 0.0040);
        double cont = contBase * 0.75 + contDetail * 0.25;

        return new ClimateParameters(temp, moist, cont);
    }
}

