package com.mcjournal.test;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.terrain.PlateauModifier;
import com.mcjournal.world.terrain.TerrainModifierPipeline;
import com.mcjournal.world.terrain.WorldGeographyField;
import com.mcjournal.world.terrain.WorldGeographyField.AlpineBasinMeta;
import com.mcjournal.world.terrain.WorldGeographyField.GeographySample;
import com.mcjournal.world.terrain.WorldGeographyField.MarineComponent;
import com.mcjournal.world.terrain.WorldGeographyField.SubmergedBasinMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * E5.4 Stage 3 Test Suite: Deterministic {@link WorldGeographyField} verification.
 * Covers all 8 full-array synthetic minimax Priority-Flood DEM tests, transitive component
 * total-order checks, basin-ID remapping, discrete vs bilinear sampling, narrow land-bridge
 * non-merging, memory layout, modifier reflection, V1-V5 isolation, and 6-seed diagnostics.
 */
public class WorldGeographyFieldTest {

    private static final long[] AUDIT_SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.4 STAGE 3: WORLD GEOGRAPHY FIELD TESTS      ");
        System.out.println("=========================================================");

        testPriorityFlood1SimpleBowlFullArray();
        testPriorityFlood2NestedDoubleBasinFullArray();
        testPriorityFlood3FlatPlateauZeroDepthFullArray();
        testPriorityFlood4SymmetricEqualHeightTieBreakFullArray();
        testPriorityFlood5ZeroMarinePerimeterFallbackFullArray();
        testPriorityFlood6WorseRouteBeforeBetterRouteFullArray();
        testPriorityFlood7DisconnectedInlandDepressionFullArray();
        testPriorityFlood8DisconnectedSecondarySeaOutletsFullArray();
        testMarineComparatorTransitivityAndBasinRemapping();
        testDiscreteVsBilinearSampling();
        testRequiresFrozenPipelineAndReflectsHeightModifiers();
        testV1ToV5IsolationAndSixSeedDiagnostics();

