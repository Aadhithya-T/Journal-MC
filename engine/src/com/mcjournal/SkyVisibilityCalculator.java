package com.mcjournal;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;

import java.util.Arrays;

/**
 * Snapshot-derived sky-visibility lighting for Phase 2.5 M7.
 *
 * Computes a chunk-seamless sky-visibility volume [0..15] from an immutable 3x3
 * ChunkNeighborhood without mutating Chunk, VoxelSnapshot, or save formats.
 *
 * Attenuation contract:
 * - Vertical downward pass starts at 15 above topSolidY:
 *   - Air / plants: 0 vertical attenuation
 *   - Water:        1 vertical attenuation per block
 *   - Leaves:       2 vertical attenuation per block
 *   - Opaque solid: stops vertical skylight (0)
 * - 3D cardinal flood-fill (BFS) spreads across non-opaque voxels at STEP_DROP = 2
 *   per Manhattan step. Max non-zero reach is 7 blocks (15 - 2*7 = 1), strictly
 *   contained inside PAD = 8 ([-8..23] XZ). Therefore adjacent loaded chunks produce
 *   bit-for-bit identical sky visibility on shared chunk boundaries and corners.
 */
public final class SkyVisibilityCalculator {

    public static final int MAX_SKY_LIGHT = 15;
    public static final int SKY_BUCKETS = 4; // 2-bit greedy-friendly quantization [0..3]
    public static final int PAD = 8;
    public static final int GRID_XZ = Chunk.SIZE + PAD * 2; // 32
    public static final int STEP_DROP = 2;
    private static final int LEAF_VERTICAL_DROP = 2;
    private static final int WATER_VERTICAL_DROP = 1;

    private static final byte OPACITY_TRANSPARENT = 0;
    private static final byte OPACITY_WATER = 1;
    private static final byte OPACITY_LEAVES = 2;
    private static final byte OPACITY_OPAQUE = 3;

    private static final int[] DIR_X = {1, -1, 0, 0, 0, 0};
    private static final int[] DIR_Y = {0, 0, 1, -1, 0, 0};
    private static final int[] DIR_Z = {0, 0, 0, 0, 1, -1};

    private static volatile byte[] opacityTable = buildOpacityTable();

    private static final ThreadLocal<SkyVolume> THREAD_VOLUME =
            ThreadLocal.withInitial(SkyVolume::new);

    private SkyVisibilityCalculator() {}

    private static byte[] buildOpacityTable() {
        int count = Math.max(1, BlockStateRegistry.getTotalStates());
        byte[] table = new byte[count];
        for (int id = 0; id < count; id++) {
            BlockState state = BlockStateRegistry.getStateById(id);
            if (state == null || state.isAir() || state.isPlant()) {
                table[id] = OPACITY_TRANSPARENT;
            } else if (state.is(Blocks.WATER)) {
                table[id] = OPACITY_WATER;
            } else if (state.isLeaves()) {
                table[id] = OPACITY_LEAVES;
            } else if (state.isSolid()) {
                table[id] = OPACITY_OPAQUE;
            } else {
                table[id] = OPACITY_TRANSPARENT;
            }
        }
        return table;
    }

    private static byte[] getOpacityTable() {
        byte[] tbl = opacityTable;
        int currentCount = BlockStateRegistry.getTotalStates();
        if (tbl.length < currentCount) {
            tbl = buildOpacityTable();
            opacityTable = tbl;
        }
        return tbl;
    }

    private static byte classifyOpacity(int stateId, byte[] tbl) {
        if (stateId <= 0) return OPACITY_TRANSPARENT;
        if (stateId < tbl.length) return tbl[stateId];
        BlockState state = BlockStateRegistry.getStateById(stateId);
        if (state == null || state.isAir() || state.isPlant()) return OPACITY_TRANSPARENT;
        if (state.is(Blocks.WATER)) return OPACITY_WATER;
        if (state.isLeaves()) return OPACITY_LEAVES;
        if (state.isSolid()) return OPACITY_OPAQUE;
        return OPACITY_TRANSPARENT;
    }

