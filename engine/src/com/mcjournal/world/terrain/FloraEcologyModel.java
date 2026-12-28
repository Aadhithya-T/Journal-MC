package com.mcjournal.world.terrain;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.Blocks;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.ClimateParameters;

import java.util.List;
import java.util.Objects;

/**
 * Pure-domain, thread-safe ecological flora and altitude-aware vegetation model (E4).
 *
 * <p>Immutable and free of mutable state after construction. All calculations are
 * deterministic functions of world coordinates, world seed, climate, biome, elevation,
 * slope, surface material, and regional terrain metrics — strictly independent of chunk
 * origin, loading sequence, and generation thread scheduling.</p>
 *
 * <p>Provides both structured diagnostic record methods (for tests and inspection) and
 * primitive-parameter hot-loop overloads that perform zero heap allocations during
 * per-column or per-tree world generation.</p>
 *
 * <p>Note: E4 Phase 1 introduces this model standalone without wiring it into
 * {@code TerrainGenerator}; V1, V2, and V3 output remains unchanged.</p>
 */
public final class FloraEcologyModel {

    /**
     * Pure-domain surface material classification decoupled from raw state IDs and rendering.
     */
    public enum SurfaceMaterial {
        GRASS,
        DIRT,
        MOSS,
        COARSE_DIRT,
        SAND,
        GRAVEL,
        ROCK,
        SNOW,
        PACKED_ICE,
        WATER,
        OTHER;

        public boolean isRichSoil() {
            return this == GRASS || this == DIRT || this == MOSS;
        }

        public boolean isHostileToVegetation() {
            return this == SNOW || this == PACKED_ICE || this == WATER
                || this == ROCK || this == GRAVEL || this == OTHER;
        }
    }

    /**
     * Tunable parameters controlling E3-aligned alpine surface bands and dynamic treeline.
     *
     * <p>Intended ranges:</p>
     * <ul>
     *   <li>{@code seaLevel}: [0, 128] (engine standard 62)</li>
     *   <li>{@code baseTreeLine}: [100.0, 160.0]</li>
     *   <li>{@code minTreeLine}: [72.0, 130.0] (&lt;= {@code maxTreeLine})</li>
     *   <li>{@code maxTreeLine}: [110.0, 190.0]</li>
     *   <li>{@code treeLineWarpScale}: [0.0, 2.0]</li>
     *   <li>{@code treeLineTempScale}: [0.0, 40.0]</li>
     *   <li>{@code treeLineMoistureScale}: [0.0, 20.0]</li>
     *   <li>{@code treeLineSnowClearance}: [4.0, 32.0]</li>
     *   <li>{@code treeLineTaperWidth}: [8.0, 48.0] (&gt; 0)</li>
     *   <li>{@code baseRockLine}: [90.0, 145.0]</li>
     *   <li>{@code rockLineTempScale}: [0.0, 30.0]</li>
     *   <li>{@code screeWidth}: [4.0, 32.0] (&gt;= 0)</li>
     *   <li>{@code baseSnowLine}: [120.0, 200.0]</li>
     *   <li>{@code snowLineWarpScale}: [0.0, 2.5]</li>
     *   <li>{@code snowLineTempScale}: [0.0, 45.0]</li>
     *   <li>{@code bandWarpFrequency}: [0.008, 0.06] (&gt; 0)</li>
     *   <li>{@code bandWarpAmplitude}: [0.0, 24.0] (&gt;= 0)</li>
     * </ul>
     */
    public record TreelineParams(
        int seaLevel,
        double baseTreeLine,
        double minTreeLine,
        double maxTreeLine,
        double treeLineWarpScale,
        double treeLineTempScale,
        double treeLineMoistureScale,
        double treeLineSnowClearance,
        double treeLineTaperWidth,
        double baseRockLine,
        double rockLineTempScale,
        double screeWidth,
        double baseSnowLine,
        double snowLineWarpScale,
        double snowLineTempScale,
        double bandWarpFrequency,
        double bandWarpAmplitude
    ) {
        public static final TreelineParams DEFAULT = new TreelineParams(
            62,
            128.0,
            98.0,
            146.0,
            0.9,
            18.0,
            6.0,
            14.0,
            24.0,
            114.0,
            14.0,
            16.0,
            158.0,
            1.1,
            22.0,
            0.024,
            10.0
        );

        public TreelineParams {
            if (seaLevel < 0 || seaLevel > 255) {
                throw new IllegalArgumentException("seaLevel must be in [0, 255], got: " + seaLevel);
            }
            requireFinite("baseTreeLine", baseTreeLine);
            requireFinite("minTreeLine", minTreeLine);
            requireFinite("maxTreeLine", maxTreeLine);
            if (minTreeLine > maxTreeLine) {
                throw new IllegalArgumentException("minTreeLine (" + minTreeLine + ") must be <= maxTreeLine (" + maxTreeLine + ")");
            }
            requireNonNegativeFinite("treeLineWarpScale", treeLineWarpScale);
            requireNonNegativeFinite("treeLineTempScale", treeLineTempScale);
            requireNonNegativeFinite("treeLineMoistureScale", treeLineMoistureScale);
            requireNonNegativeFinite("treeLineSnowClearance", treeLineSnowClearance);
            requirePositiveFinite("treeLineTaperWidth", treeLineTaperWidth);
            requireFinite("baseRockLine", baseRockLine);
            requireNonNegativeFinite("rockLineTempScale", rockLineTempScale);
            requireNonNegativeFinite("screeWidth", screeWidth);
            requireFinite("baseSnowLine", baseSnowLine);
            requireNonNegativeFinite("snowLineWarpScale", snowLineWarpScale);
            requireNonNegativeFinite("snowLineTempScale", snowLineTempScale);
            requirePositiveFinite("bandWarpFrequency", bandWarpFrequency);
            requireNonNegativeFinite("bandWarpAmplitude", bandWarpAmplitude);
        }
    }

