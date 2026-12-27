# Journal-MC Chunk Pipeline — Ownership & Concurrency Contracts

This document records the **actual enforced ownership, synchronization, publication, and persistence contracts** in the Journal-MC voxel engine as implemented after `82006b7` plus the E1 closing update on `main`. It describes what the code actually enforces today — including intentional shallow-immutability caveats and remaining concurrency/durability caveats — rather than an aspirational architecture.

---

## 1. Execution Threads

| Thread | Role | Created By |
| :--- | :--- | :--- |
| **Main (Game / Render)** | Owns OpenGL 3.3 context, 20 TPS tick loop, input, authoritative block mutations, dirty-chunk draining, budgeted GPU upload/unload confirmation. | JVM entry (`MCJournalApp`) |
| **`ChunkWorker` (pool)** | Parallel terrain generation, chunk meshing, and neighbor mesh rebuilds. Pool size = `clamp(availableProcessors - 1, 2, 8)`. | `ChunkManager` |
| **`ChunkPersistence-Worker`** | Single-threaded FIFO executor for chunk serialization, `RegionManager`, and `RegionFile` writes. | `ChunkPersistence` |
| **`WorldSave-Worker`** | Single-threaded executor for world metadata (`world.jmc`, `world_metadata.json`) writes. | `WorldSaveManager` |

---

## 2. Chunk Pipeline Lifecycle

```mermaid
flowchart LR
    A["Chunk (mutable voxel state)"] -->|"createSnapshot() under stateLock"| B["VoxelSnapshot (immutable)"]
    B -->|"3x3 per-chunk captures"| C["ChunkNeighborhood (read-only)"]
    C -->|"ChunkMesher builds geometry"| D["MeshData (interleaved indexed only)"]
    D --> E{"Revision, chunk identity & MESHING status valid?"}
    E -- Yes --> F["Publish to meshes map & uploadQueue"]
    E -- No --> G["Discard stale mesh & retry / handoff"]
    G --> B
    B -->|"saveToDiskAsync / saveAllDirtyAsync"| H["ChunkPersistence (lifecycleLock + single-threaded FIFO queue)"]
    H -->|"ChunkSerializer V3 + JMCR V2 + journal commit"| I["RegionFile (durable .jmc + .jmc.journal)"]
    I -->|"completeSave(version, succeeded)"| J["Advance persistedVersion / rollback on failure"]
    A -->|"distance > renderDistance + 3"| K["UNLOAD_QUEUED -> confirmGpuUnloaded"]
    K -->|"if dirty"| H
```

---

## 3. Component Ownership Contracts