    /**
     * Returns true if changing a voxel from {@code oldState} to {@code newState} alters
     * its sky-light attenuation class (and may therefore affect neighboring chunks).
     */
    public static boolean affectsSkyLight(BlockState oldState, BlockState newState) {
        byte[] tbl = getOpacityTable();
        int oldId = (oldState != null) ? oldState.getStateId() : 0;
        int newId = (newState != null) ? newState.getStateId() : 0;
        return classifyOpacity(oldId, tbl) != classifyOpacity(newId, tbl);
    }

    /**
     * Quantizes a [0..15] sky-light value into 4 greedy-meshing buckets [0..3]:
     *   0 (0.00): deep cave / fully sheltered (0..2)
     *   1 (0.33): deep overhang / dim cavern (3..6)
     *   2 (0.67): cave mouth / dappled forest shade (7..11)
     *   3 (1.00): open sky & minor ledges (12..15)
     * Preserves high greedy merge ratio while vertex interpolation yields smooth transitions.
     */
    public static int quantizeBucket(int skyLight15) {
        if (skyLight15 >= 12) return 3;
        if (skyLight15 >= 7) return 2;
        if (skyLight15 >= 3) return 1;
        return 0;
    }

    public static float bucketToNormalized(int bucket) {
        return Math.clamp(bucket, 0, SKY_BUCKETS - 1) / (float) (SKY_BUCKETS - 1);
    }

    /**
     * Computes sky visibility for {@code neighborhood} into the calling thread's reusable volume.
     * Returned volume is valid until the next call on the same thread (never stored across tasks).
     */
    public static SkyVolume compute(ChunkNeighborhood neighborhood) {
        SkyVolume vol = THREAD_VOLUME.get();
        vol.compute(neighborhood, getOpacityTable());
        return vol;
    }

    /**
     * Computes sky visibility into a dedicated instance (useful for focused unit tests).
     */
    public static SkyVolume computeStandalone(ChunkNeighborhood neighborhood) {
        SkyVolume vol = new SkyVolume();
        vol.compute(neighborhood, getOpacityTable());
        return vol;
    }

    /**
     * Fast single-point sky-visibility query in [0.0..1.0] for dynamic render elements
     * (first-person held hand, ambient environmental particles).
     * Performs an upward column check first (O(1) fast exit outdoors) and only runs a
     * bounded radius-7 horizontal search when sheltered beneath an opaque ceiling.
     */
    public static float samplePointSkyVisibility(ChunkManager cm, int wx, int wy, int wz) {
        if (cm == null) return 1.0f;
        int clampedY = Math.clamp(wy, 0, Chunk.HEIGHT - 1);
        byte[] tbl = getOpacityTable();

        int overhead = columnSkyLight(cm, wx, clampedY, wz, tbl);
        if (overhead >= MAX_SKY_LIGHT) {
            return 1.0f;
        }
        if (classifyOpacity(cm.getStateIdAt(wx, clampedY, wz), tbl) == OPACITY_OPAQUE) {
            return overhead / (float) MAX_SKY_LIGHT;
        }

        // Bounded Manhattan check (max reach 7 matching STEP_DROP=2)
        int best = overhead;
        for (int r = 1; r <= 7; r++) {
            int maxPossible = MAX_SKY_LIGHT - r * STEP_DROP;
            if (maxPossible <= best) break;
            for (int dx = -r; dx <= r; dx++) {
                int rem = r - Math.abs(dx);
                if (rem == 0) {
                    int c = columnSkyLight(cm, wx + dx, clampedY, wz, tbl) - r * STEP_DROP;
                    if (c > best && hasUnblockedHorizontalStep(cm, wx, clampedY, wz, wx + dx, wz, tbl)) {
                        best = c;
                    }
                } else {
                    int c1 = columnSkyLight(cm, wx + dx, clampedY, wz + rem, tbl) - r * STEP_DROP;
                    if (c1 > best && hasUnblockedHorizontalStep(cm, wx, clampedY, wz, wx + dx, wz + rem, tbl)) {
                        best = c1;
                    }
                    int c2 = columnSkyLight(cm, wx + dx, clampedY, wz - rem, tbl) - r * STEP_DROP;
                    if (c2 > best && hasUnblockedHorizontalStep(cm, wx, clampedY, wz, wx + dx, wz - rem, tbl)) {
                        best = c2;
                    }
                }
            }
        }
        return Math.clamp(best / (float) MAX_SKY_LIGHT, 0.0f, 1.0f);
    }

