package com.mcjournal.world.biome;

import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.terrain.HybridTerrainV5Config;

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

    private final boolean hybridV5;
    private final double v5TempFreq;
    private final double v5MoistFreq;
    private final double v5ContFreq;
    private final double v5DetailWeight;

    public ClimateSampler(long seed) {
        this(seed, NoiseConfig.DEFAULT, null);
    }

    public ClimateSampler(long seed, NoiseConfig noiseConfig) {
        this(seed, noiseConfig, null);
    }

    /**
     * Creates a climate sampler optionally configured with V5 macro-climate wavelengths.
     * When {@code v5Climate} is {@code null}, behavior is bit-identical to frozen V1–V4 sampling.
     */
    public ClimateSampler(long seed, NoiseConfig noiseConfig, HybridTerrainV5Config.ClimateConfig v5Climate) {
        NoiseConfig cfg = (noiseConfig != null) ? noiseConfig : NoiseConfig.DEFAULT;
        this.tempBaseNoise = cfg.createGenerator(seed + 101L);
        this.tempDetailNoise = cfg.createGenerator(seed + 102L);
        this.moistBaseNoise = cfg.createGenerator(seed + 201L);
        this.moistDetailNoise = cfg.createGenerator(seed + 202L);
        this.contBaseNoise = cfg.createGenerator(seed + 301L);
        this.contDetailNoise = cfg.createGenerator(seed + 302L);

        if (v5Climate != null) {
            this.hybridV5 = true;
            this.v5TempFreq = v5Climate.temperatureFrequency();
            this.v5MoistFreq = v5Climate.moistureFrequency();
            this.v5ContFreq = v5Climate.continentalnessFrequency();
            this.v5DetailWeight = v5Climate.detailWeight();
        } else {
            this.hybridV5 = false;
            this.v5TempFreq = 0.0;
            this.v5MoistFreq = 0.0;
            this.v5ContFreq = 0.0;
            this.v5DetailWeight = 0.0;
        }
    }

    /**
     * Samples climate parameters at world coordinate (wx, wz).
     * Output values are strictly within [-1.0, 1.0].
     */
    public ClimateParameters sample(int wx, int wz) {
        if (hybridV5) {
            double temp = tempBaseNoise.noise2D(wx * v5TempFreq, wz * v5TempFreq);
            double moist = moistBaseNoise.noise2D(wx * v5MoistFreq, wz * v5MoistFreq);
            double cont = contBaseNoise.noise2D(wx * v5ContFreq, wz * v5ContFreq);
            if (v5DetailWeight > 0.0) {
                double baseW = 1.0 - v5DetailWeight;
                temp = temp * baseW + tempDetailNoise.noise2D(wx * 0.0050, wz * 0.0050) * v5DetailWeight;
                moist = moist * baseW + moistDetailNoise.noise2D(wx * 0.0060, wz * 0.0060) * v5DetailWeight;
                cont = cont * baseW + contDetailNoise.noise2D(wx * 0.0040, wz * 0.0040) * v5DetailWeight;
            }
            return new ClimateParameters(temp, moist, cont);
        }

        // Frozen V1–V4 climate sampling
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