| Component | Exclusive Ownership (Mutation) | Shared Access (Reads & Sync) | Transfer of Ownership | Publication Contract | Persistence Acknowledgement |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`Chunk`** ([Chunk.java](engine/src/com/mcjournal/Chunk.java)) | Mutates `stateIds` (`short[65536]`, 128 KB), `dataVersion`, `persistedVersion`, and `inFlightSaveVersions` under `stateLock`. `setStateIdAtIndex` also calls `meshRevision.incrementAndGet()` inside `synchronized (stateLock)` so voxel data, `dataVersion`, and `meshRevision` advance together. `bumpMeshRevision()` (`AtomicLong`) and `remeshRequested` (`AtomicBoolean`) remain lock-free atomic operations outside `stateLock`. | External reads (`getStateId`, `getStateIds`, `getBlockState`, `isDirty`, `hasUnsnapshottedChanges`, `getDataVersion`, `getPersistedVersion`) acquire `stateLock`. `getStateIds()` / `getBlockStates()` return defensive copies. `getMeshRevision()` / `isRemeshRequested()` read atomics without `stateLock`. | Ownership of `stateIds` never leaves `Chunk`. External callers receive either a defensive copy or an immutable `VoxelSnapshot`. | `Chunk` instances become visible when inserted into `ChunkManager.chunks` inside `chunkStatuses.compute` (`publishGeneratedChunk`). | `beginSave(version)` registers an unpersisted version in `inFlightSaveVersions`. `completeSave(version, succeeded)` removes `version` and advances `persistedVersion` **only** when `succeeded == true && version > persistedVersion`. |
| **`VoxelSnapshot`** ([Chunk.java](engine/src/com/mcjournal/Chunk.java)) | None after construction (all fields `final`; no mutators). | Thread-safe read-only access to `cx`, `cz`, `version`, `getStateId*`. Public constructor and `stateIds()` defensively copy `short[65536]`. | Safe to hand off to any worker or persistence thread immediately after `Chunk.createSnapshot()` returns. Internal package-private `ownedStateIds()` provides zero-copy read-only access within `com.mcjournal`. | Constructed atomically under the source `Chunk`'s `stateLock`, pairing voxel contents with the exact `dataVersion`. | Carries the exact `version` later passed to `Chunk.completeSave(snapshot.version(), saved)`. |
| **`ChunkManager`** ([ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java)) | Coordinates `chunks`, `meshes`, `modifiedBlockStates`, `chunkStatuses`, `dirtyChunks`, `uploadQueue`, and subsystem lifecycles. `flushDirtyChunks()` routes exclusively through `ChunkMesher.rebuildSingleMesh(pos, this)`. | `getAllChunks()`, `getLoadedChunkPositions()`, `getAllMeshes()`, `getModifiedBlockStates()`, and `getModifiedBlockStatesAsStringMap()` return unmodifiable snapshots (`List.copyOf`, `Set.copyOf`, `Map.copyOf`, `Collections.unmodifiableMap`). `getMeshCount()` and `hasMeshes()` expose read-only counts. See §4 for intentional shallow-immutability caveats on returned references and live subsystems. | Authoritative block edits go through `setBlockStateAt` / `applyModifiedWorldBlockStates` so `ChunkGenerator` deltas, `modifiedBlockStates`, dirty tracking, and sky-light neighbors stay consistent. | Unloads transition through `UNLOAD_QUEUED` → `confirmGpuUnloaded`, which removes `chunks` / `meshes` / `chunkStatuses` entries under `chunkStatuses.compute` and schedules async persistence if dirty. | `shutdown()` terminates `chunkWorkers` (3s await + `shutdownNow`) and returns `ChunkPersistence.ShutdownReport` from `persistence.shutdownAndFlush(chunks.values())`. |
| **`ChunkGenerator`** ([ChunkGenerator.java](engine/src/com/mcjournal/ChunkGenerator.java)) | Owns `chunkDeltas` (`ConcurrentMap<ChunkPos, Map<Integer, BlockState>>`), mutated only via `registerDelta` within `WorldBounds`. | `getChunkDeltas()` returns a deeply unmodifiable snapshot (`Collections.unmodifiableMap` wrapping `Map.copyOf` inner maps; `ChunkPos` and sealed `BlockState` are immutable). | `generateChunk(pos)` loads from `ChunkPersistence` or generates terrain via `TerrainGenerator`, sanitizes partial edge chunks, and applies registered deltas. | Newly returned `Chunk` instances are owned by the caller until published by `ChunkManager.publishGeneratedChunk`. | None directly (delegates disk loads to `ChunkPersistence`). |
| **`ChunkNeighborhood`** ([ChunkNeighborhood.java](engine/src/com/mcjournal/ChunkNeighborhood.java)) | Constructed once per mesh build; `chunks[3][3]`, `stateArrays[3][3]`, and bounds fields are never mutated afterwards. | Read-only direct-array voxel queries (`getStateId`, `isSolid`, `isTransparent`, `isAOSolid`, `isWater`, `isLeaves`, `isLog`) operate strictly on captured `stateArrays[3][3]`, treating out-of-world and unloaded slots as Air (`0`). | Internal `stateArrays` entries are populated via `chunk.createSnapshot().ownedStateIds()` (package-private read-only view, no extra copy beyond snapshot creation). Package-private `getRawStateIds(dx, dz)` exposes that view to `SkyVisibilityCalculator`. | Never published globally; scoped to a single `ChunkMeshBuilder.buildMesh` call. | None. |
| **`ChunkMesher` & `MeshData`** ([ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java), [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java)) | Owns `ChunkStatus.MESHING` claim transitions in `chunkStatuses` for the active mesh build; writes finished `MeshData` to `meshes` and enqueues upload tasks in `uploadQueue`. | Reads `chunks` map and `Chunk` revision/remesh atomics. Delegates polygonization to `ChunkMeshBuilder.buildMesh` (using `ThreadLocal<GreedySliceMesher>`). `MeshData` retains **only** interleaved indexed arrays (stride 13 floats = 52 B/vertex + `int[]` indices) across `solid`, `cutout`, and `water` — all 12 legacy unindexed arrays were removed in `82006b7`, so `getTotalBytes()` equals **100.0%** of retained `MeshData` array payload. | `MeshData` is constructed locally on the worker (or caller for sync path) and handed off to `meshes` / `uploadQueue` only upon successful publication. Consumers treat published `MeshData` arrays as strictly read-only (zero-copy GPU upload; see §4). | Inside `chunkStatuses.compute(pos, ...)`, publishes **only if** `chunks.get(pos) == chunk`, `status == MESHING`, `chunk.getMeshRevision() == capturedRev`, and `!chunk.isRemeshRequested()`. Otherwise discards and either retries (up to `MAX_SYNC_RETRIES = 8` on sync calls) or hands off to `chunkWorkers`. | None. |
| **`ChunkSerializer`** ([ChunkSerializer.java](engine/src/com/mcjournal/ChunkSerializer.java)) | Stateless utility. `serializePaletted` uses a per-call flat `int[4096]` lookup table (`fastLut`, zero boxing) with a lazy `HashMap<Integer, Integer>` overflow fallback for state IDs `>= 4096`, and packs local indices into a single contiguous `byte[]` before `DeflaterOutputStream.write`. | Thread-safe; reads only immutable `VoxelSnapshot` arrays via package-private `ownedStateIds()`. | Returns freshly allocated `byte[]` (serialize) or `Chunk` (deserialize). | Wire format V3 is byte-for-byte identical to the pre-`82006b7` V3 format (verified in `ChunkSerializerRoundTripTest`). V1 and V2 deserialization remain supported. | None. |
| **`ChunkPersistence`** ([ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java)) | Owns the single-threaded `ChunkPersistence-Worker` (`saveExecutor`), `lifecycleLock`, `inFlightSaves` (`Map<InFlightKey, CompletableFuture<Void>>`), `acceptingSaves` / `closed` state, `shutdownFailures`, and `RegionManager`. | Callers read `WorldBounds`, `isAcceptingSaves()`, `isClosed()`, `getLastShutdownReport()`, `getInFlightSaveCount()`, and receive `CompletableFuture<Void>` completion tokens. Blocking methods (`saveToDisk`, `saveAllDirty`, `flushPendingSaves`) reject calls from active persistence worker threads to prevent deadlock. | Transfers immutable `VoxelSnapshot` ownership into a `saveExecutor` task. Both `saveToDisk(Chunk)` and `saveAllDirty(Collection)` delegate directly to the async versioned paths (`saveToDiskAsync` / `saveAllDirtyAsync`). Duplicate `(chunk, version)` submissions await the existing in-flight future. | A save succeeds only when `RegionManager.saveSnapshotWithPayloadBytesOrThrow` returns normally (after `RegionFile` payload write, force, journal commit, force, header checkpoint, force, and journal retire). Failures complete futures exceptionally with `ChunkSaveException` or `BatchPersistenceException` (sync paths throw `PersistenceException`); rejected submissions immediately roll back `inFlightSaves` and `beginSave` via `rollbackSubmittedBatchLocked`. | Calls `chunk.completeSave(snapshot.version(), saved)` and removes `inFlightSaves` in `finally` on `saveExecutor`; fatal `Error`s roll back remaining batch entries and rethrow. `shutdownAndFlush` stops accepting external saves, captures remaining dirty chunks, submits the final batch before `saveExecutor.shutdown()`, waits up to `DEFAULT_SHUTDOWN_TIMEOUT_SECONDS` (60s), verifies acknowledgements, calls `regionManager.syncAll()` and `regionManager.close()`, and returns `ShutdownReport`. |
| **`RegionManager`** ([RegionManager.java](engine/src/com/mcjournal/RegionManager.java)) | Owns `openRegions` cache of `RegionFile` handles inside `<worldDir>/regions/`. | `getRegionFile` / `getRegionFileOrThrow` / `syncAll` / `close` are `synchronized` on `RegionManager`. | Callers pass `VoxelSnapshot` / `Chunk` in and receive `Chunk` out. | `saveSnapshotWithPayloadBytesOrThrow`, `syncAll()`, and `close()` propagate `IOException` (attaching additional failures as suppressed exceptions) rather than swallowing errors. | Returning normally from `saveSnapshotWithPayloadBytesOrThrow` confirms durable `RegionFile.writeChunkData` completion. |
| **`RegionFile`** ([RegionFile.java](engine/src/com/mcjournal/RegionFile.java)) | Exclusively owns the on-disk `.jmc` primary file (8 KB offset/length header + V2 `JMCR` sector payloads), the lazy 240-byte `.jmc.journal` companion file, `sectorOffsets`, `chunkLengths`, `sectorFreeList`, and journal ring state. | All public I/O and diagnostic methods (`hasChunk`, `readChunkData`, `writeChunkData`, `sync`, `close`, counters) are `synchronized` on the `RegionFile` instance. | Callers pass `byte[]` payloads in and receive freshly allocated `byte[]` copies out. Internal buffers are never shared. | Write order is: (1) COW payload write, (2) payload `force`, (3) journal body write + `force`, (4) journal commit trailer + `force` (**durability boundary**), (5) primary header checkpoint + `force`, (6) journal retire trailer + `force` + release old sectors. | Returning normally from `writeChunkData` guarantees the payload, journal commit, primary header checkpoint, and retire trailer were all written (and forced when `syncOnWrite == true`). On reopen, unretired committed records replay idempotently; invalid `new` payloads fall back to valid `old` entries or explicitly quarantine the slot. |
| **`WorldSession`** ([WorldSession.java](engine/src/com/mcjournal/client/WorldSession.java)) | Coordinates UUID-isolated `WorldStorageDirectory`, `WorldMetadata`, `LandmarkRegistry`, `WorldClock`, and `ChunkManager` lifecycle for an active world. | Exposes `WorldContext` / `WorldLocation` snapshots and `getLastShutdownReport()`. | `saveAndQuit` writes metadata, landmarks, and `world.jmc` first, then calls `chunkManager.shutdown()`. | Returns `WorldShutdownReport` combining `WorldSaveResult` and `ChunkPersistence.ShutdownReport`; clean only when both succeed. | `WorldSaveManager` isolates each world under `saves/<worldId>/` with UUID identity (`world.jmc` + `world_metadata.json`). |