    private static int columnSkyLight(ChunkManager cm, int wx, int targetY, int wz, byte[] tbl) {
        int col = MAX_SKY_LIGHT;
        for (int y = Chunk.HEIGHT - 1; y >= targetY; y--) {
            int sid = cm.getStateIdAt(wx, y, wz);
            if (sid == 0) continue;
            byte op = classifyOpacity(sid, tbl);
            if (op == OPACITY_OPAQUE) return 0;
            if (op == OPACITY_LEAVES) {
                col -= LEAF_VERTICAL_DROP;
            } else if (op == OPACITY_WATER) {
                col -= WATER_VERTICAL_DROP;
            }
            if (col <= 0) return 0;
        }
        return col;
    }

    private static boolean hasUnblockedHorizontalStep(ChunkManager cm, int x0, int y, int z0, int x1, int z1, byte[] tbl) {
        // Check straight L-path transparency so thin solid walls block outside sky light
        int sx = Integer.compare(x1, x0);
        int sz = Integer.compare(z1, z0);
        boolean xFirst = true;
        int cx = x0, cz = z0;
        while (cx != x1) {
            cx += sx;
            if (classifyOpacity(cm.getStateIdAt(cx, y, cz), tbl) == OPACITY_OPAQUE) { xFirst = false; break; }
        }
        if (xFirst) {
            while (cz != z1) {
                cz += sz;
                if (classifyOpacity(cm.getStateIdAt(cx, y, cz), tbl) == OPACITY_OPAQUE) { xFirst = false; break; }
            }
        }
        if (xFirst) return true;

        cx = x0; cz = z0;
        while (cz != z1) {
            cz += sz;
            if (classifyOpacity(cm.getStateIdAt(cx, y, cz), tbl) == OPACITY_OPAQUE) return false;
        }
        while (cx != x1) {
            cx += sx;
            if (classifyOpacity(cm.getStateIdAt(cx, y, cz), tbl) == OPACITY_OPAQUE) return false;
        }
        return true;
    }

    public static final class SkyVolume {
        private final byte[] opacity = new byte[GRID_XZ * Chunk.HEIGHT * GRID_XZ];
        private final byte[] light = new byte[GRID_XZ * Chunk.HEIGHT * GRID_XZ];
        private final short[] colTopY = new short[GRID_XZ * GRID_XZ];
        private int[] queue = new int[8192];
        private int topY = 0; // Highest Y where any non-transparent voxel exists (+1), above topY is always MAX_SKY_LIGHT

        private static int idx(int gx, int y, int gz) {
            return (y * GRID_XZ + gz) * GRID_XZ + gx;
        }

        private void push(int gx, int y, int gz, int tail) {
            if (tail >= queue.length) {
                queue = Arrays.copyOf(queue, queue.length * 2);
            }
            queue[tail] = (y << 10) | (gz << 5) | gx;
        }

