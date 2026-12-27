package com.mcjournal;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/**
 * High-level coordinator/facade for chunk management in the voxel world.
 * Delegates specialized tasks to:
 * - ChunkStreamer (spiral ordering, player tracking, distance calculations)
 * - ChunkPersistence (disk I/O and dirty saving)
 * - ChunkGenerator (terrain generation and voxel delta overlay)
 * - ChunkMesher (voxel polygonization and neighbor boundary rebuilds)
 * - ChunkUploadQueue (GPU upload and unload queues)
 *
 * Integrated with WorldBounds to enforce finite-world dimensions (2500x2500x256).
 */
public class ChunkManager {
    public static final int DEFAULT_RENDER_DISTANCE = 12; // 12 chunks = 192 blocks radius
    public static final int UNLOAD_PADDING = 3;            // Unload at renderDistance + 3 (15 chunks)

    private final WorldBounds bounds;
    private final ChunkStreamer streamer;
    private final ChunkPersistence persistence;
    private final ChunkGenerator generator;
    private final ChunkUploadQueue uploadQueue;
    private final ChunkMesher mesher;

    // Shared chunk data structures
    private final ConcurrentMap<ChunkPos, Chunk> chunks = new ConcurrentHashMap<>();
    private final ConcurrentMap<ChunkPos, ChunkMeshBuilder.MeshData> meshes = new ConcurrentHashMap<>();
    private final ConcurrentMap<WorldBlockPos, BlockState> modifiedBlockStates = new ConcurrentHashMap<>();
    private final ConcurrentMap<ChunkPos, ChunkStatus> chunkStatuses = new ConcurrentHashMap<>();
    private final DirtyChunkSet dirtyChunks;

    private final ExecutorService chunkWorkers;

    public ChunkManager(long seed) {
        this(DEFAULT_RENDER_DISTANCE, seed, null, WorldBounds.DEFAULT);
    }

    public ChunkManager(int renderDistance, long seed) {
        this(renderDistance, seed, null, WorldBounds.DEFAULT);
    }

    public ChunkManager(int renderDistance, long seed, File worldDir) {
        this(renderDistance, seed, worldDir, WorldBounds.DEFAULT);
    }

    public ChunkManager(int renderDistance, long seed, File worldDir, WorldBounds bounds) {
        this(renderDistance, seed, worldDir, bounds, null);
    }

