package com.mcjournal;

import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;

/**
 * Handles chunk voxel mesh generation and neighbor mesh rebuilds.
 * Enforces world bounds so invalid out-of-world chunk meshes are never requested or built.
 */
public class ChunkMesher {
    private final ConcurrentMap<ChunkPos, Chunk> chunks;
    private final ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes;
    private final ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses;
    private final ChunkUploadQueue uploadQueue;

    public ChunkMesher(ConcurrentMap<ChunkPos, Chunk> chunks,
                       ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes,
                       ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses,
                       ChunkUploadQueue uploadQueue) {
        this.chunks = chunks;
        this.meshes = meshes;
        this.chunkStatuses = chunkStatuses;
        this.uploadQueue = uploadQueue;
    }

    public void meshChunk(ChunkPos pos, ChunkManager world) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
        final Chunk[] targetChunk = {null};
        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING
                    || status == ChunkStatus.MESHING) {
                return status;
            }
            targetChunk[0] = chunk;
            return ChunkStatus.MESHING;
        });

        if (targetChunk[0] != null) {
            buildAndPublishMesh(pos, targetChunk[0], world, null);
        }
    }

    public void rebuildSingleMesh(ChunkPos pos, ChunkManager world) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return;
        }
        Chunk chunk = chunks.get(pos);
        if (chunk == null) return;

        long capturedRev = chunk.getMeshRevision();
        long t0 = System.nanoTime();
        ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(chunk, world);
        com.mcjournal.client.EngineMetrics.getInstance().recordMeshGenTime((System.nanoTime() - t0) / 1_000_000.0);

        chunkStatuses.compute(pos, (p, status) -> {
            if (chunks.get(p) != chunk || status == null || status.isUnloading()) {
                return status;
            }
            if (chunk.getMeshRevision() != capturedRev) {
                return status;
            }
            meshes.put(p, mesh);
            uploadQueue.queueUpload(p, mesh.getTotalBytes());
            return (status == ChunkStatus.GENERATED) ? ChunkStatus.MESHED : status;
        });
    }

    public void rebuildNeighborIfLoaded(ChunkPos neighborPos, ChunkManager world, ExecutorService workers) {
        scheduleMeshRebuild(neighborPos, world, workers);
    }

    /**
     * Atomically schedules a revision-aware mesh rebuild for a loaded chunk.
     * Prevents overlapping MESHING tasks and ensures in-flight edits/neighbor changes
     * trigger a clean rebuild without publishing stale geometry.
     */
    public boolean scheduleMeshRebuild(ChunkPos pos, ChunkManager world, ExecutorService workers) {
        if (pos == null || (world != null && !world.getWorldBounds().isValidChunk(pos))) {
            return false;
        }
        if (workers == null || workers.isShutdown()) {
            return false;
        }

        final Chunk[] targetChunk = {null};
        final boolean[] shouldSubmit = {false};

        chunkStatuses.compute(pos, (p, status) -> {
            Chunk chunk = chunks.get(p);
            if (chunk == null || status == null || status.isUnloading()
                    || status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                return status;
            }
            chunk.bumpMeshRevision();
            if (status == ChunkStatus.MESHING) {
                chunk.requestRemesh();
                return status;
            }
            targetChunk[0] = chunk;
            shouldSubmit[0] = true;
            return ChunkStatus.MESHING;
        });

        if (!shouldSubmit[0]) {
            return false;
        }

        try {
            workers.submit(() -> buildAndPublishMesh(pos, targetChunk[0], world, workers));
            return true;
        } catch (Exception e) {
            restoreStatusOnAbort(pos, targetChunk[0]);
            return false;
        }
    }

    private void buildAndPublishMesh(ChunkPos pos, Chunk chunk, ChunkManager world, ExecutorService workers) {
        while (true) {
            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                restoreStatusOnAbort(pos, chunk);
                return;
            }
            if (chunks.get(pos) != chunk) {
                return;
            }

            chunk.consumeRemeshRequest();
            long capturedRev = chunk.getMeshRevision();

            long t0 = System.nanoTime();
            ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(chunk, world);
            com.mcjournal.client.EngineMetrics.getInstance().recordMeshGenTime((System.nanoTime() - t0) / 1_000_000.0);

            if (Thread.currentThread().isInterrupted() || (workers != null && workers.isShutdown())) {
                restoreStatusOnAbort(pos, chunk);
                return;
            }

            final boolean[] retry = {false};
            chunkStatuses.compute(pos, (p, status) -> {
                if (chunks.get(p) != chunk || status != ChunkStatus.MESHING) {
                    return status;
                }
                if (chunk.getMeshRevision() != capturedRev || chunk.isRemeshRequested()) {
                    retry[0] = true;
                    return ChunkStatus.MESHING;
                }
                meshes.put(p, mesh);
                uploadQueue.queueUpload(p, mesh.getTotalBytes());
                return ChunkStatus.MESHED;
            });

            if (!retry[0]) {
                return;
            }
        }
    }

    private void restoreStatusOnAbort(ChunkPos pos, Chunk chunk) {
        chunkStatuses.compute(pos, (p, status) -> {
            if (chunks.get(p) != chunk || status != ChunkStatus.MESHING) {
                return status;
            }
            return meshes.containsKey(p) ? ChunkStatus.MESHED : ChunkStatus.GENERATED;
        });
    }
}
