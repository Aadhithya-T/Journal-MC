# Journal-MC PR 6 — Performance Baseline Report

Definitive pre-optimization baseline for the Journal-MC voxel engine **as implemented after PR 5 (`e484142`)**, with zero behavioral, scheduling, persistence, or optimization changes. PR 6 adds only ownership documentation ([OWNERSHIP.md](OWNERSHIP.md)), decoupled lock-free instrumentation (`PipelineMetrics` / `EngineMetrics`), and the standalone headless benchmark runner (`EnginePerformanceBaseline.java`, run via `.\gradlew.bat perfBaseline`).

---

## 1. Environment, Methodology & Metric Definitions

| Property | Value |
| :--- | :--- |
| **Machine** | HP Victus (16 GB RAM, RTX 4050 — GPU unused in headless baseline) |
| **OS** | Windows 11 10.0 (`amd64`) |
| **CPU Cores** | 12 logical processors |
| **JVM** | Java HotSpot(TM) 64-Bit Server VM `21.0.13.1` (Oracle Corporation) |
| **Heap** | Max `4004.0 MiB` (initial `252.0 MiB`) |
| **GC** | G1 Young Generation, G1 Concurrent GC, G1 Old Generation |
| **JVM Flags** | `-Djava.awt.headless=true -Dfile.encoding=UTF-8 -Duser.country=IN -Duser.language=en -Duser.variant` |
| **Seed** | `20261223` |
| **Warmup / Iterations** | Micro warmup = `20`; snapshot = `200`, neighborhood = `100`, mesh = `100`, serialize = `100`, RegionFile sync = `60`, RegionFile nosync = `120`, exploration runs = `3` |
| **Disk Sync** | `syncOnWrite=true` (production default) and `syncOnWrite=false` (comparison only), explicitly labeled |
| **Command** | `.\gradlew.bat perfBaseline --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` |

**Exact metric definitions**
- **Percentiles (`avg`, `p50`, `p95`, `max`):** Computed from individual per-operation nanosecond samples inside `EnginePerformanceBaseline` — never from `EngineMetrics` moving averages. Across the 3 exploration runs, run-level statistics are summarized as `min / avg / max` (run-level percentiles are **not** averaged/pooled into a synthetic overall percentile).
- **Mesh execution time:** Duration of a single `ChunkMeshBuilder.buildMesh()` call on the executing thread (includes 3×3 neighborhood snapshot capture). Every attempt is recorded, including discarded attempts.
- **Mesh end-to-end latency:** Duration from the original `meshChunk` / `rebuildSingleMesh` / `scheduleMeshRebuild` entry timestamp (`scheduledNanos`) until the **single terminal outcome** (`PUBLISHED`, `STALE_DISCARDED`, `CANCELLED`, or `FAILED`). Retries and sync-to-async handoffs preserve the original `scheduledNanos` and never record extra end-to-end samples.
- **Persistence queue (batch-level vs. chunk-level):**
  - **Batch-level:** `batchesSubmitted` (accepted by `saveExecutor`), `rejectedBatches` (`RejectedExecutionException`), `pendingBatches` (accepted, not yet executing), `activeBatches` (executing), `peakPendingBatches`.
  - **Chunk-level:** A chunk enters `pendingChunks` when its batch is accepted by `saveExecutor` and leaves `pendingChunks` immediately after `chunk.completeSave(...)` (or is rolled back on rejection). `chunksSubmitted`, `pendingChunks`, `peakPendingChunks`, `chunksCompleted`, and `chunksFailed` track individual chunks independently of batch counts.
  - `recordSaveBatchFinished()` executes in `finally` **after** all `chunk.completeSave(...)` calls in the batch.
- **Memory precision:** Array payload sizes are **exact**; Java object/array headers are **estimates** (excluded from exact totals); heap figures are **measured** (GC/JVM-dependent).

---

## 2. Category 1 — Microbenchmarks

### M1. Memory Breakdown (Chunk `71,71` in 3×3 Neighborhood)

