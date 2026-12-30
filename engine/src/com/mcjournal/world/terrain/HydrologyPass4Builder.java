package com.mcjournal.world.terrain;

import com.mcjournal.world.terrain.HydrologyRouter.OutletLookup;
import com.mcjournal.world.terrain.LongPrimCollections.IntList;
import com.mcjournal.world.terrain.LongPrimCollections.LongIntMap;
import com.mcjournal.world.terrain.LongPrimCollections.LongList;
import com.mcjournal.world.terrain.LongPrimCollections.LongObjMap;
import com.mcjournal.world.terrain.LongPrimCollections.LongSet;
import com.mcjournal.world.terrain.HydrologyRouter.ProvenOutlet;
import com.mcjournal.world.terrain.HydrologyRouter.RoutingResult;
import com.mcjournal.world.terrain.WorldHydrologyField.BlockHeightSampler;
import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.CoarseCellOwnership;
import com.mcjournal.world.terrain.WorldHydrologyField.DrainKind;
import com.mcjournal.world.terrain.WorldHydrologyField.HydroOverlayBucket;
import com.mcjournal.world.terrain.WorldHydrologyField.HydrologyValidationDiagnostic;
import com.mcjournal.world.terrain.WorldHydrologyField.OutletState;
import com.mcjournal.world.terrain.WorldHydrologyField.RiverSegment;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkKind;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.SpillwayTraceRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.StaticMoorPredicate;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBlockBucket;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyRecord;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic E5.5 Stage 4 builder: Pass 4a (batch fixed-point spillway realization,
 * unified {@code riverBodyId} networks, watershed-corridor Catmull-Rom smoothing, 4-connected
 * supercover rasterization, lateral levee/lowering/pruning containment, and 9-check merged-world
 * validation) and Pass 4b (Static Moor {@code WETLAND_POOL} registration).
 *
 * <p>All outputs are compact immutable structures stored in {@link WorldHydrologyField};
 * temporary overlay maps and scratch arrays are discarded before returning.</p>
 */
final class HydrologyPass4Builder {

    static final double STREAM_THRESHOLD = 18.0;
    static final int MAX_LEVEE_RAISE = 3;
    static final int BREACH_MAX_DEPTH = 2;
    static final int MAX_POOL_DEPTH = 2;
    static final int MIN_POOL_BLOCKS = 4;
    static final int MAX_POOL_BLOCKS = 64;
    static final double POOL_MAX_SLOPE = 0.25;
    static final double POOL_MAX_TPI30 = 0.5;
    static final double POOL_MIN_MOISTURE = 0.0;
    static final double POOL_MIN_TWI_NORM = 0.65;
    static final double POOL_MAX_HAND = 2.5;
    static final double POOL_MIN_DEP_DEPTH = 0.5;

    private static final int[] DX4 = {1, -1, 0, 0};
    private static final int[] DZ4 = {0, 0, 1, -1};
    private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
    private static final double[] TENSIONS = {1.0, 0.5, 0.25, 0.0};

    static final byte FLAG_CORE = 1;
    static final byte FLAG_BANK_MOD = 2;

    private HydrologyPass4Builder() {}

    record BlockWrite(
        byte kindOrd,
        int bodyId,
        int segmentId,
        int waterSurfaceY,
        int targetTerrainY,
        byte flags,
        double ownerRunoff
    ) {}

    record Pass4Result(
        RoutingResult routing,
        byte[] isRiverCell,
        List<WaterBodyRecord> waterBodies,
        List<BodyComponentRecord> bodyComponents,
        List<SpillwayTraceRecord> spillwayTraces,
        List<RiverSegment> riverSegments,
        HydroOverlayBucket[] overlayBuckets,
        List<HydrologyValidationDiagnostic> diagnostics,
        int wetlandPoolCount,
        int prunedSegmentCount,
        int spillwayDowngradeCount,
        int reconciliationIterations
    ) {}

    /** Internal mutable segment plan prior to canonical ID sorting. */
    private static final class RawSeg {
        int tempId;
        final int targetSinkId;
        final boolean isSpillwayConnector;
        final int spillwayCompId; // -1 if not a lake outlet head
        final int spillwayTraceId;
        final List<Integer> coarsePath; // ordered head -> tail
        final double maxRunoff;
        final boolean entersSinkDirect; // true if tail routes straight into acceptedBodyId >= 0
        final int mouthSinkCell; // -1 if tributary
        final int parentTempId; // -1 if mainstem/connector to sink
        int segmentId = -1;
        int riverBodyId = -1;
        int parentSegmentId = -1;
        int minWaterY;
        int maxWaterY;
        int headCapY = Integer.MAX_VALUE;
        boolean pruned = false;

        // Rasterized block geometry (primitive SplitMix64 collections; zero Long/Integer boxing)
        LongList centerlineBlocks = new LongList(64);
        IntList centerlineWaterY = new IntList(64);
        LongIntMap blockWaterY = null;
        LongIntMap blockBedY = null;

        RawSeg(int tempId, int targetSinkId, boolean isSpillwayConnector, int spillwayCompId,
               int spillwayTraceId, List<Integer> coarsePath, double maxRunoff,
               boolean entersSinkDirect, int mouthSinkCell, int parentTempId) {
            this.tempId = tempId;
            this.targetSinkId = targetSinkId;
            this.isSpillwayConnector = isSpillwayConnector;
            this.spillwayCompId = spillwayCompId;
            this.spillwayTraceId = spillwayTraceId;
            this.coarsePath = coarsePath;
            this.maxRunoff = maxRunoff;
            this.entersSinkDirect = entersSinkDirect;
            this.mouthSinkCell = mouthSinkCell;
            this.parentTempId = parentTempId;
        }
    }

    /** Reusable per-segment scratch avoiding HashSet/HashMap/ArrayDeque allocations in Pass 4a. */
    private static final class Pass4Scratch {
        final LongSet corridor = new LongSet(1024);
        final LongSet reachable = new LongSet(512);
        final LongList bfsQueue = new LongList(512);
        final LongObjMap<BlockWrite> writes = new LongObjMap<>(512);
        final LongIntMap bankWrites = new LongIntMap(512);
        final LongList candCenterline = new LongList(256);
    }

    static Pass4Result buildPass4(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        int bucketW, int bucketD, boolean hasPrimaryOcean,
        float[] baseY, float[] routeFilledY, int[] acceptedBodyId, boolean[] isMultiBody,
        byte[] coarseOwnership, float[] moisture, float[] slope,
        SinkKind[] bodySinkKinds, WaterBlockBucket[] ownershipBuckets,
        List<WaterBodyRecord> pass2Bodies,
        List<SpillwayTraceRecord> pass3Traces,
        RoutingResult pass3Routing,
        BlockHeightSampler sampler,
        WorldGeographyField geo,
        StaticMoorPredicate staticMoorPredicate,
        boolean enableRivers
    ) {
        int n = gridW * gridD;
        if (!enableRivers) {
            return new Pass4Result(
                pass3Routing, new byte[n], pass2Bodies, pass3Routing.bodyComponents(),
                pass3Traces, List.of(), new HydroOverlayBucket[bucketW * bucketD],
                List.of(), 0, 0, 0, 0
            );
        }

        // Map componentId -> Pass 3 winning trace
        Map<Integer, SpillwayTraceRecord> traceByComp = new TreeMap<>();
        for (SpillwayTraceRecord tr : pass3Traces) {
            traceByComp.put(tr.componentId(), tr);
        }

        Set<Integer> failedComps = new TreeSet<>();
        RoutingResult currentRouting = pass3Routing;
        byte[] isRiverCell = new byte[n];
        List<RawSeg> activeSegs = List.of();
        LongObjMap<BlockWrite> mergedOverlay = new LongObjMap<>(16384);
        LongObjMap<BlockWrite> oceanSillOverlay = new LongObjMap<>(256);
        LongSet oceanSillKeys = new LongSet(256);
        Pass4Scratch scratch = new Pass4Scratch();
        Map<Integer, OutletState> compStates = new HashMap<>();
        Map<Integer, Boolean> traceCarved = new HashMap<>();
        Map<Integer, Integer> traceBoundSeg = new HashMap<>();
        Map<Integer, Integer> compBoundSeg = new HashMap<>();
        List<WaterBodyRecord> allBodies = new ArrayList<>(pass2Bodies);
        List<RiverSegment> finalSegments = List.of();
        int prunedTotal = 0;
        int iterations = 0;
        int maxIters = pass3Traces.size() + 4;

        while (iterations < maxIters) {
            iterations++;
            compStates.clear();
            traceCarved.clear();
            traceBoundSeg.clear();
            compBoundSeg.clear();
            mergedOverlay.clear();
            allBodies = new ArrayList<>(pass2Bodies);

            // 1. Recompute active coarse stream mask from current routing
            computeRiverCellMask(currentRouting, coarseOwnership, isRiverCell);

            // 2. Check every non-failed Pass 3 spillway for downstream wetted sink validity
            Set<Integer> failedBatch = new TreeSet<>();
            for (var entry : traceByComp.entrySet()) {
                int cId = entry.getKey();
                if (failedComps.contains(cId)) continue;
                SpillwayTraceRecord tr = entry.getValue();
                int targetSink = currentRouting.cellSinkId()[tr.targetCellIdx()];
                if (targetSink < 0 || targetSink >= currentRouting.sinks().size()
                        || !currentRouting.sinks().get(targetSink).isPresent()
                        || currentRouting.sinks().get(targetSink).sinkKind() == SinkKind.DRY_MICRO_DEPRESSION) {
                    failedBatch.add(cId);
                }
            }

            if (!failedBatch.isEmpty()) {
                failedComps.addAll(failedBatch);
                currentRouting = rerouteWithoutFailed(
                    gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
                    hasPrimaryOcean, moisture, slope, bodySinkKinds, traceByComp, failedComps, null
                );
                continue;
            }

            // 3. Validate & place W == 62 ocean-direct carved sills first
            oceanSillOverlay.clear();
            for (var entry : traceByComp.entrySet()) {
                int cId = entry.getKey();
                if (failedComps.contains(cId)) continue;
                SpillwayTraceRecord tr = entry.getValue();
                if (!tr.targetsPrimaryOcean()) continue;
                if (!tryRealizeOceanSill(tr, worldWidth, worldDepth, ownershipBuckets, bucketW, sampler, oceanSillOverlay)) {
                    failedBatch.add(cId);
                } else {
                    compStates.put(cId, OutletState.CARVED_SPILLWAY);
                    traceCarved.put(tr.traceId(), true);
                    traceBoundSeg.put(tr.traceId(), -1);
                    compBoundSeg.put(cId, -1);
                }
            }
            if (!failedBatch.isEmpty()) {
                failedComps.addAll(failedBatch);
                currentRouting = rerouteWithoutFailed(
                    gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
                    hasPrimaryOcean, moisture, slope, bodySinkKinds, traceByComp, failedComps, null
                );
                continue;
            }
            mergedOverlay.putAll(oceanSillOverlay);

            // 4. Extract coarse RiverSegments (incl. low-runoff narrow spillway connectors)
            activeSegs = extractSegments(
                gridW, gridD, currentRouting, isRiverCell, acceptedBodyId, coarseOwnership,
                traceByComp, failedComps, pass2Bodies
            );

            // 5. Assign canonical segmentIds & riverBodyIds (Phase 3 Option A)
            assignCanonicalRiverIds(activeSegs, pass2Bodies.size(), gridW, allBodies);

            // 6. Realize geometry, corridor(S) smoothing, monotone Y, supercover, overlap & lateral walls
            // Process mainstems before tributaries (topological order from sinks upward)
            List<RawSeg> ordered = orderMainstemsFirst(activeSegs);
            Map<Integer, RawSeg> segByTemp = new HashMap<>();
            for (RawSeg s : activeSegs) segByTemp.put(s.tempId, s);

            oceanSillKeys.clear();
            for (int i = 0; i < oceanSillOverlay.keys.length; i++) {
                if (oceanSillOverlay.stamp[i] == oceanSillOverlay.epoch) {
                    oceanSillKeys.add(oceanSillOverlay.keys[i]);
                }
            }
            for (RawSeg seg : ordered) {
                if (seg.parentTempId >= 0) {
                    RawSeg parent = segByTemp.get(seg.parentTempId);
                    if (parent == null || parent.pruned) {
                        seg.pruned = true;
                        prunedTotal++;
                        if (seg.spillwayCompId >= 0) failedBatch.add(seg.spillwayCompId);
                        continue;
                    }
                }

                boolean ok = realizeSegment(
                    seg, segByTemp, worldWidth, worldDepth, step, gridW, gridD,
                    baseY, routeFilledY, acceptedBodyId, coarseOwnership, currentRouting,
                    ownershipBuckets, bucketW, pass2Bodies, traceByComp,
                    sampler, mergedOverlay, oceanSillKeys, scratch
                );
                if (!ok) {
                    seg.pruned = true;
                    prunedTotal++;
                    if (seg.spillwayCompId >= 0) {
                        failedBatch.add(seg.spillwayCompId);
                    }
                } else {
                    if (seg.spillwayCompId >= 0) {
                        SpillwayTraceRecord tr = traceByComp.get(seg.spillwayCompId);
                        OutletState st = seg.isSpillwayConnector
                            ? OutletState.CARVED_SPILLWAY
                            : OutletState.RIVER_CONNECTED_OUTLET;
                        compStates.put(seg.spillwayCompId, st);
                        traceCarved.put(tr.traceId(), true);
                        traceBoundSeg.put(tr.traceId(), seg.segmentId);
                        compBoundSeg.put(seg.spillwayCompId, seg.segmentId);
                    }
                }
            }

            // Check any remaining non-ocean lake outlet whose downstream segment got pruned
            for (var entry : traceByComp.entrySet()) {
                int cId = entry.getKey();
                if (failedComps.contains(cId) || failedBatch.contains(cId)) continue;
                SpillwayTraceRecord tr = entry.getValue();
                if (tr.targetsPrimaryOcean()) continue;
                if (!Boolean.TRUE.equals(traceCarved.get(tr.traceId()))) {
                    failedBatch.add(cId);
                }
            }

            if (!failedBatch.isEmpty()) {
                failedComps.addAll(failedBatch);
                currentRouting = rerouteWithoutFailed(
                    gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
                    hasPrimaryOcean, moisture, slope, bodySinkKinds, traceByComp, failedComps, null
                );
                continue;
            }

            // 7. Re-seal outer retaining walls across the merged river/spillway overlay & prune any violating reach
            sealMergedWalls(
                activeSegs, worldWidth, worldDepth, ownershipBuckets, bucketW, pass2Bodies,
                sampler, mergedOverlay, failedBatch
            );
            if (!failedBatch.isEmpty()) {
                failedComps.addAll(failedBatch);
                currentRouting = rerouteWithoutFailed(
                    gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
                    hasPrimaryOcean, moisture, slope, bodySinkKinds, traceByComp, failedComps, null
                );
                continue;
            }

            // Compact surviving segments & re-assign dense contiguous segmentId / riverBodyId
            List<RawSeg> survivors = new ArrayList<>();
            for (RawSeg s : activeSegs) {
                if (!s.pruned && s.blockWaterY != null && !s.blockWaterY.isEmpty()) {
                    survivors.add(s);
                }
            }
            allBodies = new ArrayList<>(pass2Bodies);
            Map<Integer, Integer> oldSegToNew = new HashMap<>();
            Map<Integer, Integer> oldBodyToNew = new HashMap<>();
            finalSegments = compactAndRemapIds(
                survivors, pass2Bodies.size(), gridW, allBodies,
                mergedOverlay, oldSegToNew, oldBodyToNew, traceBoundSeg, compBoundSeg
            );
            // Fixed point reached!
            break;
        }

        // Recompute HAND with finalized isRiverCell mask
        byte[] finalRiverMask = new byte[n];
        boolean[] finalRiverBool = new boolean[n];
        for (RiverSegment rs : finalSegments) {
            if (rs.isSpillwayConnector()) continue;
            for (int cell : rs.coarsePath()) {
                finalRiverMask[cell] = 1;
                finalRiverBool[cell] = true;
            }
        }
        currentRouting = rerouteWithoutFailed(
            gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
            hasPrimaryOcean, moisture, slope, bodySinkKinds, traceByComp, failedComps, finalRiverBool
        );

        // Finalize BodyComponentRecord & SpillwayTraceRecord with exact post-Pass-4 physical states
        List<BodyComponentRecord> finalComps = new ArrayList<>(currentRouting.bodyComponents().size());
        for (BodyComponentRecord bc : currentRouting.bodyComponents()) {
            int cId = bc.componentId();
            if (bc.bodyId() == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID) {
                finalComps.add(bc);
            } else if (failedComps.contains(cId)) {
                SpillwayTraceRecord tr = traceByComp.get(cId);
                finalComps.add(new BodyComponentRecord(
                    cId, bc.bodyId(), bc.minCellIdx(), OutletState.SPILLWAY_UNREALIZED,
                    true, bc.ownSinkId(), (tr != null) ? tr.traceId() : -1, -1, -1, -1
                ));
            } else if (traceByComp.containsKey(cId)) {
                OutletState st = compStates.getOrDefault(cId, OutletState.SPILLWAY_UNREALIZED);
                boolean term = (st == OutletState.NONE_TERMINAL || st == OutletState.SPILLWAY_UNREALIZED);
                int segId = term ? -1 : compBoundSeg.getOrDefault(cId, -1);
                finalComps.add(new BodyComponentRecord(
                    cId, bc.bodyId(), bc.minCellIdx(), st, term,
                    term ? bc.ownSinkId() : -1,
                    traceByComp.get(cId).traceId(),
                    term ? -1 : bc.outletCellIdx(),
                    term ? -1 : bc.outletTargetCellIdx(),
                    segId
                ));
            } else {
                finalComps.add(bc);
            }
        }

        List<SpillwayTraceRecord> finalTraces = new ArrayList<>(pass3Traces.size());
        for (SpillwayTraceRecord tr : pass3Traces) {
            boolean carved = !failedComps.contains(tr.componentId()) && Boolean.TRUE.equals(traceCarved.get(tr.traceId()));
            int bSeg = carved ? traceBoundSeg.getOrDefault(tr.traceId(), -1) : -1;
            finalTraces.add(new SpillwayTraceRecord(
                tr.traceId(), tr.componentId(), tr.bodyId(), tr.originCellIdx(), tr.targetCellIdx(),
                tr.targetsPrimaryOcean(), carved, tr.sillWaterSurfaceY(), tr.blockPath(), bSeg
            ));
        }

        // Rebuild componentIds on Pass 2 bodies inside allBodies
        Map<Integer, List<Integer>> compsByBody = new HashMap<>();
        for (BodyComponentRecord bc : finalComps) {
            compsByBody.computeIfAbsent(bc.bodyId(), k -> new ArrayList<>()).add(bc.componentId());
        }
        for (int i = 0; i < pass2Bodies.size(); i++) {
            WaterBodyRecord wb = allBodies.get(i);
            List<Integer> cl = compsByBody.getOrDefault(wb.bodyId(), List.of());
            allBodies.set(i, new WaterBodyRecord(
                wb.bodyId(), wb.kind(), wb.sourceGeoBasinId(), wb.waterSurfaceY(),
                wb.minBedY(), wb.maxDepth(),
                wb.minBlockX(), wb.minBlockZ(), wb.maxBlockX(), wb.maxBlockZ(),
                wb.wettedBlockCount(), wb.targetSinkId(), wb.mainstemSegmentId(),
                List.copyOf(cl), List.of()
            ));
        }

        // Pass 4b: Static Moor WETLAND_POOL registration (bodyId = B + R_net + 1 .. +P)
        int poolCount = 0;
        if (staticMoorPredicate != null && geo != null) {
            poolCount = registerWetlandPools(
                worldWidth, worldDepth, step, gridW, gridD,
                moisture, slope, currentRouting, geo,
                ownershipBuckets, bucketW, mergedOverlay, allBodies, sampler, staticMoorPredicate
            );
        }

        // Compress mergedOverlay into compact immutable 32x32 HydroOverlayBuckets
        HydroOverlayBucket[] overlayBuckets = compressOverlayBuckets(worldWidth, worldDepth, bucketW, bucketD, mergedOverlay);

        // 9-check merged-world validator
        List<HydrologyValidationDiagnostic> diagnostics = validateMergedWorld(
            worldWidth, worldDepth, step, gridW, gridD, bucketW,
            ownershipBuckets, overlayBuckets, allBodies, finalComps, currentRouting.sinks(),
            finalTraces, finalSegments, sampler
        );

        RoutingResult finalRouting = new RoutingResult(
            currentRouting.receiver(), currentRouting.cellComponentId(), currentRouting.cellSinkId(),
            currentRouting.accumCells(), currentRouting.accumRunoff(),
            currentRouting.twiRaw(), currentRouting.twiNorm(), currentRouting.handRaw(),
            currentRouting.drainKind(), currentRouting.negativeHandCount(),
            List.copyOf(finalComps), currentRouting.sinks(),
            currentRouting.bodyPriority(), currentRouting.flatDistLow(), currentRouting.flatDistHigh()
        );

        return new Pass4Result(
            finalRouting, finalRiverMask, List.copyOf(allBodies), List.copyOf(finalComps),
            List.copyOf(finalTraces), List.copyOf(finalSegments), overlayBuckets,
            List.copyOf(diagnostics), poolCount, prunedTotal, failedComps.size(), iterations
        );
    }

