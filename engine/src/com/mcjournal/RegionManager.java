package com.mcjournal;

import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages open RegionFile handles across chunk space.
 * Provides thread-safe chunk loading, saving, and cache management with bounds validation.
 */
public class RegionManager implements AutoCloseable {
    private final File regionDir;
    private final WorldBounds bounds;
    private final Map<RegionPos, RegionFile> openRegions = new ConcurrentHashMap<>();

    public RegionManager(File worldDirectory) {
        this(worldDirectory, WorldBounds.UNBOUNDED);
    }

    public RegionManager(File worldDirectory, WorldBounds bounds) {
        this.regionDir = new File(worldDirectory, "regions");
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.regionDir.mkdirs();
    }

    public WorldBounds getWorldBounds() {
        return bounds;
    }

    public File getRegionDir() {
        return regionDir;
    }

    private synchronized RegionFile getRegionFile(RegionPos pos) {
        return openRegions.computeIfAbsent(pos, p -> {
            try {
                File file = new File(regionDir, p.getFileName());
                return new RegionFile(file);
            } catch (IOException e) {
                System.err.println("[RegionManager] Failed to open region file " + p.getFileName() + ": " + e.getMessage());
                return null;
            }
        });
    }

    public Chunk loadChunk(int cx, int cz) {
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(cx, cz)) {
            return null;
        }
        RegionPos rpos = RegionPos.fromChunkCoords(cx, cz);
        RegionFile region = getRegionFile(rpos);
        if (region == null) return null;

        try {
            byte[] data = region.readChunkData(rpos.getLocalChunkX(cx), rpos.getLocalChunkZ(cz));
            if (data == null) return null;
            return ChunkSerializer.deserialize(data);
        } catch (IOException e) {
            System.err.println("[RegionManager] Failed to read chunk (" + cx + ", " + cz + "): " + e.getMessage());
            return null;
        }
    }

    public boolean hasSavedChunk(int cx, int cz) {
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(cx, cz)) {
            return false;
        }
        RegionPos rpos = RegionPos.fromChunkCoords(cx, cz);
        RegionFile region = getRegionFile(rpos);
        if (region == null) return false;
        return region.hasChunk(rpos.getLocalChunkX(cx), rpos.getLocalChunkZ(cz));
    }

    public void saveChunk(Chunk chunk) {
        trySaveChunk(chunk);
    }

    public boolean trySaveChunk(Chunk chunk) {
        if (chunk == null) return false;
        Chunk.VoxelSnapshot snapshot = chunk.createSnapshot();
        boolean saved = trySaveSnapshot(snapshot);
        chunk.completeSave(snapshot.version(), saved);
        return saved;
    }

    public boolean trySaveSnapshot(Chunk.VoxelSnapshot snapshot) {
        return saveSnapshotWithPayloadBytes(snapshot) >= 0L;
    }

    /**
     * Package-private helper that persists a snapshot and returns its logical serialized payload
     * size in bytes, or {@code -1} if validation/serialization/disk write failed.
     */
    long saveSnapshotWithPayloadBytes(Chunk.VoxelSnapshot snapshot) {
        if (snapshot == null) return -1L;
        if (bounds != null && bounds.isBounded() && !bounds.isValidChunk(snapshot.cx(), snapshot.cz())) {
            System.err.println("[RegionManager] Rejected save of out-of-world chunk: (" + snapshot.cx() + ", " + snapshot.cz() + ")");
            return -1L;
        }
        RegionPos rpos = RegionPos.fromChunkCoords(snapshot.cx(), snapshot.cz());
        RegionFile region = getRegionFile(rpos);
        if (region == null) return -1L;

        try {
            byte[] data = ChunkSerializer.serialize(snapshot);
            region.writeChunkData(rpos.getLocalChunkX(snapshot.cx()), rpos.getLocalChunkZ(snapshot.cz()), data);
            return data.length;
        } catch (IOException e) {
            System.err.println("[RegionManager] Failed to save chunk (" + snapshot.cx() + ", " + snapshot.cz() + "): " + e.getMessage());
            return -1L;
        }
    }

    @Override
    public synchronized void close() {
        for (RegionFile region : openRegions.values()) {
            try {
                if (region != null) region.close();
            } catch (IOException ignored) {}
        }
        openRegions.clear();
    }
}
