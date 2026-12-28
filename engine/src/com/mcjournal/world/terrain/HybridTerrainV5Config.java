package com.mcjournal.world.terrain;

/**
 * Immutable, self-validating configuration specification for generation version 5
 * (Hybrid Regional Climate, Rebalanced Terrain Envelope, and Smooth Continuous Biome Scoring),
 * capturing the simulation-validated {@code CAL_FINAL_UPL} baseline.
 *
 * <p><strong>V5 Phase 2 integration:</strong> Authoritative, immutable parameter source for
 * generation version 5 ({@code ClimateSampler}, {@code RegionalTerrainV3}, and {@code BiomeSampler}).
 * V1–V4 generation paths never instantiate or read this configuration.</p>
 *
 * <p>All nested records are immutable, stateless, and safe to share across threads.</p>
 */
public record HybridTerrainV5Config(
    ClimateConfig climate,
    TerrainEnvelopeConfig terrain,
    BiomeScoringConfig biomes
) {

    /**
     * Authoritative simulation-validated V5 {@code CAL_FINAL_UPL} configuration.
     *
     * <p>Notes:</p>
     * <ul>
     *   <li>Macro-climate uses base wavelength {@code 1100.0} blocks with reconciled simulation
     *       frequency multipliers ({@code temp = 1.0 -> 1100.0}, {@code moist = 1.12 -> ~982.14},
     *       {@code cont = 0.85 -> ~1294.12}) and {@code detailWeight = 0.0}.</li>
     *   <li>Biome classification uses pre-river elevation; rivers continue carving post-river height.</li>
     *   <li>Driftcoast uses zero-extra-neighbor continuous continentalness/elevation scoring only
     *       (no proximity neighbor probing).</li>
     *   <li>Ocean includes the targeted elevated-border penalty ({@code +2.0} at {@code elev >= 72.0}).</li>
     *   <li>Mirror Tarn remains at its calibrated score ({@code penalty = 0.44, bonus = -0.28}).</li>
     * </ul>
     */
    public static final HybridTerrainV5Config CAL_FINAL_UPL = new HybridTerrainV5Config(
        ClimateConfig.DEFAULT,
        TerrainEnvelopeConfig.DEFAULT,
        BiomeScoringConfig.DEFAULT
    );

    public HybridTerrainV5Config {
        requireNonNull(climate, "climate");
        requireNonNull(terrain, "terrain");
        requireNonNull(biomes, "biomes");
    }

    /**
     * Macro-scale regional climate field parameters.
     *
     * <p>Matches the exact sampling math used in {@code V5FinalCalibrationSim}:
     * {@code bf = 1.0 / baseWavelength}, multiplied per channel by the channel frequency multiplier.
     * Reconciled defaults ({@code 1.0 / 1.12 / 0.85}) correspond to effective wavelengths of
     * {@code 1100.0}, {@code ~982.14}, and {@code ~1294.12} blocks.</p>
     */
    public record ClimateConfig(
        double baseWavelength,
        double temperatureFrequencyMultiplier,
        double moistureFrequencyMultiplier,
        double continentalnessFrequencyMultiplier,
        double detailWeight
    ) {
        public static final ClimateConfig DEFAULT = new ClimateConfig(1100.0, 1.0, 1.12, 0.85, 0.0);

        public ClimateConfig {
            requirePositiveFinite(baseWavelength, "baseWavelength");
            requirePositiveFinite(temperatureFrequencyMultiplier, "temperatureFrequencyMultiplier");
            requirePositiveFinite(moistureFrequencyMultiplier, "moistureFrequencyMultiplier");
            requirePositiveFinite(continentalnessFrequencyMultiplier, "continentalnessFrequencyMultiplier");
            requireInRange(detailWeight, 0.0, 1.0, "detailWeight");
        }

        public double temperatureFrequency() {
            return (1.0 / baseWavelength) * temperatureFrequencyMultiplier;
        }

        public double moistureFrequency() {
            return (1.0 / baseWavelength) * moistureFrequencyMultiplier;
        }

        public double continentalnessFrequency() {
            return (1.0 / baseWavelength) * continentalnessFrequencyMultiplier;
        }

        public double temperatureWavelength() {
            return baseWavelength / temperatureFrequencyMultiplier;
        }

        public double moistureWavelength() {
            return baseWavelength / moistureFrequencyMultiplier;
        }

        public double continentalnessWavelength() {
            return baseWavelength / continentalnessFrequencyMultiplier;
        }
    }

    /**
     * Rebalanced regional terrain envelope and mountain-range amplitude parameters.
     */
    public record TerrainEnvelopeConfig(
        double macroEnvelopeLow,
        double macroEnvelopeHigh,
        double oceanMaskLow,
        double oceanMaskHigh,
        double foothillsAmplitude,
        double massifBulkAmplitude,
        double ridgePrimaryAmplitude,
        double ridgeSpurAmplitude,
        double ridgeCragAmplitude,
        double valleyAmplitude,
        double coastalFloorLiftAmplitude,
        double coastalFloorLiftStartY,
        double coastalFloorLiftEndY,
        double oceanTargetContinentalness
    ) {
        public static final TerrainEnvelopeConfig DEFAULT = new TerrainEnvelopeConfig(
            0.11, 0.59,
            -0.22, 0.32,
            28.0, 48.0,
            62.0, 28.0, 18.0,
            36.0,
            2.0, 64.0, 54.0,
            -0.58
        );

        public TerrainEnvelopeConfig {
            requireIncreasing(macroEnvelopeLow, macroEnvelopeHigh, "macroEnvelope");
            requireIncreasing(oceanMaskLow, oceanMaskHigh, "oceanMask");
            requireNonNegativeFinite(foothillsAmplitude, "foothillsAmplitude");
            requireNonNegativeFinite(massifBulkAmplitude, "massifBulkAmplitude");
            requireNonNegativeFinite(ridgePrimaryAmplitude, "ridgePrimaryAmplitude");
            requireNonNegativeFinite(ridgeSpurAmplitude, "ridgeSpurAmplitude");
            requireNonNegativeFinite(ridgeCragAmplitude, "ridgeCragAmplitude");
            requireNonNegativeFinite(valleyAmplitude, "valleyAmplitude");
            requireNonNegativeFinite(coastalFloorLiftAmplitude, "coastalFloorLiftAmplitude");
            requireDecreasing(coastalFloorLiftStartY, coastalFloorLiftEndY, "coastalFloorLiftY");
            requireInRange(oceanTargetContinentalness, -1.0, 1.0, "oceanTargetContinentalness");
        }
    }

    /**
     * Smooth continuous biome-scoring configuration for V5 {@code CAL_FINAL_UPL}.
     */
    public record BiomeScoringConfig(
        boolean usePreRiverElevation,
        OceanScoring ocean,
        DriftcoastScoring driftcoast,
        MountainScoring mountains,
        MirrorTarnScoring mirrorTarn,
        StaticMoorScoring staticMoor,
        LanternValleyScoring lanternValley,
        StormwoodScoring stormwood,
        ForestScoring forest,
        DesertScoring desert,
        PlainsScoring plains
    ) {
        public static final BiomeScoringConfig DEFAULT = new BiomeScoringConfig(
            true,
            OceanScoring.DEFAULT,
            DriftcoastScoring.DEFAULT,
            MountainScoring.DEFAULT,
            MirrorTarnScoring.DEFAULT,
            StaticMoorScoring.DEFAULT,
            LanternValleyScoring.DEFAULT,
            StormwoodScoring.DEFAULT,
            ForestScoring.DEFAULT,
            DesertScoring.DEFAULT,
            PlainsScoring.DEFAULT
        );

        public BiomeScoringConfig {
            requireNonNull(ocean, "ocean");
            requireNonNull(driftcoast, "driftcoast");
            requireNonNull(mountains, "mountains");
            requireNonNull(mirrorTarn, "mirrorTarn");
            requireNonNull(staticMoor, "staticMoor");
            requireNonNull(lanternValley, "lanternValley");
            requireNonNull(stormwood, "stormwood");
            requireNonNull(forest, "forest");
            requireNonNull(desert, "desert");
            requireNonNull(plains, "plains");
        }
    }

    /**
     * Ocean smooth scoring including the V5-only elevated-column correction
     * ({@code if (elev >= 72.0) score += 2.0;}).
     */
    public record OceanScoring(
        double submergeStartY,
        double submergeEndY,
        double contLow,
        double contHigh,
        double penalty,
        double bonus,
        double deepSubmergeMaxY,
        double deepSubmergeMaxCont,
        double deepSubmergeBonus,
        double elevatedCutoffY,
        double elevatedPenalty
    ) {
        public static final OceanScoring DEFAULT = new OceanScoring(
            61.5, 63.0,
            -0.18, 0.02,
            0.70, -0.65,
            62.0, -0.08, -0.25,
            72.0, 2.0
        );

        public OceanScoring {
            requireIncreasing(submergeStartY, submergeEndY, "ocean.submergeY");
            requireIncreasing(contLow, contHigh, "ocean.cont");
            requireFinite(penalty, "ocean.penalty");
            requireFinite(bonus, "ocean.bonus");
            requireFinite(deepSubmergeMaxY, "ocean.deepSubmergeMaxY");
            requireInRange(deepSubmergeMaxCont, -1.0, 1.0, "ocean.deepSubmergeMaxCont");
            requireFinite(deepSubmergeBonus, "ocean.deepSubmergeBonus");
            requirePositiveFinite(elevatedCutoffY, "ocean.elevatedCutoffY");
            requireNonNegativeFinite(elevatedPenalty, "ocean.elevatedPenalty");
        }
    }

    /**
     * Zero-extra-neighbor Driftcoast continuous coastal scoring ({@code SMOOTH_CONT_ELEV}).
     * Proximity neighbor probing is intentionally excluded.
     */
    public record DriftcoastScoring(
        double submergedMaxY,
        double submergedPenalty,
        double contLow0,
        double contLow1,
        double contHigh0,
        double contHigh1,
        double elev0,
        double elev1,
        double penalty,
        double bonus
    ) {
        public static final DriftcoastScoring DEFAULT = new DriftcoastScoring(
            62.0, 1.05,
            -0.30, -0.20, -0.12, -0.02,
            66.0, 72.0,
            0.80, -0.26
        );

        public DriftcoastScoring {
            requireFinite(submergedMaxY, "driftcoast.submergedMaxY");
            requireNonNegativeFinite(submergedPenalty, "driftcoast.submergedPenalty");
            requireIncreasing(contLow0, contLow1, "driftcoast.contLow");
            requireIncreasing(contHigh0, contHigh1, "driftcoast.contHigh");
            requireFinite(contLow1, "driftcoast.contLow1");
            if (contLow1 > contHigh0) {
                throw new IllegalArgumentException(
                    "driftcoast.contLow1 (" + contLow1 + ") must be <= contHigh0 (" + contHigh0 + ")"
                );
            }
            requireIncreasing(elev0, elev1, "driftcoast.elev");
            requireFinite(penalty, "driftcoast.penalty");
            requireFinite(bonus, "driftcoast.bonus");
        }
    }

    public record MountainScoring(
        double elev0,
        double elev1,
        double massif0,
        double massif1,
        double massifElev0,
        double massifElev1,
        double penalty,
        double bonus
    ) {
        public static final MountainScoring DEFAULT = new MountainScoring(
            106.0, 130.0,
            0.36, 0.58,
            92.0, 112.0,
            0.50, -0.44
        );

        public MountainScoring {
            requireIncreasing(elev0, elev1, "mountains.elev");
            requireIncreasing(massif0, massif1, "mountains.massif");
            requireIncreasing(massifElev0, massifElev1, "mountains.massifElev");
            requireFinite(penalty, "mountains.penalty");
            requireFinite(bonus, "mountains.bonus");
        }
    }

    public record MirrorTarnScoring(
        double temp0,
        double temp1,
        double moist0,
        double moist1,
        double elevLow0,
        double elevLow1,
        double elevHigh0,
        double elevHigh1,
        double massif0,
        double massif1,
        double massifBaseWeight,
        double massifFactorWeight,
        double penalty,
        double bonus
    ) {
        public static final MirrorTarnScoring DEFAULT = new MirrorTarnScoring(
            -0.22, 0.04,
            -0.02, 0.20,
            70.0, 92.0, 155.0, 178.0,
            0.08, 0.28,
            0.45, 0.55,
            0.44, -0.28
        );

        public MirrorTarnScoring {
            requireIncreasing(temp0, temp1, "mirrorTarn.temp");
            requireIncreasing(moist0, moist1, "mirrorTarn.moist");
            requireBand(elevLow0, elevLow1, elevHigh0, elevHigh1, "mirrorTarn.elev");
            requireIncreasing(massif0, massif1, "mirrorTarn.massif");
            requireNonNegativeFinite(massifBaseWeight, "mirrorTarn.massifBaseWeight");
            requireNonNegativeFinite(massifFactorWeight, "mirrorTarn.massifFactorWeight");
            requireFinite(penalty, "mirrorTarn.penalty");
            requireFinite(bonus, "mirrorTarn.bonus");
        }
    }

    public record StaticMoorScoring(
        double penalty,
        double bonus,
        double elevLow0,
        double elevLow1,
        double elevHigh0,
        double elevHigh1,
        double temp0,
        double temp1,
        double moist0,
        double moist1
    ) {
        public static final StaticMoorScoring DEFAULT = new StaticMoorScoring(
            0.20, -0.32,
            74.0, 88.0, 124.0, 150.0,
            -0.02, 0.18,
            -0.14, 0.12
        );

        public StaticMoorScoring {
            requireFinite(penalty, "staticMoor.penalty");
            requireFinite(bonus, "staticMoor.bonus");
            requireBand(elevLow0, elevLow1, elevHigh0, elevHigh1, "staticMoor.elev");
            requireIncreasing(temp0, temp1, "staticMoor.temp");
            requireIncreasing(moist0, moist1, "staticMoor.moist");
        }
    }

    public record LanternValleyScoring(
        double penalty,
        double bonus,
        double temp0,
        double temp1,
        double moist0,
        double moist1,
        double elevLow0,
        double elevLow1,
        double elevHigh0,
        double elevHigh1
    ) {
        public static final LanternValleyScoring DEFAULT = new LanternValleyScoring(
            0.28, -0.22,
            0.00, 0.20,
            0.08, 0.28,
            62.0, 68.0, 92.0, 114.0
        );

        public LanternValleyScoring {
            requireFinite(penalty, "lanternValley.penalty");
            requireFinite(bonus, "lanternValley.bonus");
            requireIncreasing(temp0, temp1, "lanternValley.temp");
            requireIncreasing(moist0, moist1, "lanternValley.moist");
            requireBand(elevLow0, elevLow1, elevHigh0, elevHigh1, "lanternValley.elev");
        }
    }

    public record StormwoodScoring(
        double penalty,
        double bonus,
        double moist0,
        double moist1,
        double temp0,
        double temp1,
        double elevLow0,
        double elevLow1,
        double elevHigh0,
        double elevHigh1
    ) {
        public static final StormwoodScoring DEFAULT = new StormwoodScoring(
            0.36, -0.22,
            0.08, 0.30,
            -0.02, 0.20,
            63.0, 72.0, 116.0, 140.0
        );

        public StormwoodScoring {
            requireFinite(penalty, "stormwood.penalty");
            requireFinite(bonus, "stormwood.bonus");
            requireIncreasing(moist0, moist1, "stormwood.moist");
            requireIncreasing(temp0, temp1, "stormwood.temp");
            requireBand(elevLow0, elevLow1, elevHigh0, elevHigh1, "stormwood.elev");
        }
    }

    public record ForestScoring(
        double penalty,
        double bonus,
        double moist0,
        double moist1,
        double temp0,
        double temp1,
        double elevLow0,
        double elevLow1,
        double elevHigh0,
        double elevHigh1
    ) {
        public static final ForestScoring DEFAULT = new ForestScoring(
            0.34, -0.20,
            0.02, 0.22,
            -0.14, 0.04,
            62.5, 67.0, 98.0, 124.0
        );

        public ForestScoring {
            requireFinite(penalty, "forest.penalty");
            requireFinite(bonus, "forest.bonus");
            requireIncreasing(moist0, moist1, "forest.moist");
            requireIncreasing(temp0, temp1, "forest.temp");
            requireBand(elevLow0, elevLow1, elevHigh0, elevHigh1, "forest.elev");
        }
    }

    public record DesertScoring(
        double penalty,
        double bonus,
        double temp0,
        double temp1,
        double moist0,
        double moist1,
        double elev0,
        double elev1
    ) {
        public static final DesertScoring DEFAULT = new DesertScoring(
            0.45, -0.18,
            0.10, 0.30,
            -0.28, -0.06,
            88.0, 110.0
        );

        public DesertScoring {
            requireFinite(penalty, "desert.penalty");
            requireFinite(bonus, "desert.bonus");
            requireIncreasing(temp0, temp1, "desert.temp");
            requireIncreasing(moist0, moist1, "desert.moist");
            requireIncreasing(elev0, elev1, "desert.elev");
        }
    }

    public record PlainsScoring(
        double elev0,
        double elev1,
        double highElevPenalty
    ) {
        public static final PlainsScoring DEFAULT = new PlainsScoring(112.0, 134.0, 0.36);

        public PlainsScoring {
            requireIncreasing(elev0, elev1, "plains.elev");
            requireNonNegativeFinite(highElevPenalty, "plains.highElevPenalty");
        }
    }

    private static void requireNonNull(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite, got: " + value);
        }
    }

    private static void requirePositiveFinite(double value, String name) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and > 0, got: " + value);
        }
    }

    private static void requireNonNegativeFinite(double value, String name) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got: " + value);
        }
    }

    private static void requireInRange(double value, double min, double max, String name) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(
                name + " must be finite and in [" + min + ", " + max + "], got: " + value
            );
        }
    }

    private static void requireIncreasing(double low, double high, String name) {
        requireFinite(low, name + ".low");
        requireFinite(high, name + ".high");
        if (low >= high) {
            throw new IllegalArgumentException(name + " requires low < high, got: " + low + " >= " + high);
        }
    }

    private static void requireDecreasing(double start, double end, String name) {
        requireFinite(start, name + ".start");
        requireFinite(end, name + ".end");
        if (start <= end) {
            throw new IllegalArgumentException(name + " requires start > end, got: " + start + " <= " + end);
        }
    }

    private static void requireBand(double low0, double low1, double high0, double high1, String name) {
        requireIncreasing(low0, low1, name + ".lowBand");
        requireIncreasing(high0, high1, name + ".highBand");
        if (low1 > high0) {
            throw new IllegalArgumentException(
                name + " requires low1 <= high0, got: " + low1 + " > " + high0
            );
        }
    }
}
