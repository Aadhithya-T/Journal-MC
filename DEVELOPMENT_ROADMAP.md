# Journal-MC — Complete Development Roadmap

> **Status:** Planning deliverable — awaiting explicit user review and approval before implementation.
> **Repository:** `Aadhithya-T/Journal-MC`
> **Permitted branch:** `main` **ONLY** (no feature branches, no worktrees, no branch switching).
> **Commit policy:** Commit each approved milestone separately on `main` only after explicit approval. Never push without explicit permission.
> **Execution order (strictly sequential — one active milestone at a time):**
> `E1 → V1 → E2 → V2 → E3 → V3 → E4 → V4 → E5 → E6`

---

## 1. Visual & Engineering Direction

### Official Visual Direction: **Organic Voxel Adventure**
- Preserve cubic block geometry and recognizable Minecraft-inspired voxel proportions; never round blocks or abandon voxel construction.
- Build richer, more expressive materials and textures while maintaining crisp block boundaries.
- Evolve trees toward a hybrid design: recognizable voxel structures combined with organic, irregular, species-specific silhouettes.
- Give each biome distinct vegetation and environmental personality.
- Preserve and refine existing Phase 2.5 systems (**M0–M8**) — never duplicate or replace them.

### Target Hardware Profile
All performance budgets and acceptance gates target an **HP Victus laptop**:
- **CPU:** Intel Core i5 (13th gen, 12 logical processors)
- **GPU:** NVIDIA GeForce RTX 4050 Laptop GPU
- **RAM:** 16 GB system RAM
- **Stack:** Java 21, LWJGL 3.3.3, OpenGL 3.3 Core Profile, JOML, Gradle 9.2.0

### Verified Repository Snapshot (Baseline for This Roadmap)
- **Current HEAD on `main`:** `82006b7` (`fix`), immediately following `05853a1` (`feat(phase2.5-m8): add bounded instanced ambient environmental particles`). Commit `82006b7` already lands the 30-file persistence/world-identity hardening and initial E1 work (legacy mesh array removal, immutable `ChunkManager`/`ChunkGenerator` snapshots, `flushDirtyChunks()` routing through `ChunkMesher`, `ChunkSerializer` V3 flat-LUT buffering, and `WorldIdentityAndPersistenceIntegrityTest.java`).
- **Working tree state prior to this planning pass:** clean on `main`.
- **Current test inventory:** 46 suites in `MasterTestSuite.java` (**41 headless** + **5 GLFW/OpenGL**).
- **Existing benchmarks & capture tools:**
  - `.\gradlew.bat --no-daemon --offline perfBaseline` (`EnginePerformanceBaseline.java`)
  - `.\gradlew.bat --no-daemon --offline headlessTest` / `fullTest`
  - `VisualCaptureHarness.java` (1280×720 deterministic offscreen OpenGL 3.3 captures on seed `20261223`, 6 canonical viewpoints)
  - `FastNoiseLiteBenchmark.java`
- **Note on existing docs:** `CURRENT_ARCHITECTURE.md` and `OWNERSHIP.md` predate M5–M8, `MaterialAtlasLoader`, `NoiseConfig`, and the staged changes on `main`; they will be updated at E6 (or targeted sections during E1/E4) to avoid misleading snapshots.

### Complexity Scale (No Fabricated Time Estimates)
- **S (Small):** Localized change across 1–3 files; low integration risk.
- **M (Medium):** Coordinated change across 4–8 files; moderate regression surface.
- **L (Large):** Cross-subsystem change across 8+ files or new data/asset contracts; high verification surface.
- **XL (Extra Large):** Repo-wide verification, profiling, and cross-platform validation.

---

## 2. Sequential Milestone Roadmap

---

### E1 — Engine: Chunk Ownership and Memory Efficiency
**Complexity:** S–M (core E1 changes already landed in `82006b7`; remaining work is closing E1's open caveats, serializer parity regression test, `OWNERSHIP.md` sync, and final sign-off)
**Dependencies:** None (first milestone).

1. **Current implementation & exact source files**
   - [Chunk.java](engine/src/com/mcjournal/Chunk.java) — `stateIds` (`short[65536]`, 128 KiB), `stateLock`, `dataVersion`, `persistedVersion`, `inFlightSaveVersions`, `meshRevision` (`AtomicLong`), `remeshRequested` (`AtomicBoolean`), defensive `VoxelSnapshot`.
   - [ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java) — owns `chunks`, `meshes`, `modifiedBlockStates`, `chunkStatuses`, `dirtyChunks`, `uploadQueue`, `chunkWorkers`. Commit `82006b7` makes `getAllChunks()`, `getAllMeshes()`, `getModifiedBlockStates()`, `getModifiedBlockStatesAsStringMap()`, and `getLoadedChunkPositions()` return unmodifiable snapshots and routes `flushDirtyChunks()` through `mesher.rebuildSingleMesh(pos, this)`.
   - [ChunkGenerator.java](engine/src/com/mcjournal/ChunkGenerator.java) — commit `82006b7` makes `getChunkDeltas()` return a deeply unmodifiable copy (outer + inner maps).
   - [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java) & [GreedySliceMesher.java](engine/src/com/mcjournal/GreedySliceMesher.java) — commit `82006b7` removes all 12 legacy unindexed arrays (`*Positions`, `*Normals`, `*Uvs`, `*Colors`). `MeshData.getTotalBytes()` now matches 100.0% of retained array bytes (`979,272 B` vs `2,296,224 B` before on chunk `(71,71)`).
   - [ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java) — atomic `MESHING` claim, chunk-identity check, revision check, retry/handoff loop.
   - [ChunkNeighborhood.java](engine/src/com/mcjournal/ChunkNeighborhood.java) — read-only 3×3 snapshot capture (`1.13 MiB`).
   - [ChunkSerializer.java](engine/src/com/mcjournal/ChunkSerializer.java) — commit `82006b7` replaces boxed `HashMap<Integer, Integer>` + per-voxel `DataOutputStream` calls with a flat `int[4096]` LUT (overflow `HashMap` for IDs ≥ 4096) and contiguous index `byte[]` before `DeflaterOutputStream`.
   - [DirtyChunkSet.java](engine/src/com/mcjournal/DirtyChunkSet.java), [ChunkUploadQueue.java](engine/src/com/mcjournal/ChunkUploadQueue.java).
2. **Existing functionality that must be preserved**
   - Interleaved stride-13 (52 B/vertex) indexed mesh layout (`solid`, `cutout`, `water`) consumed directly by `ChunkRenderer`.
   - `VoxelSnapshot` immutability and `beginSave`/`completeSave` version tracking.
   - Deterministic synchronous `flushDirtyChunks()` for `MutationAndGpuPipelineTest` and `VisualCaptureHarness`.
   - Bit-for-bit identical `ChunkSerializer` V3 output (and V1/V2 read compatibility).
3. **Identified weaknesses with source-level evidence**
   - **Shallow immutability (documented caveat):** `ChunkManager.getAllChunks()` returns `List.copyOf` of live mutable `Chunk` objects; `ChunkManager.getChunk()` returns a live `Chunk`; `MeshData` exposes `public final float[]`/`int[]` fields for zero-copy upload in `ChunkRenderer.java`.
   - **Mutable subsystem accessors:** `ChunkManager.getDirtyChunks()` and `ChunkManager.getUploadQueue()` expose live mutable internals (currently mutated directly by tests such as `BiomeAndSkyVisibilityTest.java`, `FiniteWorldIntegrationAndStabilityTest.java`, and `MutationAndGpuPipelineTest.java`).
   - **Lock ordering gap (`OWNERSHIP.md` §4.4):** `Chunk.setStateIdAtIndex` increments `meshRevision` immediately *after* exiting `synchronized (stateLock)`.
   - **Non-atomic 3×3 capture (`OWNERSHIP.md` §4.5):** `ChunkNeighborhood.of()` snapshots each of the 9 chunks separately.
   - **Open E1 verification gaps after `82006b7`:** no permanent automated test yet asserting byte-for-byte V3 serializer parity against the pre-LUT encoding (only payload size `2,821 B` and round-trip tests), and `OWNERSHIP.md` still reflects the pre-`82006b7` snapshot (e.g., still lists legacy arrays and `flushDirtyChunks()` bypass).
   - **No inter-quad vertex sharing:** every quad emits 4 unique vertices / 6 indices (note: do **not** add `meshoptimizer` here without measured benefit).
4. **Dependencies:** None. Unlocks V1 (reduced mesh memory footprint gives headroom for richer foliage) and E2 (clean `ChunkMesher` publication contract).
5. **Implementation task breakdown**
   - Review `82006b7`'s E1 changes against the acceptance gates (do not rewrite history or duplicate work already committed).
   - Add a focused permanent serializer V3 byte-for-byte parity regression check (empty, mixed, and seeded benchmark chunks) inside `ChunkSerializerRoundTripTest`.
   - Evaluate moving `meshRevision.incrementAndGet()` inside `synchronized (stateLock)` in `Chunk.setStateIdAtIndex` so `dataVersion` and `meshRevision` advance atomically together (small, low-risk fix addressing `OWNERSHIP.md` §4.4).
   - Decide whether to keep `ChunkManager.getChunk()`/`getAllChunks()`/`MeshData` arrays documented as read-by-convention or introduce narrow read-only query helpers where callers actually need them (avoid breaking `ChunkRenderer` zero-copy upload or broad test churn).
   - Update `OWNERSHIP.md` to accurately record the post-`82006b7` E1 ownership and persistence contracts and shallow-immutability boundaries.
6. **Required regression tests**
   - `ChunkMeshingTest`, `ChunkStreamingTest`, `MutationAndGpuPipelineTest`, `ChunkSnapshotAndPersistenceRaceTest`, `ChunkConcurrencyRegressionTest`, `ChunkLifecycleAndPersistenceStressTest`, `ChunkSerializerRoundTripTest`, `WorldIdentityAndPersistenceIntegrityTest`, full `headlessTest` + `fullTest`.
7. **Performance measurement requirements**
   - `perfBaseline` before/after comparison on identical seed (`20261223`), JVM, warmup, and iterations: `M1` exact `MeshData` bytes (`getTotalBytes()` = 100.0% of retained), `M3` `buildMesh()` latency, `M5` `ChunkSerializer.serialize()` latency + exact V3 payload bytes (`2,821 B`), and Category 2 heap `before`/`delta`/`sampledPeak`.
   - Distinguish **exact** array payload savings (`-1,316,952 B` = `-57.4%` on chunk `(71,71)`) from **theoretical** extrapolations (e.g., 500 meshes).
8. **Visual verification requirements:** Not required for E1 itself beyond verifying `fullTest` passes and spot-checking `VisualCaptureHarness` if requested (mesh geometry must be identical).
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e1--chunk-ownership-and-memory-efficiency).
10. **Risks & rollback**
    - **Risk:** Moving `meshRevision` inside `stateLock` has negligible contention (single atomic increment), but verify concurrency tests.
    - **Risk:** Attempting to deep-copy `MeshData` arrays on upload would regress frame-time and double transient memory — explicitly out of scope.
    - **Rollback:** Revert only the follow-up E1 closing commit on `main` (leaving `82006b7` untouched unless explicitly approved).

