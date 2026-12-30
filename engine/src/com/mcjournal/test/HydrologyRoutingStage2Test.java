package com.mcjournal.test;

import com.mcjournal.world.terrain.HydrologyRouter;
import com.mcjournal.world.terrain.HydrologyRouter.PriorityFloodResult;
import com.mcjournal.world.terrain.HydrologyRouter.ProvenOutlet;
import com.mcjournal.world.terrain.HydrologyRouter.RoutingResult;
import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.DrainKind;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkKind;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkRecord;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * E5.5 Stage 2 Test Suite: Deterministic provisional routing core ({@link HydrologyRouter}).
 *
 * <p>Covers 8-connected minimax Priority-Flood, partitioned flat resolution, strict 5-tuple rank
 * monotonicity, flat land bordering PRIMARY_OCEAN (Y=62) and terminal lakes (Y=100), equal-height
 * dual lakes, MULTI_BODY_DIVIDE tiles, split body (one draining + one terminal component),
 * M5 no-ocean fallback world, collision-proof SinkRecord IDs, double[] runoff conservation
 * (small headwaters and 50,000+ cell convergent basin), Beven-Kirkby specific-catchment TWI,
 * and signed HAND diagnostics.</p>
 */
public class HydrologyRoutingStage2Test {

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.5 STAGE 2: HYDROLOGY ROUTING CORE TESTS     ");
        System.out.println("=========================================================");

        testPriorityFloodBowlNestedAndDiagonal();
        testFlatLandBorderingOceanAndTerminalLake();
        testEqualHeightDualLakesSealedSeparation();
        testMultiBodyDivideAndSplitBodyTwoComponents();
        testNoOceanFallbackAndNamespaceUniqueness();
        testLargeConvergentRunoffConservationDoublePrecision();
        testSpecificCatchmentTwiAndMoistureInvariance();
        testSignedHandAndTerminalDryInfinity();

