package com.mcjournal.world;

/**
 * Immutable configuration defining finite world spatial dimensions, seed,
 * generation version, boundary type, and initial spawn point.
 */
public record WorldConfiguration(
    int width,
    int depth,
    int height,
    long seed,
    int generationVersion,
    BoundaryType boundaryType,
    int spawnX,
    int spawnY,
    int spawnZ
) {

    public enum BoundaryType {
        NATURAL,
        BARRIER,
        VOID
    }

    public static final int DEFAULT_WIDTH = 2500;
    public static final int DEFAULT_DEPTH = 2500;
    public static final int DEFAULT_HEIGHT = 256;
    /** Frozen V1 legacy terrain & vegetation version (preserves pre-V1 SHA-256 baseline and existing saves). */
    public static final int LEGACY_GENERATION_VERSION = 1;
    /** Frozen V2 organic cross-chunk vegetation & biome-weighted flora generation version. */
    public static final int VEGETATION_GENERATION_VERSION = 2;
    /** V3 large-scale terrain, mountain massifs, ridgelines, valleys, passes & interior rivers. */
    public static final int TERRAIN_GENERATION_VERSION = 3;
    /** V4 ecological flora & altitude-aware vegetation. */
    public static final int ECOLOGY_GENERATION_VERSION = 4;
    /** V5 hybrid regional climate, rebalanced massifs, and smooth continuous biome scoring. */
    public static final int HYBRID_TERRAIN_GENERATION_VERSION = 5;
    /** V6 geography-coupled biome classification and distribution (activated in E5.4 Stage 9). */
    public static final int GEOGRAPHY_BIOME_GENERATION_VERSION = 6;
    /** V7 hydrology-coupled water surfaces, drainage routing, rivers, and lakes (inactive until E5.5 Stage 7). */
    public static final int HYDROLOGY_GENERATION_VERSION = 7;
    /** Generation version assigned to newly created worlds (V6 active as of E5.4 Stage 9). */
    public static final int CURRENT_GENERATION_VERSION = GEOGRAPHY_BIOME_GENERATION_VERSION;
    /**
     * Kept at {@link #LEGACY_GENERATION_VERSION} so {@code WorldBounds.DEFAULT}, legacy migrations,
     * and existing V1 tests retain exact bit-for-bit parity with pre-V1 worlds.
     */
    public static final int DEFAULT_GENERATION_VERSION = LEGACY_GENERATION_VERSION;
    public static final int DEFAULT_SPAWN_X = 1250;
    public static final int DEFAULT_SPAWN_Y = 66;
    public static final int DEFAULT_SPAWN_Z = 1250;

    public WorldConfiguration {
        if (width <= 0 || depth <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                "World dimensions must be strictly positive: width=" + width + ", depth=" + depth + ", height=" + height
            );
        }
        if (generationVersion < 1) {
            throw new IllegalArgumentException(
                "generationVersion must be >= 1, got: " + generationVersion
            );
        }
        if (boundaryType == null) {
            boundaryType = BoundaryType.NATURAL;
        }
    }

    /**
     * Creates a default legacy-compatible V1 world configuration ({@code generationVersion = 1}).
     */
    public static WorldConfiguration createDefault(long seed) {
        return createWithGenerationVersion(seed, DEFAULT_GENERATION_VERSION);
    }

    /**
     * Creates a world configuration using the latest generation version for newly created worlds
     * ({@code generationVersion = CURRENT_GENERATION_VERSION}).
     */
    public static WorldConfiguration createCurrent(long seed) {
        return createWithGenerationVersion(seed, CURRENT_GENERATION_VERSION);
    }

    /**
     * Creates a standard finite world configuration with an explicit generation version.
     */
    public static WorldConfiguration createWithGenerationVersion(long seed, int generationVersion) {
        return new WorldConfiguration(
            DEFAULT_WIDTH,
            DEFAULT_DEPTH,
            DEFAULT_HEIGHT,
            seed,
            generationVersion,
            BoundaryType.NATURAL,
            DEFAULT_SPAWN_X,
            DEFAULT_SPAWN_Y,
            DEFAULT_SPAWN_Z
        );
    }

    public static WorldConfiguration of(int width, int depth, int height, long seed) {
        return new WorldConfiguration(
            width,
            depth,
            height,
            seed,
            DEFAULT_GENERATION_VERSION,
            BoundaryType.NATURAL,
            width / 2,
            DEFAULT_SPAWN_Y,
            depth / 2
        );
    }
}