---

### V1 — Visuals: Vegetation Identity
**Complexity:** L
**Dependencies:** **E1** (legacy mesh arrays removed so denser foliage stays inside memory budget; clean `ChunkMesher`/`MeshData` accounting).

1. **Current implementation & exact source files**
   - [TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java) — `TreeType` enum (`OAK`, `BIRCH`, `DARK_OAK`, `SPRUCE`), `pickTreeType()` (lines 336–359), `plantTree()` (lines 361–490), `setCanopyDisc()`, `setCanopyCross()`, `setCanopyDisc2x2()`, grass/flower scatter (lines 285–297).
   - [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java) — `buildLeafBlock()`, `buildCrossFoliage()`, `addFoliageQuad()`, `packFoliageChannel(speciesIdx, skyVis)` (indices `0..5`).
   - [ChunkNeighborhood.java](engine/src/com/mcjournal/ChunkNeighborhood.java) — `computeLeafCornerAO()`, `computeLeafWindWeight()`.
   - [SkyVisibilityCalculator.java](engine/src/com/mcjournal/SkyVisibilityCalculator.java) — `LEAF_VERTICAL_DROP = 2`, `sampleVertexCornerNormalized()`.
   - [Blocks.java](engine/src/com/mcjournal/block/Blocks.java) & [BlockType.java](engine/src/com/mcjournal/block/BlockType.java) — 4 log/leaf pairs + `TALL_GRASS`, `POPPY`, `DANDELION`.
   - [Biome.java](engine/src/com/mcjournal/world/biome/Biome.java) & [BiomeRegistry.java](engine/src/com/mcjournal/world/biome/BiomeRegistry.java) — scalar `treeDensity` and `foliageDensity` only.
   - [chunk_vertex.glsl](engine/resources/shaders/chunk_vertex.glsl), [chunk_fragment.glsl](engine/resources/shaders/chunk_fragment.glsl), [shadow_vertex.glsl](engine/resources/shaders/shadow_vertex.glsl) — M5 wind sway + species translucency + M6 wind-synced shadows + M7 sky visibility.
   - Existing tests: [TreeFoliageAndNewTreesTest.java](engine/src/com/mcjournal/test/TreeFoliageAndNewTreesTest.java), [BiomeAndSkyVisibilityTest.java](engine/src/com/mcjournal/test/BiomeAndSkyVisibilityTest.java), [ShadowMappingTest.java](engine/src/com/mcjournal/test/ShadowMappingTest.java).
2. **Existing functionality that must be preserved**
   - Strictly cubic voxel geometry (no rounded meshes/billboard trees).
   - M5 wind sway synchronization between `chunk_vertex.glsl` and `shadow_vertex.glsl` (zero shadow detachment).
   - M5 canopy corner AO and species-indexed packing (`speciesIdx * 2.0f + skyVis` in `aColor.g`).
   - Partial edge chunk isolation (`maxLx`/`maxLz` strictly remain Air outside world bounds).
   - Deterministic seeded generation (thread-safe, order-independent across worker threads).
   - `BlockStateRegistry` backward compatibility for existing saved worlds.
3. **Identified weaknesses with source-level evidence**
   - **Chunk-border canopy shearing (`TerrainGenerator.java:492-540`):** `setCanopyDisc`, `setCanopyCross`, `setCanopyDisc2x2` silently drop any leaf outside `[0..maxLx-1, 0..maxLz-1]`, slicing canopies flat along chunk seams.
   - **Rigid symmetric silhouettes (`TerrainGenerator.java:380-490`):** fixed discs/crosses produce uniform lollipop/cone silhouettes without organic crown breaks, side-branch variation, or natural leaning trunks.
   - **Mixed/arbitrary species selection (`TerrainGenerator.java:336-359`):** `pickTreeType()` uses hardcoded `"mountains"`/`"forest"` string checks and puts `SPRUCE` (20%) and `DARK_OAK` (10%) inside Plains, diluting biome identity.
   - **Vertical-only branch logs (`TerrainGenerator.java:411-422`):** Dark Oak side branch logs write `ID_DARK_OAK_LOG` (default `axis=y`) instead of setting `Axis.X`/`Axis.Z`.
   - **Crude tree placement (`TerrainGenerator.java:310-325`):** only 1–2 fixed hash slots per chunk (`seedHash % 3 <= 1`), creating repetitive spacing with no groves/clearings or minimum spacing checks.
   - **Limited ground vegetation:** only `TALL_GRASS`, `POPPY`, `DANDELION`; no ferns, bushes, or shrub clusters.
   - **Cutout cost awareness:** every exposed leaf face generates 4 verts / 6 indices (alpha-tested, double-sided disabled only for solid). Denser crowns directly raise cutout vertex count and shadow-pass cost.
4. **Dependencies:** **E1** (mesh memory budget). Note: keep tree species definitions extensible so **V3** can bind new biomes without rewriting tree builders.
5. **Implementation task breakdown**
   - Extract deterministic tree/vegetation builders out of `TerrainGenerator` into a dedicated pure-worldgen package (e.g., `com.mcjournal.world.vegetation`) without changing `TerrainGenerator`'s public API unnecessarily.
   - Implement **cross-chunk deterministic placement** (querying neighbor chunk tree anchor points in a bounded 3×3 cell search, clipping deterministically to the target chunk — matching the exact order-independent pattern already used by `StructurePlacementManager`!) so canopies never shear flat at chunk borders.
   - Redesign silhouettes for existing 4 species (`OAK`, `BIRCH`, `SPRUCE`, `DARK_OAK`) as recognizable voxel trees with organic, irregular, seed-varied canopies, varied heights, subtle branching, and properly oriented `Axis.X`/`Axis.Z` branch logs.
   - Add biome-weighted species selection (data-driven weights or clean table keyed by biome ID) so Plains, Forest, and Mountains have unmistakable silhouettes (keeping `BiomeRegistry` free of rendering imports).
   - Tune organic grove/clearing density noise and minimum trunk spacing (avoiding overlapping trunks and player-spawn blockage).
   - Keep `packFoliageChannel(speciesIdx, skyVis)` compatible with `chunk_vertex.glsl` / `shadow_vertex.glsl` / `chunk_fragment.glsl` (verify species count margin if adding any new species/plants).
   - Verify no new `BlockType` legacy IDs conflict with existing saved chunks (defer major new block textures/slots to **V2**).
6. **Required regression tests**
   - `TreeFoliageAndNewTreesTest` (updated for new organic invariants + cross-chunk continuity & order-independence).
   - `FiniteTerrainGenerationTest` (determinism, concurrent-vs-sequential bit-for-bit parity, partial edge chunk isolation).
   - `ShadowMappingTest`, `BiomeAndSkyVisibilityTest`, `NewBlocksWorldGenTest`, `PersistenceRoundTripTest`.
   - New assertions verifying: zero sheared canopies across chunk borders, proper `Axis` orientation on branch logs, no trunk overlap at spawn (`SpawnLocator` clearance), and zero out-of-bounds leaf writes in partial chunks `(156, 156)`.
7. **Performance measurement requirements**
   - Compare `perfBaseline` against E1: `M1` cutout bytes (must stay bounded — avoid runaway canopy bloat), `M3` `buildMesh()` latency, terrain gen ms/chunk, and `VisualCaptureHarness` average frame time + `shadowPass` CPU ms on HP Victus.
   - Explicitly record cutout vertex/index delta per forest chunk.
