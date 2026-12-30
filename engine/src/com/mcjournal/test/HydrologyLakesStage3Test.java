package com.mcjournal.test;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.HydrologyRouter;
import com.mcjournal.world.terrain.WorldHydrologyField;
import com.mcjournal.world.terrain.WorldHydrologyField.BasinCandidate;
import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.CoarseCellOwnership;
import com.mcjournal.world.terrain.WorldHydrologyField.LeakDiagnostic;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkKind;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.SpillwayTraceRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBlockBucket;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyRecord;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * E5.5 Stage 3 Test Suite: Pass 2 atomic nested-safe lake registration, 8-neighbor cardinal &amp;
 * diagonal containment, full Voronoi-tile ownership projection (incl. {@code PRIMARY_OCEAN} and
 * {@code MULTI_BODY_DIVIDE}), {@code proveBlockLevelOutlet(F)} emitting {@link SpillwayTraceRecord},
 * twin-valid-spillway winner selection, {@link WaterBlockBucket} exactness, and real V7 world build.
 */
public class HydrologyLakesStage3Test {

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.5 STAGE 3: LAKES, OUTLETS & BUCKET TESTS    ");
        System.out.println("=========================================================");

        testCardinalLeakSafeYRetryAndTieLogging();
        testDiagonalCornerLeakVsDualCardinalBridge();
        testNestedCollisionAtomicRejectionNoPartialFill();
        testPrimaryOceanUnclaimedProjectionAndMultiBodyDivide();
        testProvenOutletPinsReceiverAndSealedRimStaysTerminal();
        testTwinValidSpillwaysSelectSingleWinner();
        testSeaLevelOceanAdjacentSealedVsSill();
        testWaterBlockBucketExactness();
        testRealWorldV7Stage3DeterminismAndInvariants();