    /**
     * Tunable per-species altitude suitability envelopes.
     *
     * <p>Intended ranges:</p>
     * <ul>
     *   <li>{@code darkOakFullMaxY}: [70.0, 105.0], {@code darkOakZeroMaxY}: [80.0, 120.0]</li>
     *   <li>{@code oakFullMaxY}: [80.0, 115.0], {@code oakZeroMaxY}: [90.0, 130.0]</li>
     *   <li>{@code birchFullMaxY}: [85.0, 125.0], {@code birchZeroMaxY}: [95.0, 140.0]</li>
     *   <li>{@code spruceMinPreferredY}: [64.0, 100.0]</li>
     *   <li>{@code spruceLowlandFactor}: [0.0, 1.0]</li>
     * </ul>
     */
    public record SpeciesAltitudeParams(
        double darkOakFullMaxY,
        double darkOakZeroMaxY,
        double oakFullMaxY,
        double oakZeroMaxY,
        double birchFullMaxY,
        double birchZeroMaxY,
        double spruceMinPreferredY,
        double spruceLowlandFactor
    ) {
        public static final SpeciesAltitudeParams DEFAULT = new SpeciesAltitudeParams(
            90.0, 104.0,
            98.0, 114.0,
            106.0, 122.0,
            78.0, 0.55
        );

        public SpeciesAltitudeParams {
            requireOrderedRange("darkOak", darkOakFullMaxY, darkOakZeroMaxY);
            requireOrderedRange("oak", oakFullMaxY, oakZeroMaxY);
            requireOrderedRange("birch", birchFullMaxY, birchZeroMaxY);
            requireFinite("spruceMinPreferredY", spruceMinPreferredY);
            requireUnitInterval("spruceLowlandFactor", spruceLowlandFactor);
        }
    }

    /**
     * Tunable surface, slope, coastal, scree, and riverbank suitability constraints.
     *
     * <p>Intended ranges:</p>
     * <ul>
     *   <li>{@code minTreeSeaClearance}: [2, 8] blocks above sea level</li>
     *   <li>{@code coastSandExtraClearance}: [0, 8] extra blocks above {@code minTreeSeaClearance}</li>
     *   <li>{@code maxSingleTreeSlope}: [0, 4]</li>
     *   <li>{@code maxDarkOakSlope}: [0, 3]</li>
     *   <li>{@code maxFloraSlope}: [0, 3]</li>
     *   <li>{@code steepSingleTreeFactor}: [0.0, 1.0] applied at slope == {@code maxSingleTreeSlope} (when &gt;= 2)</li>
     *   <li>{@code screeSpruceMultiplier}: [0.0, 1.0]</li>
     *   <li>{@code coastSandTreeMultiplier}: [0.0, 1.0]</li>
     *   <li>{@code riverBankDampThreshold}: [0.0, 1.0]</li>
     *   <li>{@code riverBankMinFactor}: [0.0, 1.0]</li>
     * </ul>
     */
    public record SurfaceSlopeParams(
        int minTreeSeaClearance,
        int coastSandExtraClearance,
        int maxSingleTreeSlope,
        int maxDarkOakSlope,
        int maxFloraSlope,
        double steepSingleTreeFactor,
        double screeSpruceMultiplier,
        double coastSandTreeMultiplier,
        double riverBankDampThreshold,
        double riverBankMinFactor
    ) {
        public static final SurfaceSlopeParams DEFAULT = new SurfaceSlopeParams(
            3,
            2,
            2,
            1,
            1,
            0.72,
            0.25,
            0.35,
            0.35,
            0.25
        );

        public SurfaceSlopeParams {
            if (minTreeSeaClearance < 0 || minTreeSeaClearance > 32) {
                throw new IllegalArgumentException("minTreeSeaClearance must be in [0, 32], got: " + minTreeSeaClearance);
            }
            if (coastSandExtraClearance < 0 || coastSandExtraClearance > 32) {
                throw new IllegalArgumentException("coastSandExtraClearance must be in [0, 32], got: " + coastSandExtraClearance);
            }
            if (maxSingleTreeSlope < 0 || maxSingleTreeSlope > 16) {
                throw new IllegalArgumentException("maxSingleTreeSlope must be in [0, 16], got: " + maxSingleTreeSlope);
            }
            if (maxDarkOakSlope < 0 || maxDarkOakSlope > 16) {
                throw new IllegalArgumentException("maxDarkOakSlope must be in [0, 16], got: " + maxDarkOakSlope);
            }
            if (maxFloraSlope < 0 || maxFloraSlope > 16) {
                throw new IllegalArgumentException("maxFloraSlope must be in [0, 16], got: " + maxFloraSlope);
            }
            requireUnitInterval("steepSingleTreeFactor", steepSingleTreeFactor);
            requireUnitInterval("screeSpruceMultiplier", screeSpruceMultiplier);
            requireUnitInterval("coastSandTreeMultiplier", coastSandTreeMultiplier);
            requireUnitInterval("riverBankDampThreshold", riverBankDampThreshold);
            requireUnitInterval("riverBankMinFactor", riverBankMinFactor);
        }
    }

