package com.mcjournal.world.terrain;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Immutable, deterministic macro-geography field for E5.4 (generation version 6).
 *
 * <p>Produces a pure, seed-derived description of ocean connectivity, inland depressions,
 * ocean-seeded minimax depression depths, alpine basin candidates (Tiers 1-3), local relief,
 * slope, TPI, directional enclosure, and shoreline continuity on a coarse grid (default
 * {@code 10}-block step: {@code 251x251 = 63,001} cells, {@code 51 B/cell = 3.06 MiB}).</p>
 *
 * <p><strong>Stage 3 boundary:</strong> Does not perform biome scoring, visual blending,
 * surface assignment, or hydrology. Hard 10-block resolution rule: no final water placement,
 * lake validation, or narrow biome-boundary decision may rely solely on interpolated coarse data.</p>
 */
public final class WorldGeographyField {

    public static final int DEFAULT_STEP = 10;
    public static final float SEA_LEVEL = (float) TerrainGenerator.SEA_LEVEL;
    public static final float MAX_DISTANCE = 999.0f;
    public static final float SHORE_BAND_MAX_DIST = 15.0f;

    // Secondary qualifying ocean proposal thresholds (Rev 5.2.1 §3 Algorithm B)
    public static final int SECONDARY_OCEAN_MIN_AREA = 500;
    public static final double SECONDARY_OCEAN_MIN_MEAN_DEPTH = 2.0;
    public static final double SECONDARY_OCEAN_MAX_MEAN_CONT = -0.20;

    // Strict alpine basin candidate thresholds (Rev 5.2.1 §3 Algorithm C)
    public static final float ALPINE_MIN_Y = 80.0f;
    public static final float ALPINE_MIN_DEPRESSION_DEPTH = 1.5f;
    public static final float ALPINE_MAX_TPI30 = -1.0f;
    public static final int ALPINE_MIN_RISE_DIRS_10_60 = 5;
    public static final float ALPINE_MAX_SLOPE = 0.65f;

    // Tier-3 coherent alpine basin thresholds (Rev 5.2.1 §3 Algorithm C)
    public static final int ALPINE_COHERENT_MIN_AREA = 4;
    public static final int ALPINE_COHERENT_MIN_DIM = 2;

    // 8/8 bits of flags byte
    public static final byte FLAG_SUBMERGED           = (byte) (1 << 0);
    public static final byte FLAG_MAIN_OCEAN          = (byte) (1 << 1);
    public static final byte FLAG_SECONDARY_OCEAN     = (byte) (1 << 2);
    public static final byte FLAG_INLAND_DEPRESSION   = (byte) (1 << 3);
    public static final byte FLAG_ALPINE_BASIN        = (byte) (1 << 4);
    public static final byte FLAG_ALPINE_BASIN_COHERENT = (byte) (1 << 5);
    public static final byte FLAG_VALLEY_SHELTERED    = (byte) (1 << 6);
    public static final byte FLAG_EDGE_WALL           = (byte) (1 << 7);

    public static final byte QUALIFYING_OCEAN_MASK = (byte) (FLAG_MAIN_OCEAN | FLAG_SECONDARY_OCEAN);

