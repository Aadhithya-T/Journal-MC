package com.mcjournal.world.terrain;

import java.util.List;

/**
 * Immutable, self-validating configuration record for E5.4 (generation version 6)
 * geography-coupled biome scoring parameters.
 *
 * <p><strong>E5.4 Stage 9 status:</strong> Active for newly created worlds via
 * {@code WorldConfiguration.CURRENT_GENERATION_VERSION} (V6). Existing V1–V5 worlds
 * remain frozen on their stored generation version.</p>
 *
 * <p>Uses immutable per-biome records stored inside an unmodifiable {@link List} (zero mutable arrays).</p>
 */
public record GeographyBiomeV6Config(
    double tau,
    List<BiomeScoringWeights> biomes
) {
    /** Canonical V3/V6 registry index order matching {@code BiomeRegistry.createV3Registry()}. */
    public static final List<String> CANONICAL_BIOME_IDS = List.of(
        "plains",
        "forest",
        "mountains",
        "desert",
        "ocean",
        "driftcoast",
        "static_moor",
        "stormwood",
        "lantern_valley",
        "mirror_tarn"
    );

    public static final double DEFAULT_TAU = 0.10;
    public static final double MIN_TAU = 0.0;
    public static final double MAX_TAU = 1.0;

    /** Stage 5 calibration starting-point configuration matching Rev 5.2.1 §6 Part B. */
    public static final GeographyBiomeV6Config DEFAULT = new GeographyBiomeV6Config(
        DEFAULT_TAU,
        List.of(
            new BiomeScoringWeights("plains",         1.0, 0.5, 0.35, 0.35, 0.00, 0.00),
            new BiomeScoringWeights("forest",         1.0, 0.5, 0.35, 0.35, 0.20, 0.20),
            new BiomeScoringWeights("mountains",      1.0, 0.4, 0.35, 0.00, 0.90, 0.90),
            new BiomeScoringWeights("desert",         1.0, 0.6, 0.35, 0.35, 0.25, 0.25),
            new BiomeScoringWeights("ocean",          0.0, 0.0, 0.00, 0.00, 0.00, 0.00),
            new BiomeScoringWeights("driftcoast",     1.0, 0.0, 0.35, 0.35, 0.85, 0.85),
            new BiomeScoringWeights("static_moor",    1.0, 0.3, 0.35, 0.35, 0.30, 0.30),
            new BiomeScoringWeights("stormwood",      1.0, 0.3, 0.35, 0.00, 0.45, 0.45),
            new BiomeScoringWeights("lantern_valley", 1.0, 0.0, 0.35, 0.00, 0.75, 0.75),
            new BiomeScoringWeights("mirror_tarn",    1.0, 0.0, 0.00, 0.00, 1.80, 1.80)
        )
    );

    public GeographyBiomeV6Config {
        requireFiniteRange(tau, MIN_TAU, MAX_TAU, "tau", true);
        if (biomes == null) {
            throw new IllegalArgumentException("biomes must not be null");
        }
        biomes = List.copyOf(biomes);
        if (biomes.size() != CANONICAL_BIOME_IDS.size()) {
            throw new IllegalArgumentException(
                "Expected exactly " + CANONICAL_BIOME_IDS.size() + " biome weight entries, got: " + biomes.size()
            );
        }
        for (int i = 0; i < CANONICAL_BIOME_IDS.size(); i++) {
            BiomeScoringWeights entry = biomes.get(i);
            String expectedId = CANONICAL_BIOME_IDS.get(i);
            if (!expectedId.equals(entry.biomeId())) {
                throw new IllegalArgumentException(
                    "Canonical biome mismatch at index " + i + ": expected '" + expectedId
                        + "', got '" + entry.biomeId() + "'"
                );
            }
        }
    }

    public BiomeScoringWeights weightsForIndex(int index) {
        return biomes.get(index);
    }

    /**
     * Immutable per-biome scoring weights and bonus cap (all dimensionless score units).
     */
    public record BiomeScoringWeights(
        String biomeId,
        double wClim,
        double contScale,
        double wElev,
        double wGeo,
        double wBonus,
        double maxTotalBonus
    ) {
        public BiomeScoringWeights {
            if (biomeId == null || biomeId.isBlank()) {
                throw new IllegalArgumentException("biomeId must not be null or blank");
            }
            requireFiniteRange(wClim, 0.0, 4.0, biomeId + ".wClim", false);
            requireFiniteRange(contScale, 0.0, 1.0, biomeId + ".contScale", false);
            requireFiniteRange(wElev, 0.0, 4.0, biomeId + ".wElev", false);
            requireFiniteRange(wGeo, 0.0, 4.0, biomeId + ".wGeo", false);
            requireFiniteRange(wBonus, 0.0, 4.0, biomeId + ".wBonus", false);
            requireFiniteRange(maxTotalBonus, 0.0, 2.0, biomeId + ".maxTotalBonus", false);
        }
    }

    private static void requireFiniteRange(double value, double min, double max, String label, boolean exclusiveMin) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(label + " must be finite, got: " + value);
        }
        if (exclusiveMin ? value <= min : value < min) {
            throw new IllegalArgumentException(
                label + " must be " + (exclusiveMin ? ">" : ">=") + " " + min + ", got: " + value
            );
        }
        if (value > max) {
            throw new IllegalArgumentException(label + " must be <= " + max + ", got: " + value);
        }
    }
}
