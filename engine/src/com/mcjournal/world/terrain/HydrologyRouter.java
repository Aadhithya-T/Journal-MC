package com.mcjournal.world.terrain;

import com.mcjournal.world.terrain.WorldHydrologyField.BodyComponentRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.DrainKind;
import com.mcjournal.world.terrain.WorldHydrologyField.OutletState;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkKind;
import com.mcjournal.world.terrain.WorldHydrologyField.SinkRecord;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Deterministic, iterative hydrology routing kernel shared by E5.5 Stage 2 (provisional routing)
 * and Stage 3 (authoritative Pass 3 routing over finalized lake/sea ownership).
 *
 * <p>Implements 8-connected minimax Priority-Flood with primitive min-heap, partitioned flat-area
 * resolution by {@code (routeFilledY, ownerKey)}, strict 5-tuple total-order D8 routing rank,
 * pinned proven lake outlets, in-component lake routing, collision-proof {@link SinkRecord}
 * namespaces, iterative Kahn accumulation ({@code int[] accumCells}, {@code double[] accumRunoff}),
 * Beven-Kirkby specific-catchment TWI, and {@code O(N)} non-recursive reverse-tree HAND.</p>
 */
public final class HydrologyRouter {

    private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
    private static final double DIAG_DIST = Math.sqrt(2.0);
    private static final double CARD_STEP = 10.0;

    public static final int OWNER_LAND = -1;
    public static final int OWNER_MULTI_BODY_DIVIDE = -2;

    public static final double CONTOUR_WIDTH_M = 10.0;
    public static final double NOMINAL_CELL_AREA_M2 = 100.0;
    public static final double SLOPE_EPS = 0.02;
    public static final double TWI_MIN = 4.7;
    public static final double TWI_MAX = 10.7;

    private HydrologyRouter() {}

    /** Result of 8-connected minimax Priority-Flood. */
    public record PriorityFloodResult(float[] filledY, boolean hasPrimaryOcean) {}

    /** Proven block-level outlet binding for a single partitioned body component {@code F}. */
    public record ProvenOutlet(int originCellIdx, int targetCellIdx, int traceId, int segmentId) {}

    /** Lookup callback supplying an optional proven outlet for a partitioned body component. */
    @FunctionalInterface
    public interface OutletLookup {
        OutletLookup NONE = (componentId, bodyId, cellsInComponent) -> null;

        ProvenOutlet findOutlet(int componentId, int bodyId, int[] cellsInComponent);
    }

    /** Full immutable output of {@link #routeFromOwnership}. */
    public record RoutingResult(
        int[] receiver,
        int[] cellComponentId,
        int[] cellSinkId,
        int[] accumCells,
        double[] accumRunoff,
        float[] twiRaw,
        float[] twiNorm,
        float[] handRaw,
        byte[] drainKind,
        int negativeHandCount,
        List<BodyComponentRecord> bodyComponents,
        List<SinkRecord> sinks,
        int[] bodyPriority,
        int[] flatDistLow,
        int[] flatDistHigh
    ) {}

    /** Primitive binary min-heap ordered deterministically by {@code (Float.compare(h), Integer.compare(idx))}. */
    private static final class MinHeap {
        private int[] indices;
        private float[] heights;
        private int size;

        MinHeap(int initialCapacity) {
            int cap = Math.max(16, initialCapacity);
            this.indices = new int[cap];
            this.heights = new float[cap];
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(int idx, float h) {
            if (size == indices.length) {
                int next = indices.length << 1;
                indices = Arrays.copyOf(indices, next);
                heights = Arrays.copyOf(heights, next);
            }
            int i = size++;
            indices[i] = idx;
            heights[i] = h;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (compare(i, p) >= 0) break;
                swap(i, p);
                i = p;
            }
        }

        int popIndex() {
            int out = indices[0];
            size--;
            if (size > 0) {
                indices[0] = indices[size];
                heights[0] = heights[size];
                siftDown(0);
            }
            return out;
        }

        float peekHeight() {
            return heights[0];
        }

        private void siftDown(int i) {
            while (true) {
                int l = (i << 1) + 1;
                if (l >= size) break;
                int r = l + 1;
                int best = (r < size && compare(r, l) < 0) ? r : l;
                if (compare(best, i) >= 0) break;
                swap(i, best);
                i = best;
            }
        }

