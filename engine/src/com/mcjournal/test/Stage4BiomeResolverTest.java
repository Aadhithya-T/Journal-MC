package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.BiomeVisualPalette;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.environment.EnvironmentSampler;
import com.mcjournal.world.environment.EnvironmentSnapshot;
import com.mcjournal.world.environment.RegionalWeatherModel;
import com.mcjournal.world.environment.WeatherConfig;
import com.mcjournal.world.environment.WeatherEvalContext;
import com.mcjournal.world.structure.PlacementConstraints;
import com.mcjournal.world.structure.StructureDefinition;
import com.mcjournal.world.structure.StructurePlacement;
import com.mcjournal.world.structure.StructurePlacementManager;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.structure.StructureTemplate;
import com.mcjournal.world.terrain.GeographyBiomeV6Config;
import com.mcjournal.world.terrain.SpawnLocator;
import com.mcjournal.world.terrain.TerrainModifier;
import com.mcjournal.world.terrain.TerrainModifierPipeline;
import com.mcjournal.world.terrain.WorldGeographyField;
import com.mcjournal.world.terrain.WorldGeographyField.GeographySample;

import java.util.Arrays;

/**
 * E5.4 Stage 4 Test Suite: Authoritative V6 biome resolver, two-phase scoring contract,
 * selector-vs-softmax near-tie consistency, geography interpolation invariant,
 * modifier output validation, and 6-seed zero-mismatch consistency sweep.
 */
public class Stage4BiomeResolverTest {

    private static final long[] AUDIT_SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.4 STAGE 4: AUTHORITATIVE BIOME RESOLVER     ");
        System.out.println("=========================================================");

        testHelpersAndReversedSmoothstep();
        testSoftmaxInputValidationAndEdgeCases();
        testSevenSyntheticScoringCases();
        testGeographyInterpolationInvariant();
        testModifierOverrideAlignmentAndValidation();
        testDirectSixConsumerAgreementAtControlledCoordinate();
        testSixSeedZeroMismatchAndHardGates();
        testV5ConsumerBehaviorUnchanged();

