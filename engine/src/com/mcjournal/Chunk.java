package com.mcjournal;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;


public class Chunk {
    public static final int SIZE = 16;
    public static final int HEIGHT = 256; // Minecraft 1.17 Standard Full World Height (0 to 256)
    public static final int TOTAL_VOXELS = SIZE * SIZE * HEIGHT; // 65,536 voxels per chunk

    /**
     * Immutable point-in-time voxel snapshot captured atomically under the chunk's stateLock.
     * Public constructor and stateIds() defensively copy to guarantee immutability; internal
     * read-only consumers in com.mcjournal (ChunkNeighborhood, ChunkSerializer) may use the
     * package-private ownedStateIds() view without extra copying.
     */
    public static final class VoxelSnapshot {
        private final int cx;
        private final int cz;
        private final long version;
        private final short[] stateIds;

        public VoxelSnapshot(int cx, int cz, long version, short[] stateIds) {
            this(cx, cz, version, stateIds, true);
        }

        private VoxelSnapshot(int cx, int cz, long version, short[] stateIds, boolean defensiveCopy) {
            if (stateIds == null || stateIds.length != TOTAL_VOXELS) {
                throw new IllegalArgumentException("Snapshot stateIds must have length " + TOTAL_VOXELS);
            }
            this.cx = cx;
            this.cz = cz;
            this.version = version;
            this.stateIds = defensiveCopy ? Arrays.copyOf(stateIds, stateIds.length) : stateIds;
        }

        public int cx() {
            return cx;
        }

        public int cz() {
            return cz;
        }

        public long version() {
            return version;
        }

        public int getStateIdAtIndex(int index) {
            if (index < 0 || index >= TOTAL_VOXELS) {
                return 0;
            }
            return stateIds[index] & 0xFFFF;
        }

        public int getStateId(int x, int y, int z) {
            if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= HEIGHT) {
                return 0;
            }
            return stateIds[getIndex(x, y, z)] & 0xFFFF;
        }

        /**
         * Returns a defensive copy of this snapshot's voxel array.
         */
        public short[] stateIds() {
            return Arrays.copyOf(stateIds, stateIds.length);
        }

