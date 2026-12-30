package com.mcjournal.test;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.WorldHydrologyField;
import com.mcjournal.world.terrain.WorldHydrologyField.BasinCandidate;
import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.HydrologyValidationDiagnostic;
import com.mcjournal.world.terrain.WorldHydrologyField.OutletState;
import com.mcjournal.world.terrain.WorldHydrologyField.RawWaterQuery;
import com.mcjournal.world.terrain.WorldHydrologyField.RiverSegment;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkKind;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyRecord;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * E5.5 Stage 4 Test Suite: Physical spillway realization &amp; fixed-point reconciliation,
 * unified {@code riverBodyId} networks (Option A), {@code corridor(S)} watershed preservation,
 * 9-check merged-world validator + {@link HydrologyValidationDiagnostic}, shuffled-order ID
 * determinism, multi-lake batch downgrade, and real V7 Pass 4a/4b.
 */
public class HydrologyStage4Test {

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.5 STAGE 4: RIVERS, SPILLWAYS & VALIDATOR    ");
        System.out.println("=========================================================");

        testDiagnosticRecordValidation();
        testSpillwayLowRunoffNarrowConnectorAndBlockedDowngrade();
        testSpillwayOceanDirectCarving();
        testRealWorldPass4aAnd4bSeed20261223();
        testRiverIdentityCrossReferencesAndDisjointNamespaces();
        testShuffledCandidateOrderDeterminism();
        testMultiLakeSharedDownstreamBatchReconciliation();