8. **Visual verification requirements**
   - `VisualCaptureHarness` before/after on seed `20261223`, identical viewpoints/time/settings, covering Plains, Forest, Mountains, canopy undersides (AO), sunset/backlight (M5 translucency), and cast shadows (M6 wind sync).
   - Confirm no flat-sheared chunk-border canopies, no floating leaves, no random voxel noise, and preserved cubic voxel style.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#v1--vegetation-identity).
10. **Risks & rollback**
    - **Risk:** Cross-chunk tree anchor lookup multiplies height/soil probes per chunk → bound to 3×3 chunk grid and cache column ground heights locally per `generateChunk`.
    - **Risk:** Larger/denser canopies spike cutout overdraw and shadow depth pass cost on RTX 4050 Laptop → cap canopy radius/density and compare `VisualCaptureHarness` frame times against E1.
    - **Risk:** Changes alter terrain tree voxels on existing `generationVersion = 1` worlds for newly generated chunks → explicitly document whether V1 updates default placement or gates behind a config/version toggle if exact v1 seed parity is required by `FastNoiseLiteIntegrationTest`! (Critical pre-implementation check: inspect `FastNoiseLiteIntegrationTest` SHA-256 baseline before editing `TerrainGenerator`.)
    - **Rollback:** Revert V1 worldgen package and call sites on `main`.

---

### E2 — Engine: Mesh Scheduling
**Complexity:** M–L
**Dependencies:** **E1** (unified `ChunkMesher` contract, `flushDirtyChunks()` routing) and **V1** (realistic post-V1 foliage meshing costs measured so scheduling targets actual workload).

1. **Current implementation & exact source files**
   - [ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java) — `meshChunk()`, `rebuildSingleMesh()`, `rebuildNeighborIfLoaded()`, `scheduleMeshRebuild()`, `buildAndPublishMesh()`.
   - [ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java) — `updatePlayerPosition()` (lines 188–273), `processDirtyChunks()`, `flushDirtyChunks()`, `applyModifiedWorldBlockStates()` (line 558), `workerExecutor` (`FixedThreadPool`, FIFO queue).
   - [ChunkStreamer.java](engine/src/com/mcjournal/ChunkStreamer.java) — `computePriority()`, `createPriorityQueue()`, spiral offsets.
   - [DirtyChunkSet.java](engine/src/com/mcjournal/DirtyChunkSet.java) — deduplication + boundary/diagonal marking.
   - [PipelineMetrics.java](engine/src/com/mcjournal/PipelineMetrics.java) & [EngineMetrics.java](engine/src/com/mcjournal/client/EngineMetrics.java).
2. **Existing functionality that must be preserved**
   - Zero stale mesh publication (`chunks.get(pos) == chunk`, `status == MESHING`, `meshRevision == capturedRev`, `!isRemeshRequested()`).
   - Zero resurrection of unloading/cancelled/replaced chunks.
   - Neighbor boundary AO, water wall suppression, and M7 sky-visibility symmetry (`PAD = 8`).
   - Deterministic synchronous `flushDirtyChunks()` for tests and `VisualCaptureHarness`.
3. **Identified weaknesses with source-level evidence**
   - **High stale discard rate (`perfBaseline`):** `369–429` stale discards out of `817–1,100` attempts (**37%–49%** wasted mesh builds) during sustained `+X` travel, pushing end-to-end mesh latency to `123–421 ms` (10×+ actual build time!).
   - **Eager neighbor rebuild cascade (`ChunkManager.java:242-249`):** every newly generated chunk unconditionally triggers `rebuildNeighborIfLoaded()` on all 4 cardinal neighbors even when those neighbors are still generating or will immediately receive another adjacent chunk.
   - **Premature initial mesh (`ChunkManager.java:240`):** `mesher.meshChunk(pos, this)` executes immediately after publishing a chunk inside the generation task, before adjacent chunks finish generating (producing water-wall / missing-AO transient meshes that must immediately be rebuilt).
   - **Unprioritized FIFO worker queue:** `ChunkStreamer.createPriorityQueue()` sorts generation submissions once per tick, but `chunkWorkers` is a plain FIFO `Executors.newFixedThreadPool`, so newly queued distant chunks or stale retries can delay chunks immediately in front of the player.
   - **Test-named API in production (`ChunkMesher.java:96`):** `rebuildSingleMesh()` calls `world.getWorkerExecutorForTest()`.
   - **Main-thread load loop (`ChunkManager.java:558`):** `applyModifiedWorldBlockStates()` calls `rebuildSingleMesh()` synchronously for every dirty chunk in the delta batch.
4. **Dependencies:** **E1** and **V1**. Unlocks **E3** (lower CPU contention and cleaner queue behavior before tuning streaming & persistence throughput).
5. **Implementation task breakdown**
   - Replace eager per-chunk neighbor `rebuildNeighborIfLoaded` bursts with **coalesced neighbor/dirty scheduling** (re-marking loaded neighbors in `DirtyChunkSet` or a bounded coalesced set drained once per tick/frame in `processDirtyChunks()`).
   - Avoid meshing brand-new chunks multiple times while their immediate neighbor wave is actively generating, while still ensuring visible chunks never stall indefinitely waiting on an edge/distant neighbor.
   - Introduce clean executor access on `ChunkManager` (stop calling `getWorkerExecutorForTest()` from `ChunkMesher`).
   - Evaluate priority scheduling or separate generation vs remesh prioritization **only after measuring** queue wait time vs worker utilization (do **not** blindly increase thread counts!).
   - Profile whether `applyModifiedWorldBlockStates()` needs coalesced dirty marking during world load or stays synchronous (ensure `WorldSession.enterWorld` behavior remains deterministic).
   - Extend `PipelineMetrics` / `EnginePerformanceBaseline` only if needed to record queue wait time, arrival rate, drain rate, and worker utilization accurately.
6. **Required regression tests**
   - `ChunkConcurrencyRegressionTest` (all A1–A2, B1–B6), `ChunkLifecycleAndPersistenceStressTest` (PR4 A1–A3, C1), `MutationAndGpuPipelineTest`, `BiomeAndSkyVisibilityTest` (boundary symmetry), `FiniteChunkSystemTest`, `fullTest`.
   - New targeted test verifying coalescing reduces redundant rebuilds on a 3×3 burst without leaving any stale boundary face or unmeshed chunk after drain.
7. **Performance measurement requirements**
   - `perfBaseline` before/after comparison on seed `20261223`:
     - Stale mesh discard rate (target: substantial reduction from baseline ~37%–49%).
     - `mesh exec` vs `mesh end-to-end` avg/p50/p95.
     - Total mesh attempts per 48-step sustained run.
     - Queue arrival rate, drain rate, and worker utilization.
8. **Visual verification requirements:** Spot-check `VisualCaptureHarness` across viewpoints to confirm zero missing neighbor faces, zero water boundary walls, and zero AO/sky-visibility seams after streaming settles.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e2--mesh-scheduling).
10. **Risks & rollback**
    - **Risk:** Over-aggressive deferring delays terrain pop-in or deadlocks edge chunks → enforce bounded defer / immediate fallback when a neighbor is out-of-world or beyond render distance.
    - **Risk:** Changing `applyModifiedWorldBlockStates()` to async could break tests asserting immediate mesh availability → keep synchronous flush option explicit.
    - **Rollback:** Revert coalescing policy in `ChunkManager`/`ChunkMesher` while keeping E1 publication guards intact.

---

