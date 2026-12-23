# Journal-MC PR 6 — Performance Baseline Report

Measured baseline for the Journal-MC voxel engine **as implemented after PR 5 (`e484142`)**, with zero behavioral or optimization changes. PR 6 adds only ownership documentation ([OWNERSHIP.md](OWNERSHIP.md)), decoupled optional instrumentation (`PipelineMetrics` / `EngineMetrics`), and the standalone headless benchmark runner (`EnginePerformanceBaseline.java`, run via `.\gradlew.bat perfBaseline`).

---

## 1. Environment & Test Conditions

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
| **Warmup / Iterations** | Micro warmup = `20`; snapshot = `200`, neighborhood = `100`, mesh = `100`, serialize = `100`, RegionFile sync = `60`, RegionFile nosync = `120` |
| **Disk Sync** | `syncOnWrite=true` (production default) and `syncOnWrite=false` (comparison only), explicitly labeled |
| **Command** | `.\gradlew.bat perfBaseline --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` |

> **Note on percentiles:** All `avg`, `p50`, `p95`, and `max` figures are computed from individual per-operation nanosecond timing samples collected inside `EnginePerformanceBaseline` — not from `EngineMetrics` moving averages.

---

## 2. Category 1 — Microbenchmarks

### M1. Memory Breakdown (Exact Array Payloads vs. Estimates)

Chunk `(71, 71)` generated with seed `20261223` inside a 3×3 loaded neighborhood.

| Measurement | Type | Bytes | Human |
| :--- | :--- | ---: | ---: |
| `Chunk.stateIds` (`short[65536]`) | **EXACT** | 131,072 | 128.00 KiB |
| `VoxelSnapshot` payload (1 chunk) | **EXACT** | 131,072 | 128.00 KiB |
| `ChunkNeighborhood` payload (9 chunks) | **EXACT** | 1,179,648 | 1.13 MiB |
| `MeshData` interleaved (`getTotalBytes()`) | **EXACT** | 993,656 | 970.37 KiB |
| — `solid` / `cutout` / `water` interleaved | **EXACT** | 939,600 / 54,056 / 0 | — |
| `MeshData` legacy arrays (12 retained, **excluded** from `getTotalBytes()`) | **EXACT** | 1,336,296 | 1,304.98 KiB |
| — `solid` / `cutout` / `water` legacy | **EXACT** | 1,263,600 / 72,696 / 0 | — |
| **Total `MeshData` array payload** | **EXACT** | **2,329,952** | **2,275.34 KiB** |
| Java array/object headers & alignment | **ESTIMATE** | ~16 B/obj + 8 B align | JVM-dependent; excluded from exact totals |

- **Key finding:** Retained legacy arrays make up **57.4%** of total `MeshData` array bytes and are invisible to `MeshData.getTotalBytes()`. Each cached chunk mesh for this terrain holds **~17.8×** as many array bytes as its source chunk (`2.22 MiB` vs `128 KiB`).

### M2. Snapshot & Neighborhood Capture Latency

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `Chunk.createSnapshot()` (1 × 128 KiB copy) | 200 | 0.109 ms | 0.039 ms | 0.088 ms | 4.968 ms |
| `ChunkNeighborhood.of()` (9 × 128 KiB copies) | 100 | 1.745 ms | 1.372 ms | 4.213 ms | 6.318 ms |

### M3. Isolated Mesh Generation Latency (Chunk `71,71`)

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `buildMesh(prebuilt neighborhood)` | 100 | 13.927 ms | 13.744 ms | 15.561 ms | 17.340 ms |
| `buildMesh(chunk, mgr)` (incl. 3×3 snapshot) | 100 | 14.341 ms | 14.162 ms | 15.994 ms | 17.467 ms |

- In isolation (no worker contention), neighborhood snapshot capture adds only **~0.4 ms (~3%)** to median mesh time; the polygonization/legacy-emission loop itself accounts for ~97% of `buildMesh` duration.

### M4. Meshing Retry & Stale Discard Under Concurrent Edits

30 synchronous `rebuildSingleMesh` calls while a background thread mutated chunk `(71, 71)` every ~1 ms:

| `syncCalls` | `published` | `retries` | `staleDiscards` | `syncToAsyncHandoffs` |
| ---: | ---: | ---: | ---: | ---: |
| 30 | 0 | 7 | 9 | 1 |

### M5. `ChunkSerializer` V3 Serialization (Chunk `71,71`)

| Operation | Samples | Avg | p50 | p95 | Max |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `ChunkSerializer.serialize(snapshot)` | 100 | **40.413 ms** | **35.796 ms** | **55.944 ms** | **128.065 ms** |

- Raw voxel payload: **131,072 B** → Serialized V3 payload: **2,821 B** (**46.46×** compression ratio).
- **Surprise bottleneck:** CPU-side serialization alone takes **2.6× longer** than a durable `syncOnWrite=true` `RegionFile.writeChunkData` call (40.4 ms vs 15.3 ms).

### M6. `RegionFile` Write Latency & Disk Overhead (PR 5 COW + JMCR V2 + Companion Journal)

| Mode | Samples | Avg | p50 | p95 | Max | Throughput | Logical Bytes/Chunk | Disk Files (`.jmc` + `.journal`) |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `syncOnWrite=true` (production) | 60 | **15.315 ms** | 11.929 ms | 13.167 ms | 206.821 ms | 65.2 chunks/s (179.68 KiB/s logical) | 2,821 B | 143,360 B + 240 B = **143,600 B** |
| `syncOnWrite=false` (comparison) | 120 | **0.424 ms** | 0.158 ms | 2.336 ms | 8.354 ms | 2,082.7 chunks/s (5.60 MiB/s logical) | 2,821 B | 151,552 B + 240 B = **151,792 B** |