    public ChunkManager(int renderDistance, long seed, File worldDir, WorldBounds bounds, ChunkGenerator customGenerator) {
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.streamer = new ChunkStreamer(renderDistance, this.bounds);
        this.persistence = new ChunkPersistence(worldDir, this.bounds);
        this.persistence.setMetrics(com.mcjournal.client.EngineMetrics.getInstance());
        this.generator = (customGenerator != null) ? customGenerator : new ChunkGenerator(seed, this.persistence, this.bounds);
        this.uploadQueue = new ChunkUploadQueue();
        this.mesher = new ChunkMesher(this.chunks, this.meshes, this.chunkStatuses, this.uploadQueue);
        this.mesher.setMetrics(com.mcjournal.client.EngineMetrics.getInstance());
        this.dirtyChunks = new DirtyChunkSet(this.bounds);

        int numWorkers = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 2, 8);
        this.chunkWorkers = Executors.newFixedThreadPool(numWorkers, r -> {
            Thread t = new Thread(r, "ChunkWorker");
            t.setDaemon(true);
            return t;
        });
    }

    public WorldBounds getWorldBounds() {
        return bounds;
    }

    public void setRenderDistance(int newDistance) {
        streamer.setRenderDistance(newDistance);
    }

    public int getRenderDistance() {
        return streamer.getRenderDistance();
    }

    public TerrainGenerator getGenerator() {
        return generator.getTerrainGenerator();
    }

    public ChunkStreamer getStreamer() {
        return streamer;
    }

    public ChunkPersistence getPersistence() {
        return persistence;
    }

    public ChunkGenerator getChunkGenerator() {
        return generator;
    }

    public ChunkMesher getMesher() {
        return mesher;
    }

    public ChunkUploadQueue getUploadQueue() {
        return uploadQueue;
    }

    /**
     * Synchronously generates and meshes the initial spawn area (e.g. 5x5 chunks around spawn)
     * so the player spawns with solid ground and immediate surroundings rendered.
     * Enforces world bounds so chunks outside the world are never queued.
     */
    public void waitForInitialChunks(int spawnCx, int spawnCz, int radius) {
        List<CompletableFuture<Void>> genFutures = new ArrayList<>();
        List<ChunkPos> initialPositions = new ArrayList<>();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = spawnCx + dx;
                int cz = spawnCz + dz;
                if (!bounds.isValidChunk(cx, cz)) {
                    continue;
                }

                ChunkPos pos = new ChunkPos(cx, cz);
                if (chunks.containsKey(pos)) {
                    continue; // Prevent duplicate generation requests
                }
                if (chunkStatuses.putIfAbsent(pos, ChunkStatus.QUEUED) != null) {
                    continue;
                }

                initialPositions.add(pos);

                genFutures.add(CompletableFuture.runAsync(() -> {
                    chunkStatuses.put(pos, ChunkStatus.GENERATING);
                    long t0 = System.nanoTime();
                    Chunk chunk = generator.generateChunk(pos);
                    com.mcjournal.client.EngineMetrics.getInstance().recordChunkGenTime((System.nanoTime() - t0) / 1_000_000.0);
                    chunks.put(pos, chunk);
                    chunkStatuses.put(pos, ChunkStatus.GENERATED);
                }, chunkWorkers));
            }
        }

        CompletableFuture.allOf(genFutures.toArray(new CompletableFuture[0])).join();

        // Mesh initial chunks in parallel
        List<CompletableFuture<Void>> meshFutures = new ArrayList<>();
        for (ChunkPos pos : initialPositions) {
            meshFutures.add(CompletableFuture.runAsync(() -> {
                mesher.meshChunk(pos, this);
            }, chunkWorkers));
        }

        CompletableFuture.allOf(meshFutures.toArray(new CompletableFuture[0])).join();
        streamer.setLastPlayerChunkPos(new ChunkPos(spawnCx, spawnCz));
    }

    public void submitWorkerTask(Runnable r) {
        if (chunkWorkers.isShutdown()) return;
        try {
            chunkWorkers.submit(r);
        } catch (RejectedExecutionException ignored) {
            // Pool is shutting down
        }
    }

    public ExecutorService getWorkerExecutor() {
        return chunkWorkers;
    }

    public ExecutorService getWorkerExecutorForTest() {
        return getWorkerExecutor();
    }

    public void updatePlayerPosition(int playerCx, int playerCz) {
        updatePlayerPosition(playerCx, playerCz, 0.0f, 0.0f);
    }

    /**
     * Called every tick to update world streaming around the player.
     * Loads newly visible chunks in spiral order and unloads distant chunks.
     * Enforces bounds so out-of-world coordinates are never queued.
     */
    public void updatePlayerPosition(int playerCx, int playerCz, float lookDirX, float lookDirZ) {
        if (chunkWorkers.isShutdown()) return;
        ChunkPos currentPos = new ChunkPos(playerCx, playerCz);
        int unloadDistance = streamer.getUnloadDistance();

        // 1. Queue generation for chunks in render distance (prioritized by look direction and distance)
        PriorityQueue<ChunkPos> loadQueue = streamer.createPriorityQueue(currentPos, lookDirX, lookDirZ);
        for (ChunkStreamer.ChunkOffset offset : streamer.getSpiralOffsets()) {
            int cx = playerCx + offset.dx();
            int cz = playerCz + offset.dz();
            if (!bounds.isValidChunk(cx, cz)) {
                continue; // Reject out-of-world chunks upfront
            }

            ChunkPos pos = new ChunkPos(cx, cz);
            ChunkStatus status = chunkStatuses.get(pos);
            if (status != null && status.isUnloading()) continue;
            if (!chunks.containsKey(pos) && chunkStatuses.putIfAbsent(pos, ChunkStatus.QUEUED) == null) {
                loadQueue.add(pos);
            }
        }

        while (!loadQueue.isEmpty()) {
            ChunkPos pos = loadQueue.poll();
            submitWorkerTask(() -> {
                try {
                    if (Thread.currentThread().isInterrupted() || chunkWorkers.isShutdown()) {
                        cancelQueuedOrGeneratingChunk(pos);
                        return;
                    }
                    // Pre-generation cancellation check
                    ChunkPos prePos = streamer.getLastPlayerChunkPos();
                    if (prePos != null && pos.distanceChebyshev(prePos) > unloadDistance) {
                        cancelQueuedOrGeneratingChunk(pos);
                        return;
                    }
                    if (!chunkStatuses.replace(pos, ChunkStatus.QUEUED, ChunkStatus.GENERATING)) {
                        return;
                    }

                    long t0 = System.nanoTime();
                    Chunk chunk = generator.generateChunk(pos);
                    com.mcjournal.client.EngineMetrics.getInstance().recordChunkGenTime((System.nanoTime() - t0) / 1_000_000.0);

                    // Re-read latest player position after terrain generation
                    ChunkPos latestPos = streamer.getLastPlayerChunkPos();
                    if (Thread.currentThread().isInterrupted() || chunkWorkers.isShutdown()
                            || (latestPos != null && pos.distanceChebyshev(latestPos) > unloadDistance)) {
                        cancelQueuedOrGeneratingChunk(pos);
                        return;
                    }

                    if (!publishGeneratedChunk(pos, chunk)) {
                        return;
                    }

                    // Coalesce meshing for pos and its loaded cardinal neighbors until bursty
                    // neighbor terrain generation completes (or anti-starvation deadline elapses).
                    mesher.notifyChunkPublished(pos, this, chunkWorkers);
                } catch (Exception e) {
                    cancelQueuedOrGeneratingChunk(pos);
                    e.printStackTrace();
                }
            });
        }

        // 2. Unload chunks beyond unload distance (triggered on player chunk step or excess chunk count)
        ChunkPos lastPos = streamer.getLastPlayerChunkPos();
        if (lastPos == null || !lastPos.equals(currentPos) || chunks.size() > streamer.getSpiralOffsets().size()) {
            streamer.setLastPlayerChunkPos(currentPos);
            for (ChunkPos pos : streamer.computeChunksToUnload(currentPos, chunks.keySet())) {
                chunkStatuses.compute(pos, (p, status) -> {
                    if (status == null || status.isUnloading() || !chunks.containsKey(p)) {
                        return status;
                    }
                    uploadQueue.queueUnload(p);
                    return ChunkStatus.UNLOAD_QUEUED;
                });
                mesher.cancelPendingStreaming(pos);
            }
        }

        // Drain any deferred streaming meshes whose neighbors finished or anti-starvation deadline elapsed.
        mesher.drainReadyStreamingMeshes(this, chunkWorkers);
    }

    /**
     * Atomically publishes a generated chunk into both the chunk map and status map
     * only if the position is still in GENERATING state.
     */
    public boolean publishGeneratedChunk(ChunkPos pos, Chunk chunk) {
        if (pos == null || chunk == null) return false;
        final boolean[] published = {false};
        chunkStatuses.compute(pos, (p, status) -> {
            if (status == ChunkStatus.GENERATING) {
                chunks.put(p, chunk);
                published[0] = true;
                return ChunkStatus.GENERATED;
            }
            return status;
        });
        return published[0];
    }

    /**
     * Atomically cancels a queued or generating chunk, ensuring no orphaned entry
     * remains in chunks without a lifecycle status.
     */
    public void cancelQueuedOrGeneratingChunk(ChunkPos pos) {
        if (pos == null) return;
        chunkStatuses.compute(pos, (p, status) -> {
            if (status == ChunkStatus.QUEUED || status == ChunkStatus.GENERATING) {
                chunks.remove(p);
                meshes.remove(p);
                return null;
            }
            return status;
        });
        mesher.drainReadyStreamingMeshes(this, chunkWorkers);
    }

    public ChunkPos pollPendingMeshUpload() {
        return uploadQueue.pollUpload();
    }

    public ChunkPos pollPendingMeshUnload() {
        return uploadQueue.pollUnload();
    }

    public boolean hasPendingUploads() {
        return uploadQueue.hasPendingUploads();
    }

    public boolean hasPendingUnloads() {
        return uploadQueue.hasPendingUnloads();
    }

    public int getPendingUploadCount() {
        return uploadQueue.getPendingUploadCount();
    }

    public int getPendingUnloadCount() {
        return uploadQueue.getPendingUnloadCount();
    }

    public Map<ChunkStatus, Integer> getChunkStatusCounts() {
        Map<ChunkStatus, Integer> counts = new EnumMap<>(ChunkStatus.class);
        for (ChunkStatus status : ChunkStatus.values()) {
            counts.put(status, 0);
        }
        for (ChunkStatus status : chunkStatuses.values()) {
            counts.put(status, counts.get(status) + 1);
        }
        return counts;
    }

    public int getLoadedChunkCount() {
        return chunks.size();
    }

    public boolean isChunkLoaded(int cx, int cz) {
        return isChunkLoaded(new ChunkPos(cx, cz));
    }

    public boolean isChunkLoaded(ChunkPos pos) {
        if (pos == null || !bounds.isValidChunk(pos)) {
            return false;
        }
        ChunkStatus status = chunkStatuses.get(pos);
        return status != null && !status.isUnloading() && status != ChunkStatus.UNLOADED && chunks.containsKey(pos);
    }

    public ChunkStatus getChunkStatus(int cx, int cz) {
        return getChunkStatus(new ChunkPos(cx, cz));
    }

    public ChunkStatus getChunkStatus(ChunkPos pos) {
        if (pos == null || !bounds.isValidChunk(pos)) {
            return ChunkStatus.UNLOADED;
        }
        return chunkStatuses.getOrDefault(pos, ChunkStatus.UNLOADED);
    }

    public WorldBounds.CoordinateStatus getCoordinateStatus(int wx, int wy, int wz) {
        return bounds.getCoordinateStatus(this, wx, wy, wz);
    }

    public WorldBounds.CoordinateStatus getChunkCoordinateStatus(int cx, int cz) {
        return bounds.getChunkCoordinateStatus(this, cx, cz);
    }

    public void markGpuLoaded(ChunkPos pos) {
        if (pos == null) return;
        chunkStatuses.computeIfPresent(pos, (p, status) -> status.isUnloading() ? status : ChunkStatus.GPU_LOADED);
    }

    public void confirmGpuUnloaded(ChunkPos pos) {
        if (pos == null) return;
        mesher.cancelPendingStreaming(pos);
        final Chunk[] removedChunk = {null};
        chunkStatuses.compute(pos, (p, status) -> {
            removedChunk[0] = chunks.remove(p);
            meshes.remove(p);
            return null; // -> UNLOADED (absent = unloaded)
        });
        if (removedChunk[0] != null && removedChunk[0].isDirty()) {
            // Serialize unload saves through ChunkPersistence's single-threaded saveExecutor
            // so a previously queued older snapshot can never overwrite this newer unload save.
            Chunk chunkToSave = removedChunk[0];
            persistence.saveToDiskAsync(chunkToSave).whenComplete((v, ex) -> {
                if (ex != null) {
                    System.err.println("[ChunkManager] ERROR: Failed to persist unloaded chunk ("
                            + chunkToSave.getCx() + ", " + chunkToSave.getCz() + "): " + ex.getMessage());
                }
            });
        }
    }

    public Chunk getChunk(int cx, int cz) {
        return getChunk(new ChunkPos(cx, cz));
    }

    public Chunk getChunk(ChunkPos pos) {
        if (pos == null || !bounds.isValidChunk(pos)) {
            return null;
        }
        return chunks.get(pos);
    }

    public void setChunk(ChunkPos pos, Chunk chunk) {
        if (pos == null || !bounds.isValidChunk(pos)) {
            return; // Reject chunks outside world bounds
        }
        mesher.cancelPendingStreaming(pos);
        if (chunk != null) {
            chunks.put(pos, chunk);
            chunkStatuses.put(pos, ChunkStatus.GENERATED);
        } else {
            chunks.remove(pos);
            chunkStatuses.remove(pos);
        }
    }

    /**
     * Returns an immutable snapshot of currently loaded chunks.
     * Mutating the returned collection is rejected and cannot affect ChunkManager ownership.
     */
    public Collection<Chunk> getAllChunks() {
        return List.copyOf(chunks.values());
    }

    /**
     * Returns an immutable snapshot of currently loaded chunk coordinates.
     */
    public Set<ChunkPos> getLoadedChunkPositions() {
        return Set.copyOf(chunks.keySet());
    }

    public ChunkMeshBuilder.MeshData getChunkMesh(int cx, int cz) {
        return getChunkMesh(new ChunkPos(cx, cz));
    }

    public ChunkMeshBuilder.MeshData getChunkMesh(ChunkPos pos) {
        if (pos == null || !bounds.isValidChunk(pos)) {
            return null;
        }
        return meshes.get(pos);
    }

    public int getMeshCount() {
        return meshes.size();
    }

    public boolean hasMeshes() {
        return !meshes.isEmpty();
    }

    /**
     * Returns an immutable snapshot of published chunk meshes.
     * Callers cannot mutate or clear ChunkManager's internal mesh map.
     */
    public Map<ChunkPos, ChunkMeshBuilder.MeshData> getAllMeshes() {
        return Map.copyOf(meshes);
    }

    /**
     * Returns an immutable snapshot of tracked block modifications.
     * Callers must use {@link #setBlockStateAt} / {@link #applyModifiedWorldBlockStates}
     * so dirty tracking, delta registration, and persistence stay consistent.
     */
    public Map<WorldBlockPos, BlockState> getModifiedBlockStates() {
        return Map.copyOf(modifiedBlockStates);
    }

    public Map<String, BlockState> getModifiedBlockStatesAsStringMap() {
        Map<String, BlockState> result = new HashMap<>();
        for (Map.Entry<WorldBlockPos, BlockState> entry : modifiedBlockStates.entrySet()) {
            result.put(entry.getKey().toStringKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(result);
    }

    public void applyModifiedBlocks(Map<String, Byte> deltas) {
        if (deltas == null || deltas.isEmpty()) return;
        Map<String, BlockState> stateDeltas = new HashMap<>();
        for (Map.Entry<String, Byte> entry : deltas.entrySet()) {
            stateDeltas.put(entry.getKey(), BlockStateRegistry.getDefaultState(entry.getValue()));
        }
        applyModifiedBlockStates(stateDeltas);
    }

    public void applyModifiedBlockStates(Map<String, BlockState> deltas) {
        if (deltas == null || deltas.isEmpty()) return;
        Map<WorldBlockPos, BlockState> blockPosDeltas = new HashMap<>();
        for (Map.Entry<String, BlockState> entry : deltas.entrySet()) {
            try {
                blockPosDeltas.put(WorldBlockPos.fromStringKey(entry.getKey()), entry.getValue());
            } catch (Exception e) {
                // Ignore malformed key
            }
        }
        applyModifiedWorldBlockStates(blockPosDeltas);
    }

    public void applyModifiedWorldBlockStates(Map<WorldBlockPos, BlockState> deltas) {
        if (deltas == null || deltas.isEmpty()) return;
        Set<ChunkPos> dirtyMeshChunks = new HashSet<>();

        for (Map.Entry<WorldBlockPos, BlockState> entry : deltas.entrySet()) {
            WorldBlockPos pos = entry.getKey();
            if (pos == null) continue;
            int wx = pos.x();
            int wy = pos.y();
            int wz = pos.z();
            if (!bounds.isValidBlock(wx, wy, wz)) {
                continue; // Reject out-of-world modifications
            }

            int cx = Math.floorDiv(wx, 16);
            int cz = Math.floorDiv(wz, 16);
            int lx = Math.floorMod(wx, 16);
            int lz = Math.floorMod(wz, 16);

            if (!bounds.isLocalBlockValid(cx, cz, lx, wy, lz)) {
                continue; // Reject invalid partial chunk coordinates
            }

            BlockState state = entry.getValue();
            int idx = Chunk.getIndex(lx, wy, lz);

            ChunkPos cpos = new ChunkPos(cx, cz);
            generator.registerDelta(cpos, idx, state);
            modifiedBlockStates.put(pos, state);

            Chunk chunk = chunks.get(cpos);
            if (chunk != null) {
                BlockState oldState = chunk.getBlockState(lx, wy, lz);
                chunk.setBlockState(lx, wy, lz, state);
                dirtyMeshChunks.add(cpos);
                if (lx == 0 && bounds.isValidChunk(cx - 1, cz)) dirtyMeshChunks.add(new ChunkPos(cx - 1, cz));
                if (lx == 15 && bounds.isValidChunk(cx + 1, cz)) dirtyMeshChunks.add(new ChunkPos(cx + 1, cz));
                if (lz == 0 && bounds.isValidChunk(cx, cz - 1)) dirtyMeshChunks.add(new ChunkPos(cx, cz - 1));
                if (lz == 15 && bounds.isValidChunk(cx, cz + 1)) dirtyMeshChunks.add(new ChunkPos(cx, cz + 1));
                if (SkyVisibilityCalculator.affectsSkyLight(oldState, state)) {
                    addLoadedSkyLightNeighbors(cx, cz, lx, lz, dirtyMeshChunks);
                }
            }
        }

        for (ChunkPos cpos : dirtyMeshChunks) {
            rebuildSingleMesh(cpos.x(), cpos.z());
        }
    }

    public int getStateIdAt(int wx, int wy, int wz) {
        if (!bounds.isValidBlock(wx, wy, wz)) return 0;

        int cx = Math.floorDiv(wx, 16);
        int cz = Math.floorDiv(wz, 16);
        int lx = Math.floorMod(wx, 16);
        int lz = Math.floorMod(wz, 16);

        if (!bounds.isLocalBlockValid(cx, cz, lx, wy, lz)) return 0;

        Chunk chunk = getChunk(cx, cz);
        if (chunk == null) return 0;

        return chunk.getStateId(lx, wy, lz);
    }

    public boolean setStateIdAt(int wx, int wy, int wz, int stateId) {
        BlockState state = BlockStateRegistry.getStateById(stateId);
        return setBlockStateAt(wx, wy, wz, state);
    }

    public BlockState getBlockStateAt(int wx, int wy, int wz) {
        if (!bounds.isValidBlock(wx, wy, wz)) return Blocks.AIR.getDefaultState();

        int cx = Math.floorDiv(wx, 16);
        int cz = Math.floorDiv(wz, 16);
        int lx = Math.floorMod(wx, 16);
        int lz = Math.floorMod(wz, 16);

        if (!bounds.isLocalBlockValid(cx, cz, lx, wy, lz)) return Blocks.AIR.getDefaultState();

        Chunk chunk = getChunk(cx, cz);
        if (chunk == null) return Blocks.AIR.getDefaultState();

        return chunk.getBlockState(lx, wy, lz);
    }

    public boolean setBlockStateAt(int wx, int wy, int wz, BlockState state) {
        if (state == null || !bounds.isValidBlock(wx, wy, wz)) return false;

        int cx = Math.floorDiv(wx, 16);
        int cz = Math.floorDiv(wz, 16);
        int lx = Math.floorMod(wx, 16);
        int lz = Math.floorMod(wz, 16);

        if (!bounds.isLocalBlockValid(cx, cz, lx, wy, lz)) return false;

        ChunkPos cpos = new ChunkPos(cx, cz);
        int idx = Chunk.getIndex(lx, wy, lz);

        generator.registerDelta(cpos, idx, state);
        modifiedBlockStates.put(new WorldBlockPos(wx, wy, wz), state);

        Chunk chunk = getChunk(cx, cz);
        if (chunk == null) {
            chunk = generator.generateChunk(cpos);
            chunks.put(cpos, chunk);
            chunkStatuses.put(cpos, ChunkStatus.GENERATED);
        }
        BlockState oldState = chunk.getBlockState(lx, wy, lz);
        chunk.setBlockState(lx, wy, lz, state);

        // Track dirty chunk and boundary neighbors for asynchronous deduplicated meshing
        dirtyChunks.markBlockModified(wx, wy, wz);
        if (SkyVisibilityCalculator.affectsSkyLight(oldState, state)) {
            markLoadedSkyLightNeighborsDirty(cx, cz, lx, lz);
        }

        return true;
    }

    /**
     * Marks already-loaded neighbor chunks (cardinal + diagonal) within SkyVisibilityCalculator.PAD
     * dirty when a voxel's sky-light opacity changes. Keeps DirtyChunkSet.markBlockModified semantics intact.
     */
    private void markLoadedSkyLightNeighborsDirty(int cx, int cz, int lx, int lz) {
        int pad = SkyVisibilityCalculator.PAD;
        boolean nearW = lx < pad;
        boolean nearE = lx >= Chunk.SIZE - pad;
        boolean nearS = lz < pad;
        boolean nearN = lz >= Chunk.SIZE - pad;

        if (nearW) markDirtyIfLoaded(cx - 1, cz);
        if (nearE) markDirtyIfLoaded(cx + 1, cz);
        if (nearS) markDirtyIfLoaded(cx, cz - 1);
        if (nearN) markDirtyIfLoaded(cx, cz + 1);
        if (nearW && nearS) markDirtyIfLoaded(cx - 1, cz - 1);
        if (nearW && nearN) markDirtyIfLoaded(cx - 1, cz + 1);
        if (nearE && nearS) markDirtyIfLoaded(cx + 1, cz - 1);
        if (nearE && nearN) markDirtyIfLoaded(cx + 1, cz + 1);
    }

    private void addLoadedSkyLightNeighbors(int cx, int cz, int lx, int lz, Set<ChunkPos> out) {
        int pad = SkyVisibilityCalculator.PAD;
        boolean nearW = lx < pad;
        boolean nearE = lx >= Chunk.SIZE - pad;
        boolean nearS = lz < pad;
        boolean nearN = lz >= Chunk.SIZE - pad;

        if (nearW) addIfLoaded(cx - 1, cz, out);
        if (nearE) addIfLoaded(cx + 1, cz, out);
        if (nearS) addIfLoaded(cx, cz - 1, out);
        if (nearN) addIfLoaded(cx, cz + 1, out);
        if (nearW && nearS) addIfLoaded(cx - 1, cz - 1, out);
        if (nearW && nearN) addIfLoaded(cx - 1, cz + 1, out);
        if (nearE && nearS) addIfLoaded(cx + 1, cz - 1, out);
        if (nearE && nearN) addIfLoaded(cx + 1, cz + 1, out);
    }

    private void markDirtyIfLoaded(int cx, int cz) {
        if (!bounds.isValidChunk(cx, cz)) return;
        ChunkPos pos = new ChunkPos(cx, cz);
        if (chunks.containsKey(pos)) {
            dirtyChunks.markDirty(pos);
        }
    }

    private void addIfLoaded(int cx, int cz, Set<ChunkPos> out) {
        if (!bounds.isValidChunk(cx, cz)) return;
        ChunkPos pos = new ChunkPos(cx, cz);
        if (chunks.containsKey(pos)) {
            out.add(pos);
        }
    }

    public DirtyChunkSet getDirtyChunks() {
        return dirtyChunks;
    }

    public boolean hasDirtyChunks() {
        return !dirtyChunks.isEmpty();
    }

    /**
     * Drains all dirty chunks accumulated from block mutations and fluid updates,
     * deduplicates them, and dispatches background mesh rebuilds across the worker pool.
     */
    public void processDirtyChunks() {
        Map<ChunkStatus, Integer> counts = getChunkStatusCounts();
        com.mcjournal.client.EngineMetrics.getInstance().updateChunkCounts(
            chunks.size(),
            com.mcjournal.client.EngineMetrics.getInstance().getChunksVisible(),
            counts.getOrDefault(ChunkStatus.GENERATING, 0),
            counts.getOrDefault(ChunkStatus.MESHING, 0),
            dirtyChunks.size()
        );

        Set<ChunkPos> dirty = dirtyChunks.drainDirtyChunks();
        if (!dirty.isEmpty()) {
            for (ChunkPos pos : dirty) {
                if (!bounds.isValidChunk(pos)) continue;
                mesher.scheduleMeshRebuild(pos, this, chunkWorkers);
            }
        }
        mesher.drainReadyStreamingMeshes(this, chunkWorkers);
    }

    /**
     * Synchronously flushes all dirty chunks by routing each through {@link ChunkMesher#rebuildSingleMesh}
     * so synchronous flushes obey the exact same atomic MESHING claim, chunk-identity check, and
     * revision-checked publication contract as asynchronous rebuilds.
     */
    public void flushDirtyChunks() {
        Set<ChunkPos> dirty = dirtyChunks.drainDirtyChunks();
        for (ChunkPos pos : dirty) {
            if (!bounds.isValidChunk(pos)) continue;
            mesher.rebuildSingleMesh(pos, this);
        }
    }

    /**
     * Drains pending GPU uploads with strict per-frame upload count and byte budgets.
     */
    public int processGpuUploads(com.mcjournal.client.ChunkRenderer renderer) {
        int uploads = 0;
        int bytesUploaded = 0;
        int maxUploads = uploadQueue.getMaxUploadsPerFrame();
        int maxBytes = uploadQueue.getMaxBytesPerFrame();

        while (uploadQueue.hasPendingUploads()) {
            if (renderer != null && uploads >= maxUploads) break;
            if (renderer != null && uploads > 0 && bytesUploaded >= maxBytes) break;

            ChunkUploadQueue.UploadTask task = uploadQueue.pollUploadTask();
            if (task == null) break;

            ChunkPos pos = task.pos();
            ChunkMeshBuilder.MeshData mesh = meshes.get(pos);
            ChunkStatus status = chunkStatuses.get(pos);
            if (mesh != null && status != null && !status.isUnloading()) {
                if (renderer != null) {
                    renderer.uploadChunkMesh(pos, mesh);
                }
                markGpuLoaded(pos);
                mesher.getMetrics().recordMeshUpload();
                bytesUploaded += mesh.getTotalBytes();
                uploads++;
            }
        }
        return uploads;
    }

    /**
     * Drains and confirms all pending chunk unloads.
     * Safely unloads chunk voxel data and meshes whether running with a GPU renderer or in headless mode.
     */
    public int processGpuUnloads(com.mcjournal.client.ChunkRenderer renderer) {
        int unloads = 0;
        ChunkPos unloadPos;
        while ((unloadPos = uploadQueue.pollUnload()) != null) {
            if (renderer != null) {
                renderer.unloadChunkMesh(unloadPos);
            }
            confirmGpuUnloaded(unloadPos);
            unloads++;
        }
        return unloads;
    }

    public void rebuildSingleMesh(int cx, int cz) {
        rebuildSingleMesh(new ChunkPos(cx, cz));
    }

    public void rebuildSingleMesh(ChunkPos pos) {
        if (pos == null || !bounds.isValidChunk(pos)) return;
        mesher.rebuildSingleMesh(pos, this);
    }

    public record BreakResult(byte blockType, BlockState blockState, String name, String color, int x, int y, int z) {}

    public BreakResult breakBlock(int wx, int wy, int wz) {
        if (!bounds.isValidBlock(wx, wy, wz)) return null;

        int cx = Math.floorDiv(wx, 16);
        int cz = Math.floorDiv(wz, 16);
        int lx = Math.floorMod(wx, 16);
        int lz = Math.floorMod(wz, 16);

        if (!bounds.isLocalBlockValid(cx, cz, lx, wy, lz)) return null;

        BlockState current = getBlockStateAt(wx, wy, wz);
        if (current.isAir() || current.is(Blocks.BEDROCK) || current.is(Blocks.WATER)) {
            return null;
        }

        setBlockStateAt(wx, wy, wz, Blocks.AIR.getDefaultState());
        return new BreakResult(current.getLegacyId(), current, current.getBlock().getName(), current.getBlock().getColorHex(), wx, wy, wz);
    }

    public float getGroundHeight(float wx, float wz, Float currentY) {
        int rx = (int) Math.floor(wx);
        int rz = (int) Math.floor(wz);

        if (!bounds.isValidHorizontal(rx, rz)) {
            return 1.0f;
        }

        int startY = (currentY != null) ? Math.min(Chunk.HEIGHT - 2, (int) Math.floor(currentY + 0.6f)) : Chunk.HEIGHT - 2;

        for (int y = startY; y >= 0; y--) {
            BlockState block = getBlockStateAt(rx, y, rz);
            if (block.isSolid()) {
                return y + 1.0f;
            }
        }
        return 1.0f;
    }

    public void saveAllModifiedChunks() {
        persistence.saveAllDirty(chunks.values());
    }

    public java.util.concurrent.CompletableFuture<Void> saveAllModifiedChunksAsync() {
        return persistence.saveAllDirtyAsync(chunks.values());
    }

    public ChunkPersistence.ShutdownReport shutdown() {
        mesher.cancelAllPendingStreaming();
        chunkWorkers.shutdown();
        try {
            if (!chunkWorkers.awaitTermination(3, TimeUnit.SECONDS)) {
                chunkWorkers.shutdownNow();
                if (!chunkWorkers.awaitTermination(3, TimeUnit.SECONDS)) {
                    System.err.println("[ChunkManager] Warning: ChunkWorker pool failed to terminate within timeout.");
                }
            }
        } catch (InterruptedException e) {
            chunkWorkers.shutdownNow();
            try {
                if (!chunkWorkers.awaitTermination(3, TimeUnit.SECONDS)) {
                    System.err.println("[ChunkManager] Warning: ChunkWorker pool failed to terminate after interrupt.");
                }
            } catch (InterruptedException ignored) {}
            Thread.currentThread().interrupt();
        }
        ChunkPersistence.ShutdownReport report = persistence.shutdownAndFlush(chunks.values());
        if (!report.clean()) {
            System.err.println("[ChunkManager] ERROR: World chunk storage did not shut down cleanly! " + report.summary());
        }
        return report;
    }
}
