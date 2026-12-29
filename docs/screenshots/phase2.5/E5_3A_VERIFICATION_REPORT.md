# Journal-MC — E5.3a Verification & Benchmark Reproducibility Report

- **Date:** 2026-12-29
- **Branch / Base Commit:** `main` at `cbf7a3f` (5 unpushed commits ahead of `origin/main`; zero E5.2/E5.3 commits made)
- **Hardware & Runtime:**
  - CPU: `13th Gen Intel(R) Core(TM) i5-13420H`
  - GPU: `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`OpenGL 3.3.0 NVIDIA 621.24`, headless mode for CPU tests)
  - JVM: `Java 26.0.1+8-34` (HotSpot 64-Bit Server VM)
  - Flags: `-ea "-Djava.library.path=.lwjgl/3.3.3+5/x64" -cp "build/install/mc-journal/lib/*"`

---

## 1. `[E2-13]` Independent Regression Investigation

- **Test:** `LargeScaleTerrainV3Test.testPerChunkGenerationPerformance` (`engine/src/com/mcjournal/test/LargeScaleTerrainV3Test.java:627–660`)
- **Workload:** 4 warmup chunks (`75..78, 75`) per version, then `5×5 = 25` timed chunks (`74..78, 74..78`) for V2 and V3.
- **Threshold (untouched):** `assert avgV3 < 40.0` ms/chunk.
- **5 back-to-back independent runs:**

| Run | Exit | V2 (ms/chunk) | V3 (ms/chunk) | `[E2-12]` V2 / V3 (ms) |
| :---: | :---: | :---: | :---: | :---: |
| 1 | `0` | `11.37` | **`5.70`** | `8.28 / 2.59` |
| 2 | `0` | `14.62` | **`8.37`** | `5.49 / 3.33` |
| 3 | `0` | `11.73` | **`5.32`** | `6.80 / 3.10` |
| 4 | `0` | `14.84` | **`5.23`** | `5.65 / 3.15` |
| 5 | `0` | `12.99` | **`5.87`** | `4.65 / 2.60` |

- **Median V3:** `5.70 ms/chunk` (range `5.23–8.37 ms/chunk`, ~`5–7.6×` below the `40.0 ms/chunk` bound).
- **Verdict:** The `41.5 ms/chunk` spike recorded during the `154s` Gradle-contended full suite (vs normal `83s` headless runtime) is **environmental CPU contention**, not a regression. Zero E5.3a code touches `world/`, `TerrainGenerator`, or `ChunkGenerator`.

---

## 2. Exhaustive `Chunk.dataVersion` Mutation-Path Audit

Inspected all 309 lines of `engine/src/com/mcjournal/Chunk.java` and searched the entire repository for `getRawStateIds(` / `getStateIds(`.

- `private final short[] stateIds` (`Chunk.java:90`) is strictly private.
- Constructors (`L100, L106, L116`) are the only unguarded writes.
- Public array getters (`Chunk.getStateIds()` `L151–155`, `Chunk.getBlocks()` `L162–165`, `VoxelSnapshot.stateIds()` `L74–76`) return defensive `Arrays.copyOf(...)` clones.
- Package-private `VoxelSnapshot.ownedStateIds()` (`L82–84`) is read-only (`ChunkNeighborhood`, `ChunkSerializer`).
- **Single post-construction write site:** `Chunk.setStateIdAtIndex(int, int)` (`L196–205`), executed under `synchronized (stateLock)`:
  ```java
  stateIds[index] = (short) stateId;
  dataVersion++;
  meshRevision.incrementAndGet();
  ```
- Both `Chunk.setStateId(x, y, z, id)` (`L180–185`) and `Chunk.setBlockState(x, y, z, state)` (`L214–217`) delegate directly to `setStateIdAtIndex(...)`.
- `Chunk.setDirty(true)` (`L282–283`) also increments `dataVersion`.
- **Verdict:** No post-construction voxel mutation (solid, air, leaves, water, fluid physics, player placement, or delta restore) can bypass `dataVersion++`.
- **Theoretical residual edge case:** `System.identityHashCode(chunk)` could theoretically collide across unload/reload if a new `Chunk` instance reused the same identity hash and `dataVersion`. Wiring the existing `PrecipitationSystem.invalidateChunk(cx, cz)` hook on unload during E5.3b closes even that theoretical case.

---

## 3. E5.3a Benchmark Reproducibility (`[E5-3A-07]`)

- **Methodology:** `E5PrecipitationTest.testWarmedUpCpuMicrobenchmark1600`:
  - `1,600` storm rain particles (`intensity = 1.0`, `wind = 2.2`, `dt = 0.016`), `64×64 = 4,096`-slot power-of-two occlusion ring cache (`CACHE_MASK = 63`, `131,072` bytes fixed) over a `5×5` loaded chunk region containing grass, stone roof porch, water pool, and leaf canopy.
  - Warmup: `2,000` frames (`camX = 8.0 + (i % 10) * 0.1`).
  - Timed: `200` frames (`camX = 8.0 + (r % 8) * 0.25`) measured individually with `System.nanoTime()` and anti-DCE `visibleCount` sink.
- **Note:** The log text in `E5PrecipitationTest` still prints `"53x53 cache"` from the pre-optimization revision; the actual cache size is `64×64` (`cacheBytes=131072`).

| Mode / Run | Median (`≤ 0.15 ms`) | p95 (`≤ 0.40 ms`) | p99 | Cache Bytes |
| :--- | :---: | :---: | :---: | :---: |
| Pre-optimization (`16`-col rolling, `53×53`, standalone) | `0.275 ms` | `0.979 ms` | `1.092 ms` | `53,371` |
| Post-optimization Standalone Run A (`task-992`) | **`0.062 ms`** | **`0.147 ms`** | `0.228 ms` | `131,072` |
| Post-optimization Standalone Run 1 (`task-1005`) | **`0.063 ms`** | **`0.141 ms`** | `0.256 ms` | `131,072` |
| Post-optimization Standalone Run 2 (`task-1005`) | **`0.061 ms`** | **`0.105 ms`** | `0.198 ms` | `131,072` |
| Post-optimization Standalone Run 3 (`task-1005`) | **`0.063 ms`** | **`0.132 ms`** | `0.224 ms` | `131,072` |
| Post-optimization Inside Contended `MasterTestSuite` (`154s`) | **`0.125 ms`** | **`0.312 ms`** | `0.646 ms` | `131,072` |

- **Verdict:** All 4 standalone runs reproduce tightly within **`0.061–0.063 ms` median** and **`0.105–0.147 ms` p95**. Even under full-suite CPU contention, both median (`0.125 ms`) and p95 (`0.312 ms`) remain comfortably inside budget.