        System.out.println(">>> ALL STAGE 4 BIOME RESOLVER TESTS PASSED! <<<\n");
    }

    private static void testHelpersAndReversedSmoothstep() {
        System.out.print("[S4-01] invSmoothstep endpoints & reversed smoothstep guard... ");
        assert BiomeSampler.invSmoothstep(10.0, 80.0, 0.0) == 1.0;
        assert BiomeSampler.invSmoothstep(10.0, 80.0, 10.0) == 1.0;
        assert Math.abs(BiomeSampler.invSmoothstep(10.0, 80.0, 45.0) - 0.5) < 1e-12;
        assert BiomeSampler.invSmoothstep(10.0, 80.0, 80.0) == 0.0;
        assert BiomeSampler.invSmoothstep(10.0, 80.0, 120.0) == 0.0;

        try {
            BiomeSampler.smoothstepChecked(80.0, 10.0, 45.0);
            throw new AssertionError("Expected IllegalArgumentException for reversed smoothstep edges");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            BiomeSampler.invSmoothstep(50.0, 50.0, 50.0);
            throw new AssertionError("Expected IllegalArgumentException for equal smoothstep edges");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        System.out.println("PASSED");
    }

    private static void testSoftmaxInputValidationAndEdgeCases() {
        System.out.print("[S4-01b] Softmax validation, 1-ULP sum, extreme deltas & multi-ties... ");
        double[] valid = filledInf();
        valid[0] = 0.0;
        float[] out = new float[10];

        // Validation guards
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(null, 0, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(new double[9], 0, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, 0.10, null));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, 0.10, new float[9]));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, -1, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 10, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 1, 0.10, out)); // +Infinity selected
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, 0.0, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, -0.1, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, Double.NaN, out));
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(valid, 0, Double.POSITIVE_INFINITY, out));

        double[] withNegInf = valid.clone();
        withNegInf[3] = Double.NEGATIVE_INFINITY;
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(withNegInf, 0, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.selectMinScoreIndex(withNegInf));

        double[] withNaN = valid.clone();
        withNaN[4] = Double.NaN;
        expectIllegalArg(() -> BiomeSampler.scoresToSoftmaxWeights(withNaN, 0, 0.10, out));
        expectIllegalArg(() -> BiomeSampler.selectMinScoreIndex(withNaN));

        // 1. Single eligible biome
        BiomeSampler.scoresToSoftmaxWeights(valid, 0, 0.10, out);
        assertValidWeights(out, 0);
        assert out[0] == 1.0f;

        // 2. Extremely large score differences (no overflow/underflow/NaN)
        double[] huge = filledInf();
        huge[3] = 0.0;
        huge[7] = 1e9;
        huge[8] = 1e30;
        huge[9] = 1e300;
        BiomeSampler.scoresToSoftmaxWeights(huge, 3, 0.10, out);
        assertValidWeights(out, 3);
        assert out[3] == 1.0f && out[7] == 0.0f && out[8] == 0.0f && out[9] == 0.0f;

        // 3. Multiple earlier indices tied at float32 equality with selectedIdx = 5
        double[] multiTie = filledInf();
        multiTie[0] = -0.10000000000;
        multiTie[1] = -0.10000000000;
        multiTie[2] = -0.10000000000;
        multiTie[5] = -0.10000000005; // wins by 5e-11 > 1e-12, rounds equal in float32
        int selMulti = BiomeSampler.selectMinScoreIndex(multiTie);
        assert selMulti == 5;
        BiomeSampler.scoresToSoftmaxWeights(multiTie, selMulti, 0.10, out);
        assertValidWeights(out, 5);

        // 4. Smallest representable positive tail weight (exp(-14.0) ~ 8.3e-7 and exp(-69.9) ~ 4.4e-31)
        double[] tinyTail = filledInf();
        tinyTail[2] = 0.0;
        tinyTail[6] = 69.9 * 0.10; // ~exp(-69.9)
        BiomeSampler.scoresToSoftmaxWeights(tinyTail, 2, 0.10, out);
        assertValidWeights(out, 2);

        // 5. Full 10-way tie selects index 0
        double[] allTie = new double[10];
        Arrays.fill(allTie, -0.25);
        int selAll = BiomeSampler.selectMinScoreIndex(allTie);
        assert selAll == 0;
        BiomeSampler.scoresToSoftmaxWeights(allTie, selAll, 0.10, out);
        assertValidWeights(out, 0);

        // 6. Explicit mix of negative finite scores and +Infinity (ineligible) entries is valid
        double[] negPlusInf = filledInf();
        negPlusInf[1] = -0.40;
        negPlusInf[6] = -0.35;
        int selNegInf = BiomeSampler.selectMinScoreIndex(negPlusInf);
        assert selNegInf == 1;
        BiomeSampler.scoresToSoftmaxWeights(negPlusInf, selNegInf, 0.10, out);
        assertValidWeights(out, 1);
        for (int i = 0; i < 10; i++) {
            if (i != 1 && i != 6) assert out[i] == 0.0f : "+Infinity entry must have exact 0.0f weight";
        }
        System.out.println("PASSED");
    }

    private static void assertValidWeights(float[] weights, int expectedIdx) {
        assert BiomeSampler.argmaxFirst(weights) == expectedIdx
            : "Expected argmaxFirst=" + expectedIdx + ", got " + BiomeSampler.argmaxFirst(weights);
        double sum = 0.0;
        for (int i = 0; i < weights.length; i++) {
            assert Float.isFinite(weights[i]) : "Non-finite weight at " + i + ": " + weights[i];
            assert weights[i] >= 0.0f : "Negative weight at " + i + ": " + weights[i];
            sum += weights[i];
        }
        assert Math.abs(sum - 1.0) <= 1e-5 : "Weight sum drifted from 1.0: " + sum;
    }

    private static void testSevenSyntheticScoringCases() {
        System.out.print("[S4-02] 7 synthetic scoring tests (incl. pre-clamp & near-ties)... ");
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        BiomeSampler bs = new BiomeSampler(reg, new ClimateSampler(20261223L), null, GeographyBiomeV6Config.DEFAULT);
        double[] scores = new double[10];
        float[] weights = new float[10];

        // 1. Shallow inland depression (Y=60, cont=-0.10, NOT marine)
        bs.evaluateV6Scores(60.0, 0.1, new ClimateParameters(0.15, 0.10, -0.10),
            sample(60f, 120f, 0f, -1f, -1f, 0.1f, 6f, 0f, 0f, 0f, 2f, (short) 5, (short) -1,
                (byte) 2, (byte) 1, (byte) (WorldGeographyField.FLAG_SUBMERGED | WorldGeographyField.FLAG_INLAND_DEPRESSION)),
            scores);
        int b1 = BiomeSampler.selectMinScoreIndex(scores);
        assert b1 != 4 && b1 != 3 && b1 != 5 && b1 != 9 : "Unexpected biome for shallow inland dep: " + b1;
        assert Double.isFinite(scores[b1]);

        // 2. Deep inland depression (Y=48, cont=-0.35, cool wet, NOT marine)
        bs.evaluateV6Scores(48.0, 0.1, new ClimateParameters(-0.15, 0.35, -0.35),
            sample(48f, 200f, 0f, -1.5f, -1.5f, 0.1f, 8f, 0f, 0f, 0f, 14f, (short) 6, (short) -1,
                (byte) 3, (byte) 1, (byte) (WorldGeographyField.FLAG_SUBMERGED | WorldGeographyField.FLAG_INLAND_DEPRESSION)),
            scores);
        int b2 = BiomeSampler.selectMinScoreIndex(scores);
        assert b2 != 4 && b2 != 3 && b2 != 5 && b2 != 9 : "Unexpected biome for deep inland dep: " + b2;
        assert Double.isFinite(scores[b2]);

        // 3. Submerged cell with cont >= 0 (Y=55, cont=+0.25, NOT marine)
        bs.evaluateV6Scores(55.0, 0.1, new ClimateParameters(0.20, 0.05, 0.25),
            sample(55f, 300f, 0f, -1f, -1f, 0.1f, 5f, 0f, 0f, 0f, 7f, (short) 7, (short) -1,
                (byte) 2, (byte) 0, (byte) (WorldGeographyField.FLAG_SUBMERGED | WorldGeographyField.FLAG_INLAND_DEPRESSION)),
            scores);
        int b3 = BiomeSampler.selectMinScoreIndex(scores);
        assert b3 != 4 && Double.isFinite(scores[b3]);

        // 4. Qualifying ocean cell (Y=50, FLAG_MAIN_OCEAN) -> sole finite winner = ocean (4)
        bs.evaluateV6Scores(50.0, 0.0, new ClimateParameters(0.0, 0.3, -0.45),
            sample(50f, 0f, 0f, 0f, 0f, 0.05f, 2f, 0f, 0f, 0f, 12f, (short) 0, (short) -1,
                (byte) 0, (byte) 0, (byte) (WorldGeographyField.FLAG_SUBMERGED | WorldGeographyField.FLAG_MAIN_OCEAN)),
            scores);
        assert BiomeSampler.selectMinScoreIndex(scores) == 4 && scores[4] == 0.0;
        for (int i = 0; i < 10; i++) if (i != 4) assert Double.isInfinite(scores[i]);
        BiomeSampler.scoresToSoftmaxWeights(scores, 4, 0.10, weights);
        assert weights[4] == 1.0f && BiomeSampler.argmaxFirst(weights) == 4;

        // 5. Dry land cell (Y=68) -> plains eligible, ocean infinite; on neutral-dry climate plains (0) wins
        bs.evaluateV6Scores(68.0, 0.0, new ClimateParameters(0.22, -0.08, 0.20),
            sample(68f, 250f, 200f, 0f, 0f, 0.05f, 4f, 0f, 0f, 0f, 0f, (short) -1, (short) -1,
                (byte) 0, (byte) 0, (byte) 0),
            scores);
        assert Double.isInfinite(scores[4]) && Double.isFinite(scores[0]);
        assert BiomeSampler.selectMinScoreIndex(scores) == 0;

        // Verify plains/mountains are fallback candidates, NOT forced winners: hot dry land elects desert (3)
        bs.evaluateV6Scores(68.0, 0.0, new ClimateParameters(0.55, -0.50, 0.24),
            sample(68f, 250f, 200f, 0f, 0f, 0.05f, 4f, 0f, 0f, 0f, 0f, (short) -1, (short) -1,
                (byte) 0, (byte) 0, (byte) 0),
            scores);
        assert Double.isFinite(scores[0]) && BiomeSampler.selectMinScoreIndex(scores) == 3;

        // 6. Zero/negative pre-clamp tie test: -0.35 MUST beat -0.05 regardless of canonical index
        double[] neg = filledInf();
        neg[2] = -0.05;
        neg[5] = -0.35;
        assert BiomeSampler.selectMinScoreIndex(neg) == 5 : "Unclamped -0.35 must beat -0.05";
        BiomeSampler.scoresToSoftmaxWeights(neg, 5, 0.10, weights);
        assert BiomeSampler.argmaxFirst(weights) == 5;

        double[] negRev = filledInf();
        negRev[2] = -0.35;
        negRev[5] = -0.05;
        assert BiomeSampler.selectMinScoreIndex(negRev) == 2;
        BiomeSampler.scoresToSoftmaxWeights(negRev, 2, 0.10, weights);
        assert BiomeSampler.argmaxFirst(weights) == 2;

        // 7. Selector-vs-softmax near-tie consistency in BOTH canonical-index orders!
        // (a) Biome 5 slightly lower (-0.0500000000005) than Biome 2 (-0.0500000000000), diff = 5e-13 < 1e-12
        //     Selector keeps index 2; softmax MUST also report argmaxFirst == 2!
        double[] tieA = filledInf();
        tieA[2] = -0.0500000000000;
        tieA[5] = -0.0500000000005;
        int selA = BiomeSampler.selectMinScoreIndex(tieA);
        assert selA == 2 : "Expected canonical index 2 on <1e-12 tie, got " + selA;
        BiomeSampler.scoresToSoftmaxWeights(tieA, selA, 0.10, weights);
        assert BiomeSampler.argmaxFirst(weights) == selA
            : "Near-tie order A violated argmax==selected: argmax=" + BiomeSampler.argmaxFirst(weights) + " sel=" + selA;

        // (b) Biome 5 strictly beats Biome 2 by 5e-11 (> 1e-12, yet rounds to equal float32 exp!)
        //     Selector picks index 5; 1-ULP guard guarantees argmaxFirst == 5!
        double[] tieB = filledInf();
        tieB[2] = -0.05000000000;
        tieB[5] = -0.05000000005;
        int selB = BiomeSampler.selectMinScoreIndex(tieB);
        assert selB == 5 : "Expected index 5 winning by 5e-11, got " + selB;
        BiomeSampler.scoresToSoftmaxWeights(tieB, selB, 0.10, weights);
        assert BiomeSampler.argmaxFirst(weights) == selB
            : "Near-tie order B violated argmax==selected: argmax=" + BiomeSampler.argmaxFirst(weights) + " sel=" + selB;

        // (c) Biome 2 slightly lower than Biome 5 by 5e-13 < 1e-12
        double[] tieC = filledInf();
        tieC[2] = -0.0500000000005;
        tieC[5] = -0.0500000000000;
        int selC = BiomeSampler.selectMinScoreIndex(tieC);
        assert selC == 2;
        BiomeSampler.scoresToSoftmaxWeights(tieC, selC, 0.10, weights);
        assert BiomeSampler.argmaxFirst(weights) == selC;

        System.out.println("PASSED");
    }

    private static void testGeographyInterpolationInvariant() {
        System.out.print("[S4-03] Nearby qualifying ocean cannot make inland depression marine... ");
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        BiomeSampler bs = new BiomeSampler(reg, new ClimateSampler(20261223L), null, GeographyBiomeV6Config.DEFAULT);
        double[] scores = new double[10];
        // distQualifyingOcean = 5.0 (right next to ocean!), yet flags = INLAND_DEPRESSION (not marine!)
        bs.evaluateV6Scores(54.0, 0.0, new ClimateParameters(0.0, 0.2, -0.45),
            sample(54f, 5f, 0f, -2f, -2f, 0.1f, 8f, 0f, 0f, 0f, 8f, (short) 5, (short) -1,
                (byte) 3, (byte) 0, (byte) (WorldGeographyField.FLAG_SUBMERGED | WorldGeographyField.FLAG_INLAND_DEPRESSION)),
            scores);
        assert Double.isInfinite(scores[4]) : "ocean must remain +INFINITY when marine flag is absent";
        assert BiomeSampler.selectMinScoreIndex(scores) != 4;
        System.out.println("PASSED");
    }

    private static void testModifierOverrideAlignmentAndValidation() {
        System.out.print("[S4-04] Biome modifier override alignment & null/unregistered rejection... ");
        long seed = 20261223L;
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        Biome forest = reg.get("forest");

        // Force plains -> forest override and verify resolveBiomeAt AND visual weights agree
        TerrainModifierPipeline pOverride = new TerrainModifierPipeline();
        pOverride.addModifier(new TerrainModifier() {
            @Override public String getName() { return "force_forest"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) {
                return "plains".equals(cur.getId()) ? forest : cur;
            }
        });
        TerrainGenerator gen = new TerrainGenerator(seed, b6, reg, pOverride, null);
        float[] weights = new float[10];
        int forcedCount = 0;
        for (int wz = 200; wz < 2200; wz += 50) {
            for (int wx = 200; wx < 2200; wx += 50) {
                Biome resolved = gen.resolveBiomeAt(wx, wz);
                assert !"plains".equals(resolved.getId()) : "Override should have replaced plains";
                gen.sampleBiomeVisualWeights(wx, wz, weights);
                int amax = BiomeSampler.argmaxFirst(weights);
                assert gen.getBiomeSampler().getV6BiomeAt(amax).getId().equals(resolved.getId())
                    : "Visual argmax diverged from overridden biome at (" + wx + "," + wz + ")";
                if ("forest".equals(resolved.getId())) forcedCount++;
            }
        }
        assert forcedCount > 0;

        // Null modifier return must throw IllegalStateException
        TerrainModifierPipeline pNull = new TerrainModifierPipeline();
        pNull.addModifier(new TerrainModifier() {
            @Override public String getName() { return "null_biome"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) { return null; }
        });
        TerrainGenerator gNull = new TerrainGenerator(seed, b6, reg, pNull, null);
        expectIllegalState(() -> gNull.resolveBiomeAt(1250, 1250));

        // Unregistered biome return must throw IllegalStateException
        Biome rogue = Biome.builder("rogue_biome", "Rogue").climate(0, 0, 0).terrain(64, 4, 1).build();
        TerrainModifierPipeline pRogue = new TerrainModifierPipeline();
        pRogue.addModifier(new TerrainModifier() {
            @Override public String getName() { return "rogue_biome"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) { return rogue; }
        });
        TerrainGenerator gRogue = new TerrainGenerator(seed, b6, reg, pRogue, null);
        expectIllegalState(() -> gRogue.resolveBiomeAt(1250, 1250));
        expectIllegalState(() -> gRogue.sampleBiomeVisualWeights(1250, 1250, weights));

        // Spoofed distinct Biome instance reusing an already-registered ID must throw IllegalStateException
        Biome spoofForest = Biome.builder("forest", "Spoofed Forest").climate(0, 0, 0).terrain(64, 4, 1).build();
        TerrainModifierPipeline pSpoof = new TerrainModifierPipeline();
        pSpoof.addModifier(new TerrainModifier() {
            @Override public String getName() { return "spoof_forest"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) { return spoofForest; }
        });
        TerrainGenerator gSpoof = new TerrainGenerator(seed, b6, reg, pSpoof, null);
        expectIllegalState(() -> gSpoof.resolveBiomeAt(1250, 1250));
        expectIllegalState(() -> gSpoof.sampleBiomeVisualWeights(1250, 1250, weights));
        System.out.println("PASSED");
    }

    private static void testDirectSixConsumerAgreementAtControlledCoordinate() {
        System.out.print("[S4-04b] Direct 6-consumer agreement under modifier override... ");
        long seed = 20261223L;
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        Biome desert = reg.get("desert");

        // Locate a dry interior cell where base V6 biome is NOT desert and elevation is gentle
        TerrainGenerator baseGen = new TerrainGenerator(seed, b6, reg, TerrainModifierPipeline.empty(), null);
        int cellX = 6, cellZ = 6; // cellSize = 128 => world around [768..896]
        StructureTemplate tpl = new StructureTemplate.Builder(1, 1, 1)
            .setBlock(0, 0, 0, Blocks.COBBLESTONE.getDefaultState()).build();
        PlacementConstraints anyDesert = PlacementConstraints.builder()
            .allowBiome("desert").elevation(40, 220).maxSlope(32).minBoundaryDistance(16)
            .spawnExclusionRadius(0).allowWater(true).build();
        StructureDefinition probeDef = new StructureDefinition("probe_desert", "Probe Desert", tpl, anyDesert, 128, 1.0);
        StructureRegistry baseReg = new StructureRegistry();
        baseReg.register(probeDef);
        StructurePlacement basePlacement = new StructurePlacementManager(seed, b6, baseGen, baseReg)
            .evaluateCell(probeDef, cellX, cellZ);

        // Compute the exact probe center evaluated by StructurePlacementManager
        int margin = 4;
        int targetX = 800, targetZ = 800;
        if (basePlacement != null) {
            targetX = basePlacement.getOriginX();
            targetZ = basePlacement.getOriginZ();
        }
        String baseBiomeId = baseGen.resolveBiomeAt(targetX, targetZ).getId();

        // Force the entire cell to canonical registered `desert` instance via TerrainModifier
        int boxMinX = cellX * 128, boxMaxX = boxMinX + 127;
        int boxMinZ = cellZ * 128, boxMaxZ = boxMinZ + 127;
        TerrainModifierPipeline overridePipe = new TerrainModifierPipeline();
        overridePipe.addModifier(new TerrainModifier() {
            @Override public String getName() { return "cell_desert_override"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) {
                return (wx >= boxMinX && wx <= boxMaxX && wz >= boxMinZ && wz <= boxMaxZ) ? desert : cur;
            }
        });
        StructureRegistry ovReg = new StructureRegistry();
        ovReg.register(probeDef);
        TerrainGenerator ovGen = new TerrainGenerator(seed, b6, reg, overridePipe, ovReg);

        // 1. resolveBiomeAt()
        Biome resolved = ovGen.resolveBiomeAt(targetX, targetZ);
        assert resolved == desert;

        // 2. Visual weights argmax
        float[] weights = new float[10];
        ovGen.sampleBiomeVisualWeights(targetX, targetZ, weights);
        assertValidWeights(weights, ovGen.getBiomeSampler().indexOf(desert));

        // 3. StructurePlacementManager accepts overridden `desert` (probe cell inside override box)
        StructurePlacement ovPlacement = ovGen.getStructureManager().evaluateCell(probeDef, cellX, cellZ);
        assert ovPlacement != null : "StructurePlacementManager must see overridden desert biome (was " + baseBiomeId + ")";

        // 4. EnvironmentSampler uncached snapshot sees overridden `desert`
        RegionalWeatherModel weather = new RegionalWeatherModel(seed, WeatherConfig.DEFAULT);
        EnvironmentSampler envSampler = new EnvironmentSampler(weather, ovGen, b6);
        EnvironmentSnapshot env = envSampler.snapshotUncached(0.0, targetX, 70.0, targetZ, null, WeatherEvalContext.NATURAL);
        assert "desert".equals(env.biomeId()) : "EnvironmentSampler mismatch: " + env.biomeId();

        // 5. Chunk generation pass uses overridden `desert` (surface block on dry non-alpine column == SAND)
        int cx = Math.floorDiv(targetX, Chunk.SIZE);
        int cz = Math.floorDiv(targetZ, Chunk.SIZE);
        int lx = Math.floorMod(targetX, Chunk.SIZE);
        int lz = Math.floorMod(targetZ, Chunk.SIZE);
        Chunk chunk = ovGen.generateChunk(cx, cz);
        int sy = ovGen.computeHeight(targetX, targetZ);
        assert sy > TerrainGenerator.SEA_LEVEL && sy < 120
            : "Controlled override target must be dry non-alpine terrain, got y=" + sy;
        assert chunk.getBlockState(lx, sy, lz).getStateId() == Blocks.SAND.getDefaultState().getStateId()
            : "Chunk surface mismatch under desert override at y=" + sy;

        // 6. Execute SpawnLocator.findSafeSpawn() directly under a modifier override forcing the
        //    entire default r<=64 spawn box [1186..1314]x[1186..1314] to canonical `ocean`.
        //    SpawnLocator MUST call resolveBiomeAt(), reject the overridden zone, and relocate outside r=64!
        Biome ocean = reg.get("ocean");
        TerrainModifierPipeline spawnOverride = new TerrainModifierPipeline();
        spawnOverride.addModifier(new TerrainModifier() {
            @Override public String getName() { return "spawn_box_ocean"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) {
                return (Math.abs(wx - 1250) <= 64 && Math.abs(wz - 1250) <= 64) ? ocean : cur;
            }
        });
        TerrainGenerator spawnGen = new TerrainGenerator(seed, b6, reg, spawnOverride, null);
        SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(spawnGen, b6);
        int chebDist = Math.max(Math.abs(sp.x() - 1250), Math.abs(sp.z() - 1250));
        assert chebDist > 64 : "SpawnLocator did not reject overridden ocean spawn box (pos=" + sp + ")";
        String spBiome = spawnGen.resolveBiomeAt(sp.x(), sp.z()).getId();
        assert !"ocean".equals(spBiome) && !"mirror_tarn".equals(spBiome) && !"mountains".equals(spBiome)
            : "SpawnLocator landed in disallowed biome: " + spBiome;
        assert !baseBiomeId.equals("desert") : "Test must actually flip a non-desert cell to desert";
        assert margin == 4;
        System.out.println("PASSED");
    }

    private static void testSixSeedZeroMismatchAndHardGates() {
        System.out.println("[S4-05] 6-seed V6 consistency sweep (0.00% mismatch & hard gates):");
        float[] weights = new float[10];
        for (long seed : AUDIT_SEEDS) {
            WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            TerrainGenerator gen = new TerrainGenerator(seed, b6);
            BiomeSampler bs = gen.getBiomeSampler();
            WorldGeographyField gf = gen.getGeographyField();
            int checked = 0, mismatch = 0, dryOcean = 0, inlandCoast = 0, badTarn = 0;
            int coastTotal = 0, coastNear60 = 0, gentleShoreTotal = 0, gentleShoreCoast = 0;

            for (int wz = 50; wz < 2450; wz += 40) {
                for (int wx = 50; wx < 2450; wx += 40) {
                    Biome resolved = gen.resolveBiomeAt(wx, wz);
                    gen.sampleBiomeVisualWeights(wx, wz, weights);
                    int amax = BiomeSampler.argmaxFirst(weights);
                    if (!bs.getV6BiomeAt(amax).getId().equals(resolved.getId())) mismatch++;

                    GeographySample gs = gf.sample(wx, wz);
                    double preY = Math.clamp(gen.sampleDetailV3(wx, wz).preRiverRawHeight(), 40.0, 245.0);
                    String id = resolved.getId();
                    if ("ocean".equals(id) && (preY > 62.0 || !gs.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK))) {
                        dryOcean++;
                    }
                    if ("driftcoast".equals(id)) {
                        coastTotal++;
                        if (gs.distQualifyingOcean() <= 60.0f) coastNear60++;
                        if (gs.distQualifyingOcean() > 80.0f) inlandCoast++;
                    }
                    if (gs.distQualifyingOcean() > 0.0f && gs.distQualifyingOcean() <= 15.0f
                        && preY >= 63.0 && preY <= 72.0 && gs.slope() <= 0.45f) {
                        gentleShoreTotal++;
                        if ("driftcoast".equals(id)) gentleShoreCoast++;
                    }
                    if ("mirror_tarn".equals(id) && !gs.hasFlag(WorldGeographyField.FLAG_ALPINE_BASIN_COHERENT)) badTarn++;
                    checked++;
                }
            }
            assert mismatch == 0 : "Visual/primary mismatch on seed " + seed + ": " + mismatch;
            assert dryOcean == 0 : "Dry or non-marine ocean on seed " + seed + ": " + dryOcean;
            assert inlandCoast == 0 : "Driftcoast > 80m on seed " + seed + ": " + inlandCoast;
            assert badTarn == 0 : "Mirror Tarn outside Tier-3 on seed " + seed + ": " + badTarn;
            double near60Pct = (coastTotal > 0) ? (100.0 * coastNear60 / coastTotal) : 0.0;
            double gentlePct = (gentleShoreTotal > 0) ? (100.0 * gentleShoreCoast / gentleShoreTotal) : 0.0;
            System.out.printf(
                "  seed=%-10d | checked=%d | mismatch=0 | dryOcean=0 | coast>80m=0 | badTarn=0 | coast<=60m=%.1f%% (%d/%d) | gentleShore=%.1f%% (%d/%d)%n",
                seed, checked, near60Pct, coastNear60, coastTotal, gentlePct, gentleShoreCoast, gentleShoreTotal
            );
        }
        System.out.println("  PASSED (6/6 seeds 0.00% mismatch & hard gates clean)");
    }

    private static void testV5ConsumerBehaviorUnchanged() {
        System.out.print("[S4-06] V5 visual palette untouched & CURRENT_GENERATION_VERSION==6... ");
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 6;
        WorldBounds b5 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 5));
        TerrainGenerator g5 = new TerrainGenerator(20261223L, b5);
        BiomeVisualPalette.BlendedTints viaGen = new BiomeVisualPalette.BlendedTints();
        BiomeVisualPalette.BlendedTints viaLegacy = new BiomeVisualPalette.BlendedTints();
        BiomeVisualPalette.sampleBlended(g5, 1250, 1250, viaGen);
        BiomeVisualPalette.sampleBlended(g5.getBiomeSampler(), 1250, 1250, viaLegacy);
        assert Float.compare(viaGen.grassR, viaLegacy.grassR) == 0
            && Float.compare(viaGen.foliageG, viaLegacy.foliageG) == 0
            && Float.compare(viaGen.waterB, viaLegacy.waterB) == 0;
        System.out.println("PASSED");
    }

    private static double[] filledInf() {
        double[] arr = new double[10];
        Arrays.fill(arr, Double.POSITIVE_INFINITY);
        return arr;
    }

    private static GeographySample sample(
        float y, float dQ, float dA, float t30, float t60, float slp, float r60, float vd,
        float rc, float sc, float dd, short subId, short alpId, byte r10, byte r20, byte flags
    ) {
        return new GeographySample(y, dQ, dA, t30, t60, slp, r60, vd, rc, sc, dd, subId, alpId, r10, r20, flags);
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // ok
        }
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
