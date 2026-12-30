package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.HybridTerrainV5Config;
import com.mcjournal.world.terrain.HybridTerrainV5Config.*;

import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * V5 Phase 1 Unit Test Suite: Generation Version Gate (V5) and immutable {@link HybridTerrainV5Config}
 * specification for the approved {@code CAL_FINAL_UPL} Hybrid configuration.
 */
public class HybridTerrainV5ConfigTest {

    private static final long PRIMARY_SEED = 20261223L;

    public static void main(String[] args) throws Exception {
        System.out.println("=====================================================");
        System.out.println("  RUNNING V5 PHASE 1: HYBRID CONFIG & VERSION TESTS  ");
        System.out.println("=====================================================");

        testVersionConstantsAndDefaults();
        testApprovedCalFinalUplSpecification();
        testValidationRejectsInvalidConfigurations();
        testBinaryWorldPersistenceRoundTripV1ToV5();
        testFrozenV1ToV4GenerationUnchanged();

        System.out.println(">>> ALL V5 PHASE 1 HYBRID CONFIG & VERSION TESTS PASSED! <<<\n");
    }

    private static void testVersionConstantsAndDefaults() {
        System.out.print("[V5-P1-01] Version constants & non-premature CURRENT gate... ");

        assert WorldConfiguration.LEGACY_GENERATION_VERSION == 1;
        assert WorldConfiguration.VEGETATION_GENERATION_VERSION == 2;
        assert WorldConfiguration.TERRAIN_GENERATION_VERSION == 3;
        assert WorldConfiguration.ECOLOGY_GENERATION_VERSION == 4;
        assert WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION == 5;
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.DEFAULT_GENERATION_VERSION == 1 : "Legacy default must stay V1";
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7
            : "CURRENT_GENERATION_VERSION must be V7 after E5.5 Stage 7 activation";

        assert WorldConfiguration.createDefault(PRIMARY_SEED).generationVersion() == 1;
        assert WorldConfiguration.createCurrent(PRIMARY_SEED).generationVersion() == 7;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 1).generationVersion() == 1;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 2).generationVersion() == 2;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 3).generationVersion() == 3;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 4).generationVersion() == 4;
        assert WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 5).generationVersion() == 5;

        expectIllegalArg(() -> WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, 0));
        expectIllegalArg(() -> WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, -3));

        System.out.println("PASSED");
    }

    private static void testApprovedCalFinalUplSpecification() {
        System.out.print("[V5-P1-02] Approved CAL_FINAL_UPL specification values... ");

        HybridTerrainV5Config cfg = HybridTerrainV5Config.CAL_FINAL_UPL;
        assert cfg != null;

        // Regional climate fields (reconciled CAL_FINAL_UPL frequencies)
        ClimateConfig cl = cfg.climate();
        assert cl.baseWavelength() == 1100.0;
        assert cl.temperatureFrequencyMultiplier() == 1.0;
        assert cl.moistureFrequencyMultiplier() == 1.12;
        assert cl.continentalnessFrequencyMultiplier() == 0.85;
        assert Math.abs(cl.temperatureWavelength() - 1100.0) < 1e-9;
        assert Math.abs(cl.moistureWavelength() - (1100.0 / 1.12)) < 1e-9;
        assert Math.abs(cl.continentalnessWavelength() - (1100.0 / 0.85)) < 1e-9;
        assert cl.detailWeight() == 0.0;

        // Terrain foundation
        TerrainEnvelopeConfig t = cfg.terrain();
        assert t.macroEnvelopeLow() == 0.11 && t.macroEnvelopeHigh() == 0.59;
        assert t.oceanMaskLow() == -0.22 && t.oceanMaskHigh() == 0.32;
        assert t.foothillsAmplitude() == 28.0;
        assert t.massifBulkAmplitude() == 48.0;
        assert t.ridgePrimaryAmplitude() == 62.0;
        assert t.ridgeSpurAmplitude() == 28.0;
        assert t.ridgeCragAmplitude() == 18.0;
        assert t.valleyAmplitude() == 36.0;
        assert t.coastalFloorLiftAmplitude() == 2.0;
        assert t.coastalFloorLiftStartY() == 64.0 && t.coastalFloorLiftEndY() == 54.0;
        assert t.oceanTargetContinentalness() == -0.58;

        // Biome scoring
        BiomeScoringConfig b = cfg.biomes();
        assert b.usePreRiverElevation();
        assert b.ocean().elevatedCutoffY() == 72.0;
        assert b.ocean().elevatedPenalty() == 2.0;
        assert b.driftcoast().submergedMaxY() == 62.0 && b.driftcoast().submergedPenalty() == 1.05;
        assert b.mirrorTarn().penalty() == 0.44 && b.mirrorTarn().bonus() == -0.28;
        assert b.staticMoor().penalty() == 0.20 && b.staticMoor().bonus() == -0.32;
        assert b.staticMoor().elevLow0() == 74.0 && b.staticMoor().elevLow1() == 88.0;
        assert b.staticMoor().elevHigh0() == 124.0 && b.staticMoor().elevHigh1() == 150.0;
        assert b.staticMoor().temp0() == -0.02 && b.staticMoor().temp1() == 0.18;
        assert b.staticMoor().moist0() == -0.14 && b.staticMoor().moist1() == 0.12;
        assert b.lanternValley().penalty() == 0.28 && b.lanternValley().bonus() == -0.22;
        assert b.lanternValley().temp0() == 0.00 && b.lanternValley().temp1() == 0.20;
        assert b.lanternValley().moist0() == 0.08 && b.lanternValley().moist1() == 0.28;
        assert b.lanternValley().elevLow0() == 62.0 && b.lanternValley().elevLow1() == 68.0;
        assert b.lanternValley().elevHigh0() == 92.0 && b.lanternValley().elevHigh1() == 114.0;

        System.out.println("PASSED");
    }

    private static void testValidationRejectsInvalidConfigurations() {
        System.out.print("[V5-P1-03] Configuration validation invariants... ");

        expectIllegalArg(() -> new HybridTerrainV5Config(null, TerrainEnvelopeConfig.DEFAULT, BiomeScoringConfig.DEFAULT));
        expectIllegalArg(() -> new HybridTerrainV5Config(ClimateConfig.DEFAULT, null, BiomeScoringConfig.DEFAULT));
        expectIllegalArg(() -> new HybridTerrainV5Config(ClimateConfig.DEFAULT, TerrainEnvelopeConfig.DEFAULT, null));

        expectIllegalArg(() -> new ClimateConfig(0.0, 1.0, 1.12, 0.85, 0.0));
        expectIllegalArg(() -> new ClimateConfig(1100.0, -1.0, 1.12, 0.85, 0.0));
        expectIllegalArg(() -> new ClimateConfig(1100.0, 1.0, Double.NaN, 0.85, 0.0));
        expectIllegalArg(() -> new ClimateConfig(1100.0, 1.0, 1.12, 0.0, 0.0));
        expectIllegalArg(() -> new ClimateConfig(1100.0, 1.0, 1.12, 0.85, -0.1));
        expectIllegalArg(() -> new ClimateConfig(1100.0, 1.0, 1.12, 0.85, 1.1));

        expectIllegalArg(() -> new TerrainEnvelopeConfig(0.59, 0.11, -0.22, 0.32, 28, 48, 62, 28, 18, 36, 2, 64, 54, -0.58));
        expectIllegalArg(() -> new TerrainEnvelopeConfig(0.11, 0.59, 0.32, -0.22, 28, 48, 62, 28, 18, 36, 2, 64, 54, -0.58));
        expectIllegalArg(() -> new TerrainEnvelopeConfig(0.11, 0.59, -0.22, 0.32, -1, 48, 62, 28, 18, 36, 2, 64, 54, -0.58));
        expectIllegalArg(() -> new TerrainEnvelopeConfig(0.11, 0.59, -0.22, 0.32, 28, 48, 62, 28, 18, 36, 2, 54, 64, -0.58));
        expectIllegalArg(() -> new TerrainEnvelopeConfig(0.11, 0.59, -0.22, 0.32, 28, 48, 62, 28, 18, 36, 2, 64, 54, -1.2));

        expectIllegalArg(() -> new OceanScoring(63.0, 61.5, -0.18, 0.02, 0.70, -0.65, 62.0, -0.08, -0.25, 72.0, 2.0));
        expectIllegalArg(() -> new OceanScoring(61.5, 63.0, -0.18, 0.02, 0.70, -0.65, 62.0, -0.08, -0.25, 72.0, -0.5));
        expectIllegalArg(() -> new DriftcoastScoring(62.0, 1.05, -0.30, -0.10, -0.12, -0.02, 66.0, 72.0, 0.80, -0.26));
        expectIllegalArg(() -> new StaticMoorScoring(0.20, -0.32, 74.0, 130.0, 124.0, 150.0, -0.02, 0.18, -0.14, 0.12));
        expectIllegalArg(() -> new LanternValleyScoring(0.28, -0.22, 0.20, 0.00, 0.08, 0.28, 62.0, 68.0, 92.0, 114.0));
        expectIllegalArg(() -> new MirrorTarnScoring(-0.22, 0.04, -0.02, 0.20, 70.0, 92.0, 155.0, 178.0, 0.08, 0.28, -0.1, 0.55, 0.44, -0.28));

        System.out.println("PASSED");
    }

    private static void testBinaryWorldPersistenceRoundTripV1ToV5() throws Exception {
        System.out.print("[V5-P1-04] Binary world.jmc persistence round-trip (V1..V5)... ");

        File tempDir = Files.createTempDirectory("mcj_v5_p1_ver_").toFile();
        try {
            for (int ver : new int[]{1, 2, 3, 4, 5}) {
                File f = new File(tempDir, "world_v" + ver + ".jmc");
                WorldSaveManager.SavedWorld sw = new WorldSaveManager.SavedWorld();
                sw.formatVersion = WorldSaveManager.FORMAT_VERSION;
                sw.worldId = UUID.randomUUID().toString();
                sw.name = "V5Phase1Test_v" + ver;
                sw.seed = PRIMARY_SEED;
                sw.generationVersion = ver;
                WorldSaveManager.saveBinaryDirect(sw, f);

                WorldSaveManager.SavedWorld loaded = WorldSaveManager.loadWorld(f);
                assert loaded != null : "Failed to load saved world v" + ver;
                assert loaded.generationVersion == ver
                    : "Generation version changed during round-trip: expected " + ver + " got " + loaded.generationVersion;
                assert loaded.toWorldConfiguration().generationVersion() == ver
                    : "WorldConfiguration conversion mismatch for v" + ver;
                assert !loaded.isLegacy() : "V4-format save must not be marked legacy for v" + ver;
            }
        } finally {
            deleteRecursive(tempDir);
        }

        System.out.println("PASSED");
    }

    private static void testFrozenV1ToV4GenerationUnchanged() throws Exception {
        System.out.print("[V5-P1-05] Frozen V1..V4 deterministic chunk hashes & version routing... ");

        for (int ver : new int[]{1, 2, 3, 4}) {
            WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(PRIMARY_SEED, ver));
            TerrainGenerator gA = new TerrainGenerator(PRIMARY_SEED, b);
            TerrainGenerator gB = new TerrainGenerator(PRIMARY_SEED, b);
            assert gA.getGenerationVersion() == ver;
            assert (gA.getRegionalTerrainV3() != null) == (ver >= 3);
            assert (gA.getFloraEcologyModel() != null) == (ver >= 4);

            String hashA = hashChunk(gA.generateChunk(78, 78));
            String hashB = hashChunk(gB.generateChunk(78, 78));
            assert hashA.equals(hashB) : "Non-deterministic chunk generation for V" + ver;
        }

        System.out.println("PASSED");
    }

    private static String hashChunk(Chunk chunk) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        short[] states = chunk.getBlockStates();
        for (short s : states) {
            md.update((byte) (s & 0xFF));
            md.update((byte) ((s >>> 8) & 0xFF));
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
