# Journal-MC — Milestone Acceptance Gates

> Companion to [DEVELOPMENT_ROADMAP.md](DEVELOPMENT_ROADMAP.md) and [MILESTONE_DEPENDENCIES.md](MILESTONE_DEPENDENCIES.md).
> A milestone is **NOT complete** until every gate in its section passes, the full `git diff` is reviewed, and the user explicitly approves committing it to `main`.

---

## Universal Gate (Applies to Every Milestone: E1–E6, V1–V4)

- [ ] Active work performed strictly on `main` (no feature branches, no worktrees).
- [ ] Only the approved milestone's identified problems/requirements were modified (zero speculative refactoring or unrelated edits).
- [ ] `.\gradlew.bat --no-daemon --offline headlessTest` exits `0` with all headless suites passing.
- [ ] `.\gradlew.bat --no-daemon --offline fullTest` exits `0` with all OpenGL/GLFW suites passing (whenever rendering, GUI, resources, or core shared contracts are touched — recommended for all milestones).
- [ ] `git status` and `git diff` reviewed; no stray temp files, screenshots, or test worlds left in `saves/`.
- [ ] Before/after evidence attached (exact numbers for engine milestones; deterministic captures + frame stats for visual milestones).
- [ ] User explicitly approved before committing; no push without explicit permission.

---

## E1 — Chunk Ownership and Memory Efficiency

- [ ] Zero legacy unindexed arrays remain in `ChunkMeshBuilder.MeshData`, `ChunkMeshBuilder`, or `GreedySliceMesher`; zero unused consumers remain anywhere in `engine/src`.
- [ ] `MeshData.getTotalBytes()` equals **100.0%** of retained `MeshData` array bytes (verified on chunk `(71,71)` in `perfBaseline` M1 and in `ChunkMeshingTest`).
- [ ] `ChunkManager.getAllChunks()`, `getLoadedChunkPositions()`, `getAllMeshes()`, `getModifiedBlockStates()`, `getModifiedBlockStatesAsStringMap()`, and `ChunkGenerator.getChunkDeltas()` (outer + inner maps) reject external mutation with `UnsupportedOperationException`.
- [ ] Shallow-immutability caveats (`ChunkManager.getChunk()`, live `Chunk` elements in `getAllChunks()`, `MeshData` arrays for zero-copy upload, `getDirtyChunks()`, `getUploadQueue()`) are explicitly documented in `OWNERSHIP.md` (no breaking API churn).
- [ ] `ChunkManager.flushDirtyChunks()` routes exclusively through `ChunkMesher.rebuildSingleMesh(pos, this)` and refuses to resurrect/overwrite unloading chunks.
- [ ] `Chunk.setStateIdAtIndex` advances `dataVersion` and `meshRevision` atomically under `stateLock` (or explicitly documented if deferred).
- [ ] `ChunkSerializer` V3 output is verified **byte-for-bit identical** to pre-optimization V3 output across empty, mixed, and benchmark terrain chunks (with V1/V2 read compatibility preserved).
- [ ] `perfBaseline` confirms exact `MeshData` payload reduction (`-57.4%` on `(71,71)`) and serializer speedup with no regression in correctness; exact bytes are reported separately from theoretical extrapolations.
- [ ] All persistence/world-identity gates landed in `82006b7` remain green (`WorldIdentityAndPersistenceIntegrityTest` `[WI-1..WI-11]`, `RegionJournalRecoveryTest`, `RegionFileRobustnessTest`).
- [ ] `headlessTest` and `fullTest` pass with zero failures.

---

## V1 — Vegetation Identity