---

## 4. Intentional Shallow-Immutability Caveats

Several public APIs intentionally expose **shallow** unmodifiable views or live references to avoid breaking existing APIs or adding copy overhead on hot paths. Callers must respect these contracts:

1. **`ChunkManager.getChunk(int, int)` / `getChunk(ChunkPos)`** — returns the live mutable `Chunk` reference directly. Callers must mutate blocks via `ChunkManager.setBlockStateAt` / `applyModifiedWorldBlockStates` so `ChunkGenerator` deltas, `modifiedBlockStates`, dirty tracking, and persistence remain consistent.
2. **Elements of `ChunkManager.getAllChunks()`** — the returned `Collection<Chunk>` (`List.copyOf`) rejects structural mutations (`add`, `remove`, `clear`), but each `Chunk` element inside it is the live mutable instance.
3. **`ChunkMeshBuilder.MeshData` arrays (from `getChunkMesh` / `getAllMeshes`)** — `getAllMeshes()` returns an unmodifiable `Map` and `MeshData` field references are `final`, but the six public primitive arrays (`solidVertices`, `solidIndices`, `cutoutVertices`, `cutoutIndices`, `waterVertices`, `waterIndices`) are **not** defensively copied for zero-copy GPU upload (`ChunkRenderer.uploadChunkMesh`). Consumers must treat published `MeshData` arrays as strictly read-only.
4. **`ChunkManager.getDirtyChunks()`** — returns the live internal `DirtyChunkSet` directly so callers and tests can inspect or drain dirty positions without copying. External mutations bypass `ChunkManager`'s delta/block-state bookkeeping.
5. **`ChunkManager.getUploadQueue()`** — returns the live internal `ChunkUploadQueue` directly (no defensive wrapper). External calls to queue, poll, or clear tasks alter live GPU upload/unload scheduling.
6. **Subsystem accessors on `ChunkManager`** — `getChunkGenerator()`, `getMesher()`, `getPersistence()`, `getStreamer()`, and `getWorkerExecutorForTest()` return live internal coordinators/executors directly.
7. **Package-private zero-copy views (`VoxelSnapshot.ownedStateIds()` & `ChunkNeighborhood.getRawStateIds(dx, dz)`)** — expose the backing `short[65536]` array strictly to read-only internal meshing, sky-visibility, and serialization loops within `com.mcjournal`. External callers only receive defensive copies (`VoxelSnapshot.stateIds()`, `Chunk.getStateIds()`, `Chunk.getBlockStates()`).