    /**
     * Tunable domain-warped forest macro-density and irregular clearing parameters.
     *
     * <p>Intended ranges:</p>
     * <ul>
     *   <li>{@code macroFrequency}: [0.002, 0.015] (~180-block wavelength at 0.0055)</li>
     *   <li>{@code macroWarpFrequency}: [0.001, 0.01]</li>
     *   <li>{@code macroWarpAmplitude}: [0.0, 96.0]</li>
     *   <li>{@code macroMinMultiplier}: [0.0, 1.0] (&lt;= {@code macroMaxMultiplier})</li>
     *   <li>{@code macroMaxMultiplier}: [1.0, 2.0]</li>
     *   <li>{@code clearingFrequency}: [0.005, 0.04] (~62-block wavelength at 0.016)</li>
     *   <li>{@code clearingWarpFrequency}: [0.002, 0.025]</li>
     *   <li>{@code clearingWarpAmplitude}: [0.0, 48.0]</li>
     *   <li>{@code clearingFeatherWidth}: [0.02, 0.5] (&gt; 0)</li>
     *   <li>{@code valleyMeadowBoost}: [0.0, 0.5]</li>
     *   <li>{@code defaultClearingThreshold}: [0.0, 1.0]</li>
     * </ul>
     */
    public record DensityClearingParams(
        double macroFrequency,
        double macroWarpFrequency,
        double macroWarpAmplitude,
        double macroMinMultiplier,
        double macroMaxMultiplier,
        double clearingFrequency,
        double clearingWarpFrequency,
        double clearingWarpAmplitude,
        double clearingFeatherWidth,
        double valleyMeadowBoost,
        double defaultClearingThreshold
    ) {
        public static final DensityClearingParams DEFAULT = new DensityClearingParams(
            0.0055,
            0.0032,
            38.0,
            0.45,
            1.25,
            0.016,
            0.009,
            16.0,
            0.18,
            0.22,
            0.36
        );

        public DensityClearingParams {
            requirePositiveFinite("macroFrequency", macroFrequency);
            requirePositiveFinite("macroWarpFrequency", macroWarpFrequency);
            requireNonNegativeFinite("macroWarpAmplitude", macroWarpAmplitude);
            requireNonNegativeFinite("macroMinMultiplier", macroMinMultiplier);
            requireNonNegativeFinite("macroMaxMultiplier", macroMaxMultiplier);
            if (macroMinMultiplier > macroMaxMultiplier) {
                throw new IllegalArgumentException(
                    "macroMinMultiplier (" + macroMinMultiplier + ") must be <= macroMaxMultiplier (" + macroMaxMultiplier + ")");
            }
            requirePositiveFinite("clearingFrequency", clearingFrequency);
            requirePositiveFinite("clearingWarpFrequency", clearingWarpFrequency);
            requireNonNegativeFinite("clearingWarpAmplitude", clearingWarpAmplitude);
            requirePositiveFinite("clearingFeatherWidth", clearingFeatherWidth);
            requireNonNegativeFinite("valleyMeadowBoost", valleyMeadowBoost);
            requireUnitInterval("defaultClearingThreshold", defaultClearingThreshold);
        }

        /**
         * Returns the biome-specific clearing field threshold in [0.0, 1.0].
         * Higher thresholds create larger, more frequent open clearings; lower thresholds
         * preserve dense forest interiors with only occasional glades.
         */
        public double clearingThresholdForBiome(String biomeId) {
            if (biomeId == null) {
                return defaultClearingThreshold;
            }
            return switch (biomeId) {
                case "desert", "ocean" -> 1.0;
                case "driftcoast" -> 0.62;
                case "mirror_tarn" -> 0.58;
                case "mountains" -> 0.56;
                case "static_moor" -> 0.52;
                case "plains" -> 0.48;
                case "lantern_valley" -> 0.38;
                case "forest" -> 0.32;
                case "stormwood" -> 0.22;
                default -> defaultClearingThreshold;
            };
        }
    }