- [ ] All 4 existing tree species (`OAK`, `BIRCH`, `SPRUCE`, `DARK_OAK`) retain recognizable cubic voxel geometry while exhibiting organic, irregular, seed-varied silhouettes.
- [ ] **Zero chunk-border canopy shearing:** trees generated across chunk seams match identically regardless of chunk generation order (`order-independent` + `8-thread vs sequential` bit-for-bit tests pass).
- [ ] Horizontal Dark Oak branch logs use proper `Axis.X` / `Axis.Z` orientation (not hardcoded vertical `Y`).
- [ ] Biome-specific species distribution is unmistakably distinct across Plains, Forest, and Mountains (no random Spruce/Dark Oak littering Plains unless explicitly intended).
- [ ] Ground vegetation clusters and trunk spacing avoid overlapping trunks and preserve `SpawnLocator` clearance.
- [ ] Partial edge chunks (e.g., `(156, 156)`) contain **zero** leaf or log voxels outside `[0..maxLx-1, 0..maxLz-1]`.
- [ ] M5 foliage wind sway and M6 shadow-pass sway remain perfectly synchronized (zero detached leaf shadows).
- [ ] `packFoliageChannel(speciesIdx, skyVis)` margins remain intact across `ChunkMeshBuilder`, `chunk_vertex.glsl`, `shadow_vertex.glsl`, and `chunk_fragment.glsl`.
- [ ] Cutout vertex/index delta and `VisualCaptureHarness` frame-time delta stay within HP Victus budget (no severe drop vs E1 baseline; exact numbers reported).
- [ ] `FastNoiseLiteIntegrationTest` v1 parity decision explicitly resolved and verified.
- [ ] Before/after `VisualCaptureHarness` captures (seed `20261223`, identical viewpoints/settings/time) verified across Plains, Forest, Mountains, canopy AO undersides, sunset backlight, and cast shadows.
- [ ] `TreeFoliageAndNewTreesTest`, `FiniteTerrainGenerationTest`, `ShadowMappingTest`, `BiomeAndSkyVisibilityTest`, and `fullTest` pass.

---

## E2 — Mesh Scheduling

- [ ] Stale mesh discard rate in `perfBaseline` sustained exploration drops meaningfully from the E1/V1 baseline (~37%–49%), with exact before/after percentages reported.
- [ ] `mesh end-to-end` avg and p95 latency improve or stay bounded without starving visible player-adjacent chunks.
- [ ] Queue arrival rate, drain rate, worker utilization, and total mesh attempts per 48-step run are measured and reported.
- [ ] Thread counts were **not** blindly increased to mask scheduling waste.
- [ ] `ChunkMesher` no longer relies on the test-named `getWorkerExecutorForTest()` method in production code.
- [ ] Coalescing never leaves an edge chunk permanently unmeshed, missing a neighbor AO/sky-visibility update, or showing a stale water wall across a loaded boundary.
- [ ] `flushDirtyChunks()` remains deterministic and atomic for tests and `VisualCaptureHarness`.
- [ ] `ChunkConcurrencyRegressionTest` (A1–A2, B1–B6), `ChunkLifecycleAndPersistenceStressTest`, `BiomeAndSkyVisibilityTest`, `MutationAndGpuPipelineTest`, and `fullTest` pass.
- [ ] Spot-check `VisualCaptureHarness` captures confirm zero missing faces or boundary seams.

---

## V2 — Block Identity

- [ ] Cohesive Organic Voxel Adventure pixel-art palette applied across all active blocks (Grass Top/Side, Dirt, Stone, Cobblestone, Sand, Gravel, Andesite, Diorite, Bedrock, Oak/Birch/Spruce/Dark Oak Logs + Tops, 4 Leaves, Tall Grass, Poppy, Dandelion).
- [ ] Birch Log uses its own dedicated top-ring slot (not Oak Log Top slot `8`).
- [ ] `MaterialAtlasLoader.DEFAULT_SLOT_FILES` maps all active tile slots cleanly while preserving `ProceduralTextureGenerator` fallback for missing/invalid overrides.
- [ ] Zero existing `BlockType` `legacyId` values or serialized `BlockState` names were changed (existing `.jmc` saves load identically).
- [ ] Crisp cubic block boundaries preserved with zero mipmap bleed or greedy-quad tiling seams at close, mid, and far distances.
- [ ] Grass/leaf base textures respond neutrally and harmoniously to M7 `BiomeVisualPalette` tinting (no oversaturation or muddy shadows in Plains, Forest, Mountains, or Desert).
- [ ] Vertex layout stays 52 B/vertex and atlas VRAM stays within budget (no unapproved shader/PBR bloat).
- [ ] Before/after `VisualCaptureHarness` captures (seed `20261223`) verified across all materials, transitions, and lighting angles.
- [ ] `MaterialAtlasLoaderTest`, `StoneAndCobblestoneRedesignTest`, `TreeFoliageAndNewTreesTest`, `BlockSystemTest`, `BlockStateRoundTripTest`, and `fullTest` pass.

---

## E3 — Chunk Streaming Stability