*(By contrast, `ChunkManager.getLoadedChunkPositions()`, `ChunkManager.getModifiedBlockStates()`, `ChunkManager.getModifiedBlockStatesAsStringMap()`, and `ChunkGenerator.getChunkDeltas()` are deeply immutable snapshots because their keys/values are immutable records, strings, or sealed `BlockState` instances.)*

---

## 5. Known Concurrency & Durability Caveats (Current Post-`82006b7` State)

### Active Caveats (Deferred to Later Milestones)

1. **Cross-thread snapshot-and-submit ordering in `ChunkPersistence.saveToDiskAsync`**
   - In `saveAllDirtyAsync` and `shutdownAndFlush`, `chunk.createSnapshot()` executes *inside* `synchronized (lifecycleLock)` together with `beginSave` and executor submission.
   - However, in `saveToDiskAsync`, `chunk.createSnapshot()` executes **before** acquiring `lifecycleLock`. If two threads invoke `saveToDiskAsync` concurrently (or `saveToDiskAsync` races with `saveAllDirtyAsync` / `shutdownAndFlush`) for the same chunk, Thread A can capture `v1`, get preempted before acquiring `lifecycleLock`, and Thread B can capture, register, and submit `v2` first — allowing `v1` to execute *after* `v2` on the FIFO executor and overwrite newer data on disk.
   - The fast-path guard `snapshot.version() <= chunk.getPersistedVersion()` only skips `v1` if `v2` has already *finished* persisting, not while `v2` is still queued or running.