### V2 — Visuals: Block Identity
**Complexity:** L
**Dependencies:** **V1** (finalized vegetation/bark/leaf roster), **E2** (stable mesh rebuild pipeline so visual material iteration doesn't contend with scheduling changes).

1. **Current implementation & exact source files**
   - [TextureAtlas.java](engine/src/com/mcjournal/client/TextureAtlas.java) — `8×8` atlas (`512×512`, `GL_SRGB8_ALPHA8`, `64×64` tiles, `GL_NEAREST_MIPMAP_LINEAR` / `GL_NEAREST`, 8× anisotropy, `0.5/512.0` inset epsilon).
   - [ProceduralTextureGenerator.java](engine/src/com/mcjournal/client/ProceduralTextureGenerator.java) — generates ~25 populated slots procedurally (1,302 lines).
   - [MaterialAtlasLoader.java](engine/src/com/mcjournal/client/MaterialAtlasLoader.java) — optional PNG albedo override loader via `STBImage` (`-Dmcjournal.materialOverrides`), currently mapped to **only 6 slots** (`0, 1, 2, 3, 7, 8`).
   - [Blocks.java](engine/src/com/mcjournal/block/Blocks.java) & [BlockType.java](engine/src/com/mcjournal/block/BlockType.java) — 22 blocks (incl. `AIR`); slot mapping via hardcoded `switch (legacyId)`.
   - [GreedySliceMesher.java](engine/src/com/mcjournal/GreedySliceMesher.java) & [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java) — `getTileBounds(slot)`, `fract(vUV)` + `textureGrad`.
   - [chunk_fragment.glsl](engine/resources/shaders/chunk_fragment.glsl) — M3 subtle world-space low-frequency tonal variation (`uM3SurfaceVariation`), M7 biome tint lookup.
   - Existing tests: [MaterialAtlasLoaderTest.java](engine/src/com/mcjournal/test/MaterialAtlasLoaderTest.java), [StoneAndCobblestoneRedesignTest.java](engine/src/com/mcjournal/test/StoneAndCobblestoneRedesignTest.java), [BlockSystemTest.java](engine/src/com/mcjournal/test/BlockSystemTest.java), [BlockStateRoundTripTest.java](engine/src/com/mcjournal/test/BlockStateRoundTripTest.java).
2. **Existing functionality that must be preserved**
   - Crisp cubic block boundaries and `GL_NEAREST` pixel-art readability with mipmap seam protection (`textureGrad` + `0.5/512.0` UV epsilon).
   - Existing 52-byte vertex layout and single-atlas draw path unless explicitly measured and justified.
   - `ProceduralTextureGenerator` default fallback (missing/invalid overrides never crash or render black tiles).
   - Existing `BlockState` serialized names and `legacyId` values (strict save compatibility with existing `.jmc` regions).
   - `uM3SurfaceVariation` and M7 biome tinting compatibility (grass/foliage neutral base tones must respond naturally to multiplicative `BiomeVisualPalette` tints).
3. **Identified weaknesses with source-level evidence**
   - **Incomplete override mapping (`MaterialAtlasLoader.java:36-45`):** only 6 of ~25 active atlas slots are wired in `DEFAULT_SLOT_FILES` (`grass_top`, `grass_side`, `dirt`, `stone`, `oak_log_side`, `oak_log_top`).
   - **Missing distinct Birch Log top texture (`BlockType.java:108`):** Birch Log (`legacyId=11`) reuses Oak Log Top (slot `8`).
   - **Coarse material cohesion across existing blocks:** Grass, Dirt, Stone, Cobblestone, Sand, Gravel, Andesite, Diorite, Bedrock, 4 Logs, 4 Leaves, Tall Grass, Poppy, Dandelion, and Water were authored iteratively across separate PRs and vary in contrast/palette cohesion.
   - **Hardcoded legacy ID switches (`BlockType.java:62-68, 105-210`):** `isLeaves()`, `isLog()`, `getTextureSlot()`, `getDisplayFaceTile()`, and `getDrop()` scatter magic byte IDs across `BlockType.java`.
   - **No PBR/normal/roughness maps in current shader:** single `uAtlas` sampler (keep albedo-only unless explicitly approved to expand shader/memory scope for HP Victus).
4. **Dependencies:** **V1** (know final bark/leaf/plant roster) and **E2**. Coordinates tightly with **E5** (atlas/resource loading stays simple so E5 can cleanly own lifecycle later without rewriting V2).
5. **Implementation task breakdown**
   - Harmonize the color palette, value hierarchy, pixel-art grain, and contrast across **all existing active blocks** (Grass Top/Side, Dirt, Stone, Cobblestone, Sand, Gravel, Andesite, Diorite, Bedrock, Oak/Birch/Spruce/Dark Oak Logs + Tops, 4 Leaves, Tall Grass, Poppy, Dandelion), calibrated for `GL_SRGB8_ALPHA8` + M3 variation + M7 biome tints + Reinhard tone mapping (`W=1.8`).
   - Give Birch Log its own dedicated top ring atlas slot (using one of the unused slots in the `8×8` atlas — zero grid resize needed!).
   - Expand `MaterialAtlasLoader.DEFAULT_SLOT_FILES` to cover all active tile slots cleanly (preserving `ProceduralTextureGenerator` fallback for every slot).
   - Keep `StoneAndCobblestoneRedesignTest` and `TreeFoliageAndNewTreesTest` either satisfied or deliberately updated with documented justification if tile invariants evolve.
   - Ensure `FirstPersonHandRenderer` and HUD hotbar icons read matching slots automatically via `getDisplayFaceTile()`.
   - Verify UV tiling, greedy-quad seams, and mipmap bleeding across all 6 faces at close, mid, and distant ranges.
6. **Required regression tests**
   - `MaterialAtlasLoaderTest`, `StoneAndCobblestoneRedesignTest`, `TreeFoliageAndNewTreesTest`, `BlockSystemTest`, `BlockStateRoundTripTest`, `ChunkMeshingTest`, `fullTest`.
7. **Performance measurement requirements**
   - Zero regression in draw calls, vertex size (still 52 B), or atlas VRAM (`512×512×4 = 1 MiB` uncompressed RGBA + mipmaps ≈ `1.33 MiB`) unless atlas resolution is deliberately increased (must be justified and benchmarked on HP Victus).
   - Confirm `TextureAtlas.init()` load time stays fast and deterministic.
8. **Visual verification requirements**
   - `VisualCaptureHarness` before/after on seed `20261223`, plus close-up material showcase across Grass/Dirt/Stone/Wood/Leaves/Water transitions, checking mipmap crispness, greedy-quad tiling seam freedom, and M7 biome tint neutrality.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#v2--block-identity).
10. **Risks & rollback**
    - **Risk:** Over-saturated grass/leaf albedo multiplies harshly with M7 biome tints and Reinhard exposure → verify in Plains, Forest, Mountains, and Desert viewpoints.
    - **Risk:** High-contrast stone/dirt noise shimmers at distance under `GL_NEAREST_MIPMAP_LINEAR` → inspect distant ridge/cliff captures.
    - **Rollback:** Revert tile generator / slot edits; `ProceduralTextureGenerator` remains zero-dependency fallback.

---

### E3 — Engine: Chunk Streaming Stability
**Complexity:** L
**Dependencies:** **E2** (coalesced mesh scheduling) and **V2** (atlas/block stability).

1. **Current implementation & exact source files**
   - [ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java) — `updatePlayerPosition()`, `chunkWorkers` (`Executors.newFixedThreadPool`), `processGpuUploads()`, `processGpuUnloads()`, `confirmGpuUnloaded()`.
   - [ChunkStreamer.java](engine/src/com/mcjournal/ChunkStreamer.java) — spiral offsets, `computePriority()`, `computeChunksToUnload()`, `UNLOAD_PADDING = 3`.
   - [ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java) — single-threaded FIFO `ChunkPersistence-Worker`, `saveAllDirtyAsync()`, `saveToDiskAsync()`, `shutdownAndFlush()`.
   - [RegionFile.java](engine/src/com/mcjournal/RegionFile.java) — `syncOnWrite = true`, 6-step journaled COW commit (`8.90–9.41 ms/chunk` vs `0.056 ms` without `force()`).
   - [ChunkUploadQueue.java](engine/src/com/mcjournal/ChunkUploadQueue.java) — `DEFAULT_MAX_UPLOADS_PER_FRAME = 8`, `DEFAULT_MAX_BYTES_PER_FRAME = 4 MiB`.
   - [EnginePerformanceBaseline.java](engine/src/com/mcjournal/test/EnginePerformanceBaseline.java).
2. **Existing functionality that must be preserved**
   - Full PR 5 crash-recovery durability boundary (`RegionFile` companion journal commit before primary `.jmc` header checkpoint).
   - Strict `beginSave`/`completeSave` version acknowledgement and rollback on rejection.
   - Controlled shutdown draining all accepted saves without silent abandonment.
   - Strict finite-world bounds filtering (`[0..156]` on `2500×2500×256`).
   - Budgeted per-frame GPU upload/unload limits preventing frame-time spikes.
3. **Identified weaknesses with source-level evidence**
   - **Single-chunk `fsync` bottleneck (`perfBaseline`):** after E1's `ChunkSerializer` speedup (`24.0 ms → 1.9–3.8 ms`), `RegionFile.writeChunkData(syncOnWrite=true)` (`8.90–9.41 ms/chunk`) dominates save latency (~70–78%), pushing `peakPendingChunks` to `106–324` during 48-step sustained linear travel.
   - **Cross-thread snapshot-and-submit ordering caveat (`OWNERSHIP.md` §4.1):** concurrent saves from two different caller threads (e.g., periodic `saveAllDirtyAsync` vs `confirmGpuUnloaded` → `saveToDiskAsync`) can race between `createSnapshot()` and `saveExecutor.execute(...)`, allowing `v1` to run after `v2` and overwrite newer disk state.
   - **Unbounded `chunkWorkers` queue:** `Executors.newFixedThreadPool` uses an unbounded queue, losing `ChunkStreamer.createPriorityQueue()` priority ordering once tasks are submitted; rapid directional reversals enqueue superseded work.
   - **Upload/unload backpressure:** `ChunkUploadQueue.queueUnload()` does not deduplicate repeated unload positions if `updatePlayerPosition()` fires while a chunk is already in `pendingMeshUnloads` (only `pendingMeshUploads` is deduplicated via `pendingUploadPositions`).
   - **Memory pressure during bursts:** pending `VoxelSnapshot` payloads (`128 KiB` each) accumulate when `peakPendingChunks` climbs (e.g., `324 × 128 KiB ≈ 40.5 MiB` exact voxel payloads alone during a short 48-step burst).
4. **Dependencies:** **E2** (mesh scheduling) and **V2**. Unlocks **V3** (new biomes/rivers generate cleanly under sustained exploration) and **E4** (ordering fix feeds directly into world reliability).
5. **Implementation task breakdown**
   - Fix cross-thread snapshot-and-submit ordering (`OWNERSHIP.md` §4.1): serialize snapshot capture + `beginSave` + enqueue under a single ordering point (or compare-and-skip older versions on `ChunkPersistence-Worker` before writing to `RegionFile` so an older snapshot can **never** overwrite a newer committed version!).
   - Deduplicate `pendingMeshUnloads` in `ChunkUploadQueue` (matching `pendingUploadPositions`).
   - Evaluate bounded/cancellable priority queue for `chunkWorkers` so chunks nearest/ahead of the player stay prioritized and stale queued generation work drops cleanly on rapid direction reversals.
   - Measure and design **safe batched/group-commit journaling** (or deferred periodic `sync` ONLY if PR 5 crash-recovery invariants remain strictly proven by `RegionJournalRecoveryTest`!). **Hard rule:** do not sacrifice durability merely to inflate chunks/s. If group-commit complicates recovery risk excessively, keep per-write durability and apply safe backpressure/throttling to periodic saves instead.
   - Audit periodic autosave/unload save admission so pending queue depth stays bounded under sustained movement on HP Victus (16 GB RAM).
6. **Required regression tests**
   - `ChunkLifecycleAndPersistenceStressTest` (including PR4.C1 overlap), `RegionJournalRecoveryTest`, `RegionFileRobustnessTest`, `ChunkSnapshotAndPersistenceRaceTest`, `WorldIdentityAndPersistenceIntegrityTest`, `ChunkStreamingTest`, `FiniteWorldIntegrationAndStabilityTest`, `fullTest`.
   - New deterministic stress test verifying: (a) cross-thread `v1`/`v2` concurrent save submissions never overwrite `v2` with `v1` on disk; (b) `pendingMeshUnloads` deduplication; (c) sustained multi-direction exploration with bounded queue depth and flat post-GC heap delta.
7. **Performance measurement requirements**
   - `perfBaseline` (all 3 sustained runs + micro M6/M7) comparing before/after: `save latency avg/p95`, `save throughput (chunks/s)`, `peakPendingBatches`, `peakPendingChunks`, `heap sampledPeak`, `heap delta`, and `wall (s)`.
   - Longer sustained exploration soak (e.g., 200+ chunk steps across back-and-forth turns, including `renderDistance=8` and `renderDistance=12` representative of HP Victus gameplay).
8. **Visual verification requirements:** Spot-check rapid movement / turn-around streaming has no permanent holes, stuck `UNLOAD_QUEUED` chunks, or frame-time stalls from GPU uploads.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e3--chunk-streaming-stability).
10. **Risks & rollback**
    - **Risk:** Group-commit journal changes could break crash-recovery semantics → keep PR 5 `RegionJournalRecoveryTest` as a hard gate; reject/defer group-commit if any single crash-point test weakens.
    - **Risk:** Over-tightening queue bounds could drop dirty unload saves → never drop dirty saves; apply backpressure or defer non-critical periodic saves while preserving unload/shutdown saves.
    - **Rollback:** Revert streaming queue / persistence batching independently without touching E1/E2 invariants.