    private static void computeRiverCellMask(RoutingResult routing, byte[] coarseOwnership, byte[] out) {
        byte unownedOrd = (byte) CoarseCellOwnership.UNOWNED.ordinal();
        int[] rx = routing.receiver();
        int[] cs = routing.cellSinkId();
        double[] ar = routing.accumRunoff();
        List<SinkRecord> sinks = routing.sinks();

        for (int u = 0; u < out.length; u++) {
            int sId = cs[u];
            boolean wettedSink = sId >= 0 && sId < sinks.size()
                && sinks.get(sId).isPresent()
                && sinks.get(sId).sinkKind() != SinkKind.DRY_MICRO_DEPRESSION;
            out[u] = (ar[u] >= STREAM_THRESHOLD
                && coarseOwnership[u] == unownedOrd
                && wettedSink
                && rx[u] != -1) ? (byte) 1 : (byte) 0;
        }
    }

    private static RoutingResult rerouteWithoutFailed(
        int gridW, int gridD, int step,
        float[] baseY, float[] routeFilledY, int[] acceptedBodyId, boolean[] isMultiBody,
        boolean hasPrimaryOcean, float[] moisture, float[] slope, SinkKind[] bodySinkKinds,
        Map<Integer, SpillwayTraceRecord> traceByComp, Set<Integer> failedComps,
        boolean[] riverBool
    ) {
        OutletLookup lookup = (cId, bodyId, cells) -> {
            if (failedComps.contains(cId)) return null;
            SpillwayTraceRecord tr = traceByComp.get(cId);
            if (tr == null) return null;
            return new ProvenOutlet(tr.originCellIdx(), tr.targetCellIdx(), tr.traceId(), -1);
        };
        return HydrologyRouter.routeFromOwnership(
            gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBody,
            hasPrimaryOcean, moisture, slope, bodySinkKinds, riverBool, lookup
        );
    }