    /**
     * Top-level immutable parameter bundle for {@link FloraEcologyModel}.
     */
    public record EcologyParameters(
        TreelineParams treeline,
        SpeciesAltitudeParams speciesAltitude,
        SurfaceSlopeParams surfaceSlope,
        DensityClearingParams densityClearing
    ) {
        public static final EcologyParameters DEFAULT = new EcologyParameters(
            TreelineParams.DEFAULT,
            SpeciesAltitudeParams.DEFAULT,
            SurfaceSlopeParams.DEFAULT,
            DensityClearingParams.DEFAULT
        );

        public EcologyParameters {
            Objects.requireNonNull(treeline, "treeline params cannot be null");
            Objects.requireNonNull(speciesAltitude, "speciesAltitude params cannot be null");
            Objects.requireNonNull(surfaceSlope, "surfaceSlope params cannot be null");
            Objects.requireNonNull(densityClearing, "densityClearing params cannot be null");
        }
    }

    /**
     * Immutable regional terrain context extracted from {@link RegionalTerrainV3.SampleDetail}
     * (or supplied neutrally via {@link #NEUTRAL} for flat / synthetic evaluation).
     */
    public record TerrainContext(
        double regionalMassif,
        double valleyDepth,
        double riverStrength
    ) {
        public static final TerrainContext NEUTRAL = new TerrainContext(0.0, 0.0, 0.0);

        public static TerrainContext fromSampleDetail(RegionalTerrainV3.SampleDetail detail) {
            if (detail == null) {
                return NEUTRAL;
            }
            return new TerrainContext(detail.regionalMassif(), detail.valleyDepth(), detail.riverStrength());
        }
    }

    /**
     * Immutable diagnostic bundle of elevation bands at a world column.
     */
    public record SurfaceBands(
        double bandWarp,
        double rockLine,
        double screeStart,
        double snowLine,
        double treeLine
    ) {}

    /**
     * Immutable ecological input descriptor for a single world column.
     */
    public record ColumnContext(
        int wx,
        int wz,
        int surfaceY,
        int maxSlope,
        Biome biome,
        ClimateParameters climate,
        double effectiveTemperature,
        SurfaceMaterial surfaceMaterial,
        TerrainContext terrain,
        double bandWarp
    ) {
        public ColumnContext {
            Objects.requireNonNull(biome, "biome cannot be null");
            Objects.requireNonNull(climate, "climate cannot be null");
            Objects.requireNonNull(surfaceMaterial, "surfaceMaterial cannot be null");
            terrain = (terrain != null) ? terrain : TerrainContext.NEUTRAL;
            if (!Double.isFinite(effectiveTemperature)) {
                throw new IllegalArgumentException("effectiveTemperature must be finite, got: " + effectiveTemperature);
            }
            if (!Double.isFinite(bandWarp)) {
                throw new IllegalArgumentException("bandWarp must be finite, got: " + bandWarp);
            }
        }
    }

    /**
     * Immutable diagnostic summary of ecological suitability calculations at a column.
     */
    public record SuitabilityResult(
        double environmentalSuitability,
        double altitudeFactor,
        double surfaceSlopeFactor,
        double macroDensity,
        double clearingField,
        double clearingFactor,
        double effectiveTreeDensity,
        double treeLine
    ) {}

    private final EcologyParameters params;
    private final NoiseGenerator bandWarpNoise;
    private final NoiseGenerator macroWarpX;
    private final NoiseGenerator macroWarpZ;
    private final NoiseGenerator macroDensityNoise;
    private final NoiseGenerator clearingWarpX;
    private final NoiseGenerator clearingWarpZ;
    private final NoiseGenerator clearingNoise;

    public FloraEcologyModel(long seed) {
        this(seed, RegionalTerrainV3.defaultSurfaceNoiseConfig(), EcologyParameters.DEFAULT);
    }

    public FloraEcologyModel(long seed, EcologyParameters params) {
        this(seed, RegionalTerrainV3.defaultSurfaceNoiseConfig(), params);
    }

    public FloraEcologyModel(long seed, NoiseConfig noiseConfig, EcologyParameters params) {
        this.params = (params != null) ? params : EcologyParameters.DEFAULT;
        NoiseConfig base = (noiseConfig != null) ? noiseConfig : RegionalTerrainV3.defaultSurfaceNoiseConfig();
        NoiseConfig single = deriveLayerConfig(base, NoiseConfig.FractalType.NONE, 1);
        NoiseConfig fbm2 = deriveLayerConfig(base, NoiseConfig.FractalType.FBM, 2);

        // Independent deterministic noise seeds for standalone band warp, macro density, and clearing fields
        this.bandWarpNoise = single.createGenerator(seed + 19001L);
        this.macroWarpX = single.createGenerator(seed + 19103L);
        this.macroWarpZ = single.createGenerator(seed + 19121L);
        this.macroDensityNoise = fbm2.createGenerator(seed + 19207L);
        this.clearingWarpX = single.createGenerator(seed + 19301L);
        this.clearingWarpZ = single.createGenerator(seed + 19319L);
        this.clearingNoise = fbm2.createGenerator(seed + 19403L);
    }