---

### V3 — Visuals: Terrain and Biomes
**Complexity:** L
**Dependencies:** **V1** (organic vegetation builders), **V2** (harmonized block identity), **E3** (stable streaming under richer terrain generation).

1. **Current implementation & exact source files**
   - [TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java) — `computeHeight()`, `generateChunk()`, river formula (lines 167–185), natural boundary shaping (lines 187–200), mineral veins (lines 240–255), shoreline/peak rules.
   - [BiomeRegistry.java](engine/src/com/mcjournal/world/biome/BiomeRegistry.java) — 5 of `MAX_BIOMES = 10` registered (`plains`, `forest`, `mountains`, `desert`, `ocean`).
   - [Biome.java](engine/src/com/mcjournal/world/biome/Biome.java) — immutable biome builder.
   - [BiomeSampler.java](engine/src/com/mcjournal/world/biome/BiomeSampler.java) & [ClimateSampler.java](engine/src/com/mcjournal/world/biome/ClimateSampler.java) — 2-octave climate noise (`temperature`, `moisture`, `continentalness`), inverse-distance squared blending.
   - [BiomeVisualPalette.java](engine/src/com/mcjournal/client/BiomeVisualPalette.java) — M7 tints for the 5 existing biomes (falls back to `NEUTRAL` for unknown IDs).
   - [TerrainModifierPipeline.java](engine/src/com/mcjournal/world/terrain/TerrainModifierPipeline.java) & [PlateauModifier.java](engine/src/com/mcjournal/world/terrain/PlateauModifier.java).
   - [WorldConfiguration.java](engine/src/com/mcjournal/world/WorldConfiguration.java) & [NoiseConfig.java](engine/src/com/mcjournal/noise/NoiseConfig.java).
   - [StructurePlacementManager.java](engine/src/com/mcjournal/world/structure/StructurePlacementManager.java) (framework ready, empty production registry).
   - Existing tests: [FiniteTerrainGenerationTest.java](engine/src/com/mcjournal/test/FiniteTerrainGenerationTest.java), [TerrainGenerationTest.java](engine/src/com/mcjournal/test/TerrainGenerationTest.java), [FastNoiseLiteIntegrationTest.java](engine/src/com/mcjournal/test/FastNoiseLiteIntegrationTest.java), [FiniteStructureGenerationTest.java](engine/src/com/mcjournal/test/FiniteStructureGenerationTest.java).
2. **Existing functionality that must be preserved**
   - Finite `2500×2500×256` world bounds, natural perimeter shaping (`edgeDist <= 200`), and strict partial-edge isolation at chunk `156`.
   - Deterministic, order-independent, thread-safe generation across 8 worker threads.
   - Default `SIMPLEX` parity for existing `generationVersion = 1` worlds (if terrain layout changes materially, gate behind `generationVersion = 2` or explicitly verify migration policy with the user!).
   - `MAX_BIOMES = 10` registry bound and safe `SpawnLocator` placement.
3. **Identified weaknesses with source-level evidence**
   - **Under-utilized biome roster (`BiomeRegistry.java:70-137`):** only 5 of 10 biome slots used; transitions lack distinct adventure biomes (e.g., Taiga/Pine Highlands, Birch Grove, Dark Forest, Marsh/Coastal Meadow, or Alpine Peaks).
   - **Hardcoded biome string checks (`TerrainGenerator.java:274, 337, 340`):** `"mountains"` and `"forest"` behavior is embedded in `TerrainGenerator` instead of being driven by `Biome` specs.
   - **Single analytic river (`TerrainGenerator.java:168-184`):** `sin`/`cos` curve creates only **one** river channel near `wx ≈ 0` inside a `2500×2500` world.
   - **Flat terrain monotony in Plains/Desert:** limited macro-relief contrast (no dune ridges, rolling terraces, cliff outcrops, or varied shoreline profiles).
   - **Missing M7 palette entries (`BiomeVisualPalette.java:81-125`):** any newly added biome falls back to neutral `(1, 1, 1)` tints until registered in `BiomeVisualPalette`.
   - **Missing ambient particle hooks:** `ParticleManager` biome checks need to handle any new biome IDs gracefully.
4. **Dependencies:** **V1**, **V2**, **E3**. Unlocks **V4** (final atmospheric/environmental tuning across the full biome roster).
5. **Implementation task breakdown**
   - Confirm versioning decision (`generationVersion = 1` compatibility vs `generationVersion = 2` for new worlds) before modifying height/climate formulas.
   - Move hardcoded `"mountains"` / `"forest"` logic into data-driven `Biome` fields (e.g., peak rock threshold, species distribution weights, dune/relief style) keeping `Biome` strictly free of rendering classes.
   - Expand `BiomeRegistry` thoughtfully within `MAX_BIOMES = 10` (e.g., add 2–4 distinct adventure biomes such as Taiga, Birch Grove, Dark Forest, and Meadow/Coastal) so every biome is visually unmistakable in terrain shape, surface palette, vegetation (V1), and M7 tinting (`BiomeVisualPalette`).
   - Replace or augment the single `wx ≈ 0` analytic river with deterministic noise/domain-warped rivers that appear organically across the full `2500×2500` finite world while staying damped near `edgeDist < 64`.
   - Refine elevation contrast, natural transition slopes, exposed rock strata on steep faces, and shoreline transitions (sand/gravel/grass).
   - Evaluate whether to enable `FastNoiseLite` (`OpenSimplex2`/`FBm`) strictly opt-in or under `generationVersion = 2` (benchmarking cost first).
6. **Required regression tests**
   - `FiniteTerrainGenerationTest`, `TerrainGenerationTest`, `FastNoiseLiteIntegrationTest`, `FiniteStructureGenerationTest`, `NewBlocksWorldGenTest`, `TreeFoliageAndNewTreesTest`, `BiomeAndSkyVisibilityTest`, `FiniteWorldBoundsTest`, `fullTest`.
   - Add biome distribution sanity test confirming all registered biomes actually appear inside `2500×2500`, zero abrupt vertical cliff discontinuities across biome borders, and deterministic 8-thread parity.