        void compute(ChunkNeighborhood neighborhood, byte[] opacityLut) {
            boolean fastTile = neighborhood.isFullTileNeighborhood();
            int highestNonAir = -1;

            // 1. Single-pass downward scan per column using direct snapshot arrays when possible
            //    Eliminates duplicate full-height getStateId() calls across the 32x32 footprint.
            for (int gz = 0; gz < GRID_XZ; gz++) {
                int lz = gz - PAD;
                int czIdx = (lz < 0) ? -1 : (lz >= Chunk.SIZE ? 1 : 0);
                int subZ = (czIdx == -1) ? lz + Chunk.SIZE : (czIdx == 1 ? lz - Chunk.SIZE : lz);
                int subZBase = subZ * Chunk.SIZE;

                for (int gx = 0; gx < GRID_XZ; gx++) {
                    int lx = gx - PAD;
                    int colIdx = gz * GRID_XZ + gx;
                    int colTop = -1;

                    if (fastTile) {
                        int cxIdx = (lx < 0) ? -1 : (lx >= Chunk.SIZE ? 1 : 0);
                        int subX = (cxIdx == -1) ? lx + Chunk.SIZE : (cxIdx == 1 ? lx - Chunk.SIZE : lx);
                        short[] raw = neighborhood.getRawStateIds(cxIdx, czIdx);
                        if (raw != null) {
                            int colOff = subZBase + subX;
                            // Skip empty sky quickly until first non-zero voxel
                            int y = Chunk.HEIGHT - 1;
                            int rIdx = y * 256 + colOff;
                            for (; y >= 0; y--, rIdx -= 256) {
                                int sid = raw[rIdx] & 0xFFFF;
                                if (sid == 0) continue;
                                byte op = classifyOpacity(sid, opacityLut);
                                if (op != OPACITY_TRANSPARENT) {
                                    colTop = y;
                                    break;
                                }
                            }
                            if (colTop >= 0) {
                                if (colTop > highestNonAir) highestNonAir = colTop;
                                int colLight = MAX_SKY_LIGHT;
                                for (int ry = colTop; ry >= 0; ry--, rIdx -= 256) {
                                    int i = idx(gx, ry, gz);
                                    int sid = raw[rIdx] & 0xFFFF;
                                    byte op = (sid == 0) ? OPACITY_TRANSPARENT : classifyOpacity(sid, opacityLut);
                                    opacity[i] = op;
                                    if (op == OPACITY_OPAQUE) {
                                        colLight = 0;
                                        light[i] = 0;
                                    } else {
                                        if (op == OPACITY_LEAVES) {
                                            colLight = Math.max(0, colLight - LEAF_VERTICAL_DROP);
                                        } else if (op == OPACITY_WATER) {
                                            colLight = Math.max(0, colLight - WATER_VERTICAL_DROP);
                                        }
                                        light[i] = (byte) colLight;
                                    }
                                }
                            }
                        }
                    } else {
                        for (int y = Chunk.HEIGHT - 1; y >= 0; y--) {
                            int sid = neighborhood.getStateId(lx, y, lz);
                            if (sid == 0) continue;
                            byte op = classifyOpacity(sid, opacityLut);
                            if (op != OPACITY_TRANSPARENT) {
                                colTop = y;
                                break;
                            }
                        }
                        if (colTop >= 0) {
                            if (colTop > highestNonAir) highestNonAir = colTop;
                            int colLight = MAX_SKY_LIGHT;
                            for (int y = colTop; y >= 0; y--) {
                                int i = idx(gx, y, gz);
                                int sid = neighborhood.getStateId(lx, y, lz);
                                byte op = (sid == 0) ? OPACITY_TRANSPARENT : classifyOpacity(sid, opacityLut);
                                opacity[i] = op;
                                if (op == OPACITY_OPAQUE) {
                                    colLight = 0;
                                    light[i] = 0;
                                } else {
                                    if (op == OPACITY_LEAVES) {
                                        colLight = Math.max(0, colLight - LEAF_VERTICAL_DROP);
                                    } else if (op == OPACITY_WATER) {
                                        colLight = Math.max(0, colLight - WATER_VERTICAL_DROP);
                                    }
                                    light[i] = (byte) colLight;
                                }
                            }
                        }
                    }
                    colTopY[colIdx] = (short) colTop;
                }
            }

            if (highestNonAir < 0) {
                this.topY = -1; // Entire region is empty air -> full skylight everywhere
                return;
            }
            this.topY = Math.min(Chunk.HEIGHT - 1, highestNonAir + 1);

            // 2. Fill open-air slices between each column's colTop and global topY
            final int yStride = GRID_XZ * GRID_XZ;
            for (int gz = 0; gz < GRID_XZ; gz++) {
                int rowBase = gz * GRID_XZ;
                for (int gx = 0; gx < GRID_XZ; gx++) {
                    int startY = colTopY[rowBase + gx] + 1;
                    int i = startY * yStride + rowBase + gx;
                    for (int y = startY; y <= topY; y++, i += yStride) {
                        opacity[i] = OPACITY_TRANSPARENT;
                        light[i] = MAX_SKY_LIGHT;
                    }
                }
            }

            // 3. Seed BFS strictly with frontier voxels bordering darker non-opaque space
            int head = 0;
            int tail = 0;
            for (int y = 0; y < topY; y++) {
                int yOffset = y * yStride;
                for (int gz = 0; gz < GRID_XZ; gz++) {
                    int rowOffset = yOffset + gz * GRID_XZ;
                    for (int gx = 0; gx < GRID_XZ; gx++) {
                        int i = rowOffset + gx;
                        int lv = light[i];
                        if (lv <= STEP_DROP) continue;
                        int target = lv - STEP_DROP;

                        if ((gx + 1 < GRID_XZ && opacity[i + 1] != OPACITY_OPAQUE && light[i + 1] < target)
                                || (gx > 0 && opacity[i - 1] != OPACITY_OPAQUE && light[i - 1] < target)
                                || (gz + 1 < GRID_XZ && opacity[i + GRID_XZ] != OPACITY_OPAQUE && light[i + GRID_XZ] < target)
                                || (gz > 0 && opacity[i - GRID_XZ] != OPACITY_OPAQUE && light[i - GRID_XZ] < target)
                                || (opacity[i + yStride] != OPACITY_OPAQUE && light[i + yStride] < target)
                                || (y > 0 && opacity[i - yStride] != OPACITY_OPAQUE && light[i - yStride] < target)) {
                            push(gx, y, gz, tail);
                            tail++;
                        }
                    }
                }
            }

            // 4. Bounded 3D cardinal flood-fill propagation
            while (head < tail) {
                int packed = queue[head++];
                int gx = packed & 31;
                int gz = (packed >> 5) & 31;
                int y = packed >>> 10;

                int lv = light[idx(gx, y, gz)];
                int nextLv = lv - STEP_DROP;
                if (nextLv <= 0) continue;

                for (int d = 0; d < 6; d++) {
                    int nx = gx + DIR_X[d];
                    int ny = y + DIR_Y[d];
                    int nz = gz + DIR_Z[d];
                    if (nx < 0 || nx >= GRID_XZ || nz < 0 || nz >= GRID_XZ || ny < 0 || ny > topY) continue;
                    int ni = idx(nx, ny, nz);
                    if (opacity[ni] == OPACITY_OPAQUE) continue;
                    if (light[ni] < nextLv) {
                        light[ni] = (byte) nextLv;
                        if (nextLv > STEP_DROP) {
                            push(nx, ny, nz, tail);
                            tail++;
                        }
                    }
                }
            }
        }