    private static final float DIAG_FACTOR = (float) Math.sqrt(2.0);
    private static final int[][] DIRS8 = {
        {1, 0}, {-1, 0}, {0, 1}, {0, -1},
        {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };
    private static final int[][] DIRS4 = {
        {1, 0}, {-1, 0}, {0, 1}, {0, -1}
    };

    /** Quantized score scale for strict, transitive total-order component comparison. */
    static final double SCORE_QUANTIZATION = 1_000_000.0;

    /** Immutable per-sample view returned by {@link #sample(double, double)}. */
    public record GeographySample(
        float preRiverY,
        float distQualifyingOcean,
        float distAnySubmergedTerrain,
        float tpi30,
        float tpi60,
        float slope,
        float relief60,
        float valleyDepth,
        float ridgeConvexity,
        float shoreContinuity,
        float depressionDepth,
        short submergedBasinId,
        short alpineBasinId,
        byte riseDirs10_60,
        byte riseDirs20_100,
        byte flags
    ) {
        public boolean hasFlag(byte mask) {
            return (flags & mask) != 0;
        }
    }

    /** Raw component summary used for Algorithm A/B total-order ranking. */
    public record MarineComponent(
        int area,
        double meanDepth,
        double meanCont,
        int firstCell,
        double score,
        long quantizedScore
    ) {
        public static MarineComponent of(int area, double meanDepth, double meanCont, int firstCell) {
            double score = area * Math.max(0.05, -meanCont) * (1.0 + 0.1 * meanDepth);
            long qScore = Math.round(score * SCORE_QUANTIZATION);
            return new MarineComponent(area, meanDepth, meanCont, firstCell, score, qScore);
        }
    }

    /** Strict, transitive, order-independent total order for primary & secondary marine components. */
    public static final Comparator<MarineComponent> MARINE_TOTAL_ORDER = (a, b) -> {
        int c = Long.compare(b.quantizedScore(), a.quantizedScore());
        if (c != 0) return c;
        c = Integer.compare(b.area(), a.area());
        if (c != 0) return c;
        c = Double.compare(a.meanCont(), b.meanCont());
        if (c != 0) return c;
        c = Double.compare(b.meanDepth(), a.meanDepth());
        if (c != 0) return c;
        return Integer.compare(a.firstCell(), b.firstCell());
    };

    /** Metadata for a stored submerged basin (`submergedBasinId`: 0=primary, 1..K=secondary, K+1..S=inland). */
    public record SubmergedBasinMeta(
        short basinId,
        byte roleFlag,
        boolean pureNegativeCont,
        int area,
        double meanDepth,
        double meanCont,
        int firstCell,
        int minX,
        int minZ,
        int maxX,
        int maxZ,
        int perimeterEdges,
        int holeCount,
        double fillRatio,
        double aspectRatio,
        double isoQ
    ) {
        public int widthCells() { return maxX - minX + 1; }
        public int heightCells() { return maxZ - minZ + 1; }
    }

    /** Metadata for an elevated alpine depression candidate (Tier 1/2/3 preserved intact for E5.5). */
    public record AlpineBasinMeta(
        short basinId,
        int tier,
        int area,
        int minX,
        int minZ,
        int maxX,
        int maxZ,
        float maxDepressionDepth
    ) {
        public int widthCells() { return maxX - minX + 1; }
        public int heightCells() { return maxZ - minZ + 1; }
    }

    /** Priority-Flood queue entry ordered deterministically by (height, row-major index). */
    record FloodNode(int index, float height) {}

    private final int worldWidth;
    private final int worldDepth;
    private final int step;
    private final int gridW;
    private final int gridD;
    private final int cellCount;

    // 11 float[] arrays (44 B/cell)
    private final float[] preRiverY;
    private final float[] distQualifyingOcean;
    private final float[] distAnySubmergedTerrain;
    private final float[] tpi30;
    private final float[] tpi60;
    private final float[] slope;
    private final float[] relief60;
    private final float[] valleyDepth;
    private final float[] ridgeConvexity;
    private final float[] shoreContinuity;
    private final float[] depressionDepth;

    // 2 short[] arrays (4 B/cell)
    private final short[] submergedBasinId;
    private final short[] alpineBasinId;

    // 3 byte[] arrays (3 B/cell)
    private final byte[] riseDirs10_60;
    private final byte[] riseDirs20_100;
    private final byte[] flags;

    // Compact immutable metadata (never cleared by biome resolution)
    private final List<SubmergedBasinMeta> submergedBasins;
    private final int secondaryOceanCount;
    private final List<AlpineBasinMeta> alpineBasins;
    private final double meanShoreCont;

    private WorldGeographyField(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] preRiverY, float[] distQualifyingOcean, float[] distAnySubmergedTerrain,
        float[] tpi30, float[] tpi60, float[] slope, float[] relief60,
        float[] valleyDepth, float[] ridgeConvexity, float[] shoreContinuity,
        float[] depressionDepth,
        short[] submergedBasinId, short[] alpineBasinId,
        byte[] riseDirs10_60, byte[] riseDirs20_100, byte[] flags,
        List<SubmergedBasinMeta> submergedBasins, int secondaryOceanCount,
        List<AlpineBasinMeta> alpineBasins, double meanShoreCont
    ) {
        this.worldWidth = worldWidth;
        this.worldDepth = worldDepth;
        this.step = step;
        this.gridW = gridW;
        this.gridD = gridD;
        this.cellCount = gridW * gridD;
        this.preRiverY = preRiverY;
        this.distQualifyingOcean = distQualifyingOcean;
        this.distAnySubmergedTerrain = distAnySubmergedTerrain;
        this.tpi30 = tpi30;
        this.tpi60 = tpi60;
        this.slope = slope;
        this.relief60 = relief60;
        this.valleyDepth = valleyDepth;
        this.ridgeConvexity = ridgeConvexity;
        this.shoreContinuity = shoreContinuity;
        this.depressionDepth = depressionDepth;
        this.submergedBasinId = submergedBasinId;
        this.alpineBasinId = alpineBasinId;
        this.riseDirs10_60 = riseDirs10_60;
        this.riseDirs20_100 = riseDirs20_100;
        this.flags = flags;
        this.submergedBasins = List.copyOf(submergedBasins);
        this.secondaryOceanCount = secondaryOceanCount;
        this.alpineBasins = List.copyOf(alpineBasins);
        this.meanShoreCont = meanShoreCont;
    }

