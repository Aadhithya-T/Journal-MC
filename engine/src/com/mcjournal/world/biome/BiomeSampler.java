package com.mcjournal.world.biome;

import java.util.Collection;

/**
 * Samples biomes and computes smooth continuous parameter blending across climate boundaries.
 * Deterministic and independent of chunk loading order.
 */
public class BiomeSampler {

    private final BiomeRegistry registry;
    private final ClimateSampler climateSampler;

    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler) {
        this.registry = (registry != null) ? registry : BiomeRegistry.createDefaultRegistry();
        this.climateSampler = climateSampler;
    }

    public BiomeRegistry getRegistry() {
        return registry;
    }

    public ClimateSampler getClimateSampler() {
        return climateSampler;
    }

    /**
     * Determines the primary biome at world coordinates (wx, wz).
     */
    public Biome getBiome(int wx, int wz) {
        return getBiome(climateSampler.sample(wx, wz));
    }

    /**
     * Determines the primary biome from pre-sampled climate parameters.
     */
    public Biome getBiome(ClimateParameters climate) {
        Collection<Biome> biomes = registry.getAll();
        Biome best = registry.getDefaultBiome();
        double minDistance = Double.MAX_VALUE;

        for (Biome biome : biomes) {
            double distSq = climate.distanceSquared(
                    biome.getTargetTemperature(),
                    biome.getTargetMoisture(),
                    biome.getTargetContinentalness()
            );
            if (distSq < minDistance) {
                minDistance = distSq;
                best = biome;
            }
        }
        return best;
    }

    /**
     * Computes elevation-adjusted effective temperature using a natural atmospheric lapse rate.
     * Warm lowlands stay mild/hot while higher altitudes progressively cool into alpine zones.
     */
    public static double computeEffectiveTemperature(ClimateParameters climate, int surfaceY) {
        double lapse = Math.max(0.0, (surfaceY - 68.0) / 145.0) * 0.92;
        return Math.clamp(climate.temperature() - lapse, -1.0, 1.0);
    }

    /**
     * E3 elevation- and terrain-aware biome resolver for generation version 3.
     * Incorporates altitude-adjusted temperature, moisture, continentalness, and mountain massif
     * proximity so alpine, moorland, coastal, valley, and tarn ecologies emerge naturally.
     */
    public Biome getBiomeV3(int wx, int wz, int surfaceY, double regionalMassif, ClimateParameters climate) {
        double effTemp = computeEffectiveTemperature(climate, surfaceY);
        double moist = climate.moisture();
        double cont = climate.continentalness();

        Collection<Biome> biomes = registry.getAll();
        Biome best = registry.getDefaultBiome();
        double bestScore = Double.MAX_VALUE;

        for (Biome biome : biomes) {
            String id = biome.getId();
            double dt = effTemp - biome.getTargetTemperature();
            double dm = moist - biome.getTargetMoisture();
            double dc = cont - biome.getTargetContinentalness();
            double score = dt * dt + dm * dm + dc * dc;

            // Gentle ecological altitude / landform affinities (zero hard cliff cutoffs)
            switch (id) {
                case "ocean" -> {
                    if (surfaceY <= 60 && cont < -0.18) {
                        score -= 0.38;
                    } else if (surfaceY >= 64 || cont > 0.02) {
                        score += 0.65;
                    }
                }
                case "driftcoast" -> {
                    if (cont >= -0.26 && cont <= -0.04 && surfaceY <= 70) {
                        score -= 0.14;
                    } else if (surfaceY >= 78 || cont > 0.08) {
                        score += 0.65;
                    }
                }
                case "mountains" -> {
                    if (surfaceY >= 126 || regionalMassif >= 0.52) {
                        score -= 0.34;
                    } else if (surfaceY < 88 && regionalMassif < 0.24) {
                        score += 0.45;
                    }
                }
                case "mirror_tarn" -> {
                    if (effTemp <= -0.16 && moist >= 0.05 && regionalMassif >= 0.26 && surfaceY <= 165) {
                        score -= 0.22;
                    } else if (surfaceY < 76 || effTemp > 0.08) {
                        score += 0.42;
                    }
                }
                case "static_moor" -> {
                    if (surfaceY >= 74 && surfaceY <= 126 && effTemp <= 0.16) {
                        score -= 0.12;
                    } else if (surfaceY > 148 || effTemp > 0.32) {
                        score += 0.35;
                    }
                }
                case "stormwood" -> {
                    if (moist >= 0.24 && effTemp <= 0.10 && surfaceY >= 66 && surfaceY <= 124) {
                        score -= 0.16;
                    } else if (surfaceY > 145 || moist < 0.05) {
                        score += 0.35;
                    }
                }
                case "lantern_valley" -> {
                    if (surfaceY >= 62 && surfaceY <= 98 && moist >= 0.16 && effTemp >= 0.08) {
                        score -= 0.14;
                    } else if (surfaceY > 114 || effTemp < -0.10) {
                        score += 0.38;
                    }
                }
                case "forest" -> {
                    if (surfaceY >= 63 && surfaceY <= 104 && moist >= 0.10 && effTemp >= -0.08) {
                        score -= 0.13;
                    } else if (surfaceY >= 128) {
                        score += 0.35;
                    }
                }
                case "desert" -> {
                    if (surfaceY >= 104 || effTemp < 0.12) {
                        score += 0.45;
                    } else if (moist <= -0.18 && effTemp >= 0.22) {
                        score -= 0.10;
                    }
                }
                default -> {
                    // plains (Dawnfield) stays a welcoming warm open lowland anchor
                    if (surfaceY >= 128) {
                        score += 0.32;
                    }
                }
            }

            if (score < bestScore) {
                bestScore = score;
                best = biome;
            }
        }
        return best;
    }

    /**
     * Blended terrain height parameters for coordinate (wx, wz).
     */
    public record BlendedTerrainParams(double baseHeight, double heightVariation, double roughness, Biome primaryBiome) {}

    /**
     * Computes smoothly blended terrain parameters across biome transitions using
     * inverse-distance weighting in climate space.
     */
    public BlendedTerrainParams sampleBlendedParams(int wx, int wz) {
        return sampleBlendedParams(climateSampler.sample(wx, wz));
    }

    /**
     * Computes smoothly blended terrain parameters from pre-sampled climate parameters.
     */
    public BlendedTerrainParams sampleBlendedParams(ClimateParameters climate) {
        Collection<Biome> biomes = registry.getAll();

        double totalWeight = 0.0;
        double blendedBase = 0.0;
        double blendedVar = 0.0;
        double blendedRough = 0.0;

        Biome primaryBiome = registry.getDefaultBiome();
        double minDistance = Double.MAX_VALUE;

        final double EPSILON = 0.001;

        for (Biome biome : biomes) {
            double distSq = climate.distanceSquared(
                    biome.getTargetTemperature(),
                    biome.getTargetMoisture(),
                    biome.getTargetContinentalness()
            );

            if (distSq < minDistance) {
                minDistance = distSq;
                primaryBiome = biome;
            }

            // Inverse-distance squared weighting for sharp yet smooth transitions
            double weight = 1.0 / Math.pow(distSq + EPSILON, 2.0);
            totalWeight += weight;
            blendedBase += biome.getBaseHeight() * weight;
            blendedVar += biome.getHeightVariation() * weight;
            blendedRough += biome.getRoughness() * weight;
        }

        if (totalWeight > 0.0) {
            blendedBase /= totalWeight;
            blendedVar /= totalWeight;
            blendedRough /= totalWeight;
        } else {
            blendedBase = primaryBiome.getBaseHeight();
            blendedVar = primaryBiome.getHeightVariation();
            blendedRough = primaryBiome.getRoughness();
        }

        return new BlendedTerrainParams(blendedBase, blendedVar, blendedRough, primaryBiome);
    }
}

