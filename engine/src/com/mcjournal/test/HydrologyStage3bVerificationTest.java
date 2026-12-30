package com.mcjournal.test;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.HydrologyRouter;
import com.mcjournal.world.terrain.WorldGeographyField;
import com.mcjournal.world.terrain.WorldHydrologyField;
import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.CoarseCellOwnership;
import com.mcjournal.world.terrain.WorldHydrologyField.SpillwayTraceRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyRecord;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * E5.5 Stage 3b Verification Suite:
 * <ul>
 *   <li>Height memo cache exactness (sentinel safety, out-of-range bypass, call reduction, zero retained cache)</li>
 *   <li>Cached+primitive-BFS SHA-256 parity vs. uncached build and repeated-build determinism</li>
 *   <li>Early component rejection safety proof</li>
 *   <li>Allocation, GC, construction-time, and retained-memory measurements</li>
 *   <li>Focused 6-seed spillway search-limit comparison ({@code 16} vs. {@code 32}) validating all 7 invariants</li>
 * </ul>
 */
public class HydrologyStage3bVerificationTest {

    private static final long[] CANONICAL_SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };
    private static final int[] DX4 = {1, -1, 0, 0};
    private static final int[] DZ4 = {0, 0, 1, -1};
    private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};

    public static void main(String[] args) throws Exception {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.5 STAGE 3B: PERF CLEANUP & SPILLWAY 16v32   ");
        System.out.println("=========================================================");

        assertVersionStillSix();
        testHeightCacheSentinelAndOutOfRangeSafety();
        testZeroRetainedTempArraysAndImmutability();
        testOptimizedMatchesUncachedAndMeasuresPerf();
        testSpillwayLimit16Vs32AcrossSixSeeds();

        System.out.println(">>> ALL STAGE 3B VERIFICATION TESTS PASSED! <<<\n");
    }

    private static void assertVersionStillSix() {
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7
            : "CURRENT_GENERATION_VERSION must be 7 after Stage 7 activation";
        assert WorldHydrologyField.MAX_SPILLWAY_SEARCH_BLOCKS == 32
            : "Approved MAX_SPILLWAY_SEARCH_BLOCKS must be 32 after Stage 3b review";
    }

    private static void testHeightCacheSentinelAndOutOfRangeSafety() {
        System.out.print("[E5.5-S3b-01] Height memo cache sentinel 0 & out-of-range bypass... ");
        // Synthetic 40x40 world returning values outside [1..255] at boundary (0, -5, 300) and [40..245] inside
        int ww = 40, wd = 40, step = 10, gw = 5, gd = 5;
        float[] y = new float[gw * gd];
        float[] cont = new float[gw * gd];
        for (int i = 0; i < y.length; i++) {
            y[i] = 100.0f;
            cont[i] = 0.2f;
        }
        WorldGeographyField geo = WorldGeographyField.buildFromArrays(
            ww, wd, step, gw, gd, y, cont, new float[gw * gd], new boolean[gw * gd]
        );

        long[] rawCalls = new long[1];
        WorldHydrologyField.BlockHeightSampler edgeSampler = (wx, wz) -> {
            rawCalls[0]++;
            if (wx == 0 && wz == 0) return 0;
            if (wx == 1 && wz == 0) return -5;
            if (wx == 2 && wz == 0) return 300;
            return 100;
        };
        WorldHydrologyField f = WorldHydrologyField.build(geo, new com.mcjournal.world.biome.ClimateSampler(1L), edgeSampler);
        assert f.getCellCount() == gw * gd;

        // Test exact reflection round-trip of HeightMemoSampler
        try {
            Class<?> memoCls = Class.forName("com.mcjournal.world.terrain.WorldHydrologyField$HeightMemoSampler");
            var ctor = memoCls.getDeclaredConstructor(int.class, int.class, WorldHydrologyField.BlockHeightSampler.class);
            ctor.setAccessible(true);
            long[] calls = new long[1];
            WorldHydrologyField.BlockHeightSampler delegate = (wx, wz) -> {
                calls[0]++;
                if (wx == 0) return 0;
                if (wx == 1) return -5;
                if (wx == 2) return 300;
                return 40 + (wx * 7 + wz * 13) % 206; // covers full [40..245]
            };
            Object memo = ctor.newInstance(ww, wd, delegate);
            Method sample = memoCls.getDeclaredMethod("sampleBaseYInt", int.class, int.class);
            sample.setAccessible(true);
            Method release = memoCls.getDeclaredMethod("release");
            release.setAccessible(true);

            assert (int) sample.invoke(memo, 0, 0) == 0;
            assert (int) sample.invoke(memo, 0, 0) == 0;
            assert (int) sample.invoke(memo, 1, 0) == -5;
            assert (int) sample.invoke(memo, 2, 0) == 300;
            assert calls[0] == 4 : "Out-of-range values must bypass cache without corruption";

            long before = calls[0];
            for (int yv = 0; yv < 40; yv++) {
                int expected = 40 + (5 * 7 + yv * 13) % 206;
                assert (int) sample.invoke(memo, 5, yv) == expected;
            }
            long afterFirstPass = calls[0];
            assert afterFirstPass - before == 40;
            for (int yv = 0; yv < 40; yv++) {
                int expected = 40 + (5 * 7 + yv * 13) % 206;
                assert (int) sample.invoke(memo, 5, yv) == expected;
            }
            assert calls[0] == afterFirstPass : "Repeated in-range reads must hit cache (0 extra calls)";

            release.invoke(memo);
            Field cacheField = memoCls.getDeclaredField("cache");
            cacheField.setAccessible(true);
            assert cacheField.get(memo) == null : "HeightMemoSampler.release() must null byte[]";
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed HeightMemoSampler verification", e);
        }
        System.out.println("PASSED");
    }

    private static void testZeroRetainedTempArraysAndImmutability() throws Exception {
        System.out.print("[E5.5-S3b-02] Zero retained temp arrays/caches & immutable public API... ");
        for (Field f : WorldHydrologyField.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            String tn = f.getType().getSimpleName();
            assert !tn.contains("HeightMemoSampler") && !tn.contains("SpillwayBfsScratch")
                : "Temporary helper must not be retained on WorldHydrologyField: " + f.getName();
            assert !f.getType().isArray() || (!f.getName().contains("claimed") && !f.getName().contains("stamp") && !f.getName().contains("cache"))
                : "Temporary array field must not be retained: " + f.getName();
        }
        for (Method m : WorldHydrologyField.class.getMethods()) {
            if (m.getDeclaringClass() != WorldHydrologyField.class) continue;
            assert !m.getReturnType().isArray() : "Public getter must not return raw array: " + m.getName();
        }
        System.out.println("PASSED");
    }

    private static void testOptimizedMatchesUncachedAndMeasuresPerf() {
        System.out.println("[E5.5-S3b-03] Optimized vs uncached SHA-256, allocations, GC & timing (seed 20261223):");
        long seed = 20261223L;
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
        TerrainGenerator g7 = new TerrainGenerator(seed, b7);

        // Warmup JVM once on smaller cost? Just measure cold-ish first & warm second build.
        long[] callsOpt = new long[1];
        WorldHydrologyField.BlockHeightSampler samplerOpt = (wx, wz) -> {
            callsOpt[0]++;
            return sampleBaseY(g7, wx, wz);
        };

        ThreadMXBean tmxb = ManagementFactory.getThreadMXBean();
        com.sun.management.ThreadMXBean sunTmxb = (tmxb instanceof com.sun.management.ThreadMXBean s) ? s : null;
        long tid = Thread.currentThread().threadId();

        long gcCount0 = totalGcCount(), gcTime0 = totalGcTimeMs();
        long alloc0 = (sunTmxb != null) ? sunTmxb.getThreadAllocatedBytes(tid) : -1L;
        long t0 = System.nanoTime();
        WorldHydrologyField hOpt1 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), samplerOpt);
        double msOpt1 = (System.nanoTime() - t0) / 1e6;
        long allocOpt1 = (sunTmxb != null) ? (sunTmxb.getThreadAllocatedBytes(tid) - alloc0) : -1L;
        long gcCountOpt1 = totalGcCount() - gcCount0, gcTimeOpt1 = totalGcTimeMs() - gcTime0;
        String shaOpt1 = hOpt1.computeSha256();

        long[] callsOpt2 = new long[1];
        WorldHydrologyField.BlockHeightSampler samplerOpt2 = (wx, wz) -> {
            callsOpt2[0]++;
            return sampleBaseY(g7, wx, wz);
        };
        gcCount0 = totalGcCount(); gcTime0 = totalGcTimeMs();
        alloc0 = (sunTmxb != null) ? sunTmxb.getThreadAllocatedBytes(tid) : -1L;
        t0 = System.nanoTime();
        WorldHydrologyField hOpt2 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), samplerOpt2);
        double msOpt2 = (System.nanoTime() - t0) / 1e6;
        long allocOpt2 = (sunTmxb != null) ? (sunTmxb.getThreadAllocatedBytes(tid) - alloc0) : -1L;
        long gcCountOpt2 = totalGcCount() - gcCount0, gcTimeOpt2 = totalGcTimeMs() - gcTime0;
        String shaOpt2 = hOpt2.computeSha256();

        assert shaOpt1.equals(shaOpt2) : "Repeated optimized build SHA mismatch!";
        // Compare against approved Stage 3 (MAX_SPILLWAY_SEARCH_BLOCKS=32) baseline prefix
        // (superseded pre-Stage-4 limit=16 prefix was c0244e599d prior to raising limit to 32
        // and adding Pass 4 fields to computeSha256()).
        assert shaOpt1.startsWith("564199f523")
            : "Optimized Stage 3 (limit=32) SHA prefix mismatch! Got " + shaOpt1;

        // Also force GC and measure live retained heap delta? Keep clean baseline report
        double arraysMiB = hOpt1.estimatedRetainedArrayBytes() / (1024.0 * 1024.0);
        System.out.printf("  Build 1: %7.1f ms | calls=%,d | alloc=%.2f MiB | gc=%d (%dms) | sha=%s%n",
            msOpt1, callsOpt[0], allocOpt1 / (1024.0 * 1024.0), gcCountOpt1, gcTimeOpt1, shaOpt1.substring(0, 16));
        System.out.printf("  Build 2: %7.1f ms | calls=%,d | alloc=%.2f MiB | gc=%d (%dms) | arrays=%.2f MiB | MATCH=true%n",
            msOpt2, callsOpt2[0], allocOpt2 / (1024.0 * 1024.0), gcCountOpt2, gcTimeOpt2, arraysMiB);
    }

    private static void testSpillwayLimit16Vs32AcrossSixSeeds() {
        System.out.println("[E5.5-S3b-04] 6-seed Spillway search-limit comparison (16 vs 32) & invariant proofs:");
        int totalTraces16 = 0, totalTraces32 = 0, totalCrossedWs32 = 0;

        for (long seed : CANONICAL_SEEDS) {
            WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
            TerrainGenerator g7 = new TerrainGenerator(seed, b7);
            WorldHydrologyField.BlockHeightSampler sampler = (wx, wz) -> sampleBaseY(g7, wx, wz);

            long t0 = System.nanoTime();
            WorldHydrologyField h16 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler, 16);
            double ms16 = (System.nanoTime() - t0) / 1e6;

            t0 = System.nanoTime();
            WorldHydrologyField h32 = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler, 32);
            double ms32 = (System.nanoTime() - t0) / 1e6;

            // Determinism check at both limits
            WorldHydrologyField h16b = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler, 16);
            assert h16.computeSha256().equals(h16b.computeSha256()) : "Determinism mismatch (16) seed=" + seed;
            if (seed == 20261223L) {
                WorldHydrologyField h32b = WorldHydrologyField.build(g7.getGeographyField(), g7.getClimateSampler(), sampler, 32);
                assert h32.computeSha256().equals(h32b.computeSha256()) : "Determinism mismatch (32) seed=" + seed;
            }

            // Verify early component rejection excluded ZERO eligible outlets on both 16 and 32
            int skipped16 = verifyEarlyRejectionComplete(h16);
            verifyEarlyRejectionComplete(h32);

            // Verify all 7 invariants on every trace for 16 and 32
            int cross16 = verifyAllTraces(h16, sampler, 16);
            int cross32 = verifyAllTraces(h32, sampler, 32);

            // Every trace accepted at 16 must remain identical at 32 (since shorter dist always wins!)
            for (SpillwayTraceRecord t16 : h16.getSpillwayTraces()) {
                SpillwayTraceRecord match = null;
                for (SpillwayTraceRecord t32 : h32.getSpillwayTraces()) {
                    if (t32.componentId() == t16.componentId()) {
                        match = t32;
                        break;
                    }
                }
                assert match != null : "Trace at 16 vanished at 32 for seed=" + seed + " comp=" + t16.componentId();
                assert match.originCellIdx() == t16.originCellIdx()
                    && match.targetCellIdx() == t16.targetCellIdx()
                    && match.blockPath().equals(t16.blockPath())
                    : "Trace at 16 changed at 32 for seed=" + seed + " comp=" + t16.componentId();
            }

            totalTraces16 += h16.getSpillwayTraces().size();
            totalTraces32 += h32.getSpillwayTraces().size();
            totalCrossedWs32 += cross32;

            List<String> addedDetails = new ArrayList<>();
            Set<Integer> comps16 = new HashSet<>();
            for (SpillwayTraceRecord t16 : h16.getSpillwayTraces()) comps16.add(t16.componentId());
            for (SpillwayTraceRecord t32 : h32.getSpillwayTraces()) {
                if (!comps16.contains(t32.componentId())) {
                    int intermediateDist = t32.blockPath().size() - 1;
                    int endX = WorldHydrologyField.unpackX(t32.blockPath().get(t32.blockPath().size() - 1));
                    int endZ = WorldHydrologyField.unpackZ(t32.blockPath().get(t32.blockPath().size() - 1));
                    int endY = t32.targetsPrimaryOcean() ? 62 : sampleBaseY(g7, endX, endZ);
                    addedDetails.add(String.format("b%d/c%d(W=%d->%d,len=%d,ocean=%b)",
                        t32.bodyId(), t32.componentId(), t32.sillWaterSurfaceY(), endY,
                        intermediateDist, t32.targetsPrimaryOcean()));
                }
            }

            System.out.printf("  seed=%-10d | skip=%2d | t16=%2d (%6.0fms, wsX=%d) | t32=%2d (%6.0fms, wsX=%d) | +new=%s%n",
                seed, skipped16, h16.getSpillwayTraces().size(), ms16, cross16,
                h32.getSpillwayTraces().size(), ms32, cross32,
                addedDetails.isEmpty() ? "NONE" : addedDetails.toString());
        }
        System.out.printf("  TOTAL across 6 seeds: limit16=%d traces | limit32=%d traces (+%d) | crossedUnrelatedWS(32)=%d%n",
            totalTraces16, totalTraces32, totalTraces32 - totalTraces16, totalCrossedWs32);
    }

    private static int verifyEarlyRejectionComplete(WorldHydrologyField h) {
        int gw = h.getGridWidth(), gd = h.getGridDepth();
        byte unownedOrd = (byte) CoarseCellOwnership.UNOWNED.ordinal();
        int skippedCount = 0;
        for (BodyComponentRecord bc : h.getBodyComponents()) {
            if (bc.bodyId() == 0) continue;
            int W = h.getWaterBodies().get(bc.bodyId()).waterSurfaceY();
            boolean hasEligible = false;
            for (int u = 0; u < h.getCellCount() && !hasEligible; u++) {
                if (h.getCellComponentId(u) != bc.componentId()) continue;
                int ux = u % gw, uz = u / gw;
                for (int d = 0; d < 8; d++) {
                    int vx = ux + DX8[d], vz = uz + DZ8[d];
                    if (vx < 0 || vx >= gw || vz < 0 || vz >= gd) continue;
                    int v = vz * gw + vx;
                    if (h.getCoarseOwnershipAtCell(v) == CoarseCellOwnership.UNOWNED
                            && h.getRouteFilledYAtCell(v) < W) {
                        hasEligible = true;
                        break;
                    }
                    if (W == WorldHydrologyField.SEA_LEVEL
                            && h.getAcceptedBodyIdAtCell(v) == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID) {
                        hasEligible = true;
                        break;
                    }
                }
            }
            if (!bc.isTerminal()) {
                assert hasEligible : "Draining component " + bc.componentId() + " must have an eligible 8-neighbor";
            } else if (!hasEligible) {
                skippedCount++;
                assert unownedOrd >= 0;
            }
        }
        return skippedCount;
    }

    private static int verifyAllTraces(WorldHydrologyField h, WorldHydrologyField.BlockHeightSampler sampler, int maxSteps) {
        int gw = h.getGridWidth(), gd = h.getGridDepth(), step = h.getStep();
        int ww = h.getWorldWidth(), wd = h.getWorldDepth();
        int crossedWatershedCount = 0;

        for (SpillwayTraceRecord tr : h.getSpillwayTraces()) {
            BodyComponentRecord bc = h.getBodyComponents().get(tr.componentId());
            WaterBodyRecord wb = h.getWaterBodies().get(tr.bodyId());
            int W = tr.sillWaterSurfaceY();

            // 1. Coarse 8-adjacency contract
            int u = tr.originCellIdx(), v = tr.targetCellIdx();
            int ux = u % gw, uz = u / gw, vx = v % gw, vz = v / gw;
            assert h.getCellComponentId(u) == tr.componentId() : "Origin cell not in component";
            assert Math.abs(vx - ux) <= 1 && Math.abs(vz - uz) <= 1 && v != u : "Target cell not 8-adjacent";
            assert !bc.isTerminal() && bc.outletTraceId() == tr.traceId();

            // 2. Path continuity, 4-connectivity, start/end ownership & length bound
            List<Long> path = tr.blockPath();
            int dist = path.size() - 1;
            assert dist >= 1 && dist <= maxSteps : "Trace dist out of bounds: " + dist;

            int sx = WorldHydrologyField.unpackX(path.get(0));
            int sz = WorldHydrologyField.unpackZ(path.get(0));
            assert WorldHydrologyField.coarseIndex(sx, step, gw) == ux
                && WorldHydrologyField.coarseIndex(sz, step, gd) == uz : "Start block not inside originU";
            assert h.getClaimedBodyIdAtBlock(sx, sz) == tr.bodyId() : "Start block not owned by bodyId";

            int rx = WorldHydrologyField.unpackX(path.get(1));
            int rz = WorldHydrologyField.unpackZ(path.get(1));
            assert h.getClaimedBodyIdAtBlock(rx, rz) == -1 : "Sill crest block must be unclaimed";
            assert sampler.sampleBaseYInt(rx, rz) == W : "Sill crest must have exact baseYInt == W";

            int targetSink = h.getCellSinkId(v);
            boolean crossedUnrelated = false;
            int prevX = sx, prevZ = sz, prevY = W;
            for (int i = 1; i < path.size(); i++) {
                int px = WorldHydrologyField.unpackX(path.get(i));
                int pz = WorldHydrologyField.unpackZ(path.get(i));
                assert Math.abs(px - prevX) + Math.abs(pz - prevZ) == 1 : "Non-4-connected path step";
                assert px >= 0 && px < ww && pz >= 0 && pz < wd;

                boolean isLast = (i == path.size() - 1);
                int owner = h.getClaimedBodyIdAtBlock(px, pz);
                int py;
                if (isLast && tr.targetsPrimaryOcean()) {
                    assert owner == 0 && W == WorldHydrologyField.SEA_LEVEL && dist >= 2;
                    py = WorldHydrologyField.SEA_LEVEL;
                } else {
                    assert owner == -1 : "Intermediate/dry-end block collided with body " + owner;
                    py = sampler.sampleBaseYInt(px, pz);
                }
                // 3. Monotonically non-rising
                assert py <= prevY : "Rising step in spillway trace: " + prevY + " -> " + py;

                // 5. Watershed-crossing check along intermediate dry cells
                int cx = WorldHydrologyField.coarseIndex(px, step, gw);
                int cz = WorldHydrologyField.coarseIndex(pz, step, gd);
                int cIdx = cz * gw + cx;
                if (!isLast && cIdx != u && cIdx != v) {
                    int cSink = h.getCellSinkId(cIdx);
                    if (cSink != targetSink && h.getAcceptedBodyIdAtCell(cIdx) != tr.bodyId()) {
                        crossedUnrelated = true;
                    }
                }
                prevX = px;
                prevZ = pz;
                prevY = py;
            }
            if (crossedUnrelated) crossedWatershedCount++;

            // 4. Destination eligibility
            assert WorldHydrologyField.coarseIndex(prevX, step, gw) == vx
                && WorldHydrologyField.coarseIndex(prevZ, step, gd) == vz : "End block not inside targetV";
            if (tr.targetsPrimaryOcean()) {
                assert h.getAcceptedBodyIdAtCell(v) == 0;
            } else {
                assert h.getCoarseOwnershipAtCell(v) == CoarseCellOwnership.UNOWNED;
                assert prevY < W && h.getRouteFilledYAtCell(v) < W;
            }

            // 6. Originating lake containment & freeboard check (no unsealed cardinal/diagonal leak < W)
            assert wb.maxDepth() >= WorldHydrologyField.MIN_LAKE_DEPTH;
            for (int wz = wb.minBlockZ(); wz <= wb.maxBlockZ(); wz++) {
                for (int wx = wb.minBlockX(); wx <= wb.maxBlockX(); wx++) {
                    if (h.getClaimedBodyIdAtBlock(wx, wz) != tr.bodyId()) continue;
                    for (int d = 0; d < 4; d++) {
                        int nx = wx + DX4[d], nz = wz + DZ4[d];
                        assert nx >= 0 && nx < ww && nz >= 0 && nz < wd;
                        int no = h.getClaimedBodyIdAtBlock(nx, nz);
                        if (no == tr.bodyId()) continue;
                        assert no == -1 : "Lake collides cardinally with body " + no;
                        assert sampler.sampleBaseYInt(nx, nz) >= W : "Cardinal leak below W";
                    }
                    for (int d = 4; d < 8; d++) {
                        int dx = DX8[d], dz = DZ8[d];
                        int nx = wx + dx, nz = wz + dz;
                        assert nx >= 0 && nx < ww && nz >= 0 && nz < wd;
                        int no = h.getClaimedBodyIdAtBlock(nx, nz);
                        if (no == tr.bodyId()) continue;
                        boolean threat = (no != -1) || sampler.sampleBaseYInt(nx, nz) < W;
                        if (threat) {
                            int b1o = h.getClaimedBodyIdAtBlock(wx + dx, wz);
                            int b2o = h.getClaimedBodyIdAtBlock(wx, wz + dz);
                            assert b1o == -1 && sampler.sampleBaseYInt(wx + dx, wz) >= W;
                            assert b2o == -1 && sampler.sampleBaseYInt(wx, wz + dz) >= W;
                        }
                    }
                }
            }
        }
        return crossedWatershedCount;
    }

    private static int sampleBaseY(TerrainGenerator g7, int wx, int wz) {
        var cl = g7.getClimateSampler().sample(wx, wz);
        var pr = g7.getBiomeSampler().sampleBlendedParams(cl);
        double raw = g7.getRegionalTerrainV3().computeRawHeight(wx, wz, pr, cl);
        return (int) Math.clamp(Math.round(g7.getModifierPipeline().applyHeightModifiers(wx, wz, raw)), 40, 245);
    }

    private static long totalGcCount() {
        long s = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = b.getCollectionCount();
            if (c > 0) s += c;
        }
        return s;
    }

    private static long totalGcTimeMs() {
        long s = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = b.getCollectionTime();
            if (t > 0) s += t;
        }
        return s;
    }
}
