package com.mcjournal.world.terrain;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.terrain.HydrologyRouter.OutletLookup;
import com.mcjournal.world.terrain.HydrologyRouter.PriorityFloodResult;
import com.mcjournal.world.terrain.HydrologyRouter.ProvenOutlet;
import com.mcjournal.world.terrain.HydrologyRouter.RoutingResult;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Immutable, deterministic E5.5 hydrology field (generation version 7; Stages 1-4 implemented).
 *
 * <p>Implements Pass 1 (8-connected minimax Priority-Flood &amp; candidate discovery), Pass 2
 * (nested-safe atomic 4-connected lake/sea registration with 8-neighbor cardinal &amp; diagonal
 * containment, full Voronoi-tile coarse ownership projection, {@code MULTI_BODY_DIVIDE}, and
 * compact {@link WaterBlockBucket} runtime storage releasing temporary full-world ownership arrays),
 * Pass 3 (block-level sill spillway proof {@link SpillwayTraceRecord} + authoritative
 * partitioned D8 routing, collision-proof {@link SinkRecord} table, Kahn accumulation,
 * Beven-Kirkby specific-catchment TWI, and {@code O(N)} reverse-tree HAND), and Pass 4
 * (physical spillway realization + fixed-point reconciliation, unified {@code riverBodyId}
 * networks, {@code corridor(S)} smoothing/rasterization, 9-check merged-world validation,
 * and Pass 4b Static Moor {@code WETLAND_POOL} registration).</p>
 */
public final class WorldHydrologyField {

    public static final int DEFAULT_STEP = WorldGeographyField.DEFAULT_STEP;
    public static final int SEA_LEVEL = TerrainGenerator.SEA_LEVEL;
    public static final int MIN_TERRAIN_Y = 40;
    public static final int MAX_TERRAIN_Y = 245;

    public static final int PRIMARY_OCEAN_BODY_ID = 0;
    public static final int PRIMARY_OCEAN_SINK_ID = 0;
    public static final int OWNER_LAND = HydrologyRouter.OWNER_LAND;
    public static final int OWNER_MULTI_BODY_DIVIDE = HydrologyRouter.OWNER_MULTI_BODY_DIVIDE;

    public static final int BUCKET_SIZE = 32;
    public static final int MIN_LAKE_COARSE_CELLS = 4;
    public static final int MIN_LAKE_DEPTH = 2;
    public static final int MIN_LAKE_BLOCKS = 64;
    public static final int SECONDARY_SEA_MIN_BLOCKS = 500;
    public static final int SECONDARY_SEA_MIN_DEPTH = 2;
    public static final int MAX_SPILLWAY_SEARCH_BLOCKS = 32;