7. **Performance measurement requirements**
   - Terrain generation ms/chunk (target: stay close to current ~4.5–5.1 ms/chunk on HP Victus CPU) and `perfBaseline` sustained exploration latency.
   - `BiomeTintMap` update cost verification when crossing biome borders.
8. **Visual verification requirements**
   - `VisualCaptureHarness` before/after on seed `20261223`, plus additional viewpoints for every newly added biome and at least two biome-transition borders (checking smooth height blending, vegetation personality, and M7 tint blending).
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#v3--terrain-and-biomes).
10. **Risks & rollback**
    - **Risk:** Shifting terrain heights alters spawn or invalidates existing `FastNoiseLiteIntegrationTest` SHA-256 parity → gate new terrain generation cleanly behind `generationVersion = 2` if v1 parity must stay unbroken.
    - **Risk:** Adding more biomes increases `BiomeSampler.sampleBlendedParams` loop cost → cap at `MAX_BIOMES = 10` and profile per-chunk gen time.
    - **Rollback:** Keep `generationVersion = 1` path intact so worlds can remain on v1 cleanly.

---

### E4 — Engine: World Reliability
**Complexity:** L
**Dependencies:** **E3** (cross-thread save ordering & streaming stability) and **V3** (`generationVersion` / `WorldMetadata` schema settled).

1. **Current implementation & exact source files**
   - [WorldStorageDirectory.java](engine/src/com/mcjournal/storage/WorldStorageDirectory.java) — path-traversal-safe isolated dirs (`world.jmc`, `world_metadata.json`, `landmarks.json`, `regions/`, `journal/`, `backups/`).
   - [WorldSaveManager.java](engine/src/com/mcjournal/client/WorldSaveManager.java) — UUID per-world API, `migrateLegacyGlobalSave()`, `SAVE_EXECUTOR` (daemon thread, no shutdown method).
   - [WorldSession.java](engine/src/com/mcjournal/client/WorldSession.java) — `WorldSaveResult`, `WorldShutdownReport`, `save()`, `saveAndQuit()`, `shutdown()`.
   - [MCJournalApp.java](engine/src/com/mcjournal/client/MCJournalApp.java) — ignores returned `WorldShutdownReport` from `worldSession.shutdown()` / `saveAndQuit()`.
   - [SaveMigrationManager.java](engine/src/com/mcjournal/client/SaveMigrationManager.java) — explicit v3 → v4 finite-world migration.
   - [ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java) — controlled `shutdownAndFlush()`, `ShutdownReport`, failure propagation.
   - [RegionFile.java](engine/src/com/mcjournal/RegionFile.java) — V2 `JMCR` CRC32 + 240 B `.jmc.journal` crash recovery.
   - [WorldSelectScreen.java](engine/src/com/mcjournal/client/gui/WorldSelectScreen.java), [WorldEditScreen.java](engine/src/com/mcjournal/client/gui/WorldEditScreen.java).
2. **Existing functionality that must be preserved**
   - UUID-isolated storage (`saves/<worldId>/`), path-traversal/symlink deletion guards, non-destructive legacy migration, and corrupt-source preservation.
   - PR 5 `RegionFile` crash recovery and `ChunkPersistence` controlled shutdown draining.
   - Consistent exceptional failure contracts across persistence APIs.
3. **Identified weaknesses with source-level evidence**
   - **Empty backup infrastructure:** `WorldStorageDirectory.getBackupsDir()` creates `backups/`, but **zero** code writes, rotates, lists, or restores backups.
   - **Non-transactional metadata pair (`WorldSaveManager.java:530-575`):** `saveBinaryDirect()` atomically replaces `world.jmc` and separately atomically writes `world_metadata.json`; an interruption between the two can leave display name, timestamp, or `worldId` temporarily out of sync.
   - **Unclosed `WorldSave-Worker` (`WorldSaveManager.java:49`):** `SAVE_EXECUTOR` has no coordinated shutdown/drain method invoked on `MCJournalApp.shutdown()`.
   - **No session lock file:** two running instances can open and corrupt the same UUID world concurrently.
   - **Silent UI failure reporting (`MCJournalApp.java:158, 176, 181`):** `WorldShutdownReport` and `WorldSaveResult` errors are logged to `System.err`, not surfaced to the player in UI/HUD notifications.
   - **No backup-restore / recovery path** when `world.jmc` fails magic/version/truncation validation (currently `loadWorldFromDir()` simply returns `null`, making the world vanish from `WorldSelectScreen`!).
4. **Dependencies:** **E3** and **V3**.
5. **Implementation task breakdown**
   - Implement **world backup & rotation** inside `storageDirectory.getBackupsDir()`: snapshot valid `world.jmc`, `world_metadata.json`, `landmarks.json`, and `regions/` (zip or versioned directory) on demand and at safe lifecycle points (e.g., pre-migration, manual backup, bounded rolling count e.g. last 3–5 backups) using atomic staging so a crash mid-backup never corrupts an existing backup or live world.
   - Implement **backup listing & safe restore** (verifying integrity/checksums before replacing live files, saving a safety backup of the damaged state before overwriting).
   - Add a **per-world session lock** (`session.lock` via `FileChannel.tryLock()`, cleanly released on shutdown) preventing concurrent multi-process corruption.
   - Reconcile `world.jmc` + `world_metadata.json` consistency on load (preferring authoritative `world_metadata.json` / backup fallback when one file is truncated or missing, without silently discarding player data).
   - Add graceful `WorldSaveManager.shutdown()` invoked during `MCJournalApp.shutdown()`, and surface `WorldSaveResult` / `WorldShutdownReport` failures in `HudRenderer` / screen notifications (reusing existing global GUI components; no UI redesign).
   - Keep `corrupt` worlds visible in an error/recoverable state rather than silently disappearing from `listWorlds()`.
6. **Required regression tests**
   - `WorldIdentityAndPersistenceIntegrityTest`, `PersistenceMigrationAndAsyncTest`, `PersistenceRoundTripTest`, `FiniteWorldPersistenceTest`, `RegionFileRobustnessTest`, `RegionJournalRecoveryTest`, `ChunkLifecycleAndPersistenceStressTest`, `fullTest`.
   - New tests: backup creation + rolling retention limit, interrupted backup leaves prior backup & live world valid, corrupt `world.jmc` recovery from backup, `world.jmc` vs `world_metadata.json` mismatch reconciliation, concurrent session lock rejection, and `WorldSaveManager.shutdown()` drain.
7. **Performance measurement requirements**
   - Measure backup creation time and disk footprint on a realistic explored world (ensure backup never stalls the render thread or runs synchronously on every autosave tick).
   - Verify zero regression in normal chunk save latency (`perfBaseline` M6/M7).
8. **Visual verification requirements:** Minimal UI verification only (if adding a recovery/error notice or backup button using existing `Button`/`ConfirmScreen`/`HudRenderer` widgets — check `GuiPhase4OverlapDiagnosticTest` and `fullTest`).
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e4--world-reliability).
10. **Risks & rollback**
    - **Risk:** Rolling backups of large `regions/` directories multiply disk usage → cap retention count, skip unchanged regions or trigger only on explicit/pre-migration/session-boundary hooks, and check available disk space errors cleanly.
    - **Risk:** `FileLock` behavior varies across filesystems (e.g., OneDrive-synced folders on Windows) → test explicitly in both temp dir and OneDrive-like path and fail with clear error message.
    - **Rollback:** Disable automatic backup trigger via config flag while keeping explicit backup/restore helpers isolated.

---

### V4 — Visuals: Environmental Refinement
**Complexity:** M–L
**Dependencies:** **V3** (final biome roster & elevation profiles) and **E4** (stable world lifecycle/session hooks).

1. **Current implementation & exact source files**
   - [GameRenderer.java](engine/src/com/mcjournal/client/GameRenderer.java) — orchestrates all passes, fog calibration, sky/biome blending, eye sky-visibility cache (lines 43–47).
   - [RenderingConfig.java](engine/src/com/mcjournal/client/RenderingConfig.java) — public static feature toggles and M1–M8 palettes.
   - [SkyRenderer.java](engine/src/com/mcjournal/client/SkyRenderer.java) + [sky_vertex.glsl](engine/resources/shaders/sky_vertex.glsl) + [sky_fragment.glsl](engine/resources/shaders/sky_fragment.glsl) — M2 sky dome & clouds.
   - [ShadowMapRenderer.java](engine/src/com/mcjournal/client/ShadowMapRenderer.java) + [shadow_vertex.glsl](engine/resources/shaders/shadow_vertex.glsl) + [shadow_fragment.glsl](engine/resources/shaders/shadow_fragment.glsl) — M6 single-cascade stabilized shadows (`2048×2048`, `72` half-extent).
   - [BiomeVisualPalette.java](engine/src/com/mcjournal/client/BiomeVisualPalette.java) + [BiomeTintMap.java](engine/src/com/mcjournal/client/BiomeTintMap.java) — M7 64×64×3 biome tint map.
   - [SkyVisibilityCalculator.java](engine/src/com/mcjournal/SkyVisibilityCalculator.java) — M7 cave/canopy sky light.
   - [ParticleManager.java](engine/src/com/mcjournal/client/ParticleManager.java) + [ambient_particle_vertex.glsl](engine/resources/shaders/ambient_particle_vertex.glsl) + [ambient_particle_fragment.glsl](engine/resources/shaders/ambient_particle_fragment.glsl) — M8 bounded instanced ambient pool (`256` cap).
   - [chunk_fragment.glsl](engine/resources/shaders/chunk_fragment.glsl) — M4 stylized water + M2 atmospheric fog + M7 cave lighting.
   - Existing tests: [ShadowMappingTest.java](engine/src/com/mcjournal/test/ShadowMappingTest.java), [BiomeAndSkyVisibilityTest.java](engine/src/com/mcjournal/test/BiomeAndSkyVisibilityTest.java), [AmbientParticlesTest.java](engine/src/com/mcjournal/test/AmbientParticlesTest.java), [MCJournalAppSubsystemsTest.java](engine/src/com/mcjournal/test/MCJournalAppSubsystemsTest.java).
