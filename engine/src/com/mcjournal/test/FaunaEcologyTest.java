package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.fauna.FaunaModelDef;
import com.mcjournal.client.fauna.FaunaModelLibrary;
import com.mcjournal.client.fauna.FaunaPartDef;
import com.mcjournal.client.fauna.FaunaPoseEvaluator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.fauna.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Pure headless automated tests for the biome fauna registry, articulated model library,
 * forward-kinematics pose evaluator, ecological AI simulation, sighting journal tracking,
 * persistence round-trip, and RNG determinism.
 *
 * <p><strong>ZERO LWJGL/GL/JOML imports</strong> so this suite always runs cleanly in headless CI.</p>
 */
public class FaunaEcologyTest {

    private static final long TEST_SEED = 20261229L;
    private static final int FLAT_GROUND_Y = 64;
    private static final int WATER_BED_Y = 54;
    private static final int WATER_TOP_BLOCK_Y = 63; // waterSurfaceY = 64

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("   RUNNING FAUNA ECOLOGY, MODEL & SIMULATION HEADLESS SUITE      ");
        System.out.println("=================================================================");

        testBiomeCoverageAndSpeciesMetadata();
        testPaletteActivityAndEmissiveCurves();
        testModelsAndPoseEvaluatorAllStates();
        testDeterministicRealChunkSpawning();
        testTargetedSpeciesBehaviors();
        testSightingTracking();
        testPersistenceRoundTripAndResilience();
        testDeterministicRngRepeatability();
        testBatch2EcologyFixes();
        testBatch3ReactionsAndHydrology();
        testBatch4HardeningValidation();

