package com.mcjournal.world.biome;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.terrain.GeographyBiomeV6Config;
import com.mcjournal.world.terrain.GeographyBiomeV6Config.BiomeScoringWeights;
import com.mcjournal.world.terrain.HybridTerrainV5Config;
import com.mcjournal.world.terrain.WorldGeographyField;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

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
    private final GeographyBiomeV6Config v6Config;
    private final Biome[] cachedBiomes;
    private final Map<String, Integer> v6IndexById;
    private final byte[] cachedKinds;
    private final double[] cachedTargetT;
    private final double[] cachedTargetM;
    private final double[] cachedTargetC;
    private final double[] cachedBaseH;
    private final double[] cachedVarH;
    private final double[] cachedRough;

    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler) {
        this(registry, climateSampler, null, null);
    }

    /**
     * Creates a biome sampler optionally configured with V5 smooth continuous scoring.
     * When {@code v5Config} is {@code null}, all V1–V4 scoring paths stay bit-identical.
     */
    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler, HybridTerrainV5Config v5Config) {
        this(registry, climateSampler, v5Config, null);
    }

    /**
     * Creates a biome sampler supporting V5 and optional V6 geography-coupled scoring.
     * When {@code v6Config} is {@code null}, V1–V5 behavior is untouched.
     */
    public BiomeSampler(BiomeRegistry registry, ClimateSampler climateSampler,
                        HybridTerrainV5Config v5Config, GeographyBiomeV6Config v6Config) {
        this.registry = (registry != null) ? registry : BiomeRegistry.createDefaultRegistry();
        this.climateSampler = climateSampler;
        this.v5Config = v5Config;
        this.v6Config = v6Config;

        if (v5Config != null || v6Config != null) {
            Biome[] list = this.registry.getAll().toArray(new Biome[0]);
            int n = list.length;
            this.cachedBiomes = list;
            this.v6IndexById = (v6Config != null) ? new HashMap<>(n * 2) : null;
            this.cachedKinds = new byte[n];
            this.cachedTargetT = new double[n];
            this.cachedTargetM = new double[n];
            this.cachedTargetC = new double[n];
            this.cachedBaseH = new double[n];
            this.cachedVarH = new double[n];
            this.cachedRough = new double[n];
            double oceanTargetCont = (v5Config != null)
                ? v5Config.terrain().oceanTargetContinentalness() : -0.58;
            for (int i = 0; i < n; i++) {
                Biome b = list[i];
                if (this.v6IndexById != null) {
                    this.v6IndexById.put(b.getId(), i);
                }
                byte kind = classifyKind(b.getId());
                cachedKinds[i] = kind;
                cachedTargetT[i] = b.getTargetTemperature();
                cachedTargetM[i] = b.getTargetMoisture();
                cachedTargetC[i] = (kind == KIND_OCEAN) ? oceanTargetCont : b.getTargetContinentalness();
                cachedBaseH[i] = b.getBaseHeight();
                cachedVarH[i] = b.getHeightVariation();
                cachedRough[i] = b.getRoughness();
            }
            if (v6Config != null) {
                if (n != GeographyBiomeV6Config.CANONICAL_BIOME_IDS.size()) {
                    throw new IllegalArgumentException(
                        "V6 biome registry must contain exactly "
                            + GeographyBiomeV6Config.CANONICAL_BIOME_IDS.size() + " biomes, got: " + n
                    );
                }
                for (int i = 0; i < n; i++) {
                    String expected = GeographyBiomeV6Config.CANONICAL_BIOME_IDS.get(i);
                    if (!expected.equals(list[i].getId())) {
                        throw new IllegalArgumentException(
                            "V6 canonical registry mismatch at index " + i + ": expected '"
                                + expected + "', got '" + list[i].getId() + "'"
                        );
                    }
                }
            }
        } else {
            this.cachedBiomes = null;
            this.v6IndexById = null;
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

    // =========================================================================
    // E5.4 Stage 4: V6 Two-Phase Geography-Coupled Scoring & Softmax Helpers
    // =========================================================================

    public static final double V6_TIE_EPSILON = 1e-12;
    public static final double V6_MAX_SOFTMAX_EXPONENT = 700.0;

    public static double clamp01(double x) {
        return x <= 0.0 ? 0.0 : (x >= 1.0 ? 1.0 : x);
    }

    public static double smoothstepChecked(double edge0, double edge1, double x) {
        if (edge0 >= edge1) {
            throw new IllegalArgumentException(
                "smoothstep requires edge0 < edge1, got " + edge0 + " >= " + edge1
            );
        }
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    public static double invSmoothstep(double edge0, double edge1, double x) {
        return 1.0 - smoothstepChecked(edge0, edge1, x);
    }

    public static double bandPenalty(double x, double lo, double hi, double falloff) {
        if (lo > hi || falloff <= 0.0) {
            throw new IllegalArgumentException("Invalid bandPenalty params: lo=" + lo + " hi=" + hi + " falloff=" + falloff);
        }
        if (x < lo) return clamp01((lo - x) / falloff);
        if (x > hi) return clamp01((x - hi) / falloff);
        return 0.0;
    }

    public GeographyBiomeV6Config getV6Config() {
        return v6Config;
    }

    public int indexOf(Biome biome) {
        if (biome == null) return -1;
        if (v6IndexById != null) {
            Integer idx = v6IndexById.get(biome.getId());
            return (idx != null) ? idx : -1;
        }
        int i = 0;
        for (Biome b : registry.getAll()) {
            if (b.getId().equals(biome.getId())) return i;
            i++;
        }
        return -1;
    }

    public Biome getV6BiomeAt(int index) {
        return cachedBiomes[index];
    }

    /**
     * Evaluates all 10 V6 biome scores into {@code outScores} (lower = better).
     * Phase A hard eligibility gates assign {@link Double#POSITIVE_INFINITY} on failure.
     * Phase B retains exact <strong>unclamped</strong> finite {@code rawScore} values so
     * negative-score ties are never masked by clamping to {@code 0.0}.
     *
     * <p>Geography interpolation invariant: marine classification uses {@code geo.flags()}
     * strictly — never {@code geo.distQualifyingOcean()}.</p>
     */
    public void evaluateV6Scores(double preRiverY, double regionalMassif, ClimateParameters climate,
                                 WorldGeographyField.GeographySample geo, double[] outScores) {
        GeographyBiomeV6Config cfg = (v6Config != null) ? v6Config : GeographyBiomeV6Config.DEFAULT;
        if (outScores == null || outScores.length != 10) {
            throw new IllegalArgumentException("outScores must have length 10");
        }
        double sea = TerrainGenerator.SEA_LEVEL;
        double effTemp = computeEffectiveTemperature(climate, (int) Math.round(preRiverY));
        double moist = climate.moisture();
        double cont = climate.continentalness();

        // Flags alone determine marine classification (never distQualifyingOcean!)
        boolean isQualifyingMarine = geo.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK);
        boolean effectiveMarine = isQualifyingMarine && preRiverY <= sea;
        boolean isInlandSubmerged = !isQualifyingMarine && preRiverY <= sea;
        boolean edgeWall = geo.hasFlag(WorldGeographyField.FLAG_EDGE_WALL);
        boolean valleyFlag = geo.hasFlag(WorldGeographyField.FLAG_VALLEY_SHELTERED);
        boolean alpineCoherent = geo.hasFlag(WorldGeographyField.FLAG_ALPINE_BASIN_COHERENT);

        double dQ = geo.distQualifyingOcean();
        double slp = geo.slope();
        double tpi30 = geo.tpi30();
        double tpi60 = geo.tpi60();
        double rel60 = geo.relief60();
        double valD = geo.valleyDepth();
        double ridge = geo.ridgeConvexity();
        double shoreCont = geo.shoreContinuity();
        double dd = geo.depressionDepth();
        double r10 = geo.riseDirs10_60();

        for (int b = 0; b < 10; b++) {
            boolean eligible = switch (b) {
                case 0 -> !effectiveMarine && preRiverY <= 125.0; // plains (guaranteed dry/inland-submerged fallback)
                case 1 -> !effectiveMarine && preRiverY <= 118.0 && moist >= -0.05; // forest
                case 2 -> !effectiveMarine && preRiverY >= 82.0; // mountains (guaranteed high-elev fallback)
                case 3 -> !effectiveMarine && preRiverY >= 63.0 && preRiverY <= 112.0 && moist <= 0.05; // desert
                case 4 -> effectiveMarine; // ocean (strictly qualifying marine <= 62)
                case 5 -> !effectiveMarine && preRiverY >= 63.0 && preRiverY <= 76.0
                    && dQ > 0.0 && dQ <= 80.0 && slp <= 0.55; // driftcoast
                case 6 -> !effectiveMarine && !edgeWall && preRiverY <= 118.0
                    && moist >= 0.0 && slp <= 0.50; // static_moor
                case 7 -> !effectiveMarine && preRiverY >= 70.0 && preRiverY <= 122.0
                    && moist >= 0.15 && effTemp <= 0.10; // stormwood
                case 8 -> !effectiveMarine && !edgeWall && preRiverY <= 115.0
                    && (valleyFlag || (tpi60 <= -1.0 && rel60 >= 12.0 && r10 >= 4.0)); // lantern_valley
                case 9 -> !effectiveMarine && alpineCoherent && effTemp <= -0.05 && slp <= 0.70; // mirror_tarn
                default -> false;
            };

            if (!eligible) {
                outScores[b] = Double.POSITIVE_INFINITY;
                continue;
            }
            if (b == 4) {
                outScores[4] = 0.0; // ocean is sole eligible winner when effectiveMarine is true
                continue;
            }

            BiomeScoringWeights w = cfg.weightsForIndex(b);
            double dt = effTemp - cachedTargetT[b];
            double dm = moist - cachedTargetM[b];
            double dc = cont - cachedTargetC[b];
            double climTerm = dt * dt * 1.0 + dm * dm * 1.0 + dc * dc * (1.5 * w.contScale());

            double elevNorm = 0.0;
            double geoNorm = 0.0;
            double bonusNorm = 0.0;
            switch (b) {
                case 0 -> { // plains
                    elevNorm = bandPenalty(preRiverY, 63.0, 92.0, 24.0);
                    geoNorm = isInlandSubmerged ? 0.35 : 0.0;
                }
                case 1 -> { // forest
                    elevNorm = bandPenalty(preRiverY, 63.0, 98.0, 20.0);
                    geoNorm = smoothstepChecked(0.35, 0.65, slp);
                    bonusNorm = invSmoothstep(0.25, 0.55, slp) * invSmoothstep(88.0, 112.0, preRiverY);
                }
                case 2 -> { // mountains
                    elevNorm = invSmoothstep(88.0, 126.0, preRiverY);
                    bonusNorm = 0.50 * smoothstepChecked(96.0, 126.0, preRiverY)
                        + 0.30 * clamp01(regionalMassif)
                        + 0.20 * ridge;
                }
                case 3 -> { // desert
                    elevNorm = bandPenalty(preRiverY, 63.0, 92.0, 20.0);
                    geoNorm = smoothstepChecked(0.30, 0.65, slp);
                    bonusNorm = invSmoothstep(-0.55, -0.10, moist);
                }
                case 5 -> { // driftcoast
                    elevNorm = bandPenalty(preRiverY, 63.0, 70.0, 6.0);
                    geoNorm = smoothstepChecked(0.30, 0.55, slp);
                    bonusNorm = 0.70 * invSmoothstep(10.0, 80.0, dQ) + 0.30 * shoreCont;
                }
                case 6 -> { // static_moor
                    elevNorm = bandPenalty(preRiverY, 66.0, 112.0, 18.0);
                    geoNorm = 0.55 * smoothstepChecked(0.20, 0.50, slp) + 0.45 * ridge;
                    bonusNorm = invSmoothstep(0.0, 2.0, tpi30);
                }
                case 7 -> { // stormwood
                    elevNorm = bandPenalty(preRiverY, 78.0, 118.0, 14.0);
                    bonusNorm = 0.55 * clamp01(regionalMassif) + 0.45 * smoothstepChecked(10.0, 32.0, rel60);
                }
                case 8 -> { // lantern_valley
                    elevNorm = bandPenalty(preRiverY, 63.0, 102.0, 14.0);
                    bonusNorm = 0.40 * smoothstepChecked(1.0, 6.0, -tpi60)
                        + 0.30 * clamp01(valD / 8.0)
                        + 0.30 * (r10 / 8.0);
                }
                case 9 -> { // mirror_tarn
                    bonusNorm = 0.60 * smoothstepChecked(1.5, 8.0, dd)
                        + 0.40 * smoothstepChecked(1.0, 5.0, -tpi30);
                }
                default -> {}
            }

            double rawBonus = w.wBonus() * bonusNorm;
            double totalBonus = Math.min(w.maxTotalBonus(), Math.max(0.0, rawBonus));
            // Retain exact unclamped raw score so pre-clamp differences are never masked!
            double rawScore = w.wClim() * climTerm + w.wElev() * elevNorm + w.wGeo() * geoNorm - totalBonus;
            if (Double.isNaN(rawScore)) {
                throw new IllegalStateException("NaN V6 biome score computed for index " + b);
            }
            outScores[b] = rawScore;
        }
    }

    /**
     * Selects the winning biome index using {@link #V6_TIE_EPSILON} and lower canonical index tie-break.
     * Throws {@link IllegalStateException} if no finite score exists or any score is {@code NaN}.
     */
    public static int selectMinScoreIndex(double[] scores) {
        if (scores == null || scores.length != GeographyBiomeV6Config.CANONICAL_BIOME_IDS.size()) {
            throw new IllegalArgumentException(
                "scores must be non-null with length " + GeographyBiomeV6Config.CANONICAL_BIOME_IDS.size()
            );
        }
        int bestIdx = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int b = 0; b < scores.length; b++) {
            double s = scores[b];
            if (Double.isNaN(s) || s == Double.NEGATIVE_INFINITY) {
                throw new IllegalArgumentException("Invalid score " + s + " at biome index " + b);
            }
            if (Double.isFinite(s) && (bestIdx == -1 || s < bestScore - V6_TIE_EPSILON)) {
                bestScore = s;
                bestIdx = b;
            }
        }
        if (bestIdx < 0) {
            throw new IllegalStateException("Zero eligible finite V6 biomes found");
        }
        return bestIdx;
    }

    /**
     * Converts unclamped finite scores into softmax visual weights anchored at {@code scores[selectedIdx]},
     * guaranteeing {@link #argmaxFirst(float[])} equals {@code selectedIdx} even on near-ties
     * and float32-indistinguishable margins in either canonical-index order.
     *
     * <p>Input domain: finite scores (including negative) and {@link Double#POSITIVE_INFINITY}
     * (ineligible biomes) are permitted; {@code NaN}, {@link Double#NEGATIVE_INFINITY}, {@code null},
     * wrong lengths, out-of-bounds/non-finite {@code selectedIdx}, and invalid {@code tau} throw
     * {@link IllegalArgumentException}.</p>
     */
    public static void scoresToSoftmaxWeights(double[] scores, int selectedIdx, double tau, float[] outWeights) {
        int expectedLen = GeographyBiomeV6Config.CANONICAL_BIOME_IDS.size();
        if (scores == null || scores.length != expectedLen) {
            throw new IllegalArgumentException("scores must be non-null with length " + expectedLen);
        }
        if (outWeights == null || outWeights.length != expectedLen) {
            throw new IllegalArgumentException("outWeights must be non-null with length " + expectedLen);
        }
        if (selectedIdx < 0 || selectedIdx >= expectedLen) {
            throw new IllegalArgumentException("selectedIdx out of bounds: " + selectedIdx);
        }
        if (tau <= 0.0 || !Double.isFinite(tau)) {
            throw new IllegalArgumentException("tau must be finite and > 0, got " + tau);
        }
        double sRef = scores[selectedIdx];
        if (!Double.isFinite(sRef)) {
            throw new IllegalArgumentException("Selected biome score must be finite at index " + selectedIdx);
        }
        double[] u = new double[scores.length];
        double z = 0.0;
        for (int b = 0; b < scores.length; b++) {
            double s = scores[b];
            if (Double.isNaN(s) || s == Double.NEGATIVE_INFINITY) {
                throw new IllegalArgumentException("Invalid score " + s + " at biome index " + b);
            }
            if (s == Double.POSITIVE_INFINITY) {
                u[b] = 0.0;
                continue;
            }
            // Anchor to selectedIdx so near-ties within 1e-12 never outrank the selected biome
            double delta = Math.max(0.0, s - sRef);
            double w = Math.exp(-Math.min(delta / tau, V6_MAX_SOFTMAX_EXPONENT));
            u[b] = w;
            z += w;
        }
        double invZ = 1.0 / z;
        for (int b = 0; b < scores.length; b++) {
            outWeights[b] = (float) (u[b] * invZ);
        }
        // 1-ULP float32 tie guard: ensures argmaxFirst(outWeights) == selectedIdx strictly
        int argmax = argmaxFirst(outWeights);
        if (argmax != selectedIdx) {
            float leader = outWeights[argmax];
            float eps = Math.ulp(leader);
            outWeights[selectedIdx] = leader + eps;
            outWeights[argmax] = Math.max(0.0f, leader - eps);
        }
    }

    public static int argmaxFirst(float[] weights) {
        int bestIdx = 0;
        float bestW = weights[0];
        for (int i = 1; i < weights.length; i++) {
            if (weights[i] > bestW) {
                bestW = weights[i];
                bestIdx = i;
            }
        }
        return bestIdx;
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