2. **Existing functionality that must be preserved**
   - All M0–M8 feature toggles (`m2*`, `m3*`, `m4*`, `m5*`, `m6*`, `m7*`, `m8*`) and clean fallback when toggled off.
   - Exact horizon/fog color parity (`biomeFog.set(biomeHorizon)` in `GameRenderer.java:183`).
   - Nighttime moon shadow suppression (`rawSunDir.y <= 0.02`).
   - Zero water shadow casting and M5/M6 foliage wind synchronization.
   - Bounded zero-allocation SoA ambient particle pool (single instanced draw call).
3. **Identified weaknesses with source-level evidence**
   - **Coarse fog calibration (`GameRenderer.java:149-160`):** linear `renderDist`-offset fog ignores vertical elevation/valley depth and biome density nuances beyond scalar horizon tinting.
   - **Single-cascade shadow coverage trade-off (`ShadowMapRenderer.java`):** `72`-block half-extent at `2048×2048` balances acne vs softness; verify shadow bias/acne on newly organic V1 canopies and steep V3 cliff faces.
   - **Per-call array allocation (`ShadowMapRenderer.java:171`):** allocates `new float[]{1, 1, 1, 1}` on `ensureAllocated`.
   - **Ambient particle biome alignment (`ParticleManager.java`):** check ambient kinds/colors match all V3 biomes and V1 tree leaf palettes (e.g., falling leaf tint matching spruce/birch/dark oak/oak).
   - **Cross-system visual balance:** M2 clouds, M4 water reflections, M6 shadows, M7 cave/hand dimming, and M8 particles were tuned independently against old trees/blocks/biomes — after V1–V3, atmospheric harmony (dawn/noon/sunset/night/cave/underwater) must be recalibrated holistically.
   - **Mutable static globals (`RenderingConfig.java`):** easy for tests/harnesses to accidentally leave toggled state mutated if not restored in `finally`.
4. **Dependencies:** **V3** and **E4**. Unlocks **E5** (clean final shader/texture/FBO structure before resource-lifecycle consolidation).
5. **Implementation task breakdown**
   - Calibrate sky/horizon/fog/water/sun/ambient color harmony across **Dawn, Noon, Sunset, Night, Cave, and Underwater** for the full V1–V3 world.
   - Refine valley/distance mist subtly in `chunk_fragment.glsl` / `sky_fragment.glsl` while keeping horizon-fog parity exact and preserving `settings.fogMode` (`Fancy` / `Fast` / `Off`).
   - Tune shadow bias / normal offset / PCF mode specifically on V1 irregular canopies and V3 cliffs (do **not** add costly multi-cascade CSM unless HP Victus profiling proves a clear gap and user approves).
   - Align M8 ambient particles (`ParticleManager.java`) with V3 biomes and V1 foliage palettes (still bounded at 256, single instanced draw call).
   - Polish water shoreline foam, depth gradient, and sky/cloud reflection consistency against updated V2 sand/gravel/stone tiles.
   - Keep every adjustment behind existing `RenderingConfig` toggles (do not duplicate M0–M8 systems).
6. **Required regression tests**
   - `ShadowMappingTest`, `BiomeAndSkyVisibilityTest`, `AmbientParticlesTest`, `MCJournalAppSubsystemsTest`, `fullTest`.
   - Toggle-parity checks confirming disabling M2–M8 flags still restores cleanly with zero GL errors.
7. **Performance measurement requirements**
   - `VisualCaptureHarness` timed frame stats (`avgMs`, `p50Ms`, `p95Ms`, `maxMs`) across all canonical viewpoints + new biome/cave viewpoints on **RTX 4050 Laptop (1280×720 and 1920×1080)**, ensuring shadow pass and ambient particle update stay firmly within laptop budget (no extra render passes without strong justification).
8. **Visual verification requirements**
   - Full `VisualCaptureHarness` before/after comparison pack on seed `20261223`: all 6 canonical viewpoints + Dawn/Noon/Sunset/Night/Cave/Underwater + V3 biome transitions + V1 canopy shadows and wind motion checks.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#v4--environmental-refinement).
10. **Risks & rollback**
    - **Risk:** Raising shadow resolution or PCF radius (`5×5`) spikes GPU fill cost on RTX 4050 Laptop at 1080p → keep `2048×2048` and `3×3` PCF as default unless measurements stay comfortably under frame budget.
    - **Risk:** Over-darkened caves or washed-out sunsets → verify readable cave silhouettes (`m7CaveGroundAmbientFloor`) and Reinhard highlights.
    - **Rollback:** Adjust `RenderingConfig` constants / revert targeted shader edits; feature toggles allow isolating every pass instantly.

---

### E5 — Engine: Resource Infrastructure
**Complexity:** M
**Dependencies:** **V4** (final set of shaders, textures, FBOs, buffers, and asset overrides known) and **E4** (world save/shutdown hooks finalized).

1. **Current implementation & exact source files**
   - [ShaderProgram.java](engine/src/com/mcjournal/client/ShaderProgram.java) — classpath-first + `engine/resources/` fallback; silent `-1` uniform location caching; leaks `vShader` if `fShader` compilation fails (lines 32–33).
   - [TextureAtlas.java](engine/src/com/mcjournal/client/TextureAtlas.java) — `cleanup()` does not reset `textureId = 0` (double-delete hazard).
   - [MaterialAtlasLoader.java](engine/src/com/mcjournal/client/MaterialAtlasLoader.java) — synchronous PNG override loader with fallback report; stderr logging only.
   - [GameRenderer.java](engine/src/com/mcjournal/client/GameRenderer.java) — manual ordered cleanup of 11 renderers/assets (lines 416–428).
   - [ChunkRenderer.java](engine/src/com/mcjournal/client/ChunkRenderer.java), [ShadowMapRenderer.java](engine/src/com/mcjournal/client/ShadowMapRenderer.java), [BiomeTintMap.java](engine/src/com/mcjournal/client/BiomeTintMap.java), [SkyRenderer.java](engine/src/com/mcjournal/client/SkyRenderer.java), [ParticleManager.java](engine/src/com/mcjournal/client/ParticleManager.java), [FirstPersonHandRenderer.java](engine/src/com/mcjournal/client/FirstPersonHandRenderer.java), [BlockSelectionRenderer.java](engine/src/com/mcjournal/client/BlockSelectionRenderer.java), [ItemEntityManager.java](engine/src/com/mcjournal/client/ItemEntityManager.java).
   - [FontRenderer.java](engine/src/com/mcjournal/client/gui/FontRenderer.java), [GuiRenderer.java](engine/src/com/mcjournal/client/gui/GuiRenderer.java), [HudRenderer.java](engine/src/com/mcjournal/client/gui/HudRenderer.java), [TitleScreen.java](engine/src/com/mcjournal/client/gui/TitleScreen.java) (`logoRenderer`).
   - [ScreenManager.java](engine/src/com/mcjournal/client/ScreenManager.java) — verify `cleanup()` invocation when replacing/popping screens.
   - [build.gradle](build.gradle) & legacy `engine/lib/` (unused Windows-only JAR duplicates).
2. **Existing functionality that must be preserved**
   - Lean, direct OpenGL 3.3 Core resource model — **no bloated asset framework or speculative ECS/DI container**.
   - Classpath-first + local `engine/resources/` shader loading (works both from Gradle `run` and packaged distributions).
   - `ProceduralTextureGenerator` fallback whenever optional PNG overrides are absent or invalid.
   - Zero-cost rendering hot paths (no hashmap/indirection overhead per chunk draw).
3. **Identified weaknesses with source-level evidence**
   - **Shader partial-init leak (`ShaderProgram.java:32-46`):** if `fShader` fails to compile or program fails to link, `vShader`, `fShader`, and `programId` are never deleted; `cleanup()` does not guard against double-delete (`programId` is `final`, never zeroed).
   - **Idempotency gaps:** `TextureAtlas.cleanup()` does not reset `textureId = 0`; audit all `cleanup()` methods for repeat-call safety and off-heap `MemoryUtil.memFree` safety (e.g., `BiomeTintMap.cpuBuffer`, `ParticleManager.ambientInstanceBuffer`).
   - **Uniform error blindness (`ShaderProgram.java:105-112`):** missing uniforms return `-1` silently with no one-time diagnostic warning.
   - **Screen-owned GPU resource cleanup:** verify `ScreenManager` cleans up `TitleScreen.logoRenderer` on exit/screen replacement so menus never leak GL buffers/textures.
   - **Inconsistent missing-resource diagnostics:** shader failures throw raw `RuntimeException`, atlas overrides print to `System.err`, font fallbacks need unified verification.
   - **Stale `engine/lib/`:** Windows-only duplicate JARs unused by Gradle bloat the repository (flag for explicit user approval before removing!).