        System.out.println(">>> ALL FAUNA ECOLOGY HEADLESS TESTS PASSED! <<<\n");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FaunaEcologyTest failed: " + message);
        }
    }

    private static void checkFinite(double value, String label) {
        if (!Double.isFinite(value)) {
            throw new AssertionError("Expected finite value for " + label + ", got " + value);
        }
    }

    private static void testBiomeCoverageAndSpeciesMetadata() {
        System.out.print("[FAUNA-01] Biome coverage (V1-V6) & 20-species metadata... ");
        FaunaRegistry fauna = FaunaRegistry.createDefaultRegistry();
        check(fauna.size() == 20, "Expected 20 default fauna species, got " + fauna.size());

        BiomeRegistry v3Biomes = BiomeRegistry.createV3Registry();
        check(v3Biomes.size() == 10, "Expected 10 V3-V6 biomes, got " + v3Biomes.size());
        for (Biome b : v3Biomes.getAll()) {
            List<FaunaSpecies> list = fauna.getSpeciesForBiome(b.getId());
            check(list.size() >= 2, "V3-V6 biome '" + b.getId() + "' must have >= 2 species, got " + list.size());
            Set<String> uniqueIds = new HashSet<>();
            for (FaunaSpecies sp : list) {
                check(uniqueIds.add(sp.id()), "Duplicate species '" + sp.id() + "' in biome '" + b.getId() + "'");
            }
        }

        BiomeRegistry v1Biomes = BiomeRegistry.createDefaultRegistry();
        check(v1Biomes.size() == 5, "Expected 5 V1/V2 biomes, got " + v1Biomes.size());
        for (Biome b : v1Biomes.getAll()) {
            List<FaunaSpecies> list = fauna.getSpeciesForBiome(b.getId());
            check(list.size() >= 2, "V1/V2 biome '" + b.getId() + "' must have >= 2 species, got " + list.size());
            Set<String> uniqueIds = new HashSet<>();
            for (FaunaSpecies sp : list) {
                check(uniqueIds.add(sp.id()), "Duplicate species '" + sp.id() + "' in V1/V2 biome '" + b.getId() + "'");
            }
        }

        Set<String> allIds = new HashSet<>();
        for (FaunaSpecies sp : fauna.getAllSpecies()) {
            check(sp.id() != null && !sp.id().isBlank(), "Species ID blank");
            check(allIds.add(sp.id()), "Duplicate global species ID: " + sp.id());
            check(sp.displayName() != null && !sp.displayName().isBlank(), "Blank displayName for " + sp.id());
            check(sp.journalNote() != null && !sp.journalNote().isBlank(), "Blank journalNote for " + sp.id());
            check(fauna.hasSpecies(sp.id()), "hasSpecies returned false for " + sp.id());
            check(fauna.getSpecies(sp.id()) == sp, "getSpecies mismatch for " + sp.id());
            check(Float.isFinite(sp.width()) && sp.width() > 0.0f, "Invalid width for " + sp.id());
            check(Float.isFinite(sp.height()) && sp.height() > 0.0f, "Invalid height for " + sp.id());
            check(Float.isFinite(sp.moveSpeed()) && sp.moveSpeed() > 0.0f, "Invalid moveSpeed for " + sp.id());
            check(Float.isFinite(sp.fleeSpeed()) && sp.fleeSpeed() >= sp.moveSpeed(), "Invalid fleeSpeed for " + sp.id());
        }
        System.out.println("PASS");
    }

    private static void testPaletteActivityAndEmissiveCurves() {
        System.out.print("[FAUNA-02] Palette linear RGB, activity multipliers & emissive curves... ");
        FaunaRegistry fauna = FaunaRegistry.createDefaultRegistry();
        float[] storms = {0.0f, 0.5f, 1.0f};

        for (FaunaSpecies sp : fauna.getAllSpecies()) {
            FaunaPalette p = sp.palette();
            float[] channels = {
                    p.pr(), p.pg(), p.pb(),
                    p.sr(), p.sg(), p.sb(),
                    p.ar(), p.ag(), p.ab(),
                    p.br(), p.bg(), p.bb(),
                    p.dr(), p.dg(), p.db(),
                    p.er(), p.eg(), p.eb(),
                    p.mr(), p.mg(), p.mb()
            };
            for (int i = 0; i < channels.length; i++) {
                float c = channels[i];
                check(Float.isFinite(c) && c >= 0.0f, "Invalid palette channel[" + i + "]=" + c + " for " + sp.id());
            }

            for (int tick = 0; tick <= 24000; tick += 1000) {
                for (float storm : storms) {
                    float mult = sp.getActivityMultiplier(tick, storm);
                    check(Float.isFinite(mult) && mult >= 0.20f && mult <= 1.50f,
                            sp.id() + " activity multiplier out of [0.20, 1.50] at tick=" + tick + " storm=" + storm + ": " + mult);
                    float em = sp.getEffectiveEmissive(tick, storm, 1.0f);
                    check(Float.isFinite(em) && em >= 0.0f,
                            sp.id() + " invalid emissive at tick=" + tick + " storm=" + storm + ": " + em);
                }
            }
        }

        FaunaSpecies moth = fauna.getSpecies("lantern_moth");
        float mothDay = moth.getEffectiveEmissive(6000.0, 0.0f, 1.0f);
        float mothNight = moth.getEffectiveEmissive(18000.0, 0.0f, 1.0f);
        check(mothNight > mothDay, "lantern_moth must be brighter at night (" + mothNight + ") than day (" + mothDay + ")");

        FaunaSpecies wolf = fauna.getSpecies("storm_wolf");
        float wolfClearDay = wolf.getEffectiveEmissive(6000.0, 0.0f, 1.0f);
        float wolfStormDay = wolf.getEffectiveEmissive(6000.0, 1.0f, 1.0f);
        float wolfNight = wolf.getEffectiveEmissive(18000.0, 0.0f, 1.0f);
        float wolfStormNight = wolf.getEffectiveEmissive(18000.0, 1.0f, 1.0f);
        check(wolfStormDay > wolfClearDay, "storm_wolf must be brighter in storm (" + wolfStormDay + ") than clear day (" + wolfClearDay + ")");
        check(wolfNight > wolfClearDay, "storm_wolf must be brighter at night (" + wolfNight + ") than clear day (" + wolfClearDay + ")");
        check(wolfStormNight > wolfNight && wolfStormNight > wolfStormDay,
                "storm_wolf storm+night (" + wolfStormNight + ") should exceed clear night (" + wolfNight + ") and storm day (" + wolfStormDay + ")");
        System.out.println("PASS");
    }

    private static void testModelsAndPoseEvaluatorAllStates() {
        System.out.print("[FAUNA-03] All 20 models topology, grounded minY & pose matrices across states... ");
        FaunaRegistry fauna = FaunaRegistry.createDefaultRegistry();
        FaunaPoseEvaluator evaluator = new FaunaPoseEvaluator();
        float[] matrices = new float[FaunaPoseEvaluator.MAX_PARTS * FaunaPoseEvaluator.MATRIX_FLOATS];
        float[] phases = {0.0f, 0.75f, 1.5707964f, 3.1415927f, 4.712389f, 6.2831855f};
        FaunaState[] allStates = FaunaState.values();

        for (FaunaSpecies sp : fauna.getAllSpecies()) {
            FaunaModelDef model = FaunaModelLibrary.getModel(sp.id());
            check(model != null, "Missing model for species " + sp.id());
            check(model.partCount() > 0 && model.partCount() <= FaunaPoseEvaluator.MAX_PARTS,
                    "Invalid partCount for " + sp.id() + ": " + model.partCount());
            check(Float.isFinite(model.boundingRadius()) && model.boundingRadius() > 0.0f,
                    "Invalid boundingRadius for " + sp.id());

            for (int i = 0; i < model.partCount(); i++) {
                FaunaPartDef part = model.part(i);
                check(part.parentIndex() >= -1 && part.parentIndex() < i,
                        "Topological order violation in " + sp.id() + " part " + i + " (" + part.name() + "): parent=" + part.parentIndex());
                check(Float.isFinite(part.sizeX()) && part.sizeX() > 0.0f
                        && Float.isFinite(part.sizeY()) && part.sizeY() > 0.0f
                        && Float.isFinite(part.sizeZ()) && part.sizeZ() > 0.0f,
                        "Non-positive or non-finite size in " + sp.id() + "." + part.name());
            }

            // Verify grounded species rest cleanly near y = 0 in unanimated model bind pose
            if (!sp.isAirborne() && !sp.isAquatic()) {
                float[] local = new float[FaunaPoseEvaluator.MATRIX_FLOATS];
                for (int i = 0; i < model.partCount(); i++) {
                    FaunaPartDef part = model.part(i);
                    FaunaPoseEvaluator.setTransformYXZ(
                            local, 0,
                            part.pivotX(), part.pivotY(), part.pivotZ(),
                            part.baseRotX(), part.baseRotY(), part.baseRotZ(),
                            1.0f
                    );
                    int outOff = i * FaunaPoseEvaluator.MATRIX_FLOATS;
                    if (part.parentIndex() < 0) {
                        System.arraycopy(local, 0, matrices, outOff, FaunaPoseEvaluator.MATRIX_FLOATS);
                    } else {
                        FaunaPoseEvaluator.multiply(
                                matrices, part.parentIndex() * FaunaPoseEvaluator.MATRIX_FLOATS,
                                local, 0, matrices, outOff
                        );
                    }
                }
                float[] minY = {Float.POSITIVE_INFINITY};
                for (int i = 0; i < model.partCount(); i++) {
                    FaunaPartDef part = model.part(i);
                    part.shape().emitTriangles(part, matrices, i * 16, (px, py, pz, nx, ny, nz) -> {
                        if (py < minY[0]) minY[0] = py;
                    });
                }
                check(Float.isFinite(minY[0]) && Math.abs(minY[0]) < 0.08f,
                        "Grounded species " + sp.id() + " rest minY=" + minY[0] + " (expected |minY| < 0.08)");
            }

            // Evaluate every FaunaState across multiple animation phases AND validate culling bounds (F-16)
            float cullRadius = Math.max(model.boundingRadius(), Math.max(sp.width(), sp.height())) + 0.5f;
            float maxAbsX = 0.0f, maxAbsZ = 0.0f, minRelY = Float.POSITIVE_INFINITY, maxRelY = Float.NEGATIVE_INFINITY;
            float[] ext = new float[4]; // [0]=maxAbsX, [1]=maxAbsZ, [2]=minRelY, [3]=maxRelY
            for (FaunaState st : allStates) {
                for (float phase : phases) {
                    evaluator.evaluate(
                            model, 12.5f, 65.0f, -8.25f,
                            0.6f, -0.1f, 0.08f, 1.0f,
                            st.name(), sp.locomotion().name(),
                            phase, 0.9f, 2.5f, 0.25f, -0.12f, 0.7f,
                            matrices
                    );
                    int floatCount = model.partCount() * FaunaPoseEvaluator.MATRIX_FLOATS;
                    for (int k = 0; k < floatCount; k++) {
                        if (!Float.isFinite(matrices[k])) {
                            throw new AssertionError("Non-finite matrix float at index " + k
                                    + " for " + sp.id() + " state=" + st + " phase=" + phase);
                        }
                    }
                    ext[0] = 0.0f; ext[1] = 0.0f; ext[2] = Float.POSITIVE_INFINITY; ext[3] = Float.NEGATIVE_INFINITY;
                    for (int i = 0; i < model.partCount(); i++) {
                        FaunaPartDef part = model.part(i);
                        part.shape().emitTriangles(part, matrices, i * 16, (px, py, pz, nx, ny, nz) -> {
                            float rx = Math.abs(px - 12.5f);
                            float ry = py - 65.0f;
                            float rz = Math.abs(pz + 8.25f);
                            if (rx > ext[0]) ext[0] = rx;
                            if (rz > ext[1]) ext[1] = rz;
                            if (ry < ext[2]) ext[2] = ry;
                            if (ry > ext[3]) ext[3] = ry;
                        });
                    }
                    maxAbsX = Math.max(maxAbsX, ext[0]);
                    maxAbsZ = Math.max(maxAbsZ, ext[1]);
                    minRelY = Math.min(minRelY, ext[2]);
                    maxRelY = Math.max(maxRelY, ext[3]);
                }
            }
            float cullMinRelY = -Math.max(0.5f, cullRadius * 0.5f);
            check(maxAbsX <= cullRadius && maxAbsZ <= cullRadius
                            && minRelY >= cullMinRelY && maxRelY <= cullRadius * 1.4f,
                    "Model " + sp.id() + " animated geometry exceeds FaunaRenderer cull box (r=" + cullRadius
                            + ", minY=" + cullMinRelY + "): maxAbsX=" + maxAbsX + ", maxAbsZ=" + maxAbsZ
                            + ", minRelY=" + minRelY + ", maxRelY=" + maxRelY);
        }
        System.out.println("PASS");
    }

    private static void testDeterministicRealChunkSpawning() {
        System.out.print("[FAUNA-04] Real generated chunks auto-spawning, bounds & maxEntities... ");
        Path tempDir = null;
        ChunkManager cm = null;
        try {
            tempDir = Files.createTempDirectory("mcj-fauna-test-");
            cm = new ChunkManager(3, TEST_SEED, tempDir.toFile(), WorldBounds.DEFAULT);
            populateRealChunks(cm, -2, 2, -2, 2);

            double spawnX = 0.5;
            double spawnZ = 0.5;
            double spawnY = findSurfaceY(cm, 0, 0);

            int maxEntities = 20;
            FaunaSystem system = new FaunaSystem(TEST_SEED, FaunaRegistry.createDefaultRegistry(),
                    maxEntities, 8.0, 28.0, 48.0);
            system.setAutoSpawnEnabled(true);

            for (int tick = 0; tick < 80; tick++) {
                system.update(0.05, cm, spawnX, spawnY, spawnZ,
                        false, false, 6000.0, 1, 0.2f, 0.3f);
                check(system.getEntityCount() <= maxEntities,
                        "Entity count exceeded maxEntities: " + system.getEntityCount() + " > " + maxEntities);
            }

            check(system.getEntityCount() > 0, "Expected auto-spawn to produce > 0 entities on real 5x5 chunks");

            WorldBounds bounds = cm.getWorldBounds();
            for (FaunaEntity e : system.getEntities()) {
                assertEntityFinite(e);
                int bx = (int) Math.floor(e.getX());
                int bz = (int) Math.floor(e.getZ());
                check(bounds.isValidHorizontal(bx, bz),
                        "Entity " + e.getSpecies().id() + " outside WorldBounds: (" + bx + ", " + bz + ")");
                check(cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz)),
                        "Entity " + e.getSpecies().id() + " in unloaded chunk: (" + bx + ", " + bz + ")");
            }
        } catch (IOException ex) {
            throw new RuntimeException("Failed to create temp directory for fauna test", ex);
        } finally {
            if (cm != null) {
                cm.shutdown();
            }
            deleteRecursively(tempDir);
        }
        System.out.println("PASS");
    }

    private static void testTargetedSpeciesBehaviors() {
        System.out.print("[FAUNA-05] Targeted species behaviors (hare/crab/eagle/dolphin/wolf/stag/swan)... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        ChunkManager dryWorld = makeFlatWorld(-3, 3, -3, 3, false);
        ChunkManager waterWorld = makeFlatWorld(-3, 3, -3, 3, true);
        try {
            // 1. meadow_hare: bounds/hops vertically
            {
                FaunaSystem sys = new FaunaSystem(101L, reg);
                sys.setAutoSpawnEnabled(false);
                FaunaSpecies hareSp = reg.getSpecies("meadow_hare");
                FaunaEntity hare = sys.spawnEntity(hareSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                hare.setState(FaunaState.WANDER);
                hare.setStateDuration(10.0f);
                hare.setTarget(18.0, FLAT_GROUND_Y, 0.5);
                double maxY = hare.getY();
                for (int i = 0; i < 80; i++) {
                    sys.update(0.05, dryWorld, 60.0, FLAT_GROUND_Y, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    maxY = Math.max(maxY, hare.getY());
                    assertEntityFinite(hare);
                }
                check(maxY > FLAT_GROUND_Y + 0.15,
                        "Expected meadow_hare to hop vertically above " + FLAT_GROUND_Y + ", maxY=" + maxY);
            }

            // 2. pebble_crab: lateral scuttling relative to yaw
            {
                FaunaSystem sys = new FaunaSystem(202L, reg);
                sys.setAutoSpawnEnabled(false);
                FaunaSpecies crabSp = reg.getSpecies("pebble_crab");
                FaunaEntity crab = sys.spawnEntity(crabSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                crab.setState(FaunaState.WANDER);
                crab.setStateTimer(0.0f);
                crab.setStateDuration(20.0f);
                crab.setTarget(20.0, FLAT_GROUND_Y, 0.5);
                int checkedSamples = 0;
                double maxAbsDot = 0.0;
                for (int i = 0; i < 60; i++) {
                    sys.update(0.05, dryWorld, 60.0, FLAT_GROUND_Y, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    assertEntityFinite(crab);
                    if (i >= 25 && crab.getState() == FaunaState.WANDER) {
                        double speed = Math.hypot(crab.getVx(), crab.getVz());
                        if (speed > 0.2) {
                            double vnx = crab.getVx() / speed;
                            double vnz = crab.getVz() / speed;
                            double dot = Math.abs(vnx * crab.forwardX() + vnz * crab.forwardZ());
                            maxAbsDot = Math.max(maxAbsDot, dot);
                            checkedSamples++;
                        }
                    }
                }
                check(checkedSamples > 0, "Expected pebble_crab WANDER samples with movement");
                check(maxAbsDot < 0.25, "Expected pebble_crab lateral scuttling (|dot| < 0.25), got " + maxAbsDot);
            }

            // 3. ridge_eagle: stays airborne above terrain height and banks into turns
            {
                FaunaSystem sys = new FaunaSystem(303L, reg);
                sys.setAutoSpawnEnabled(false);
                FaunaSpecies eagleSp = reg.getSpecies("ridge_eagle");
                FaunaEntity eagle = sys.spawnEntity(eagleSp, 0.5, FLAT_GROUND_Y + 14.0, 0.5, 0.0f);
                eagle.setGroundY(FLAT_GROUND_Y);
                float maxAbsRoll = 0.0f;
                for (int i = 0; i < 120; i++) {
                    sys.update(0.05, dryWorld, 0.5, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 1, 0.0f, 0.5f);
                    assertEntityFinite(eagle);
                    check(eagle.getY() > FLAT_GROUND_Y + 3.0,
                            "ridge_eagle dropped too close to terrain: y=" + eagle.getY());
                    check(eagle.getState() == FaunaState.SOAR,
                            "Expected ridge_eagle in SOAR state, got " + eagle.getState());
                    maxAbsRoll = Math.max(maxAbsRoll, Math.abs(eagle.getRoll()));
                }
                check(maxAbsRoll > 0.01f, "Expected ridge_eagle to bank into turns (roll > 0.01), got " + maxAbsRoll);
            }

            // 4. tide_dolphin: swims in water, executes LEAP breach above water surface and re-enters SWIM
            {
                FaunaSystem sys = new FaunaSystem(404L, reg);
                sys.setAutoSpawnEnabled(false);
                FaunaSpecies dolphinSp = reg.getSpecies("tide_dolphin");
                double waterSurfaceY = WATER_TOP_BLOCK_Y + 1.0;
                FaunaEntity dolphin = sys.spawnEntity(dolphinSp, 0.5, waterSurfaceY - 1.5, 0.5, 0.0f);
                for (int i = 0; i < 30; i++) {
                    sys.update(0.05, waterWorld, 60.0, waterSurfaceY, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    assertEntityFinite(dolphin);
                    check(dolphin.getState() == FaunaState.SWIM,
                            "Expected tide_dolphin swimming, got " + dolphin.getState());
                    check(dolphin.getY() > WATER_BED_Y + 1.0 && dolphin.getY() < waterSurfaceY,
                            "tide_dolphin outside water column: y=" + dolphin.getY());
                }
                // Trigger LEAP breach arc and verify it breaches above surface then returns to SWIM
                dolphin.setState(FaunaState.LEAP);
                dolphin.setVelocity(0.0f, 7.6f, dolphinSp.fleeSpeed() * 0.85f);
                dolphin.setInWater(false);
                double peakY = dolphin.getY();
                boolean returnedToSwim = false;
                for (int i = 0; i < 60; i++) {
                    sys.update(0.05, waterWorld, 60.0, waterSurfaceY, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    assertEntityFinite(dolphin);
                    peakY = Math.max(peakY, dolphin.getY());
                    if (i > 5 && dolphin.getState() == FaunaState.SWIM) {
                        returnedToSwim = true;
                        break;
                    }
                }
                check(peakY > waterSurfaceY,
                        "Expected tide_dolphin LEAP breach above water surface " + waterSurfaceY + ", peakY=" + peakY);
                check(returnedToSwim, "Expected tide_dolphin to cleanly return to SWIM after LEAP");
            }

            // 5. storm_wolf: enters HOWL during high storm intensity over many ticks
            {
                FaunaSystem sys = new FaunaSystem(505L, reg);
                sys.setAutoSpawnEnabled(false);
                FaunaSpecies wolfSp = reg.getSpecies("storm_wolf");
                FaunaEntity wolf = sys.spawnEntity(wolfSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                boolean howled = false;
                for (int i = 0; i < 1600; i++) {
                    sys.update(0.05, dryWorld, 60.0, FLAT_GROUND_Y, 60.0, false, false, 18000.0, 1, 0.95f, 0.6f);
                    assertEntityFinite(wolf);
                    if (wolf.getState() == FaunaState.HOWL) {
                        howled = true;
                        break;
                    }
                }
                check(howled, "Expected storm_wolf to enter HOWL during high storm intensity");
            }

            // 6. amber_stag: player proximity triggers ALERT/FLEE; sneaking vs sprinting radius difference
            {
                FaunaSpecies stagSp = reg.getSpecies("amber_stag"); // alert=16, flee=9.5
                // At 11.0m: sneaking (alert=8.0) stays calm, normal (alert=16, flee=9.5) -> ALERT, sprinting (flee=12.825) -> FLEE
                FaunaSystem sysSneak = new FaunaSystem(606L, reg);
                sysSneak.setAutoSpawnEnabled(false);
                FaunaEntity stagSneak = sysSneak.spawnEntity(stagSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                stagSneak.setState(FaunaState.IDLE);
                stagSneak.setStateDuration(30.0f);
                sysSneak.stepEntityAI(stagSneak, 0.05f, dryWorld, 0.5, FLAT_GROUND_Y, 11.5, true, false, 6000.0, 0.0f, 0.0f);
                check(stagSneak.getState() == FaunaState.IDLE,
                        "Sneaking player at 11m should not alert amber_stag, got " + stagSneak.getState());

                FaunaSystem sysWalk = new FaunaSystem(606L, reg);
                sysWalk.setAutoSpawnEnabled(false);
                FaunaEntity stagWalk = sysWalk.spawnEntity(stagSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                stagWalk.setState(FaunaState.IDLE);
                stagWalk.setStateDuration(30.0f);
                sysWalk.stepEntityAI(stagWalk, 0.05f, dryWorld, 0.5, FLAT_GROUND_Y, 11.5, false, false, 6000.0, 0.0f, 0.0f);
                check(stagWalk.getState() == FaunaState.ALERT,
                        "Normal player at 11m should alert amber_stag, got " + stagWalk.getState());

                FaunaSystem sysSprint = new FaunaSystem(606L, reg);
                sysSprint.setAutoSpawnEnabled(false);
                FaunaEntity stagSprint = sysSprint.spawnEntity(stagSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                stagSprint.setState(FaunaState.IDLE);
                stagSprint.setStateDuration(30.0f);
                sysSprint.stepEntityAI(stagSprint, 0.05f, dryWorld, 0.5, FLAT_GROUND_Y, 11.5, false, true, 6000.0, 0.0f, 0.0f);
                check(stagSprint.getState() == FaunaState.FLEE,
                        "Sprinting player at 11m should flee amber_stag, got " + stagSprint.getState());
            }

            // 7. tarn_swan: works gracefully on both dry terrain and water
            {
                FaunaSpecies swanSp = reg.getSpecies("tarn_swan");
                FaunaSystem drySys = new FaunaSystem(707L, reg);
                drySys.setAutoSpawnEnabled(false);
                FaunaEntity drySwan = drySys.spawnEntity(swanSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
                for (int i = 0; i < 40; i++) {
                    drySys.update(0.05, dryWorld, 60.0, FLAT_GROUND_Y, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    assertEntityFinite(drySwan);
                }

                FaunaSystem wetSys = new FaunaSystem(708L, reg);
                wetSys.setAutoSpawnEnabled(false);
                double waterSurfaceY = WATER_TOP_BLOCK_Y + 1.0;
                FaunaEntity wetSwan = wetSys.spawnEntity(swanSp, 0.5, waterSurfaceY + 0.04, 0.5, 0.0f);
                for (int i = 0; i < 40; i++) {
                    wetSys.update(0.05, waterWorld, 60.0, waterSurfaceY, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
                    assertEntityFinite(wetSwan);
                }
                check(wetSwan.isInWater() || wetSwan.getState() == FaunaState.SOAR,
                        "Expected water tarn_swan to float in water or take flight, state=" + wetSwan.getState());
            }
        } finally {
            dryWorld.shutdown();
            waterWorld.shutdown();
        }
        System.out.println("PASS");
    }

    private static void testSightingTracking() {
        System.out.print("[FAUNA-06] Journal sighting tracking & re-discovery count... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        ChunkManager cm = makeFlatWorld(-3, 3, -3, 3, false);
        try {
            FaunaSystem sys = new FaunaSystem(808L, reg);
            sys.setAutoSpawnEnabled(false);
            FaunaSpecies foxSp = reg.getSpecies("rust_fox");
            FaunaEntity fox = sys.spawnEntity(foxSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
            fox.setState(FaunaState.IDLE);
            fox.setStateDuration(60.0f);

            // Far outside default sighting radius (24m)
            sys.update(0.05, cm, 45.0, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 2, 0.0f, 0.0f);
            check(sys.getDiscoveredSpeciesCount() == 0, "Should not record sighting at 45m");

            // Move inside discovery radius
            String expectedBiome = cm.getGenerator().resolveBiomeAt(0, 0).getId();
            sys.update(0.05, cm, 5.0, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 3, 0.0f, 0.0f);
            check(sys.getDiscoveredSpeciesCount() == 1, "Expected 1 discovered species");
            FaunaSighting s1 = sys.getSightings().get("rust_fox");
            check(s1 != null, "Missing FaunaSighting for rust_fox");
            check(s1.firstSeenDay() == 3, "Expected firstSeenDay=3, got " + s1.firstSeenDay());
            check(s1.sightingCount() == 1, "Expected sightingCount=1, got " + s1.sightingCount());
            check(expectedBiome.equals(s1.biomeId()),
                    "Expected actual observed biomeId='" + expectedBiome + "', got " + s1.biomeId());
            check(Integer.valueOf(1).equals(sys.getCountsByBiome(cm).get(expectedBiome)),
                    "getCountsByBiome(cm) must count entity in observed biome '" + expectedBiome + "'");
            check(Integer.valueOf(1).equals(sys.getCountsByBiome().get(expectedBiome)),
                    "getCountsByBiome() must reflect cached observed biome '" + expectedBiome + "'");

            // Stay close: must not double-count immediately
            sys.update(0.05, cm, 6.0, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 4, 0.0f, 0.0f);
            check(sys.getSightings().get("rust_fox").sightingCount() == 1,
                    "Expected sightingCount to remain 1 while continuously active");

            // Leave beyond reset radius (24 + 12 = 36m), then re-approach
            sys.update(0.05, cm, 50.0, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 5, 0.0f, 0.0f);
            sys.update(0.05, cm, fox.getX() + 4.0, FLAT_GROUND_Y, fox.getZ(), false, false, 6000.0, 6, 0.0f, 0.0f);
            FaunaSighting s2 = sys.getSightings().get("rust_fox");
            check(s2.sightingCount() == 2, "Expected sightingCount=2 after re-approach, got " + s2.sightingCount());
            check(s2.firstSeenDay() == 3, "firstSeenDay must remain original day 3, got " + s2.firstSeenDay());
        } finally {
            cm.shutdown();
        }
        System.out.println("PASS");
    }

    private static void testPersistenceRoundTripAndResilience() {
        System.out.print("[FAUNA-07] Persistence toJson/loadFromJson round-trip & corrupt resilience... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        ChunkManager cm = makeFlatWorld(-2, 2, -2, 2, false);
        try {
            FaunaSystem src = new FaunaSystem(909L, reg);
            src.setAutoSpawnEnabled(false);
            FaunaEntity stag = src.spawnEntity(reg.getSpecies("amber_stag"), 4.25, FLAT_GROUND_Y, -3.5, 1.2f);
            stag.setState(FaunaState.GRAZE);
            stag.setSkyVisibility(0.75f);
            stag.setHome(2.0, -1.0);
            stag.setTarget(8.5, FLAT_GROUND_Y, -9.25);
            stag.setVelocity(1.5f, 0.25f, -0.75f);
            stag.setPitch(0.18f);
            stag.setRoll(-0.09f);
            stag.setStateTimer(1.35f);
            stag.setStateDuration(7.25f);
            stag.setAnimPhase(4.5f);
            stag.setAnimSpeed(0.6f);
            stag.setAgeSeconds(19.4f);
            stag.setFadeAlpha(0.85f);
            stag.setCurrentBiomeId("desert");
            stag.restorePrevious(4.0, FLAT_GROUND_Y, -3.2, 1.1f, 0.1f, -0.05f, 4.1f, 0.8f);
            long origStagId = stag.getEntityId();
            FaunaEntity moth = src.spawnEntity(reg.getSpecies("lantern_moth"), -2.5, FLAT_GROUND_Y + 3.0, 6.0, -0.8f);
            moth.setState(FaunaState.SOAR);
            moth.setInWater(false);
            moth.setOnGround(false);

            // Trigger sightings for both
            src.update(0.05, cm, 0.0, FLAT_GROUND_Y, 0.0, false, false, 18000.0, 7, 0.0f, 0.0f);
            check(src.getDiscoveredSpeciesCount() == 2, "Expected 2 sightings before serialization");

            String json = src.toJson("world-alpha");
            check(json != null && !json.isBlank(), "Serialized JSON must be non-blank");

            // Round-trip load into fresh instance
            FaunaSystem dst = new FaunaSystem(1L, reg);
            dst.setAutoSpawnEnabled(false);
            check(dst.loadFromJson(json, "world-alpha"), "loadFromJson should succeed with matching worldId");
            check(dst.getLastLoadError() == null, "Successful load must clear lastLoadError");
            check(dst.getEntityCount() == 2, "Expected 2 restored entities, got " + dst.getEntityCount());
            check(dst.getDiscoveredSpeciesCount() == 2, "Expected 2 restored sightings, got " + dst.getDiscoveredSpeciesCount());

            FaunaEntity r0 = dst.getEntities().get(0);
            check(r0.getEntityId() == origStagId, "Restored entityId mismatch");
            check("amber_stag".equals(r0.getSpecies().id()), "First restored entity mismatch: " + r0.getSpecies().id());
            check(Math.abs(r0.getX() - stag.getX()) < 1e-6 && Math.abs(r0.getZ() - stag.getZ()) < 1e-6,
                    "Restored stag position mismatch");
            check(Math.abs(r0.getPrevX() - stag.getPrevX()) < 1e-6 && Math.abs(r0.getPrevZ() - stag.getPrevZ()) < 1e-6,
                    "Restored stag prev position mismatch");
            check(Math.abs(r0.getVx() - stag.getVx()) < 1e-5f && Math.abs(r0.getVy() - stag.getVy()) < 1e-5f
                    && Math.abs(r0.getVz() - stag.getVz()) < 1e-5f, "Restored stag velocity mismatch");
            check(Math.abs(r0.getPitch() - stag.getPitch()) < 1e-5f && Math.abs(r0.getRoll() - stag.getRoll()) < 1e-5f,
                    "Restored stag pitch/roll mismatch");
            check(Math.abs(r0.getStateTimer() - stag.getStateTimer()) < 1e-5f
                    && Math.abs(r0.getStateDuration() - stag.getStateDuration()) < 1e-5f,
                    "Restored stag stateTimer/stateDuration mismatch");
            check(Math.abs(r0.getAnimPhase() - stag.getAnimPhase()) < 1e-5f
                    && Math.abs(r0.getAnimSpeed() - stag.getAnimSpeed()) < 1e-5f,
                    "Restored stag animPhase/animSpeed mismatch");
            check(Math.abs(r0.getAgeSeconds() - stag.getAgeSeconds()) < 1e-4f, "Restored stag ageSeconds mismatch");
            check(Math.abs(r0.getFadeAlpha() - stag.getFadeAlpha()) < 1e-5f, "Restored stag fadeAlpha mismatch");
            check(Math.abs(r0.getHomeX() - stag.getHomeX()) < 1e-6 && Math.abs(r0.getHomeZ() - stag.getHomeZ()) < 1e-6,
                    "Restored stag home position mismatch");
            check(Math.abs(r0.getTargetX() - stag.getTargetX()) < 1e-6 && Math.abs(r0.getTargetZ() - stag.getTargetZ()) < 1e-6,
                    "Restored stag target mismatch");
            check(r0.getState() == stag.getState(), "Restored stag state mismatch");
            check(Math.abs(r0.getSkyVisibility() - stag.getSkyVisibility()) < 1e-5f, "Restored skyVisibility mismatch");
            check(r0.getVariantSeed() == stag.getVariantSeed(), "Restored variantSeed mismatch");
            check(stag.getCurrentBiomeId().equals(r0.getCurrentBiomeId()), "Restored currentBiomeId mismatch");

            // Restored sightingActive must prevent immediate double-count when player is still nearby
            dst.update(0.05, cm, 0.0, FLAT_GROUND_Y, 0.0, false, false, 18000.0, 7, 0.0f, 0.0f);
            check(dst.getSightings().get("amber_stag").sightingCount() == 1,
                    "Restored sightingActive must prevent duplicate sighting immediately after load");

            // Out-of-bounds entities and non-positive scale must be skipped when loading with WorldBounds
            String boundedJson = "{\"formatVersion\":2,\"worldId\":\"world-alpha\",\"entities\":["
                    + "{\"speciesId\":\"amber_stag\",\"x\":99999,\"y\":65,\"z\":0,\"scale\":1.0},"
                    + "{\"speciesId\":\"amber_stag\",\"x\":10,\"y\":65,\"z\":10,\"scale\":-1.0},"
                    + "{\"speciesId\":\"amber_stag\",\"x\":10,\"y\":65,\"z\":10,\"scale\":1.0}"
                    + "]}";
            FaunaSystem boundedDst = new FaunaSystem(1L, reg);
            check(boundedDst.loadFromJson(boundedJson, "world-alpha", WorldBounds.DEFAULT),
                    "Bounded loadFromJson should succeed");
            check(boundedDst.getEntityCount() == 1,
                    "Expected only 1 valid in-bounds positive-scale entity, got " + boundedDst.getEntityCount());

            FaunaSighting rs = dst.getSightings().get("lantern_moth");
            check(rs != null && rs.firstSeenDay() == 7 && rs.sightingCount() == 1,
                    "Restored sighting mismatch: " + rs);

            // World ID mismatch must fail cleanly without mutating dst and expose lastLoadError
            check(!dst.loadFromJson(json, "world-beta"), "loadFromJson must reject mismatched worldId");
            check(dst.getLastLoadError() != null && dst.getLastLoadError().contains("worldId"),
                    "Expected worldId mismatch reason in lastLoadError, got: " + dst.getLastLoadError());
            check(dst.getEntityCount() == 2 && dst.getDiscoveredSpeciesCount() == 2,
                    "Rejected loadFromJson must preserve existing state");

            // Corrupt / malformed inputs must return false, set lastLoadError, and never throw
            String[] badInputs = {
                    null,
                    "",
                    "   ",
                    "not json at all {{{",
                    "[]",
                    "42",
                    "{\"formatVersion\":999,\"worldId\":\"world-alpha\"}",
                    "{\"formatVersion\":1,\"worldId\":\"world-alpha\",\"entities\":[{\"speciesId\":\"amber_stag\",\"x\":\"NaN\"}]}".replace("\"NaN\"", "null")
            };
            for (int i = 0; i < badInputs.length - 1; i++) {
                check(!dst.loadFromJson(badInputs[i], "world-alpha"),
                        "Corrupt input index " + i + " should return false");
                check(dst.getLastLoadError() != null && !dst.getLastLoadError().isBlank(),
                        "Rejected input index " + i + " must set lastLoadError");
            }
            // The last input is structurally valid version 1 JSON with a bad entity entry -> must not throw
            dst.loadFromJson(badInputs[badInputs.length - 1], "world-alpha");
        } finally {
            cm.shutdown();
        }
        System.out.println("PASS");
    }

    private static void testDeterministicRngRepeatability() {
        System.out.print("[FAUNA-08] Deterministic RNG repeatability across identical runs... ");
        Path tempDir = null;
        ChunkManager cm = null;
        try {
            tempDir = Files.createTempDirectory("mcj-fauna-rng-");
            cm = new ChunkManager(3, TEST_SEED, tempDir.toFile(), WorldBounds.DEFAULT);
            populateRealChunks(cm, -2, 2, -2, 2);
            double spawnY = findSurfaceY(cm, 0, 0);

            FaunaSystem a = new FaunaSystem(424242L, FaunaRegistry.createDefaultRegistry(), 16, 8.0, 26.0, 48.0);
            FaunaSystem b = new FaunaSystem(424242L, FaunaRegistry.createDefaultRegistry(), 16, 8.0, 26.0, 48.0);
            a.setAutoSpawnEnabled(true);
            b.setAutoSpawnEnabled(true);

            for (int tick = 0; tick < 60; tick++) {
                a.update(0.05, cm, 0.5, spawnY, 0.5, false, false, 6000.0, 1, 0.3f, 0.4f);
                b.update(0.05, cm, 0.5, spawnY, 0.5, false, false, 6000.0, 1, 0.3f, 0.4f);
            }

            check(a.getEntityCount() > 0, "Expected > 0 entities for determinism test");
            check(a.getEntityCount() == b.getEntityCount(),
                    "Entity count diverged: " + a.getEntityCount() + " vs " + b.getEntityCount());

            for (int i = 0; i < a.getEntityCount(); i++) {
                FaunaEntity ea = a.getEntities().get(i);
                FaunaEntity eb = b.getEntities().get(i);
                check(ea.getSpecies().id().equals(eb.getSpecies().id()),
                        "Species diverged at index " + i + ": " + ea.getSpecies().id() + " vs " + eb.getSpecies().id());
                check(ea.getX() == eb.getX() && ea.getY() == eb.getY() && ea.getZ() == eb.getZ(),
                        "Position diverged at index " + i);
                check(ea.getYaw() == eb.getYaw() && ea.getScale() == eb.getScale() && ea.getVariantSeed() == eb.getVariantSeed(),
                        "Transform/variant diverged at index " + i);
            }
        } catch (IOException ex) {
            throw new RuntimeException("Failed to create temp directory for determinism test", ex);
        } finally {
            if (cm != null) {
                cm.shutdown();
            }
            deleteRecursively(tempDir);
        }
        System.out.println("PASS");
    }

    // --- Helpers ---

    private static void assertEntityFinite(FaunaEntity e) {
        checkFinite(e.getX(), e.getSpecies().id() + ".x");
        checkFinite(e.getY(), e.getSpecies().id() + ".y");
        checkFinite(e.getZ(), e.getSpecies().id() + ".z");
        checkFinite(e.getVx(), e.getSpecies().id() + ".vx");
        checkFinite(e.getVy(), e.getSpecies().id() + ".vy");
        checkFinite(e.getVz(), e.getSpecies().id() + ".vz");
        checkFinite(e.getYaw(), e.getSpecies().id() + ".yaw");
        checkFinite(e.getPitch(), e.getSpecies().id() + ".pitch");
        checkFinite(e.getRoll(), e.getSpecies().id() + ".roll");
        checkFinite(e.getAnimPhase(), e.getSpecies().id() + ".animPhase");
        checkFinite(e.getFadeAlpha(), e.getSpecies().id() + ".fadeAlpha");
    }

    private static void populateRealChunks(ChunkManager cm, int minCx, int maxCx, int minCz, int maxCz) {
        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                Chunk ch = cm.getGenerator().generateChunk(cx, cz);
                cm.setChunk(new ChunkPos(cx, cz), ch);
            }
        }
    }

    private static double findSurfaceY(ChunkManager cm, int bx, int bz) {
        for (int y = cm.getWorldBounds().getHeight() - 1; y >= 0; y--) {
            BlockState s = cm.getBlockStateAt(bx, y, bz);
            if (s != null && s.isSolid() && !s.isLeaves()) {
                return y + 1.0;
            }
        }
        return FLAT_GROUND_Y;
    }

    private static ChunkManager makeFlatWorld(int minCx, int maxCx, int minCz, int maxCz, boolean deepWater) {
        ChunkManager cm = new ChunkManager(3, TEST_SEED, null, WorldBounds.UNBOUNDED);
        BlockState grass = Blocks.GRASS.getDefaultState();
        BlockState sand = Blocks.SAND.getDefaultState();
        BlockState water = Blocks.WATER.getDefaultState();
        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                Chunk c = new Chunk(cx, cz);
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        if (deepWater) {
                            c.setBlockState(lx, WATER_BED_Y, lz, sand);
                            for (int y = WATER_BED_Y + 1; y <= WATER_TOP_BLOCK_Y; y++) {
                                c.setBlockState(lx, y, lz, water);
                            }
                        } else {
                            c.setBlockState(lx, FLAT_GROUND_Y - 1, lz, grass);
                        }
                    }
                }
                cm.setChunk(new ChunkPos(cx, cz), c);
            }
        }
        return cm;
    }

    private static void testBatch2EcologyFixes() {
        System.out.print("[FAUNA-09] Herd spacing, habitat suitability, activity AI, carrying capacity & separation (F-06..F-10)... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        ChunkManager flat = makeFlatWorld(-3, 3, -3, 3, false);
        try {
            // F-07: Habitat suitability rejects steep 6-block cliff for non-climber, stays positive for crag_ibex
            FaunaSpecies stagSp = reg.getSpecies("amber_stag");
            FaunaSpecies ibexSp = reg.getSpecies("crag_ibex");
            FaunaSystem sys = new FaunaSystem(777L, reg, 140, 14.0, 88.0, 116.0);
            float flatSuit = sys.evaluateHabitatSuitability(flat, stagSp, 0, 0);
            check(flatSuit >= 0.65f, "Expected high suitability on flat grass, got " + flatSuit);

            Chunk cliffChunk = flat.getChunk(new ChunkPos(0, 0));
            for (int y = FLAT_GROUND_Y; y < FLAT_GROUND_Y + 6; y++) {
                cliffChunk.setBlockState(6, y, 5, Blocks.STONE.getDefaultState());
            }
            float stagCliffSuit = sys.evaluateHabitatSuitability(flat, stagSp, 5, 5);
            float ibexCliffSuit = sys.evaluateHabitatSuitability(flat, ibexSp, 5, 5);
            check(stagCliffSuit == 0.0f, "Non-climber must get 0 suitability next to 6-block sheer cliff, got " + stagCliffSuit);
            check(ibexCliffSuit > 0.0f, "Crag ibex should retain positive suitability near cliff, got " + ibexCliffSuit);

            // Reset cliff block back to air
            for (int y = FLAT_GROUND_Y; y < FLAT_GROUND_Y + 6; y++) {
                cliffChunk.setBlockState(6, y, 5, Blocks.AIR.getDefaultState());
            }

            // F-08: Nocturnal species rest/idle more often at noon (6000) than midnight (18000)
            FaunaSpecies wolfSp = reg.getSpecies("storm_wolf");
            FaunaSpecies fennecSp = reg.getSpecies("dune_fennec");
            int wolfDayRests = 0;
            int wolfNightRests = 0;
            int fennecDayIdles = 0;
            int fennecNightIdles = 0;
            FaunaSystem daySys = new FaunaSystem(1234L, reg);
            FaunaSystem nightSys = new FaunaSystem(1234L, reg);
            daySys.setAutoSpawnEnabled(false);
            nightSys.setAutoSpawnEnabled(false);
            FaunaEntity dWolf = daySys.spawnEntity(wolfSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
            FaunaEntity nWolf = nightSys.spawnEntity(wolfSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
            FaunaEntity dFox = daySys.spawnEntity(fennecSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
            FaunaEntity nFox = nightSys.spawnEntity(fennecSp, 0.5, FLAT_GROUND_Y, 0.5, 0.0f);
            for (int i = 0; i < 60; i++) {
                dWolf.setState(FaunaState.IDLE); dWolf.setStateTimer(10.0f); dWolf.setStateDuration(1.0f);
                daySys.stepEntityAI(dWolf, 0.05f, flat, 60.0, FLAT_GROUND_Y, 60.0, false, false, 6000.0, 0.0f, 0.0f);
                if (dWolf.getState() == FaunaState.REST) wolfDayRests++;

                nWolf.setState(FaunaState.IDLE); nWolf.setStateTimer(10.0f); nWolf.setStateDuration(1.0f);
                nightSys.stepEntityAI(nWolf, 0.05f, flat, 60.0, FLAT_GROUND_Y, 60.0, false, false, 18000.0, 0.0f, 0.0f);
                if (nWolf.getState() == FaunaState.REST) wolfNightRests++;

                dFox.setState(FaunaState.IDLE); dFox.setStateTimer(10.0f); dFox.setStateDuration(1.0f);
                daySys.stepEntityAI(dFox, 0.05f, flat, 60.0, FLAT_GROUND_Y, 60.0, false, false, 6000.0, 0.0f, 0.0f);
                if (dFox.getState() == FaunaState.IDLE) fennecDayIdles++;

                nFox.setState(FaunaState.IDLE); nFox.setStateTimer(10.0f); nFox.setStateDuration(1.0f);
                nightSys.stepEntityAI(nFox, 0.05f, flat, 60.0, FLAT_GROUND_Y, 60.0, false, false, 18000.0, 0.0f, 0.0f);
                if (nFox.getState() == FaunaState.IDLE) fennecNightIdles++;
            }
            check(wolfDayRests > wolfNightRests,
                    "Nocturnal storm_wolf should REST more at noon (" + wolfDayRests + ") than midnight (" + wolfNightRests + ")");
            check(fennecDayIdles > fennecNightIdles,
                    "Nocturnal dune_fennec should IDLE more at noon (" + fennecDayIdles + ") than midnight (" + fennecNightIdles + ")");

            // F-10: Two nearby terrestrial animals wandering toward the same point separate
            FaunaSystem sepSys = new FaunaSystem(555L, reg);
            sepSys.setAutoSpawnEnabled(false);
            FaunaEntity a = sepSys.spawnEntity(stagSp, 0.0, FLAT_GROUND_Y, 0.0, 0.0f);
            FaunaEntity b = sepSys.spawnEntity(stagSp, 0.5, FLAT_GROUND_Y, 0.0, 0.0f);
            a.setState(FaunaState.WANDER); a.setStateDuration(20.0f); a.setTarget(0.25, FLAT_GROUND_Y, 15.0);
            b.setState(FaunaState.WANDER); b.setStateDuration(20.0f); b.setTarget(0.25, FLAT_GROUND_Y, 15.0);
            double initDist = Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
            for (int t = 0; t < 20; t++) {
                sepSys.update(0.05, flat, 30.0, FLAT_GROUND_Y, 30.0, false, false, 6000.0, 1, 0.0f, 0.0f);
            }
            double finalDist = Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
            check(finalDist > initDist + 0.5,
                    "Separation steering must push overlapping terrestrial entities apart: init=" + initDist + ", final=" + finalDist);

            // F-09: Per-biome carrying capacity prevents a single biome from taking all 140 slots
            FaunaSystem capSys = new FaunaSystem(2026L, reg, 140, 8.0, 36.0, 96.0);
            for (int t = 0; t < 200; t++) {
                capSys.update(0.1, flat, 0.5, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 1, 0.0f, 0.0f);
            }
            for (var entry : capSys.getCountsByBiome().entrySet()) {
                check(entry.getValue() <= Math.ceil(140 * 0.40),
                        "Single biome '" + entry.getKey() + "' exceeded biome cap: " + entry.getValue());
            }
        } finally {
            flat.shutdown();
        }
        System.out.println("PASS");
    }

    private static void testBatch3ReactionsAndHydrology() {
        System.out.print("[FAUNA-10] Airborne/swimmer player reactions, dolphin leap guard & V7 hydrology API (F-11..F-13)... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        ChunkManager dry = makeFlatWorld(-3, 3, -3, 3, false);
        ChunkManager water = makeFlatWorld(-3, 3, -3, 3, true);
        try {
            // F-11: Flutterer enters FLEE when player gets within 3D flee radius
            FaunaSystem sys = new FaunaSystem(919L, reg);
            sys.setAutoSpawnEnabled(false);
            FaunaSpecies mothSp = reg.getSpecies("lantern_moth");
            FaunaEntity moth = sys.spawnEntity(mothSp, 0.5, FLAT_GROUND_Y + 2.0, 0.5, 0.0f);
            sys.update(0.05, dry, 1.0, FLAT_GROUND_Y + 1.5, 0.5, false, false, 18000.0, 1, 0.0f, 0.0f);
            check(moth.getState() == FaunaState.FLEE,
                    "Flutterer lantern_moth must flee when player enters 3D fleeRadius, got " + moth.getState());

            // F-11: Flyer stays in SOAR but accelerates & climbs when player enters 3D flee radius
            FaunaSpecies eagleSp = reg.getSpecies("ridge_eagle");
            FaunaEntity eagle = sys.spawnEntity(eagleSp, 0.5, FLAT_GROUND_Y + 6.0, 0.5, 0.0f);
            eagle.setGroundY(FLAT_GROUND_Y);
            double startY = eagle.getY();
            sys.update(0.05, dry, 0.5, FLAT_GROUND_Y + 5.0, 0.5, false, false, 6000.0, 1, 0.0f, 0.0f);
            check(eagle.getState() == FaunaState.SOAR && eagle.getY() >= startY,
                    "Eagle should remain in SOAR and climb when startled close in 3D");

            // F-11: Swimmer enters ALERT when player is between fleeRadius and alertRadius
            FaunaSpecies dolphinSp = reg.getSpecies("tide_dolphin");
            double waterSurfaceY = WATER_TOP_BLOCK_Y + 1.0;
            FaunaEntity dolphin = sys.spawnEntity(dolphinSp, 0.5, waterSurfaceY - 1.5, 0.5, 0.0f);
            double alertDist = (dolphinSp.fleeRadius() + dolphinSp.alertRadius()) * 0.5;
            sys.update(0.05, water, 0.5 + alertDist, waterSurfaceY, 0.5, false, false, 6000.0, 1, 0.0f, 0.0f);
            check(dolphin.getState() == FaunaState.ALERT,
                    "Swimmer tide_dolphin must enter ALERT inside alertRadius, got " + dolphin.getState());

            // Dolphin LEAP collision guard stops horizontal velocity against a solid wall
            Chunk wallChunk = water.getChunk(new ChunkPos(0, 0));
            for (int y = WATER_BED_Y; y <= WATER_TOP_BLOCK_Y + 6; y++) {
                wallChunk.setBlockState(1, y, 2, Blocks.STONE.getDefaultState());
            }
            dolphin.setPosition(1.5, waterSurfaceY - 1.0, 1.5);
            dolphin.setState(FaunaState.LEAP);
            dolphin.setVelocity(0.0f, 6.0f, 12.0f);
            sys.update(0.05, water, 60.0, waterSurfaceY, 60.0, false, false, 6000.0, 1, 0.0f, 0.0f);
            check(dolphin.getVz() == 0.0f && dolphin.getZ() < 2.0,
                    "Dolphin LEAP must stop against solid wall instead of clipping through");

            // F-12: Non-V7 world cleanly returns WaterBodyKind.NONE without throwing
            check(sys.getWaterBodyKindAt(water, 0, 0) == com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind.NONE,
                    "V3 world must report WaterBodyKind.NONE from hydrology query");
        } finally {
            dry.shutdown();
            water.shutdown();
        }
        System.out.println("PASS");
    }

    private static void testBatch4HardeningValidation() {
        System.out.print("[FAUNA-11] Species/palette validation & >16 species selection (F-18..F-20)... ");
        FaunaPalette validPal = FaunaPalette.fromSrgb(0x888888, 0x666666, 0xAAAAAA, 0xCCCCCC, 0x444444, 0x111111, 0x000000);

        // F-18: NaN spawnWeight must throw
        boolean threw = false;
        try {
            new FaunaSpecies("bad_nan", "Bad", "plains", FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.DIURNAL,
                    1, 1, Float.NaN, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 2.0f, 5.0f, 3.0f,
                    0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.3f, validPal, "");
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "NaN spawnWeight must be rejected");

        // F-18: Negative moveSpeed / NaN palette channel must throw
        threw = false;
        try {
            new FaunaSpecies("bad_spd", "Bad", "plains", FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.DIURNAL,
                    1, 1, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, -1.0f, 2.0f, 5.0f, 3.0f,
                    0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.3f, validPal, "");
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "Negative moveSpeed must be rejected");

        threw = false;
        try {
            new FaunaPalette(Float.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "NaN FaunaPalette channel must be rejected");

        // F-20: Custom registry with > 16 species in one biome spawns cleanly (including species index >= 16)
        FaunaRegistry bigReg = new FaunaRegistry();
        for (int i = 0; i < 20; i++) {
            float w = (i == 19) ? 10_000.0f : 0.001f;
            bigReg.register(new FaunaSpecies(
                    "custom_sp_" + i, "Custom " + i, "plains",
                    FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CATHEMERAL,
                    1, 1, w, 0.6f, 0.6f, 1.0f, 1.0f,
                    1.0f, 2.0f, 5.0f, 3.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.3f,
                    validPal, ""
            ));
        }
        ChunkManager cm = makeFlatWorld(-3, 3, -3, 3, false);
        try {
            FaunaSystem bigSys = new FaunaSystem(42L, bigReg, 20, 4.0, 20.0, 40.0);
            for (int t = 0; t < 40; t++) {
                bigSys.update(0.1, cm, 0.5, FLAT_GROUND_Y, 0.5, false, false, 6000.0, 1, 0.0f, 0.0f);
            }
            check(bigSys.getCountsBySpecies().getOrDefault("custom_sp_19", 0) > 0,
                    "Species at index 19 (>16) must be selectable by FaunaSystem");
        } finally {
            cm.shutdown();
        }
        System.out.println("PASS");
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            });
        } catch (IOException ignored) {
            // best effort cleanup
        }
    }
}