        private int compare(int a, int b) {
            int c = Float.compare(heights[a], heights[b]);
            return (c != 0) ? c : Integer.compare(indices[a], indices[b]);
        }

        private void swap(int a, int b) {
            int ti = indices[a];
            indices[a] = indices[b];
            indices[b] = ti;
            float th = heights[a];
            heights[a] = heights[b];
            heights[b] = th;
        }
    }

    private static final class FlatComponent {
        final int ownerKey;
        final int minCellIdx;
        final int[] cells;
        int componentId = -1;

        FlatComponent(int ownerKey, int minCellIdx, int[] cells) {
            this.ownerKey = ownerKey;
            this.minCellIdx = minCellIdx;
            this.cells = cells;
        }
    }

    public static float normalizeZero(float v) {
        return (v == 0.0f) ? 0.0f : v;
    }

    /**
     * Runs 8-connected minimax Priority-Flood from {@code primaryOceanSeed} (at {@code seaLevel}).
     * When {@code primaryOceanSeed} has zero true cells, enters M5 no-ocean fallback seeding the
     * perimeter numerically at {@code baseY[u]} without manufacturing ocean identity.
     */
    public static PriorityFloodResult computePriorityFlood8(
        int gridW, int gridD, float[] baseY, boolean[] primaryOceanSeed, float seaLevel
    ) {
        int n = gridW * gridD;
        if (baseY.length != n || (primaryOceanSeed != null && primaryOceanSeed.length != n)) {
            throw new IllegalArgumentException("Array length mismatch for grid " + gridW + "x" + gridD);
        }

        float[] filled = new float[n];
        Arrays.fill(filled, Float.POSITIVE_INFINITY);
        MinHeap heap = new MinHeap(Math.max(64, n / 4));

        boolean hasOcean = false;
        if (primaryOceanSeed != null) {
            for (int i = 0; i < n; i++) {
                if (primaryOceanSeed[i]) {
                    hasOcean = true;
                    float h = normalizeZero(seaLevel);
                    filled[i] = h;
                    heap.push(i, h);
                }
            }
        }

        if (!hasOcean) {
            // M5 no-ocean fallback: seed perimeter numerically solely for depression discovery.
            for (int iz = 0; iz < gridD; iz++) {
                for (int ix = 0; ix < gridW; ix++) {
                    if (ix == 0 || ix == gridW - 1 || iz == 0 || iz == gridD - 1) {
                        int idx = iz * gridW + ix;
                        float h = normalizeZero(baseY[idx]);
                        filled[idx] = h;
                        heap.push(idx, h);
                    }
                }
            }
        }

        while (!heap.isEmpty()) {
            float curH = heap.peekHeight();
            int u = heap.popIndex();
            if (curH > filled[u]) continue;

            int ux = u % gridW;
            int uz = u / gridW;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                int v = vz * gridW + vx;
                float cand = normalizeZero(Math.max(curH, baseY[v]));
                if (cand < filled[v]) {
                    filled[v] = cand;
                    heap.push(v, cand);
                }
            }
        }

