package com.mcjournal.world.terrain;

import com.mcjournal.world.biome.Biome;

/**
 * Deterministic modifier that can adjust procedural terrain height or biome assignment
 * for authored regions, valleys, special landmarks, or future POI terrain preparation.
 */
public interface TerrainModifier {

    /**
     * Unique identifier/name of this modifier for diagnostics and serialization.
     */
    String getName();

    /**
     * Modifies the calculated height at world coordinate (wx, wz).
     * @param wx World block X
     * @param wz World block Z
     * @param currentHeight The procedural height calculated prior to this stage
     * @return The modified height
     */
    double modifyHeight(int wx, int wz, double currentHeight);

    /**
     * Optionally overrides or adapts the biome at world coordinate (wx, wz).
     * @param wx World block X
     * @param wz World block Z
     * @param currentBiome The procedurally selected biome
     * @return The modified or preserved biome
     */
    default Biome modifyBiome(int wx, int wz, Biome currentBiome) {
        return currentBiome;
    }

    /**
     * Cooperative contract declaring whether this modifier instance is deeply immutable
     * and safe to share lock-free across concurrent chunk-generation threads.
     *
     * <p>Defaults to {@code false} (fail-safe). Built-in immutable modifiers explicitly
     * override this to return {@code true}. Note that Java cannot enforce deep immutability
     * at compile time; implementations and lifecycle tests must uphold this contract.</p>
     */
    default boolean isImmutable() {
        return false;
    }

    /**
     * Returns an immutable snapshot of this modifier captured when a V6
     * {@link TerrainModifierPipeline} is frozen.
     *
     * <p>Returning {@code this} is valid only when {@link #isImmutable()} is {@code true}
     * and the class holds no mutable state. Stateful custom modifiers must return a distinct
     * immutable object sharing zero mutable references with the original modifier.</p>
     */
    default TerrainModifier snapshot() {
        return this;
    }
}