- [ ] Cross-thread snapshot-and-submit ordering caveat (`OWNERSHIP.md` §4.1) is fixed and covered by a deterministic regression test proving an older `v1` save can **never** overwrite a newer `v2` save on disk.
- [ ] `ChunkUploadQueue` deduplicates `pendingMeshUnloads` cleanly.
- [ ] No dirty unload save or shutdown save can ever be silently dropped under backpressure.
- [ ] PR 5 `RegionFile` durability boundary (`COMT` journal commit before `.jmc` header checkpoint) remains intact — all `RegionJournalRecoveryTest` crash-point tests pass.
- [ ] Sustained exploration soak (200+ chunk steps with direction reversals, plus `perfBaseline` 3-run suite) demonstrates bounded `peakPendingChunks`, zero stuck `UNLOAD_QUEUED` / orphaned `ChunkStatus` entries, and flat post-GC heap delta (no steady leak).
- [ ] Measured save throughput, `save latency avg/p95`, `peakPendingBatches`, `peakPendingChunks`, and `heap sampledPeak` / `delta` reported honestly vs E2 baseline.
- [ ] `fullTest` and `perfBaseline` pass with zero errors.

---

## V3 — Terrain and Biomes

- [ ] `generationVersion` compatibility decision implemented cleanly (existing v1 worlds are not silently corrupted with border cliffs).
- [ ] Hardcoded `"mountains"` / `"forest"` biome behavior replaced with data-driven `Biome` properties (zero rendering imports in `com.mcjournal.world.biome`).
- [ ] Expanded biome roster stays strictly within `BiomeRegistry.MAX_BIOMES = 10` and every registered biome actually spawns deterministically inside `2500×2500`.
- [ ] Every new biome has matching `BiomeVisualPalette` tints (no unintended fallback to neutral `(1, 1, 1)`).
- [ ] Rivers appear naturally across the finite world (no single `wx ≈ 0` analytic river limitation) and remain safely damped near `edgeDist < 64` with zero world-boundary breaches.
- [ ] Smooth elevation blending across biome transitions (no unintended vertical wall seams).
- [ ] Finite bounds (`2500×2500×256`), natural perimeter shaping (`edgeDist <= 200`), partial edge chunk `(156, 156)` isolation, and 8-thread deterministic parity all pass.
- [ ] Terrain generation latency (ms/chunk) and `perfBaseline` remain within HP Victus budget.
- [ ] Before/after `VisualCaptureHarness` captures cover all canonical viewpoints, every new biome, and at least two biome transition borders.
- [ ] `FiniteTerrainGenerationTest`, `TerrainGenerationTest`, `FastNoiseLiteIntegrationTest`, `FiniteStructureGenerationTest`, `NewBlocksWorldGenTest`, `BiomeAndSkyVisibilityTest`, and `fullTest` pass.

---

## E4 — World Reliability

- [ ] Working backup creation, rolling retention rotation, listing, and safe restore implemented inside `WorldStorageDirectory.getBackupsDir()`.
- [ ] Backup staging is atomic/crash-safe: an interrupted backup never corrupts either the live world or the previous valid backup.
- [ ] Restoring a backup verifies metadata/integrity first and preserves a safety copy of the replaced state.
- [ ] Corrupt `world.jmc` or mismatched `world.jmc` / `world_metadata.json` is detected, reconciled safely or surfaced cleanly as recoverable (never silently vanished from `WorldSelectScreen` or silently overwritten).
- [ ] Per-world session lock (`session.lock`) prevents two concurrent instances from corrupting the same UUID world and cleans up cleanly on exit.
- [ ] `WorldSaveManager.shutdown()` drains `WorldSave-Worker` cleanly during `MCJournalApp.shutdown()`.
- [ ] `WorldSaveResult` / `WorldShutdownReport` failures are surfaced to the user (not silently restricted to `System.err`).
- [ ] All E4 new tests (backup rotation, interrupted backup, restore from corrupt save, metadata drift reconciliation, session lock contention, `WorldSaveManager.shutdown()`) pass alongside `WorldIdentityAndPersistenceIntegrityTest`, `RegionFileRobustnessTest`, `RegionJournalRecoveryTest`, `FiniteWorldPersistenceTest`, `PersistenceMigrationAndAsyncTest`, and `fullTest`.

---