4. **Dependencies:** **V4** and **E4**. Unlocks **E6** (clean shutdown/leak-audit baseline for final verification).
5. **Implementation task breakdown**
   - Fix `ShaderProgram` partial-init cleanup (`try/finally` deleting shader objects and program on compile/link error), idempotent `cleanup()` (resetting handle to `0`), and optional one-time missing-uniform diagnostic log.
   - Audit every GPU/off-heap resource holder listed above to make `cleanup()` strictly null-safe and idempotent (zero double-delete, zero leaked `MemoryUtil` buffers, handle reset to `0`).
   - Verify `ScreenManager` disposes screen GPU resources on transition and application shutdown (avoiding premature disposal when a screen is pushed underneath a modal dialog!).
   - Introduce a minimal, lightweight resource error/lifecycle helper only where duplication genuinely exists (no heavy framework!).
   - Confirm graceful missing-resource fallbacks (missing override PNG → procedural tile, invalid override PNG → logged rejection + procedural tile, missing shader → clear actionable error naming path + compile log).
   - Confirm whether `engine/lib/` should be removed in E5 or E6 (do **not** delete without explicit approval).
6. **Required regression tests**
   - Full `headlessTest` + `fullTest` (especially `GuiRendererVerificationTest`, `GuiDeepReviewRegressionTest`, `MaterialAtlasLoaderTest`).
   - New targeted tests: `ShaderProgram` error cleanup/reporting (GL context in `fullTest`), `MaterialAtlasLoader` missing/corrupt/traversal/oversized fallback matrix, repeated `cleanup()` idempotency checks across all resource owners (headless-safe where applicable + GL smoke check in `fullTest`), and `WorldSession` enter/exit/re-enter cycle leak check (verifying `ChunkRenderer.getLoadedMeshCount() == 0` and no growing GL IDs/off-heap buffers).
7. **Performance measurement requirements**
   - Confirm zero frame-time or GC overhead added to render loops.
   - Record baseline GPU/memory footprint across repeated enter → explore → quit → re-enter cycles (5+ iterations) to verify flat steady-state memory.
8. **Visual verification requirements:** One `VisualCaptureHarness` verification pass confirming zero visual regressions after resource cleanup changes (pixel-identical or documented zero-drift).
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e5--resource-infrastructure).
10. **Risks & rollback**
    - **Risk:** Calling `screen.cleanup()` when pushing a modal (like `ConfirmScreen` over `WorldSelectScreen`) would break the underlying screen → only dispose popped/replaced screens when no longer on the stack.
    - **Risk:** Double-freeing `MemoryUtil` direct buffers crashes the JVM natively → always null out the field immediately after `memFree`.
    - **Rollback:** Revert individual resource-owner fixes cleanly on `main`.

---

### E6 — Engine: Final Verification
**Complexity:** XL
**Dependencies:** **ALL prior milestones** (`E1 → V1 → E2 → V2 → E3 → V3 → E4 → V4 → E5`).

1. **Current implementation & exact source files**
   - [MasterTestSuite.java](engine/src/com/mcjournal/test/MasterTestSuite.java) (46 suites today; will grow with E1–E5 tests).
   - [EnginePerformanceBaseline.java](engine/src/com/mcjournal/test/EnginePerformanceBaseline.java) (`perfBaseline`).
   - [VisualCaptureHarness.java](engine/src/com/mcjournal/test/VisualCaptureHarness.java).
   - [.github/workflows/ci.yml](.github/workflows/ci.yml) — Ubuntu, Windows, macOS JDK 21 `build headlessTest` + `printLwjglNatives`.
   - [build.gradle](build.gradle), [README.md](README.md), [CURRENT_ARCHITECTURE.md](CURRENT_ARCHITECTURE.md), [OWNERSHIP.md](OWNERSHIP.md), [PERFORMANCE_BASELINE.md](PERFORMANCE_BASELINE.md).
2. **Existing functionality that must be preserved:** All engine invariants, persistence durability, determinism, multi-world lifecycle, M0–M8 + V1–V4 visual quality, and cross-platform builds.
3. **Identified weaknesses with source-level evidence**
   - Stale documentation discrepancies already verified:
     - `README.md` / `CURRENT_ARCHITECTURE.md` describe pre-FastNoise/pre-M8/pre-UUID-storage state, wrong test suite counts (35/40 vs current 46), wrong chunk version wording, wrong worker thread attribution, and `engine/lib/` reference.
   - CI only validates headless mode (`build headlessTest`); no automated perf comparison summary or release-readiness checklist exists.
   - No long-duration (e.g., 10–15 minute equivalent / multi-hundred chunk step) soak profiling report captured for the completed Organic Voxel Adventure build on HP Victus hardware.
4. **Dependencies:** E1–E5 complete and accepted on `main`.
5. **Implementation task breakdown**
   - Execute full sustained exploration soak test (multi-biome, multi-direction, repeated save/unload/reload, backup/restore, enter/exit world cycles).
   - Run memory & GC profiling (heap live set, peak allocation rate, off-heap `MemoryUtil` stability, GPU mesh/texture teardown) on HP Victus (i5 13th gen, RTX 4050 Laptop, 16 GB RAM).
   - Execute persistence & crash-recovery verification matrix (all PR 5 journal crash points, executor rejection, unclean shutdown reporting, backup/restore, legacy migration, multi-world isolation, session lock).
   - Verify cross-platform CI (`ubuntu-latest`, `windows-latest`, `macos-latest`) via Gradle `build`, `headlessTest`, and `printLwjglNatives` (and note platform limitations such as Windows directory `fsync`).
   - Run final `VisualCaptureHarness` regression sweep across all viewpoints and biomes; compile before/after comparison against the pre-roadmap M8 baseline.
   - Update `README.md`, `CURRENT_ARCHITECTURE.md`, `OWNERSHIP.md`, and `PERFORMANCE_BASELINE.md` to accurately reflect the shipped engine (fixing all documented discrepancies).
   - Perform final dependency audit (`./gradlew dependencies` + decide disposition of `engine/lib/`).
6. **Required regression tests:** Full `headlessTest`, full `fullTest`, `perfBaseline`, `VisualCaptureHarness` full suite, and CI green on all 3 OS targets (when authorized to push/verify CI).
7. **Performance measurement requirements:** Complete side-by-side table comparing **Pre-Roadmap M8 Baseline** → **E1** → **E2** → **E3** → **V1–V4** → **E6 Final** (CPU, heap, exact `MeshData` bytes, serialization, save throughput, stale discard rate, mesh e2e latency, frame times at 720p & 1080p on HP Victus).
8. **Visual verification requirements:** Final sign-off gallery of all canonical viewpoints, all biomes, day/sunset/night/cave/underwater, and biome transitions.
9. **Acceptance criteria:** See [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md#e6--final-verification).
10. **Risks & rollback**
    - **Risk:** Late discovery of a subtle regression in E6 soak testing → open a targeted fix commit directly on `main` (do not batch unrelated refactors), re-run affected suites + full gate.
    - **Rollback:** Clean tag/commit rollback point on `main` after each accepted milestone.

---

## 3. Reusable Tests & Benchmark Infrastructure

| Asset | Purpose | Reused In |
| :--- | :--- | :--- |
| `MasterTestSuite.java` (`--headless` / full) | Authoritative 46-suite runner (41 headless + 5 GLFW/OpenGL) | E1–E6, V1–V4 |
| `EnginePerformanceBaseline.java` (`perfBaseline`) | Microbenchmarks M1–M7 + 3-run sustained exploration | E1, E2, E3, V1, V3, E6 |
| `VisualCaptureHarness.java` | Deterministic 1280×720 OpenGL 3.3 offscreen captures (seed `20261223`) | V1, V2, V3, V4, E5, E6 |
| `FastNoiseLiteBenchmark.java` | Noise backend micro/chunk-gen benchmark | V3 |
| `WorldIdentityAndPersistenceIntegrityTest.java` | UUID isolation, rejection rollback, shutdown drain, failure propagation, migration/deletion safety, deadlock guard, `Error` propagation | E1, E3, E4, E6 |
| `ChunkConcurrencyRegressionTest.java` & `ChunkLifecycleAndPersistenceStressTest.java` | Lifecycle/mesh races, revision checks, PR4 overlap stress | E1, E2, E3, E6 |
| `RegionFileRobustnessTest.java` & `RegionJournalRecoveryTest.java` | V2 envelope CRC32, COW allocation, companion journal crash recovery | E3, E4, E6 |
| `TreeFoliageAndNewTreesTest.java`, `StoneAndCobblestoneRedesignTest.java`, `MaterialAtlasLoaderTest.java` | Vegetation, textures, and PNG override fallback checks | V1, V2, E5 |
| `ShadowMappingTest.java`, `BiomeAndSkyVisibilityTest.java`, `AmbientParticlesTest.java` | M6/M7/M8 math, boundary symmetry, toggles, particle bounds | V1, V3, V4, E6 |