        public int getTopY() {
            return topY;
        }

        /**
         * Returns integer sky visibility [0..15] at chunk-local voxel coordinates
         * (lx in [-8..23], y in [0..255], lz in [-8..23]).
         */
        public int getSkyLight(int lx, int y, int lz) {
            if (y < 0) return 0;
            if (y > topY || topY < 0) return MAX_SKY_LIGHT;
            int gx = lx + PAD;
            int gz = lz + PAD;
            if (gx < 0 || gx >= GRID_XZ || gz < 0 || gz >= GRID_XZ) return MAX_SKY_LIGHT;
            return light[idx(gx, y, gz)] & 0xFF;
        }

        /**
         * Smooth corner sky visibility [0..15] for a solid block face corner.
         * Averages non-opaque voxels sharing the corner in the face plane so exposed block
         * corners touching small ledges retain full sky light (leaving crevice shading to AO),
         * while overhangs and cave entrances transition smoothly without hard steps.
         */
        public int sampleFaceCorner(int lx, int y, int lz, GreedySliceMesher.FaceDef face, int cornerIdx) {
            if (topY < 0) return MAX_SKY_LIGHT;
            int fx = lx + face.dir[0];
            int fy = y + face.dir[1];
            int fz = lz + face.dir[2];
            if (fy > topY) return MAX_SKY_LIGHT;
            if (fy < 0) return 0;

            int uSign = face.cornerOffsets[cornerIdx][0];
            int vSign = face.cornerOffsets[cornerIdx][1];

            int ux = face.uAxis[0] * uSign;
            int uy = face.uAxis[1] * uSign;
            int uz = face.uAxis[2] * uSign;

            int vx = face.vAxis[0] * vSign;
            int vy = face.vAxis[1] * vSign;
            int vz = face.vAxis[2] * vSign;

            int sum = 0;
            int count = 0;

            // Sample center face air voxel + two cardinal tangent neighbors + diagonal neighbor
            int sx0 = fx, sy0 = fy, sz0 = fz;
            if (!isOpaque(sx0, sy0, sz0)) { sum += getSkyLight(sx0, sy0, sz0); count++; }
            int sx1 = fx + ux, sy1 = fy + uy, sz1 = fz + uz;
            if (!isOpaque(sx1, sy1, sz1)) { sum += getSkyLight(sx1, sy1, sz1); count++; }
            int sx2 = fx + vx, sy2 = fy + vy, sz2 = fz + vz;
            if (!isOpaque(sx2, sy2, sz2)) { sum += getSkyLight(sx2, sy2, sz2); count++; }
            int sx3 = fx + ux + vx, sy3 = fy + uy + vy, sz3 = fz + uz + vz;
            if (!isOpaque(sx3, sy3, sz3)) { sum += getSkyLight(sx3, sy3, sz3); count++; }

            if (count == 0) return 0;
            return Math.clamp(Math.round((float) sum / (float) count), 0, MAX_SKY_LIGHT);
        }