    public EcologyParameters getParameters() {
        return params;
    }

    /**
     * Classifies a {@link BlockState} into a pure-domain {@link SurfaceMaterial}.
     */
    public static SurfaceMaterial classifySurface(BlockState state) {
        if (state == null) return SurfaceMaterial.OTHER;
        if (state.is(Blocks.GRASS)) return SurfaceMaterial.GRASS;
        if (state.is(Blocks.DIRT)) return SurfaceMaterial.DIRT;
        if (state.is(Blocks.MOSS_BLOCK)) return SurfaceMaterial.MOSS;
        if (state.is(Blocks.COARSE_DIRT)) return SurfaceMaterial.COARSE_DIRT;
        if (state.is(Blocks.SAND)) return SurfaceMaterial.SAND;
        if (state.is(Blocks.GRAVEL)) return SurfaceMaterial.GRAVEL;
        if (state.is(Blocks.SNOW)) return SurfaceMaterial.SNOW;
        if (state.is(Blocks.PACKED_ICE)) return SurfaceMaterial.PACKED_ICE;
        if (state.is(Blocks.WATER)) return SurfaceMaterial.WATER;
        if (state.is(Blocks.STONE) || state.is(Blocks.ANDESITE)
            || state.is(Blocks.DIORITE) || state.is(Blocks.COBBLESTONE)) {
            return SurfaceMaterial.ROCK;
        }
        return SurfaceMaterial.OTHER;
    }

    /**
     * Samples the organic elevation band warp at (wx, wz).
     * Independent of chunk origin and generation order.
     */
    public double sampleBandWarp(int wx, int wz) {
        TreelineParams tp = params.treeline();
        return bandWarpNoise.noise2D(wx * tp.bandWarpFrequency() + 131.0, wz * tp.bandWarpFrequency() - 87.0)
            * tp.bandWarpAmplitude();
    }

    public double computeRockLine(double bandWarp, double effectiveTemperature) {
        TreelineParams tp = params.treeline();
        return tp.baseRockLine() + bandWarp + effectiveTemperature * tp.rockLineTempScale();
    }

    public double computeScreeStart(double rockLine) {
        return rockLine - params.treeline().screeWidth();
    }

    public double computeSnowLine(double bandWarp, double effectiveTemperature) {
        TreelineParams tp = params.treeline();
        return tp.baseSnowLine() + bandWarp * tp.snowLineWarpScale() + effectiveTemperature * tp.snowLineTempScale();
    }

    /**
     * Computes the dynamic treeline elevation for a column.
     * Bounded to {@code [minTreeLine, maxTreeLine]} for climate variation, then hard-capped
     * below {@code snowLine - treeLineSnowClearance} so trees never collide with snowfields.
     */
    public double computeTreeLine(double bandWarp, ClimateParameters climate, double effectiveTemperature) {
        return computeTreeLine(bandWarp, climate.temperature(), climate.moisture(), effectiveTemperature);
    }

    /**
     * Zero-allocation primitive overload of {@link #computeTreeLine(double, ClimateParameters, double)}.
     */
    public double computeTreeLine(double bandWarp, double baseTemperature, double moisture, double effectiveTemperature) {
        TreelineParams tp = params.treeline();
        double raw = tp.baseTreeLine()
            + bandWarp * tp.treeLineWarpScale()
            + baseTemperature * tp.treeLineTempScale()
            + moisture * tp.treeLineMoistureScale();
        double climateClamped = Math.clamp(raw, tp.minTreeLine(), tp.maxTreeLine());
        double snowLine = computeSnowLine(bandWarp, effectiveTemperature);
        return Math.min(climateClamped, snowLine - tp.treeLineSnowClearance());
    }

    /**
     * Computes all E3-aligned elevation bands plus the E4 dynamic treeline at (wx, wz).
     */
    public SurfaceBands computeSurfaceBands(int wx, int wz, double baseTemperature, double moisture, double effectiveTemperature) {
        double warp = sampleBandWarp(wx, wz);
        double rockLine = computeRockLine(warp, effectiveTemperature);
        double screeStart = computeScreeStart(rockLine);
        double snowLine = computeSnowLine(warp, effectiveTemperature);
        double treeLine = computeTreeLine(warp, baseTemperature, moisture, effectiveTemperature);
        return new SurfaceBands(warp, rockLine, screeStart, snowLine, treeLine);
    }