        System.out.println(">>> ALL STAGE 2 HYDROLOGY ROUTING CORE TESTS PASSED! <<<\n");
    }

    private static void testPriorityFloodBowlNestedAndDiagonal() {
        System.out.print("[E5.5-S2-01] 8-conn Priority-Flood (bowl, nested, diagonal path)... ");
        int w = 5, d = 5;
        float[] y = {
            60, 60, 60, 60, 60,
            120, 120, 120, 120, 120,
            120, 120,  90, 120, 120,
            120,  80, 120, 120, 120,
            120, 120, 120, 120, 120
        };
        // Diagonal escape path from (2,2)=90 -> (1,3)=80 -> wait, block north with 120 except diagonal (1,1)=95 -> (0,0)=60
        y[1 * w + 1] = 95;
        boolean[] ocean = new boolean[w * d];
        for (int i = 0; i < 5; i++) ocean[i] = true;
        PriorityFloodResult pf = HydrologyRouter.computePriorityFlood8(w, d, y, ocean, 62.0f);
        assert pf.hasPrimaryOcean();
        assert pf.filledY()[2 * w + 2] == 95.0f : "Expected diagonal spill 95, got " + pf.filledY()[2 * w + 2];
        assert pf.filledY()[3 * w + 1] == 95.0f : "Expected (1,3)=80 to spill via (2,2) to 95";
        System.out.println("PASSED");
    }

    private static void testFlatLandBorderingOceanAndTerminalLake() {
        System.out.print("[E5.5-S2-02] Partitioned flat isolation (land=62/ocean=62, land=100/lake=100)... ");
        int w = 6, d = 4;
        float[] baseY = {
            62, 62, 62, 62, 62, 62,
            62, 62, 62, 62, 62, 62,
            130, 130, 130, 130, 130, 130, // high divide separating the Y=62 and Y=100 flats
            100, 100, 100, 100, 100, 100
        };
        int[] owner = {
            0, 0, -1, -1, -1, -1,
            0, 0, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1,
            1, 1, -1, -1, -1, -1
        };
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN, SinkKind.ENDORHEIC_LAKE};
        RoutingResult r = runSimple(w, d, baseY, baseY, owner, null, true, kinds, null);
        verifyAcyclicAndStrictRank(r, baseY, owner, null);

        // Ocean cells stay terminal (sinkId=0), land at 62 stays UNOWNED (componentId=-1) and drains to sink 0!
        assert r.cellComponentId()[2] == -1 && owner[2] == -1;
        assert r.receiver()[0] == -1 && r.receiver()[2] != -1;
        assert r.cellSinkId()[2] == 0 && r.cellSinkId()[5] == 0;
        // Lake at 100 stays terminal (ownSinkId != 0), land at 100 routes into lake!
        int lakeComp = r.cellComponentId()[3 * w];
        int lakeSink = r.bodyComponents().get(lakeComp).ownSinkId();
        assert lakeSink > 0 && r.sinks().get(lakeSink).sinkKind() == SinkKind.ENDORHEIC_LAKE;
        assert r.receiver()[3 * w] == -1 && r.receiver()[3 * w + 2] != -1;
        assert r.cellSinkId()[3 * w + 2] == lakeSink;
        System.out.println("PASSED");
    }

    private static void testEqualHeightDualLakesSealedSeparation() {
        System.out.print("[E5.5-S2-03] Equal-height dual lakes stay separate without cross-drain... ");
        int w = 4, d = 2;
        float[] y = {100, 100, 100, 100, 100, 100, 100, 100};
        int[] owner = {1, 1, 2, 2, 1, 1, 2, 2};
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN, SinkKind.ENDORHEIC_LAKE, SinkKind.SECONDARY_INLAND_SEA};
        RoutingResult r = runSimple(w, d, y, y, owner, null, false, kinds, null);
        verifyAcyclicAndStrictRank(r, y, owner, null);

        int s1 = r.cellSinkId()[0];
        int s2 = r.cellSinkId()[2];
        assert s1 != s2 && s1 > 0 && s2 > 0;
        assert r.receiver()[0] == -1 && r.receiver()[1] == -1 && r.receiver()[2] == -1 && r.receiver()[3] == -1;
        assert r.sinks().get(s1).sinkKind() == SinkKind.ENDORHEIC_LAKE;
        assert r.sinks().get(s2).sinkKind() == SinkKind.SECONDARY_INLAND_SEA;
        System.out.println("PASSED");
    }

    private static void testMultiBodyDivideAndSplitBodyTwoComponents() {
        System.out.print("[E5.5-S2-04] MULTI_BODY_DIVIDE & split body (comp A draining, comp B terminal)... ");
        // Row 0: lake body 1 lobe A (cells 0,1 at 95) -> MULTI_BODY_DIVIDE (cell 2 at 95) -> lake body 1 lobe B (cells 3,4 at 95)
        // Row 1: UNOWNED valley (cell 5=80, cell 6=85, ...) -> ocean (cell 10..14 at 62)
        int w = 5, d = 3;
        float[] y = {
            95, 95, 95, 95, 95,
            80, 90, 96, 98, 98,
            62, 62, 62, 62, 62
        };
        int[] owner = {
            1, 1, -1, 1, 1,
            -1, -1, -1, -1, -1,
            0, 0, 0, 0, 0
        };
        boolean[] multi = new boolean[w * d];
        multi[2] = true; // splits bodyId=1 into two coarse components!

        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN, SinkKind.ENDORHEIC_LAKE};
        // Lobe A (minCellIdx=0 -> compId=1 after ocean compId=0) proves outlet 1 -> 5; Lobe B (minCellIdx=3 -> compId=2) has NO outlet
        HydrologyRouter.OutletLookup lookup = (cId, bodyId, cells) -> {
            if (bodyId == 1 && cells[0] == 0) {
                return new ProvenOutlet(0, 5, 0, -1); // pins cell 0 -> cell 5 (80 < 95)
            }
            return null;
        };

        RoutingResult r = runSimple(w, d, y, y, owner, multi, true, kinds, lookup);
        verifyAcyclicAndStrictRank(r, y, owner, multi);

        int compA = r.cellComponentId()[0];
        int compB = r.cellComponentId()[3];
        assert compA != compB && r.cellComponentId()[2] == -1;
        BodyComponentRecord recA = r.bodyComponents().get(compA);
        BodyComponentRecord recB = r.bodyComponents().get(compB);
        assert recA.bodyId() == 1 && recB.bodyId() == 1;
        assert !recA.isTerminal() && recA.ownSinkId() == -1 && recA.outletCellIdx() == 0 && recA.outletTargetCellIdx() == 5;
        assert recB.isTerminal() && recB.ownSinkId() > 0 && recB.outletTraceId() == -1;
        assert r.receiver()[0] == 5 && r.receiver()[1] == 0; // in-component step!
        assert r.receiver()[3] == -1 && r.receiver()[4] == -1; // lobe B terminal!
        assert r.cellSinkId()[0] == 0 && r.cellSinkId()[1] == 0; // lobe A drains to ocean
        assert r.cellSinkId()[3] == recB.ownSinkId() && r.cellSinkId()[4] == recB.ownSinkId();
        assert r.accumCells()[5] == 3; // cells 0, 1, 5
        System.out.println("PASSED");
    }

    private static void testNoOceanFallbackAndNamespaceUniqueness() {
        System.out.print("[E5.5-S2-05] M5 no-ocean fallback & collision-proof SinkRecord IDs... ");
        int w = 5, d = 5;
        float[] y = {
            95, 95, 95, 95, 95,
            95, 102, 95, 102, 95,
            95, 102, 90, 102, 95,
            95, 102, 102, 102, 95,
            95, 95, 95, 95, 95
        };
        boolean[] emptyOcean = new boolean[w * d];
        PriorityFloodResult pf = HydrologyRouter.computePriorityFlood8(w, d, y, emptyOcean, 62.0f);
        assert !pf.hasPrimaryOcean();

        // Add two inland lakes (bodyId=1, 2) and keep perimeter + dry pockets dry
        int[] owner = new int[w * d];
        Arrays.fill(owner, -1);
        owner[2 * w + 2] = 1; // lake 1 at cell (2,2)
        owner[1 * w + 2] = 2; // lake 2 at cell (2,1)
        float[] routeY = Arrays.copyOf(pf.filledY(), w * d);
        routeY[2 * w + 2] = 95.0f;
        routeY[1 * w + 2] = 95.0f;
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN, SinkKind.ALPINE_TARN, SinkKind.ENDORHEIC_LAKE};
        RoutingResult r = runSimple(w, d, y, routeY, owner, null, false, kinds, null);
        verifyAcyclicAndStrictRank(r, routeY, owner, null);

        assert !r.sinks().get(0).isPresent() && r.sinks().get(0).sinkKind() == SinkKind.PRIMARY_OCEAN;
        Set<Integer> seenIds = new HashSet<>();
        for (SinkRecord sr : r.sinks()) {
            assert seenIds.add(sr.sinkId()) : "Duplicate sinkId " + sr.sinkId();
        }
        for (int u = 0; u < w * d; u++) {
            int sId = r.cellSinkId()[u];
            assert sId > 0 : "No-ocean world must never assign cellSinkId=0 (at cell " + u + ")";
            assert r.sinks().get(sId).isPresent();
        }
        System.out.printf("PASSED (sinks=%d, oceanPresent=false)%n", r.sinks().size());
    }

    private static void testLargeConvergentRunoffConservationDoublePrecision() {
        System.out.print("[E5.5-S2-06] double[] runoff conservation (<= 1e-9) on 50,625-cell basin... ");
        int w = 225, d = 225; // 50,625 cells draining monotonically to (0,0)
        int n = w * d;
        float[] y = new float[n];
        int[] owner = new int[n];
        Arrays.fill(owner, -1);
        owner[0] = 0; // single ocean cell at (0,0)
        float[] moisture = new float[n];
        float[] slope = new float[n];
        for (int iz = 0; iz < d; iz++) {
            for (int ix = 0; ix < w; ix++) {
                int idx = iz * w + ix;
                y[idx] = (idx == 0) ? 62.0f : (63.0f + (ix + iz) * 0.25f);
                moisture[idx] = ((ix * 31 + iz * 17) % 100) / 50.0f - 1.0f;
                slope[idx] = 0.05f;
            }
        }
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN};
        RoutingResult r = HydrologyRouter.routeFromOwnership(
            w, d, 10, y, y, owner, null, true, moisture, slope, kinds, null, null
        );
        verifyAcyclicAndStrictRank(r, y, owner, null);
        assert r.accumCells()[0] == n : "Expected all " + n + " cells at (0,0), got " + r.accumCells()[0];

        double[] sumChildRunoff = new double[n];
        int[] sumChildCells = new int[n];
        for (int u = 0; u < n; u++) {
            int rx = r.receiver()[u];
            if (rx != -1) {
                sumChildRunoff[rx] += r.accumRunoff()[u];
                sumChildCells[rx] += r.accumCells()[u];
            }
        }
        double maxErr = 0.0;
        for (int u = 0; u < n; u++) {
            assert r.accumCells()[u] == 1 + sumChildCells[u];
            double local = Math.clamp((moisture[u] + 0.35) / 1.35, 0.05, 1.0);
            double err = Math.abs(r.accumRunoff()[u] - (local + sumChildRunoff[u]));
            if (err > maxErr) maxErr = err;
            assert err <= 1e-9 : "Runoff conservation error " + err + " at cell " + u;
        }
        System.out.printf("PASSED (maxErr=%.3e, rootRunoff=%.2f)%n", maxErr, r.accumRunoff()[0]);
    }

    private static void testSpecificCatchmentTwiAndMoistureInvariance() {
        System.out.print("[E5.5-S2-07] Specific-catchment TWI formula, SLOPE_EPS & moisture invariance... ");
        int w = 5, d = 1;
        float[] y = {62, 65, 68, 71, 74};
        int[] owner = {0, -1, -1, -1, -1};
        float[] dryMoist = {-1, -1, -1, -1, -1};
        float[] wetMoist = {1, 1, 1, 1, 1};
        float[] slope = {0.0f, 0.0f, 0.02f, 0.09f, 0.50f}; // includes zero-slope!
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN};

        RoutingResult rd = HydrologyRouter.routeFromOwnership(w, d, 10, y, y, owner, null, true, dryMoist, slope, kinds, null, null);
        RoutingResult rw = HydrologyRouter.routeFromOwnership(w, d, 10, y, y, owner, null, true, wetMoist, slope, kinds, null, null);

        for (int i = 0; i < w; i++) {
            assert Float.floatToRawIntBits(rd.twiRaw()[i]) == Float.floatToRawIntBits(rw.twiRaw()[i])
                : "Geometric TWI must be invariant to climate moisture at cell " + i;
            assert rw.accumRunoff()[i] > rd.accumRunoff()[i] : "Runoff proxy must reflect moisture weights";
        }
        // Cell 3: accumCells=2, slope=0.09 -> ln(20/0.09)
        double exp3 = Math.log(20.0 / 0.09);
        assert Math.abs(rd.twiRaw()[3] - exp3) < 1e-5;
        // Cell 4: accumCells=1, slope=0.50 -> ln(10/0.50)
        assert Math.abs(rd.twiRaw()[4] - Math.log(10.0 / 0.50)) < 1e-5;
        // Cell 1: zero slope clamped to SLOPE_EPS=0.02, accumCells=4 -> ln(40/0.02)
        assert Math.abs(rd.twiRaw()[1] - Math.log(40.0 / 0.02)) < 1e-5;
        // Steep single hillslope reference: accumCells=1, slope=0.09 -> ~4.71
        assert Math.abs(Math.log(10.0 / 0.09) - 4.7105) < 1e-3;
        // Single flat plateau reference: accumCells=1, slope=0.02 -> ~6.21
        assert Math.abs(Math.log(10.0 / 0.02) - 6.2146) < 1e-3;
        System.out.println("PASSED");
    }

    private static void testSignedHandAndTerminalDryInfinity() {
        System.out.print("[E5.5-S2-08] O(N) reverse-tree HAND (signed negative & TERMINAL_DRY=+Inf)... ");
        int w = 4, d = 1;
        // Cell 0 ocean (62), cell 1 lip (70, routeFilled=70), cell 2 lower pocket (66, routeFilled=70)
        // Cell 3 isolated dry depression? Separate row 1: dry minimum at 90.
        float[] baseY = {
            62, 70, 66, 90,
            120, 120, 120, 80
        };
        float[] routeY = {
            62, 70, 70, 90,
            120, 120, 120, 80
        };
        int[] owner = {0, -1, -1, -1, -1, -1, -1, -1};
        SinkKind[] kinds = {SinkKind.PRIMARY_OCEAN};
        RoutingResult r = runSimple(4, 2, baseY, routeY, owner, null, true, kinds, null);
        // Cell 2 drains to cell 0 (baseY=62 -> 66-62 = 4); test cell with baseY < drainY:
        // Make cell 1 ocean at Y=70 so cell 2 (baseY=66, routeY=70) has handRaw = 66 - 70 = -4!
        int[] owner2 = {0, 0, -1, -1};
        float[] base2 = {62, 70, 66, 68};
        float[] route2 = {62, 70, 70, 70};
        RoutingResult r2 = runSimple(4, 1, base2, route2, owner2, null, true, kinds, null);
        assert r2.handRaw()[2] == -4.0f : "Expected negative handRaw=-4.0, got " + r2.handRaw()[2];
        assert r2.negativeHandCount() >= 1;

        // Pure dry world (no ocean, no lakes) -> TERMINAL_DRY gives +Inf
        int[] ownerDry = {-1, -1};
        float[] dryY = {80, 90};
        RoutingResult rDry = runSimple(2, 1, dryY, dryY, ownerDry, null, false, new SinkKind[]{SinkKind.PRIMARY_OCEAN}, null);
        assert rDry.drainKind()[0] == (byte) DrainKind.TERMINAL_DRY.ordinal();
        assert Float.isInfinite(rDry.handRaw()[0]) && rDry.handRaw()[0] > 0;
        assert r.receiver().length == 8;
        System.out.println("PASSED");
    }

    private static RoutingResult runSimple(
        int w, int d, float[] baseY, float[] routeY, int[] owner, boolean[] multi,
        boolean hasOcean, SinkKind[] kinds, HydrologyRouter.OutletLookup lookup
    ) {
        int n = w * d;
        float[] m = new float[n];
        float[] s = new float[n];
        Arrays.fill(s, 0.05f);
        return HydrologyRouter.routeFromOwnership(w, d, 10, baseY, routeY, owner, multi, hasOcean, m, s, kinds, null, lookup);
    }

    private static void verifyAcyclicAndStrictRank(RoutingResult r, float[] routeY, int[] owner, boolean[] multi) {
        int n = routeY.length;
        for (int u = 0; u < n; u++) {
            int rx = r.receiver()[u];
            if (rx == -1) continue;
            assert rx >= 0 && rx < n : "Out-of-range receiver " + rx + " at " + u;
            assert HydrologyRouter.compareRank(rx, u, routeY, r.bodyPriority(), r.flatDistLow(), r.flatDistHigh()) < 0
                : "Rank did not strictly decrease from " + u + " to " + rx;
        }
        assert owner.length == n && (multi == null || multi.length == n);
    }
}