## V4 — Environmental Refinement

- [ ] Existing M0–M8 systems are refined in place (no duplicate sky, cloud, water, shadow, tint, or particle pipelines).
- [ ] Every existing `RenderingConfig` M2–M8 toggle still works cleanly and restores prior behavior when disabled with zero GL errors.
- [ ] Horizon/fog color parity (`biomeFog == biomeHorizon`) preserved across all biomes and times of day.
- [ ] Dawn, Noon, Sunset, Night, Cave, and Underwater lighting/atmosphere look cohesive with V1 trees, V2 blocks, and V3 biomes.
- [ ] Shadow bias/offset/fade verified acne-free and peter-panning-free on V1 canopies and V3 cliffs; nighttime moon shadows remain strictly disabled (`rawSunDir.y <= 0.02`).
- [ ] M8 ambient particles stay bounded (`<= 256`, single instanced draw call) and match V3 biomes and V1 foliage colors.
- [ ] `VisualCaptureHarness` frame stats at 1280×720 (and 1920×1080 check on HP Victus) show stable laptop-class performance with no major regression vs V3.
- [ ] `ShadowMappingTest`, `BiomeAndSkyVisibilityTest`, `AmbientParticlesTest`, `MCJournalAppSubsystemsTest`, and `fullTest` pass.

---

## E5 — Resource Infrastructure

- [x] `ShaderProgram` cleans up partially compiled shaders/programs on failure, supports idempotent `cleanup()` (zeroed handle), and logs one-time warnings for missing uniforms instead of failing silently.
- [x] Every GPU and off-heap `MemoryUtil` resource holder (`TextureAtlas`, `ChunkRenderer`, `ShadowMapRenderer`, `BiomeTintMap`, `SkyRenderer`, `ParticleManager`, `FirstPersonHandRenderer`, `BlockSelectionRenderer`, `ItemEntityManager`, `GuiRenderer`, `FontRenderer`, `HudRenderer`, `TitleScreen.logoRenderer`) supports strictly null-safe, idempotent `cleanup()` (resetting GL IDs to `0` and nulling freed direct buffers).
- [x] `ScreenManager` cleans up replaced/popped screen GPU resources without prematurely disposing underlying screens beneath modal overlays.
- [x] Missing/corrupt/invalid asset override tests verify clean fallback + actionable diagnostics (no crashes, no silent black tiles).
- [x] Repeated enter → explore → quit → re-enter world cycles (5+ iterations) show flat live memory and zero growing GPU resource counts.
- [ ] Explicit decision recorded and applied for obsolete `engine/lib/` JARs (no deletion without explicit user approval).
- [x] Zero added per-draw overhead or speculative asset framework bloat.
- [x] `headlessTest`, `fullTest`, and `VisualCaptureHarness` verification pass with zero regressions.

---

## E6 — Final Verification

- [ ] Extended sustained exploration soak test completes cleanly across multiple biomes, direction changes, save/unload/reload waves, backup/restore, and world enter/exit cycles.
- [ ] Memory & GC profiling report captured on HP Victus (i5 13th gen, RTX 4050 Laptop GPU, 16 GB RAM): heap live set, peak allocation, GC pause observations, off-heap buffers, GPU VRAM estimate.
- [ ] Full progression benchmark table completed (`Pre-Roadmap M8 Baseline → E1 → E2 → E3 → V1–V4 → E6 Final`) using identical `perfBaseline` methodology and seed `20261223`.
- [ ] Complete persistence, crash-recovery, backup/restore, migration, and multi-world verification suite passes (noting Windows parent-directory `fsync` limitation honestly).
- [ ] Full `VisualCaptureHarness` final gallery reviewed across all canonical viewpoints, all biomes, day/sunset/night/cave/underwater, and biome transitions.
- [ ] Cross-platform builds verified (`ubuntu-latest`, `windows-latest`, `macos-latest` — Gradle `build`, `headlessTest`, `printLwjglNatives`).
- [ ] `README.md`, `CURRENT_ARCHITECTURE.md`, `OWNERSHIP.md`, and `PERFORMANCE_BASELINE.md` updated to eliminate all verified documentation discrepancies (chunk format version label, worker thread names, exact test count, dependency source, peaceful exploration model).
- [ ] Clean final `git status`, dependency audit, and full release-readiness summary presented for explicit user approval.