    /**
     * Monotonic treeline taper in [0.0, 1.0].
     * Returns {@code 1.0} at or below {@code treeLine - taperWidth}, smoothly tapers via
     * Hermite smoothstep, and returns {@code 0.0} at or above {@code treeLine}.
     */
    public double computeTreeAltitudeSuitability(int surfaceY, double treeLine) {
        double taperWidth = params.treeline().treeLineTaperWidth();
        double taperStart = treeLine - taperWidth;
        return 1.0 - smoothstep(taperStart, treeLine, surfaceY);
    }

    /**
     * Computes species-specific altitude suitability in [0.0, 1.0], capped by the overall
     * monotonic treeline taper so no species exceeds {@code treeLine}.
     */
    public double computeSpeciesAltitudeSuitability(Biome.TreeSpecies species, int surfaceY, double treeLine) {
        if (species == null) {
            return 0.0;
        }
        double treelineTaper = computeTreeAltitudeSuitability(surfaceY, treeLine);
        if (treelineTaper <= 0.0) {
            return 0.0;
        }
        SpeciesAltitudeParams sp = params.speciesAltitude();
        double envelope = switch (species) {
            case DARK_OAK -> 1.0 - smoothstep(sp.darkOakFullMaxY(), sp.darkOakZeroMaxY(), surfaceY);
            case OAK -> 1.0 - smoothstep(sp.oakFullMaxY(), sp.oakZeroMaxY(), surfaceY);
            case BIRCH -> 1.0 - smoothstep(sp.birchFullMaxY(), sp.birchZeroMaxY(), surfaceY);
            case SPRUCE -> {
                double lowlandStart = params.treeline().seaLevel() + params.surfaceSlope().minTreeSeaClearance();
                double rise = smoothstep(lowlandStart, sp.spruceMinPreferredY(), surfaceY);
                yield lerp(sp.spruceLowlandFactor(), 1.0, rise);
            }
        };
        return envelope * treelineTaper;
    }

    /**
     * Deterministically selects a tree species from {@code biome}, renormalizing configured
     * weights by {@link #computeSpeciesAltitudeSuitability(Biome.TreeSpecies, int, double)}.
     * Returns {@code null} when no supported species is suitable at {@code surfaceY}.
     */
    public Biome.TreeSpecies selectElevationAdjustedSpecies(Biome biome, int surfaceY, double treeLine, double unitRoll) {
        if (biome == null) {
            return null;
        }
        List<Biome.WeightedTreeSpecies> weights = biome.getTreeSpeciesWeights();
        if (weights.isEmpty()) {
            return null;
        }

        double total = 0.0;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedTreeSpecies entry = weights.get(i);
            total += entry.weight() * computeSpeciesAltitudeSuitability(entry.species(), surfaceY, treeLine);
        }
        if (total <= 0.0) {
            return null;
        }

