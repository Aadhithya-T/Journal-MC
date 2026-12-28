package com.mcjournal.world.biome;

import com.mcjournal.world.terrain.HybridTerrainV5Config;

import java.util.Collection;

/**
 * Samples biomes and computes smooth continuous parameter blending across climate boundaries.
 * Deterministic and independent of chunk loading order.
 */
public class BiomeSampler {

    private static final byte KIND_PLAINS = 0;
    private static final byte KIND_OCEAN = 1;
    private static final byte KIND_DRIFTCOAST = 2;
    private static final byte KIND_MOUNTAINS = 3;
    private static final byte KIND_MIRROR_TARN = 4;
    private static final byte KIND_STATIC_MOOR = 5;
    private static final byte KIND_STORMWOOD = 6;
    private static final byte KIND_LANTERN_VALLEY = 7;
    private static final byte KIND_FOREST = 8;
    private static final byte KIND_DESERT = 9;

    private final BiomeRegistry registry;
    private final ClimateSampler climateSampler;
    private final HybridTerrainV5Config v5Config;
    private final Biome[] cachedBiomes;
    private final byte[] cachedKinds;
    private final double[] cachedTargetT;
    private final double[] cachedTargetM;
    private final double[] cachedTargetC;
    private final double[] cachedBaseH;
    private final double[] cachedVarH;
    private final double[] cachedRough;

    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler) {
        this(registry, climateSampler, null);
    }

    /**
     * Creates a biome sampler optionally configured with V5 smooth continuous scoring.
     * When {@code v5Config} is {@code null}, all V1–V4 scoring paths stay bit-identical.
     */
    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler, HybridTerrainV5Config v5Config) {
        this.registry = (registry != null) ? registry : BiomeRegistry.createDefaultRegistry();
        this.climateSampler = climateSampler;
        this.v5Config = v5Config;

        if (v5Config != null) {
            Biome[] list = this.registry.getAll().toArray(new Biome[0]);
            int n = list.length;
            this.cachedBiomes = list;
            this.cachedKinds = new byte[n];
            this.cachedTargetT = new double[n];
            this.cachedTargetM = new double[n];
            this.cachedTargetC = new double[n];
            this.cachedBaseH = new double[n];
            this.cachedVarH = new double[n];
            this.cachedRough = new double[n];
            double oceanTargetCont = v5Config.terrain().oceanTargetContinentalness();
            for (int i = 0; i < n; i++) {
                Biome b = list[i];
                byte kind = classifyKind(b.getId());
                cachedKinds[i] = kind;
                cachedTargetT[i] = b.getTargetTemperature();
                cachedTargetM[i] = b.getTargetMoisture();
                cachedTargetC[i] = (kind == KIND_OCEAN) ? oceanTargetCont : b.getTargetContinentalness();
                cachedBaseH[i] = b.getBaseHeight();
                cachedVarH[i] = b.getHeightVariation();
                cachedRough[i] = b.getRoughness();
            }
        } else {
            this.cachedBiomes = null;
            this.cachedKinds = null;
            this.cachedTargetT = null;
            this.cachedTargetM = null;
            this.cachedTargetC = null;
            this.cachedBaseH = null;
            this.cachedVarH = null;
            this.cachedRough = null;
        }
    }

    private static byte classifyKind(String id) {
        return switch (id) {
            case "ocean" -> KIND_OCEAN;
            case "driftcoast" -> KIND_DRIFTCOAST;
            case "mountains" -> KIND_MOUNTAINS;
            case "mirror_tarn" -> KIND_MIRROR_TARN;
            case "static_moor" -> KIND_STATIC_MOOR;
            case "stormwood" -> KIND_STORMWOOD;
            case "lantern_valley" -> KIND_LANTERN_VALLEY;
            case "forest" -> KIND_FOREST;
            case "desert" -> KIND_DESERT;
            default -> KIND_PLAINS;
        };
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
     * V5 hybrid smooth continuous biome resolver driven by {@link HybridTerrainV5Config}.
     * Evaluates pre-river elevation so river carving never induces biome stripes across lowlands,
     * and applies the targeted elevated-ocean guard ({@code elev >= 72.0 -> +2.0}) without touching
     * legitimate sea-level ocean or coastal columns.
     */
    public Biome getBiomeV5(int wx, int wz, int preRiverElev, double regionalMassif, ClimateParameters climate) {
        HybridTerrainV5Config cfg = (v5Config != null) ? v5Config : HybridTerrainV5Config.CAL_FINAL_UPL;
        HybridTerrainV5Config.BiomeScoringConfig bs = cfg.biomes();
        double effTemp = computeEffectiveTemperature(climate, preRiverElev);
        double moist = climate.moisture();
        double cont = climate.continentalness();
        double elev = preRiverElev;

        Biome[] biomes = (cachedBiomes != null) ? cachedBiomes : registry.getAll().toArray(new Biome[0]);
        Biome best = registry.getDefaultBiome();
        double bestScore = Double.MAX_VALUE;

        for (int i = 0; i < biomes.length; i++) {
            byte kind;
            double dt, dm, dc;
            if (cachedKinds != null) {
                kind = cachedKinds[i];
                dt = effTemp - cachedTargetT[i];
                dm = moist - cachedTargetM[i];
                dc = cont - cachedTargetC[i];
            } else {
                Biome b = biomes[i];
                kind = classifyKind(b.getId());
                double tc = (kind == KIND_OCEAN) ? cfg.terrain().oceanTargetContinentalness() : b.getTargetContinentalness();
                dt = effTemp - b.getTargetTemperature();
                dm = moist - b.getTargetMoisture();
                dc = cont - tc;
            }

            double score = dt * dt + dm * dm + dc * dc;
            switch (kind) {
                case KIND_OCEAN -> {
                    HybridTerrainV5Config.OceanScoring o = bs.ocean();
                    double subMask = 1.0 - smoothstep(o.submergeStartY(), o.submergeEndY(), elev);
                    double contMask = 1.0 - smoothstep(o.contLow(), o.contHigh(), cont);
                    score += lerp(o.penalty(), o.bonus(), subMask * (0.65 + 0.35 * contMask));
                    if (elev <= o.deepSubmergeMaxY() && cont < o.deepSubmergeMaxCont()) {
                        score += o.deepSubmergeBonus();
                    }
                    if (elev >= o.elevatedCutoffY()) {
                        score += o.elevatedPenalty();
                    }
                }
                case KIND_DRIFTCOAST -> {
                    HybridTerrainV5Config.DriftcoastScoring d = bs.driftcoast();
                    if (elev <= d.submergedMaxY()) {
                        score += d.submergedPenalty();
                    } else {
                        double cIn = smoothstep(d.contLow0(), d.contLow1(), cont)
                            * (1.0 - smoothstep(d.contHigh0(), d.contHigh1(), cont));
                        double eIn = 1.0 - smoothstep(d.elev0(), d.elev1(), elev);
                        score += lerp(d.penalty(), d.bonus(), cIn * eIn);
                    }
                }
                case KIND_MOUNTAINS -> {
                    HybridTerrainV5Config.MountainScoring mt = bs.mountains();
                    double eAff = smoothstep(mt.elev0(), mt.elev1(), elev);
                    double mAff = smoothstep(mt.massif0(), mt.massif1(), regionalMassif)
                        * smoothstep(mt.massifElev0(), mt.massifElev1(), elev);
                    score += lerp(mt.penalty(), mt.bonus(), Math.max(eAff, mAff));
                }
                case KIND_MIRROR_TARN -> {
                    HybridTerrainV5Config.MirrorTarnScoring t = bs.mirrorTarn();
                    double cold = 1.0 - smoothstep(t.temp0(), t.temp1(), effTemp);
                    double wet = smoothstep(t.moist0(), t.moist1(), moist);
                    double high = smoothstep(t.elevLow0(), t.elevLow1(), elev)
                        * (1.0 - smoothstep(t.elevHigh0(), t.elevHigh1(), elev));
                    double massif = smoothstep(t.massif0(), t.massif1(), regionalMassif);
                    score += lerp(t.penalty(), t.bonus(), cold * wet * high * (t.massifBaseWeight() + t.massifFactorWeight() * massif));
                }
                case KIND_STATIC_MOOR -> {
                    HybridTerrainV5Config.StaticMoorScoring sm = bs.staticMoor();
                    double band = smoothstep(sm.elevLow0(), sm.elevLow1(), elev)
                        * (1.0 - smoothstep(sm.elevHigh0(), sm.elevHigh1(), elev));
                    double cool = 1.0 - smoothstep(sm.temp0(), sm.temp1(), effTemp);
                    double damp = smoothstep(sm.moist0(), sm.moist1(), moist);
                    score += lerp(sm.penalty(), sm.bonus(), band * cool * damp);
                }
                case KIND_STORMWOOD -> {
                    HybridTerrainV5Config.StormwoodScoring sw = bs.stormwood();
                    double damp = smoothstep(sw.moist0(), sw.moist1(), moist);
                    double cool = 1.0 - smoothstep(sw.temp0(), sw.temp1(), effTemp);
                    double band = smoothstep(sw.elevLow0(), sw.elevLow1(), elev)
                        * (1.0 - smoothstep(sw.elevHigh0(), sw.elevHigh1(), elev));
                    score += lerp(sw.penalty(), sw.bonus(), damp * cool * band);
                }
                case KIND_LANTERN_VALLEY -> {
                    HybridTerrainV5Config.LanternValleyScoring lv = bs.lanternValley();
                    double warm = smoothstep(lv.temp0(), lv.temp1(), effTemp);
                    double damp = smoothstep(lv.moist0(), lv.moist1(), moist);
                    double band = smoothstep(lv.elevLow0(), lv.elevLow1(), elev)
                        * (1.0 - smoothstep(lv.elevHigh0(), lv.elevHigh1(), elev));
                    score += lerp(lv.penalty(), lv.bonus(), warm * damp * band);
                }
                case KIND_FOREST -> {
                    HybridTerrainV5Config.ForestScoring f = bs.forest();
                    double damp = smoothstep(f.moist0(), f.moist1(), moist);
                    double mild = smoothstep(f.temp0(), f.temp1(), effTemp);
                    double band = smoothstep(f.elevLow0(), f.elevLow1(), elev)
                        * (1.0 - smoothstep(f.elevHigh0(), f.elevHigh1(), elev));
                    score += lerp(f.penalty(), f.bonus(), damp * mild * band);
                }
                case KIND_DESERT -> {
                    HybridTerrainV5Config.DesertScoring ds = bs.desert();
                    double hot = smoothstep(ds.temp0(), ds.temp1(), effTemp);
                    double dry = 1.0 - smoothstep(ds.moist0(), ds.moist1(), moist);
                    double low = 1.0 - smoothstep(ds.elev0(), ds.elev1(), elev);
                    score += lerp(ds.penalty(), ds.bonus(), hot * dry * low);
                }
                default -> {
                    HybridTerrainV5Config.PlainsScoring pl = bs.plains();
                    score += smoothstep(pl.elev0(), pl.elev1(), elev) * pl.highElevPenalty();
                }
            }

            if (score < bestScore) {
                bestScore = score;
                best = biomes[i];
            }
        }
        return best;
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        double t = (x - edge0) / (edge1 - edge0);
        if (t < 0.0) return 0.0;
        if (t > 1.0) return 1.0;
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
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
        if (cachedBiomes != null) {
            double totalWeight = 0.0;
            double blendedBase = 0.0;
            double blendedVar = 0.0;
            double blendedRough = 0.0;
            Biome primaryBiome = registry.getDefaultBiome();
            double minDistance = Double.MAX_VALUE;
            final double EPSILON = 0.001;

            for (int i = 0; i < cachedBiomes.length; i++) {
                double distSq = climate.distanceSquared(cachedTargetT[i], cachedTargetM[i], cachedTargetC[i]);
                if (distSq < minDistance) {
                    minDistance = distSq;
                    primaryBiome = cachedBiomes[i];
                }
                double d = distSq + EPSILON;
                double weight = 1.0 / (d * d);
                totalWeight += weight;
                blendedBase += cachedBaseH[i] * weight;
                blendedVar += cachedVarH[i] * weight;
                blendedRough += cachedRough[i] * weight;
            }
            if (totalWeight > 0.0) {
                return new BlendedTerrainParams(
                    blendedBase / totalWeight, blendedVar / totalWeight, blendedRough / totalWeight, primaryBiome
                );
            }
            return new BlendedTerrainParams(
                primaryBiome.getBaseHeight(), primaryBiome.getHeightVariation(), primaryBiome.getRoughness(), primaryBiome
            );
        }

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