| Measurement | Accuracy | Bytes | Human |
| :--- | :--- | ---: | ---: |
| `Chunk.stateIds` (`short[65536]`) | **EXACT** | 131,072 | 128.00 KiB |
| `VoxelSnapshot` payload (1 chunk) | **EXACT** | 131,072 | 128.00 KiB |
| `ChunkNeighborhood` payload (9 chunks) | **EXACT** | 1,179,648 | 1.13 MiB |
| `MeshData` interleaved (`getTotalBytes()`) | **EXACT** | 993,656 | 970.37 KiB |
| — `solid` / `cutout` / `water` interleaved | **EXACT** | 939,600 / 54,056 / 0 | — |
| `MeshData` legacy arrays (12 retained, **excluded** from `getTotalBytes()`) | **EXACT** | 1,336,296 | 1,304.98 KiB |
| — `solid` / `cutout` / `water` legacy | **EXACT** | 1,263,600 / 72,696 / 0 | — |
| **Total `MeshData` array payload** | **EXACT** | **2,329,952** | **2,275.34 KiB** |
| HotSpot array/object headers & alignment | **ESTIMATE** | ~16 B/obj + 8 B align | JVM-dependent; excluded from exact totals |

- Retained legacy arrays are **57.4%** of total `MeshData` array bytes and are invisible to `MeshData.getTotalBytes()`. Total mesh array payload is **~17.8×** the source chunk's voxel array (`2.22 MiB` vs `128 KiB`).

### M2. Snapshot & Neighborhood Capture Latency

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `Chunk.createSnapshot()` (1 × 128 KiB copy) | 200 | 0.064 ms | 0.028 ms | 0.082 ms | 5.670 ms |
| `ChunkNeighborhood.of()` (9 × 128 KiB copies) | 100 | 0.540 ms | 0.521 ms | 0.806 ms | 4.433 ms |

### M3. Isolated Mesh Generation Latency (Chunk `71,71`)

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `buildMesh(prebuilt neighborhood)` | 100 | 9.672 ms | 8.560 ms | 15.289 ms | 40.910 ms |
| `buildMesh(chunk, mgr)` (incl. 3×3 snapshot) | 100 | 7.964 ms | 7.780 ms | 9.627 ms | 10.145 ms |

### M4. Meshing Retry & Stale Discard Under Concurrent Edits

30 synchronous `rebuildSingleMesh` calls while a background thread mutated chunk `(71, 71)` every ~1 ms:

| Metric | Value |
| :--- | :--- |
| Counts | `syncCalls=30` \| `attempts=9` \| `published=0` \| `retries=7` \| `staleDiscards=9` \| `syncToAsyncHandoffs=1` |
| Execution time | n=9 \| avg=7.851 ms \| p50=7.649 ms \| p95=8.604 ms \| max=8.888 ms |
| End-to-end latency | n=1 \| 76.123 ms \| outcomes(`pub=0, stale=0, cancel=1, fail=0`) |

### M5. `ChunkSerializer` V3 Serialization (Chunk `71,71`)

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `ChunkSerializer.serialize(snapshot)` | 100 | **23.812 ms** | **23.769 ms** | **24.423 ms** | **26.899 ms** |

- Raw voxel bytes: **131,072 B** → Serialized V3 payload: **2,821 B** (**46.46×** compression ratio).
- Serialization CPU time is **2.5× longer** than a durable `syncOnWrite=true` `RegionFile.writeChunkData` call (`23.8 ms` vs `9.4 ms`).

### M6. `RegionFile` Write Latency & Disk Overhead (PR 5 COW + JMCR V2 + Companion Journal)

| Mode | Samples | Avg | p50 | p95 | Max | Throughput | Logical Bytes/Chunk | Disk Files (`.jmc` + `.journal`) |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `syncOnWrite=true` (production) | 60 | **9.413 ms** | 8.940 ms | 10.993 ms | 14.643 ms | 106.1 chunks/s (292.38 KiB/s logical) | 2,821 B | 143,360 B + 240 B = **143,600 B** |
| `syncOnWrite=false` (comparison) | 120 | **0.055 ms** | 0.052 ms | 0.077 ms | 0.160 ms | 10,972.5 chunks/s (29.52 MiB/s logical) | 2,821 B | 151,552 B + 240 B = **151,792 B** |

- Companion journal overhead is a fixed **240 bytes per region file**.