    /**
     * Builds the full deterministic {@code WorldGeographyField} from frozen world inputs.
     * Caller must freeze {@code modifierPipeline} before calling this method.
     */
    public static WorldGeographyField build(
        WorldBounds bounds,
        ClimateSampler climateSampler,
        BiomeSampler biomeSampler,
        RegionalTerrainV3 regionalTerrainV3,
        TerrainModifierPipeline modifierPipeline
    ) {
        if (!modifierPipeline.isFrozen()) {
            throw new IllegalStateException("TerrainModifierPipeline must be frozen before building WorldGeographyField");
        }
        int worldWidth = bounds.getWidth();
        int worldDepth = bounds.getDepth();
        int step = DEFAULT_STEP;
        int gridW = worldWidth / step + 1;
        int gridD = worldDepth / step + 1;
        int cells = gridW * gridD;

        float[] preRiverY = new float[cells];
        float[] cont = new float[cells];
        float[] valleyDepth = new float[cells];
        boolean[] edgeWall = new boolean[cells];

        for (int iz = 0; iz < gridD; iz++) {
            int wz = Math.min(iz * step, worldDepth - 1);
            for (int ix = 0; ix < gridW; ix++) {
                int wx = Math.min(ix * step, worldWidth - 1);
                int idx = iz * gridW + ix;
                ClimateParameters cl = climateSampler.sample(wx, wz);
                BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(cl);
                RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, cl);
                double modified = modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight());
                preRiverY[idx] = (float) Math.clamp(modified, 40.0, 245.0);
                cont[idx] = (float) cl.continentalness();
                valleyDepth[idx] = (float) detail.valleyDepth();
                edgeWall[idx] = bounds.distanceToEdge(wx, wz) < RegionalTerrainV3.BOUNDARY_TRANSITION_WIDTH;
            }
        }

        return buildFromArrays(worldWidth, worldDepth, step, gridW, gridD, preRiverY, cont, valleyDepth, edgeWall);
    }

    /**
     * Builds a {@link WorldGeographyField} directly from explicit DEM arrays (used for synthetic
     * unit testing and deterministic verification without noise dependencies).
     */
    public static WorldGeographyField buildFromArrays(
        int worldWidth, int worldDepth, int step, int gridW, int gridD,
        float[] preRiverY, float[] cont, float[] valleyDepth, boolean[] edgeWall
    ) {
        int cells = gridW * gridD;
        if (preRiverY.length != cells || cont.length != cells
            || valleyDepth.length != cells || edgeWall.length != cells) {
            throw new IllegalArgumentException("Input array length mismatch for grid " + gridW + "x" + gridD);
        }

        byte[] flags = new byte[cells];
        short[] submergedBasinId = new short[cells];
        Arrays.fill(submergedBasinId, (short) -1);
        short[] alpineBasinId = new short[cells];
        Arrays.fill(alpineBasinId, (short) -1);

        for (int i = 0; i < cells; i++) {
            if (preRiverY[i] <= SEA_LEVEL) flags[i] |= FLAG_SUBMERGED;
            if (edgeWall[i]) flags[i] |= FLAG_EDGE_WALL;
        }

        // ---- Algorithms A & B: marine BFS strictly on (preRiverY <= 62 && cont < 0) ----
        List<RawBasin> marineRaw = extractComponents(gridW, gridD, preRiverY, cont, true);
        List<RawBasin> inlandPosRaw = extractComponents(gridW, gridD, preRiverY, cont, false);

        // Sort marine components by exact transitive total order
        marineRaw.sort((a, b) -> MARINE_TOTAL_ORDER.compare(a.marine, b.marine));

        List<SubmergedBasinMeta> submergedMeta = new ArrayList<>();
        List<RawBasin> inlandAll = new ArrayList<>();
        int secondaryCount = 0;
        // Reserve submergedBasinId = 0 strictly for FLAG_MAIN_OCEAN; secondary seas & inland depressions start at 1
        short nextSubId = 1;

        for (int i = 0; i < marineRaw.size(); i++) {
            RawBasin rb = marineRaw.get(i);
            if (i == 0) {
                // Primary internal marine basin always receives submergedBasinId = 0
                assignSubmerged(rb, (short) 0, FLAG_MAIN_OCEAN, submergedBasinId, flags);
                submergedMeta.add(toSubmergedMeta(rb, (short) 0, FLAG_MAIN_OCEAN, gridW, gridD));
            } else if (rb.marine.area() >= SECONDARY_OCEAN_MIN_AREA
                && rb.marine.meanDepth() >= SECONDARY_OCEAN_MIN_MEAN_DEPTH
                && rb.marine.meanCont() <= SECONDARY_OCEAN_MAX_MEAN_CONT) {
                if (nextSubId == Short.MAX_VALUE) {
                    throw new IllegalStateException("submergedBasinId exceeded Short.MAX_VALUE");
                }
                assignSubmerged(rb, nextSubId, FLAG_SECONDARY_OCEAN, submergedBasinId, flags);
                submergedMeta.add(toSubmergedMeta(rb, nextSubId, FLAG_SECONDARY_OCEAN, gridW, gridD));
                nextSubId++;
                secondaryCount++;
            } else {
                inlandAll.add(rb);
            }
        }
        inlandAll.addAll(inlandPosRaw);

        // Inland depressions (K+1..S): area desc -> meanDepth desc -> firstCell asc
        inlandAll.sort((a, b) -> {
            int c = Integer.compare(b.marine.area(), a.marine.area());
            if (c != 0) return c;
            c = Double.compare(b.marine.meanDepth(), a.marine.meanDepth());
            if (c != 0) return c;
            return Integer.compare(a.marine.firstCell(), b.marine.firstCell());
        });
        for (RawBasin rb : inlandAll) {
            if (nextSubId == Short.MAX_VALUE) {
                throw new IllegalStateException("submergedBasinId exceeded Short.MAX_VALUE");
            }
            assignSubmerged(rb, nextSubId, FLAG_INLAND_DEPRESSION, submergedBasinId, flags);
            submergedMeta.add(toSubmergedMeta(rb, nextSubId, FLAG_INLAND_DEPRESSION, gridW, gridD));
            nextSubId++;
        }

        // Exhaustive, mutually exclusive check: every submerged cell has exactly one role flag
        for (int i = 0; i < cells; i++) {
            int roleBits = ((flags[i] & FLAG_MAIN_OCEAN) != 0 ? 1 : 0)
                + ((flags[i] & FLAG_SECONDARY_OCEAN) != 0 ? 1 : 0)
                + ((flags[i] & FLAG_INLAND_DEPRESSION) != 0 ? 1 : 0);
            boolean sub = (flags[i] & FLAG_SUBMERGED) != 0;
            if (sub && (roleBits != 1 || submergedBasinId[i] < 0)) {
                throw new IllegalStateException("Submerged cell " + i + " missing unique basin role (bits=" + roleBits + ")");
            }
            if (!sub && (roleBits != 0 || submergedBasinId[i] != -1)) {
                throw new IllegalStateException("Dry cell " + i + " erroneously received submerged basin role");
            }
        }

        // ---- Algorithm C: Ocean-seeded minimax Dijkstra Priority-Flood (Option 1) ----
        boolean[] qualifyingMarineMask = new boolean[cells];
        boolean[] anySubmergedMask = new boolean[cells];
        for (int i = 0; i < cells; i++) {
            qualifyingMarineMask[i] = (flags[i] & QUALIFYING_OCEAN_MASK) != 0;
            anySubmergedMask[i] = (flags[i] & FLAG_SUBMERGED) != 0;
        }
        float[] filled = computeMinimaxPriorityFlood(gridW, gridD, preRiverY, qualifyingMarineMask, SEA_LEVEL);
        float[] depressionDepth = new float[cells];
        for (int i = 0; i < cells; i++) {
            depressionDepth[i] = Math.max(0.0f, filled[i] - preRiverY[i]);
        }

        // ---- 8-neighbor chamfer Dijkstra distances ----
        float[] distQualifyingOcean = computeChamferDistance(gridW, gridD, step, qualifyingMarineMask);
        float[] distAnySubmerged = computeChamferDistance(gridW, gridD, step, anySubmergedMask);

        // ---- Shoreline continuity & meanShoreCont ----
        float[] shoreContinuity = new float[cells];
        double shoreContSum = 0.0;
        int shoreContCount = 0;
        for (int iz = 0; iz < gridD; iz++) {
            for (int ix = 0; ix < gridW; ix++) {
                int idx = iz * gridW + ix;
                if (distQualifyingOcean[idx] > 0.0f && distQualifyingOcean[idx] <= SHORE_BAND_MAX_DIST) {
                    int n = 0;
                    for (int[] d : DIRS8) {
                        int nx = ix + d[0], nz = iz + d[1];
                        if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) continue;
                        float nd = distQualifyingOcean[nz * gridW + nx];
                        if (nd > 0.0f && nd <= SHORE_BAND_MAX_DIST) n++;
                    }
                    shoreContinuity[idx] = n / 8.0f;
                    if (preRiverY[idx] > SEA_LEVEL) {
                        shoreContSum += cont[idx];
                        shoreContCount++;
                    }
                }
            }
        }
        double meanShoreCont = (shoreContCount > 0) ? (shoreContSum / shoreContCount) : 0.0;

        // ---- Topographic fields: slope, tpi30, tpi60, relief60, ridgeConvexity, 8-ray enclosure ----
        float[] slope = new float[cells];
        float[] tpi30 = new float[cells];
        float[] tpi60 = new float[cells];
        float[] relief60 = new float[cells];
        float[] ridgeConvexity = new float[cells];
        byte[] riseDirs10_60 = new byte[cells];
        byte[] riseDirs20_100 = new byte[cells];

        for (int iz = 0; iz < gridD; iz++) {
            for (int ix = 0; ix < gridW; ix++) {
                int idx = iz * gridW + ix;
                float h = preRiverY[idx];

                float maxDiff = 0.0f;
                if (ix > 0) maxDiff = Math.max(maxDiff, Math.abs(h - preRiverY[idx - 1]));
                if (ix + 1 < gridW) maxDiff = Math.max(maxDiff, Math.abs(h - preRiverY[idx + 1]));
                if (iz > 0) maxDiff = Math.max(maxDiff, Math.abs(h - preRiverY[idx - gridW]));
                if (iz + 1 < gridD) maxDiff = Math.max(maxDiff, Math.abs(h - preRiverY[idx + gridW]));
                slope[idx] = maxDiff / step;

                // TPI radius 3 cells (30m)
                double sum30 = 0.0;
                int cnt30 = 0;
                for (int dz = -3; dz <= 3; dz++) {
                    int nz = iz + dz;
                    if (nz < 0 || nz >= gridD) continue;
                    for (int dx = -3; dx <= 3; dx++) {
                        int nx = ix + dx;
                        if (nx < 0 || nx >= gridW || (dx == 0 && dz == 0)) continue;
                        if (dx * dx + dz * dz <= 9) {
                            sum30 += preRiverY[nz * gridW + nx];
                            cnt30++;
                        }
                    }
                }
                tpi30[idx] = (cnt30 > 0) ? (float) (h - sum30 / cnt30) : 0.0f;

                // TPI & relief radius 6 cells (60m), stride 2
                double sum60 = 0.0;
                int cnt60 = 0;
                float min60 = h, max60 = h;
                for (int dz = -6; dz <= 6; dz += 2) {
                    int nz = iz + dz;
                    if (nz < 0 || nz >= gridD) continue;
                    for (int dx = -6; dx <= 6; dx += 2) {
                        int nx = ix + dx;
                        if (nx < 0 || nx >= gridW || (dx == 0 && dz == 0)) continue;
                        if (dx * dx + dz * dz <= 36) {
                            float nh = preRiverY[nz * gridW + nx];
                            sum60 += nh;
                            cnt60++;
                            if (nh < min60) min60 = nh;
                            if (nh > max60) max60 = nh;
                        }
                    }
                }
                tpi60[idx] = (cnt60 > 0) ? (float) (h - sum60 / cnt60) : 0.0f;
                relief60[idx] = max60 - min60;

                float rc = Math.max(0.0f, 0.5f * tpi30[idx] + 0.5f * tpi60[idx]) / 12.0f;
                ridgeConvexity[idx] = Math.min(1.0f, rc);

                // 8-compass-ray enclosure counts
                int r10 = 0, r20 = 0;
                for (int[] d : DIRS8) {
                    boolean hit10 = false, hit20 = false;
                    for (int st = 1; st <= 10; st++) {
                        int nx = ix + d[0] * st;
                        int nz = iz + d[1] * st;
                        if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) break;
                        double distBlocks = Math.hypot(d[0] * st, d[1] * st) * step;
                        float rise = preRiverY[nz * gridW + nx] - h;
                        if (!hit10 && distBlocks <= 65.0 && rise >= 10.0f) hit10 = true;
                        if (!hit20 && distBlocks <= 105.0 && rise >= 20.0f) hit20 = true;
                        if (hit10 && hit20) break;
                    }
                    if (hit10) r10++;
                    if (hit20) r20++;
                }
                riseDirs10_60[idx] = (byte) r10;
                riseDirs20_100[idx] = (byte) r20;

                // Sheltered valley flag
                if (!edgeWall[idx] && h >= 63.0f && h <= 115.0f
                    && ((tpi60[idx] <= -1.0f && relief60[idx] >= 12.0f && r10 >= 4) || valleyDepth[idx] >= 4.0f)) {
                    flags[idx] |= FLAG_VALLEY_SHELTERED;
                }

                // Tier-1 strict alpine basin candidate flag
                if (!edgeWall[idx]
                    && h >= ALPINE_MIN_Y
                    && depressionDepth[idx] >= ALPINE_MIN_DEPRESSION_DEPTH
                    && tpi30[idx] <= ALPINE_MAX_TPI30
                    && r10 >= ALPINE_MIN_RISE_DIRS_10_60
                    && slope[idx] <= ALPINE_MAX_SLOPE) {
                    flags[idx] |= FLAG_ALPINE_BASIN;
                }
            }
        }

        // ---- Connected alpine basin metadata (Tiers 1, 2, 3 preserved intact) ----
        List<AlpineBasinMeta> alpineMeta = new ArrayList<>();
        boolean[] visAlp = new boolean[cells];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        short nextAlpId = 0;
        for (int i = 0; i < cells; i++) {
            if ((flags[i] & FLAG_ALPINE_BASIN) == 0 || visAlp[i]) continue;
            if (nextAlpId == Short.MAX_VALUE) {
                throw new IllegalStateException("alpineBasinId exceeded Short.MAX_VALUE");
            }
            List<Integer> compCells = new ArrayList<>();
            int minX = gridW, maxX = -1, minZ = gridD, maxZ = -1;
            float maxDd = 0.0f;
            visAlp[i] = true;
            q.add(i);
            while (!q.isEmpty()) {
                int u = q.poll();
                compCells.add(u);
                int ux = u % gridW, uz = u / gridW;
                if (ux < minX) minX = ux;
                if (ux > maxX) maxX = ux;
                if (uz < minZ) minZ = uz;
                if (uz > maxZ) maxZ = uz;
                if (depressionDepth[u] > maxDd) maxDd = depressionDepth[u];
                for (int[] d : DIRS4) {
                    int nx = ux + d[0], nz = uz + d[1];
                    if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) continue;
                    int v = nz * gridW + nx;
                    if (!visAlp[v] && (flags[v] & FLAG_ALPINE_BASIN) != 0) {
                        visAlp[v] = true;
                        q.add(v);
                    }
                }
            }
            int area = compCells.size();
            int w = maxX - minX + 1;
            int hCells = maxZ - minZ + 1;
            int tier;
            if (area >= ALPINE_COHERENT_MIN_AREA && Math.min(w, hCells) >= ALPINE_COHERENT_MIN_DIM) {
                tier = 3;
            } else if (area >= 2) {
                tier = 2;
            } else {
                tier = 1;
            }
            for (int u : compCells) {
                alpineBasinId[u] = nextAlpId;
                if (tier == 3) {
                    flags[u] |= FLAG_ALPINE_BASIN_COHERENT;
                }
            }
            alpineMeta.add(new AlpineBasinMeta(nextAlpId, tier, area, minX, minZ, maxX, maxZ, maxDd));
            nextAlpId++;
        }

        return new WorldGeographyField(
            worldWidth, worldDepth, step, gridW, gridD,
            preRiverY, distQualifyingOcean, distAnySubmerged,
            tpi30, tpi60, slope, relief60, valleyDepth, ridgeConvexity, shoreContinuity,
            depressionDepth, submergedBasinId, alpineBasinId,
            riseDirs10_60, riseDirs20_100, flags,
            submergedMeta, secondaryCount, alpineMeta, meanShoreCont
        );
    }

    /**
     * Exact minimax Dijkstra Priority-Flood (Rev 5.2.1 §3 Algorithm C).
     * Distinguishes discovered from finalized cells via stale-entry skipping and relaxation.
     * Seeds only {@code seedMask} cells at {@code seaLevel}; falls back to perimeter edges
     * at their own elevation when {@code seedMask} is empty.
     *
     * <p><strong>Perimeter fallback rule:</strong> fallback-derived {@code filled[]} values
     * are strictly numerical and are <em>not</em> evidence of marine connectivity — they must
     * never set marine flags or qualify any basin as ocean.</p>
     */
    public static float[] computeMinimaxPriorityFlood(
        int gridW, int gridD, float[] preRiverY, boolean[] seedMask, float seaLevel
    ) {
        int cells = gridW * gridD;
        float[] filled = new float[cells];
        boolean[] finalized = new boolean[cells];
        Arrays.fill(filled, Float.POSITIVE_INFINITY);

        PriorityQueue<FloodNode> pq = new PriorityQueue<>((a, b) -> {
            int cmp = Float.compare(a.height(), b.height());
            return (cmp != 0) ? cmp : Integer.compare(a.index(), b.index());
        });

        for (int i = 0; i < cells; i++) {
            if (seedMask[i]) {
                filled[i] = seaLevel;
                pq.add(new FloodNode(i, seaLevel));
            }
        }
        // Zero-marine fallback: seed perimeter edges at their own elevation
        if (pq.isEmpty()) {
            for (int iz = 0; iz < gridD; iz++) {
                for (int ix = 0; ix < gridW; ix++) {
                    if (ix == 0 || ix == gridW - 1 || iz == 0 || iz == gridD - 1) {
                        int i = iz * gridW + ix;
                        filled[i] = preRiverY[i];
                        pq.add(new FloodNode(i, preRiverY[i]));
                    }
                }
            }
        }

        while (!pq.isEmpty()) {
            FloodNode node = pq.poll();
            int u = node.index();
            if (Float.compare(node.height(), filled[u]) != 0 || finalized[u]) {
                continue; // skip stale queue entry or already finalized cell
            }
            finalized[u] = true;
            float fu = filled[u];
            int ux = u % gridW;
            int uz = u / gridW;

            if (ux > 0) relaxNeighbor(u - 1, preRiverY, filled, finalized, fu, pq);
            if (ux + 1 < gridW) relaxNeighbor(u + 1, preRiverY, filled, finalized, fu, pq);
            if (uz > 0) relaxNeighbor(u - gridW, preRiverY, filled, finalized, fu, pq);
            if (uz + 1 < gridD) relaxNeighbor(u + gridW, preRiverY, filled, finalized, fu, pq);
        }
        return filled;
    }

    private static void relaxNeighbor(
        int v, float[] preRiverY, float[] filled, boolean[] finalized, float fu, PriorityQueue<FloodNode> pq
    ) {
        if (finalized[v]) return;
        float candidate = Math.max(preRiverY[v], fu);
        if (candidate < filled[v]) {
            filled[v] = candidate;
            pq.add(new FloodNode(v, candidate));
        }
    }

    private static float[] computeChamferDistance(int gridW, int gridD, int step, boolean[] seedMask) {
        int cells = gridW * gridD;
        float[] dist = new float[cells];
        boolean[] finalized = new boolean[cells];
        Arrays.fill(dist, MAX_DISTANCE);

        PriorityQueue<FloodNode> pq = new PriorityQueue<>((a, b) -> {
            int cmp = Float.compare(a.height(), b.height());
            return (cmp != 0) ? cmp : Integer.compare(a.index(), b.index());
        });

        for (int i = 0; i < cells; i++) {
            if (seedMask[i]) {
                dist[i] = 0.0f;
                pq.add(new FloodNode(i, 0.0f));
            }
        }

        float cardCost = step;
        float diagCost = step * DIAG_FACTOR;
        while (!pq.isEmpty()) {
            FloodNode node = pq.poll();
            int u = node.index();
            if (Float.compare(node.height(), dist[u]) != 0 || finalized[u]) continue;
            finalized[u] = true;
            float du = dist[u];
            int ux = u % gridW;
            int uz = u / gridW;
            for (int[] d : DIRS8) {
                int nx = ux + d[0], nz = uz + d[1];
                if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) continue;
                int v = nz * gridW + nx;
                if (finalized[v]) continue;
                float nd = Math.min(MAX_DISTANCE, du + ((d[0] == 0 || d[1] == 0) ? cardCost : diagCost));
                if (nd < dist[v]) {
                    dist[v] = nd;
                    pq.add(new FloodNode(v, nd));
                }
            }
        }
        return dist;
    }

    private static final class RawBasin {
        final int[] cells;
        final boolean pureNegativeCont;
        final MarineComponent marine;
        final int minX, minZ, maxX, maxZ;

        RawBasin(int[] cells, boolean pureNegativeCont, MarineComponent marine,
                 int minX, int minZ, int maxX, int maxZ) {
            this.cells = cells;
            this.pureNegativeCont = pureNegativeCont;
            this.marine = marine;
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
        }
    }

    private static List<RawBasin> extractComponents(
        int gridW, int gridD, float[] preRiverY, float[] cont, boolean negativeContDomain
    ) {
        int total = gridW * gridD;
        boolean[] visited = new boolean[total];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        List<RawBasin> out = new ArrayList<>();

        for (int i = 0; i < total; i++) {
            if (visited[i] || preRiverY[i] > SEA_LEVEL) continue;
            if (negativeContDomain ? (cont[i] >= 0.0f) : (cont[i] < 0.0f)) continue;

            List<Integer> comp = new ArrayList<>();
            double sumD = 0.0, sumC = 0.0;
            int minX = gridW, maxX = -1, minZ = gridD, maxZ = -1;
            int firstCell = i;

            visited[i] = true;
            q.add(i);
            while (!q.isEmpty()) {
                int u = q.poll();
                comp.add(u);
                if (u < firstCell) firstCell = u;
                sumD += (SEA_LEVEL - preRiverY[u]);
                sumC += cont[u];
                int ux = u % gridW, uz = u / gridW;
                if (ux < minX) minX = ux;
                if (ux > maxX) maxX = ux;
                if (uz < minZ) minZ = uz;
                if (uz > maxZ) maxZ = uz;
                for (int[] d : DIRS4) {
                    int nx = ux + d[0], nz = uz + d[1];
                    if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) continue;
                    int v = nz * gridW + nx;
                    if (visited[v] || preRiverY[v] > SEA_LEVEL) continue;
                    if (negativeContDomain ? (cont[v] >= 0.0f) : (cont[v] < 0.0f)) continue;
                    visited[v] = true;
                    q.add(v);
                }
            }
            int area = comp.size();
            int[] cellArr = new int[area];
            for (int k = 0; k < area; k++) cellArr[k] = comp.get(k);
            MarineComponent mc = MarineComponent.of(area, sumD / area, sumC / area, firstCell);
            out.add(new RawBasin(cellArr, negativeContDomain, mc, minX, minZ, maxX, maxZ));
        }
        return out;
    }

    private static void assignSubmerged(
        RawBasin rb, short id, byte roleFlag, short[] submergedBasinId, byte[] flags
    ) {
        for (int idx : rb.cells) {
            submergedBasinId[idx] = id;
            flags[idx] |= roleFlag;
        }
    }

    private static SubmergedBasinMeta toSubmergedMeta(
        RawBasin rb, short id, byte roleFlag, int gridW, int gridD
    ) {
        boolean[] inComp = new boolean[gridW * gridD];
        for (int idx : rb.cells) inComp[idx] = true;

        int perim = 0;
        for (int idx : rb.cells) {
            int ux = idx % gridW, uz = idx / gridW;
            if (ux == 0 || !inComp[idx - 1]) perim++;
            if (ux + 1 == gridW || !inComp[idx + 1]) perim++;
            if (uz == 0 || !inComp[idx - gridW]) perim++;
            if (uz + 1 == gridD || !inComp[idx + gridW]) perim++;
        }

        // Count strictly enclosed 4-connected non-component hole regions (not touching grid border)
        boolean[] visOut = new boolean[gridW * gridD];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int holes = 0;
        for (int iz = rb.minZ; iz <= rb.maxZ; iz++) {
            for (int ix = rb.minX; ix <= rb.maxX; ix++) {
                int idx = iz * gridW + ix;
                if (inComp[idx] || visOut[idx]) continue;
                boolean touchesBorder = false;
                visOut[idx] = true;
                q.add(idx);
                while (!q.isEmpty()) {
                    int u = q.poll();
                    int ux = u % gridW, uz = u / gridW;
                    if (ux == 0 || ux == gridW - 1 || uz == 0 || uz == gridD - 1) touchesBorder = true;
                    for (int[] d : DIRS4) {
                        int nx = ux + d[0], nz = uz + d[1];
                        if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridD) continue;
                        int v = nz * gridW + nx;
                        if (!inComp[v] && !visOut[v]) {
                            visOut[v] = true;
                            q.add(v);
                        }
                    }
                }
                if (!touchesBorder) holes++;
            }
        }

        int w = rb.maxX - rb.minX + 1;
        int h = rb.maxZ - rb.minZ + 1;
        double fill = (double) rb.marine.area() / (w * h);
        double asp = (double) Math.max(w, h) / Math.min(w, h);
        double isoQ = (perim > 0) ? (4.0 * Math.PI * rb.marine.area()) / (perim * perim) : 0.0;

        return new SubmergedBasinMeta(
            id, roleFlag, rb.pureNegativeCont,
            rb.marine.area(), rb.marine.meanDepth(), rb.marine.meanCont(), rb.marine.firstCell(),
            rb.minX, rb.minZ, rb.maxX, rb.maxZ,
            perim, holes, fill, asp, isoQ
        );
    }

    /**
     * Samples the geography field at world coordinates (wx, wz).
     * Continuous attributes are bilinearly interpolated; discrete IDs, ray counts,
     * and flags always snap to the nearest cell (never averaged across basins).
     */
    public GeographySample sample(double wx, double wz) {
        double gx = Math.clamp(wx / step, 0.0, gridW - 1);
        double gz = Math.clamp(wz / step, 0.0, gridD - 1);

        int x0 = (int) Math.floor(gx);
        int z0 = (int) Math.floor(gz);
        int x1 = Math.min(x0 + 1, gridW - 1);
        int z1 = Math.min(z0 + 1, gridD - 1);
        float fx = (float) (gx - x0);
        float fz = (float) (gz - z0);

        int i00 = z0 * gridW + x0;
        int i10 = z0 * gridW + x1;
        int i01 = z1 * gridW + x0;
        int i11 = z1 * gridW + x1;

        int nx = (int) Math.clamp(Math.round(gx), 0, gridW - 1);
        int nz = (int) Math.clamp(Math.round(gz), 0, gridD - 1);
        int near = nz * gridW + nx;

        return new GeographySample(
            bilerp(preRiverY, i00, i10, i01, i11, fx, fz),
            bilerp(distQualifyingOcean, i00, i10, i01, i11, fx, fz),
            bilerp(distAnySubmergedTerrain, i00, i10, i01, i11, fx, fz),
            bilerp(tpi30, i00, i10, i01, i11, fx, fz),
            bilerp(tpi60, i00, i10, i01, i11, fx, fz),
            bilerp(slope, i00, i10, i01, i11, fx, fz),
            bilerp(relief60, i00, i10, i01, i11, fx, fz),
            bilerp(valleyDepth, i00, i10, i01, i11, fx, fz),
            bilerp(ridgeConvexity, i00, i10, i01, i11, fx, fz),
            bilerp(shoreContinuity, i00, i10, i01, i11, fx, fz),
            bilerp(depressionDepth, i00, i10, i01, i11, fx, fz),
            submergedBasinId[near],
            alpineBasinId[near],
            riseDirs10_60[near],
            riseDirs20_100[near],
            flags[near]
        );
    }

    private static float bilerp(float[] arr, int i00, int i10, int i01, int i11, float fx, float fz) {
        float top = arr[i00] + (arr[i10] - arr[i00]) * fx;
        float bot = arr[i01] + (arr[i11] - arr[i01]) * fx;
        return top + (bot - top) * fz;
    }

    public int getWorldWidth() { return worldWidth; }
    public int getWorldDepth() { return worldDepth; }
    public int getStep() { return step; }
    public int getGridWidth() { return gridW; }
    public int getGridDepth() { return gridD; }
    public int getCellCount() { return cellCount; }
    public int getSecondaryOceanCount() { return secondaryOceanCount; }
    public double getMeanShoreCont() { return meanShoreCont; }
    public List<SubmergedBasinMeta> getSubmergedBasins() { return submergedBasins; }
    public List<AlpineBasinMeta> getAlpineBasins() { return alpineBasins; }

    public float getPreRiverYAtCell(int ix, int iz) { return preRiverY[iz * gridW + ix]; }
    public float getDistQualifyingOceanAtCell(int ix, int iz) { return distQualifyingOcean[iz * gridW + ix]; }
    public float getDistAnySubmergedTerrainAtCell(int ix, int iz) { return distAnySubmergedTerrain[iz * gridW + ix]; }
    public float getDepressionDepthAtCell(int ix, int iz) { return depressionDepth[iz * gridW + ix]; }
    public float getSlopeAtCell(int ix, int iz) { return slope[iz * gridW + ix]; }
    public float getTpi30AtCell(int ix, int iz) { return tpi30[iz * gridW + ix]; }
    public float getTpi60AtCell(int ix, int iz) { return tpi60[iz * gridW + ix]; }
    public float getRelief60AtCell(int ix, int iz) { return relief60[iz * gridW + ix]; }
    public float getShoreContinuityAtCell(int ix, int iz) { return shoreContinuity[iz * gridW + ix]; }
    public float getRidgeConvexityAtCell(int ix, int iz) { return ridgeConvexity[iz * gridW + ix]; }
    public short getSubmergedBasinIdAtCell(int ix, int iz) { return submergedBasinId[iz * gridW + ix]; }
    public short getAlpineBasinIdAtCell(int ix, int iz) { return alpineBasinId[iz * gridW + ix]; }
    public byte getRiseDirs10_60AtCell(int ix, int iz) { return riseDirs10_60[iz * gridW + ix]; }
    public byte getFlagsAtCell(int ix, int iz) { return flags[iz * gridW + ix]; }

    /** Exact backing primitive array payload bytes (11 floats + 2 shorts + 3 bytes = 51 B/cell). */
    public long estimatedArrayBytes() {
        return (long) cellCount * (11L * 4L + 2L * 2L + 3L * 1L);
    }

    /** Computes a deterministic SHA-256 hash over every stored grid array (for parity tests). */
    public String computeSha256() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            ByteBuffer fBuf = ByteBuffer.allocate(cellCount * 4);
            hashFloats(md, fBuf, preRiverY);
            hashFloats(md, fBuf, distQualifyingOcean);
            hashFloats(md, fBuf, distAnySubmergedTerrain);
            hashFloats(md, fBuf, tpi30);
            hashFloats(md, fBuf, tpi60);
            hashFloats(md, fBuf, slope);
            hashFloats(md, fBuf, relief60);
            hashFloats(md, fBuf, valleyDepth);
            hashFloats(md, fBuf, ridgeConvexity);
            hashFloats(md, fBuf, shoreContinuity);
            hashFloats(md, fBuf, depressionDepth);
            ByteBuffer sBuf = ByteBuffer.allocate(cellCount * 2);
            for (short s : submergedBasinId) sBuf.putShort(s);
            md.update(sBuf.array());
            sBuf.clear();
            for (short s : alpineBasinId) sBuf.putShort(s);
            md.update(sBuf.array());
            md.update(riseDirs10_60);
            md.update(riseDirs20_100);
            md.update(flags);
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to hash WorldGeographyField", e);
        }
    }

    private static void hashFloats(MessageDigest md, ByteBuffer buf, float[] arr) {
        buf.clear();
        for (float v : arr) buf.putInt(Float.floatToRawIntBits(v));
        md.update(buf.array());
    }
}