        /**
         * Symmetric 2x2x2 vertex-corner sky visibility in [0.0..1.0] for foliage leaves.
         * Shared corners across adjacent blocks and chunk boundaries sample the exact same set.
         */
        public float sampleVertexCornerNormalized(int vx, int vy, int vz) {
            if (topY < 0 || vy > topY + 1) return 1.0f;
            int sum = 0;
            int count = 0;
            for (int dy = -1; dy <= 0; dy++) {
                for (int dz = -1; dz <= 0; dz++) {
                    for (int dx = -1; dx <= 0; dx++) {
                        int lx = vx + dx;
                        int y = vy + dy;
                        int lz = vz + dz;
                        if (!isOpaque(lx, y, lz)) {
                            sum += getSkyLight(lx, y, lz);
                            count++;
                        }
                    }
                }
            }
            if (count == 0) return 0.0f;
            return Math.clamp((float) sum / (float) (count * MAX_SKY_LIGHT), 0.0f, 1.0f);
        }

        /**
         * Symmetric 2x2 horizontal corner sky visibility in [0.0..1.0] for water surfaces.
         */
        public float sampleWaterCornerNormalized(int vx, int sampleY, int vz) {
            if (topY < 0 || sampleY > topY) return 1.0f;
            int sum = 0;
            int count = 0;
            for (int dz = -1; dz <= 0; dz++) {
                for (int dx = -1; dx <= 0; dx++) {
                    int lx = vx + dx;
                    int lz = vz + dz;
                    if (!isOpaque(lx, sampleY, lz)) {
                        sum += getSkyLight(lx, sampleY, lz);
                        count++;
                    }
                }
            }
            if (count == 0) return 0.0f;
            return Math.clamp((float) sum / (float) (count * MAX_SKY_LIGHT), 0.0f, 1.0f);
        }

        public float getSkyLightNormalized(int lx, int y, int lz) {
            return getSkyLight(lx, y, lz) / (float) MAX_SKY_LIGHT;
        }

        private boolean isOpaque(int lx, int y, int lz) {
            if (y < 0) return true;
            if (y > topY || topY < 0) return false;
            int gx = lx + PAD;
            int gz = lz + PAD;
            if (gx < 0 || gx >= GRID_XZ || gz < 0 || gz >= GRID_XZ) return false;
            return opacity[idx(gx, y, gz)] == OPACITY_OPAQUE;
        }
    }
}