- PR 5 companion journal overhead is a fixed **240 bytes per region file**.
- `syncOnWrite=true` is **~36× slower** per call than `syncOnWrite=false` because each write executes multiple `FileChannel.force()` barriers (payload, journal prepare, journal commit, primary header checkpoint, journal retire).

### M7. `ChunkPersistence` Batch Async Save (`syncOnWrite=true`, 25 Dirty Chunks, 5 × 5 Batches)

| Metric | Value |
| :--- | :--- |
| Per-chunk save latency (incl. `serialize`) | n=25 \| avg=**66.231 ms** \| p50=48.867 ms \| p95=127.661 ms \| max=202.045 ms |
| Task queue semantics | `submitted=5` \| `active=0` \| `pending=0` \| `peakPending=5` \| `saved=25` \| `failed=0` |
| Wall time / throughput | 1,672.8 ms (**14.9 chunks/s**) |
| Logical payload vs disk total | 3,125 B logical sum vs 110,832 B on disk (35.47× — dominated by fixed 8 KB `.jmc` header + 4 KB sector padding for tiny mostly-air synthetic chunks) |

---

## 3. Category 2 — Sustained Exploration Simulation (Headless)

**What this simulates:** Linear travel along `+X` for `48` chunk steps (`renderDistance=4`, `unloadDistance=7`, ~40 ms per step, 1 block edit per step, periodic `saveAllModifiedChunksAsync` every 8 steps, automatic unload saves, `syncOnWrite=true`).
**What this excludes:** OpenGL rendering, GPU buffer uploads, shaders, player physics, input, and audio.

| Metric | Value |
| :--- | :--- |
| Wall duration | 9.97 s (`edits=6`, `unloads=100`) |
| Loaded chunks | `end=108`, loop-sampled `max=89` *(workers finished publishing queued chunks during final drain)* |
| **Meshing** (`n=337`) | avg=**88.742 ms** \| p50=59.730 ms \| p95=**320.244 ms** \| max=**476.734 ms** |
| — Counters | `published=215` \| `retries=108` \| **`staleDiscards=122` (36.2% of builds discarded)** \| `syncHandoffs=0` |
| — Published interleaved bytes | 141,067,136 B (~134.5 MiB total published across the run) |
| **Persistence** (`n=208`) | avg=**77.233 ms** \| p50=50.299 ms \| p95=175.574 ms \| max=389.842 ms |
| — Queue semantics | `submitted=56` \| `pending=0` \| `active=0` \| **`peakPending=48`** \| `saved=208` \| `failed=0` |
| — Logical vs disk bytes | `logicalPayload=450,704 B` cumulative across 208 saves \| `diskTotal=443,328 B` across `4 .jmc` + `4 .jmc.journal` files (COW sector reuse bounded file size below cumulative logical writes) |
| **Heap (measured, GC-dependent)** | before=`155.1 MiB` \| sampledPeak=`415.7 MiB` \| after=`188.6 MiB` (`delta=+33.5 MiB`) |

---

## 4. Measured Bottlenecks & Future Optimization Opportunities

*(Documented for future work — **none** implemented in PR 6.)*

1. **`ChunkSerializer.serialize()` CPU cost (HIGH — #1 persistence bottleneck)**
   - Measured at **40.4 ms avg** per chunk (vs 15.3 ms for `syncOnWrite=true` disk I/O), capping single-threaded persistence at **~13–15 chunks/s** and pushing `peakPending` to **48** during just 48 chunk steps.
   - Likely causes to profile next: `HashMap<Integer, Integer>` boxing across 65,536 voxels and 65,536 individual `DataOutputStream.writeByte/writeShort` calls through `DeflaterOutputStream`.
2. **Retained legacy unindexed arrays in `MeshData` (HIGH — #1 memory bottleneck)**
   - **57.4%** of cached `MeshData` array memory (`1.30 MiB` of `2.22 MiB` per terrain chunk) sits in 12 legacy arrays not reported by `getTotalBytes()`.
3. **Wasted mesh rebuilds during streaming (HIGH — CPU & GC churn)**
   - Under sustained exploration, **122 of 337 mesh builds (36.2%) were discarded as stale** and **108 retried**, with p95 build latency rising from `15.6 ms` (isolated) to **`320.2 ms`**.
   - Coalescing neighbor-triggered rebuilds while a chunk's 4 neighbors are still streaming in would cut redundant work significantly.
4. **Per-chunk `FileChannel.force()` count under `syncOnWrite=true` (MEDIUM — I/O tail latency)**
   - `syncOnWrite=true` averages **15.3 ms** (max **206.8 ms**) vs **0.42 ms** without fsync. Group-commit batching (forcing multiple chunks per journal commit/header checkpoint) could raise throughput sharply without weakening PR 5's durability boundary.
5. **Per-build 3×3 `ChunkNeighborhood` snapshot allocation (LOW–MEDIUM)**
   - Copies **1.13 MiB** (`9 × 128 KiB`) per build, costing ~1.7 ms avg in isolation (~3% of isolated mesh time). Worth revisiting only after removing legacy mesh arrays and cutting stale rebuilds.
6. **Concurrency caveats documented in [OWNERSHIP.md](OWNERSHIP.md)**
   - Cross-thread save snapshot-and-submit ordering, shutdown `RejectedExecutionException` leaving versions stuck in `inFlightSaveVersions`, `saveToDisk` skipping `beginSave`, and `flushDirtyChunks()` bypassing `ChunkMesher`.