        double clamped = Math.clamp(unitRoll, 0.0, 0.999999999999);
        double target = clamped * total;
        double acc = 0.0;
        Biome.TreeSpecies lastValid = null;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedTreeSpecies entry = weights.get(i);
            double w = entry.weight() * computeSpeciesAltitudeSuitability(entry.species(), surfaceY, treeLine);
            if (w <= 0.0) continue;
            lastValid = entry.species();
            acc += w;
            if (target < acc) {
                return entry.species();
            }
        }
        return lastValid;
    }

    /**
     * Evaluates surface material, elevation floor, rockline, riverbank damping, and slope
     * suitability for tree placement. Returns a value in [0.0, 1.0] (0.0 = prohibited).
     */
    public double computeSurfaceAndSlopeSuitability(
        String biomeId,
        SurfaceMaterial surface,
        int surfaceY,
        int maxSlope,
        double rockLine,
        double riverStrength,
        Biome.TreeSpecies species
    ) {
        if (surface == null || surface.isHostileToVegetation()) {
            return 0.0;
        }
        SurfaceSlopeParams sp = params.surfaceSlope();
        int minY = params.treeline().seaLevel() + sp.minTreeSeaClearance();
        if (surfaceY < minY || surfaceY >= rockLine) {
            return 0.0;
        }
        if (maxSlope < 0) {
            maxSlope = 0;
        }

        boolean isDarkOak = (species == Biome.TreeSpecies.DARK_OAK);
        double base;
        switch (surface) {
            case GRASS, DIRT, MOSS -> {
                if (isDarkOak) {
                    if (maxSlope > sp.maxDarkOakSlope()) return 0.0;
                    base = 1.0;
                } else {
                    if (maxSlope > sp.maxSingleTreeSlope()) return 0.0;
                    base = (maxSlope >= 2 && maxSlope == sp.maxSingleTreeSlope())
                        ? sp.steepSingleTreeFactor()
                        : 1.0;
                }
            }
            case COARSE_DIRT -> {
                if (species != Biome.TreeSpecies.SPRUCE || maxSlope > 1) {
                    return 0.0;
                }
                base = sp.screeSpruceMultiplier();
            }
            case SAND -> {
                if (!"driftcoast".equals(biomeId) || isDarkOak || maxSlope > 1) {
                    return 0.0;
                }
                if (surfaceY < minY + sp.coastSandExtraClearance()) {
                    return 0.0;
                }
                base = sp.coastSandTreeMultiplier();
            }
            default -> {
                return 0.0;
            }
        }

        if (riverStrength > sp.riverBankDampThreshold()) {
            double dampT = smoothstep(sp.riverBankDampThreshold(), 1.0, Math.min(1.0, riverStrength));
            base *= lerp(1.0, sp.riverBankMinFactor(), dampT);
        }
        return base;
    }

    /**
     * Evaluates surface material, elevation band, and slope suitability for ground flora.
     * Returns a value in [0.0, 1.0] (0.0 = prohibited).
     */
    public double computeFloraSurfaceAndSlopeSuitability(
        SurfaceMaterial surface,
        int surfaceY,
        int maxSlope,
        double screeStart,
        double rockLine,
        boolean isFern,
        boolean isDeadBush
    ) {
        if (surface == null || surface.isHostileToVegetation()) {
            return 0.0;
        }
        if (surfaceY <= params.treeline().seaLevel() || surfaceY >= rockLine) {
            return 0.0;
        }
        if (maxSlope > params.surfaceSlope().maxFloraSlope()) {
            return 0.0;
        }

        if (isDeadBush) {
            return (surface == SurfaceMaterial.SAND || surface == SurfaceMaterial.DIRT || surface == SurfaceMaterial.COARSE_DIRT)
                ? 1.0
                : 0.0;
        }
        if (!surface.isRichSoil()) {
            return 0.0;
        }
        if (isFern) {
            // Ferns persist slightly higher into sheltered alpine pockets below rockline
            return 1.0 - smoothstep(screeStart + 4.0, rockLine, surfaceY);
        }
        return 1.0 - smoothstep(screeStart, rockLine - 2.0, surfaceY);
    }

    /**
     * Samples the domain-warped forest macro-density multiplier in
     * {@code [macroMinMultiplier, macroMaxMultiplier]}.
     * Distinguishes dense forest interiors from open woodland without grid patterns.
     */
    public double sampleForestMacroDensity(int wx, int wz) {
        DensityClearingParams dp = params.densityClearing();
        double u = wx + macroWarpX.noise2D(wx * dp.macroWarpFrequency(), wz * dp.macroWarpFrequency()) * dp.macroWarpAmplitude();
        double v = wz + macroWarpZ.noise2D(wx * dp.macroWarpFrequency() + 47.0, wz * dp.macroWarpFrequency() - 31.0) * dp.macroWarpAmplitude();
        double raw = macroDensityNoise.noise2D(u * dp.macroFrequency(), v * dp.macroFrequency());
        double unit = clamp01(raw * 0.5 + 0.5);
        return lerp(dp.macroMinMultiplier(), dp.macroMaxMultiplier(), unit);
    }

    /**
     * Samples the raw domain-warped clearing field in [0.0, 1.0].
     * Lower values correspond to open clearings/meadows; higher values correspond to dense canopy interiors.
     */
    public double sampleClearingField(int wx, int wz) {
        DensityClearingParams dp = params.densityClearing();
        double u = wx + clearingWarpX.noise2D(wx * dp.clearingWarpFrequency() - 23.0, wz * dp.clearingWarpFrequency() + 59.0) * dp.clearingWarpAmplitude();
        double v = wz + clearingWarpZ.noise2D(wx * dp.clearingWarpFrequency() + 83.0, wz * dp.clearingWarpFrequency() - 17.0) * dp.clearingWarpAmplitude();
        double raw = clearingNoise.noise2D(u * dp.clearingFrequency(), v * dp.clearingFrequency());
        return clamp01(raw * 0.5 + 0.5);
    }

    /**
     * Maps a raw clearing field value in [0.0, 1.0] to a feathered canopy retention factor in [0.0, 1.0]
     * using the biome's clearing threshold.
     */
    public double computeClearingFactor(double clearingField, String biomeId) {
        DensityClearingParams dp = params.densityClearing();
        double threshold = dp.clearingThresholdForBiome(biomeId);
        if (threshold >= 1.0) {
            return 0.0;
        }
        double halfFeather = dp.clearingFeatherWidth() * 0.5;
        return smoothstep(threshold - halfFeather, threshold + halfFeather, clearingField);
    }

    public double computeClearingFactor(int wx, int wz, String biomeId) {
        return computeClearingFactor(sampleClearingField(wx, wz), biomeId);
    }

    /**
     * Zero-allocation primitive computation of overall environmental suitability in [0.0, 1.0]
     * combining elevation treeline taper, surface/slope suitability, and gentle valley richness.
     */
    public double computeEnvironmentalSuitability(
        String biomeId,
        SurfaceMaterial surface,
        int surfaceY,
        int maxSlope,
        double rockLine,
        double treeLine,
        double valleyDepth,
        double riverStrength,
        Biome.TreeSpecies species
    ) {
        double alt = (species != null)
            ? computeSpeciesAltitudeSuitability(species, surfaceY, treeLine)
            : computeTreeAltitudeSuitability(surfaceY, treeLine);
        if (alt <= 0.0) {
            return 0.0;
        }
        double surf = computeSurfaceAndSlopeSuitability(biomeId, surface, surfaceY, maxSlope, rockLine, riverStrength, species);
        if (surf <= 0.0) {
            return 0.0;
        }
        double valleyBoost = 1.0 + smoothstep(2.0, 18.0, valleyDepth) * params.densityClearing().valleyMeadowBoost() * 0.5;
        return clamp01(alt * surf * valleyBoost);
    }

    /**
     * Computes overall environmental suitability for the given {@link ColumnContext} (species-agnostic).
     */
    public double computeEnvironmentalSuitability(ColumnContext ctx) {
        Objects.requireNonNull(ctx, "ctx cannot be null");
        double rockLine = computeRockLine(ctx.bandWarp(), ctx.effectiveTemperature());
        double treeLine = computeTreeLine(ctx.bandWarp(), ctx.climate().temperature(), ctx.climate().moisture(), ctx.effectiveTemperature());
        return computeEnvironmentalSuitability(
            ctx.biome().getId(),
            ctx.surfaceMaterial(),
            ctx.surfaceY(),
            ctx.maxSlope(),
            rockLine,
            treeLine,
            ctx.terrain().valleyDepth(),
            ctx.terrain().riverStrength(),
            null
        );
    }

    /**
     * Evaluates complete column ecological metrics and returns an immutable diagnostic {@link SuitabilityResult}.
     */
    public SuitabilityResult evaluateColumn(ColumnContext ctx) {
        Objects.requireNonNull(ctx, "ctx cannot be null");
        String biomeId = ctx.biome().getId();
        double rockLine = computeRockLine(ctx.bandWarp(), ctx.effectiveTemperature());
        double treeLine = computeTreeLine(ctx.bandWarp(), ctx.climate().temperature(), ctx.climate().moisture(), ctx.effectiveTemperature());
        double altFactor = computeTreeAltitudeSuitability(ctx.surfaceY(), treeLine);
        double surfSlopeFactor = computeSurfaceAndSlopeSuitability(
            biomeId, ctx.surfaceMaterial(), ctx.surfaceY(), ctx.maxSlope(), rockLine, ctx.terrain().riverStrength(), null);
        double envSuitability = computeEnvironmentalSuitability(
            biomeId, ctx.surfaceMaterial(), ctx.surfaceY(), ctx.maxSlope(), rockLine, treeLine,
            ctx.terrain().valleyDepth(), ctx.terrain().riverStrength(), null);
        double macroDensity = sampleForestMacroDensity(ctx.wx(), ctx.wz());
        double clearingField = sampleClearingField(ctx.wx(), ctx.wz());
        double clearingFactor = computeClearingFactor(clearingField, biomeId);
        double effectiveDensity = clamp01(ctx.biome().getTreeDensity() * envSuitability * macroDensity * clearingFactor);

        return new SuitabilityResult(
            envSuitability,
            altFactor,
            surfSlopeFactor,
            macroDensity,
            clearingField,
            clearingFactor,
            effectiveDensity,
            treeLine
        );
    }

    private static NoiseConfig deriveLayerConfig(NoiseConfig base, NoiseConfig.FractalType fractal, int octaves) {
        if (base.isSimplex()) {
            return base;
        }
        return new NoiseConfig(
            base.backend(),
            base.noiseType(),
            fractal,
            base.domainWarpType(),
            base.frequency(),
            octaves,
            base.lacunarity(),
            base.gain(),
            base.domainWarpAmplitude(),
            base.domainWarpFrequency()
        );
    }

    private static void requireFinite(String name, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite, got: " + value);
        }
    }

    private static void requireNonNegativeFinite(String name, double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got: " + value);
        }
    }

    private static void requirePositiveFinite(String name, double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and > 0, got: " + value);
        }
    }

    private static void requireUnitInterval(String name, double value) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException(name + " must be in [0.0, 1.0], got: " + value);
        }
    }

    private static void requireOrderedRange(String label, double fullMaxY, double zeroMaxY) {
        requireFinite(label + "FullMaxY", fullMaxY);
        requireFinite(label + "ZeroMaxY", zeroMaxY);
        if (fullMaxY >= zeroMaxY) {
            throw new IllegalArgumentException(
                label + "FullMaxY (" + fullMaxY + ") must be < " + label + "ZeroMaxY (" + zeroMaxY + ")");
        }
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        if (edge1 <= edge0) {
            return (x >= edge1) ? 1.0 : 0.0;
        }
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp01(double v) {
        if (v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
