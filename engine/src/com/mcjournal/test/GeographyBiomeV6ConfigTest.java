package com.mcjournal.test;

import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.terrain.GeographyBiomeV6Config;
import com.mcjournal.world.terrain.GeographyBiomeV6Config.BiomeScoringWeights;

import java.util.ArrayList;
import java.util.List;

/**
 * E5.4 Stage 2 Test Suite: Immutable {@link GeographyBiomeV6Config} validation
 * and canonical index alignment with {@link BiomeRegistry#createV3Registry()}.
 */
public class GeographyBiomeV6ConfigTest {

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.4 STAGE 2: V6 CONFIG VALIDATION TESTS       ");
        System.out.println("=========================================================");

        testDefaultMatchesCanonicalRegistryOrder();
        testDeepImmutabilityOfList();
        testValidationRejectsInvalidValues();

        System.out.println(">>> ALL V6 CONFIG VALIDATION TESTS PASSED! <<<\n");
    }

    private static void testDefaultMatchesCanonicalRegistryOrder() {
        System.out.print("[V6CFG-01] Default matches BiomeRegistry V3 canonical order... ");
        GeographyBiomeV6Config cfg = GeographyBiomeV6Config.DEFAULT;
        assert cfg.tau() == 0.10;
        assert cfg.biomes().size() == 10;

        List<Biome> regList = new ArrayList<>(BiomeRegistry.createV3Registry().getAll());
        assert regList.size() == 10;
        for (int i = 0; i < 10; i++) {
            assert cfg.weightsForIndex(i).biomeId().equals(regList.get(i).getId())
                : "Mismatch at index " + i + ": " + cfg.weightsForIndex(i).biomeId()
                  + " != " + regList.get(i).getId();
        }
        assert cfg.weightsForIndex(4).wClim() == 0.0; // ocean is hard-gated sole winner
        System.out.println("PASSED");
    }

    private static void testDeepImmutabilityOfList() {
        System.out.print("[V6CFG-02] Defensive copy & unmodifiable biomes list... ");
        List<BiomeScoringWeights> mutable = new ArrayList<>(GeographyBiomeV6Config.DEFAULT.biomes());
        GeographyBiomeV6Config cfg = new GeographyBiomeV6Config(0.10, mutable);

        // Mutating caller list after construction must not affect config
        mutable.clear();
        assert cfg.biomes().size() == 10;

        try {
            cfg.biomes().clear();
            throw new AssertionError("Expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
        System.out.println("PASSED");
    }

    private static void testValidationRejectsInvalidValues() {
        System.out.print("[V6CFG-03] Rejects NaN, Inf, negatives, wrong order & bounds... ");
        List<BiomeScoringWeights> base = GeographyBiomeV6Config.DEFAULT.biomes();

        expectIllegalArg(() -> new GeographyBiomeV6Config(0.0, base));
        expectIllegalArg(() -> new GeographyBiomeV6Config(-0.1, base));
        expectIllegalArg(() -> new GeographyBiomeV6Config(1.01, base));
        expectIllegalArg(() -> new GeographyBiomeV6Config(Double.NaN, base));
        expectIllegalArg(() -> new GeographyBiomeV6Config(Double.POSITIVE_INFINITY, base));
        expectIllegalArg(() -> new GeographyBiomeV6Config(0.10, null));
        expectIllegalArg(() -> new GeographyBiomeV6Config(0.10, base.subList(0, 9)));

        List<BiomeScoringWeights> swapped = new ArrayList<>(base);
        BiomeScoringWeights first = swapped.get(0);
        swapped.set(0, swapped.get(1));
        swapped.set(1, first);
        expectIllegalArg(() -> new GeographyBiomeV6Config(0.10, swapped));

        expectIllegalArg(() -> new BiomeScoringWeights(" ", 1, 0, 0, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", -0.01, 0, 0, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 4.01, 0, 0, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, 1.01, 0, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, -0.01, 0, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, 0, Double.NaN, 0, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, 0, 0, 4.1, 0, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, 0, 0, 0, -1, 0));
        expectIllegalArg(() -> new BiomeScoringWeights("plains", 1, 0, 0, 0, 0, 2.01));

        System.out.println("PASSED");
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