### M7. `ChunkPersistence` Batch Async Save (`syncOnWrite=true`, 25 Dirty Chunks in 5 × 5 Batches)

| Metric | Value |
| :--- | :--- |
| Per-chunk save latency (incl. `serialize`) | n=25 \| avg=**33.152 ms** \| p50=32.569 ms \| p95=33.769 ms \| max=47.536 ms |
| Batch-level queue | `batchesSubmitted=5` \| `rejectedBatches=0` \| `activeBatches=0` \| `pendingBatches=0` \| `peakPendingBatches=4` |
| Chunk-level queue | `chunksSubmitted=25` \| `pendingChunks=0` \| `peakPendingChunks=25` \| `chunksCompleted=25` \| `chunksFailed=0` |
| Wall time / throughput | 833.7 ms (**30.0 chunks/s**) |
| Logical payload vs disk total | 3,125 B logical sum vs 110,832 B on disk (35.47× — dominated by 8 KB `.jmc` header + 4 KB sector padding on tiny synthetic chunks) |

---

## 3. Category 2 — Sustained Exploration Simulation (Headless, 3 Repeated Runs)

**What this simulates:** Linear travel along `+X` for `48` chunk steps (`renderDistance=4`, `unloadDistance=7`, ~40 ms per step, 1 edit per step, periodic `saveAllModifiedChunksAsync` every 8 steps, automatic unload saves, `syncOnWrite=true`).
**What this excludes:** OpenGL rendering, GPU buffer uploads, shaders, player physics, input, and audio.

### Per-Run Results

| Metric | Run 1 | Run 2 | Run 3 |
| :--- | ---: | ---: | ---: |
| Wall duration (s) | 15.40 | 16.06 | 20.02 |
| Edits / unloads (sim, final drain) | 13 / (396, 0) | 26 / (396, 0) | 27 / (396, 0) |
| Loaded (`maxDuringSim` / `loadedAfterDrain` / `loadedAfterUnload`) | 99 / 108 / 108 | 108 / 108 / 108 | 108 / 108 / 108 |
| Mesh **exec** `n` / avg / p50 / p95 / max (ms) | 964 / 16.86 / 14.67 / 32.12 / 60.23 | 1,159 / 16.25 / 13.60 / 33.90 / 49.33 | 1,178 / 15.69 / 13.19 / 35.51 / 52.75 |
| Mesh **end-to-end** `n` / avg / p50 / p95 / max (ms) | 942 / 217.39 / 148.02 / 505.68 / 548.98 | 937 / 141.85 / 79.82 / 387.12 / 440.22 | 952 / 124.26 / 77.97 / 322.55 / 360.35 |
| Mesh `attempts` / `published` / `retries` / `staleDiscards` | 964 / 605 / 322 / 359 | 1,159 / 703 / 366 / 456 | 1,178 / 706 / 361 / 472 |
| E2E outcomes (`pub` / `stale` / `cancel` / `fail`) | 605 / 337 / 0 / 0 | 703 / 234 / 0 / 0 | 706 / 246 / 0 / 0 |
| Save latency `n` / avg / p50 / p95 / max (ms) | 505 / 35.52 / 33.30 / 48.63 / 90.76 | 508 / 34.71 / 32.59 / 48.55 / 100.62 | 508 / 42.95 / 41.48 / 60.72 / 172.74 |
| Save batches (`submitted` / `rejected` / `peakPending`) | 198 / 0 / 155 | 99 / 0 / 55 | 87 / 0 / 42 |
| Save chunks (`submitted` / `peakPending` / `completed` / `failed`) | 505 / 379 / 505 / 0 | 508 / 411 / 508 / 0 | 508 / 425 / 508 / 0 |
| Save throughput (chunks/s) | 32.80 | 31.63 | 25.37 |
| Logical payload / disk total (`.jmc` + `.journal`) | 1,197,644 B / 1,754,048 B (4 + 4) | 1,204,386 B / 1,876,928 B (4 + 4) | 1,204,387 B / 1,938,368 B (4 + 4) |
| Heap `before` / `sampledPeak` / `after` / `delta` (MiB, GC-dep.) | 154.9 / 1,090.7 / 187.8 / +32.9 | 155.4 / 1,030.2 / 189.4 / +34.0 | 155.1 / 1,321.0 / 189.4 / +34.3 |