        return new PriorityFloodResult(filled, hasOcean);
    }

    /**
     * Executes partitioned flat resolution, 5-tuple total-order D8 receiver construction,
     * collision-proof {@link SinkRecord} assignment, watershed propagation, Kahn accumulation
     * ({@code int[]} + {@code double[]}), Beven-Kirkby specific-catchment TWI, and {@code O(N)}
     * reverse-tree HAND.
     */
    public static RoutingResult routeFromOwnership(
        int gridW, int gridD, int step,
        float[] baseY,
        float[] routeFilledYIn,
        int[] acceptedBodyId,
        boolean[] isMultiBodyTile,
        boolean hasPrimaryOcean,
        float[] moisture,
        float[] slope,
        SinkKind[] bodySinkKindByBodyId,
        boolean[] isRiverCell,
        OutletLookup outletLookup
    ) {
        int n = gridW * gridD;
        if (baseY.length != n || routeFilledYIn.length != n || acceptedBodyId.length != n
                || moisture.length != n || slope.length != n) {
            throw new IllegalArgumentException("Input array length mismatch for grid " + gridW + "x" + gridD);
        }

        float[] routeFilledY = new float[n];
        int[] ownerKey = new int[n];
        int[] routeBits = new int[n];
        for (int i = 0; i < n; i++) {
            float ry = normalizeZero(routeFilledYIn[i]);
            routeFilledY[i] = ry;
            routeBits[i] = Float.floatToRawIntBits(ry);
            boolean multi = (isMultiBodyTile != null && isMultiBodyTile[i]);
            ownerKey[i] = multi ? OWNER_MULTI_BODY_DIVIDE : acceptedBodyId[i];
        }

        // 1. Partition into 8-connected maximal components sharing (routeFilledY bits, ownerKey)
        int[] compIdxOfCell = new int[n];
        Arrays.fill(compIdxOfCell, -1);
        List<FlatComponent> allComps = new ArrayList<>();
        List<FlatComponent> bodyCompsRaw = new ArrayList<>();
        int[] queue = new int[n];
        int[] scratch = new int[n];

        for (int start = 0; start < n; start++) {
            if (compIdxOfCell[start] != -1) continue;
            int myBits = routeBits[start];
            int myOwner = ownerKey[start];
            int compTag = allComps.size();
            int head = 0, tail = 0;
            queue[tail++] = start;
            compIdxOfCell[start] = compTag;
            int minCell = start;

            while (head < tail) {
                int u = queue[head++];
                if (u < minCell) minCell = u;
                int ux = u % gridW;
                int uz = u / gridW;
                for (int d = 0; d < 8; d++) {
                    int vx = ux + DX8[d];
                    int vz = uz + DZ8[d];
                    if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                    int v = vz * gridW + vx;
                    if (compIdxOfCell[v] != -1) continue;
                    if (routeBits[v] == myBits && ownerKey[v] == myOwner) {
                        compIdxOfCell[v] = compTag;
                        queue[tail++] = v;
                    }
                }
            }

            int[] cells = Arrays.copyOf(queue, tail);
            Arrays.sort(cells);
            FlatComponent fc = new FlatComponent(myOwner, minCell, cells);
            allComps.add(fc);
            if (myOwner >= 0) {
                bodyCompsRaw.add(fc);
            }
        }

        // 2. Canonical componentId allocation: (ownerKey asc, minCellIdx asc)
        bodyCompsRaw.sort(Comparator.<FlatComponent>comparingInt(c -> c.ownerKey)
            .thenComparingInt(c -> c.minCellIdx));

        int[] cellComponentId = new int[n];
        Arrays.fill(cellComponentId, -1);
        for (int cId = 0; cId < bodyCompsRaw.size(); cId++) {
            FlatComponent fc = bodyCompsRaw.get(cId);
            fc.componentId = cId;
            for (int u : fc.cells) {
                cellComponentId[u] = cId;
            }
        }

        // 3. Flat resolution, boundary distances, BodyComponentRecord & SinkRecord construction
        int[] bodyPriority = new int[n];
        int[] flatDistLow = new int[n];
        int[] flatDistHigh = new int[n];
        int[] receiver = new int[n];
        Arrays.fill(receiver, -2); // unset sentinel

        int[] pinnedTarget = new int[bodyCompsRaw.size()];
        int[] pinnedOrigin = new int[bodyCompsRaw.size()];
        Arrays.fill(pinnedTarget, -1);
        Arrays.fill(pinnedOrigin, -1);
        boolean[] compIsDraining = new boolean[bodyCompsRaw.size()];

        List<BodyComponentRecord> bodyComponentRecords = new ArrayList<>(bodyCompsRaw.size());
        List<SinkRecord> sinks = new ArrayList<>();
        // Reserved sinkId = 0 for PRIMARY_OCEAN (isPresent = false on M5 no-ocean worlds)
        sinks.add(new SinkRecord(
            WorldHydrologyField.PRIMARY_OCEAN_SINK_ID,
            SinkKind.PRIMARY_OCEAN,
            hasPrimaryOcean,
            hasPrimaryOcean ? WorldHydrologyField.PRIMARY_OCEAN_BODY_ID : -1,
            -1,
            -1
        ));

        int[] terminalSinkOfCell = new int[n];
        Arrays.fill(terminalSinkOfCell, -1);
        int[] bfsStamp = new int[n];
        int stampEpoch = 0;
        OutletLookup lookup = (outletLookup != null) ? outletLookup : OutletLookup.NONE;

        for (FlatComponent fc : bodyCompsRaw) {
            int cId = fc.componentId;
            int bodyId = fc.ownerKey;
            if (bodyId == WorldHydrologyField.PRIMARY_OCEAN_BODY_ID) {
                for (int u : fc.cells) {
                    bodyPriority[u] = 0;
                    flatDistLow[u] = 0;
                    flatDistHigh[u] = 0;
                    receiver[u] = -1;
                    terminalSinkOfCell[u] = WorldHydrologyField.PRIMARY_OCEAN_SINK_ID;
                }
                bodyComponentRecords.add(new BodyComponentRecord(
                    cId, bodyId, fc.minCellIdx, OutletState.NONE_TERMINAL, true,
                    WorldHydrologyField.PRIMARY_OCEAN_SINK_ID, -1, -1, -1, -1
                ));
            } else {
                ProvenOutlet outlet = lookup.findOutlet(cId, bodyId, fc.cells);
                if (outlet == null) {
                    // Terminal inland sea / lake component
                    SinkKind kind = (bodySinkKindByBodyId != null && bodyId < bodySinkKindByBodyId.length
                        && bodySinkKindByBodyId[bodyId] != null)
                        ? bodySinkKindByBodyId[bodyId]
                        : SinkKind.ENDORHEIC_LAKE;
                    int sinkId = sinks.size();
                    sinks.add(new SinkRecord(sinkId, kind, true, bodyId, cId, -1));
                    for (int u : fc.cells) {
                        bodyPriority[u] = 0;
                        flatDistLow[u] = 0;
                        flatDistHigh[u] = 0;
                        receiver[u] = -1;
                        terminalSinkOfCell[u] = sinkId;
                    }
                    bodyComponentRecords.add(new BodyComponentRecord(
                        cId, bodyId, fc.minCellIdx, OutletState.NONE_TERMINAL, true,
                        sinkId, -1, -1, -1, -1
                    ));
                } else {
                    // Draining component (provisional until Stage 4 physical realization)
                    compIsDraining[cId] = true;
                    pinnedOrigin[cId] = outlet.originCellIdx();
                    pinnedTarget[cId] = outlet.targetCellIdx();
                    for (int u : fc.cells) {
                        bodyPriority[u] = 1;
                    }
                    stampEpoch++;
                    int srcCount = 0;
                    scratch[srcCount++] = outlet.originCellIdx();
                    runInComponentBfs(gridW, gridD, fc.cells, compIdxOfCell, compIdxOfCell[fc.minCellIdx],
                        scratch, srcCount, flatDistLow, queue, bfsStamp, stampEpoch);

                    stampEpoch++;
                    int highCount = collectHighBoundary(gridW, gridD, fc.cells, routeFilledY, scratch);
                    runInComponentBfs(gridW, gridD, fc.cells, compIdxOfCell, compIdxOfCell[fc.minCellIdx],
                        scratch, highCount, flatDistHigh, queue, bfsStamp, stampEpoch);

                    bodyComponentRecords.add(new BodyComponentRecord(
                        cId, bodyId, fc.minCellIdx, OutletState.NONE_TERMINAL, false,
                        -1, outlet.traceId(), outlet.originCellIdx(), outlet.targetCellIdx(), outlet.segmentId()
                    ));
                }
            }
        }

        // Land (-1) and MULTI_BODY_DIVIDE (-2) components; collect dry sinks sorted by terminalCellIdx asc
        List<Integer> drySinkCells = new ArrayList<>();
        for (int compTag = 0; compTag < allComps.size(); compTag++) {
            FlatComponent fc = allComps.get(compTag);
            if (fc.ownerKey >= 0) continue;

            for (int u : fc.cells) {
                bodyPriority[u] = 2;
            }
            stampEpoch++;
            int highCount = collectHighBoundary(gridW, gridD, fc.cells, routeFilledY, scratch);
            runInComponentBfs(gridW, gridD, fc.cells, compIdxOfCell, compTag,
                scratch, highCount, flatDistHigh, queue, bfsStamp, stampEpoch);

            int lowCount = 0;
            for (int u : fc.cells) {
                int ux = u % gridW;
                int uz = u / gridW;
                float ry = routeFilledY[u];
                boolean isLow = false;
                for (int d = 0; d < 8; d++) {
                    int vx = ux + DX8[d];
                    int vz = uz + DZ8[d];
                    if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                    int v = vz * gridW + vx;
                    if (routeFilledY[v] < ry
                            || (acceptedBodyId[v] >= 0 && Float.floatToRawIntBits(routeFilledY[v]) == routeBits[u])) {
                        isLow = true;
                        break;
                    }
                }
                if (isLow) scratch[lowCount++] = u;
            }

            if (lowCount > 0) {
                stampEpoch++;
                runInComponentBfs(gridW, gridD, fc.cells, compIdxOfCell, compTag,
                    scratch, lowCount, flatDistLow, queue, bfsStamp, stampEpoch);
            } else {
                // Closed DRY_MICRO_DEPRESSION: unique representative minimizing (baseY[s], s)
                int bestS = fc.cells[0];
                for (int i = 1; i < fc.cells.length; i++) {
                    int cand = fc.cells[i];
                    int cmp = Float.compare(baseY[cand], baseY[bestS]);
                    if (cmp < 0 || (cmp == 0 && cand < bestS)) {
                        bestS = cand;
                    }
                }
                receiver[bestS] = -1;
                drySinkCells.add(bestS);
                scratch[0] = bestS;
                stampEpoch++;
                runInComponentBfs(gridW, gridD, fc.cells, compIdxOfCell, compTag,
                    scratch, 1, flatDistLow, queue, bfsStamp, stampEpoch);
            }
        }

        // Assign dry depression SinkRecords strictly in ascending terminalCellIdx order (after S_wet)
        drySinkCells.sort(Integer::compareTo);
        for (int s : drySinkCells) {
            int sinkId = sinks.size();
            sinks.add(new SinkRecord(sinkId, SinkKind.DRY_MICRO_DEPRESSION, true, -1, -1, s));
            terminalSinkOfCell[s] = sinkId;
        }

        // 4. Deterministic D8 receiver assignment using strict 5-tuple rank & C3 bounds filter
        double stepMeters = Math.max(1, step);
        for (int u = 0; u < n; u++) {
            if (receiver[u] == -1) continue; // terminal

            int cId = cellComponentId[u];
            if (cId >= 0 && compIsDraining[cId]) {
                if (u == pinnedOrigin[cId]) {
                    int target = pinnedTarget[cId];
                    if (compareRank(target, u, routeFilledY, bodyPriority, flatDistLow, flatDistHigh) >= 0) {
                        throw new IllegalStateException(
                            "Pinned outlet target " + target + " does not strictly reduce rank of " + u
                        );
                    }
                    receiver[u] = target;
                } else {
                    int ux = u % gridW;
                    int uz = u / gridW;
                    int bestV = -1;
                    for (int d = 0; d < 8; d++) {
                        int vx = ux + DX8[d];
                        int vz = uz + DZ8[d];
                        if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                        int v = vz * gridW + vx;
                        if (cellComponentId[v] != cId) continue;
                        if (flatDistLow[v] >= flatDistLow[u]) continue;
                        if (bestV == -1 || compareRank(v, bestV, routeFilledY, bodyPriority, flatDistLow, flatDistHigh) < 0) {
                            bestV = v;
                        }
                    }
                    if (bestV == -1) {
                        throw new IllegalStateException("In-component lake cell " + u + " has no lower flatDistLow neighbor");
                    }
                    receiver[u] = bestV;
                }
                continue;
            }

            // UNOWNED (-1) or MULTI_BODY_DIVIDE (-2): steepest drop among rank(v) < rank(u), else min rank(v)
            int ux = u % gridW;
            int uz = u / gridW;
            int bestSteepV = -1;
            double bestSlope = -1.0;
            int bestFlatV = -1;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                int v = vz * gridW + vx;
                if (compareRank(v, u, routeFilledY, bodyPriority, flatDistLow, flatDistHigh) >= 0) continue;
                if (routeFilledY[v] < routeFilledY[u]) {
                    double dist = (d < 4) ? stepMeters : stepMeters * DIAG_DIST;
                    double dropSlope = (routeFilledY[u] - routeFilledY[v]) / dist;
                    if (bestSteepV == -1 || dropSlope > bestSlope
                            || (dropSlope == bestSlope
                                && compareRank(v, bestSteepV, routeFilledY, bodyPriority, flatDistLow, flatDistHigh) < 0)) {
                        bestSteepV = v;
                        bestSlope = dropSlope;
                    }
                } else if (bestFlatV == -1
                        || compareRank(v, bestFlatV, routeFilledY, bodyPriority, flatDistLow, flatDistHigh) < 0) {
                    bestFlatV = v;
                }
            }
            int chosen = (bestSteepV != -1) ? bestSteepV : bestFlatV;
            if (chosen == -1) {
                throw new IllegalStateException("Non-terminal cell " + u + " has no valid lower-rank receiver");
            }
            receiver[u] = chosen;
        }

        // 5. Build CSR reverse adjacency children[v] = {p : receiver[p] == v}
        int[] inDegree = new int[n];
        for (int u = 0; u < n; u++) {
            int r = receiver[u];
            if (r != -1) inDegree[r]++;
        }
        int[] childOffsets = new int[n + 1];
        for (int u = 0; u < n; u++) {
            childOffsets[u + 1] = childOffsets[u] + inDegree[u];
        }
        int[] childCursor = Arrays.copyOf(childOffsets, n);
        int[] children = new int[childOffsets[n]];
        for (int u = 0; u < n; u++) {
            int r = receiver[u];
            if (r != -1) {
                children[childCursor[r]++] = u;
            }
        }

        // 6. Reverse BFS watershed propagation (cellSinkId[])
        int[] cellSinkId = new int[n];
        Arrays.fill(cellSinkId, -1);
        int qHead = 0, qTail = 0;
        for (int u = 0; u < n; u++) {
            if (receiver[u] == -1) {
                cellSinkId[u] = terminalSinkOfCell[u];
                queue[qTail++] = u;
            }
        }
        while (qHead < qTail) {
            int v = queue[qHead++];
            int sId = cellSinkId[v];
            for (int e = childOffsets[v]; e < childOffsets[v + 1]; e++) {
                int p = children[e];
                cellSinkId[p] = sId;
                queue[qTail++] = p;
            }
        }
        if (qTail != n) {
            throw new IllegalStateException("Receiver graph contains a cycle or orphan: reached " + qTail + "/" + n);
        }

        // 7. Iterative Kahn topological flow accumulation (int[] accumCells, double[] accumRunoff)
        int[] accumCells = new int[n];
        double[] accumRunoff = new double[n];
        double[] localRunoff = new double[n];
        int[] degWork = Arrays.copyOf(inDegree, n);
        ArrayDeque<Integer> kahn = new ArrayDeque<>();
        for (int u = 0; u < n; u++) {
            double r = Math.clamp((moisture[u] + 0.35) / 1.35, 0.05, 1.0);
            localRunoff[u] = r;
            accumCells[u] = 1;
            accumRunoff[u] = r;
            if (degWork[u] == 0) kahn.addLast(u);
        }
        int processed = 0;
        while (!kahn.isEmpty()) {
            int u = kahn.pollFirst();
            processed++;
            int v = receiver[u];
            if (v != -1) {
                accumCells[v] += accumCells[u];
                accumRunoff[v] += accumRunoff[u];
                if (--degWork[v] == 0) {
                    kahn.addLast(v);
                }
            }
        }
        if (processed != n) {
            throw new IllegalStateException("Kahn accumulation detected cycle: processed " + processed + "/" + n);
        }

        // 8. Specific-catchment Beven-Kirkby TWI (strictly geometric; zero climate moisture)
        float[] twiRaw = new float[n];
        float[] twiNorm = new float[n];
        double twiSpan = TWI_MAX - TWI_MIN;
        for (int u = 0; u < n; u++) {
            double specificAreaM = accumCells[u] * CONTOUR_WIDTH_M; // (accumCells * 100) / 10
            double tanBeta = Math.max(SLOPE_EPS, slope[u]);
            double raw = Math.log(specificAreaM / tanBeta);
            twiRaw[u] = (float) raw;
            twiNorm[u] = (float) Math.clamp((raw - TWI_MIN) / twiSpan, 0.0, 1.0);
        }

        // 9. Linear-time O(N) non-recursive reverse-tree HAND
        int[] drainCell = new int[n];
        byte[] drainKind = new byte[n];
        float[] handRaw = new float[n];
        int negHand = 0;
        qHead = 0;
        qTail = 0;
        for (int u = 0; u < n; u++) {
            if (receiver[u] == -1) {
                queue[qTail++] = u;
            }
        }
        while (qHead < qTail) {
            int u = queue[qHead++];
            if (isRiverCell != null && isRiverCell[u]) {
                drainCell[u] = u;
                drainKind[u] = (byte) DrainKind.ACTIVE_RIVER.ordinal();
            } else if (acceptedBodyId[u] >= 0) {
                drainCell[u] = u;
                drainKind[u] = (byte) DrainKind.WATER_BODY.ordinal();
            } else if (receiver[u] == -1) {
                drainCell[u] = u;
                drainKind[u] = (byte) DrainKind.TERMINAL_DRY.ordinal();
            } else {
                int r = receiver[u];
                drainCell[u] = drainCell[r];
                drainKind[u] = drainKind[r];
            }

            if (drainKind[u] == (byte) DrainKind.TERMINAL_DRY.ordinal()) {
                handRaw[u] = Float.POSITIVE_INFINITY;
            } else {
                float h = baseY[u] - baseY[drainCell[u]];
                handRaw[u] = h;
                if (h < 0.0f) negHand++;
            }

            for (int e = childOffsets[u]; e < childOffsets[u + 1]; e++) {
                queue[qTail++] = children[e];
            }
        }

        return new RoutingResult(
            receiver, cellComponentId, cellSinkId,
            accumCells, accumRunoff, twiRaw, twiNorm, handRaw, drainKind, negHand,
            List.copyOf(bodyComponentRecords), List.copyOf(sinks),
            bodyPriority, flatDistLow, flatDistHigh
        );
    }

    /** Strict 5-tuple total-order comparator: {@code (routeFilledY, bodyPriority, flatDistLow, -flatDistHigh, idx)}. */
    public static int compareRank(
        int a, int b,
        float[] routeFilledY, int[] bodyPriority, int[] flatDistLow, int[] flatDistHigh
    ) {
        int c = Float.compare(routeFilledY[a], routeFilledY[b]);
        if (c != 0) return c;
        c = Integer.compare(bodyPriority[a], bodyPriority[b]);
        if (c != 0) return c;
        c = Integer.compare(flatDistLow[a], flatDistLow[b]);
        if (c != 0) return c;
        c = Integer.compare(flatDistHigh[b], flatDistHigh[a]);
        if (c != 0) return c;
        return Integer.compare(a, b);
    }

    private static int collectHighBoundary(int gridW, int gridD, int[] cells, float[] routeFilledY, int[] out) {
        int count = 0;
        for (int u : cells) {
            int ux = u % gridW;
            int uz = u / gridW;
            float ry = routeFilledY[u];
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                int v = vz * gridW + vx;
                if (routeFilledY[v] > ry) {
                    out[count++] = u;
                    break;
                }
            }
        }
        return count;
    }

    private static void runInComponentBfs(
        int gridW, int gridD, int[] cells, int[] compIdxOfCell, int targetCompTag,
        int[] sources, int srcCount, int[] outDist, int[] queue, int[] stamp, int epoch
    ) {
        for (int u : cells) {
            outDist[u] = 0;
        }
        if (srcCount == 0) return;

        int head = 0, tail = 0;
        for (int i = 0; i < srcCount; i++) {
            int s = sources[i];
            if (stamp[s] == epoch) continue;
            stamp[s] = epoch;
            outDist[s] = 0;
            queue[tail++] = s;
        }
        while (head < tail) {
            int u = queue[head++];
            int nextDist = outDist[u] + 1;
            int ux = u % gridW;
            int uz = u / gridW;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= gridW || vz < 0 || vz >= gridD) continue;
                int v = vz * gridW + vx;
                if (compIdxOfCell[v] != targetCompTag || stamp[v] == epoch) continue;
                stamp[v] = epoch;
                outDist[v] = nextDist;
                queue[tail++] = v;
            }
        }
    }
}
