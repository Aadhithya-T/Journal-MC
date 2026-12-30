package com.mcjournal;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

/**
 * Caches a 3x3 grid of chunks centered around a chunk being meshed.
 * Provides direct array access for voxel and neighbor queries,
 * eliminating all ConcurrentHashMap lookups, Math.floorDiv calls,
 * and ChunkPos object allocations during chunk meshing.
 *
 * Fully bounds-aware:
 * - Recognizes out-of-world coordinates and neighbor boundaries.
 * - Restricts partial chunks along the world perimeter.
 * - Out-of-world space is transparent air that does NOT darken AO.
 */
public class ChunkNeighborhood {
    private final Chunk center;
    private final Chunk[][] chunks = new Chunk[3][3];
    private final short[][][] stateArrays = new short[3][3][];
    private final WorldBounds bounds;
    private final int centerCx;
    private final int centerCz;
    private final int maxLx;
    private final int maxLz;

    public ChunkNeighborhood(Chunk center, ChunkManager manager) {
        this(center, manager, (manager != null) ? manager.getWorldBounds() : WorldBounds.DEFAULT);
    }

    public ChunkNeighborhood(Chunk center, ChunkManager manager, WorldBounds bounds) {
        this.center = center;
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.centerCx = center.getCx();
        this.centerCz = center.getCz();
        this.maxLx = this.bounds.getValidLocalBlockCountX(centerCx);
        this.maxLz = this.bounds.getValidLocalBlockCountZ(centerCz);

        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int neighborCx = centerCx + dx;
                int neighborCz = centerCz + dz;

                Chunk chunk;
                if (dx == 0 && dz == 0) {
                    chunk = center;
                } else if (!this.bounds.isValidChunk(neighborCx, neighborCz)) {
                    chunk = null; // Strictly do not look up or query out-of-world chunks
                } else if (manager != null) {
                    chunk = manager.getChunk(neighborCx, neighborCz);
                } else {
                    chunk = null;
                }
                chunks[dx + 1][dz + 1] = chunk;
                if (chunk != null) {
                    stateArrays[dx + 1][dz + 1] = chunk.createSnapshot().ownedStateIds();
                }
            }
        }
    }

    public static ChunkNeighborhood of(Chunk center, ChunkManager manager) {
        return new ChunkNeighborhood(center, manager);
    }

    public Chunk getCenter() {
        return center;
    }

    public int getCenterCx() {
        return centerCx;
    }

    public int getCenterCz() {
        return centerCz;
    }

    public int getMaxLx() {
        return maxLx;
    }

    public int getMaxLz() {
        return maxLz;
    }

    public WorldBounds getWorldBounds() {
        return bounds;
    }

    /**
     * Package-private direct access to a snapshot's raw voxel array for high-throughput
     * internal consumers (SkyVisibilityCalculator). Callers must not mutate the array.
     */
    short[] getRawStateIds(int dx, int dz) {
        if (dx < -1 || dx > 1 || dz < -1 || dz > 1) return null;
        return stateArrays[dx + 1][dz + 1];
    }

    /**
     * Returns true if the 3x3 chunk neighborhood touches no partial edge chunks
     * (all loaded chunks inside the neighborhood have full 16x16 valid footprints).
     */
    boolean isFullTileNeighborhood() {
        if (maxLx < Chunk.SIZE || maxLz < Chunk.SIZE) return false;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = centerCx + dx;
                int cz = centerCz + dz;
                if (bounds.isValidChunk(cx, cz)
                        && (bounds.getValidLocalBlockCountX(cx) < Chunk.SIZE
                            || bounds.getValidLocalBlockCountZ(cz) < Chunk.SIZE)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Checks if a neighbor chunk in cardinal direction (dirX, dirZ) is outside world bounds.
     * e.g. for center (0, 0), dirX = -1 returns true.
     */
    public boolean isNeighborOutOfWorld(int dirX, int dirZ) {
        return !bounds.isValidChunk(centerCx + dirX, centerCz + dirZ);
    }

    /**
     * Checks if a neighbor chunk in direction (dirX, dirZ) is loaded in memory.
     * Out-of-world chunks always return false.
     */
    public boolean isNeighborLoaded(int dirX, int dirZ) {
        if (dirX < -1 || dirX > 1 || dirZ < -1 || dirZ > 1) {
            return false;
        }
        if (dirX == 0 && dirZ == 0) return true;
        if (isNeighborOutOfWorld(dirX, dirZ)) return false;
        return chunks[dirX + 1][dirZ + 1] != null;
    }

    /**
     * Checks whether local coordinates relative to the center chunk are outside the finite world.
     */
    public boolean isOutOfWorld(int lx, int y, int lz) {
        if (y < 0 || y >= Chunk.HEIGHT) return true;
        int wx = centerCx * Chunk.SIZE + lx;
        int wz = centerCz * Chunk.SIZE + lz;
        return !bounds.isValidHorizontal(wx, wz);
    }

    /**
     * Fast direct-array lookup for state IDs.
     * Coordinates are local to the center chunk (lx in [-1..16], lz in [-1..16], y in [0..255]).
     * Automatically treats out-of-world blocks and unloaded chunks as Air (0).
     */
    public int getStateId(int lx, int y, int lz) {
        if (y < 0 || y >= Chunk.HEIGHT) {
            return 0; // Air
        }

        // Fast path: inside center chunk
        if (lx >= 0 && lx < Chunk.SIZE && lz >= 0 && lz < Chunk.SIZE) {
            if (lx >= maxLx || lz >= maxLz) {
                return 0; // Partial chunk invalid voxel is strictly Air
            }
            short[] raw = stateArrays[1][1];
            if (raw == null) return 0;
            return raw[(y * Chunk.SIZE + lz) * Chunk.SIZE + lx] & 0xFFFF;
        }

        int chunkIdxX = 1;
        int chunkIdxZ = 1;
        int targetLx = lx;
        int targetLz = lz;

        if (targetLx < 0) {
            chunkIdxX = 0;
            targetLx += Chunk.SIZE;
        } else if (targetLx >= Chunk.SIZE) {
            chunkIdxX = 2;
            targetLx -= Chunk.SIZE;
        }

        if (targetLz < 0) {
            chunkIdxZ = 0;
            targetLz += Chunk.SIZE;
        } else if (targetLz >= Chunk.SIZE) {
            chunkIdxZ = 2;
            targetLz -= Chunk.SIZE;
        }

        // Out of 3x3 neighborhood bounds safety check
        if (targetLx < 0 || targetLx >= Chunk.SIZE || targetLz < 0 || targetLz >= Chunk.SIZE) {
            return 0;
        }

        int targetCx = centerCx + (chunkIdxX - 1);
        int targetCz = centerCz + (chunkIdxZ - 1);

        if (!bounds.isValidChunk(targetCx, targetCz)) {
            return 0; // Out-of-world neighbor chunk treated as Air
        }

        if (targetLx >= bounds.getValidLocalBlockCountX(targetCx) ||
            targetLz >= bounds.getValidLocalBlockCountZ(targetCz)) {
            return 0; // Partial chunk invalid voxel in neighbor chunk treated as Air
        }

        short[] raw = stateArrays[chunkIdxX][chunkIdxZ];
        if (raw == null) {
            return 0; // Unloaded neighbor treated as Air
        }
        return raw[(y * Chunk.SIZE + targetLz) * Chunk.SIZE + targetLx] & 0xFFFF;
    }

    public BlockState getBlockState(int lx, int y, int lz) {
        int id = getStateId(lx, y, lz);
        return BlockStateRegistry.getStateById(id);
    }

    /**
     * Fast check whether voxel is solid for Ambient Occlusion.
     * (Solid and not foliage leaves).
     * Out-of-world space returns false so it does NOT darken edges.
     */
    public boolean isAOSolid(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return false;
        BlockState state = BlockStateRegistry.getStateById(stateId);
        return state.isSolid() && !state.isLeaves();
    }

    /**
     * Fast check whether voxel is transparent.
     * Out-of-world space is treated as transparent Air so perimeter faces render.
     */
    public boolean isTransparent(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return true;
        return BlockStateRegistry.getStateById(stateId).isTransparent();
    }

    /**
     * Fast check whether voxel is solid.
     */
    public boolean isSolid(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return false;
        return BlockStateRegistry.getStateById(stateId).isSolid();
    }

    /**
     * Fast check whether voxel is water.
     */
    public boolean isWater(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return false;
        return BlockStateRegistry.getStateById(stateId).is(Blocks.WATER);
    }

    /**
     * Fast check whether voxel is foliage leaves.
     */
    public boolean isLeaves(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return false;
        return BlockStateRegistry.getStateById(stateId).isLeaves();
    }

    /**
     * Fast check whether voxel is a tree log.
     */
    public boolean isLog(int lx, int y, int lz) {
        int stateId = getStateId(lx, y, lz);
        if (stateId == 0) return false;
        return BlockStateRegistry.getStateById(stateId).isLog();
    }

    /**
     * Symmetric 2x2x2 leaf-corner canopy Ambient Occlusion in [0.52..1.0].
     * Counts neighboring leaves and solid occluders (logs/stone/dirt) around vertex corner (vx, vy, vz).
     * Isolated single leaf blocks receive 1.00 (zero self-darkening), while dense interiors
     * settle smoothly into readable shade without crushing to black.
     */
    public float computeLeafCornerAO(int vx, int vy, int vz, float faceNormalY) {
        int leafCount = 0;
        int solidCount = 0;
        for (int dy = -1; dy <= 0; dy++) {
            for (int dz = -1; dz <= 0; dz++) {
                for (int dx = -1; dx <= 0; dx++) {
                    int sid = getStateId(vx + dx, vy + dy, vz + dz);
                    if (sid == 0) continue;
                    BlockState st = BlockStateRegistry.getStateById(sid);
                    if (st.isLeaves()) {
                        leafCount++;
                    } else if (st.isSolid()) {
                        solidCount++;
                    }
                }
            }
        }
        // Subtract 1 so the owning leaf block itself does not darken an isolated block's silhouette
        float adjLeaves = Math.max(0, leafCount - 1);
        float occ = adjLeaves * 0.052f + solidCount * 0.115f;
        float ao = 1.0f - Math.min(0.42f, occ);
        // Subtle crown lighting cue: bright sunlit tops, gently sheltered undersides
        if (faceNormalY > 0.5f) {
            ao += 0.05f;
        } else if (faceNormalY < -0.5f) {
            ao -= 0.08f;
        }
        return Math.clamp(ao, 0.52f, 1.0f);
    }

    /**
     * Symmetric 2x2x2 leaf-corner wind rigidity weight in [0.30..1.0].
     * Corners shared across adjacent leaf blocks (including across chunk boundaries)
     * evaluate the exact same neighbor set so canopies sway without cracking or seams.
     */
    public float computeLeafWindWeight(int vx, int vy, int vz) {
        int leafCount = 0;
        for (int dy = -1; dy <= 0; dy++) {
            for (int dz = -1; dz <= 0; dz++) {
                for (int dx = -1; dx <= 0; dx++) {
                    int sid = getStateId(vx + dx, vy + dy, vz + dz);
                    if (sid == 0) continue;
                    BlockState st = BlockStateRegistry.getStateById(sid);
                    if (st.isLog() || (st.isSolid() && !st.isLeaves())) {
                        return 0.30f; // Anchored near trunks, branches, or cliff walls
                    }
                    if (st.isLeaves()) {
                        leafCount++;
                    }
                }
            }
        }
        if (leafCount <= 2) return 1.00f; // Airy outer canopy tips
        if (leafCount <= 4) return 0.78f;
        return 0.58f; // Dense interior breathes gently without excess distortion
    }

    public float computeWaterColumnDepth(int lx, int y, int lz) {
        int depth = 1;
        for (int dy = 1; dy <= 16; dy++) {
            int checkY = y - dy;
            if (checkY < 0) break;
            if (isWater(lx, checkY, lz)) {
                depth++;
            } else {
                break;
            }
        }
        return (float) depth;
    }

    /**
     * Symmetric vertex-corner shoreline adjacency factor in [0.0..1.0].
     * Grid corner (vx, vz) is shared by the 4 voxel cells (vx-1..vx, vz-1..vz):
     * - 1.00: corner directly touches a solid block at water level (exact shore contact seam)
     * - 0.50: 1 block away cardinally from solid terrain
     * - 0.24: outer diagonal / 2-block shallow bank falloff
     * - 0.00: open water
     * Stays strictly within the 3x3 chunk neighborhood bounds.
     */
    public float computeWaterShoreline(int vx, int y, int vz) {
        int solidCore = 0;
        for (int dx = -1; dx <= 0; dx++) {
            for (int dz = -1; dz <= 0; dz++) {
                if (isSolid(vx + dx, y, vz + dz)) {
                    solidCore++;
                }
            }
        }
        if (solidCore > 0) {
            return 1.0f;
        }

        // Ring 1 cardinal extensions (4 pairs adjacent to the shared 2x2 vertex core)
        boolean cardinalNear =
            isSolid(vx - 2, y, vz - 1) || isSolid(vx - 2, y, vz) ||
            isSolid(vx + 1, y, vz - 1) || isSolid(vx + 1, y, vz) ||
            isSolid(vx - 1, y, vz - 2) || isSolid(vx, y, vz - 2) ||
            isSolid(vx - 1, y, vz + 1) || isSolid(vx, y, vz + 1);
        if (cardinalNear) {
            return 0.48f;
        }

        // Outer diagonal corners (keeps rounded coves smooth without sharp steps)
        boolean diagNear =
            isSolid(vx - 2, y, vz - 2) || isSolid(vx + 1, y, vz - 2) ||
            isSolid(vx - 2, y, vz + 1) || isSolid(vx + 1, y, vz + 1);
        if (diagNear) {
            return 0.22f;
        }

        return 0.0f;
    }

    /**
     * Returns {@code true} only for E5.5 V7+ hydrology worlds, isolating V7 rendering adjustments
     * from frozen V1-V6 meshing behavior.
     */
    public boolean isHydrologyV7() {
        return this.bounds.getConfig().generationVersion()
            >= com.mcjournal.world.WorldConfiguration.HYDROLOGY_GENERATION_VERSION;
    }

    /**
     * Detects 1-block-wide pinched channel voxels (such as narrow carved lake spillways and
     * 1-block mountain brooks) where opposing banks or 3+ solid sides pinch the water column.
     * Used strictly on V7 worlds to prevent full-width white contact-foam saturation while
     * keeping ordinary 2+ block rivers, lakes, inland seas, and ocean shorelines untouched.
     */
    public boolean isNarrowChannelBlock(int lx, int y, int lz) {
        boolean sE = isSolid(lx + 1, y, lz);
        boolean sW = isSolid(lx - 1, y, lz);
        boolean sS = isSolid(lx, y, lz + 1);
        boolean sN = isSolid(lx, y, lz - 1);
        if ((sE && sW) || (sS && sN)) return true;
        int solidCount = (sE ? 1 : 0) + (sW ? 1 : 0) + (sS ? 1 : 0) + (sN ? 1 : 0);
        if (solidCount >= 3) return true;
        // 90-degree turn corner inside a 1-block-wide spillway (2 solid, 2 water where an adjacent water neighbor is pinched)
        if (solidCount == 2) {
            if (!sE && isWater(lx + 1, y, lz) && isOpposingPinched(lx + 1, y, lz)) return true;
            if (!sW && isWater(lx - 1, y, lz) && isOpposingPinched(lx - 1, y, lz)) return true;
            if (!sS && isWater(lx, y, lz + 1) && isOpposingPinched(lx, y, lz + 1)) return true;
            if (!sN && isWater(lx, y, lz - 1) && isOpposingPinched(lx, y, lz - 1)) return true;
        }
        return false;
    }

    private boolean isOpposingPinched(int lx, int y, int lz) {
        return (isSolid(lx + 1, y, lz) && isSolid(lx - 1, y, lz))
            || (isSolid(lx, y, lz + 1) && isSolid(lx, y, lz - 1));
    }

    /**
     * Soft symmetric overhang Ambient Occlusion factor for a water surface corner at (vx, y, vz).
     * Checks the 4 voxel cells sharing this corner directly above the water plane (y + 1).
     */
    public float computeWaterCornerAO(int vx, int y, int vz) {
        int occluders = 0;
        for (int dx = -1; dx <= 0; dx++) {
            for (int dz = -1; dz <= 0; dz++) {
                if (isAOSolid(vx + dx, y + 1, vz + dz)) {
                    occluders++;
                }
            }
        }
        return switch (occluders) {
            case 0 -> 1.00f;
            case 1 -> 0.86f;
            case 2 -> 0.74f;
            default -> 0.64f;
        };
    }
}