        /**
         * Package-private read-only view for internal meshing and serialization loops.
         * Callers must not mutate the returned array.
         */
        short[] ownedStateIds() {
            return stateIds;
        }
    }

    private final int cx;
    private final int cz;
    private final Object stateLock = new Object();
    private final short[] stateIds;
    private long dataVersion = 0;
    private long persistedVersion = 0;
    private final Set<Long> inFlightSaveVersions = new HashSet<>();
    private final AtomicLong meshRevision = new AtomicLong(0);
    private final AtomicBoolean remeshRequested = new AtomicBoolean(false);

    public Chunk(int cx, int cz) {
        this.cx = cx;
        this.cz = cz;
        this.stateIds = new short[TOTAL_VOXELS];
    }

    public Chunk(int cx, int cz, short[] stateIds) {
        this.cx = cx;
        this.cz = cz;
        this.stateIds = new short[TOTAL_VOXELS];
        if (stateIds != null) {
            System.arraycopy(stateIds, 0, this.stateIds, 0, Math.min(stateIds.length, TOTAL_VOXELS));
        }
    }

    @Deprecated
    public Chunk(int cx, int cz, byte[] legacyBlocks) {
        this.cx = cx;
        this.cz = cz;
        this.stateIds = new short[TOTAL_VOXELS];
        if (legacyBlocks != null) {
            int len = Math.min(legacyBlocks.length, TOTAL_VOXELS);
            for (int i = 0; i < len; i++) {
                this.stateIds[i] = (short) BlockStateRegistry.getDefaultState(legacyBlocks[i]).getStateId();
            }
        }
    }

    public int getCx() {
        return cx;
    }

    public int getCz() {
        return cz;
    }

    public ChunkPos getPos() {
        return new ChunkPos(cx, cz);
    }

    /**
     * Captures a consistent snapshot of the voxel array paired with its exact dataVersion.
     * Mutating the returned array cannot affect this chunk's internal state or the snapshot.
     */
    public VoxelSnapshot createSnapshot() {
        synchronized (stateLock) {
            return new VoxelSnapshot(cx, cz, dataVersion, Arrays.copyOf(stateIds, stateIds.length), false);
        }
    }

    /**
     * Returns a defensive copy of the voxel state array.
     * External mutations to the returned array do not affect this chunk.
     */
    public short[] getStateIds() {
        synchronized (stateLock) {
            return Arrays.copyOf(stateIds, stateIds.length);
        }
    }

    /**
     * Returns a defensive copy of the voxel state array.
     * External mutations to the returned array do not affect this chunk.
     */
    public short[] getBlockStates() {
        synchronized (stateLock) {
            return Arrays.copyOf(stateIds, stateIds.length);
        }
    }

    public static int getIndex(int x, int y, int z) {
        return (y * SIZE + z) * SIZE + x;
    }

    public int getStateId(int x, int y, int z) {
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= HEIGHT) {
            return 0; // Air state ID
        }
        synchronized (stateLock) {
            return stateIds[getIndex(x, y, z)] & 0xFFFF;
        }
    }

    public void setStateId(int x, int y, int z, int stateId) {
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= HEIGHT) {
            return;
        }
        setStateIdAtIndex(getIndex(x, y, z), stateId);
    }

    public int getStateIdAtIndex(int index) {
        if (index < 0 || index >= TOTAL_VOXELS) {
            return 0;
        }
        synchronized (stateLock) {
            return stateIds[index] & 0xFFFF;
        }
    }

    public void setStateIdAtIndex(int index, int stateId) {
        if (index < 0 || index >= TOTAL_VOXELS) {
            return;
        }
        synchronized (stateLock) {
            stateIds[index] = (short) stateId;
            dataVersion++;
            meshRevision.incrementAndGet();
        }
    }

    public BlockState getBlockState(int x, int y, int z) {
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= HEIGHT) {
            return Blocks.AIR.getDefaultState();
        }
        return BlockStateRegistry.getStateById(getStateId(x, y, z));
    }

    public void setBlockState(int x, int y, int z, BlockState state) {
        if (state == null) return;
        setStateId(x, y, z, state.getStateId());
    }

    public long getDataVersion() {
        synchronized (stateLock) {
            return dataVersion;
        }
    }

    public long getPersistedVersion() {
        synchronized (stateLock) {
            return persistedVersion;
        }
    }

    /**
     * Returns true if this chunk has mutations that have not yet been durably persisted to disk.
     */
    public boolean isDirty() {
        synchronized (stateLock) {
            return dataVersion > persistedVersion;
        }
    }

    /**
     * Returns true if this chunk has dirty mutations not already captured by an in-flight save.
     */
    public boolean hasUnsnapshottedChanges() {
        synchronized (stateLock) {
            return dataVersion > persistedVersion && !inFlightSaveVersions.contains(dataVersion);
        }
    }

    /**
     * Marks a snapshot version as in-flight for persistence.
     * Returns false if that version is already persisted or already in-flight.
     */
    public boolean beginSave(long version) {
        synchronized (stateLock) {
            if (version <= persistedVersion || inFlightSaveVersions.contains(version)) {
                return false;
            }
            inFlightSaveVersions.add(version);
            return true;
        }
    }

    /**
     * Records completion of a persistence attempt for the given version.
     * Only successful saves advance persistedVersion; failed saves leave persistedVersion unchanged.
     */
    public void completeSave(long version, boolean succeeded) {
        synchronized (stateLock) {
            inFlightSaveVersions.remove(version);
            if (succeeded && version > persistedVersion) {
                persistedVersion = version;
            }
        }
    }

    /**
     * Legacy dirty flag mutator retained for tests and non-versioned callers.
     * Persistence subsystems must use beginSave/completeSave instead.
     */
    public void setDirty(boolean dirty) {
        synchronized (stateLock) {
            if (dirty) {
                dataVersion++;
            } else {
                persistedVersion = dataVersion;
            }
        }
    }

    public long getMeshRevision() {
        return meshRevision.get();
    }

    public long bumpMeshRevision() {
        return meshRevision.incrementAndGet();
    }

    public void requestRemesh() {
        remeshRequested.set(true);
    }

    public boolean consumeRemeshRequest() {
        return remeshRequested.getAndSet(false);
    }

    public boolean isRemeshRequested() {
        return remeshRequested.get();
    }
}