        System.out.println(">>> ALL STAGE 3 LAKES, OUTLETS & BUCKET TESTS PASSED! <<<\n");
    }

    private static void testCardinalLeakSafeYRetryAndTieLogging() {
        System.out.print("[E5.5-S3-01] Cardinal leak safeY retry & equal-height tie logging... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 100);
        // Bowl inside [16..24, 16..24] at Y=90; rim around it at 100 except two equal leak channels at Y=93 reaching world edges
        carveRect(h, 16, 16, 24, 24, 90);
        carveRect(h, 0, 20, 15, 20, 93);
        carveRect(h, 20, 0, 20, 15, 93); // smaller z=0 -> (20,0) should win tie log!

        WorldHydrologyField.BlockHeightSampler sampler = (x, z) -> h[z][x];
        BasinCandidate cand = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1,
            95.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 20, 20, 16, 2
        );
        float[] baseY = flatArr(gw * gd, 95.0f);
        float[] filledY = flatArr(gw * gd, 95.0f);
        WorldHydrologyField f = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(cand), sampler
        );

        assert f.getWaterBodies().size() == 2 : "Expected safeY=93 retry to accept lake, got " + f.getWaterBodies().size();
        WaterBodyRecord lake = f.getWaterBodies().get(1);
        assert lake.waterSurfaceY() == 93 : "Expected safeY=93, got " + lake.waterSurfaceY();
        assert !f.getLeakDiagnostics().isEmpty();
        LeakDiagnostic ld = f.getLeakDiagnostics().get(0);
        assert ld.rimBaseYInt() == 93 && ld.cardinal() && ld.wz() == 0 && ld.wx() == 20
            : "Expected deterministic tie log (20,0) Y=93, got " + ld;
        System.out.println("PASSED");
    }

    private static void testDiagonalCornerLeakVsDualCardinalBridge() {
        System.out.print("[E5.5-S3-02] Diagonal corner leak vs sealed dual cardinal bridges... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        // Case A: unsealed diagonal corner (15,15)=85 with one cardinal bridge (16,15)=85 < 95 -> MUST fail at 95!
        int[][] hUnsealed = new int[wd][ww];
        fill(hUnsealed, 100);
        carveRect(hUnsealed, 16, 16, 24, 24, 90);
        hUnsealed[15][15] = 85;
        hUnsealed[15][16] = 94; // bridge 1 < 95 -> unsealed! (Wait: cardinal check also catches 94; set to 95? For pure diagonal test, set h[15][15]=94 while bridges=95!)
        // Reset cleanly: pure diagonal threat at (15,15)=94, both bridges at 95, AND carve (14,14)=90 so it's sealed only by bridges
        fill(hUnsealed, 100);
        carveRect(hUnsealed, 16, 16, 24, 24, 90);
        hUnsealed[15][15] = 94;
        hUnsealed[15][16] = 95;
        hUnsealed[16][15] = 95;
        // Wait: both bridges >= 95 -> SHOULD pass!
        WorldHydrologyField passF = buildSingleLake(ww, wd, step, gw, gd, hUnsealed, 95.0f);
        assert passF.getWaterBodies().size() == 2 : "Dual cardinal bridges >= 95 must seal diagonal corner!";

        // Now place a higher claimed body (body 1 at Y=96) right at diagonal (15,15) with bridges >= 95:
        // Strict §9.2 says diagonal bridge MUST be >= candidateY AND unclaimed; claimed diagonal behind solid bridges is sealed!
        int[][] hDiagClaim = new int[wd][ww];
        fill(hDiagClaim, 100);
        carveRect(hDiagClaim, 10, 10, 15, 15, 90); // upper lake touches (15,15)
        carveRect(hDiagClaim, 16, 16, 22, 22, 90); // lower lake touches (16,16)
        // Bridges (16,15)=100 and (15,16)=100 are unclaimed solid -> both accepted separately!
        BasinCandidate cHigh = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ALPINE_TARN, -1, 96.0f, 4, 1 * gw + 1, 0, 0, 2, 2, 12, 12, 16, 2
        );
        BasinCandidate cLow = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 95.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 18, 18, 16, 2
        );
        WorldHydrologyField both = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, flatArr(gw * gd, 95), flatArr(gw * gd, 95), false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(cHigh, cLow), (x, z) -> hDiagClaim[z][x]
        );
        assert both.getWaterBodies().size() == 3 : "Dual unclaimed solid bridges must keep diagonal lakes separate";
        System.out.println("PASSED");
    }

    private static void testNestedCollisionAtomicRejectionNoPartialFill() {
        System.out.print("[E5.5-S3-03] Nested lake collision rejects atomically (no partial fill)... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 105);
        // PRIMARY_OCEAN occupies [12..16, 12..16] at Y=58 (stopped by Y=62 sill at (17,16)!)
        carveRect(h, 12, 12, 16, 16, 58);
        boolean[] oceanFlag = new boolean[gw * gd];
        oceanFlag[1 * gw + 1] = true;
        // Lower candidate sits in [18..25, 16..25] at Y=58 connected via (17,16)=62 so it is unclaimed by ocean (<62)
        // yet collides directly with PRIMARY_OCEAN (claimed=0) when flooding at candidateY=95!
        carveRect(h, 18, 16, 25, 25, 58);
        h[16][17] = 62;
        BasinCandidate cLow = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 95.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 24, 24, 16, 2
        );
        WorldHydrologyField f = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, flatArr(gw * gd, 95), flatArr(gw * gd, 95), true, oceanFlag,
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(cLow), (x, z) -> h[z][x]
        );
        // PRIMARY_OCEAN stays untouched (bodyId=0); colliding candidate rejected atomically (no partial fragment)!
        assert f.getWaterBodies().size() == 1 : "Colliding candidate must be rejected atomically, got " + f.getWaterBodies().size();
        assert f.getClaimedBodyIdAtBlock(14, 14) == 0;
        assert f.getClaimedBodyIdAtBlock(24, 24) == -1 : "Rejected candidate deepest seed must remain unclaimed";
        System.out.println("PASSED");
    }

    private static void testPrimaryOceanUnclaimedProjectionAndMultiBodyDivide() {
        System.out.print("[E5.5-S3-04] M3 PRIMARY_OCEAN unclaimed fringe & MULTI_BODY_DIVIDE... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 100);
        // Real ocean blocks only in row 0..4 (tile row 0 -> cell (0,0) FULLY/PARTIALLY owned)
        carveRect(h, 0, 0, 9, 4, 58);
        // Cell (4,0) is flagged PRIMARY_OCEAN by geography, yet its entire tile is Y=100 -> must project to UNOWNED!
        boolean[] oceanFlag = new boolean[gw * gd];
        oceanFlag[0] = true; // has ocean blocks
        oceanFlag[4] = true; // zero ocean blocks -> geoOceanCellsUnclaimed == 1

        // Two lakes touching the same Voronoi tile (2,2) = [15..24, 15..24] separated by solid wall row z=20 (Y=100)
        carveRect(h, 16, 15, 22, 19, 90);
        carveRect(h, 16, 21, 22, 25, 90);
        BasinCandidate c1 = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 95.0f, 4, 1 * gw + 2, 1, 1, 3, 2, 19, 17, 16, 2
        );
        BasinCandidate c2 = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 94.0f, 4, 2 * gw + 2, 1, 2, 3, 3, 19, 23, 16, 2
        );
        WorldHydrologyField f = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, flatArr(gw * gd, 95), flatArr(gw * gd, 95), true, oceanFlag,
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c1, c2), (x, z) -> h[z][x]
        );
        assert f.getGeoOceanCellsUnclaimed() == 1 : "Expected 1 unclaimed geo ocean cell, got " + f.getGeoOceanCellsUnclaimed();
        assert f.getCoarseOwnershipAtCell(4) == CoarseCellOwnership.UNOWNED && f.getAcceptedBodyIdAtCell(4) == -1;
        int tile22 = 2 * gw + 2;
        assert f.isMultiBodyTile(tile22) : "Tile (2,2) must be flagged MULTI_BODY_DIVIDE";
        assert f.getCoarseOwnershipAtCell(tile22) == CoarseCellOwnership.PARTIALLY_OWNED;
        assert f.getAcceptedBodyIdAtCell(tile22) == -1 : "MULTI_BODY_DIVIDE must never steal dominant bodyId";
        assert f.getMultiBodyTiles().size() == 1 && f.getMultiBodyTiles().get(0).bodyIds().size() == 2;
        assert f.getMultiBodyOutletSkipped() > 0;
        System.out.println("PASSED");
    }

    private static void testProvenOutletPinsReceiverAndSealedRimStaysTerminal() {
        System.out.print("[E5.5-S3-05] Proven sill outlet pins receiver vs sealed rim stays terminal... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 100);
        // Lake in [16..23, 16..23] at Y=90 (rawSpillY=95 -> tile (2,2))
        carveRect(h, 16, 16, 23, 23, 90);
        // West side: sheer sealed cliff! Rim at x=15 is 98 (>= 96), then valley x=0..14 drops sharply to 70!
        carveRect(h, 0, 15, 14, 24, 70);
        // East side: real sill crest at (24,20)=95 leading to (25,20)=93 inside UNOWNED cell (3,2)
        h[20][24] = 95;
        h[20][25] = 93;
        carveRect(h, 26, 18, 34, 22, 93);

        float[] baseY = flatArr(gw * gd, 100);
        float[] filledY = flatArr(gw * gd, 100);
        filledY[2 * gw + 2] = 95.0f;
        filledY[2 * gw + 1] = 70.0f; // west valley is MUCH steeper than east sill!
        filledY[2 * gw + 3] = 93.0f; // east sill valley is only 93!
        BasinCandidate c = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 95.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 20, 20, 16, 2
        );
        WorldHydrologyField f = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
        int cellLake = 2 * gw + 2;
        int compId = f.getCellComponentId(cellLake);
        BodyComponentRecord comp = f.getBodyComponents().get(compId);
        assert !comp.isTerminal() && comp.outletTraceId() == 0;
        assert comp.outletTargetCellIdx() == 2 * gw + 3
            : "Expected pinned receiver east (3,2), NOT steeper west sealed cliff (1,2)! Got " + comp.outletTargetCellIdx();
        assert f.getReceiverAtCell(cellLake) == 2 * gw + 3;
        SpillwayTraceRecord trace = f.getSpillwayTraces().get(0);
        assert !trace.targetsPrimaryOcean() && trace.sillWaterSurfaceY() == 95 && !trace.isCarved();

        // Negative case: raise east sill (24,20) from 95 -> 96 (sealed rim above BOTH valleys!)
        h[20][24] = 96;
        WorldHydrologyField fSealed = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
        BodyComponentRecord sealedComp = fSealed.getBodyComponents().get(fSealed.getCellComponentId(cellLake));
        assert sealedComp.isTerminal() && sealedComp.ownSinkId() > 0 && sealedComp.outletTraceId() == -1;
        assert fSealed.getSpillwayTraces().isEmpty();
        assert fSealed.getReceiverAtCell(cellLake) == -1;
        System.out.println("PASSED");
    }

    private static void testTwinValidSpillwaysSelectSingleWinner() {
        System.out.print("[E5.5-S3-06] M6 twin valid spillways select deterministic single winner... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 100);
        carveRect(h, 16, 16, 23, 23, 90);
        // East spillway: short dist=2 ((24,20)=95 -> (25,20)=93)
        h[20][24] = 95;
        h[20][25] = 93;
        // West spillway: longer dist=3 ((15,20)=95 -> (14,20)=95 -> (13,20)=93)
        h[20][15] = 95;
        h[20][14] = 95;
        h[20][13] = 93;

        float[] baseY = flatArr(gw * gd, 100);
        float[] filledY = flatArr(gw * gd, 100);
        filledY[2 * gw + 2] = 95;
        filledY[2 * gw + 3] = 93;
        filledY[2 * gw + 1] = 90; // lower routeY on west, yet east wins because dist=2 < dist=3!
        BasinCandidate c = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 95.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 20, 20, 16, 2
        );
        WorldHydrologyField f = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
        assert f.getSpillwayTraces().size() == 1 : "Exactly one winning spillway must be registered";
        assert f.getSpillwayTraces().get(0).targetCellIdx() == 2 * gw + 3
            : "Shorter east spillway (dist=2) must beat longer west spillway (dist=3)";
        System.out.println("PASSED");
    }

    private static void testSeaLevelOceanAdjacentSealedVsSill() {
        System.out.print("[E5.5-S3-07] W==62 PRIMARY_OCEAN-adjacent lake (sealed vs sill)... ");
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        int[][] h = new int[wd][ww];
        fill(h, 70);
        carveRect(h, 0, 0, 14, 14, 58); // PRIMARY_OCEAN
        carveRect(h, 16, 16, 22, 22, 58); // Inland lake at W=62 behind rim x=15, z=15
        h[15][15] = 70;
        boolean[] oceanFlag = new boolean[gw * gd];
        oceanFlag[0] = true;
        oceanFlag[1] = true;
        oceanFlag[gw] = true;
        oceanFlag[gw + 1] = true;

        float[] baseY = flatArr(gw * gd, 70);
        float[] filledY = flatArr(gw * gd, 70);
        filledY[2 * gw + 2] = 62;
        BasinCandidate c = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, 62.0f, 4, 2 * gw + 2, 1, 1, 3, 3, 19, 19, 16, 2
        );

        // Sealed rim (70 > 62) -> terminal, ownSinkId != 0
        WorldHydrologyField fSealed = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, oceanFlag,
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
        int cellLake = 2 * gw + 2;
        assert fSealed.getBodyComponents().get(fSealed.getCellComponentId(cellLake)).isTerminal();
        assert fSealed.getCellSinkId(cellLake) > 0;

        // Open continuous baseYInt == 62 sill (16,15)=62 -> (15,15)=62? Make (16,15)=62 -> (15,15)=62? Actually (16,16) touches (15,16)=62 -> (14,16)? Better straight cardinal (15,14)=62!
        h[16][15] = 62; // adjacent to lake (16,16)
        h[15][15] = 62; // adjacent to ocean (14,14)? make (14,15) ocean: carve (14,15)=58
        h[15][14] = 58;
        WorldHydrologyField fSill = WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, baseY, filledY, true, oceanFlag,
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
        BodyComponentRecord sillComp = fSill.getBodyComponents().get(fSill.getCellComponentId(cellLake));
        assert !sillComp.isTerminal() && fSill.getSpillwayTraces().get(0).targetsPrimaryOcean();
        assert fSill.getCellSinkId(cellLake) == 0 : "Sill to PRIMARY_OCEAN must propagate sinkId=0";
        System.out.println("PASSED");
    }

    private static void testWaterBlockBucketExactness() {
        System.out.print("[E5.5-S3-08] WaterBlockBucket modes (uniform, bitset, palette)... ");
        WaterBlockBucket u = WaterBlockBucket.uniform(5);
        assert u.get(0, 0) == 5 && u.get(31, 31) == 5 && u.estimatedArrayBytes() == 0;

        byte[] bits = new byte[128];
        int bitIdx = (10 << 5) | 7;
        bits[bitIdx >>> 3] |= (byte) (1 << (bitIdx & 7));
        WaterBlockBucket sb = WaterBlockBucket.singleBodyMask(3, bits);
        assert sb.get(7, 10) == 3 && sb.get(8, 10) == -1 && sb.estimatedArrayBytes() == 128;

        int[] pal = {-1, 2, 9};
        byte[] idx = new byte[1024];
        idx[(3 << 5) | 4] = 1;
        idx[(20 << 5) | 15] = 2;
        WaterBlockBucket pb = WaterBlockBucket.fromPalette(pal, idx, null);
        assert pb.get(4, 3) == 2 && pb.get(15, 20) == 9 && pb.get(0, 0) == -1;
        System.out.println("PASSED");
    }

    private static void testRealWorldV7Stage3DeterminismAndInvariants() {
        System.out.print("[E5.5-S3-09] Real V7 world (seed 20261223) Stage 3 build & invariants... ");
        long seed = 20261223L;
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
        TerrainGenerator g7 = new TerrainGenerator(seed, b7);
        WorldHydrologyField.BlockHeightSampler sampler = (wx, wz) -> {
            var cl = g7.getClimateSampler().sample(wx, wz);
            var params = g7.getBiomeSampler().sampleBlendedParams(cl);
            double raw = g7.getRegionalTerrainV3().computeRawHeight(wx, wz, params, cl);
            return (int) Math.clamp(Math.round(g7.getModifierPipeline().applyHeightModifiers(wx, wz, raw)), 40, 245);
        };

        long t0 = System.nanoTime();
        WorldHydrologyField h1 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler);
        double ms1 = (System.nanoTime() - t0) / 1_000_000.0;
        WorldHydrologyField h2 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler);

        assert h1.computeSha256().equals(h2.computeSha256()) : "Stage 3 SHA-256 mismatch across repeated builds!";

        // Disjoint SinkRecord IDs & valid cellSinkId references
        Set<Integer> seenSinks = new HashSet<>();
        for (SinkRecord sr : h1.getSinks()) {
            assert seenSinks.add(sr.sinkId());
        }
        int n = h1.getCellCount();
        for (int u = 0; u < n; u++) {
            int sId = h1.getCellSinkId(u);
            assert sId >= 0 && sId < h1.getSinks().size() && h1.getSinks().get(sId).isPresent();
        }
        long tarns = h1.getWaterBodies().stream().filter(wb -> wb.kind() == WaterBodyKind.INLAND_LAKE && wb.waterSurfaceY() > 62).count();
        long seas = h1.getWaterBodies().stream().filter(wb -> wb.kind() == WaterBodyKind.INLAND_SEA).count();
        double retainedMiB = h1.estimatedRetainedArrayBytes() / (1024.0 * 1024.0);
        System.out.printf("PASSED (%.1f ms, bodies=%d [seas=%d, elevLakes=%d], comps=%d, sinks=%d, traces=%d, multiTiles=%d, unclaimedOcean=%d, arrays=%.2f MiB, sha=%s..)%n",
            ms1, h1.getWaterBodies().size(), seas, tarns, h1.getBodyComponents().size(),
            h1.getSinks().size(), h1.getSpillwayTraces().size(), h1.getMultiBodyTiles().size(),
            h1.getGeoOceanCellsUnclaimed(), retainedMiB, h1.computeSha256().substring(0, 10));
    }

    private static WorldHydrologyField buildSingleLake(int ww, int wd, int step, int gw, int gd, int[][] h, float rawSpill) {
        BasinCandidate c = new BasinCandidate(
            WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE, -1, rawSpill, 4, 2 * gw + 2, 1, 1, 3, 3, 20, 20, 16, 2
        );
        return WorldHydrologyField.buildFromInputs(
            ww, wd, step, gw, gd, flatArr(gw * gd, rawSpill), flatArr(gw * gd, rawSpill), false, new boolean[gw * gd],
            new float[gw * gd], flatArr(gw * gd, 0.05f), List.of(c), (x, z) -> h[z][x]
        );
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
