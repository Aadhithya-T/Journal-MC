package com.mcjournal.world.environment;

import java.util.Map;

/**
 * Immutable per-biome environmental weather modifiers mapped explicitly to all
 * ten registered V5 biome IDs from {@code BiomeRegistry.createV3Registry()}.
 * Unknown, null, or blank IDs resolve cleanly to {@link #NEUTRAL}.
 */
public record BiomeWeatherProfile(
    double precipAffinity,
    double stormAffinity,
    double mistBaseline,
    double windMultiplier
) {
    /** Explicit safe fallback for unrecognized or custom biome identifiers. */
    public static final BiomeWeatherProfile NEUTRAL = new BiomeWeatherProfile(1.00, 0.50, 0.08, 1.00);

    public static final byte UNKNOWN_INDEX = 0;
    private static final String[] INDEXED_IDS = {
        "unknown",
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
    };

    private static final Map<String, BiomeWeatherProfile> PROFILES = Map.ofEntries(
        Map.entry("plains",         new BiomeWeatherProfile(1.00, 0.65, 0.08, 1.00)), // Dawnfield
        Map.entry("forest",         new BiomeWeatherProfile(1.05, 0.65, 0.20, 0.80)), // Bloomgrove
        Map.entry("mountains",      new BiomeWeatherProfile(1.05, 0.95, 0.06, 1.45)), // Skyreach
        Map.entry("desert",         new BiomeWeatherProfile(0.00, 0.05, 0.04, 1.20)), // Arid Dunes
        Map.entry("ocean",          new BiomeWeatherProfile(1.05, 1.00, 0.10, 1.40)), // Coastal Ocean
        Map.entry("driftcoast",     new BiomeWeatherProfile(1.05, 0.95, 0.18, 1.35)), // Driftcoast
        Map.entry("static_moor",    new BiomeWeatherProfile(1.10, 0.95, 0.26, 1.25)), // Static Moor
        Map.entry("stormwood",      new BiomeWeatherProfile(1.15, 1.15, 0.28, 1.15)), // Stormwood
        Map.entry("lantern_valley", new BiomeWeatherProfile(0.85, 0.35, 0.14, 0.70)), // Lantern Valley
        Map.entry("mirror_tarn",    new BiomeWeatherProfile(0.95, 0.75, 0.16, 1.05))  // Mirror Tarn
    );

    public BiomeWeatherProfile {
        requireNonNegativeFinite(precipAffinity, "precipAffinity");
        requireNonNegativeFinite(stormAffinity, "stormAffinity");
        requireNonNegativeFinite(mistBaseline, "mistBaseline");
        requireNonNegativeFinite(windMultiplier, "windMultiplier");
    }

    public static BiomeWeatherProfile forBiomeId(String biomeId) {
        if (biomeId == null || biomeId.isBlank()) {
            return NEUTRAL;
        }
        return PROFILES.getOrDefault(biomeId.trim().toLowerCase(), NEUTRAL);
    }

    /**
     * Compact byte index for zero-object primitive SoA caching.
     */
    public static byte indexForBiomeId(String biomeId) {
        if (biomeId == null || biomeId.isBlank()) {
            return UNKNOWN_INDEX;
        }
        return switch (biomeId.trim().toLowerCase()) {
            case "plains" -> 1;
            case "forest" -> 2;
            case "mountains" -> 3;
            case "desert" -> 4;
            case "ocean" -> 5;
            case "driftcoast" -> 6;
            case "static_moor" -> 7;
            case "stormwood" -> 8;
            case "lantern_valley" -> 9;
            case "mirror_tarn" -> 10;
            default -> UNKNOWN_INDEX;
        };
    }

    public static String biomeIdForIndex(byte index) {
        int i = index & 0xFF;
        return (i >= 1 && i < INDEXED_IDS.length) ? INDEXED_IDS[i] : "plains";
    }

    public static String[] registeredBiomeIds() {
        String[] copy = new String[INDEXED_IDS.length - 1];
        System.arraycopy(INDEXED_IDS, 1, copy, 0, copy.length);
        return copy;
    }

    private static void requireNonNegativeFinite(double v, String name) {
        if (!Double.isFinite(v) || v < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got: " + v);
        }
    }
}
