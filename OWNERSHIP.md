# Journal-MC Chunk Pipeline — Ownership & Concurrency Contracts

This document records the **actual enforced ownership, synchronization, publication, and persistence contracts** in the Journal-MC voxel engine as of PR 6 (`feat/pr6-ownership-performance`, after PR 5 merged at `e484142`). It describes what the code actually enforces today — including known caveats — rather than an aspirational architecture.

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
    C -->|"ChunkMesher builds geometry"| D["MeshData (interleaved + legacy)"]
    D --> E{"Revision, chunk identity & MESHING status valid?"}
    E -- Yes --> F["Publish to meshes map & uploadQueue"]
    E -- No --> G["Discard stale mesh & retry / handoff"]
    G --> B
    B -->|"saveToDiskAsync / saveAllDirtyAsync"| H["ChunkPersistence (single-threaded FIFO queue)"]
    H -->|"ChunkSerializer V3 + JMCR V2 + journal commit"| I["RegionFile (durable .jmc + .jmc.journal)"]
    I -->|"completeSave(version, succeeded)"| J["Advance persistedVersion"]
    A -->|"distance > renderDistance + 3"| K["UNLOAD_QUEUED -> confirmGpuUnloaded"]
    K -->|"if dirty"| H
```

---

## 3. Component Ownership Contracts

| Component | Exclusive Ownership (Mutation) | Shared Access (Reads & Sync) | Transfer of Ownership | Publication Contract | Persistence Acknowledgement |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`Chunk`** ([Chunk.java](engine/src/com/mcjournal/Chunk.java)) | Mutates `stateIds` (`short[65536]`, 128 KB), `dataVersion`, `persistedVersion`, and `inFlightSaveVersions` under `stateLock`. `meshRevision` (`AtomicLong`) and `remeshRequested` (`AtomicBoolean`) are mutated via atomics outside `stateLock`. | External reads (`getStateId`, `getStateIds`, `getBlockState`, `isDirty`, `hasUnsnapshottedChanges`, `getDataVersion`, `getPersistedVersion`) acquire `stateLock`. `getStateIds()` / `getBlockStates()` return defensive copies. `getMeshRevision()` / `isRemeshRequested()` read atomics without `stateLock`. | Ownership of `stateIds` never leaves `Chunk`. Callers receive either a defensive copy or an immutable `VoxelSnapshot`. | `Chunk` instances become visible when inserted into `ChunkManager.chunks` inside `chunkStatuses.compute` (`publishGeneratedChunk`). | `beginSave(version)` registers an unpersisted version in `inFlightSaveVersions`. `completeSave(version, succeeded)` removes `version` and advances `persistedVersion` **only** when `succeeded == true && version > persistedVersion`. |
| **`VoxelSnapshot`** ([Chunk.java](engine/src/com/mcjournal/Chunk.java)) | None after construction (all fields `final`; no mutators). | Thread-safe read-only access to `cx`, `cz`, `version`, `getStateId*`. Public constructor and `stateIds()` defensively copy `short[65536]`. | Safe to hand off to any worker or persistence thread immediately after `Chunk.createSnapshot()` returns. | Constructed atomically under the source `Chunk`'s `stateLock`, pairing voxel contents with the exact `dataVersion`. | Carries the exact `version` later passed to `Chunk.completeSave(snapshot.version(), saved)`. |
| **`ChunkNeighborhood`** ([ChunkNeighborhood.java](engine/src/com/mcjournal/ChunkNeighborhood.java)) | Constructed once per mesh build; `chunks[3][3]`, `stateArrays[3][3]`, and bounds fields are never mutated afterwards. | Read-only direct-array voxel queries (`getStateId`, `isSolid`, `isTransparent`, `isAOSolid`, `isWater`) operate strictly on captured `stateArrays[3][3]`, treating out-of-world and unloaded slots as Air (`0`). | Internal `stateArrays` entries are populated via `chunk.createSnapshot().ownedStateIds()` (package-private read-only view, no extra copy beyond snapshot creation). Safe to consume on a single worker thread for meshing. | Never published globally; scoped to a single `ChunkMeshBuilder.buildMesh` call. | None. |
| **`ChunkMesher`** ([ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java)) | Owns `ChunkStatus.MESHING` claim transitions in `chunkStatuses` for the active mesh build; writes finished `MeshData` to `meshes` and enqueues upload tasks in `uploadQueue`. | Reads `chunks` map and `Chunk` revision/remesh atomics. Delegates polygonization to `ChunkMeshBuilder.buildMesh` (which uses a `ThreadLocal<GreedySliceMesher>`). | `MeshData` is constructed locally on the worker (or caller for sync path) and handed off to `meshes` / `uploadQueue` only upon successful publication. Consumers treat published `MeshData` as immutable. | Inside `chunkStatuses.compute(pos, ...)`, publishes **only if** `chunks.get(pos) == chunk`, `status == MESHING`, `chunk.getMeshRevision() == capturedRev`, and `!chunk.isRemeshRequested()`. Otherwise discards the built mesh and either retries (up to `MAX_SYNC_RETRIES = 8` for sync calls) or hands off to `chunkWorkers`. | None. |
| **`ChunkPersistence`** ([ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java)) | Owns the single-threaded `ChunkPersistence-Worker` (`saveExecutor`), task submission order within that executor, and the `RegionManager` handle lifecycle. | Callers read `WorldBounds` and receive `CompletableFuture<Void>` completion tokens. Inside `saveExecutor`, tasks read immutable `VoxelSnapshot` instances via `ChunkSerializer.serialize`. | Transfers immutable `VoxelSnapshot` ownership into a `saveExecutor` task. The snapshot's `version` is tracked via `beginSave` / `completeSave` on `Chunk`. | A save becomes durably visible on disk only when `RegionManager.trySaveSnapshot` returns `true` (after `RegionFile` completes payload write, force, journal commit, force, header checkpoint, force, and journal retire). | Calls `chunk.completeSave(snapshot.version(), saved)` in a `finally` block on `saveExecutor` so failed saves clear in-flight tracking without advancing `persistedVersion`. |
| **`RegionFile`** ([RegionFile.java](engine/src/com/mcjournal/RegionFile.java)) | Exclusively owns the on-disk `.jmc` primary file (8 KB offset/length header + V2 `JMCR` sector payloads), the lazy 240-byte `.jmc.journal` companion file, `sectorOffsets`, `chunkLengths`, `sectorFreeList`, and journal ring state. | All public I/O and diagnostic methods (`hasChunk`, `readChunkData`, `writeChunkData`, `sync`, `close`, counters) are `synchronized` on the `RegionFile` instance. | Callers pass `byte[]` payloads in and receive freshly allocated `byte[]` copies out. Internal buffers are never shared. | Write order is: (1) COW payload write, (2) payload `force`, (3) journal body write + `force`, (4) journal commit trailer + `force` (**durability boundary**), (5) primary header checkpoint + `force`, (6) journal retire trailer + `force` + release old sectors. | Returning normally from `writeChunkData` guarantees the payload, journal commit, primary header checkpoint, and retire trailer were all written (and forced when `syncOnWrite == true`). On reopen, unretired committed records replay idempotently; invalid `new` payloads fall back to valid `old` entries or explicitly quarantine the slot. |

---

## 4. Known Concurrency & Durability Caveats (Observed, Not Fixed in PR 6)

These behaviors exist in the current implementation and are documented here for separate future work:

1. **Cross-thread snapshot-and-submit ordering (`ChunkPersistence`)**
   - In both `saveToDiskAsync` and `saveAllDirtyAsync`, `chunk.createSnapshot()` and `chunk.beginSave(version)` execute on the **caller thread** *before* the task is submitted to `saveExecutor`.
   - If two different caller threads concurrently invoke save for the same chunk (for example, a periodic `saveAllDirtyAsync` on the main thread racing with `confirmGpuUnloaded` → `saveToDiskAsync`), Thread A can capture `v1`, get preempted before submitting, and Thread B can capture and submit `v2` first — resulting in `v1` executing *after* `v2` in the FIFO executor and overwriting newer data on disk.
   - Single-thread callers remain strictly FIFO-ordered.

2. **Executor rejection & pending saves after shutdown (`ChunkPersistence`)**
   - `ChunkPersistence.close()` calls `saveExecutor.shutdown()`, waits up to 3 seconds, and then calls `shutdownNow()` (dropping queued tasks that have not started).
   - `saveToDiskAsync` and `saveAllDirtyAsync` call `beginSave(version)` *before* submitting to `saveExecutor` and do not call `completeSave(version, false)` if `RejectedExecutionException` is thrown (after `close()`). That leaves `version` stuck in `inFlightSaveVersions` (so `hasUnsnapshottedChanges()` stays `false` for that version even though `isDirty()` remains `true`).
   - `flushPendingSaves()` returns silently when `saveExecutor.isShutdown()`.

3. **Synchronous `saveToDisk(Chunk)` skips `beginSave` (`ChunkPersistence`)**
   - `saveToDisk(Chunk)` ([ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java)) captures a snapshot and submits it to `saveExecutor` without calling `chunk.beginSave(snapshot.version())`, while still calling `chunk.completeSave(snapshot.version(), saved)` in `finally`.

4. **`Chunk.setStateIdAtIndex` updates `meshRevision` outside `stateLock`**
   - `stateIds[index]` and `dataVersion++` execute inside `synchronized (stateLock)`, and `meshRevision.incrementAndGet()` executes immediately *after* the lock exits. A concurrent reader can momentarily observe the incremented `dataVersion` before the incremented `meshRevision`.

5. **Non-atomic 3×3 `ChunkNeighborhood` snapshot**
   - `ChunkNeighborhood` calls `chunk.createSnapshot()` individually for each of the 9 chunks in the 3×3 grid. Each individual chunk array is internally consistent and tear-free, but two neighboring chunks may represent slightly different points in time if mutated concurrently during neighborhood construction.

6. **`ChunkManager.flushDirtyChunks()` bypasses `ChunkMesher`**
   - `flushDirtyChunks()` ([ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java)) writes `ChunkStatus.MESHING`, builds meshes, writes `meshes.put(pos, mesh)`, and sets `ChunkStatus.MESHED` directly without using `ChunkMesher`'s atomic `chunkStatuses.compute` claim or revision check.

7. **First-time companion journal creation directory fsync (`RegionFile`)**
   - On first write to a region without a `.jmc.journal` file, `RegionFile` creates the 240-byte file, forces its channel, and attempts a best-effort parent directory `FileChannel.force(true)`. Java cannot portably fsync directory entries on Windows. A power loss immediately after first creation could lose the new journal directory entry, though prior committed `.jmc` contents remain intact because the primary `.jmc` header is never modified before a journal record is durably committed.