    private static final int[] DX4 = {1, -1, 0, 0};
    private static final int[] DZ4 = {0, 0, 1, -1};
    private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};

    public enum SinkKind {
        NONE,
        PRIMARY_OCEAN,
        SECONDARY_INLAND_SEA,
        ENDORHEIC_LAKE,
        ALPINE_TARN,
        DRY_MICRO_DEPRESSION
    }

    public enum WaterBodyKind {
        NONE, PRIMARY_OCEAN, INLAND_SEA, INLAND_LAKE, RIVER, WETLAND_POOL
    }

    public enum CoarseCellOwnership {
        UNOWNED,
        PARTIALLY_OWNED,
        FULLY_OWNED
    }

    public enum OutletState {
        NONE_TERMINAL,
        SPILLWAY_UNREALIZED,
        CARVED_SPILLWAY,
        RIVER_CONNECTED_OUTLET
    }

    public enum DrainKind {
        ACTIVE_RIVER,
        WATER_BODY,
        TERMINAL_DRY
    }

    @FunctionalInterface
    public interface BlockHeightSampler {
        int sampleBaseYInt(int wx, int wz);
    }

    @FunctionalInterface
    public interface StaticMoorPredicate {
        boolean isStaticMoor(int wx, int wz);
    }

    public record RawWaterQuery(
        WaterBodyKind kind,
        int bodyId,
        int segmentId,
        int waterSurfaceY,
        int hydroBedTargetY,
        int bankHeightY,
        boolean isChannelCore
    ) {
        public static final int NO_WATER = Integer.MIN_VALUE;
    }

    public record WaterSample(
        WaterBodyKind kind,
        int bodyId,
        int segmentId,
        int waterSurfaceY,
        int baseYInt,
        int finalTerrainY,
        int waterDepth,
        int bankHeightY,
        boolean isWetted
    ) {}

    public record RiverSegment(
        int segmentId,
        int riverBodyId,
        int parentSegmentId,
        int watershedSinkId,
        boolean isSpillwayConnector,
        int minWaterY,
        int maxWaterY,
        double maxAccumRunoff,
        List<Integer> coarsePath
    ) {}

    public static final java.util.Set<String> VALID_INVARIANT_CODES = java.util.Set.of(
        "DISCONNECTED_SEGMENT", "UPHILL_STEP", "UNSUPPORTED_WATER",
        "LEAK_EXPOSED_WALL", "LEAK_DIAGONAL_BRIDGE", "INVERTED_CONFLUENCE",
        "UNCARVED_OUTLET", "WATERSHED_CROSSING", "UNREGISTERED_MERGE",
        "CHUNK_BORDER_MISMATCH", "GRAPH_MASK_DIVERGENCE"
    );

    public record HydrologyValidationDiagnostic(
        int bodyId,
        int componentId,
        int sinkId,
        int riverNetworkId,
        int segmentId,
        String invariantCode,
        int wx, int wy, int wz,
        int terrainY,
        int waterSurfaceY,
        String detail
    ) {
        public HydrologyValidationDiagnostic {
            if (invariantCode == null || !VALID_INVARIANT_CODES.contains(invariantCode)) {
                throw new IllegalArgumentException("Invalid invariantCode: " + invariantCode);
            }
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("HydrologyValidationDiagnostic.detail must be non-empty");
            }
        }
    }

    /**
     * Compact immutable sparse 32x32 overlay bucket for river, carved-spillway, bank/levee,
     * and {@code WETLAND_POOL} block overrides (~16 B per modified block; {@code null} when empty).
     */
    public static final class HydroOverlayBucket {
        private final short[] localIdx; // sorted ascending (lz << 5) | lx
        private final byte[] kind;
        private final int[] bodyId;
        private final int[] segmentId;
        private final short[] waterY;   // Short.MIN_VALUE == NO_WATER
        private final short[] targetY;
        private final byte[] flags;

        HydroOverlayBucket(short[] localIdx, byte[] kind, int[] bodyId, int[] segmentId,
                           short[] waterY, short[] targetY, byte[] flags) {
            this.localIdx = localIdx;
            this.kind = kind;
            this.bodyId = bodyId;
            this.segmentId = segmentId;
            this.waterY = waterY;
            this.targetY = targetY;
            this.flags = flags;
        }

        int size() { return localIdx.length; }
        int find(int packedLocal) { return Arrays.binarySearch(localIdx, (short) packedLocal); }
        int localIdxAt(int i) { return localIdx[i] & 0xFFFF; }
        byte kindAt(int i) { return kind[i]; }
        int bodyIdAt(int i) { return bodyId[i]; }
        int segmentIdAt(int i) { return segmentId[i]; }
        int waterYAt(int i) { return (waterY[i] == Short.MIN_VALUE) ? RawWaterQuery.NO_WATER : waterY[i]; }
        int targetYAt(int i) { return targetY[i]; }
        byte flagsAt(int i) { return flags[i]; }

        public long estimatedArrayBytes() {
            return (long) localIdx.length * 16L;
        }

        public long estimatedObjectGraphBytes() {
            // 12B obj header + 7 refs (28B) + 8-aligned = 40B; 7 array headers (7*16 = 112B) + padded arrays
            long bytes = 40L + 7L * 16L;
            bytes += align8((long) localIdx.length * 2L);
            bytes += align8((long) kind.length);
            bytes += align8((long) bodyId.length * 4L);
            bytes += align8((long) segmentId.length * 4L);
            bytes += align8((long) waterY.length * 2L);
            bytes += align8((long) targetY.length * 2L);
            bytes += align8((long) flags.length);
            return bytes;
        }
    }

    private static long align8(long size) {
        return (size + 7L) & ~7L;
    }

    public record WaterBodyRecord(
        int bodyId,
        WaterBodyKind kind,
        int sourceGeoBasinId,
        int waterSurfaceY,
        int minBedY,
        int maxDepth,
        int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ,
        int wettedBlockCount,
        int targetSinkId,
        int mainstemSegmentId,
        List<Integer> componentIds,
        List<Integer> segmentIds
    ) {}

    public record BodyComponentRecord(
        int componentId,
        int bodyId,
        int minCellIdx,
        OutletState outletState,
        boolean isTerminal,
        int ownSinkId,
        int outletTraceId,
        int outletCellIdx,
        int outletTargetCellIdx,
        int outletSegmentId
    ) {}

    public record SinkRecord(
        int sinkId,
        SinkKind sinkKind,
        boolean isPresent,
        int bodyId,
        int componentId,
        int terminalCellIdx
    ) {}

    public record SpillwayTraceRecord(
        int traceId,
        int componentId,
        int bodyId,
        int originCellIdx,
        int targetCellIdx,
        boolean targetsPrimaryOcean,
        boolean isCarved,
        int sillWaterSurfaceY,
        List<Long> blockPath,
        int boundSegmentId
    ) {}

    public record MultiBodyTileEntry(int cellIdx, List<Integer> bodyIds) {}

    public record LeakDiagnostic(int candidateOrder, int wx, int wz, int rimBaseYInt, boolean cardinal) {}

    /**
     * Compact immutable 32x32 block-ownership bucket replacing a retained 2500x2500 int[] (23.84 MiB).
     * Dry buckets share {@code null}; uniform interior buckets store only a single {@code int};
     * single-body shoreline buckets store a 128-byte bitset; multi-body buckets store a compact palette.
     */
    public static final class WaterBlockBucket {
        private final int uniformBodyId; // >= 0 iff uniform; -1 if bitset/palette
        private final int singleBodyId;  // >= 0 iff bitset mode; -1 if palette mode
        private final byte[] bitset;     // 128 bytes for single-body 32x32 mask
        private final int[] palette;     // palette[0] == -1 (unclaimed), palette[1..] == bodyIds
        private final byte[] byteIdx;    // 1024 bytes when palette.length <= 256
        private final short[] shortIdx;  // 2048 bytes when palette.length > 256

        private WaterBlockBucket(int uniformBodyId, int singleBodyId, byte[] bitset,
                                 int[] palette, byte[] byteIdx, short[] shortIdx) {
            this.uniformBodyId = uniformBodyId;
            this.singleBodyId = singleBodyId;
            this.bitset = bitset;
            this.palette = palette;
            this.byteIdx = byteIdx;
            this.shortIdx = shortIdx;
        }

        public static WaterBlockBucket uniform(int bodyId) {
            return new WaterBlockBucket(bodyId, -1, null, null, null, null);
        }

        public static WaterBlockBucket singleBodyMask(int bodyId, byte[] bitset) {
            return new WaterBlockBucket( -1, bodyId, bitset, null, null, null);
        }

        public static WaterBlockBucket fromPalette(int[] palette, byte[] byteIdx, short[] shortIdx) {
            return new WaterBlockBucket(-1, -1, null, palette, byteIdx, shortIdx);
        }

        public int get(int lx, int lz) {
            if (uniformBodyId >= 0) return uniformBodyId;
            int bit = (lz << 5) | lx;
            if (singleBodyId >= 0) {
                return ((bitset[bit >>> 3] & (1 << (bit & 7))) != 0) ? singleBodyId : -1;
            }
            if (byteIdx != null) {
                return palette[byteIdx[bit] & 0xFF];
            }
            return palette[shortIdx[bit] & 0xFFFF];
        }

        public long estimatedArrayBytes() {
            long bytes = 0;
            if (bitset != null) bytes += bitset.length;
            if (palette != null) bytes += (long) palette.length * 4L;
            if (byteIdx != null) bytes += byteIdx.length;
            if (shortIdx != null) bytes += (long) shortIdx.length * 2L;
            return bytes;
        }

        public long estimatedObjectGraphBytes() {
            // Compressed-oops: 12B header + 2 ints (8B) + 4 refs (16B) = 36B -> 40B aligned
            long bytes = 40L;
            if (bitset != null) bytes += 16L + align8(bitset.length);
            if (palette != null) bytes += 16L + align8((long) palette.length * 4L);
            if (byteIdx != null) bytes += 16L + align8(byteIdx.length);
            if (shortIdx != null) bytes += 16L + align8((long) shortIdx.length * 2L);
            return bytes;
        }
    }

    /** Internal candidate basin passed into Pass 2 atomic block registration. */
    public record BasinCandidate(
        WaterBodyKind kind,
        SinkKind sinkKind,
        int sourceGeoBasinId,
        float rawSpillY,
        int coarseArea,
        int firstCellIdx,
        int minCellX, int minCellZ, int maxCellX, int maxCellZ,
        int seedBlockX, int seedBlockZ,
        int minBlockCount,
        int minDepth
    ) {}

    private static final class CandidateSeedOrder implements Comparator<BasinCandidate> {
        static final CandidateSeedOrder INSTANCE = new CandidateSeedOrder();

        @Override
        public int compare(BasinCandidate a, BasinCandidate b) {
            int c = Float.compare(b.rawSpillY(), a.rawSpillY());
            if (c != 0) return c;
            c = Integer.compare(b.coarseArea(), a.coarseArea());
            if (c != 0) return c;
            return Integer.compare(a.firstCellIdx(), b.firstCellIdx());
        }
    }

    private final int worldWidth;
    private final int worldDepth;
    private final int step;
    private final int gridW;
    private final int gridD;
    private final int cellCount;
    private final int bucketW;
    private final int bucketD;
    private final boolean hasPrimaryOcean;

    // Retained coarse arrays (251x251 = 63,001 cells -> 2,772,044 B exact payload)
    private final float[] routeFilledY;
    private final int[] receiver;
    private final int[] cellComponentId;
    private final int[] cellSinkId;
    private final int[] accumCells;
    private final double[] accumRunoff;
    private final float[] twiNorm;
    private final float[] handRaw;
    private final int[] acceptedBodyId;
    private final byte[] drainKind;
    private final byte[] coarseOwnership;
    private final byte[] isRiverCell;
    private final byte[] isMultiBodyTile;

    // Compact immutable 32x32 block-ownership buckets (replaces 23.84 MiB int[])
    private final WaterBlockBucket[] ownershipBuckets;
    // Compact immutable sparse 32x32 river/spillway/bank/pool overlay buckets
    private final HydroOverlayBucket[] overlayBuckets;

    // Immutable metadata registries
    private final List<WaterBodyRecord> waterBodies;
    private final List<BodyComponentRecord> bodyComponents;
    private final List<SinkRecord> sinks;
    private final List<SpillwayTraceRecord> spillwayTraces;
    private final List<RiverSegment> riverSegments;
    private final List<HydrologyValidationDiagnostic> validationDiagnostics;
    private final List<MultiBodyTileEntry> multiBodyTiles;
    private final List<LeakDiagnostic> leakDiagnostics;

    // Deterministic diagnostics
    private final int geoOceanCellsUnclaimed;
    private final int multiBodyOutletSkipped;
    private final int negativeHandCount;
    private final int wetlandPoolCount;
    private final int prunedSegmentCount;
    private final int spillwayDowngradeCount;
    private final int reconciliationIterations;

    private WorldHydrologyField(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        int bucketW, int bucketD, boolean hasPrimaryOcean,
        float[] routeFilledY, int[] receiver, int[] cellComponentId, int[] cellSinkId,
        int[] accumCells, double[] accumRunoff, float[] twiNorm, float[] handRaw,
        int[] acceptedBodyId, byte[] drainKind, byte[] coarseOwnership,
        byte[] isRiverCell, byte[] isMultiBodyTile,
        WaterBlockBucket[] ownershipBuckets, HydroOverlayBucket[] overlayBuckets,
        List<WaterBodyRecord> waterBodies, List<BodyComponentRecord> bodyComponents,
        List<SinkRecord> sinks, List<SpillwayTraceRecord> spillwayTraces,
        List<RiverSegment> riverSegments, List<HydrologyValidationDiagnostic> validationDiagnostics,
        List<MultiBodyTileEntry> multiBodyTiles, List<LeakDiagnostic> leakDiagnostics,
        int geoOceanCellsUnclaimed, int multiBodyOutletSkipped, int negativeHandCount,
        int wetlandPoolCount, int prunedSegmentCount, int spillwayDowngradeCount, int reconciliationIterations
    ) {
        this.worldWidth = worldWidth;
        this.worldDepth = worldDepth;
        this.step = step;
        this.gridW = gridW;
        this.gridD = gridD;
        this.cellCount = gridW * gridD;
        this.bucketW = bucketW;
        this.bucketD = bucketD;
        this.hasPrimaryOcean = hasPrimaryOcean;
        this.routeFilledY = routeFilledY;
        this.receiver = receiver;
        this.cellComponentId = cellComponentId;
        this.cellSinkId = cellSinkId;
        this.accumCells = accumCells;
        this.accumRunoff = accumRunoff;
        this.twiNorm = twiNorm;
        this.handRaw = handRaw;
        this.acceptedBodyId = acceptedBodyId;
        this.drainKind = drainKind;
        this.coarseOwnership = coarseOwnership;
        this.isRiverCell = isRiverCell;
        this.isMultiBodyTile = isMultiBodyTile;
        this.ownershipBuckets = ownershipBuckets;
        this.overlayBuckets = overlayBuckets;
        this.waterBodies = List.copyOf(waterBodies);
        this.bodyComponents = List.copyOf(bodyComponents);
        this.sinks = List.copyOf(sinks);
        this.spillwayTraces = List.copyOf(spillwayTraces);
        this.riverSegments = List.copyOf(riverSegments);
        this.validationDiagnostics = List.copyOf(validationDiagnostics);
        this.multiBodyTiles = List.copyOf(multiBodyTiles);
        this.leakDiagnostics = List.copyOf(leakDiagnostics);
        this.geoOceanCellsUnclaimed = geoOceanCellsUnclaimed;
        this.multiBodyOutletSkipped = multiBodyOutletSkipped;
        this.negativeHandCount = negativeHandCount;
        this.wetlandPoolCount = wetlandPoolCount;
        this.prunedSegmentCount = prunedSegmentCount;
        this.spillwayDowngradeCount = spillwayDowngradeCount;
        this.reconciliationIterations = reconciliationIterations;
    }

    /**
     * Construction-local unsigned-byte height memo cache for {@code [1..255]} (sentinel {@code 0}).
     * Values outside {@code [1..255]} bypass the cache so exact {@code int} returns are preserved.
     * Always released via {@link #release()} before {@link #build} returns (zero retained memory).
     */
    private static final class HeightMemoSampler implements BlockHeightSampler {
        private final int worldWidth;
        private final BlockHeightSampler delegate;
        private byte[] cache;

        HeightMemoSampler(int worldWidth, int worldDepth, BlockHeightSampler delegate) {
            long total = (long) worldWidth * (long) worldDepth;
            if (total > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("World block count exceeds array limit: " + total);
            }
            this.worldWidth = worldWidth;
            this.delegate = delegate;
            this.cache = new byte[(int) total];
        }

        @Override
        public int sampleBaseYInt(int wx, int wz) {
            int bi = wz * worldWidth + wx;
            int cv = cache[bi] & 0xFF;
            if (cv != 0) return cv;
            int y = delegate.sampleBaseYInt(wx, wz);
            if (y >= 1 && y <= 255) {
                cache[bi] = (byte) y;
            }
            return y;
        }

        void release() {
            this.cache = null;
        }
    }

    /**
     * Reusable primitive local-window BFS scratch for {@code proveBlockLevelOutlet(...)}.
     * Avoids allocating {@code ArrayDeque}, {@code HashMap}, boxed keys, and copied path arrays
     * per sill candidate while preserving exact FIFO BFS order and tie-breaking.
     */
    private static final class SpillwayBfsScratch {
        final int maxSteps;
        final int side;
        final int[] seenEpoch;
        final int[] qX;
        final int[] qZ;
        final int[] qDist;
        final int[] qY;
        final int[] qParent;
        final long[] bestPathBuf;
        int epoch = 0;

        SpillwayBfsScratch(int maxSteps) {
            this.maxSteps = maxSteps;
            this.side = maxSteps * 2 + 1;
            int winSize = side * side;
            this.seenEpoch = new int[winSize];
            this.qX = new int[winSize];
            this.qZ = new int[winSize];
            this.qDist = new int[winSize];
            this.qY = new int[winSize];
            this.qParent = new int[winSize];
            this.bestPathBuf = new long[maxSteps + 1];
        }

        int nextEpoch() {
            if (epoch == Integer.MAX_VALUE) {
                Arrays.fill(seenEpoch, 0);
                epoch = 1;
            } else {
                epoch++;
            }
            return epoch;
        }
    }

    /**
     * Builds the Stage 3/4 hydrology field directly from a frozen {@link WorldGeographyField}
     * and V7 terrain/climate samplers using the default {@link #MAX_SPILLWAY_SEARCH_BLOCKS}
     * (without Pass 4b {@code WETLAND_POOL} biome predicate).
     */
    public static WorldHydrologyField build(
        WorldGeographyField geo,
        ClimateSampler climateSampler,
        BlockHeightSampler blockHeightSampler
    ) {
        return build(geo, climateSampler, blockHeightSampler, null, MAX_SPILLWAY_SEARCH_BLOCKS, false);
    }

    /**
     * Builds the Stage 3 hydrology field with an explicit spillway BFS search cap (Pass 1-3,
     * keeping Stage 3b hash comparison isolated from Stage 4 rivers).
     */
    public static WorldHydrologyField build(
        WorldGeographyField geo,
        ClimateSampler climateSampler,
        BlockHeightSampler blockHeightSampler,
        int maxSpillwaySearchBlocks
    ) {
        return build(geo, climateSampler, blockHeightSampler, null, maxSpillwaySearchBlocks, false);
    }

    /**
     * Full E5.5 V7 world hydrology builder executing Pass 1, Pass 2, Pass 3, Pass 4a
     * (spillway realization, rivers, {@code corridor(S)}, 9-check validator), and Pass 4b
     * (Static Moor {@code WETLAND_POOL}s when {@code staticMoorPredicate != null}).
     */
    public static WorldHydrologyField buildFullV7(
        WorldGeographyField geo,
        ClimateSampler climateSampler,
        BlockHeightSampler blockHeightSampler,
        StaticMoorPredicate staticMoorPredicate
    ) {
        return build(geo, climateSampler, blockHeightSampler, staticMoorPredicate, MAX_SPILLWAY_SEARCH_BLOCKS, true);
    }

    private static WorldHydrologyField build(
        WorldGeographyField geo,
        ClimateSampler climateSampler,
        BlockHeightSampler blockHeightSampler,
        StaticMoorPredicate staticMoorPredicate,
        int maxSpillwaySearchBlocks,
        boolean enablePass4
    ) {
        if (maxSpillwaySearchBlocks < 1) {
            throw new IllegalArgumentException("maxSpillwaySearchBlocks must be >= 1, got " + maxSpillwaySearchBlocks);
        }
        int worldWidth = geo.getWorldWidth();
        int worldDepth = geo.getWorldDepth();
        int step = geo.getStep();
        int gridW = geo.getGridWidth();
        int gridD = geo.getGridDepth();
        int n = gridW * gridD;

        float[] baseY = new float[n];
        float[] moisture = new float[n];
        float[] slope = new float[n];
        boolean[] primarySeed = new boolean[n];
        boolean[] secondaryFlag = new boolean[n];
        boolean[] alpineT3Flag = new boolean[n];
        boolean[] inlandDepFlag = new boolean[n];

        for (int iz = 0; iz < gridD; iz++) {
            int wz = Math.min(iz * step, worldDepth - 1);
            for (int ix = 0; ix < gridW; ix++) {
                int wx = Math.min(ix * step, worldWidth - 1);
                int idx = iz * gridW + ix;
                baseY[idx] = geo.getPreRiverYAtCell(ix, iz);
                moisture[idx] = (float) climateSampler.sample(wx, wz).moisture();
                slope[idx] = geo.getSlopeAtCell(ix, iz);
                byte f = geo.getFlagsAtCell(ix, iz);
                primarySeed[idx] = (f & WorldGeographyField.FLAG_MAIN_OCEAN) != 0;
                secondaryFlag[idx] = (f & WorldGeographyField.FLAG_SECONDARY_OCEAN) != 0;
                alpineT3Flag[idx] = (f & WorldGeographyField.FLAG_ALPINE_BASIN_COHERENT) != 0;
                inlandDepFlag[idx] = (f & WorldGeographyField.FLAG_INLAND_DEPRESSION) != 0
                    || geo.getDepressionDepthAtCell(ix, iz) > 0.0f;
            }
        }

        // Construction-local temporary byte[] height cache (5.96 MiB at 2500x2500), always released pre-return.
        HeightMemoSampler memoSampler = new HeightMemoSampler(worldWidth, worldDepth, blockHeightSampler);
        try {
            // Pass 1: 8-connected minimax Priority-Flood + candidate basin discovery
            PriorityFloodResult pf = HydrologyRouter.computePriorityFlood8(gridW, gridD, baseY, primarySeed, SEA_LEVEL);
            List<BasinCandidate> candidates = extractCandidates(
                worldWidth, worldDepth, step, gridW, gridD,
                baseY, pf.filledY(), secondaryFlag, alpineT3Flag, inlandDepFlag,
                geo, memoSampler
            );

            return buildFromInputsInternal(
                worldWidth, worldDepth, step, gridW, gridD,
                baseY, pf.filledY(), pf.hasPrimaryOcean(), primarySeed,
                moisture, slope, candidates, memoSampler, maxSpillwaySearchBlocks,
                geo, staticMoorPredicate, enablePass4
            );
        } finally {
            memoSampler.release();
        }
    }

    /**
     * Builds the Stage 3 hydrology field directly from synthetic arrays and candidates
     * (used by permanent Stage 3 unit tests) using the default {@link #MAX_SPILLWAY_SEARCH_BLOCKS}.
     */
    public static WorldHydrologyField buildFromInputs(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean hasPrimaryOcean, boolean[] primaryOceanCellMask,
        float[] moisture, float[] slope, List<BasinCandidate> candidatesInput,
        BlockHeightSampler blockHeightSampler
    ) {
        return buildFromInputs(
            worldWidth, worldDepth, step, gridW, gridD,
            baseY, filledY, hasPrimaryOcean, primaryOceanCellMask,
            moisture, slope, candidatesInput, blockHeightSampler, MAX_SPILLWAY_SEARCH_BLOCKS
        );
    }

    /**
     * Builds the Stage 3 hydrology field directly from synthetic arrays and candidates with an
     * explicit spillway BFS search cap.
     */
    public static WorldHydrologyField buildFromInputs(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean hasPrimaryOcean, boolean[] primaryOceanCellMask,
        float[] moisture, float[] slope, List<BasinCandidate> candidatesInput,
        BlockHeightSampler blockHeightSampler, int maxSpillwaySearchBlocks
    ) {
        return buildFromInputsInternal(
            worldWidth, worldDepth, step, gridW, gridD,
            baseY, filledY, hasPrimaryOcean, primaryOceanCellMask,
            moisture, slope, candidatesInput, blockHeightSampler, maxSpillwaySearchBlocks,
            null, null, false
        );
    }

    /** Builds synthetic Pass 1-4a worlds for Stage 4 unit tests (spillway realization, rivers, validator). */
    public static WorldHydrologyField buildFullFromInputs(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean hasPrimaryOcean, boolean[] primaryOceanCellMask,
        float[] moisture, float[] slope, List<BasinCandidate> candidatesInput,
        BlockHeightSampler blockHeightSampler, int maxSpillwaySearchBlocks
    ) {
        return buildFromInputsInternal(
            worldWidth, worldDepth, step, gridW, gridD,
            baseY, filledY, hasPrimaryOcean, primaryOceanCellMask,
            moisture, slope, candidatesInput, blockHeightSampler, maxSpillwaySearchBlocks,
            null, null, true
        );
    }

    private static WorldHydrologyField buildFromInputsInternal(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean hasPrimaryOcean, boolean[] primaryOceanCellMask,
        float[] moisture, float[] slope, List<BasinCandidate> candidatesInput,
        BlockHeightSampler blockHeightSampler, int maxSpillwaySearchBlocks,
        WorldGeographyField geo, StaticMoorPredicate staticMoorPredicate, boolean enablePass4
    ) {
        if (maxSpillwaySearchBlocks < 1) {
            throw new IllegalArgumentException("maxSpillwaySearchBlocks must be >= 1, got " + maxSpillwaySearchBlocks);
        }
        int n = gridW * gridD;
        long totalBlocks = (long) worldWidth * (long) worldDepth;
        if (totalBlocks > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("World block count exceeds array limit: " + totalBlocks);
        }

        // Temporary Pass 2 block-ownership array (short[] = 11.92 MiB at 2500x2500, released before return!)
        short[] claimedShort = new short[(int) totalBlocks];
        Arrays.fill(claimedShort, (short) -1);
        int[] claimedInt = null; // widened only if bodyId > 32767

        int[] stamp = new int[(int) totalBlocks];
        int epoch = 0;

        List<WaterBodyRecord> bodies = new ArrayList<>();
        // Reserved bodyId = 0 slot for PRIMARY_OCEAN
        int oceanMinX = worldWidth, oceanMinZ = worldDepth, oceanMaxX = -1, oceanMaxZ = -1;
        int oceanMinBed = MAX_TERRAIN_Y, oceanCount = 0;

        // Pass 2a: Pre-claim PRIMARY_OCEAN blocks (4-connected flood over baseYInt < SEA_LEVEL)
        if (hasPrimaryOcean && primaryOceanCellMask != null) {
            epoch++;
            ArrayDeque<Integer> q = new ArrayDeque<>();
            for (int iz = 0; iz < gridD; iz++) {
                for (int ix = 0; ix < gridW; ix++) {
                    int idx = iz * gridW + ix;
                    if (!primaryOceanCellMask[idx]) continue;
                    int x0 = tileMin(ix, step);
                    int x1 = tileMax(ix, step, gridW, worldWidth);
                    int z0 = tileMin(iz, step);
                    int z1 = tileMax(iz, step, gridD, worldDepth);
                    int seedX = Math.min(ix * step, worldWidth - 1);
                    int seedZ = Math.min(iz * step, worldDepth - 1);
                    if (blockHeightSampler.sampleBaseYInt(seedX, seedZ) < SEA_LEVEL) {
                        int bIdx = seedZ * worldWidth + seedX;
                        if (stamp[bIdx] != epoch) {
                            stamp[bIdx] = epoch;
                            q.addLast(bIdx);
                        }
                    } else {
                        for (int wz = z0; wz <= z1; wz++) {
                            for (int wx = x0; wx <= x1; wx++) {
                                if (blockHeightSampler.sampleBaseYInt(wx, wz) < SEA_LEVEL) {
                                    int bIdx = wz * worldWidth + wx;
                                    if (stamp[bIdx] != epoch) {
                                        stamp[bIdx] = epoch;
                                        q.addLast(bIdx);
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            while (!q.isEmpty()) {
                int bIdx = q.pollFirst();
                int wx = bIdx % worldWidth;
                int wz = bIdx / worldWidth;
                int y = blockHeightSampler.sampleBaseYInt(wx, wz);
                if (y >= SEA_LEVEL) continue;
                claimedShort[bIdx] = PRIMARY_OCEAN_BODY_ID;
                oceanCount++;
                if (y < oceanMinBed) oceanMinBed = y;
                if (wx < oceanMinX) oceanMinX = wx;
                if (wx > oceanMaxX) oceanMaxX = wx;
                if (wz < oceanMinZ) oceanMinZ = wz;
                if (wz > oceanMaxZ) oceanMaxZ = wz;

                for (int d = 0; d < 4; d++) {
                    int nx = wx + DX4[d];
                    int nz = wz + DZ4[d];
                    if (nx < 0 || nx >= worldWidth || nz < 0 || nz >= worldDepth) continue;
                    int nIdx = nz * worldWidth + nx;
                    if (stamp[nIdx] == epoch) continue;
                    stamp[nIdx] = epoch;
                    if (blockHeightSampler.sampleBaseYInt(nx, nz) < SEA_LEVEL) {
                        q.addLast(nIdx);
                    }
                }
            }
        }

        boolean oceanActuallyPresent = hasPrimaryOcean && oceanCount > 0;
        bodies.add(new WaterBodyRecord(
            PRIMARY_OCEAN_BODY_ID, WaterBodyKind.PRIMARY_OCEAN,
            oceanActuallyPresent ? 0 : -1, SEA_LEVEL,
            oceanActuallyPresent ? oceanMinBed : SEA_LEVEL,
            oceanActuallyPresent ? Math.max(0, SEA_LEVEL - oceanMinBed) : 0,
            oceanActuallyPresent ? oceanMinX : -1, oceanActuallyPresent ? oceanMinZ : -1,
            oceanActuallyPresent ? oceanMaxX : -1, oceanActuallyPresent ? oceanMaxZ : -1,
            oceanCount,
            oceanActuallyPresent ? PRIMARY_OCEAN_SINK_ID : -1,
            -1, List.of(), List.of()
        ));

        // Pass 2b: Sort remaining candidates canonically & run nested-safe atomic validation
        List<BasinCandidate> candidates = new ArrayList<>(candidatesInput);
        candidates.sort(CandidateSeedOrder.INSTANCE);
        List<LeakDiagnostic> leakDiagnostics = new ArrayList<>();
        List<SinkKind> bodySinkKinds = new ArrayList<>();
        bodySinkKinds.add(SinkKind.PRIMARY_OCEAN); // slot 0

        for (int ci = 0; ci < candidates.size(); ci++) {
            BasinCandidate cand = candidates.get(ci);
            int seedIdx = cand.seedBlockZ() * worldWidth + cand.seedBlockX();
            if (getClaimed(claimedShort, claimedInt, seedIdx) != -1) {
                continue; // deepest interior seed already claimed by a higher accepted body
            }

            int candidateY = (int) Math.floor(cand.rawSpillY());
            int padMinX = Math.max(0, tileMin(cand.minCellX(), step) - 10);
            int padMaxX = Math.min(worldWidth - 1, tileMax(cand.maxCellX(), step, gridW, worldWidth) + 10);
            int padMinZ = Math.max(0, tileMin(cand.minCellZ(), step) - 10);
            int padMaxZ = Math.min(worldDepth - 1, tileMax(cand.maxCellZ(), step, gridD, worldDepth) + 10);

            int seedY = blockHeightSampler.sampleBaseYInt(cand.seedBlockX(), cand.seedBlockZ());
            if (candidateY - seedY < cand.minDepth()) {
                continue;
            }

            epoch++;
            ValidationAttempt attempt = attemptAtomicLakeFill(
                worldWidth, worldDepth, cand.seedBlockX(), cand.seedBlockZ(),
                candidateY, padMinX, padMinZ, padMaxX, padMaxZ,
                cand.minBlockCount(), cand.minDepth(), ci,
                claimedShort, claimedInt, stamp, epoch, blockHeightSampler
            );

            if (!attempt.accepted) {
                if (attempt.repLeak != null) {
                    leakDiagnostics.add(attempt.repLeak);
                }
                // Single integerized safeY retry if a leaking rim notch exists and lowers strictly
                if (attempt.minLeakRimY != Integer.MAX_VALUE
                        && attempt.minLeakRimY < candidateY
                        && attempt.minLeakRimY - seedY >= cand.minDepth()) {
                    int safeY = attempt.minLeakRimY;
                    epoch++;
                    attempt = attemptAtomicLakeFill(
                        worldWidth, worldDepth, cand.seedBlockX(), cand.seedBlockZ(),
                        safeY, padMinX, padMinZ, padMaxX, padMaxZ,
                        cand.minBlockCount(), cand.minDepth(), ci,
                        claimedShort, claimedInt, stamp, epoch, blockHeightSampler
                    );
                    if (!attempt.accepted) {
                        if (attempt.repLeak != null) {
                            leakDiagnostics.add(attempt.repLeak);
                        }
                        continue; // reject atomically
                    }
                    candidateY = safeY;
                } else {
                    continue; // reject atomically (no partial nested acceptance!)
                }
            }

            // Accepted! Stamp exact wetted footprint into temporary ownership array
            int newBodyId = bodies.size();
            if (newBodyId > Short.MAX_VALUE && claimedInt == null) {
                claimedInt = widenShortToInt(claimedShort);
            }
            for (int k = 0; k < attempt.wettedCount; k++) {
                int bIdx = attempt.wettedBlocks[k];
                if (claimedInt != null) {
                    claimedInt[bIdx] = newBodyId;
                } else {
                    claimedShort[bIdx] = (short) newBodyId;
                }
            }
            bodies.add(new WaterBodyRecord(
                newBodyId, cand.kind(), cand.sourceGeoBasinId(), candidateY,
                attempt.minBedY, candidateY - attempt.minBedY,
                attempt.minX, attempt.minZ, attempt.maxX, attempt.maxZ,
                attempt.wettedCount, -1, -1, List.of(), List.of()
            ));
            bodySinkKinds.add(cand.sinkKind());
        }

        // Pass 2c: Full Voronoi-tile projection (resolves B1, MULTI_BODY_DIVIDE, and M3 PRIMARY_OCEAN)
        byte[] coarseOwnership = new byte[n];
        int[] acceptedBodyId = new int[n];
        Arrays.fill(acceptedBodyId, -1);
        byte[] isMultiBodyTile = new byte[n];
        boolean[] isMultiBodyBool = new boolean[n];
        float[] routeFilledY = new float[n];
        List<MultiBodyTileEntry> multiBodyTiles = new ArrayList<>();
        int geoOceanCellsUnclaimed = 0;

        for (int iz = 0; iz < gridD; iz++) {
            int z0 = tileMin(iz, step);
            int z1 = tileMax(iz, step, gridD, worldDepth);
            for (int ix = 0; ix < gridW; ix++) {
                int x0 = tileMin(ix, step);
                int x1 = tileMax(ix, step, gridW, worldWidth);
                int u = iz * gridW + ix;
                int tileBlocks = (x1 - x0 + 1) * (z1 - z0 + 1);
                int claimedCount = 0;
                int firstBody = -1;
                boolean multi = false;
                TreeSet<Integer> distinctBodies = null;

                for (int wz = z0; wz <= z1; wz++) {
                    int row = wz * worldWidth;
                    for (int wx = x0; wx <= x1; wx++) {
                        int owner = getClaimed(claimedShort, claimedInt, row + wx);
                        if (owner < 0) continue;
                        claimedCount++;
                        if (firstBody == -1) {
                            firstBody = owner;
                        } else if (owner != firstBody) {
                            if (!multi) {
                                multi = true;
                                distinctBodies = new TreeSet<>();
                                distinctBodies.add(firstBody);
                            }
                            distinctBodies.add(owner);
                        }
                    }
                }

                if (claimedCount == 0) {
                    coarseOwnership[u] = (byte) CoarseCellOwnership.UNOWNED.ordinal();
                    acceptedBodyId[u] = -1;
                    routeFilledY[u] = HydrologyRouter.normalizeZero(filledY[u]);
                    if (primaryOceanCellMask != null && primaryOceanCellMask[u]) {
                        geoOceanCellsUnclaimed++;
                    }
                } else if (multi) {
                    coarseOwnership[u] = (byte) CoarseCellOwnership.PARTIALLY_OWNED.ordinal();
                    acceptedBodyId[u] = -1;
                    isMultiBodyTile[u] = 1;
                    isMultiBodyBool[u] = true;
                    routeFilledY[u] = HydrologyRouter.normalizeZero(filledY[u]);
                    multiBodyTiles.add(new MultiBodyTileEntry(u, List.copyOf(distinctBodies)));
                } else if (claimedCount == tileBlocks) {
                    coarseOwnership[u] = (byte) CoarseCellOwnership.FULLY_OWNED.ordinal();
                    acceptedBodyId[u] = firstBody;
                    routeFilledY[u] = (firstBody == PRIMARY_OCEAN_BODY_ID)
                        ? (float) SEA_LEVEL
                        : (float) bodies.get(firstBody).waterSurfaceY();
                } else {
                    coarseOwnership[u] = (byte) CoarseCellOwnership.PARTIALLY_OWNED.ordinal();
                    acceptedBodyId[u] = firstBody;
                    routeFilledY[u] = (firstBody == PRIMARY_OCEAN_BODY_ID)
                        ? (float) SEA_LEVEL
                        : (float) bodies.get(firstBody).waterSurfaceY();
                }
            }
        }

        // Convert temporary claimedBlockOwner into compact immutable 32x32 WaterBlockBuckets and release temp arrays!
        int bucketW = (worldWidth + BUCKET_SIZE - 1) / BUCKET_SIZE;
        int bucketD = (worldDepth + BUCKET_SIZE - 1) / BUCKET_SIZE;
        WaterBlockBucket[] buckets = compressOwnershipBuckets(worldWidth, worldDepth, bucketW, bucketD, claimedShort, claimedInt);
        // Temporary full-world arrays go unreachable right after bucket compression.
        claimedShort = null;
        claimedInt = null;
        stamp = null;

        // Pass 3: Partition components, run proveBlockLevelOutlet(F) -> SpillwayTraceRecord, then authoritative route!
        // Count multi-body tiles once (avoids O(components * grid) rescan)
        int multiBodyOutletSkipped = 0;
        for (MultiBodyTileEntry entry : multiBodyTiles) {
            multiBodyOutletSkipped += entry.bodyIds().size();
        }
        List<SpillwayTraceRecord> spillwayTraces = new ArrayList<>();
        Map<Integer, ProvenOutlet> provenByComp = new HashMap<>();

        // Pre-partition components matching HydrologyRouter strictly so traceIds match componentId asc
        List<int[]> preComps = prePartitionBodyComponents(gridW, gridD, routeFilledY, acceptedBodyId, isMultiBodyBool);
        SpillwayBfsScratch bfsScratch = null;
        for (int cId = 0; cId < preComps.size(); cId++) {
            int[] cells = preComps.get(cId);
            int owner = acceptedBodyId[cells[0]];
            if (owner <= PRIMARY_OCEAN_BODY_ID) continue; // PRIMARY_OCEAN is always terminal
            int waterY = bodies.get(owner).waterSurfaceY();
            if (!hasEligibleOutletNeighbor(cells, waterY, gridW, gridD, coarseOwnership, acceptedBodyId, routeFilledY)) {
                continue; // Zero eligible Case A or Case B coarse 8-neighbors -> no valid outlet possible
            }
            if (bfsScratch == null) {
                bfsScratch = new SpillwayBfsScratch(maxSpillwaySearchBlocks);
            }
            SpillwayTraceRecord trace = proveBlockLevelOutlet(
                cId, owner, waterY, cells, worldWidth, worldDepth, step, gridW, gridD,
                coarseOwnership, acceptedBodyId, routeFilledY,
                buckets, bucketW, blockHeightSampler, spillwayTraces.size(), bfsScratch
            );
            if (trace != null) {
                spillwayTraces.add(trace);
                provenByComp.put(cId, new ProvenOutlet(
                    trace.originCellIdx(), trace.targetCellIdx(), trace.traceId(), -1
                ));
            }
        }
        bfsScratch = null;

        OutletLookup outletLookup = (cId, bodyId, cells) -> provenByComp.get(cId);
        byte[] isRiverCell = new byte[n]; // Stage 4 populates active streams
        SinkKind[] bodySinkKindArr = bodySinkKinds.toArray(new SinkKind[0]);

        RoutingResult routed = HydrologyRouter.routeFromOwnership(
            gridW, gridD, step, baseY, routeFilledY, acceptedBodyId, isMultiBodyBool,
            oceanActuallyPresent, moisture, slope, bodySinkKindArr, null, outletLookup
        );

        // Populate immutable WaterBodyRecord.componentIds lists
        Map<Integer, List<Integer>> compsByBody = new HashMap<>();
        for (BodyComponentRecord bc : routed.bodyComponents()) {
            compsByBody.computeIfAbsent(bc.bodyId(), k -> new ArrayList<>()).add(bc.componentId());
        }
        List<WaterBodyRecord> finalBodies = new ArrayList<>(bodies.size());
        for (WaterBodyRecord wb : bodies) {
            List<Integer> cList = compsByBody.getOrDefault(wb.bodyId(), List.of());
            finalBodies.add(new WaterBodyRecord(
                wb.bodyId(), wb.kind(), wb.sourceGeoBasinId(), wb.waterSurfaceY(),
                wb.minBedY(), wb.maxDepth(),
                wb.minBlockX(), wb.minBlockZ(), wb.maxBlockX(), wb.maxBlockZ(),
                wb.wettedBlockCount(), wb.targetSinkId(), wb.mainstemSegmentId(),
                List.copyOf(cList), wb.segmentIds()
            ));
        }

        HydrologyPass4Builder.Pass4Result p4 = HydrologyPass4Builder.buildPass4(
            worldWidth, worldDepth, step, gridW, gridD, bucketW, bucketD, oceanActuallyPresent,
            baseY, routeFilledY, acceptedBodyId, isMultiBodyBool, coarseOwnership,
            moisture, slope, bodySinkKindArr, buckets, finalBodies, spillwayTraces, routed,
            blockHeightSampler, geo, staticMoorPredicate, enablePass4
        );

        RoutingResult fr = p4.routing();
        return new WorldHydrologyField(
            worldWidth, worldDepth, step, gridW, gridD, bucketW, bucketD, oceanActuallyPresent,
            routeFilledY, fr.receiver(), fr.cellComponentId(), fr.cellSinkId(),
            fr.accumCells(), fr.accumRunoff(), fr.twiNorm(), fr.handRaw(),
            acceptedBodyId, fr.drainKind(), coarseOwnership, p4.isRiverCell(), isMultiBodyTile,
            buckets, p4.overlayBuckets(), p4.waterBodies(), p4.bodyComponents(), fr.sinks(),
            p4.spillwayTraces(), p4.riverSegments(), p4.diagnostics(),
            multiBodyTiles, leakDiagnostics, geoOceanCellsUnclaimed, multiBodyOutletSkipped,
            fr.negativeHandCount(), p4.wetlandPoolCount(), p4.prunedSegmentCount(),
            p4.spillwayDowngradeCount(), p4.reconciliationIterations()
        );
    }

    private static final class ValidationAttempt {
        final boolean accepted;
        final int[] wettedBlocks;
        final int wettedCount;
        final int minBedY;
        final int minX, minZ, maxX, maxZ;
        final int minLeakRimY;
        final LeakDiagnostic repLeak;

        ValidationAttempt(boolean accepted, int[] wettedBlocks, int wettedCount,
                          int minBedY, int minX, int minZ, int maxX, int maxZ,
                          int minLeakRimY, LeakDiagnostic repLeak) {
            this.accepted = accepted;
            this.wettedBlocks = wettedBlocks;
            this.wettedCount = wettedCount;
            this.minBedY = minBedY;
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.minLeakRimY = minLeakRimY;
            this.repLeak = repLeak;
        }
    }

    private static ValidationAttempt attemptAtomicLakeFill(
        int worldWidth, int worldDepth, int seedX, int seedZ,
        int candidateY, int padMinX, int padMinZ, int padMaxX, int padMaxZ,
        int minBlockCount, int minDepth, int candidateOrder,
        short[] claimedShort, int[] claimedInt, int[] stamp, int epoch,
        BlockHeightSampler blockHeightSampler
    ) {
        int seedIdx = seedZ * worldWidth + seedX;
        if (getClaimed(claimedShort, claimedInt, seedIdx) != -1) {
            return new ValidationAttempt(false, null, 0, candidateY, 0, 0, 0, 0, Integer.MAX_VALUE, null);
        }
        int seedY = blockHeightSampler.sampleBaseYInt(seedX, seedZ);
        if (seedY >= candidateY) {
            return new ValidationAttempt(false, null, 0, seedY, 0, 0, 0, 0, Integer.MAX_VALUE, null);
        }

        int cap = Math.max(64, Math.min((padMaxX - padMinX + 1) * (padMaxZ - padMinZ + 1), 4096));
        int[] wetted = new int[cap];
        int head = 0, tail = 0;
        stamp[seedIdx] = epoch;
        wetted[tail++] = seedIdx;

        int minBed = seedY;
        int minX = seedX, maxX = seedX, minZ = seedZ, maxZ = seedZ;
        boolean failed = false;
        boolean collided = false;
        int minLeakRimY = Integer.MAX_VALUE;
        LeakDiagnostic repLeak = null;

        while (head < tail) {
            int bIdx = wetted[head++];
            int wx = bIdx % worldWidth;
            int wz = bIdx / worldWidth;
            if (wx == 0 || wx == worldWidth - 1 || wz == 0 || wz == worldDepth - 1
                    || wx == padMinX || wx == padMaxX || wz == padMinZ || wz == padMaxZ) {
                failed = true;
                int rimY = blockHeightSampler.sampleBaseYInt(wx, wz);
                if (rimY < minLeakRimY) minLeakRimY = rimY;
                repLeak = pickTieLeak(repLeak, candidateOrder, wx, wz, rimY, true);
                continue;
            }

            // 4-connected fill + collision detection
            for (int d = 0; d < 4; d++) {
                int nx = wx + DX4[d];
                int nz = wz + DZ4[d];
                int nIdx = nz * worldWidth + nx;
                int owner = getClaimed(claimedShort, claimedInt, nIdx);
                if (owner != -1) {
                    failed = true;
                    collided = true;
                    int ny = blockHeightSampler.sampleBaseYInt(nx, nz);
                    repLeak = pickTieLeak(repLeak, candidateOrder, nx, nz, ny, true);
                    continue;
                }
                if (stamp[nIdx] == epoch) continue;
                int ny = blockHeightSampler.sampleBaseYInt(nx, nz);
                if (ny < candidateY) {
                    stamp[nIdx] = epoch;
                    if (tail == wetted.length) wetted = Arrays.copyOf(wetted, wetted.length << 1);
                    wetted[tail++] = nIdx;
                    if (ny < minBed) minBed = ny;
                    if (nx < minX) minX = nx;
                    if (nx > maxX) maxX = nx;
                    if (nz < minZ) minZ = nz;
                    if (nz > maxZ) maxZ = nz;
                }
            }
        }

        // 8-neighbor rim & dual-cardinal-bridge diagonal leak check on every wetted block
        for (int i = 0; i < tail; i++) {
            int bIdx = wetted[i];
            int wx = bIdx % worldWidth;
            int wz = bIdx / worldWidth;

            // Cardinal check for any claimed/lower block outside the wetted set
            for (int d = 0; d < 4; d++) {
                int nx = wx + DX4[d];
                int nz = wz + DZ4[d];
                if (nx < 0 || nx >= worldWidth || nz < 0 || nz >= worldDepth) {
                    failed = true;
                    continue;
                }
                int nIdx = nz * worldWidth + nx;
                if (stamp[nIdx] == epoch) continue;
                int owner = getClaimed(claimedShort, claimedInt, nIdx);
                int ny = blockHeightSampler.sampleBaseYInt(nx, nz);
                if (owner != -1) {
                    failed = true;
                    collided = true;
                    repLeak = pickTieLeak(repLeak, candidateOrder, nx, nz, ny, true);
                } else if (ny < candidateY) {
                    failed = true;
                    if (ny < minLeakRimY) minLeakRimY = ny;
                    repLeak = pickTieLeak(repLeak, candidateOrder, nx, nz, ny, true);
                }
            }

            // Diagonal check: low or claimed diagonal leaks unless BOTH cardinal bridges >= candidateY and unclaimed
            for (int d = 4; d < 8; d++) {
                int dx = DX8[d];
                int dz = DZ8[d];
                int nx = wx + dx;
                int nz = wz + dz;
                if (nx < 0 || nx >= worldWidth || nz < 0 || nz >= worldDepth) {
                    failed = true;
                    continue;
                }
                int nIdx = nz * worldWidth + nx;
                if (stamp[nIdx] == epoch) continue;
                int nOwner = getClaimed(claimedShort, claimedInt, nIdx);
                int ny = blockHeightSampler.sampleBaseYInt(nx, nz);
                boolean diagThreat = (nOwner != -1) || (ny < candidateY);
                if (!diagThreat) continue;

                int bx1 = wx + dx, bz1 = wz;
                int bx2 = wx, bz2 = wz + dz;
                int bi1 = bz1 * worldWidth + bx1;
                int bi2 = bz2 * worldWidth + bx2;
                boolean bridge1Solid = getClaimed(claimedShort, claimedInt, bi1) == -1
                    && blockHeightSampler.sampleBaseYInt(bx1, bz1) >= candidateY;
                boolean bridge2Solid = getClaimed(claimedShort, claimedInt, bi2) == -1
                    && blockHeightSampler.sampleBaseYInt(bx2, bz2) >= candidateY;
                if (!bridge1Solid || !bridge2Solid) {
                    failed = true;
                    if (nOwner != -1) {
                        collided = true;
                    } else if (ny < minLeakRimY) {
                        minLeakRimY = ny;
                    }
                    repLeak = pickTieLeak(repLeak, candidateOrder, nx, nz, ny, false);
                }
            }
        }

        boolean meetsSize = tail >= minBlockCount && (candidateY - minBed) >= minDepth;
        // Strict C7 / nested non-collision rule: retry only if a lower rim notch exists (never if pure collision)
        int retryRim = (collided && minLeakRimY == Integer.MAX_VALUE) ? Integer.MAX_VALUE : minLeakRimY;
        return new ValidationAttempt(!failed && meetsSize, wetted, tail, minBed, minX, minZ, maxX, maxZ, retryRim, repLeak);
    }

    private static LeakDiagnostic pickTieLeak(
        LeakDiagnostic current, int order, int wx, int wz, int rimY, boolean cardinal
    ) {
        if (current == null) return new LeakDiagnostic(order, wx, wz, rimY, cardinal);
        if (rimY != current.rimBaseYInt()) {
            return (rimY < current.rimBaseYInt()) ? new LeakDiagnostic(order, wx, wz, rimY, cardinal) : current;
        }
        if (cardinal != current.cardinal()) {
            return cardinal ? new LeakDiagnostic(order, wx, wz, rimY, true) : current;
        }
        if (wz != current.wz()) {
            return (wz < current.wz()) ? new LeakDiagnostic(order, wx, wz, rimY, cardinal) : current;
        }
        return (wx < current.wx()) ? new LeakDiagnostic(order, wx, wz, rimY, cardinal) : current;
    }

    /**
     * Exact component-level early rejection guard: a valid Case A or Case B outlet requires an
     * 8-neighbor {@code v} of some cell {@code u} in {@code compCells} that is either
     * (A) {@code UNOWNED} with {@code routeFilledY[v] < waterSurfaceY}, or
     * (B) {@code PRIMARY_OCEAN} when {@code waterSurfaceY == SEA_LEVEL}.
     */
    private static boolean hasEligibleOutletNeighbor(
        int[] compCells, int waterSurfaceY, int gridW, int gridD,
        byte[] coarseOwnership, int[] acceptedBodyId, float[] routeFilledY
    ) {
        byte unownedOrd = (byte) CoarseCellOwnership.UNOWNED.ordinal();
        for (int u : compCells) {
            int ux = u % gridW;
            int uz = u / gridW;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                int v = vz * gridW + vx;
                if (coarseOwnership[v] == unownedOrd && routeFilledY[v] < waterSurfaceY) {
                    return true;
                }
                if (waterSurfaceY == SEA_LEVEL && acceptedBodyId[v] == PRIMARY_OCEAN_BODY_ID) {
                    return true;
                }
            }
        }
        return false;
    }

    private static SpillwayTraceRecord proveBlockLevelOutlet(
        int componentId, int bodyId, int waterSurfaceY, int[] compCells,
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        byte[] coarseOwnership, int[] acceptedBodyId,
        float[] routeFilledY, WaterBlockBucket[] buckets, int bucketW,
        BlockHeightSampler blockHeightSampler, int nextTraceId, SpillwayBfsScratch scratch
    ) {
        // Winning tuple: (dist asc, baseYInt(e) asc, routeFilledY[v] asc, originU asc, v asc, r_z asc, r_x asc, e_z asc, e_x asc)
        int bestDist = Integer.MAX_VALUE;
        int bestEndY = Integer.MAX_VALUE;
        float bestTargetRouteY = Float.POSITIVE_INFINITY;
        int bestU = Integer.MAX_VALUE, bestV = Integer.MAX_VALUE;
        int bestRz = Integer.MAX_VALUE, bestRx = Integer.MAX_VALUE;
        int bestEz = Integer.MAX_VALUE, bestEx = Integer.MAX_VALUE;
        boolean bestTargetsOcean = false;
        int bestPathLen = 0;

        byte unownedOrd = (byte) CoarseCellOwnership.UNOWNED.ordinal();
        int maxSteps = scratch.maxSteps;
        int side = scratch.side;
        int[] seenEpoch = scratch.seenEpoch;
        int[] qX = scratch.qX;
        int[] qZ = scratch.qZ;
        int[] qDist = scratch.qDist;
        int[] qY = scratch.qY;
        int[] qParent = scratch.qParent;
        long[] bestPathBuf = scratch.bestPathBuf;
        int startLocal = maxSteps * side + maxSteps;

        for (int u : compCells) {
            int ux = u % gridW;
            int uz = u / gridW;
            int x0 = tileMin(ux, step), x1 = tileMax(ux, step, gridW, worldWidth);
            int z0 = tileMin(uz, step), z1 = tileMax(uz, step, gridD, worldDepth);

            for (int wz = z0; wz <= z1; wz++) {
                for (int wx = x0; wx <= x1; wx++) {
                    if (lookupBucket(buckets, bucketW, wx, wz) != bodyId) continue;

                    for (int d = 0; d < 4; d++) {
                        int rx = wx + DX4[d];
                        int rz = wz + DZ4[d];
                        if (rx < 0 || rx >= worldWidth || rz < 0 || rz >= worldDepth) continue;
                        if (lookupBucket(buckets, bucketW, rx, rz) != -1) continue;
                        int ry = blockHeightSampler.sampleBaseYInt(rx, rz);
                        if (ry != waterSurfaceY) continue; // exact sill crest == W required!

                        // Bounded 4-connected non-rising BFS in reusable primitive window centered at (rx, rz)
                        int epoch = scratch.nextEpoch();
                        int localBaseX = rx - maxSteps;
                        int localBaseZ = rz - maxSteps;
                        seenEpoch[startLocal] = epoch;
                        qX[0] = rx;
                        qZ[0] = rz;
                        qDist[0] = 1;
                        qY[0] = ry;
                        qParent[0] = -1;
                        int head = 0, tail = 1;

                        while (head < tail) {
                            int qIdx = head++;
                            int curDist = qDist[qIdx];
                            if (curDist > bestDist) break; // FIFO queue is monotonically non-decreasing in dist

                            int curX = qX[qIdx];
                            int curZ = qZ[qIdx];
                            int curY = qY[qIdx];

                            int vx = coarseIndex(curX, step, gridW);
                            int vz = coarseIndex(curZ, step, gridD);
                            int v = vz * gridW + vx;
                            boolean is8Nbr = Math.abs(vx - ux) <= 1 && Math.abs(vz - uz) <= 1 && v != u;

                            if (is8Nbr) {
                                int eOwner = lookupBucket(buckets, bucketW, curX, curZ);
                                boolean caseA = (eOwner == -1)
                                    && curY < waterSurfaceY
                                    && coarseOwnership[v] == unownedOrd
                                    && routeFilledY[v] < waterSurfaceY;
                                boolean caseB = (waterSurfaceY == SEA_LEVEL)
                                    && (eOwner == PRIMARY_OCEAN_BODY_ID)
                                    && acceptedBodyId[v] == PRIMARY_OCEAN_BODY_ID
                                    && curDist >= 2; // traversed >= 1 unclaimed baseY==62 sill block

                                if (caseA || caseB) {
                                    float candRouteY = routeFilledY[v];
                                    if (isBetterOutlet(
                                        curDist, curY, candRouteY, u, v, rz, rx, curZ, curX,
                                        bestDist, bestEndY, bestTargetRouteY, bestU, bestV, bestRz, bestRx, bestEz, bestEx
                                    )) {
                                        bestDist = curDist;
                                        bestEndY = curY;
                                        bestTargetRouteY = candRouteY;
                                        bestU = u;
                                        bestV = v;
                                        bestRz = rz;
                                        bestRx = rx;
                                        bestEz = curZ;
                                        bestEx = curX;
                                        bestTargetsOcean = caseB;
                                        for (int pIdx = qIdx, pos = curDist; pIdx != -1; pIdx = qParent[pIdx], pos--) {
                                            bestPathBuf[pos] = packCoord(qX[pIdx], qZ[pIdx]);
                                        }
                                        bestPathBuf[0] = packCoord(wx, wz);
                                        bestPathLen = curDist + 1;
                                    }
                                    continue;
                                }
                            }

                            if (curDist >= maxSteps || curDist >= bestDist) continue;

                            int nextDist = curDist + 1;
                            for (int nd = 0; nd < 4; nd++) {
                                int nx = curX + DX4[nd];
                                int nz = curZ + DZ4[nd];
                                if (nx < 0 || nx >= worldWidth || nz < 0 || nz >= worldDepth) continue;
                                int nOwner = lookupBucket(buckets, bucketW, nx, nz);
                                boolean oceanTargetStep = (waterSurfaceY == SEA_LEVEL
                                    && nOwner == PRIMARY_OCEAN_BODY_ID
                                    && curY == SEA_LEVEL);
                                if (nOwner != -1 && !oceanTargetStep) continue;

                                int ny = oceanTargetStep ? SEA_LEVEL : blockHeightSampler.sampleBaseYInt(nx, nz);
                                if (!oceanTargetStep && ny > curY) continue; // monotonically non-increasing!

                                int lIdx = (nz - localBaseZ) * side + (nx - localBaseX);
                                if (seenEpoch[lIdx] == epoch) continue;
                                seenEpoch[lIdx] = epoch;

                                qX[tail] = nx;
                                qZ[tail] = nz;
                                qDist[tail] = nextDist;
                                qY[tail] = ny;
                                qParent[tail] = qIdx;
                                tail++;
                            }
                        }
                    }
                }
            }
        }

        if (bestPathLen == 0) return null;
        List<Long> bestPath = new ArrayList<>(bestPathLen);
        for (int i = 0; i < bestPathLen; i++) {
            bestPath.add(bestPathBuf[i]);
        }
        return new SpillwayTraceRecord(
            nextTraceId, componentId, bodyId, bestU, bestV, bestTargetsOcean,
            false, waterSurfaceY, List.copyOf(bestPath), -1
        );
    }

    private static boolean isBetterOutlet(
        int d1, int ey1, float ry1, int u1, int v1, int rz1, int rx1, int ez1, int ex1,
        int d2, int ey2, float ry2, int u2, int v2, int rz2, int rx2, int ez2, int ex2
    ) {
        if (d1 != d2) return d1 < d2;
        if (ey1 != ey2) return ey1 < ey2;
        int rc = Float.compare(ry1, ry2);
        if (rc != 0) return rc < 0;
        if (u1 != u2) return u1 < u2;
        if (v1 != v2) return v1 < v2;
        if (rz1 != rz2) return rz1 < rz2;
        if (rx1 != rx2) return rx1 < rx2;
        if (ez1 != ez2) return ez1 < ez2;
        return ex1 < ex2;
    }

    private static List<int[]> prePartitionBodyComponents(
        int gridW, int gridD, float[] routeFilledY, int[] acceptedBodyId, boolean[] isMultiBody
    ) {
        int n = gridW * gridD;
        int[] bits = new int[n];
        int[] ownerKey = new int[n];
        for (int i = 0; i < n; i++) {
            bits[i] = Float.floatToRawIntBits(HydrologyRouter.normalizeZero(routeFilledY[i]));
            ownerKey[i] = isMultiBody[i] ? OWNER_MULTI_BODY_DIVIDE : acceptedBodyId[i];
        }
        boolean[] visited = new boolean[n];
        int[] queue = new int[n];
        record RawComp(int owner, int minCell, int[] cells) {}
        List<RawComp> list = new ArrayList<>();

        for (int start = 0; start < n; start++) {
            if (visited[start] || ownerKey[start] < 0) continue;
            int myOwner = ownerKey[start];
            int myBits = bits[start];
            int head = 0, tail = 0;
            visited[start] = true;
            queue[tail++] = start;
            int minCell = start;
            while (head < tail) {
                int u = queue[head++];
                if (u < minCell) minCell = u;
                int ux = u % gridW, uz = u / gridW;
                for (int d = 0; d < 8; d++) {
                    int vx = ux + DX8[d], vz = uz + DZ8[d];
                    if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                    int v = vz * gridW + vx;
                    if (visited[v] || ownerKey[v] != myOwner || bits[v] != myBits) continue;
                    visited[v] = true;
                    queue[tail++] = v;
                }
            }
            int[] cells = Arrays.copyOf(queue, tail);
            Arrays.sort(cells);
            list.add(new RawComp(myOwner, minCell, cells));
        }

        list.sort(Comparator.comparingInt(RawComp::owner).thenComparingInt(RawComp::minCell));
        List<int[]> out = new ArrayList<>(list.size());
        for (RawComp rc : list) out.add(rc.cells());
        return out;
    }

    private static List<BasinCandidate> extractCandidates(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean[] secondaryFlag, boolean[] alpineT3Flag,
        boolean[] inlandDepFlag, WorldGeographyField geo, BlockHeightSampler sampler
    ) {
        int n = gridW * gridD;
        boolean[] visitedSec = new boolean[n];
        boolean[] visitedAlp = new boolean[n];
        boolean[] visitedInl = new boolean[n];
        List<BasinCandidate> out = new ArrayList<>();

        extractComponentGroup(worldWidth, worldDepth, step, gridW, gridD, baseY, filledY,
            secondaryFlag, visitedSec, WaterBodyKind.INLAND_SEA, SinkKind.SECONDARY_INLAND_SEA,
            1, SECONDARY_SEA_MIN_BLOCKS, SECONDARY_SEA_MIN_DEPTH, true, geo, sampler, out);
        extractComponentGroup(worldWidth, worldDepth, step, gridW, gridD, baseY, filledY,
            alpineT3Flag, visitedAlp, WaterBodyKind.INLAND_LAKE, SinkKind.ALPINE_TARN,
            MIN_LAKE_COARSE_CELLS, MIN_LAKE_BLOCKS, MIN_LAKE_DEPTH, false, geo, sampler, out);
        extractComponentGroup(worldWidth, worldDepth, step, gridW, gridD, baseY, filledY,
            inlandDepFlag, visitedInl, WaterBodyKind.INLAND_LAKE, SinkKind.ENDORHEIC_LAKE,
            MIN_LAKE_COARSE_CELLS, MIN_LAKE_BLOCKS, MIN_LAKE_DEPTH, false, geo, sampler, out);

        return out;
    }

    private static void extractComponentGroup(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] baseY, float[] filledY, boolean[] mask, boolean[] visited,
        WaterBodyKind kind, SinkKind sinkKind,
        int minCoarseCells, int minBlocks, int minDepth, boolean isSubmergedGeo,
        WorldGeographyField geo, BlockHeightSampler sampler, List<BasinCandidate> out
    ) {
        int n = gridW * gridD;
        int[] q = new int[n];
        for (int start = 0; start < n; start++) {
            if (!mask[start] || visited[start]) continue;
            int head = 0, tail = 0;
            visited[start] = true;
            q[tail++] = start;
            int minX = gridW, maxX = -1, minZ = gridD, maxZ = -1;
            int firstCell = start;
            float minFilledSpill = Float.POSITIVE_INFINITY;
            int seedBlockX = Math.min((start % gridW) * step, worldWidth - 1);
            int seedBlockZ = Math.min((start / gridW) * step, worldDepth - 1);
            int deepestBlockY = Integer.MAX_VALUE;

            while (head < tail) {
                int u = q[head++];
                int ux = u % gridW, uz = u / gridW;
                if (u < firstCell) firstCell = u;
                if (ux < minX) minX = ux;
                if (ux > maxX) maxX = ux;
                if (uz < minZ) minZ = uz;
                if (uz > maxZ) maxZ = uz;
                if (filledY[u] < minFilledSpill) minFilledSpill = filledY[u];

                int bx = Math.min(ux * step, worldWidth - 1);
                int bz = Math.min(uz * step, worldDepth - 1);
                int by = sampler.sampleBaseYInt(bx, bz);
                if (by < deepestBlockY || (by == deepestBlockY && (bz < seedBlockZ || (bz == seedBlockZ && bx < seedBlockX)))) {
                    deepestBlockY = by;
                    seedBlockX = bx;
                    seedBlockZ = bz;
                }

                for (int d = 0; d < 4; d++) {
                    int vx = ux + DX4[d], vz = uz + DZ4[d];
                    if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                    int v = vz * gridW + vx;
                    if (!mask[v] || visited[v]) continue;
                    visited[v] = true;
                    q[tail++] = v;
                }
            }

            if (tail < minCoarseCells) continue;
            int fx = firstCell % gridW, fz = firstCell / gridW;
            int geoBasinId = isSubmergedGeo
                ? geo.getSubmergedBasinIdAtCell(fx, fz)
                : (sinkKind == SinkKind.ALPINE_TARN ? geo.getAlpineBasinIdAtCell(fx, fz) : -1);
            out.add(new BasinCandidate(
                kind, sinkKind, geoBasinId, minFilledSpill, tail, firstCell,
                minX, minZ, maxX, maxZ, seedBlockX, seedBlockZ, minBlocks, minDepth
            ));
        }
    }

    private static WaterBlockBucket[] compressOwnershipBuckets(
        int worldWidth, int worldDepth, int bucketW, int bucketD, short[] claimedShort, int[] claimedInt
    ) {
        WaterBlockBucket[] buckets = new WaterBlockBucket[bucketW * bucketD];
        for (int bz = 0; bz < bucketD; bz++) {
            int z0 = bz * BUCKET_SIZE;
            int z1 = Math.min(worldDepth - 1, z0 + BUCKET_SIZE - 1);
            for (int bx = 0; bx < bucketW; bx++) {
                int x0 = bx * BUCKET_SIZE;
                int x1 = Math.min(worldWidth - 1, x0 + BUCKET_SIZE - 1);
                int totalSlots = (x1 - x0 + 1) * (z1 - z0 + 1);
                int claimedCount = 0;
                int firstOwner = -1;
                boolean multi = false;

                for (int wz = z0; wz <= z1; wz++) {
                    int row = wz * worldWidth;
                    for (int wx = x0; wx <= x1; wx++) {
                        int owner = getClaimed(claimedShort, claimedInt, row + wx);
                        if (owner < 0) continue;
                        claimedCount++;
                        if (firstOwner == -1) firstOwner = owner;
                        else if (owner != firstOwner) multi = true;
                    }
                }

                int bi = bz * bucketW + bx;
                if (claimedCount == 0) {
                    buckets[bi] = null;
                } else if (!multi && claimedCount == totalSlots) {
                    buckets[bi] = WaterBlockBucket.uniform(firstOwner);
                } else if (!multi) {
                    byte[] mask = new byte[128];
                    for (int wz = z0; wz <= z1; wz++) {
                        int lz = wz - z0;
                        int row = wz * worldWidth;
                        for (int wx = x0; wx <= x1; wx++) {
                            if (getClaimed(claimedShort, claimedInt, row + wx) == firstOwner) {
                                int bit = (lz << 5) | (wx - x0);
                                mask[bit >>> 3] |= (byte) (1 << (bit & 7));
                            }
                        }
                    }
                    buckets[bi] = WaterBlockBucket.singleBodyMask(firstOwner, mask);
                } else {
                    TreeSet<Integer> sorted = new TreeSet<>();
                    for (int wz = z0; wz <= z1; wz++) {
                        int row = wz * worldWidth;
                        for (int wx = x0; wx <= x1; wx++) {
                            int owner = getClaimed(claimedShort, claimedInt, row + wx);
                            if (owner >= 0) sorted.add(owner);
                        }
                    }
                    int[] palette = new int[sorted.size() + 1];
                    palette[0] = -1;
                    Map<Integer, Integer> toPal = new HashMap<>();
                    int pi = 1;
                    for (int id : sorted) {
                        palette[pi] = id;
                        toPal.put(id, pi++);
                    }
                    if (palette.length <= 256) {
                        byte[] idx = new byte[1024];
                        for (int wz = z0; wz <= z1; wz++) {
                            int lz = wz - z0;
                            int row = wz * worldWidth;
                            for (int wx = x0; wx <= x1; wx++) {
                                int owner = getClaimed(claimedShort, claimedInt, row + wx);
                                if (owner >= 0) idx[(lz << 5) | (wx - x0)] = (byte) (int) toPal.get(owner);
                            }
                        }
                        buckets[bi] = WaterBlockBucket.fromPalette(palette, idx, null);
                    } else {
                        short[] idx = new short[1024];
                        for (int wz = z0; wz <= z1; wz++) {
                            int lz = wz - z0;
                            int row = wz * worldWidth;
                            for (int wx = x0; wx <= x1; wx++) {
                                int owner = getClaimed(claimedShort, claimedInt, row + wx);
                                if (owner >= 0) idx[(lz << 5) | (wx - x0)] = (short) (int) toPal.get(owner);
                            }
                        }
                        buckets[bi] = WaterBlockBucket.fromPalette(palette, null, idx);
                    }
                }
            }
        }
        return buckets;
    }

    private static int lookupBucket(WaterBlockBucket[] buckets, int bucketW, int wx, int wz) {
        WaterBlockBucket b = buckets[(wz >>> 5) * bucketW + (wx >>> 5)];
        return (b == null) ? -1 : b.get(wx & 31, wz & 31);
    }

    private static int getClaimed(short[] claimedShort, int[] claimedInt, int idx) {
        return (claimedInt != null) ? claimedInt[idx] : claimedShort[idx];
    }

    private static int[] widenShortToInt(short[] src) {
        int[] out = new int[src.length];
        for (int i = 0; i < src.length; i++) out[i] = src[i];
        return out;
    }

    public static int tileMin(int i, int step) {
        return (i == 0) ? 0 : i * step - step / 2;
    }

    public static int tileMax(int i, int step, int gridDim, int worldDim) {
        return (i == gridDim - 1) ? worldDim - 1 : Math.min(worldDim - 1, i * step + (step / 2) - 1);
    }

    public static int coarseIndex(int worldCoord, int step, int gridDim) {
        return Math.clamp((worldCoord + step / 2) / step, 0, gridDim - 1);
    }

    public static long packCoord(int wx, int wz) {
        return (((long) wx) << 32) | (wz & 0xFFFF_FFFFL);
    }

    public static int unpackX(long packed) {
        return (int) (packed >>> 32);
    }

    public static int unpackZ(long packed) {
        return (int) packed;
    }

    // ---- Immutable Public API ----

    public int getWorldWidth() { return worldWidth; }
    public int getWorldDepth() { return worldDepth; }
    public int getStep() { return step; }
    public int getGridWidth() { return gridW; }
    public int getGridDepth() { return gridD; }
    public int getCellCount() { return cellCount; }
    public boolean hasPrimaryOcean() { return hasPrimaryOcean; }

    public int getClaimedBodyIdAtBlock(int wx, int wz) {
        if (wx < 0 || wx >= worldWidth || wz < 0 || wz >= worldDepth) return -1;
        return lookupBucket(ownershipBuckets, bucketW, wx, wz);
    }

    public float getRouteFilledYAtCell(int idx) { return routeFilledY[idx]; }
    public int getReceiverAtCell(int idx) { return receiver[idx]; }
    public int getCellComponentId(int idx) { return cellComponentId[idx]; }
    public int getCellSinkId(int idx) { return cellSinkId[idx]; }
    public int getAccumCellsAtCell(int idx) { return accumCells[idx]; }
    public double getAccumRunoffAtCell(int idx) { return accumRunoff[idx]; }
    public float getTwiNormAtCell(int idx) { return twiNorm[idx]; }
    public float getHandRawAtCell(int idx) { return handRaw[idx]; }
    public int getAcceptedBodyIdAtCell(int idx) { return acceptedBodyId[idx]; }
    public DrainKind getDrainKindAtCell(int idx) { return DrainKind.values()[drainKind[idx] & 0xFF]; }
    public CoarseCellOwnership getCoarseOwnershipAtCell(int idx) { return CoarseCellOwnership.values()[coarseOwnership[idx] & 0xFF]; }
    public boolean isRiverCell(int idx) { return isRiverCell[idx] != 0; }
    public boolean isMultiBodyTile(int idx) { return isMultiBodyTile[idx] != 0; }

    /**
     * Authoritative V7 raw water query enforcing overlap precedence:
     * {@code PRIMARY_OCEAN -> INLAND_SEA -> INLAND_LAKE -> RIVER -> WETLAND_POOL -> NONE}.
     * Zero allocations on dry columns and scalar record return on modified columns.
     */
    public RawWaterQuery queryRawWater(int wx, int wz, int baseYInt) {
        if (wx < 0 || wx >= worldWidth || wz < 0 || wz >= worldDepth) {
            return new RawWaterQuery(WaterBodyKind.NONE, -1, -1, RawWaterQuery.NO_WATER, baseYInt, baseYInt, false);
        }
        int owner = lookupBucket(ownershipBuckets, bucketW, wx, wz);
        if (owner >= 0) {
            WaterBodyRecord wb = waterBodies.get(owner);
            return new RawWaterQuery(wb.kind(), owner, -1, wb.waterSurfaceY(), baseYInt, baseYInt, false);
        }
        HydroOverlayBucket ob = overlayBuckets[(wz >>> 5) * bucketW + (wx >>> 5)];
        if (ob != null) {
            int idx = ob.find(((wz & 31) << 5) | (wx & 31));
            if (idx >= 0) {
                WaterBodyKind k = WaterBodyKind.values()[ob.kindAt(idx) & 0xFF];
                int wy = ob.waterYAt(idx);
                int ty = ob.targetYAt(idx);
                boolean core = (ob.flagsAt(idx) & HydrologyPass4Builder.FLAG_CORE) != 0;
                if (k == WaterBodyKind.NONE) {
                    return new RawWaterQuery(WaterBodyKind.NONE, -1, -1, RawWaterQuery.NO_WATER, ty, ty, false);
                }
                return new RawWaterQuery(k, ob.bodyIdAt(idx), ob.segmentIdAt(idx), wy, ty, baseYInt, core);
            }
        }
        return new RawWaterQuery(WaterBodyKind.NONE, -1, -1, RawWaterQuery.NO_WATER, baseYInt, baseYInt, false);
    }

    public List<WaterBodyRecord> getWaterBodies() { return waterBodies; }
    public List<BodyComponentRecord> getBodyComponents() { return bodyComponents; }
    public List<SinkRecord> getSinks() { return sinks; }
    public List<SpillwayTraceRecord> getSpillwayTraces() { return spillwayTraces; }
    public List<RiverSegment> getRiverSegments() { return riverSegments; }
    public List<HydrologyValidationDiagnostic> getValidationDiagnostics() { return validationDiagnostics; }
    public List<MultiBodyTileEntry> getMultiBodyTiles() { return multiBodyTiles; }
    public List<LeakDiagnostic> getLeakDiagnostics() { return leakDiagnostics; }

    public int getGeoOceanCellsUnclaimed() { return geoOceanCellsUnclaimed; }
    public int getMultiBodyOutletSkipped() { return multiBodyOutletSkipped; }
    public int getNegativeHandCount() { return negativeHandCount; }
    public int getWetlandPoolCount() { return wetlandPoolCount; }
    public int getPrunedSegmentCount() { return prunedSegmentCount; }
    public int getSpillwayDowngradeCount() { return spillwayDowngradeCount; }
    public int getReconciliationIterations() { return reconciliationIterations; }

    public long estimatedRetainedArrayBytes() {
        long coarse = (long) cellCount * (8L * 4L + 8L + 4L);
        long bucketsBytes = (long) ownershipBuckets.length * 4L;
        for (WaterBlockBucket b : ownershipBuckets) {
            if (b != null) bucketsBytes += b.estimatedArrayBytes();
        }
        long overlayBytes = (long) overlayBuckets.length * 4L;
        for (HydroOverlayBucket b : overlayBuckets) {
            if (b != null) overlayBytes += b.estimatedArrayBytes();
        }
        return coarse + bucketsBytes + overlayBytes;
    }

    /**
     * Estimates total retained {@code WorldHydrologyField} Java object-graph size assuming
     * compressed oops (12 B object headers, 16 B array headers, 4 B refs, 8 B alignment).
     */
    public long estimateFullObjectGraphBytes() {
        long bytes = 128L; // WorldHydrologyField shell
        bytes += 13L * 16L; // 13 coarse primitive arrays
        bytes += align8((long) cellCount * 4L) * 8L;
        bytes += align8((long) cellCount * 8L);
        bytes += align8((long) cellCount) * 4L;
        bytes += 16L + align8((long) ownershipBuckets.length * 4L);
        for (WaterBlockBucket b : ownershipBuckets) {
            if (b != null) bytes += b.estimatedObjectGraphBytes();
        }
        bytes += 16L + align8((long) overlayBuckets.length * 4L);
        for (HydroOverlayBucket b : overlayBuckets) {
            if (b != null) bytes += b.estimatedObjectGraphBytes();
        }
        // Immutable record lists + elements (conservative per-record sizes)
        bytes += 40L + align8((long) waterBodies.size() * 4L) + (long) waterBodies.size() * 96L;
        bytes += 40L + align8((long) bodyComponents.size() * 4L) + (long) bodyComponents.size() * 56L;
        bytes += 40L + align8((long) sinks.size() * 4L) + (long) sinks.size() * 40L;
        bytes += 40L + align8((long) spillwayTraces.size() * 4L) + (long) spillwayTraces.size() * 96L;
        for (SpillwayTraceRecord t : spillwayTraces) bytes += (long) t.blockPath().size() * 28L;
        bytes += 40L + align8((long) riverSegments.size() * 4L) + (long) riverSegments.size() * 80L;
        for (RiverSegment rs : riverSegments) bytes += (long) rs.coarsePath().size() * 20L;
        bytes += 40L + align8((long) multiBodyTiles.size() * 4L) + (long) multiBodyTiles.size() * 48L;
        bytes += 40L + align8((long) leakDiagnostics.size() * 4L) + (long) leakDiagnostics.size() * 40L;
        bytes += 40L + align8((long) validationDiagnostics.size() * 4L) + (long) validationDiagnostics.size() * 96L;
        return bytes;
    }

    /** Computes deterministic SHA-256 over all coarse arrays, metadata lists, spillway traces, and diagnostics. */
    public String computeSha256() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            ByteBuffer buf = ByteBuffer.allocate(cellCount * 8);
            for (float v : routeFilledY) buf.putFloat(v);
            updateAndClear(md, buf);
            for (int v : receiver) buf.putInt(v);
            updateAndClear(md, buf);
            for (int v : cellComponentId) buf.putInt(v);
            updateAndClear(md, buf);
            for (int v : cellSinkId) buf.putInt(v);
            updateAndClear(md, buf);
            for (int v : accumCells) buf.putInt(v);
            updateAndClear(md, buf);
            for (double v : accumRunoff) buf.putDouble(v);
            updateAndClear(md, buf);
            for (float v : twiNorm) buf.putFloat(v);
            updateAndClear(md, buf);
            for (float v : handRaw) buf.putFloat(v);
            updateAndClear(md, buf);
            for (int v : acceptedBodyId) buf.putInt(v);
            updateAndClear(md, buf);
            md.update(drainKind);
            md.update(coarseOwnership);
            md.update(isRiverCell);
            md.update(isMultiBodyTile);

            ByteBuffer meta = ByteBuffer.allocate(1024);
            meta.put((byte) (hasPrimaryOcean ? 1 : 0));
            meta.putInt(geoOceanCellsUnclaimed);
            meta.putInt(multiBodyOutletSkipped);
            meta.putInt(negativeHandCount);
            meta.putInt(waterBodies.size());
            meta.putInt(bodyComponents.size());
            meta.putInt(sinks.size());
            meta.putInt(spillwayTraces.size());
            meta.putInt(riverSegments.size());
            meta.putInt(multiBodyTiles.size());
            meta.putInt(wetlandPoolCount);
            meta.putInt(prunedSegmentCount);
            meta.putInt(spillwayDowngradeCount);
            meta.putInt(reconciliationIterations);
            updateAndClear(md, meta);

            for (WaterBodyRecord wb : waterBodies) {
                ensurePut(md, meta, 64);
                meta.putInt(wb.bodyId()).putInt(wb.kind().ordinal()).putInt(wb.sourceGeoBasinId())
                    .putInt(wb.waterSurfaceY()).putInt(wb.minBedY()).putInt(wb.maxDepth())
                    .putInt(wb.minBlockX()).putInt(wb.minBlockZ()).putInt(wb.maxBlockX()).putInt(wb.maxBlockZ())
                    .putInt(wb.wettedBlockCount()).putInt(wb.targetSinkId()).putInt(wb.mainstemSegmentId())
                    .putInt(wb.componentIds().size());
                for (int cid : wb.componentIds()) {
                    ensurePut(md, meta, 4);
                    meta.putInt(cid);
                }
                ensurePut(md, meta, 4);
                meta.putInt(wb.segmentIds().size());
                for (int sid : wb.segmentIds()) {
                    ensurePut(md, meta, 4);
                    meta.putInt(sid);
                }
            }
            for (BodyComponentRecord bc : bodyComponents) {
                ensurePut(md, meta, 40);
                meta.putInt(bc.componentId()).putInt(bc.bodyId()).putInt(bc.minCellIdx())
                    .putInt(bc.outletState().ordinal()).put((byte) (bc.isTerminal() ? 1 : 0))
                    .putInt(bc.ownSinkId()).putInt(bc.outletTraceId()).putInt(bc.outletCellIdx())
                    .putInt(bc.outletTargetCellIdx()).putInt(bc.outletSegmentId());
            }
            for (SinkRecord s : sinks) {
                ensurePut(md, meta, 24);
                meta.putInt(s.sinkId()).putInt(s.sinkKind().ordinal()).put((byte) (s.isPresent() ? 1 : 0))
                    .putInt(s.bodyId()).putInt(s.componentId()).putInt(s.terminalCellIdx());
            }
            for (SpillwayTraceRecord t : spillwayTraces) {
                ensurePut(md, meta, 36);
                meta.putInt(t.traceId()).putInt(t.componentId()).putInt(t.bodyId())
                    .putInt(t.originCellIdx()).putInt(t.targetCellIdx())
                    .put((byte) (t.targetsPrimaryOcean() ? 1 : 0)).put((byte) (t.isCarved() ? 1 : 0))
                    .putInt(t.sillWaterSurfaceY()).putInt(t.boundSegmentId()).putInt(t.blockPath().size());
                for (long p : t.blockPath()) {
                    ensurePut(md, meta, 8);
                    meta.putLong(p);
                }
            }
            for (RiverSegment rs : riverSegments) {
                ensurePut(md, meta, 44);
                meta.putInt(rs.segmentId()).putInt(rs.riverBodyId()).putInt(rs.parentSegmentId())
                    .putInt(rs.watershedSinkId()).put((byte) (rs.isSpillwayConnector() ? 1 : 0))
                    .putInt(rs.minWaterY()).putInt(rs.maxWaterY()).putDouble(rs.maxAccumRunoff())
                    .putInt(rs.coarsePath().size());
                for (int c : rs.coarsePath()) {
                    ensurePut(md, meta, 4);
                    meta.putInt(c);
                }
            }
            for (MultiBodyTileEntry e : multiBodyTiles) {
                ensurePut(md, meta, 8);
                meta.putInt(e.cellIdx()).putInt(e.bodyIds().size());
                for (int id : e.bodyIds()) {
                    ensurePut(md, meta, 4);
                    meta.putInt(id);
                }
            }
            updateAndClear(md, meta);

            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute WorldHydrologyField SHA-256", e);
        }
    }

    private static void ensurePut(MessageDigest md, ByteBuffer buf, int needed) {
        if (buf.remaining() < needed) updateAndClear(md, buf);
    }

    private static void updateAndClear(MessageDigest md, ByteBuffer buf) {
        buf.flip();
        if (buf.hasRemaining()) md.update(buf);
        buf.clear();
    }
}