        System.out.println(">>> ALL STAGE 3 WORLD GEOGRAPHY FIELD TESTS PASSED! <<<\n");
    }

    // ---- 1. Simple bowl in sloped ramp (5x5) ----
    private static void testPriorityFlood1SimpleBowlFullArray() {
        System.out.print("[GEO-PF-01] Simple bowl full-array assertions... ");
        int w = 5, d = 5;
        float[] y = {
            55, 55, 55, 55, 55,
            80, 105, 100, 105, 80,
            85, 110,  90, 110, 85,
            90, 110, 110, 110, 90,
            95, 115, 115, 115, 95
        };
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 5; i++) seed[i] = true; // row 0 = ocean
        float[] expFill = {
            62, 62, 62, 62, 62,
            80, 105, 100, 105, 80,
            85, 110, 100, 110, 85,
            90, 110, 110, 110, 90,
            95, 115, 115, 115, 95
        };
        assertFloodExact(w, d, y, seed, 62.0f, expFill);
        System.out.println("PASSED");
    }

    // ---- 2. Nested double-basin (7x5): inner spills to 110, NOT 130 ----
    private static void testPriorityFlood2NestedDoubleBasinFullArray() {
        System.out.print("[GEO-PF-02] Nested double-basin full-array assertions... ");
        int w = 7, d = 5;
        float[] y = {
            60, 60, 60, 60, 60, 60, 60,
            130, 130, 130, 110, 130, 130, 130,
            130, 100, 100, 100, 100, 100, 130,
            130, 100,  85, 115,  95, 100, 130,
            130, 130, 130, 130, 130, 130, 130
        };
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 7; i++) seed[i] = true;
        float[] expFill = {
            62, 62, 62, 62, 62, 62, 62,
            130, 130, 130, 110, 130, 130, 130,
            130, 110, 110, 110, 110, 110, 130,
            130, 110, 110, 115, 110, 110, 130,
            130, 130, 130, 130, 130, 130, 130
        };
        assertFloodExact(w, d, y, seed, 62.0f, expFill);
        System.out.println("PASSED");
    }

    // ---- 3. Flat plateau at Y=100 draining off ocean edge (zero epsilon => dd == 0) ----
    private static void testPriorityFlood3FlatPlateauZeroDepthFullArray() {
        System.out.print("[GEO-PF-03] Flat plateau zero depressionDepth full-array... ");
        int w = 5, d = 5;
        float[] y = new float[w * d];
        Arrays.fill(y, 100.0f);
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 5; i++) {
            y[i] = 60.0f;
            seed[i] = true;
        }
        float[] expFill = new float[w * d];
        Arrays.fill(expFill, 100.0f);
        for (int i = 0; i < 5; i++) expFill[i] = 62.0f;
        assertFloodExact(w, d, y, seed, 62.0f, expFill);
        System.out.println("PASSED");
    }

    // ---- 4. Symmetric equal-height twin saddles (5x5) ----
    private static void testPriorityFlood4SymmetricEqualHeightTieBreakFullArray() {
        System.out.print("[GEO-PF-04] Equal-height twin saddle tie-break invariance... ");
        int w = 5, d = 5;
        float[] y = {
            60, 60, 60, 60, 60,
            120, 105, 120, 105, 120,
            120,  92,  92,  92, 120,
            120,  92,  88,  92, 120,
            120, 120, 120, 120, 120
        };
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 5; i++) seed[i] = true;
        float[] expFill = {
            62, 62, 62, 62, 62,
            120, 105, 120, 105, 120,
            120, 105, 105, 105, 120,
            120, 105, 105, 105, 120,
            120, 120, 120, 120, 120
        };
        float[] a = assertFloodExact(w, d, y, seed, 62.0f, expFill);
        float[] b = WorldGeographyField.computeMinimaxPriorityFlood(w, d, y, seed, 62.0f);
        assert Arrays.equals(a, b) : "Tie-break result must be deterministic";
        System.out.println("PASSED");
    }

    // ---- 5. Zero-marine-seed fallback: perimeter edges seed at preRiverY ----
    private static void testPriorityFlood5ZeroMarinePerimeterFallbackFullArray() {
        System.out.print("[GEO-PF-05] Zero-marine perimeter fallback full-array... ");
        int w = 5, d = 5;
        float[] y = {
            95, 95, 95, 95, 95,
            95, 102, 95, 102, 95,
            95, 102, 90, 102, 95,
            95, 102, 102, 102, 95,
            95, 95, 95, 95, 95
        };
        boolean[] emptySeed = new boolean[w * d];
        float[] expFill = {
            95, 95, 95, 95, 95,
            95, 102, 95, 102, 95,
            95, 102, 95, 102, 95,
            95, 102, 102, 102, 95,
            95, 95, 95, 95, 95
        };
        assertFloodExact(w, d, y, emptySeed, 62.0f, expFill);
        // Perimeter fallback via full buildFromArrays() must never set marine flags or basin IDs
        float[] dryCont = new float[w * d];
        Arrays.fill(dryCont, 0.3f);
        WorldGeographyField dryField = WorldGeographyField.buildFromArrays(
            40, 40, 10, w, d, y, dryCont, new float[w * d], new boolean[w * d]
        );
        for (int iz = 0; iz < d; iz++) {
            for (int ix = 0; ix < w; ix++) {
                byte fl = dryField.getFlagsAtCell(ix, iz);
                assert (fl & WorldGeographyField.QUALIFYING_OCEAN_MASK) == 0
                    : "Perimeter fallback must never set marine flags";
                assert dryField.getSubmergedBasinIdAtCell(ix, iz) == -1
                    : "Perimeter fallback must never assign submergedBasinId";
            }
        }
        System.out.println("PASSED");
    }

    // ---- 6. Worse-route-before-better-route relaxation (catches premature visited[] lock-out!) ----
    private static void testPriorityFlood6WorseRouteBeforeBetterRouteFullArray() {
        System.out.print("[GEO-PF-06] Worse-route-before-better-route relaxation... ");
        // Cell X = (2,2) height=85 is reachable directly via high saddle (2,1)=120 (lower row-major index)
        // AND via a longer detour through low saddle (0,1)=95 -> (0,2)=95 -> (0,3)=95 -> (1,3)=95 -> (2,3)=95 -> (2,2)=85.
        // Premature visited[] lock-out would wrongly keep filled[X]=120 instead of 95!
        int w = 5, d = 5;
        float[] y = {
            60, 60, 60, 60, 60,
            95, 140, 120, 140, 140,
            95, 140,  85, 140, 140,
            95,  95,  95, 140, 140,
            140, 140, 140, 140, 140
        };
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 5; i++) seed[i] = true;
        float[] expFill = {
            62, 62, 62, 62, 62,
            95, 140, 120, 140, 140,
            95, 140,  95, 140, 140,
            95,  95,  95, 140, 140,
            140, 140, 140, 140, 140
        };
        assertFloodExact(w, d, y, seed, 62.0f, expFill);
        System.out.println("PASSED");
    }

    // ---- 7. Disconnected inland submerged depression (Option 1: NOT seeded as outlet) ----
    private static void testPriorityFlood7DisconnectedInlandDepressionFullArray() {
        System.out.print("[GEO-PF-07] Disconnected inland submerged depression full-array... ");
        // Row 0 = qualifying ocean (seeded). Cell (2,3) = Y=55 inland pit surrounded by rim Y=70 (NOT seeded).
        int w = 5, d = 5;
        float[] y = {
            50, 50, 50, 50, 50,
            70, 70, 70, 70, 70,
            80, 75, 70, 75, 80,
            80, 75, 55, 75, 80,
            80, 80, 80, 80, 80
        };
        boolean[] seed = new boolean[w * d];
        for (int i = 0; i < 5; i++) seed[i] = true; // only qualifying ocean
        float[] expFill = {
            62, 62, 62, 62, 62,
            70, 70, 70, 70, 70,
            80, 75, 70, 75, 80,
            80, 75, 70, 75, 80,
            80, 80, 80, 80, 80
        };
        float[] filled = assertFloodExact(w, d, y, seed, 62.0f, expFill);
        // Ocean cells report depth below sea level (62 - 50 = 12); pit reports spill depth (70 - 55 = 15)
        assert filled[2] - y[2] == 12.0f;
        assert filled[3 * w + 2] - y[3 * w + 2] == 15.0f;
        System.out.println("PASSED");
    }

    // ---- 8. Disconnected qualifying secondary sea outlet + intervening ridge/corridor ----
    private static void testPriorityFlood8DisconnectedSecondarySeaOutletsFullArray() {
        System.out.print("[GEO-PF-08] Disconnected secondary sea outlets & ridge draining... ");
        // Row 0 = primary ocean (Y=55, seeded).
        // Row 6 = secondary sea (Y=58, seeded independently).
        // Intervening ridge row 2 = Y=90, pocket at (2,3)=72 between Y=90 (north) and Y=76 saddle (south).
        // Pocket MUST drain to the nearer/lower minimax outlet path via secondary sea (76), NOT north (90)!
        int w = 5, d = 7;
        float[] y = {
            55, 55, 55, 55, 55,
            80, 80, 80, 80, 80,
            90, 90, 90, 90, 90,
            90, 90, 72, 90, 90,
            90, 90, 76, 90, 90,
            82, 82, 76, 82, 82,
            58, 58, 58, 58, 58
        };
        boolean[] seed = new boolean[w * d];
        for (int ix = 0; ix < w; ix++) {
            seed[ix] = true;                 // primary ocean
            seed[6 * w + ix] = true;         // disconnected qualifying secondary sea
        }
        float[] expFill = {
            62, 62, 62, 62, 62,
            80, 80, 80, 80, 80,
            90, 90, 90, 90, 90,
            90, 90, 76, 90, 90,  // drains south to secondary sea via saddle 76 (NOT north over 90!)
            90, 90, 76, 90, 90,
            82, 82, 76, 82, 82,
            62, 62, 62, 62, 62   // secondary sea independently seeded at 62
        };
        assertFloodExact(w, d, y, seed, 62.0f, expFill);
        System.out.println("PASSED");
    }

    private static float[] assertFloodExact(int w, int d, float[] y, boolean[] seed, float sea, float[] expected) {
        float[] actual = WorldGeographyField.computeMinimaxPriorityFlood(w, d, y, seed, sea);
        assert actual.length == expected.length;
        for (int i = 0; i < expected.length; i++) {
            assert Float.compare(actual[i], expected[i]) == 0
                : "filled mismatch at idx=" + i + " (" + (i % w) + "," + (i / w) + "): got "
                  + actual[i] + " expected " + expected[i];
            float dd = actual[i] - y[i];
            assert dd >= 0.0f : "negative depressionDepth at idx=" + i + ": " + dd;
            assert Float.compare(dd, expected[i] - y[i]) == 0 : "dd mismatch at idx=" + i;
        }
        return actual;
    }

    // ---- Comparator transitivity & deterministic basin ID remapping ----
    private static void testMarineComparatorTransitivityAndBasinRemapping() {
        System.out.print("[GEO-CMP-01] Transitive total order & basin ID remapping... ");

        // Construct A, B, C where raw score gaps between A-B and B-C are < 1e-6, while A-C > 1e-6
        // With quantization to 1e-6 buckets, ordering MUST be identical across all 6 permutations!
        MarineComponent a = new MarineComponent(100, 3.0, -0.4, 1, 100.0000014, Math.round(100.0000014 * 1_000_000.0));
        MarineComponent b = new MarineComponent(100, 3.0, -0.4, 2, 100.0000007, Math.round(100.0000007 * 1_000_000.0));
        MarineComponent c = new MarineComponent(100, 3.0, -0.4, 3, 100.0000000, Math.round(100.0000000 * 1_000_000.0));

        MarineComponent[] base = {a, b, c};
        int[][] perms = {{0,1,2},{0,2,1},{1,0,2},{1,2,0},{2,0,1},{2,1,0}};
        List<Integer> refOrder = null;
        for (int[] perm : perms) {
            List<MarineComponent> list = new ArrayList<>();
            for (int idx : perm) list.add(base[idx]);
            list.sort(WorldGeographyField.MARINE_TOTAL_ORDER);
            List<Integer> ids = list.stream().map(MarineComponent::firstCell).toList();
            if (refOrder == null) refOrder = ids;
            else assert ids.equals(refOrder) : "Order-dependent sort: " + ids + " vs " + refOrder;
        }
        assert refOrder.equals(List.of(1, 2, 3));

        // Verify remapping: primary -> 0, secondary -> 1, inland (failed cont<0) -> 2, inland (cont>=0) -> 3
        int g = 60, cells = g * g;
        float[] y = new float[cells];
        float[] cont = new float[cells];
        float[] vd = new float[cells];
        boolean[] ew = new boolean[cells];
        Arrays.fill(y, 70.0f);
        Arrays.fill(cont, 0.2f);
        // Primary ocean: 30x25 = 750 cells at top-left
        for (int z = 1; z <= 25; z++) for (int x = 1; x <= 30; x++) {
            y[z * g + x] = 54.0f; cont[z * g + x] = -0.45f;
        }
        // Secondary sea: 25x22 = 550 cells at bottom-right (separated by dry land)
        for (int z = 35; z <= 56; z++) for (int x = 33; x <= 57; x++) {
            y[z * g + x] = 58.0f; cont[z * g + x] = -0.35f;
        }
        // Small cont < 0 depression: 5x5 = 25 cells (< 500 => inland!)
        for (int z = 35; z <= 39; z++) for (int x = 2; x <= 6; x++) {
            y[z * g + x] = 58.0f; cont[z * g + x] = -0.30f;
        }
        // Positive cont submerged depression: 6x6 = 36 cells (excluded from marine BFS!)
        for (int z = 45; z <= 50; z++) for (int x = 2; x <= 7; x++) {
            y[z * g + x] = 58.0f; cont[z * g + x] = 0.25f;
        }

        WorldGeographyField field = WorldGeographyField.buildFromArrays(590, 590, 10, g, g, y, cont, vd, ew);
        List<SubmergedBasinMeta> metas = field.getSubmergedBasins();
        assert metas.size() == 4 : "Expected 4 basins, got " + metas.size();
        assert metas.get(0).basinId() == 0 && metas.get(0).roleFlag() == WorldGeographyField.FLAG_MAIN_OCEAN;
        assert metas.get(1).basinId() == 1 && metas.get(1).roleFlag() == WorldGeographyField.FLAG_SECONDARY_OCEAN;
        assert metas.get(2).basinId() == 2 && metas.get(2).roleFlag() == WorldGeographyField.FLAG_INLAND_DEPRESSION;
        assert metas.get(2).area() == 36 && !metas.get(2).pureNegativeCont(); // ordered by area desc!
        assert metas.get(3).basinId() == 3 && metas.get(3).roleFlag() == WorldGeographyField.FLAG_INLAND_DEPRESSION;
        assert metas.get(3).area() == 25 && metas.get(3).pureNegativeCont();

        // Zero-marine DEM with one cont >= 0 inland submerged pit: ID 0 stays reserved for FLAG_MAIN_OCEAN,
        // so the first inland depression MUST receive submergedBasinId == 1 (never 0)!
        int sg = 10, sc = sg * sg;
        float[] sy = new float[sc];
        float[] scnt = new float[sc];
        Arrays.fill(sy, 72.0f);
        Arrays.fill(scnt, 0.25f);
        sy[4 * sg + 4] = 55.0f;
        sy[4 * sg + 5] = 55.0f;
        WorldGeographyField noMarine = WorldGeographyField.buildFromArrays(
            90, 90, 10, sg, sg, sy, scnt, new float[sc], new boolean[sc]
        );
        assert noMarine.getSubmergedBasins().size() == 1;
        SubmergedBasinMeta pit = noMarine.getSubmergedBasins().get(0);
        assert pit.basinId() == 1 : "Inland depression must NEVER receive reserved ID 0, got " + pit.basinId();
        assert pit.roleFlag() == WorldGeographyField.FLAG_INLAND_DEPRESSION;
        assert noMarine.getSubmergedBasinIdAtCell(4, 4) == 1;
        assert noMarine.getSubmergedBasinIdAtCell(5, 4) == 1;
        assert noMarine.getSubmergedBasinIdAtCell(0, 0) == -1;
        assert (noMarine.getFlagsAtCell(4, 4) & WorldGeographyField.QUALIFYING_OCEAN_MASK) == 0;
        System.out.println("PASSED");
    }

    // ---- Discrete nearest-cell flags/IDs vs bilinear continuous fields ----
    private static void testDiscreteVsBilinearSampling() {
        System.out.print("[GEO-SMP-01] Discrete IDs/flags snap; continuous fields bilerp... ");
        int g = 5;
        float[] y = new float[g * g];
        float[] cont = new float[g * g];
        float[] vd = new float[g * g];
        boolean[] ew = new boolean[g * g];
        Arrays.fill(y, 70.0f);
        Arrays.fill(cont, 0.2f);
        y[0] = 50.0f; cont[0] = -0.5f; // cell (0,0) primary ocean
        y[1] = 90.0f; cont[1] = 0.2f;  // cell (1,0) dry hill

        WorldGeographyField f = WorldGeographyField.buildFromArrays(40, 40, 10, g, g, y, cont, vd, ew);
        GeographySample mid = f.sample(5.0, 0.0);
        // Bilinear midpoint between 50 and 90 is exactly 70.0
        assert Math.abs(mid.preRiverY() - 70.0f) < 1e-4f : "Expected bilerp 70.0, got " + mid.preRiverY();
        // Discrete ID & flags snap to nearest corner (round(0.5) = 1 => dry land, basinId = -1)
        assert mid.submergedBasinId() == -1 : "Discrete ID must snap, not average";
        assert !mid.hasFlag(WorldGeographyField.FLAG_MAIN_OCEAN);
        // Closer to (0,0) snaps to ocean
        GeographySample nearSea = f.sample(4.9, 0.0);
        assert nearSea.submergedBasinId() == 0 && nearSea.hasFlag(WorldGeographyField.FLAG_MAIN_OCEAN);
        System.out.println("PASSED");
    }

    // ---- Requires frozen pipeline & reflects pre-construction height modifier ----
    private static void testRequiresFrozenPipelineAndReflectsHeightModifiers() {
        System.out.print("[GEO-LIFE-01] Requires frozen pipeline & reflects height modifiers... ");
        long seed = 20261223L;
        WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
        TerrainGenerator raw = new TerrainGenerator(seed, b);
        TerrainModifierPipeline unfrozen = new TerrainModifierPipeline();
        try {
            WorldGeographyField.build(b, raw.getClimateSampler(), raw.getBiomeSampler(),
                raw.getRegionalTerrainV3(), unfrozen);
            throw new AssertionError("Expected IllegalStateException for unfrozen pipeline");
        } catch (IllegalStateException expected) {
            // ok
        }

        TerrainModifierPipeline withPlat = new TerrainModifierPipeline();
        withPlat.addModifier(new PlateauModifier("test_plat", 1000, 1100, 1000, 1100, 132.0, 0));
        TerrainGenerator modGen = new TerrainGenerator(seed, b, null, withPlat, null);
        assert modGen.getModifierPipeline().isFrozen();
        WorldGeographyField modField = modGen.getGeographyField();
        assert modField != null;
        assert Math.abs(modField.getPreRiverYAtCell(105, 105) - 132.0f) < 1e-4f
            : "Expected plateau height 132.0 reflected in WorldGeographyField";
        System.out.println("PASSED");
    }

    // ---- V1-V5 isolation + 6-seed determinism, invariants & ocean diagnostics ----
    private static void testV1ToV5IsolationAndSixSeedDiagnostics() {
        System.out.println("[GEO-6S-01] V1-V5 isolation & 6-seed invariants/diagnostics:");

        for (int ver : new int[]{1, 2, 3, 4, 5}) {
            WorldBounds bv = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, ver));
            TerrainGenerator gv = new TerrainGenerator(20261223L, bv);
            assert gv.getGeographyField() == null : "V" + ver + " must NOT construct WorldGeographyField";
        }

        for (long seed : AUDIT_SEEDS) {
            WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            TerrainGenerator g1 = new TerrainGenerator(seed, b);
            TerrainGenerator g2 = new TerrainGenerator(seed, b);
            WorldGeographyField f1 = g1.getGeographyField();
            WorldGeographyField f2 = g2.getGeographyField();

            assert f1 != null && f2 != null;
            assert f1.getCellCount() == 251 * 251;
            assert f1.estimatedArrayBytes() == 3_213_051L;
            String sha1 = f1.computeSha256();
            String sha2 = f2.computeSha256();
            assert sha1.equals(sha2) : "Non-deterministic WorldGeographyField on seed " + seed;

            // Marine purity & basin ID invariants
            int gw = f1.getGridWidth(), gd = f1.getGridDepth();
            int dryMarine = 0, badContMarine = 0, badPosInland = 0;
            int alpineT1 = 0, alpineT2 = 0, alpineT3 = 0;
            for (AlpineBasinMeta ab : f1.getAlpineBasins()) {
                if (ab.tier() == 1) alpineT1++;
                else if (ab.tier() == 2) alpineT2++;
                else alpineT3++;
            }
            ClimateSampler cs = g1.getClimateSampler();
            for (int iz = 0; iz < gd; iz++) {
                int wz = Math.min(iz * f1.getStep(), f1.getWorldDepth() - 1);
                for (int ix = 0; ix < gw; ix++) {
                    int wx = Math.min(ix * f1.getStep(), f1.getWorldWidth() - 1);
                    byte fl = f1.getFlagsAtCell(ix, iz);
                    float y = f1.getPreRiverYAtCell(ix, iz);
                    boolean isQual = (fl & WorldGeographyField.QUALIFYING_OCEAN_MASK) != 0;
                    if (isQual && y > WorldGeographyField.SEA_LEVEL) dryMarine++;
                    if (isQual && cs.sample(wx, wz).continentalness() >= 0.0) badContMarine++;
                    if (y <= WorldGeographyField.SEA_LEVEL && cs.sample(wx, wz).continentalness() >= 0.0
                        && (fl & WorldGeographyField.FLAG_INLAND_DEPRESSION) == 0) badPosInland++;
                }
            }
            assert dryMarine == 0 : "Found dry qualifying marine cells on seed " + seed;
            assert badContMarine == 0 : "Found cont >= 0 qualifying marine cells on seed " + seed;
            assert badPosInland == 0 : "Found cont >= 0 submerged cell without INLAND_DEPRESSION on seed " + seed;

            SubmergedBasinMeta primary = f1.getSubmergedBasins().get(0);
            assert primary.basinId() == 0 && primary.roleFlag() == WorldGeographyField.FLAG_MAIN_OCEAN;

            int secArea = 0;
            for (SubmergedBasinMeta m : f1.getSubmergedBasins()) {
                if (m.roleFlag() == WorldGeographyField.FLAG_SECONDARY_OCEAN) secArea += m.area();
            }
            double secPriRatio = (double) secArea / primary.area();

            // Cold Tier-3 count (diagnostic only — zero calibration!)
            int coldT3 = 0;
            for (AlpineBasinMeta ab : f1.getAlpineBasins()) {
                int c = 0;
                for (int iz = ab.minZ(); iz <= ab.maxZ(); iz++) {
                    for (int ix = ab.minX(); ix <= ab.maxX(); ix++) {
                        if (f1.getAlpineBasinIdAtCell(ix, iz) != ab.basinId()) continue;
                        int wx = Math.min(ix * f1.getStep(), f1.getWorldWidth() - 1);
                        int wz = Math.min(iz * f1.getStep(), f1.getWorldDepth() - 1);
                        ClimateParameters cl = cs.sample(wx, wz);
                        double eT = BiomeSampler.computeEffectiveTemperature(cl, Math.round(f1.getPreRiverYAtCell(ix, iz)));
                        if (eT <= -0.05) c++;
                    }
                }
                if (ab.tier() == 3 && c > 0) coldT3++;
            }

            // Narrow land-bridge non-merging check on canonical seed 20261223:
            // Verify distinct secondary sea basins keep distinct IDs and land separates them
            if (seed == 20261223L) {
                assert f1.getSecondaryOceanCount() == 4
                    : "Expected 4 secondary seas on 20261223, got " + f1.getSecondaryOceanCount();
                // Check every pair of distinct qualifying marine basins has NO 4-adjacent cells
                for (int iz = 0; iz < gd; iz++) {
                    for (int ix = 0; ix < gw; ix++) {
                        short id = f1.getSubmergedBasinIdAtCell(ix, iz);
                        byte fl = f1.getFlagsAtCell(ix, iz);
                        if ((fl & WorldGeographyField.QUALIFYING_OCEAN_MASK) == 0) continue;
                        if (ix + 1 < gw && (f1.getFlagsAtCell(ix + 1, iz) & WorldGeographyField.QUALIFYING_OCEAN_MASK) != 0) {
                            assert f1.getSubmergedBasinIdAtCell(ix + 1, iz) == id : "Adjacent marine seas merged!";
                        }
                        if (iz + 1 < gd && (f1.getFlagsAtCell(ix, iz + 1) & WorldGeographyField.QUALIFYING_OCEAN_MASK) != 0) {
                            assert f1.getSubmergedBasinIdAtCell(ix, iz + 1) == id : "Adjacent marine seas merged!";
                        }
                    }
                }
            }

            System.out.printf(
                "  seed=%-10d | sha=%s.. | pri=%d (d=%.2f, h=%d, q=%.3f, asp=%.2f, fill=%.2f) | sec=%d (ratio=%.2f) | shoreC=%.3f | alp(T1/T2/T3=%d/%d/%d, coldT3=%d)%n",
                seed, sha1.substring(0, 10), primary.area(), primary.meanDepth(), primary.holeCount(),
                primary.isoQ(), primary.aspectRatio(), primary.fillRatio(),
                f1.getSecondaryOceanCount(), secPriRatio, f1.getMeanShoreCont(),
                alpineT1, alpineT2, alpineT3, coldT3
            );
        }
        System.out.println("  PASSED (6/6 seeds deterministic, pure & verified)");
    }
}