        System.out.println(">>> ALL STAGE 4 RIVERS, SPILLWAYS & VALIDATOR TESTS PASSED! <<<\n");
    }

    private static void testDiagnosticRecordValidation() {
        System.out.print("[E5.5-S4-01] HydrologyValidationDiagnostic rejects invalid code/blank detail... ");
        boolean caughtBadCode = false;
        try {
            new HydrologyValidationDiagnostic(0, -1, 0, -1, -1, "BOGUS_CODE", 10, 62, 10, 60, 62, "msg");
        } catch (IllegalArgumentException e) {
            caughtBadCode = true;
        }
        assert caughtBadCode;

        boolean caughtBlank = false;
        try {
            new HydrologyValidationDiagnostic(0, -1, 0, -1, -1, "UPHILL_STEP", 10, 62, 10, 60, 62, "   ");
        } catch (IllegalArgumentException e) {
            caughtBlank = true;
        }
        assert caughtBlank;

        var ok = new HydrologyValidationDiagnostic(1, 2, 0, -1, 3, "LEAK_EXPOSED_WALL", 100, 70, 200, 68, 70, "wall<70");
        assert ok.wx() == 100 && ok.wy() == 70 && ok.wz() == 200;
        System.out.println("PASSED");
    }

    private static void testSpillwayLowRunoffNarrowConnectorAndBlockedDowngrade() {
        System.out.print("[E5.5-S4-02] Low-runoff CARVED_SPILLWAY vs uncarvable SPILLWAY_UNREALIZED... ");
        int ww = 50, wd = 40, step = 10, gw = 6, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 95);
        carveRect(h, 0, 0, 49, 4, 58);
        carveRect(h, 16, 16, 22, 22, 80);
        h[15][20] = 85; h[14][20] = 82; h[13][20] = 78; h[12][20] = 74;
        h[11][20] = 70; h[10][20] = 66; h[9][20] = 65; h[8][20] = 64;
        h[7][20] = 63; h[6][20] = 62; h[5][20] = 62;

        boolean[] ocean = new boolean[gw * gd];
        for (int ix = 0; ix < gw; ix++) ocean[ix] = true;
        float[] baseY = flatArr(gw * gd, 95.0f);
        float[] filledY = flatArr(gw * gd, 95.0f);
        for (int ix = 0; ix < gw; ix++) { baseY[ix] = 58; filledY[ix] = 62; }
        baseY[1 * gw + 2] = 66; filledY[1 * gw + 2] = 66;
        baseY[2 * gw + 2] = 80; filledY[2 * gw + 2] = 85;

        BasinCandidate lakeCand = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 85.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 19, 19, 16, 2
        );
        float[] dryMoist = flatArr(gw * gd, -0.5f);
        WorldHydrologyField f = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, ocean, dryMoist, flatArr(gw * gd, 0.05f),
            List.of(lakeCand), (x, z) -> h[z][x], 32
        );
        assert f.getValidationDiagnostics().isEmpty() : "Unexpected validator diagnostics: " + f.getValidationDiagnostics();
        BodyComponentRecord bc = f.getBodyComponents().get(f.getCellComponentId(2 * gw + 2));
        assert bc.outletState() == OutletState.CARVED_SPILLWAY && !bc.isTerminal()
            : "Expected low-runoff CARVED_SPILLWAY, got " + bc.outletState() + " terminal=" + bc.isTerminal();
        assert f.getCellSinkId(2 * gw + 2) == 0;
        RawWaterQuery sillQ = f.queryRawWater(20, 15, h[15][20]);
        assert sillQ.kind() == WaterBodyKind.RIVER && sillQ.hydroBedTargetY() <= 84 && sillQ.segmentId() >= 0;

        h[10][21] = 55;
        WorldHydrologyField fBlocked = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, ocean, dryMoist, flatArr(gw * gd, 0.05f),
            List.of(lakeCand), (x, z) -> h[z][x], 32
        );
        assert fBlocked.getValidationDiagnostics().isEmpty()
            : "Unexpected validator diagnostics on downgraded lake: " + fBlocked.getValidationDiagnostics();
        BodyComponentRecord bcB = fBlocked.getBodyComponents().get(fBlocked.getCellComponentId(2 * gw + 2));
        assert bcB.outletState() == OutletState.SPILLWAY_UNREALIZED && bcB.isTerminal();
        assert fBlocked.getCellSinkId(2 * gw + 2) > 0;
        assert fBlocked.getSpillwayDowngradeCount() == 1;
        assert fBlocked.queryRawWater(20, 15, h[15][20]).kind() == WaterBodyKind.NONE;
        System.out.println("PASSED");
    }

    private static void testSpillwayOceanDirectCarving() {
        System.out.print("[E5.5-S4-03] W==62 ocean-direct carved sill (CARVED_SPILLWAY, segId=-1)... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 70);
        carveRect(h, 0, 0, 14, 14, 58);
        carveRect(h, 16, 16, 22, 22, 58);
        h[15][14] = 58; h[15][15] = 62; h[16][15] = 62;
        boolean[] ocean = new boolean[gw * gd];
        ocean[0] = true; ocean[1] = true; ocean[gw] = true; ocean[gw + 1] = true;
        float[] baseY = flatArr(gw * gd, 70);
        float[] filledY = flatArr(gw * gd, 70);
        filledY[2 * gw + 2] = 62;
        BasinCandidate c = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 62.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 19, 19, 16, 2
        );
        WorldHydrologyField f = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, ocean, new float[gw * gd], flatArr(gw * gd, 0.05f),
            List.of(c), (x, z) -> h[z][x], 32
        );
        assert f.getValidationDiagnostics().isEmpty() : "Diagnostics: " + f.getValidationDiagnostics();
        BodyComponentRecord bc = f.getBodyComponents().get(f.getCellComponentId(2 * gw + 2));
        assert bc.outletState() == OutletState.CARVED_SPILLWAY && !bc.isTerminal() && bc.outletSegmentId() == -1;
        RawWaterQuery sill = f.queryRawWater(15, 16, 62);
        assert sill.kind() == WaterBodyKind.PRIMARY_OCEAN && sill.bodyId() == 0 && sill.waterSurfaceY() == 62 && sill.hydroBedTargetY() <= 61;
        System.out.println("PASSED");
    }

    private static void testRealWorldPass4aAnd4bSeed20261223() {
        System.out.print("[E5.5-S4-04] Real V7 world (seed 20261223) Pass 4a+4b & 9-check validator... ");
        long seed = 20261223L;
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
        TerrainGenerator g7 = new TerrainGenerator(seed, b7);
        WorldHydrologyField f = g7.getHydrologyField();

        if (!f.getValidationDiagnostics().isEmpty()) {
            System.out.println("\n  FIRST 5 DIAGNOSTICS:");
            for (int i = 0; i < Math.min(5, f.getValidationDiagnostics().size()); i++) {
                System.out.println("    " + f.getValidationDiagnostics().get(i));
            }
            throw new AssertionError("9-check validator returned " + f.getValidationDiagnostics().size() + " errors!");
        }
        long riverBodies = f.getWaterBodies().stream().filter(w -> w.kind() == WaterBodyKind.RIVER).count();
        long pools = f.getWaterBodies().stream().filter(w -> w.kind() == WaterBodyKind.WETLAND_POOL).count();
        System.out.printf("PASSED (bodies=%d, riverNets=%d, segs=%d, pools=%d, pruned=%d, downgraded=%d, iters=%d, arrays=%.2fMiB, objGraph=%.2fMiB)%n",
            f.getWaterBodies().size(), riverBodies, f.getRiverSegments().size(), pools,
            f.getPrunedSegmentCount(), f.getSpillwayDowngradeCount(), f.getReconciliationIterations(),
            f.estimatedRetainedArrayBytes() / (1024.0 * 1024.0),
            f.estimateFullObjectGraphBytes() / (1024.0 * 1024.0));
    }

    private static void testRiverIdentityCrossReferencesAndDisjointNamespaces() {
        System.out.print("[E5.5-S4-05] Disjoint ID namespaces & riverBodyId cross-references... ");
        long seed = 20261223L;
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
        TerrainGenerator g7 = new TerrainGenerator(seed, b7);
        WorldHydrologyField f = g7.getHydrologyField();
        Set<Integer> bodyIds = new HashSet<>();
        for (WaterBodyRecord wb : f.getWaterBodies()) {
            assert bodyIds.add(wb.bodyId());
            if (wb.kind() == WaterBodyKind.RIVER) {
                assert wb.componentIds().isEmpty() && !wb.segmentIds().isEmpty();
            } else if (wb.kind() == WaterBodyKind.WETLAND_POOL) {
                assert wb.componentIds().isEmpty() && wb.segmentIds().isEmpty();
            }
        }
        Set<Integer> segIds = new HashSet<>();
        for (RiverSegment rs : f.getRiverSegments()) {
            assert segIds.add(rs.segmentId());
            WaterBodyRecord parentBody = f.getWaterBodies().get(rs.riverBodyId());
            assert parentBody.kind() == WaterBodyKind.RIVER;
            assert parentBody.segmentIds().contains(rs.segmentId());
            assert parentBody.targetSinkId() == rs.watershedSinkId();
        }
        System.out.println("PASSED");
    }

    private static void testShuffledCandidateOrderDeterminism() {
        System.out.print("[E5.5-S4-06] Shuffled candidate input order produces identical IDs & SHA-256... ");
        int ww = 60, wd = 60, step = 10, gw = 7, gd = 7;
        int[][] h = new int[wd][ww];
        fill(h, 95);
        carveRect(h, 12, 12, 22, 22, 80);
        carveRect(h, 36, 36, 46, 46, 80);
        float[] baseY = flatArr(gw * gd, 95);
        float[] filledY = flatArr(gw * gd, 95);
        baseY[2 * gw + 2] = 80; filledY[2 * gw + 2] = 85;
        baseY[4 * gw + 4] = 80; filledY[4 * gw + 4] = 88;
        BasinCandidate cA = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 85, 4, 2 * gw + 2, 1, 1, 2, 2, 17, 17, 16, 2
        );
        BasinCandidate cB = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 88, 4, 4 * gw + 4, 3, 3, 5, 5, 41, 41, 16, 2
        );
        WorldHydrologyField f1 = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            flatArr(gw * gd, 0), flatArr(gw * gd, 0.05f), List.of(cA, cB), (x, z) -> h[z][x], 32
        );
        WorldHydrologyField f2 = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            flatArr(gw * gd, 0), flatArr(gw * gd, 0.05f), List.of(cB, cA), (x, z) -> h[z][x], 32
        );
        assert f1.computeSha256().equals(f2.computeSha256())
            : "Shuffled candidate order changed canonical IDs or SHA-256!";
        System.out.println("PASSED");
    }

    private static void testMultiLakeSharedDownstreamBatchReconciliation() {
        System.out.print("[E5.5-S4-07] Multi-lake shared-downstream batch spillway downgrade... ");
        int ww = 60, wd = 40, step = 10, gw = 7, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 95);
        carveRect(h, 0, 0, 59, 4, 58);
        carveRect(h, 10, 20, 16, 26, 85);
        carveRect(h, 30, 20, 36, 26, 85);
        h[19][13] = 90; h[18][13] = 86; h[17][13] = 82; h[16][13] = 78; h[15][13] = 74;
        h[14][13] = 70; h[13][13] = 66; h[12][13] = 64; h[11][13] = 63; h[10][13] = 62;
        h[10][14] = 55;
        h[19][33] = 90; h[18][33] = 86; h[17][33] = 82; h[16][33] = 78; h[15][33] = 74;
        h[14][33] = 70; h[13][33] = 66; h[12][33] = 64; h[11][33] = 63; h[10][33] = 62;
        h[10][34] = 55;
        for (int z = 5; z <= 9; z++) { h[z][13] = 62; h[z][33] = 62; }

        boolean[] ocean = new boolean[gw * gd];
        for (int ix = 0; ix < gw; ix++) ocean[ix] = true;
        float[] baseY = flatArr(gw * gd, 95), filledY = flatArr(gw * gd, 95);
        for (int ix = 0; ix < gw; ix++) { baseY[ix] = 58; filledY[ix] = 62; }
        baseY[1 * gw + 1] = 66; filledY[1 * gw + 1] = 66;
        baseY[1 * gw + 3] = 66; filledY[1 * gw + 3] = 66;
        baseY[2 * gw + 1] = 85; filledY[2 * gw + 1] = 90;
        baseY[2 * gw + 3] = 85; filledY[2 * gw + 3] = 90;
        BasinCandidate cA = new BasinCandidate(WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 90, 4, 2 * gw + 1, 1, 2, 1, 2, 13, 23, 16, 2);
        BasinCandidate cB = new BasinCandidate(WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 90, 4, 2 * gw + 3, 3, 2, 3, 2, 33, 23, 16, 2);

        WorldHydrologyField f = WorldHydrologyField.buildFullFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, ocean,
            flatArr(gw * gd, -0.5f), flatArr(gw * gd, 0.05f), List.of(cA, cB), (x, z) -> h[z][x], 32
        );
        assert f.getValidationDiagnostics().isEmpty() : "Diagnostics: " + f.getValidationDiagnostics();
        assert f.getSpillwayDowngradeCount() == 2 : "Expected 2 downgraded lakes, got " + f.getSpillwayDowngradeCount();
        assert f.getCellSinkId(2 * gw + 1) != 0 && f.getCellSinkId(2 * gw + 3) != 0;
        assert f.getCellSinkId(2 * gw + 1) != f.getCellSinkId(2 * gw + 3);
        System.out.println("PASSED");
    }

    private static void fill(int[][] h, int val) {
        for (int[] row : h) Arrays.fill(row, val);
    }

    private static void carveRect(int[][] h, int x0, int z0, int x1, int z1, int val) {
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) h[z][x] = val;
        }
    }

    private static float[] flatArr(int n, float val) {
        float[] a = new float[n];
        Arrays.fill(a, val);
        return a;
    }
}