    private static boolean tryRealizeOceanSill(
        SpillwayTraceRecord tr, int ww, int wd,
        WaterBlockBucket[] ownershipBuckets, int bucketW,
        BlockHeightSampler sampler, LongObjMap<BlockWrite> out
    ) {
        List<Long> path = tr.blockPath();
        if (path.size() < 3) return false;
        int W = WorldHydrologyField.SEA_LEVEL;
        LongSet sillSet = new LongSet(path.size());
        for (int i = 1; i < path.size() - 1; i++) {
            sillSet.add(path.get(i));
        }

        LongObjMap<BlockWrite> staged = new LongObjMap<>(path.size() * 4);
        for (int i = 1; i < path.size() - 1; i++) {
            int px = WorldHydrologyField.unpackX(path.get(i));
            int pz = WorldHydrologyField.unpackZ(path.get(i));
            if (lookupOwner(ownershipBuckets, bucketW, px, pz) != -1) return false;
            int by = sampler.sampleBaseYInt(px, pz);
            int bedY = Math.max(WorldHydrologyField.MIN_TERRAIN_Y, Math.min(W - 1, by));
            staged.put(path.get(i), new BlockWrite(
                (byte) WaterBodyKind.PRIMARY_OCEAN.ordinal(),
                WorldHydrologyField.PRIMARY_OCEAN_BODY_ID, -1, W, bedY, FLAG_CORE, Double.MAX_VALUE
            ));

            // Cardinal retaining wall check
            for (int d = 0; d < 4; d++) {
                int nx = px + DX4[d], nz = pz + DZ4[d];
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) return false;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (sillSet.contains(nk) || out.containsKey(nk)) continue;
                int nOwner = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                if (nOwner == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID || nOwner == tr.bodyId()) continue;
                if (nOwner != -1) return false; // collides with unrelated water body!
                int ny = sampler.sampleBaseYInt(nx, nz);
                if (ny < W) {
                    if (W - ny > MAX_LEVEE_RAISE) return false;
                    staged.put(nk, new BlockWrite((byte) WaterBodyKind.NONE.ordinal(), -1, -1,
                        WorldHydrologyField.RawWaterQuery.NO_WATER, W, FLAG_BANK_MOD, 0.0));
                }
            }
            // Diagonal bridge check
            for (int d = 4; d < 8; d++) {
                int dx = DX8[d], dz = DZ8[d];
                int nx = px + dx, nz = pz + dz;
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) return false;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (sillSet.contains(nk) || out.containsKey(nk)) continue;
                int nOwner = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                if (nOwner == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID || nOwner == tr.bodyId()) continue;
                int ny = (nOwner == -1) ? sampler.sampleBaseYInt(nx, nz) : W - 1;
                if (ny < W || nOwner != -1) {
                    if (!ensureSolidBridge(px + dx, pz, W, ownershipBuckets, bucketW, sampler, sillSet, out, staged)
                            || !ensureSolidBridge(px, pz + dz, W, ownershipBuckets, bucketW, sampler, sillSet, out, staged)) {
                        return false;
                    }
                }
            }
        }
        // Apply staged writes without clobbering existing ocean sill cores
        for (int i = 0; i < staged.keys.length; i++) {
            if (staged.stamp[i] != staged.epoch) continue;
            long k = staged.keys[i];
            BlockWrite val = (BlockWrite) staged.vals[i];
            BlockWrite existing = out.get(k);
            if (existing == null || (existing.flags() & FLAG_CORE) == 0) {
                out.put(k, val);
            }
        }
        return true;
    }

    private static boolean ensureSolidBridge(
        int bx, int bz, int W, WaterBlockBucket[] buckets, int bucketW,
        BlockHeightSampler sampler, LongSet sillSet,
        LongObjMap<BlockWrite> existing, LongObjMap<BlockWrite> staged
    ) {
        long bk = WorldHydrologyField.packCoord(bx, bz);
        if (sillSet.contains(bk)) return true;
        if (lookupOwner(buckets, bucketW, bx, bz) != -1) return false;
        BlockWrite ex = existing.get(bk);
        if (ex != null && (ex.flags() & FLAG_CORE) != 0) return false;
        int by = sampler.sampleBaseYInt(bx, bz);
        if (by >= W) return true;
        if (W - by > MAX_LEVEE_RAISE) return false;
        staged.put(bk, new BlockWrite((byte) WaterBodyKind.NONE.ordinal(), -1, -1,
            WorldHydrologyField.RawWaterQuery.NO_WATER, W, FLAG_BANK_MOD, 0.0));
        return true;
    }

    private static List<RawSeg> extractSegments(
        int gridW, int gridD, RoutingResult routing, byte[] isRiverCell,
        int[] acceptedBodyId, byte[] coarseOwnership,
        Map<Integer, SpillwayTraceRecord> traceByComp, Set<Integer> failedComps,
        List<WaterBodyRecord> pass2Bodies
    ) {
        int n = gridW * gridD;
        int[] rx = routing.receiver();
        int[] cs = routing.cellSinkId();
        double[] ar = routing.accumRunoff();

        // Count active river upstream neighbors for junction splitting
        int[] upCount = new int[n];
        int[] mainUp = new int[n];
        Arrays.fill(mainUp, -1);
        for (int u = 0; u < n; u++) {
            if (isRiverCell[u] == 0) continue;
            int v = rx[u];
            if (v != -1 && isRiverCell[v] != 0) {
                upCount[v]++;
                int prev = mainUp[v];
                if (prev == -1 || ar[u] > ar[prev] || (ar[u] == ar[prev] && u < prev)) {
                    mainUp[v] = u;
                }
            }
        }

        // Map lake outlet target cell v* -> spillway trace
        Map<Integer, SpillwayTraceRecord> outletStartByCell = new HashMap<>();
        for (var e : traceByComp.entrySet()) {
            int cId = e.getKey();
            if (failedComps.contains(cId)) continue;
            SpillwayTraceRecord tr = e.getValue();
            if (tr.targetsPrimaryOcean()) continue;
            if (isRiverCell[tr.targetCellIdx()] != 0) {
                outletStartByCell.putIfAbsent(tr.targetCellIdx(), tr);
            }
        }

        // Walk maximal unbranched chains upward from terminal river cells & non-mainstem tributary tails
        List<RawSeg> segs = new ArrayList<>();
        int[] segOfCell = new int[n];
        Arrays.fill(segOfCell, -1);
        ArrayDeque<int[]> pending = new ArrayDeque<>(); // {tailCell, parentTempId}

        // First seed terminal mouths (v is accepted water body)
        for (int u = 0; u < n; u++) {
            if (isRiverCell[u] == 0) continue;
            int v = rx[u];
            if (v != -1 && isRiverCell[v] == 0 && acceptedBodyId[v] >= 0) {
                pending.addLast(new int[]{u, -1, v});
            }
        }

        while (!pending.isEmpty()) {
            int[] item = pending.pollFirst();
            int tail = item[0];
            int parentTemp = item[1];
            int mouthCell = item[2];
            if (segOfCell[tail] != -1) continue;

            List<Integer> rev = new ArrayList<>();
            int cur = tail;
            int tempId = segs.size();
            double maxRunoff = 0.0;
            int outletComp = -1, outletTrace = -1;
            while (cur != -1 && isRiverCell[cur] != 0 && segOfCell[cur] == -1) {
                rev.add(cur);
                segOfCell[cur] = tempId;
                if (ar[cur] > maxRunoff) maxRunoff = ar[cur];
                // Queue any non-mainstem tributary entering cur
                if (upCount[cur] >= 2) {
                    for (int d = 0; d < 8; d++) {
                        int cx = (cur % gridW) + DX8[d], cz = (cur / gridW) + DZ8[d];
                        if (cx < 0 || cx >= gridW || cz < 0 || cz >= gridD) continue;
                        int p = cz * gridW + cx;
                        if (isRiverCell[p] != 0 && rx[p] == cur && p != mainUp[cur]) {
                            pending.addLast(new int[]{p, tempId, -1});
                        }
                    }
                }
                if (outletStartByCell.containsKey(cur)) {
                    SpillwayTraceRecord tr = outletStartByCell.get(cur);
                    outletComp = tr.componentId();
                    outletTrace = tr.traceId();
                }
                cur = mainUp[cur];
            }

            List<Integer> path = new ArrayList<>(rev.size());
            for (int i = rev.size() - 1; i >= 0; i--) path.add(rev.get(i));
            // Append junction cell for tributary segment end
            if (parentTemp >= 0) {
                path.add(rx[tail]);
            }
            RawSeg seg = new RawSeg(
                tempId, cs[tail], false, outletComp, outletTrace,
                path, maxRunoff, mouthCell >= 0, mouthCell, parentTemp
            );
            if (outletComp >= 0) {
                SpillwayTraceRecord tr = traceByComp.get(outletComp);
                seg.headCapY = tr.sillWaterSurfaceY();
            }
            segs.add(seg);
        }

        // Low-runoff narrow 1-block spillway connectors for non-ocean components with accumRunoff[v*] < STREAM_THRESHOLD
        for (var e : traceByComp.entrySet()) {
            int cId = e.getKey();
            if (failedComps.contains(cId)) continue;
            SpillwayTraceRecord tr = e.getValue();
            if (tr.targetsPrimaryOcean()) continue;
            if (isRiverCell[tr.targetCellIdx()] != 0) continue; // handled above as RIVER_CONNECTED_OUTLET

            List<Integer> connPath = new ArrayList<>();
            int cur = tr.targetCellIdx();
            int steps = 0;
            int parentTemp = -1;
            int mouthCell = -1;
            while (cur != -1 && steps < 256) {
                steps++;
                connPath.add(cur);
                if (segOfCell[cur] != -1) {
                    parentTemp = segOfCell[cur];
                    break;
                }
                if (acceptedBodyId[cur] >= 0) {
                    mouthCell = cur;
                    break;
                }
                cur = rx[cur];
            }
            if (parentTemp >= 0 || mouthCell >= 0) {
                RawSeg conn = new RawSeg(
                    segs.size(), cs[tr.targetCellIdx()], true, cId, tr.traceId(),
                    connPath, ar[tr.targetCellIdx()], mouthCell >= 0, mouthCell, parentTemp
                );
                conn.headCapY = tr.sillWaterSurfaceY();
                segs.add(conn);
            }
        }
        return segs;
    }

    private static void assignCanonicalRiverIds(List<RawSeg> segs, int bodyOffset, int gridW, List<WaterBodyRecord> bodies) {
        if (segs.isEmpty()) return;
        segs.sort(Comparator.<RawSeg>comparingInt(s -> s.targetSinkId)
            .thenComparing(Comparator.<RawSeg>comparingDouble(s -> s.maxRunoff).reversed())
            .thenComparingInt(s -> s.coarsePath.get(0))
            .thenComparingInt(s -> s.coarsePath.get(s.coarsePath.size() - 1)));
        Map<Integer, Integer> tempToSegId = new HashMap<>();
        for (int i = 0; i < segs.size(); i++) {
            segs.get(i).segmentId = i;
            tempToSegId.put(segs.get(i).tempId, i);
        }
        for (RawSeg s : segs) {
            s.parentSegmentId = (s.parentTempId >= 0) ? tempToSegId.getOrDefault(s.parentTempId, -1) : -1;
        }
        Map<Integer, RawSeg> byTemp = new HashMap<>();
        for (RawSeg s : segs) byTemp.put(s.tempId, s);

        // Group connected trees into riverBodyId networks
        Map<Integer, List<RawSeg>> netsByRoot = new HashMap<>();
        for (RawSeg s : segs) {
            RawSeg root = s;
            while (root.parentTempId >= 0 && byTemp.containsKey(root.parentTempId)) {
                root = byTemp.get(root.parentTempId);
            }
            netsByRoot.computeIfAbsent(root.tempId, k -> new ArrayList<>()).add(s);
        }

        List<Map.Entry<Integer, List<RawSeg>>> sortedNets = new ArrayList<>(netsByRoot.entrySet());
        sortedNets.sort((a, b) -> {
            RawSeg ra = byTemp.get(a.getKey());
            RawSeg rb = byTemp.get(b.getKey());
            int c = Integer.compare(ra.targetSinkId, rb.targetSinkId);
            if (c != 0) return c;
            c = Integer.compare(ra.coarsePath.get(ra.coarsePath.size() - 1), rb.coarsePath.get(rb.coarsePath.size() - 1));
            if (c != 0) return c;
            return Integer.compare(ra.coarsePath.get(0), rb.coarsePath.get(0));
        });

        for (int ni = 0; ni < sortedNets.size(); ni++) {
            int riverBodyId = bodyOffset + ni;
            RawSeg root = byTemp.get(sortedNets.get(ni).getKey());
            List<Integer> segIds = new ArrayList<>();
            for (RawSeg member : sortedNets.get(ni).getValue()) {
                member.riverBodyId = riverBodyId;
                segIds.add(member.segmentId);
            }
            segIds.sort(Integer::compareTo);
            bodies.add(new WaterBodyRecord(
                riverBodyId, WaterBodyKind.RIVER, -1,
                WorldHydrologyField.SEA_LEVEL, WorldHydrologyField.MIN_TERRAIN_Y, 0,
                0, 0, 0, 0, 0, root.targetSinkId, root.segmentId,
                List.of(), List.copyOf(segIds)
            ));
        }
        // Keep gridW referenced cleanly
        assert gridW > 0;
    }

    private static List<RawSeg> orderMainstemsFirst(List<RawSeg> segs) {
        Map<Integer, RawSeg> byTemp = new HashMap<>();
        for (RawSeg s : segs) byTemp.put(s.tempId, s);
        List<RawSeg> out = new ArrayList<>(segs);
        out.sort((a, b) -> {
            int da = depthToRoot(a, byTemp);
            int db = depthToRoot(b, byTemp);
            if (da != db) return Integer.compare(da, db);
            int c = Double.compare(b.maxRunoff, a.maxRunoff);
            return (c != 0) ? c : Integer.compare(a.segmentId, b.segmentId);
        });
        return out;
    }

    private static int depthToRoot(RawSeg s, Map<Integer, RawSeg> byTemp) {
        int d = 0;
        RawSeg cur = s;
        while (cur.parentTempId >= 0 && byTemp.containsKey(cur.parentTempId) && d < 1024) {
            cur = byTemp.get(cur.parentTempId);
            d++;
        }
        return d;
    }

    private static boolean realizeSegment(
        RawSeg seg, Map<Integer, RawSeg> segByTemp,
        int ww, int wd, int step, int gridW, int gridD,
        float[] baseY, float[] routeFilledY, int[] acceptedBodyId, byte[] coarseOwnership,
        RoutingResult routing, WaterBlockBucket[] ownershipBuckets, int bucketW,
        List<WaterBodyRecord> pass2Bodies, Map<Integer, SpillwayTraceRecord> traceByComp,
        BlockHeightSampler sampler, LongObjMap<BlockWrite> mergedOverlay, LongSet oceanSillKeys,
        Pass4Scratch scratch
    ) {
        // 1. Build exact corridor(S) from Voronoi tiles of P(S) + spillwayBlocks + diagonal single-side edge strips
        LongSet corridor = scratch.corridor;
        corridor.clear();
        for (int u : seg.coarsePath) {
            addTileBlocks(u, step, gridW, gridD, ww, wd, corridor);
        }
        // Track deterministic side-tile bridge waypoint for each diagonal step u -> v (keyed by index i in coarsePath)
        Map<Integer, double[]> diagWaypoints = new HashMap<>();
        byte unownedOrd = (byte) CoarseCellOwnership.UNOWNED.ordinal();
        for (int i = 0; i + 1 < seg.coarsePath.size(); i++) {
            int u = seg.coarsePath.get(i), v = seg.coarsePath.get(i + 1);
            int ux = u % gridW, uz = u / gridW, vx = v % gridW, vz = v / gridW;
            int dx = vx - ux, dz = vz - uz;
            if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                int s1x = ux + dx, s1z = uz;
                int s2x = ux, s2z = uz + dz;
                int s1 = s1z * gridW + s1x;
                int s2 = s2z * gridW + s2x;
                boolean ok1 = s1x >= 0 && s1x < gridW && s1z >= 0 && s1z < gridD
                    && coarseOwnership[s1] == unownedOrd
                    && routing.cellSinkId()[s1] == seg.targetSinkId;
                boolean ok2 = s2x >= 0 && s2x < gridW && s2z >= 0 && s2z < gridD
                    && coarseOwnership[s2] == unownedOrd
                    && routing.cellSinkId()[s2] == seg.targetSinkId;
                if (ok1 && ok2) {
                    // Task B: both orthogonal side cells belong to the same UNOWNED watershed; widen the diagonal
                    // quadrant cleanly so smooth Catmull-Rom (tau=1.0) curves naturally without tau=0.0 dog-legs.
                    addTileBlocks(s1, step, gridW, gridD, ww, wd, corridor);
                    addTileBlocks(s2, step, gridW, gridD, ww, wd, corridor);
                } else if (ok1 || ok2) {
                    int chosen = ok1 ? s1 : s2;
                    // Single valid side cell: keep minimal 1-block-wide edge strip adjoining the shared corner
                    int sx = chosen % gridW, sz = chosen / gridW;
                    int x0 = WorldHydrologyField.tileMin(sx, step);
                    int x1 = WorldHydrologyField.tileMax(sx, step, gridW, ww);
                    int z0 = WorldHydrologyField.tileMin(sz, step);
                    int z1 = WorldHydrologyField.tileMax(sz, step, gridD, wd);
                    int cornerX = (chosen == s1) ? ((dx > 0) ? x0 : x1) : ((dx > 0) ? x1 : x0);
                    int cornerZ = (chosen == s1) ? ((dz > 0) ? z1 : z0) : ((dz > 0) ? z0 : z1);
                    for (int wx = x0; wx <= x1; wx++) corridor.add(WorldHydrologyField.packCoord(wx, cornerZ));
                    for (int wz = z0; wz <= z1; wz++) corridor.add(WorldHydrologyField.packCoord(cornerX, wz));
                    diagWaypoints.put(u, new double[]{cornerX + 0.5, cornerZ + 0.5});
                }
                // Note: if !ok1 && !ok2 (1-diagonal watershed pinch), add ZERO foreign blocks!
            }
        }

        List<double[]> ctrlPts = new ArrayList<>();
        List<double[]> fallbackCtrlPts = new ArrayList<>();
        if (seg.spillwayCompId >= 0) {
            SpillwayTraceRecord tr = traceByComp.get(seg.spillwayCompId);
            List<Long> sp = tr.blockPath();
            for (int i = 1; i < sp.size(); i++) {
                corridor.add(sp.get(i));
                double[] pt = new double[]{
                    WorldHydrologyField.unpackX(sp.get(i)) + 0.5,
                    WorldHydrologyField.unpackZ(sp.get(i)) + 0.5
                };
                ctrlPts.add(pt);
                fallbackCtrlPts.add(pt);
            }
        }
        for (int i = 0; i < seg.coarsePath.size(); i++) {
            int u = seg.coarsePath.get(i);
            int ix = u % gridW, iz = u / gridW;
            int x0 = WorldHydrologyField.tileMin(ix, step);
            int x1 = WorldHydrologyField.tileMax(ix, step, gridW, ww);
            int z0 = WorldHydrologyField.tileMin(iz, step);
            int z1 = WorldHydrologyField.tileMax(iz, step, gridD, wd);
            double cx = (x0 + x1) * 0.5 + 0.5;
            double cz = (z0 + z1) * 0.5 + 0.5;
            if (ctrlPts.isEmpty() || LongPrimCollections.dist(cx - ctrlPts.get(ctrlPts.size() - 1)[0],
                    cz - ctrlPts.get(ctrlPts.size() - 1)[1]) >= 1.0) {
                double[] pt = new double[]{cx, cz};
                ctrlPts.add(pt);
                fallbackCtrlPts.add(pt);
            }
            if (i + 1 < seg.coarsePath.size()) {
                double[] wp = diagWaypoints.get(u);
                if (wp != null) {
                    fallbackCtrlPts.add(wp);
                }
            }
        }

        // Append nearest mouth-body claimed block inside mouthSinkCell (handles PARTIALLY_OWNED shoreline tiles
        // and rivers draining into a draining lake whose bodyId != ultimate sinkRec.bodyId!)
        SinkRecord sinkRec = currentSinkFor(routing, seg.targetSinkId);
        int mouthBodyId = (seg.entersSinkDirect && seg.mouthSinkCell >= 0 && acceptedBodyId[seg.mouthSinkCell] >= 0)
            ? acceptedBodyId[seg.mouthSinkCell]
            : sinkRec.bodyId();
        if (seg.entersSinkDirect && seg.mouthSinkCell >= 0) {
            addTileBlocks(seg.mouthSinkCell, step, gridW, gridD, ww, wd, corridor);
            double refX = ctrlPts.isEmpty() ? 0.0 : ctrlPts.get(ctrlPts.size() - 1)[0];
            double refZ = ctrlPts.isEmpty() ? 0.0 : ctrlPts.get(ctrlPts.size() - 1)[1];
            int mix = seg.mouthSinkCell % gridW, miz = seg.mouthSinkCell / gridW;
            int mx0 = WorldHydrologyField.tileMin(mix, step);
            int mx1 = WorldHydrologyField.tileMax(mix, step, gridW, ww);
            int mz0 = WorldHydrologyField.tileMin(miz, step);
            int mz1 = WorldHydrologyField.tileMax(miz, step, gridD, wd);
            int bestMx = -1, bestMz = -1;
            double bestMd = Double.POSITIVE_INFINITY;
            for (int wz = mz0; wz <= mz1; wz++) {
                for (int wx = mx0; wx <= mx1; wx++) {
                    if (lookupOwner(ownershipBuckets, bucketW, wx, wz) != mouthBodyId) continue;
                    double d = LongPrimCollections.dist((wx + 0.5) - refX, (wz + 0.5) - refZ);
                    if (d < bestMd) {
                        bestMd = d;
                        bestMx = wx;
                        bestMz = wz;
                    }
                }
            }
            if (bestMx < 0) return false;
            double[] mpt = new double[]{bestMx + 0.5, bestMz + 0.5};
            if (ctrlPts.isEmpty() || LongPrimCollections.dist(mpt[0] - ctrlPts.get(ctrlPts.size() - 1)[0],
                    mpt[1] - ctrlPts.get(ctrlPts.size() - 1)[1]) >= 1.0) {
                ctrlPts.add(mpt);
                fallbackCtrlPts.add(mpt);
            }
        }

        // If tributary joins a parent segment, snap end cleanly to nearest parent centerline block
        int joinParentY = Integer.MIN_VALUE;
        if (seg.parentTempId >= 0) {
            RawSeg parent = segByTemp.get(seg.parentTempId);
            if (parent == null || parent.pruned || parent.centerlineBlocks.isEmpty()) return false;
            double endX = ctrlPts.get(ctrlPts.size() - 1)[0];
            double endZ = ctrlPts.get(ctrlPts.size() - 1)[1];
            int bestIdx = -1;
            double bestD = Double.POSITIVE_INFINITY;
            for (int i = 0; i < parent.centerlineBlocks.size(); i++) {
                long bk = parent.centerlineBlocks.get(i);
                int bx = WorldHydrologyField.unpackX(bk), bz = WorldHydrologyField.unpackZ(bk);
                double dist = LongPrimCollections.dist(bx + 0.5 - endX, bz + 0.5 - endZ);
                if (dist < bestD) {
                    bestD = dist;
                    bestIdx = i;
                }
            }
            if (bestIdx < 0) return false;
            long jKey = parent.centerlineBlocks.get(bestIdx);
            joinParentY = parent.centerlineWaterY.get(bestIdx);
            int jx = WorldHydrologyField.unpackX(jKey), jz = WorldHydrologyField.unpackZ(jKey);
            ctrlPts.set(ctrlPts.size() - 1, new double[]{jx + 0.5, jz + 0.5});
            fallbackCtrlPts.set(fallbackCtrlPts.size() - 1, new double[]{jx + 0.5, jz + 0.5});
            corridor.add(jKey);
        }

        if (ctrlPts.size() < 2) return false;

        // 2. Adaptive tension Catmull-Rom constrained strictly to corridor(S)
        int allowedSinkBody = seg.entersSinkDirect ? mouthBodyId : -1;
        LongList centerline = null;
        for (double tau : TENSIONS) {
            if (buildSupercoverCenterline(ctrlPts, tau, corridor, ww, wd,
                ownershipBuckets, bucketW, seg, mergedOverlay, oceanSillKeys, allowedSinkBody, scratch.candCenterline)
                && scratch.candCenterline.size() >= 2) {
                centerline = scratch.candCenterline;
                break;
            }
        }
        // Final deterministic corridor-only fallback with diagonal corner waypoints (tau=0.0)
        if (centerline == null && fallbackCtrlPts.size() > ctrlPts.size()) {
            if (buildSupercoverCenterline(fallbackCtrlPts, 0.0, corridor, ww, wd,
                ownershipBuckets, bucketW, seg, mergedOverlay, oceanSillKeys, allowedSinkBody, scratch.candCenterline)
                && scratch.candCenterline.size() >= 2) {
                centerline = scratch.candCenterline;
            }
        }
        if (centerline == null) return false; // Even tau=0.0 failed -> NEVER cross a divide!

        // Trim direct sink-entering segment right before its target mouth body's claimed footprint
        if (seg.entersSinkDirect) {
            int firstSinkIdx = -1;
            for (int i = 0; i < centerline.size(); i++) {
                long bk = centerline.get(i);
                int bx = WorldHydrologyField.unpackX(bk), bz = WorldHydrologyField.unpackZ(bk);
                if (lookupOwner(ownershipBuckets, bucketW, bx, bz) == mouthBodyId) {
                    firstSinkIdx = i;
                    break;
                }
            }
            if (firstSinkIdx == 0) return false;
            if (firstSinkIdx > 0) {
                centerline.truncate(firstSinkIdx);
            }
            long endKey = centerline.get(centerline.size() - 1);
            int ex = WorldHydrologyField.unpackX(endKey), ez = WorldHydrologyField.unpackZ(endKey);
            if (!isAdjToBody(ex, ez, ww, wd, ownershipBuckets, bucketW, mouthBodyId)) {
                return false;
            }
        }

        // Trim tributary tail at the FIRST centerline block that is 4-adjacent to parent (avoids running parallel
        // alongside an upstream higher parent step before dropping into a lower downstream block).
        if (seg.parentTempId >= 0) {
            RawSeg parent = segByTemp.get(seg.parentTempId);
            int joinIdx = -1;
            int adjParentY = -1;
            for (int i = 0; i < centerline.size(); i++) {
                long bk = centerline.get(i);
                if (parent.blockWaterY.containsKey(bk)) break;
                int bx = WorldHydrologyField.unpackX(bk), bz = WorldHydrologyField.unpackZ(bk);
                int maxPy = -1;
                for (int d = 0; d < 4; d++) {
                    long nk = WorldHydrologyField.packCoord(bx + DX4[d], bz + DZ4[d]);
                    int py = parent.blockWaterY.getOrDefault(nk, Integer.MIN_VALUE);
                    if (py != Integer.MIN_VALUE && py > maxPy) {
                        maxPy = py;
                    }
                }
                if (maxPy >= 0) {
                    joinIdx = i;
                    adjParentY = maxPy;
                    break;
                }
            }
            if (joinIdx < 0) return false;
            joinParentY = adjParentY;
            centerline.truncate(joinIdx + 1);
        }

        // Determine floor water surface elevation (use actual receiving mouthBodyId for draining lakes!)
        int mouthWaterY = (mouthBodyId == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID)
            ? WorldHydrologyField.SEA_LEVEL
            : pass2Bodies.get(mouthBodyId).waterSurfaceY();
        int floorY = (seg.parentTempId >= 0) ? Math.max(mouthWaterY, joinParentY) : mouthWaterY;

        // 3. Monotone vertical profile (NO splines on waterY!)
        int m = centerline.size();
        int[] intY = new int[m];
        int firstX = WorldHydrologyField.unpackX(centerline.get(0));
        int firstZ = WorldHydrologyField.unpackZ(centerline.get(0));
        int raw0 = (seg.spillwayCompId >= 0)
            ? seg.headCapY
            : Math.min(sampler.sampleBaseYInt(firstX, firstZ),
                (int) Math.floor(routeFilledY[WorldHydrologyField.coarseIndex(firstZ, step, gridD) * gridW
                    + WorldHydrologyField.coarseIndex(firstX, step, gridW)]));
        intY[0] = Math.min(seg.headCapY, Math.max(floorY, raw0));
        for (int i = 1; i < m; i++) {
            int px = WorldHydrologyField.unpackX(centerline.get(i));
            int pz = WorldHydrologyField.unpackZ(centerline.get(i));
            int raw = Math.min(sampler.sampleBaseYInt(px, pz),
                (int) Math.floor(routeFilledY[WorldHydrologyField.coarseIndex(pz, step, gridD) * gridW
                    + WorldHydrologyField.coarseIndex(px, step, gridW)]));
            intY[i] = Math.max(floorY, Math.min(raw, intY[i - 1]));
        }

        // Ensure spillway connector starts at exact W on sill block(s)
        if (seg.spillwayCompId >= 0) {
            SpillwayTraceRecord tr = traceByComp.get(seg.spillwayCompId);
            int sillLen = Math.min(m, tr.blockPath().size() - 1);
            for (int i = 0; i < sillLen; i++) {
                intY[i] = Math.max(floorY, seg.headCapY);
            }
            for (int i = sillLen; i < m; i++) {
                intY[i] = Math.min(intY[i], intY[i - 1]);
            }
        }

        // 4. Case C pre-adjustment: lower waterY monotonically where exposed neighbor drops > MAX_LEVEE_RAISE
        for (int i = 0; i < m; i++) {
            int px = WorldHydrologyField.unpackX(centerline.get(i));
            int pz = WorldHydrologyField.unpackZ(centerline.get(i));
            int minAllow = floorY;
            for (int d = 0; d < 4; d++) {
                int nx = px + DX4[d], nz = pz + DZ4[d];
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) return false;
                if (lookupOwner(ownershipBuckets, bucketW, nx, nz) != -1) continue;
                int ny = sampler.sampleBaseYInt(nx, nz);
                if (intY[i] - ny > MAX_LEVEE_RAISE) {
                    int cap = ny + MAX_LEVEE_RAISE;
                    if (cap < minAllow) return false; // cannot satisfy Case C without floating aqueduct!
                    intY[i] = cap;
                }
            }
        }
        // Re-enforce monotonicity after Case C lowering
        for (int i = 1; i < m; i++) {
            intY[i] = Math.min(intY[i], intY[i - 1]);
            if (intY[i] < floorY) return false;
        }
        // Verify spillway sill stays <= headCapY
        if (seg.spillwayCompId >= 0 && intY[0] < seg.headCapY) {
            return false; // lowering severed the sill head!
        }

        // 5. Commit centerline wetted blocks (width = 1 core; optional clipped disk dilation for rivers)
        double halfWidth = seg.isSpillwayConnector
            ? 0.0
            : Math.clamp(1.0 + 0.55 * Math.sqrt(Math.max(0.0, seg.maxRunoff - STREAM_THRESHOLD)), 1.0, 4.0);
        int centerDepth = seg.isSpillwayConnector
            ? 1
            : Math.clamp((int) Math.round(1.0 + 0.35 * Math.sqrt(Math.max(0.0, seg.maxRunoff - STREAM_THRESHOLD))), 1, 4);

        LongIntMap stagedWaterY = new LongIntMap(Math.max(32, m * 2));
        LongIntMap stagedBedY = new LongIntMap(Math.max(32, m * 2));
        for (int i = 0; i < m; i++) {
            long bk = centerline.get(i);
            int px = WorldHydrologyField.unpackX(bk), pz = WorldHydrologyField.unpackZ(bk);
            int wy = intY[i];
            int by = Math.max(WorldHydrologyField.MIN_TERRAIN_Y, Math.min(wy - 1, sampler.sampleBaseYInt(px, pz) - centerDepth));
            stagedWaterY.put(bk, wy);
            stagedBedY.put(bk, by);
        }

        // Task B: Keep corridor(S) strictly for centerline safety, while allowing width dilation into any
        // UNOWNED block belonging to the same watershedSinkId — preserving every body/network/levee/parent guard.
        if (halfWidth > 0.0) {
            int rInt = (int) Math.ceil(halfWidth);
            for (int i = 0; i < m; i++) {
                long ck = centerline.get(i);
                int cx = WorldHydrologyField.unpackX(ck), cz = WorldHydrologyField.unpackZ(ck);
                int wy = intY[i];
                for (int oz = -rInt; oz <= rInt; oz++) {
                    for (int ox = -rInt; ox <= rInt; ox++) {
                        if (ox == 0 && oz == 0) continue;
                        double dist = LongPrimCollections.dist(ox, oz);
                        if (dist > halfWidth) continue;
                        int bx = cx + ox, bz = cz + oz;
                        if (bx < 1 || bx >= ww - 1 || bz < 1 || bz >= wd - 1) continue;
                        long bk = WorldHydrologyField.packCoord(bx, bz);
                        if (stagedWaterY.containsKey(bk)) continue;
                        int bcx = WorldHydrologyField.coarseIndex(bx, step, gridW);
                        int bcz = WorldHydrologyField.coarseIndex(bz, step, gridD);
                        int bCell = bcz * gridW + bcx;
                        if (coarseOwnership[bCell] != unownedOrd || routing.cellSinkId()[bCell] != seg.targetSinkId) continue;
                        if (lookupOwner(ownershipBuckets, bucketW, bx, bz) != -1) continue;
                        if (oceanSillKeys.contains(bk)) continue;
                        BlockWrite ex = mergedOverlay.get(bk);
                        if (ex != null && (ex.flags() & FLAG_CORE) != 0 && ex.bodyId() != seg.riverBodyId) continue;
                        // Keep dilated bank inside MAX_LEVEE_RAISE, separate from unrelated networks, and non-inverted vs parent
                        boolean safe = true;
                        for (int d = 0; d < 4; d++) {
                            int nx = bx + DX4[d], nz = bz + DZ4[d];
                            long nk = WorldHydrologyField.packCoord(nx, nz);
                            int no = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                            if (no != -1 && (!seg.entersSinkDirect || no != mouthBodyId)) {
                                safe = false;
                                break;
                            }
                            BlockWrite ne = mergedOverlay.get(nk);
                            if (ne != null && (ne.flags() & FLAG_CORE) != 0 && ne.bodyId() != seg.riverBodyId) {
                                safe = false;
                                break;
                            }
                            if (no == -1 && wy - sampler.sampleBaseYInt(nx, nz) > MAX_LEVEE_RAISE) {
                                safe = false;
                                break;
                            }
                            if (seg.parentTempId >= 0) {
                                RawSeg parent = segByTemp.get(seg.parentTempId);
                                int py = parent.blockWaterY.getOrDefault(nk, Integer.MIN_VALUE);
                                if (py != Integer.MIN_VALUE && wy < py) {
                                    safe = false;
                                    break;
                                }
                            }
                        }
                        if (!safe) continue;
                        double t = 1.0 - dist / halfWidth;
                        int depth = (int) Math.max(1, Math.round(1.0 + (centerDepth - 1) * t * t * (3.0 - 2.0 * t)));
                        int bedY = Math.max(WorldHydrologyField.MIN_TERRAIN_Y, Math.min(wy - 1, sampler.sampleBaseYInt(bx, bz) - depth));
                        stagedWaterY.put(bk, wy);
                        stagedBedY.put(bk, bedY);
                    }
                }
            }
            // Drop any dilated side pocket cut off from the centerline by a curved shoreline/body (keeps segment 4-connected!)
            LongSet reachable = scratch.reachable;
            reachable.clear();
            LongList rq = scratch.bfsQueue;
            rq.clear();
            long rootKey = centerline.get(0);
            reachable.add(rootKey);
            rq.add(rootKey);
            int qHead = 0;
            while (qHead < rq.size()) {
                long cur = rq.get(qHead++);
                int cx = WorldHydrologyField.unpackX(cur), cz = WorldHydrologyField.unpackZ(cur);
                for (int d = 0; d < 4; d++) {
                    long nk = WorldHydrologyField.packCoord(cx + DX4[d], cz + DZ4[d]);
                    if (stagedWaterY.containsKey(nk) && reachable.add(nk)) {
                        rq.add(nk);
                    }
                }
            }
            if (reachable.size() < stagedWaterY.size()) {
                stagedWaterY.retainOnly(reachable);
                stagedBedY.retainOnly(reachable);
            }
        }

        // Verify direct mouth contact when entering a lake/ocean
        if (seg.entersSinkDirect) {
            long endKey = centerline.get(m - 1);
            int ex = WorldHydrologyField.unpackX(endKey), ez = WorldHydrologyField.unpackZ(endKey);
            boolean adjSink = false;
            for (int d = 0; d < 4; d++) {
                int nx = ex + DX4[d], nz = ez + DZ4[d];
                if (nx >= 0 && nx < ww && nz >= 0 && nz < wd
                        && lookupOwner(ownershipBuckets, bucketW, nx, nz) == mouthBodyId) {
                    adjSink = true;
                    break;
                }
            }
            if (!adjSink) return false;
        }

        // Check 4 & 5: verify no centerline block of a tributary sits below an adjacent parent block
        if (seg.parentTempId >= 0) {
            RawSeg parent = segByTemp.get(seg.parentTempId);
            int sep = stagedWaterY.epoch;
            for (int i = 0; i < stagedWaterY.keys.length; i++) {
                if (stagedWaterY.stamp[i] != sep) continue;
                long bk = stagedWaterY.keys[i];
                int wy = stagedWaterY.vals[i];
                int px = WorldHydrologyField.unpackX(bk), pz = WorldHydrologyField.unpackZ(bk);
                for (int d = 0; d < 4; d++) {
                    int py = parent.blockWaterY.getOrDefault(WorldHydrologyField.packCoord(px + DX4[d], pz + DZ4[d]), Integer.MIN_VALUE);
                    if (py != Integer.MIN_VALUE && wy < py) return false;
                }
            }
        }

        // Verify & write into mergedOverlay with strict single-network overlap precedence
        LongObjMap<BlockWrite> writes = scratch.writes;
        writes.clear();
        int sep = stagedWaterY.epoch;
        for (int i = 0; i < stagedWaterY.keys.length; i++) {
            if (stagedWaterY.stamp[i] != sep) continue;
            long bk = stagedWaterY.keys[i];
            int wy = stagedWaterY.vals[i];
            int by = stagedBedY.getOrDefault(bk, wy - 1);
            BlockWrite ex = mergedOverlay.get(bk);
            if (ex != null && (ex.flags() & FLAG_CORE) != 0) {
                if (ex.bodyId() != seg.riverBodyId) return false; // unregistered merge blocked!
                // Same network: lowest waterY wins; tie highest runoff, lowest segmentId
                if (ex.waterSurfaceY() < wy
                        || (ex.waterSurfaceY() == wy && ex.ownerRunoff() > seg.maxRunoff)
                        || (ex.waterSurfaceY() == wy && ex.ownerRunoff() == seg.maxRunoff && ex.segmentId() < seg.segmentId)) {
                    continue;
                }
            }
            writes.put(bk, new BlockWrite(
                (byte) WaterBodyKind.RIVER.ordinal(), seg.riverBodyId, seg.segmentId,
                wy, by, FLAG_CORE, seg.maxRunoff
            ));
        }

        // Stage lateral Case B levees for every exposed neighbor and diagonal bridge (primitive map avoids BlockWrite churn)
        LongIntMap bankWrites = scratch.bankWrites;
        bankWrites.clear();
        int wep = writes.epoch;
        for (int i = 0; i < writes.keys.length; i++) {
            if (writes.stamp[i] != wep) continue;
            long bk = writes.keys[i];
            int px = WorldHydrologyField.unpackX(bk), pz = WorldHydrologyField.unpackZ(bk);
            int wy = ((BlockWrite) writes.vals[i]).waterSurfaceY();
            for (int d = 0; d < 4; d++) {
                int nx = px + DX4[d], nz = pz + DZ4[d];
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) return false;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (writes.containsKey(nk) || stagedWaterY.containsKey(nk)) continue;
                BlockWrite ex = mergedOverlay.get(nk);
                if (ex != null && (ex.flags() & FLAG_CORE) != 0) {
                    if (ex.bodyId() != seg.riverBodyId) return false; // unrelated network contact!
                    continue;
                }
                int no = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                if (no != -1) {
                    if ((seg.entersSinkDirect && no == mouthBodyId)
                            || (seg.spillwayCompId >= 0 && no == pass2Bodies.get(traceByComp.get(seg.spillwayCompId).bodyId()).bodyId())) {
                        continue;
                    }
                    return false; // collides with unrelated body
                }
                int ny = sampler.sampleBaseYInt(nx, nz);
                if (ny < wy) {
                    if (wy - ny > MAX_LEVEE_RAISE) return false;
                    int prevBank = (ex != null && (ex.flags() & FLAG_BANK_MOD) != 0) ? ex.targetTerrainY() : ny;
                    int prevStaged = bankWrites.getOrDefault(nk, Integer.MIN_VALUE);
                    if (prevStaged != Integer.MIN_VALUE && prevStaged > prevBank) prevBank = prevStaged;
                    bankWrites.put(nk, Math.max(prevBank, wy));
                }
            }
            // Atomic diagonal corner-bridge check BEFORE committing to mergedOverlay (prevents late pruning holes!)
            for (int d = 4; d < 8; d++) {
                int dx = DX8[d], dz = DZ8[d];
                int nx = px + dx, nz = pz + dz;
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) continue;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (writes.containsKey(nk) || stagedWaterY.containsKey(nk)) continue;
                BlockWrite ne = mergedOverlay.get(nk);
                int no = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                boolean sameNet = (ne != null && (ne.flags() & FLAG_CORE) != 0 && ne.bodyId() == seg.riverBodyId);
                if (sameNet || no >= 0) continue;
                int ny = (ne != null && (ne.flags() & FLAG_BANK_MOD) != 0) ? ne.targetTerrainY() : sampler.sampleBaseYInt(nx, nz);
                if (ny >= wy) continue;
                for (int b = 0; b < 2; b++) {
                    int bx = (b == 0) ? px + dx : px;
                    int bz = (b == 0) ? pz : pz + dz;
                    long bk2 = WorldHydrologyField.packCoord(bx, bz);
                    if (writes.containsKey(bk2) || stagedWaterY.containsKey(bk2)) continue;
                    BlockWrite be = mergedOverlay.get(bk2);
                    if (be != null && (be.flags() & FLAG_CORE) != 0) continue;
                    if (lookupOwner(ownershipBuckets, bucketW, bx, bz) != -1) continue;
                    int prevBank = (be != null && (be.flags() & FLAG_BANK_MOD) != 0) ? be.targetTerrainY() : sampler.sampleBaseYInt(bx, bz);
                    int prevStaged = bankWrites.getOrDefault(bk2, Integer.MIN_VALUE);
                    if (prevStaged != Integer.MIN_VALUE && prevStaged > prevBank) prevBank = prevStaged;
                    if (prevBank < wy) {
                        if (wy - sampler.sampleBaseYInt(bx, bz) > MAX_LEVEE_RAISE) return false;
                        bankWrites.put(bk2, Math.max(prevBank, wy));
                    }
                }
            }
        }

        // Apply writes atomically to mergedOverlay and store segment geometry
        mergedOverlay.putAll(writes);
        int bep = bankWrites.epoch;
        for (int i = 0; i < bankWrites.keys.length; i++) {
            if (bankWrites.stamp[i] != bep) continue;
            mergedOverlay.put(bankWrites.keys[i], new BlockWrite(
                (byte) WaterBodyKind.NONE.ordinal(), -1, -1,
                WorldHydrologyField.RawWaterQuery.NO_WATER, bankWrites.vals[i], FLAG_BANK_MOD, 0.0
            ));
        }
        seg.centerlineBlocks = new LongList(m);
        seg.centerlineWaterY = new IntList(m);
        for (int i = 0; i < m; i++) {
            seg.centerlineBlocks.add(centerline.get(i));
            seg.centerlineWaterY.add(intY[i]);
        }
        seg.blockWaterY = stagedWaterY;
        seg.blockBedY = stagedBedY;
        seg.minWaterY = intY[m - 1];
        seg.maxWaterY = intY[0];
        return true;
    }

    private static SinkRecord currentSinkFor(RoutingResult routing, int sinkId) {
        return routing.sinks().get(sinkId);
    }

    private static void addTileBlocks(int cellIdx, int step, int gridW, int gridD, int ww, int wd, LongSet out) {
        int ix = cellIdx % gridW, iz = cellIdx / gridW;
        int x0 = WorldHydrologyField.tileMin(ix, step);
        int x1 = WorldHydrologyField.tileMax(ix, step, gridW, ww);
        int z0 = WorldHydrologyField.tileMin(iz, step);
        int z1 = WorldHydrologyField.tileMax(iz, step, gridD, wd);
        for (int wz = z0; wz <= z1; wz++) {
            for (int wx = x0; wx <= x1; wx++) {
                out.add(WorldHydrologyField.packCoord(wx, wz));
            }
        }
    }

    private static boolean isAdjToBody(int x, int z, int ww, int wd, WaterBlockBucket[] buckets, int bucketW, int bodyId) {
        for (int d = 0; d < 4; d++) {
            int nx = x + DX4[d], nz = z + DZ4[d];
            if (nx >= 0 && nx < ww && nz >= 0 && nz < wd && lookupOwner(buckets, bucketW, nx, nz) == bodyId) {
                return true;
            }
        }
        return false;
    }

    private static boolean buildSupercoverCenterline(
        List<double[]> ctrl, double tau, LongSet corridor, int ww, int wd,
        WaterBlockBucket[] ownershipBuckets, int bucketW,
        RawSeg seg, LongObjMap<BlockWrite> existingOverlay, LongSet oceanSillKeys,
        int allowedSinkBody, LongList out
    ) {
        out.clear();
        int n = ctrl.size();
        for (int i = 0; i < n - 1; i++) {
            double[] p0 = ctrl.get(Math.max(0, i - 1));
            double[] p1 = ctrl.get(i);
            double[] p2 = ctrl.get(i + 1);
            double[] p3 = ctrl.get(Math.min(n - 1, i + 2));

            double spanLen = LongPrimCollections.dist(p2[0] - p1[0], p2[1] - p1[1]);
            int steps = Math.max(2, (int) Math.ceil(spanLen * 2.5));
            for (int s = (i == 0 ? 0 : 1); s <= steps; s++) {
                double t = (double) s / steps;
                double x, z;
                if (tau == 0.0 || n == 2) {
                    x = p1[0] + (p2[0] - p1[0]) * t;
                    z = p1[1] + (p2[1] - p1[1]) * t;
                } else {
                    double t2 = t * t, t3 = t2 * t;
                    double m1x = tau * 0.5 * (p2[0] - p0[0]);
                    double m1z = tau * 0.5 * (p2[1] - p0[1]);
                    double m2x = tau * 0.5 * (p3[0] - p1[0]);
                    double m2z = tau * 0.5 * (p3[1] - p1[1]);
                    x = (2 * t3 - 3 * t2 + 1) * p1[0] + (t3 - 2 * t2 + t) * m1x
                        + (-2 * t3 + 3 * t2) * p2[0] + (t3 - t2) * m2x;
                    z = (2 * t3 - 3 * t2 + 1) * p1[1] + (t3 - 2 * t2 + t) * m1z
                        + (-2 * t3 + 3 * t2) * p2[1] + (t3 - t2) * m2z;
                }
                int bx = Math.clamp((int) Math.floor(x), 0, ww - 1);
                int bz = Math.clamp((int) Math.floor(z), 0, wd - 1);
                long key = WorldHydrologyField.packCoord(bx, bz);
                if (!isAllowedCenterBlock(key, bx, bz, corridor, ownershipBuckets, bucketW, seg, existingOverlay, oceanSillKeys, allowedSinkBody)) {
                    return false;
                }
                if (out.isEmpty()) {
                    out.add(key);
                } else {
                    long prev = out.get(out.size() - 1);
                    if (prev == key) continue;
                    int px = WorldHydrologyField.unpackX(prev), pz = WorldHydrologyField.unpackZ(prev);
                    if (!append4ConnectedBridge(px, pz, bx, bz, x, z, corridor, ownershipBuckets, bucketW, seg, existingOverlay, oceanSillKeys, allowedSinkBody, out)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean append4ConnectedBridge(
        int px, int pz, int bx, int bz, double tx, double tz, LongSet corridor,
        WaterBlockBucket[] buckets, int bucketW, RawSeg seg,
        LongObjMap<BlockWrite> existingOverlay, LongSet oceanSillKeys,
        int allowedSinkBody, LongList out
    ) {
        int cx = px, cz = pz;
        int guard = 0;
        while ((cx != bx || cz != bz) && guard++ < 256) {
            int dx = Integer.compare(bx, cx);
            int dz = Integer.compare(bz, cz);
            int nx, nz;
            if (dx != 0 && dz != 0) {
                long k1 = WorldHydrologyField.packCoord(cx + dx, cz);
                long k2 = WorldHydrologyField.packCoord(cx, cz + dz);
                boolean ok1 = isAllowedCenterBlock(k1, cx + dx, cz, corridor, buckets, bucketW, seg, existingOverlay, oceanSillKeys, allowedSinkBody);
                boolean ok2 = isAllowedCenterBlock(k2, cx, cz + dz, corridor, buckets, bucketW, seg, existingOverlay, oceanSillKeys, allowedSinkBody);
                if (!ok1 && !ok2) return false;
                if (ok1 && ok2) {
                    double d1 = LongPrimCollections.dist((cx + dx + 0.5) - tx, (cz + 0.5) - tz);
                    double d2 = LongPrimCollections.dist((cx + 0.5) - tx, (cz + dz + 0.5) - tz);
                    if (d1 < d2 || (d1 == d2 && (cz < cz + dz || (cz == cz + dz && cx + dx <= cx)))) {
                        nx = cx + dx; nz = cz;
                    } else {
                        nx = cx; nz = cz + dz;
                    }
                } else if (ok1) {
                    nx = cx + dx; nz = cz;
                } else {
                    nx = cx; nz = cz + dz;
                }
            } else {
                nx = cx + dx;
                nz = cz + dz;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (!isAllowedCenterBlock(nk, nx, nz, corridor, buckets, bucketW, seg, existingOverlay, oceanSillKeys, allowedSinkBody)) {
                    return false;
                }
            }
            out.add(WorldHydrologyField.packCoord(nx, nz));
            cx = nx;
            cz = nz;
        }
        return cx == bx && cz == bz;
    }

    private static boolean isAllowedCenterBlock(
        long key, int bx, int bz, LongSet corridor,
        WaterBlockBucket[] buckets, int bucketW, RawSeg seg,
        LongObjMap<BlockWrite> existingOverlay, LongSet oceanSillKeys, int allowedSinkBody
    ) {
        if (!corridor.contains(key)) return false;
        int owner = lookupOwner(buckets, bucketW, bx, bz);
        if (owner != -1 && owner != allowedSinkBody) return false;
        if (oceanSillKeys.contains(key)) return false;
        BlockWrite ex = existingOverlay.get(key);
        if (ex != null && (ex.flags() & FLAG_CORE) != 0 && ex.bodyId() != seg.riverBodyId) {
            return false;
        }
        return true;
    }

    private static void sealMergedWalls(
        List<RawSeg> segs, int ww, int wd,
        WaterBlockBucket[] ownershipBuckets, int bucketW, List<WaterBodyRecord> pass2Bodies,
        BlockHeightSampler sampler, LongObjMap<BlockWrite> mergedOverlay,
        Set<Integer> failedBatch
    ) {
        // Seal diagonal corner bridges across the finalized merged river/spillway mask
        LongIntMap bankAdds = new LongIntMap(512);
        int mep = mergedOverlay.epoch;
        for (int i = 0; i < mergedOverlay.keys.length; i++) {
            if (mergedOverlay.stamp[i] != mep) continue;
            long eKey = mergedOverlay.keys[i];
            BlockWrite bw = (BlockWrite) mergedOverlay.vals[i];
            if ((bw.flags() & FLAG_CORE) == 0 || bw.kindOrd() != (byte) WaterBodyKind.RIVER.ordinal()) continue;
            int px = WorldHydrologyField.unpackX(eKey);
            int pz = WorldHydrologyField.unpackZ(eKey);
            int wy = bw.waterSurfaceY();

            for (int d = 4; d < 8; d++) {
                int dx = DX8[d], dz = DZ8[d];
                int nx = px + dx, nz = pz + dz;
                if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) continue;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                BlockWrite ne = mergedOverlay.get(nk);
                int no = lookupOwner(ownershipBuckets, bucketW, nx, nz);
                boolean sameNet = (ne != null && (ne.flags() & FLAG_CORE) != 0 && ne.bodyId() == bw.bodyId());
                if (sameNet || no >= 0) continue; // handled as interior/body contact
                int ny = (ne != null && (ne.flags() & FLAG_BANK_MOD) != 0) ? ne.targetTerrainY() : sampler.sampleBaseYInt(nx, nz);
                if (ny >= wy) continue;
                // Exposed low diagonal -> enforce both cardinal bridges solid >= wy!
                for (int b = 0; b < 2; b++) {
                    int bx = (b == 0) ? px + dx : px;
                    int bz = (b == 0) ? pz : pz + dz;
                    long bk = WorldHydrologyField.packCoord(bx, bz);
                    BlockWrite be = mergedOverlay.get(bk);
                    if (be != null && (be.flags() & FLAG_CORE) != 0) continue; // wetted bridge seals via cardinal adjacency
                    if (lookupOwner(ownershipBuckets, bucketW, bx, bz) != -1) continue;
                    int by = (be != null && (be.flags() & FLAG_BANK_MOD) != 0) ? be.targetTerrainY() : sampler.sampleBaseYInt(bx, bz);
                    if (by < wy) {
                        if (wy - by <= MAX_LEVEE_RAISE) {
                            int prevAdd = bankAdds.getOrDefault(bk, Integer.MIN_VALUE);
                            int target = (prevAdd != Integer.MIN_VALUE && prevAdd > wy) ? prevAdd : wy;
                            bankAdds.put(bk, target);
                        } else {
                            // Find owning segment and fail/prune it + cascade descendants
                            Set<Integer> toPrune = new HashSet<>();
                            for (RawSeg s : segs) {
                                if (s.segmentId == bw.segmentId()) toPrune.add(s.tempId);
                            }
                            boolean changed = true;
                            while (changed) {
                                changed = false;
                                for (RawSeg s : segs) {
                                    if (!toPrune.contains(s.tempId) && toPrune.contains(s.parentTempId)) {
                                        toPrune.add(s.tempId);
                                        changed = true;
                                    }
                                }
                            }
                            for (RawSeg s : segs) {
                                if (toPrune.contains(s.tempId)) {
                                    s.pruned = true;
                                    if (s.spillwayCompId >= 0) failedBatch.add(s.spillwayCompId);
                                }
                            }
                        }
                    }
                }
            }
        }
        if (failedBatch.isEmpty()) {
            int bep = bankAdds.epoch;
            for (int i = 0; i < bankAdds.keys.length; i++) {
                if (bankAdds.stamp[i] != bep) continue;
                mergedOverlay.put(bankAdds.keys[i], new BlockWrite(
                    (byte) WaterBodyKind.NONE.ordinal(), -1, -1,
                    WorldHydrologyField.RawWaterQuery.NO_WATER, bankAdds.vals[i], FLAG_BANK_MOD, 0.0
                ));
            }
        }
        assert pass2Bodies != null;
    }

    private static List<RiverSegment> compactAndRemapIds(
        List<RawSeg> survivors, int bodyOffset, int gridW, List<WaterBodyRecord> allBodies,
        LongObjMap<BlockWrite> mergedOverlay,
        Map<Integer, Integer> oldSegToNew, Map<Integer, Integer> oldBodyToNew,
        Map<Integer, Integer> traceBoundSeg, Map<Integer, Integer> compBoundSeg
    ) {
        // Trim allBodies back to Pass 2 bodies only
        while (allBodies.size() > bodyOffset) allBodies.remove(allBodies.size() - 1);
        if (survivors.isEmpty()) {
            // Remove any non-ocean river writes left from pruned segments
            LongObjMap<BlockWrite> kept = new LongObjMap<>(Math.max(16, mergedOverlay.size()));
            int ep = mergedOverlay.epoch;
            for (int i = 0; i < mergedOverlay.keys.length; i++) {
                if (mergedOverlay.stamp[i] != ep) continue;
                BlockWrite bw = (BlockWrite) mergedOverlay.vals[i];
                if (bw.kindOrd() != (byte) WaterBodyKind.RIVER.ordinal()) {
                    kept.put(mergedOverlay.keys[i], bw);
                }
            }
            mergedOverlay.clear();
            mergedOverlay.putAll(kept);
            return List.of();
        }

        // Re-sort surviving segments canonically
        survivors.sort(Comparator.<RawSeg>comparingInt(s -> s.targetSinkId)
            .thenComparing(Comparator.<RawSeg>comparingDouble(s -> s.maxRunoff).reversed())
            .thenComparingInt(s -> s.coarsePath.get(0))
            .thenComparingInt(s -> s.coarsePath.get(s.coarsePath.size() - 1)));
        Map<Integer, RawSeg> byTemp = new HashMap<>();
        for (RawSeg s : survivors) byTemp.put(s.tempId, s);
        for (int i = 0; i < survivors.size(); i++) {
            RawSeg s = survivors.get(i);
            oldSegToNew.put(s.segmentId, i);
            s.segmentId = i;
        }
        for (RawSeg s : survivors) {
            RawSeg p = (s.parentTempId >= 0) ? byTemp.get(s.parentTempId) : null;
            s.parentSegmentId = (p != null) ? p.segmentId : -1;
        }

        Map<Integer, List<RawSeg>> nets = new HashMap<>();
        for (RawSeg s : survivors) {
            RawSeg root = s;
            while (root.parentTempId >= 0 && byTemp.containsKey(root.parentTempId)) {
                root = byTemp.get(root.parentTempId);
            }
            nets.computeIfAbsent(root.tempId, k -> new ArrayList<>()).add(s);
        }
        List<Map.Entry<Integer, List<RawSeg>>> sortedNets = new ArrayList<>(nets.entrySet());
        sortedNets.sort((a, b) -> {
            RawSeg ra = byTemp.get(a.getKey());
            RawSeg rb = byTemp.get(b.getKey());
            int c = Integer.compare(ra.targetSinkId, rb.targetSinkId);
            if (c != 0) return c;
            c = Integer.compare(ra.coarsePath.get(ra.coarsePath.size() - 1), rb.coarsePath.get(rb.coarsePath.size() - 1));
            if (c != 0) return c;
            return Integer.compare(ra.coarsePath.get(0), rb.coarsePath.get(0));
        });

        for (int ni = 0; ni < sortedNets.size(); ni++) {
            int newBodyId = bodyOffset + ni;
            RawSeg root = byTemp.get(sortedNets.get(ni).getKey());
            List<Integer> segIds = new ArrayList<>();
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = -1, maxZ = -1;
            int minBed = WorldHydrologyField.MAX_TERRAIN_Y, maxDepth = 0, wetted = 0;
            for (RawSeg m : sortedNets.get(ni).getValue()) {
                oldBodyToNew.put(m.riverBodyId, newBodyId);
                m.riverBodyId = newBodyId;
                segIds.add(m.segmentId);
                wetted += m.blockWaterY.size();
                int wep = m.blockWaterY.epoch;
                for (int i = 0; i < m.blockWaterY.keys.length; i++) {
                    if (m.blockWaterY.stamp[i] != wep) continue;
                    long bk = m.blockWaterY.keys[i];
                    int bx = WorldHydrologyField.unpackX(bk), bz = WorldHydrologyField.unpackZ(bk);
                    if (bx < minX) minX = bx; if (bx > maxX) maxX = bx;
                    if (bz < minZ) minZ = bz; if (bz > maxZ) maxZ = bz;
                    int bed = m.blockBedY.getOrDefault(bk, 0);
                    int wy = m.blockWaterY.vals[i];
                    if (bed < minBed) minBed = bed;
                    if (wy - bed > maxDepth) maxDepth = wy - bed;
                }
            }
            segIds.sort(Integer::compareTo);
            allBodies.add(new WaterBodyRecord(
                newBodyId, WaterBodyKind.RIVER, -1, root.minWaterY,
                minBed, maxDepth, minX, minZ, maxX, maxZ, wetted,
                root.targetSinkId, root.segmentId, List.of(), List.copyOf(segIds)
            ));
        }

        // Remap mergedOverlay river entries to final dense segmentId / riverBodyId
        LongObjMap<BlockWrite> remapped = new LongObjMap<>(mergedOverlay.size());
        int ep = mergedOverlay.epoch;
        for (int i = 0; i < mergedOverlay.keys.length; i++) {
            if (mergedOverlay.stamp[i] != ep) continue;
            long k = mergedOverlay.keys[i];
            BlockWrite bw = (BlockWrite) mergedOverlay.vals[i];
            if (bw.kindOrd() == (byte) WaterBodyKind.RIVER.ordinal()) {
                Integer ns = oldSegToNew.get(bw.segmentId());
                Integer nb = oldBodyToNew.get(bw.bodyId());
                if (ns == null || nb == null) continue;
                remapped.put(k, new BlockWrite(
                    bw.kindOrd(), nb, ns, bw.waterSurfaceY(), bw.targetTerrainY(), bw.flags(), bw.ownerRunoff()
                ));
            } else {
                remapped.put(k, bw);
            }
        }
        mergedOverlay.clear();
        mergedOverlay.putAll(remapped);

        for (var e : new ArrayList<>(traceBoundSeg.entrySet())) {
            int oldS = e.getValue();
            if (oldS >= 0) traceBoundSeg.put(e.getKey(), oldSegToNew.getOrDefault(oldS, -1));
        }
        for (var e : new ArrayList<>(compBoundSeg.entrySet())) {
            int oldS = e.getValue();
            if (oldS >= 0) compBoundSeg.put(e.getKey(), oldSegToNew.getOrDefault(oldS, -1));
        }

        List<RiverSegment> out = new ArrayList<>(survivors.size());
        for (RawSeg s : survivors) {
            out.add(new RiverSegment(
                s.segmentId, s.riverBodyId, s.parentSegmentId, s.targetSinkId,
                s.isSpillwayConnector, s.minWaterY, s.maxWaterY, s.maxRunoff,
                List.copyOf(s.coarsePath)
            ));
        }
        assert gridW > 0;
        return out;
    }

    private static int registerWetlandPools(
        int ww, int wd, int step, int gridW, int gridD,
        float[] moisture, float[] slope, RoutingResult routing, WorldGeographyField geo,
        WaterBlockBucket[] ownershipBuckets, int bucketW,
        LongObjMap<BlockWrite> mergedOverlay, List<WaterBodyRecord> allBodies,
        BlockHeightSampler sampler, StaticMoorPredicate isStaticMoor
    ) {
        int poolCount = 0;
        int dryOrd = DrainKind.TERMINAL_DRY.ordinal();
        LongSet usedPoolBlocks = new LongSet(1024);
        LongSet poolVisited = new LongSet(128);
        LongList poolQueue = new LongList(128);

        for (int iz = 1; iz < gridD - 1; iz++) {
            for (int ix = 1; ix < gridW - 1; ix++) {
                int u = iz * gridW + ix;
                if (slope[u] > POOL_MAX_SLOPE) continue;
                if (geo.getTpi30AtCell(ix, iz) > POOL_MAX_TPI30) continue;
                if (moisture[u] < POOL_MIN_MOISTURE) continue;
                if ((routing.drainKind()[u] & 0xFF) == dryOrd) continue;
                float handEff = Math.max(0.0f, routing.handRaw()[u]);
                boolean wetOk = routing.twiNorm()[u] >= POOL_MIN_TWI_NORM
                    || (handEff <= POOL_MAX_HAND && geo.getDepressionDepthAtCell(ix, iz) >= POOL_MIN_DEP_DEPTH);
                if (!wetOk) continue;

                int x0 = WorldHydrologyField.tileMin(ix, step);
                int x1 = WorldHydrologyField.tileMax(ix, step, gridW, ww);
                int z0 = WorldHydrologyField.tileMin(iz, step);
                int z1 = WorldHydrologyField.tileMax(iz, step, gridD, wd);
                int cx = Math.min(ix * step, ww - 1);
                int cz = Math.min(iz * step, wd - 1);
                if (!isStaticMoor.isStaticMoor(cx, cz)) continue;

                // Find lowest unclaimed, non-river block inside this static_moor tile
                int seedX = -1, seedZ = -1, minY = Integer.MAX_VALUE;
                for (int wz = z0; wz <= z1; wz++) {
                    for (int wx = x0; wx <= x1; wx++) {
                        if (lookupOwner(ownershipBuckets, bucketW, wx, wz) != -1) continue;
                        long bk = WorldHydrologyField.packCoord(wx, wz);
                        if (mergedOverlay.containsKey(bk) || usedPoolBlocks.contains(bk)) continue;
                        int y = sampler.sampleBaseYInt(wx, wz);
                        if (y < minY) {
                            minY = y;
                            seedX = wx;
                            seedZ = wz;
                        }
                    }
                }
                if (seedX < 0 || minY <= WorldHydrologyField.MIN_TERRAIN_Y) continue;

                int poolY = minY + 1; // shallow 1-2 block peat pool
                if (tryCommitPool(seedX, seedZ, poolY, ww, wd, ownershipBuckets, bucketW,
                        mergedOverlay, usedPoolBlocks, poolVisited, poolQueue, allBodies, sampler, isStaticMoor)) {
                    poolCount++;
                }
            }
        }
        return poolCount;
    }

    private static boolean tryCommitPool(
        int seedX, int seedZ, int poolY, int ww, int wd,
        WaterBlockBucket[] buckets, int bucketW,
        LongObjMap<BlockWrite> mergedOverlay, LongSet usedPoolBlocks,
        LongSet visited, LongList q,
        List<WaterBodyRecord> allBodies, BlockHeightSampler sampler, StaticMoorPredicate isStaticMoor
    ) {
        visited.clear();
        q.clear();
        long sk = WorldHydrologyField.packCoord(seedX, seedZ);
        visited.add(sk);
        q.add(sk);
        int minBed = poolY - 1;
        int minX = seedX, maxX = seedX, minZ = seedZ, maxZ = seedZ;
        int qHead = 0;

        while (qHead < q.size()) {
            long bk = q.get(qHead++);
            int wx = WorldHydrologyField.unpackX(bk), wz = WorldHydrologyField.unpackZ(bk);
            if (wx <= 0 || wx >= ww - 1 || wz <= 0 || wz >= wd - 1) return false;
            if (!isStaticMoor.isStaticMoor(wx, wz)) return false;
            int by = sampler.sampleBaseYInt(wx, wz);
            if (poolY - by > MAX_POOL_DEPTH) return false; // shallow 1-2 block peat pool only
            if (by < minBed) minBed = by;
            if (wx < minX) minX = wx; if (wx > maxX) maxX = wx;
            if (wz < minZ) minZ = wz; if (wz > maxZ) maxZ = wz;

            for (int d = 0; d < 4; d++) {
                int nx = wx + DX4[d], nz = wz + DZ4[d];
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (visited.contains(nk)) continue;
                if (lookupOwner(buckets, bucketW, nx, nz) != -1
                        || mergedOverlay.containsKey(nk) || usedPoolBlocks.contains(nk)) {
                    return false; // hard non-collision barrier
                }
                int ny = sampler.sampleBaseYInt(nx, nz);
                if (ny < poolY) {
                    if (visited.size() >= MAX_POOL_BLOCKS) return false;
                    visited.add(nk);
                    q.add(nk);
                }
            }
        }
        if (visited.size() < MIN_POOL_BLOCKS) return false;

        // 8-neighbor containment check (cardinal + dual-bridge diagonal)
        int vep = visited.epoch;
        for (int i = 0; i < visited.keys.length; i++) {
            if (visited.stamp[i] != vep) continue;
            long bk = visited.keys[i];
            int wx = WorldHydrologyField.unpackX(bk), wz = WorldHydrologyField.unpackZ(bk);
            for (int d = 0; d < 4; d++) {
                int nx = wx + DX4[d], nz = wz + DZ4[d];
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (visited.contains(nk)) continue;
                if (lookupOwner(buckets, bucketW, nx, nz) != -1
                        || mergedOverlay.containsKey(nk) || usedPoolBlocks.contains(nk)) {
                    return false;
                }
                if (sampler.sampleBaseYInt(nx, nz) < poolY) return false;
            }
            for (int d = 4; d < 8; d++) {
                int dx = DX8[d], dz = DZ8[d];
                int nx = wx + dx, nz = wz + dz;
                long nk = WorldHydrologyField.packCoord(nx, nz);
                if (visited.contains(nk)) continue;
                boolean threat = lookupOwner(buckets, bucketW, nx, nz) != -1
                    || mergedOverlay.containsKey(nk) || usedPoolBlocks.contains(nk)
                    || sampler.sampleBaseYInt(nx, nz) < poolY;
                if (threat) {
                    long b1 = WorldHydrologyField.packCoord(wx + dx, wz);
                    long b2 = WorldHydrologyField.packCoord(wx, wz + dz);
                    if (lookupOwner(buckets, bucketW, wx + dx, wz) != -1 || mergedOverlay.containsKey(b1)
                            || sampler.sampleBaseYInt(wx + dx, wz) < poolY
                            || lookupOwner(buckets, bucketW, wx, wz + dz) != -1 || mergedOverlay.containsKey(b2)
                            || sampler.sampleBaseYInt(wx, wz + dz) < poolY) {
                        return false;
                    }
                }
            }
        }

        int poolBodyId = allBodies.size();
        for (int i = 0; i < visited.keys.length; i++) {
            if (visited.stamp[i] != vep) continue;
            long bk = visited.keys[i];
            int wx = WorldHydrologyField.unpackX(bk), wz = WorldHydrologyField.unpackZ(bk);
            int by = sampler.sampleBaseYInt(wx, wz);
            mergedOverlay.put(bk, new BlockWrite(
                (byte) WaterBodyKind.WETLAND_POOL.ordinal(), poolBodyId, -1,
                poolY, by, FLAG_CORE, 0.0
            ));
            usedPoolBlocks.add(bk);
        }
        allBodies.add(new WaterBodyRecord(
            poolBodyId, WaterBodyKind.WETLAND_POOL, -1, poolY,
            minBed, poolY - minBed, minX, minZ, maxX, maxZ, visited.size(),
            -1, -1, List.of(), List.of()
        ));
        return true;
    }

    static HydroOverlayBucket[] compressOverlayBuckets(
        int ww, int wd, int bucketW, int bucketD, LongObjMap<BlockWrite> mergedOverlay
    ) {
        HydroOverlayBucket[] buckets = new HydroOverlayBucket[bucketW * bucketD];
        if (mergedOverlay.isEmpty()) return buckets;

        // Pack (localIdx << 32) | slotIdx into primitive LongList per bucket (avoids Map.Entry/Integer boxing!)
        int totalBuckets = bucketW * bucketD;
        int[] counts = new int[totalBuckets];
        int ep = mergedOverlay.epoch;
        for (int i = 0; i < mergedOverlay.keys.length; i++) {
            if (mergedOverlay.stamp[i] != ep) continue;
            long key = mergedOverlay.keys[i];
            int wx = WorldHydrologyField.unpackX(key);
            int wz = WorldHydrologyField.unpackZ(key);
            if (wx < 0 || wx >= ww || wz < 0 || wz >= wd) continue;
            counts[(wz >>> 5) * bucketW + (wx >>> 5)]++;
        }
        long[][] packedByBucket = new long[totalBuckets][];
        int[] cursor = new int[totalBuckets];
        for (int bi = 0; bi < totalBuckets; bi++) {
            if (counts[bi] > 0) packedByBucket[bi] = new long[counts[bi]];
        }
        for (int i = 0; i < mergedOverlay.keys.length; i++) {
            if (mergedOverlay.stamp[i] != ep) continue;
            long key = mergedOverlay.keys[i];
            int wx = WorldHydrologyField.unpackX(key);
            int wz = WorldHydrologyField.unpackZ(key);
            if (wx < 0 || wx >= ww || wz < 0 || wz >= wd) continue;
            int bi = (wz >>> 5) * bucketW + (wx >>> 5);
            int local = ((wz & 31) << 5) | (wx & 31);
            packedByBucket[bi][cursor[bi]++] = (((long) local) << 32) | (i & 0xFFFF_FFFFL);
        }

        for (int bi = 0; bi < totalBuckets; bi++) {
            long[] arr = packedByBucket[bi];
            if (arr == null) continue;
            Arrays.sort(arr); // sorts ascending by localIdx!
            int len = arr.length;
            short[] localIdx = new short[len];
            byte[] kind = new byte[len];
            int[] bodyId = new int[len];
            int[] segId = new int[len];
            short[] waterY = new short[len];
            short[] targetY = new short[len];
            byte[] flags = new byte[len];
            for (int i = 0; i < len; i++) {
                int slot = (int) arr[i];
                BlockWrite bw = (BlockWrite) mergedOverlay.vals[slot];
                localIdx[i] = (short) (arr[i] >>> 32);
                kind[i] = bw.kindOrd();
                bodyId[i] = bw.bodyId();
                segId[i] = bw.segmentId();
                waterY[i] = (bw.waterSurfaceY() == WorldHydrologyField.RawWaterQuery.NO_WATER)
                    ? Short.MIN_VALUE : (short) bw.waterSurfaceY();
                targetY[i] = (short) bw.targetTerrainY();
                flags[i] = bw.flags();
            }
            buckets[bi] = new HydroOverlayBucket(localIdx, kind, bodyId, segId, waterY, targetY, flags);
        }
        return buckets;
    }

    /**
     * 9-check merged-world validator (Rev 12 §8.5) operating directly on the exact immutable
     * buckets used at runtime by {@code generateChunkV7()}.
     */
    static List<HydrologyValidationDiagnostic> validateMergedWorld(
        int ww, int wd, int step, int gridW, int gridD, int bucketW,
        WaterBlockBucket[] ownershipBuckets, HydroOverlayBucket[] overlayBuckets,
        List<WaterBodyRecord> bodies, List<BodyComponentRecord> comps,
        List<SinkRecord> sinks, List<SpillwayTraceRecord> traces,
        List<RiverSegment> segments, BlockHeightSampler sampler
    ) {
        List<HydrologyValidationDiagnostic> diags = new ArrayList<>();

        // Check 9 & Phase 3 cross-reference consistency on RiverSegment -> WaterBodyRecord -> SinkRecord
        for (RiverSegment seg : segments) {
            if (seg.riverBodyId() < 0 || seg.riverBodyId() >= bodies.size()) {
                diags.add(new HydrologyValidationDiagnostic(-1, -1, seg.watershedSinkId(),
                    seg.riverBodyId(), seg.segmentId(), "GRAPH_MASK_DIVERGENCE",
                    0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                    "riverBodyId out of waterBodies bounds"));
                continue;
            }
            WaterBodyRecord wb = bodies.get(seg.riverBodyId());
            if (wb.kind() != WaterBodyKind.RIVER || !wb.segmentIds().contains(seg.segmentId())
                    || wb.targetSinkId() != seg.watershedSinkId()) {
                diags.add(new HydrologyValidationDiagnostic(wb.bodyId(), -1, seg.watershedSinkId(),
                    seg.riverBodyId(), seg.segmentId(), "GRAPH_MASK_DIVERGENCE",
                    0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                    "RiverSegment cross-reference mismatch against WaterBodyRecord"));
            }
            if (seg.parentSegmentId() >= 0) {
                RiverSegment p = segments.get(seg.parentSegmentId());
                if (p.riverBodyId() != seg.riverBodyId()) {
                    diags.add(new HydrologyValidationDiagnostic(wb.bodyId(), -1, seg.watershedSinkId(),
                        seg.riverBodyId(), seg.segmentId(), "UNREGISTERED_MERGE",
                        0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                        "Tributary parent belongs to different riverBodyId=" + p.riverBodyId()));
                }
            }
            if (seg.watershedSinkId() < 0 || seg.watershedSinkId() >= sinks.size()
                    || !sinks.get(seg.watershedSinkId()).isPresent()
                    || sinks.get(seg.watershedSinkId()).sinkKind() == SinkKind.DRY_MICRO_DEPRESSION) {
                diags.add(new HydrologyValidationDiagnostic(wb.bodyId(), -1, seg.watershedSinkId(),
                    seg.riverBodyId(), seg.segmentId(), "GRAPH_MASK_DIVERGENCE",
                    0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                    "RiverSegment targets invalid or dry sink"));
            }
        }

        // Check 6: Physical spillway realization agreement with BodyComponentRecord & SpillwayTraceRecord
        for (BodyComponentRecord bc : comps) {
            if (bc.bodyId() == 0) continue;
            if (!bc.isTerminal()) {
                if (bc.outletTraceId() < 0 || bc.outletTraceId() >= traces.size()) {
                    diags.add(new HydrologyValidationDiagnostic(bc.bodyId(), bc.componentId(), -1, -1, -1,
                        "UNCARVED_OUTLET", 0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                        "Non-terminal component missing SpillwayTraceRecord"));
                    continue;
                }
                SpillwayTraceRecord tr = traces.get(bc.outletTraceId());
                if (!tr.isCarved()) {
                    int sx = WorldHydrologyField.unpackX(tr.blockPath().get(1));
                    int sz = WorldHydrologyField.unpackZ(tr.blockPath().get(1));
                    diags.add(new HydrologyValidationDiagnostic(bc.bodyId(), bc.componentId(), -1, -1,
                        bc.outletSegmentId(), "UNCARVED_OUTLET",
                        sx, tr.sillWaterSurfaceY(), sz, sampler.sampleBaseYInt(sx, sz), tr.sillWaterSurfaceY(),
                        "Non-terminal component trace isCarved=false"));
                }
            } else if (bc.outletState() == OutletState.CARVED_SPILLWAY
                    || bc.outletState() == OutletState.RIVER_CONNECTED_OUTLET) {
                diags.add(new HydrologyValidationDiagnostic(bc.bodyId(), bc.componentId(), bc.ownSinkId(), -1, -1,
                    "GRAPH_MASK_DIVERGENCE", 0, 0, 0, 0, WorldHydrologyField.RawWaterQuery.NO_WATER,
                    "Terminal component has draining OutletState=" + bc.outletState()));
            }
        }

        // Checks 1, 2, 3, 4, 5, 7 (plus chunk-border continuity Check 8): scan all active HydroOverlayBuckets
        Map<Integer, LongList> segCoreBlocks = new HashMap<>();
        for (int bi = 0; bi < overlayBuckets.length; bi++) {
            HydroOverlayBucket ob = overlayBuckets[bi];
            if (ob == null) continue;
            int bx0 = (bi % bucketW) * 32;
            int bz0 = (bi / bucketW) * 32;

            for (int i = 0; i < ob.size(); i++) {
                if ((ob.flagsAt(i) & FLAG_CORE) == 0) continue;
                int local = ob.localIdxAt(i);
                int wx = bx0 + (local & 31);
                int wz = bz0 + (local >>> 5);
                WaterBodyKind kind = WaterBodyKind.values()[ob.kindAt(i) & 0xFF];
                int bodyId = ob.bodyIdAt(i);
                int segId = ob.segmentIdAt(i);
                int wy = ob.waterYAt(i);
                int ty = ob.targetYAt(i);

                if (kind == WaterBodyKind.RIVER && segId >= 0) {
                    segCoreBlocks.computeIfAbsent(segId, k -> new LongList(64))
                        .add(WorldHydrologyField.packCoord(wx, wz));
                    RiverSegment rs = segments.get(segId);
                    if (rs.minWaterY() > rs.maxWaterY() || wy < rs.minWaterY() || wy > rs.maxWaterY()) {
                        diags.add(new HydrologyValidationDiagnostic(bodyId, -1, rs.watershedSinkId(),
                            bodyId, segId, "UPHILL_STEP", wx, wy, wz, ty, wy,
                            "River block waterY=" + wy + " outside segment range [" + rs.minWaterY() + "," + rs.maxWaterY() + "]"));
                    }
                }

                // Check 3: bed support (40 <= finalTerrainY <= waterSurfaceY - 1)
                if (ty < WorldHydrologyField.MIN_TERRAIN_Y || ty >= wy) {
                    diags.add(new HydrologyValidationDiagnostic(bodyId, -1, -1,
                        kind == WaterBodyKind.RIVER ? bodyId : -1, segId,
                        "UNSUPPORTED_WATER", wx, wy, wz, ty, wy,
                        "Wetted block terrainY=" + ty + " invalid for waterSurfaceY=" + wy));
                }

                // Check 4 & 5: 3-case cardinal & diagonal retaining-wall partition + unregistered river merge check
                for (int d = 0; d < 4; d++) {
                    int nx = wx + DX4[d], nz = wz + DZ4[d];
                    if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) {
                        diags.add(new HydrologyValidationDiagnostic(bodyId, -1, -1,
                            kind == WaterBodyKind.RIVER ? bodyId : -1, segId,
                            "LEAK_EXPOSED_WALL", wx, wy, wz, ty, wy,
                            "Wetted voxel touches world border"));
                        continue;
                    }
                    if (isPermittedWettedNeighbor(nx, nz, kind, bodyId, segId, wy,
                            ownershipBuckets, overlayBuckets, bucketW, bodies, segments, traces)) {
                        // Check 7: vertical confluence interface between tributary and parent segment
                        if (kind == WaterBodyKind.RIVER && segId >= 0) {
                            HydroOverlayBucket nob = overlayBuckets[(nz >>> 5) * bucketW + (nx >>> 5)];
                            if (nob != null) {
                                int nidx = nob.find(((nz & 31) << 5) | (nx & 31));
                                if (nidx >= 0 && (nob.flagsAt(nidx) & FLAG_CORE) != 0) {
                                    int nSeg = nob.segmentIdAt(nidx);
                                    if (nSeg >= 0 && nSeg == segments.get(segId).parentSegmentId() && wy < nob.waterYAt(nidx)) {
                                        diags.add(new HydrologyValidationDiagnostic(bodyId, -1,
                                            segments.get(segId).watershedSinkId(), bodyId, segId,
                                            "INVERTED_CONFLUENCE", wx, wy, wz, ty, wy,
                                            "Tributary waterY=" + wy + " drops below parent segment " + nSeg + " waterY=" + nob.waterYAt(nidx)));
                                    }
                                }
                            }
                        }
                        continue;
                    }
                    // Check 5: distinguish unregistered river-to-river contact
                    if (kind == WaterBodyKind.RIVER) {
                        HydroOverlayBucket nob = overlayBuckets[(nz >>> 5) * bucketW + (nx >>> 5)];
                        if (nob != null) {
                            int nidx = nob.find(((nz & 31) << 5) | (nx & 31));
                            if (nidx >= 0 && (nob.flagsAt(nidx) & FLAG_CORE) != 0
                                    && nob.kindAt(nidx) == (byte) WaterBodyKind.RIVER.ordinal()
                                    && nob.bodyIdAt(nidx) != bodyId) {
                                diags.add(new HydrologyValidationDiagnostic(bodyId, -1,
                                    segments.get(segId).watershedSinkId(), bodyId, segId,
                                    "UNREGISTERED_MERGE", wx, wy, wz, ty, wy,
                                    "River network " + bodyId + " touches unrelated river network " + nob.bodyIdAt(nidx)));
                                continue;
                            }
                        }
                    }
                    int nTerr = effectiveTerrainYAt(nx, nz, ownershipBuckets, overlayBuckets, bucketW, sampler);
                    if (nTerr < wy) {
                        diags.add(new HydrologyValidationDiagnostic(bodyId, -1, -1,
                            kind == WaterBodyKind.RIVER ? bodyId : -1, segId,
                            "LEAK_EXPOSED_WALL", wx, wy, wz, nTerr, wy,
                            "Exposed cardinal neighbor (" + nx + "," + nz + ") terrainY=" + nTerr + " < waterY=" + wy));
                    }
                }
                for (int d = 4; d < 8; d++) {
                    int dx = DX8[d], dz = DZ8[d];
                    int nx = wx + dx, nz = wz + dz;
                    if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) continue;
                    if (isPermittedWettedNeighbor(nx, nz, kind, bodyId, segId, wy,
                            ownershipBuckets, overlayBuckets, bucketW, bodies, segments, traces)) {
                        continue;
                    }
                    int nTerr = effectiveTerrainYAt(nx, nz, ownershipBuckets, overlayBuckets, bucketW, sampler);
                    if (nTerr < wy) {
                        int t1 = effectiveTerrainYAt(wx + dx, wz, ownershipBuckets, overlayBuckets, bucketW, sampler);
                        int t2 = effectiveTerrainYAt(wx, wz + dz, ownershipBuckets, overlayBuckets, bucketW, sampler);
                        boolean b1Wet = isPermittedWettedNeighbor(wx + dx, wz, kind, bodyId, segId, wy,
                            ownershipBuckets, overlayBuckets, bucketW, bodies, segments, traces);
                        boolean b2Wet = isPermittedWettedNeighbor(wx, wz + dz, kind, bodyId, segId, wy,
                            ownershipBuckets, overlayBuckets, bucketW, bodies, segments, traces);
                        if ((!b1Wet && t1 < wy) || (!b2Wet && t2 < wy)) {
                            diags.add(new HydrologyValidationDiagnostic(bodyId, -1, -1,
                                kind == WaterBodyKind.RIVER ? bodyId : -1, segId,
                                "LEAK_DIAGONAL_BRIDGE", wx, wy, wz, nTerr, wy,
                                "Diagonal (" + nx + "," + nz + ") terrainY=" + nTerr + " unsealed by cardinal bridges (" + t1 + "," + t2 + ")"));
                        }
                    }
                }
            }
        }

        // Check 1: verify 4-connectivity per surviving segment using reusable primitive LongSet/LongList
        LongSet cVisited = new LongSet(1024);
        LongSet cOwnSet = new LongSet(1024);
        LongList cQueue = new LongList(1024);
        for (var entry : segCoreBlocks.entrySet()) {
            int segId = entry.getKey();
            LongList blks = entry.getValue();
            if (blks.size() <= 1) continue;
            int myBody = segments.get(segId).riverBodyId();
            cVisited.clear();
            cOwnSet.clear();
            cQueue.clear();
            for (int bi = 0; bi < blks.size(); bi++) cOwnSet.add(blks.get(bi));
            long start = blks.get(0);
            cVisited.add(start);
            cQueue.add(start);
            int qHead = 0;
            while (qHead < cQueue.size()) {
                long cur = cQueue.get(qHead++);
                int cx = WorldHydrologyField.unpackX(cur), cz = WorldHydrologyField.unpackZ(cur);
                for (int d = 0; d < 4; d++) {
                    int nx = cx + DX4[d], nz = cz + DZ4[d];
                    if (nx < 0 || nx >= ww || nz < 0 || nz >= wd) continue;
                    long nk = WorldHydrologyField.packCoord(nx, nz);
                    if (cVisited.contains(nk)) continue;
                    if (cOwnSet.contains(nk)) {
                        cVisited.add(nk);
                        cQueue.add(nk);
                    } else {
                        HydroOverlayBucket nob = overlayBuckets[(nz >>> 5) * bucketW + (nx >>> 5)];
                        if (nob != null) {
                            int idx = nob.find(((nz & 31) << 5) | (nx & 31));
                            if (idx >= 0 && (nob.flagsAt(idx) & FLAG_CORE) != 0
                                    && nob.kindAt(idx) == (byte) WaterBodyKind.RIVER.ordinal()
                                    && nob.bodyIdAt(idx) == myBody) {
                                cVisited.add(nk);
                                cQueue.add(nk);
                            }
                        }
                    }
                }
            }
            boolean allReachable = true;
            for (int bi = 0; bi < blks.size(); bi++) {
                if (!cVisited.contains(blks.get(bi))) { allReachable = false; break; }
            }
            if (!allReachable) {
                long first = blks.get(0);
                int fx = WorldHydrologyField.unpackX(first), fz = WorldHydrologyField.unpackZ(first);
                diags.add(new HydrologyValidationDiagnostic(myBody, -1,
                    segments.get(segId).watershedSinkId(), myBody, segId,
                    "DISCONNECTED_SEGMENT", fx, segments.get(segId).minWaterY(), fz,
                    effectiveTerrainYAt(fx, fz, ownershipBuckets, overlayBuckets, bucketW, sampler),
                    segments.get(segId).minWaterY(),
                    "Segment " + segId + " has disconnected 4-connected components"));
            }
        }

        assert step > 0 && gridW > 0 && gridD > 0;
        return diags;
    }

    private static boolean isPermittedWettedNeighbor(
        int nx, int nz, WaterBodyKind myKind, int myBodyId, int mySegId, int myWy,
        WaterBlockBucket[] ownershipBuckets, HydroOverlayBucket[] overlayBuckets, int bucketW,
        List<WaterBodyRecord> bodies, List<RiverSegment> segments, List<SpillwayTraceRecord> traces
    ) {
        int nOwner = lookupOwner(ownershipBuckets, bucketW, nx, nz);
        if (nOwner >= 0) {
            WaterBodyRecord wb = bodies.get(nOwner);
            if (myKind == WaterBodyKind.PRIMARY_OCEAN) {
                return nOwner == 0 || (wb.waterSurfaceY() == WorldHydrologyField.SEA_LEVEL);
            }
            if (myKind == WaterBodyKind.RIVER && mySegId >= 0) {
                RiverSegment seg = segments.get(mySegId);
                // Permitted terminal mouth into sink body
                if (wb.waterSurfaceY() <= myWy && seg.watershedSinkId() >= 0) {
                    return true;
                }
                // Permitted head outlet leaving owning lake body
                for (SpillwayTraceRecord tr : traces) {
                    if (tr.boundSegmentId() == mySegId && tr.bodyId() == nOwner) return true;
                }
            }
            return false;
        }
        HydroOverlayBucket ob = overlayBuckets[(nz >>> 5) * bucketW + (nx >>> 5)];
        if (ob == null) return false;
        int idx = ob.find((nz & 31) << 5 | (nx & 31));
        if (idx < 0 || (ob.flagsAt(idx) & FLAG_CORE) == 0) return false;
        WaterBodyKind nk = WaterBodyKind.values()[ob.kindAt(idx) & 0xFF];
        int nb = ob.bodyIdAt(idx);
        return (nk == myKind && nb == myBodyId);
    }

    private static int effectiveTerrainYAt(
        int wx, int wz, WaterBlockBucket[] ownershipBuckets,
        HydroOverlayBucket[] overlayBuckets, int bucketW, BlockHeightSampler sampler
    ) {
        HydroOverlayBucket ob = overlayBuckets[(wz >>> 5) * bucketW + (wx >>> 5)];
        if (ob != null) {
            int idx = ob.find(((wz & 31) << 5) | (wx & 31));
            if (idx >= 0) {
                return ob.targetYAt(idx);
            }
        }
        return sampler.sampleBaseYInt(wx, wz);
    }

    private static int lookupOwner(WaterBlockBucket[] buckets, int bucketW, int wx, int wz) {
        WaterBlockBucket b = buckets[(wz >>> 5) * bucketW + (wx >>> 5)];
        return (b == null) ? -1 : b.get(wx & 31, wz & 31);
    }

    /** Self-test hook verifying SplitMix64 primitive collections (collisions, negatives, sentinels, retainOnly). */
    public static void verifyPrimitiveCollections() {
        LongSet set = new LongSet(16);
        LongIntMap map = new LongIntMap(16);
        LongObjMap<String> obj = new LongObjMap<>(16);

        // Sentinels and negative/positive packed coordinates
        long[] special = {
            0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE,
            WorldHydrologyField.packCoord(-1500, -23),
            WorldHydrologyField.packCoord(-1, 0),
            WorldHydrologyField.packCoord(0, -1),
            WorldHydrologyField.packCoord(2499, 2499)
        };
        for (int i = 0; i < special.length; i++) {
            long k = special[i];
            int val = (i == 0) ? Integer.MIN_VALUE : (i == 1 ? -1 : (i == 2 ? 0 : i * 17));
            assert set.add(k);
            assert !set.add(k);
            map.put(k, val);
            obj.put(k, "v" + i);
        }
        assert set.size() == special.length && map.size() == special.length && obj.size() == special.length;
        for (int i = 0; i < special.length; i++) {
            long k = special[i];
            int expected = (i == 0) ? Integer.MIN_VALUE : (i == 1 ? -1 : (i == 2 ? 0 : i * 17));
            assert set.contains(k);
            assert map.containsKey(k) && map.getOrDefault(k, 999) == expected;
            assert ("v" + i).equals(obj.get(k));
        }

        // Collision-heavy diagonal workload: 20,000 coords with wx ^ wz == 0!
        set.clear(); map.clear(); obj.clear();
        assert set.isEmpty() && map.isEmpty() && obj.isEmpty();
        assert !set.contains(0L) && !map.containsKey(0L) && obj.get(0L) == null;
        int n = 20_000;
        for (int k = -10_000; k < 10_000; k++) {
            long pk = WorldHydrologyField.packCoord(k, k);
            assert set.add(pk);
            map.put(pk, k);
            obj.put(pk, (k == 0) ? "zero" : null);
        }
        assert set.size() == n && map.size() == n && obj.size() == n;
        for (int k = -10_000; k < 10_000; k++) {
            long pk = WorldHydrologyField.packCoord(k, k);
            assert set.contains(pk);
            assert map.getOrDefault(pk, Integer.MAX_VALUE) == k;
            assert obj.containsKey(pk);
        }
        assert "zero".equals(obj.get(WorldHydrologyField.packCoord(0, 0)));

        // retainOnly check preserving only even keys
        LongSet keep = new LongSet(16);
        for (int k = -10_000; k < 10_000; k += 2) keep.add(WorldHydrologyField.packCoord(k, k));
        map.retainOnly(keep);
        assert map.size() == n / 2;
        for (int k = -10_000; k < 10_000; k++) {
            long pk = WorldHydrologyField.packCoord(k, k);
            assert map.containsKey(pk) == ((k & 1) == 0);
        }
    }
}