2. **`ChunkPersistence.flushPendingSaves()` after shutdown & forced timeout termination**
   - `flushPendingSaves()` returns silently when `!acceptingSaves && saveExecutor.isShutdown()`.
   - If `shutdownAndFlush` hits its timeout (default 60s) or is interrupted, it calls `saveExecutor.shutdownNow()`, dropping any queued unstarted tasks. Those tasks are no longer silently lost: `ShutdownReport` explicitly marks `clean = false` with `timedOut` / `interrupted`, `unacknowledgedChunks`, and `stillDirtyChunks`.

3. **Non-atomic 3×3 `ChunkNeighborhood` snapshot**
   - `ChunkNeighborhood` calls `chunk.createSnapshot()` individually for each of the 9 chunks in the 3×3 grid. Each individual chunk array is internally consistent and tear-free, but two neighboring chunks may represent slightly different points in time if mutated concurrently during neighborhood construction.

4. **Lock-free `meshRevision` helper operations vs. `stateLock`**
   - `Chunk.setStateIdAtIndex` now increments `meshRevision` inside `synchronized (stateLock)` alongside `stateIds[index]` and `dataVersion++`, so any reader acquiring `stateLock` (e.g., `createSnapshot()` or `getDataVersion()`) after a mutation is guaranteed to observe the incremented `meshRevision` as well.
   - `Chunk.bumpMeshRevision()`, `getMeshRevision()`, and `remeshRequested` remain lock-free atomics outside `stateLock` for `ChunkMesher`. A concurrent reader calling `getMeshRevision()` *before* `getDataVersion()` may conservatively see the newer `meshRevision` before `dataVersion` (at worst causing a harmless extra remesh).

5. **`ChunkUploadQueue.pendingMeshUnloads` is not deduplicated**
   - Unlike `pendingUploadPositions` (which deduplicates upload queue entries per `ChunkPos`), `queueUnload(ChunkPos)` enqueues unconditionally into `pendingMeshUnloads`.

6. **First-time companion journal creation directory fsync (`RegionFile`)**
   - On first write to a region without a `.jmc.journal` file, `RegionFile` creates the 240-byte file, forces its channel, and attempts a best-effort parent directory `FileChannel.force(true)`. Java cannot portably fsync directory entries on Windows. A power loss immediately after first creation could lose the new journal directory entry, though prior committed `.jmc` contents remain intact because the primary `.jmc` header is never modified before a journal record is durably committed.

### Resolved Since PR 6 (`82006b7` & E1 Closing)

- **`Chunk.setStateIdAtIndex` `meshRevision` ordering (E1 closing):** `meshRevision.incrementAndGet()` moved inside `synchronized (stateLock)` alongside `stateIds[index]` and `dataVersion++`.
- **Legacy `MeshData` array retention (`82006b7`):** All 12 unindexed legacy arrays removed from `MeshData`, `ChunkMeshBuilder`, and `GreedySliceMesher`; `getTotalBytes()` now accounts for 100.0% of retained array bytes.
- **Public collection mutability (`82006b7`):** `ChunkManager` collection accessors and `ChunkGenerator.getChunkDeltas()` now return unmodifiable snapshots.
- **`ChunkManager.flushDirtyChunks()` bypassing `ChunkMesher` (`82006b7`):** Now routes exclusively through `ChunkMesher.rebuildSingleMesh(pos, this)`.
- **`ChunkPersistence.saveToDisk(Chunk)` skipping `beginSave` (`82006b7`):** Now delegates to `saveToDiskAsync(Chunk)` and obeys unified versioned lifecycle and FIFO ordering.
- **Executor rejection leaving `beginSave` stuck (`82006b7`):** `rollbackSubmittedBatchLocked` immediately clears `inFlightSaves`, rolls back `beginSave` via `completeSave(version, false)`, and completes futures exceptionally.
- **`RegionManager.close()` swallowing I/O errors (`82006b7`):** `syncAll()` and `close()` now collect and throw `IOException` with suppressed errors.