### 3-Run Variability Summary (min / avg / max of run-level values)

*(Run-level p50/p95 are summarized across the 3 runs, not pooled into a synthetic overall percentile.)*

| Metric | Min | Avg | Max |
| :--- | ---: | ---: | ---: |
| Wall duration (s) | 15.40 | 17.16 | 20.02 |
| Mesh **exec** avg (ms) | 15.69 | 16.27 | 16.86 |
| Mesh **exec** p50 (ms) | 13.19 | 13.82 | 14.67 |
| Mesh **exec** p95 (ms) | 32.12 | 33.84 | 35.51 |
| Mesh **end-to-end** avg (ms) | 124.26 | 161.17 | 217.39 |
| Mesh **end-to-end** p50 (ms) | 77.97 | 101.94 | 148.02 |
| Mesh **end-to-end** p95 (ms) | 322.55 | 405.12 | 505.68 |
| Mesh `attempts` | 964 | 1,100.3 | 1,178 |
| Mesh `retries` | 322 | 349.7 | 366 |
| Mesh `staleDiscards` | 359 | 429.0 | 472 |
| Save latency avg (ms) | 34.71 | 37.73 | 42.95 |
| Save latency p95 (ms) | 48.55 | 52.64 | 60.72 |
| Save throughput (chunks/s) | 25.37 | 29.93 | 32.80 |
| `peakPendingBatches` | 42 | 84.0 | 155 |
| `peakPendingChunks` | 379 | 405.0 | 425 |
| Heap `sampledPeak` (MiB, GC-dep.) | 1,030.2 | 1,147.3 | 1,321.0 |
| Heap `delta` (MiB, GC-dep.) | +32.9 | +33.8 | +34.3 |

---

## 4. Prioritized Engineering Findings (Not Implemented in PR 6)

Separating execution time from end-to-end latency clarified the picture significantly:

1. **Priority 1 — `ChunkSerializer.serialize()` CPU cost**
   - `23.8 ms` avg isolated (vs `9.4 ms` for `syncOnWrite=true` `RegionFile` writes), driving total per-chunk save latency to `34.7–43.0 ms` avg and pushing `peakPendingChunks` to **`379–425`** during 48 chunk steps.
   - Next experiment: profile `HashMap<Integer, Integer>` palette boxing and per-voxel `DataOutputStream` writes through `DeflaterOutputStream` before proposing any replacement.
2. **Priority 2 — Retained legacy arrays in `MeshData`**
   - **`1.30 MiB` (57.4%)** of each chunk mesh's `2.22 MiB` array payload sits in 12 legacy arrays excluded from `getTotalBytes()`, inflating sustained exploration heap peaks (`1.03–1.32 GiB` sampled peak).
3. **Priority 3 — Stale mesh rebuild churn & scheduling latency**
   - Actual `buildMesh()` execution averages **`15.7–16.9 ms`**, while end-to-end latency averages **`124.3–217.4 ms`** (p95 **`322.6–505.7 ms`**) — roughly **10×** execution time due to retries, worker contention, and scheduling delays.
   - **`359–472`** of **`964–1,178`** attempts (**37%–40%**) are discarded as stale during streaming.
4. **Priority 4 — `RegionFile` fsync barriers (`syncOnWrite=true`)**
   - `9.41 ms` avg (`106.1 chunks/s`) vs `0.055 ms` avg (`10,972.5 chunks/s`) without `force()`. Group-commit batching can reduce fsync count while preserving PR 5's journal commit durability boundary.
5. **Priority 5 — `ChunkNeighborhood` 3×3 snapshot allocation**
   - Exact `1.13 MiB` per build, averaging only **`0.54 ms`** isolated — well behind serializer, legacy arrays, stale rebuilds, and fsync barriers.
6. **Tracked concurrency caveats:** See [OWNERSHIP.md](OWNERSHIP.md) §4 (cross-thread snapshot-and-submit ordering, shutdown `RejectedExecutionException`, `saveToDisk` skipping `beginSave`, `flushDirtyChunks()` bypassing `ChunkMesher`).
