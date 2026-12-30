# Journal-MC — E5.5 Hydrology: Technical Specification (Rev 12)

> **Document Role:** Implementation-ready technical specification derived from a read-only repository audit and architectural review iterations (Rev 1 → Rev 12).  
> **Status:** **Rev 12 — Final narrow Stage 0 clarification pass addressing the 5 remaining Rev 11 audit items (`corridor(S)` exact math & fallback, deterministic batch fixed-point spillway reconciliation, mandatory `HydrologyValidationDiagnostic` fields, worst-case `WaterBlockBucket` object-overhead test, and canonical deterministic ID allocation across all stages). Ready for final Stage 0 sign-off pending `U-1` and `U-3` — do NOT begin Stage 1 (or V6 golden capture) yet.**  
> **Execution Boundary:** Documentation only (Stage 0). No production code, shaders, assets, configuration, tests, or generation versions were modified. No commits, pushes, merges, or branch changes were performed.  
> **Audited Baseline:** Branch `main` | HEAD `c3eb7724f524fc3ba20bff80d8f8e8f32396aa75` (`E5.4: add V6 geography-coupled biome system, surface materials, and tests`, `2026-12-29 20:41:11 +0530`) | Clean working tree (`?? E5_5_HYDROLOGY_AUDIT.md` only).  
> **Fact/Proposal Labeling:** **`[Observed]`** = verified directly from repository source or read-only runs. **`[Proposed]`** = V7 design contract/algorithm/provisional threshold. **`[Estimate / Unverified]`** = unmeasured budget requiring Stage 6 benchmarking or unavailable external documentation.

### Rev 12 Change Summary (Final Narrow Pass on Rev 11)
1. **Executable `corridor(S)` math & fallback (§8.2, §14.2):** Defined exact Voronoi-tile union, boundary clamping, diagonal side-cell bridge rules, and `tau = 0.0` failure fallback (prune/reject + `SPILLWAY_UNREALIZED` downgrade — never cross a divide).
2. **Deterministic batch fixed-point spillway reconciliation (§8.1, §14.2):** Replaced vague loop wording with a sorted-batch downgrade algorithm (`componentId asc`) that restores uncarved sills, recomputes `cellSinkId[]`, `accumCells[]`, `double[] accumRunoff[]`, and `isRiverCell[]` from scratch each iteration, proves termination in `<= |D_0| + 1` steps with order-independent fixed point, and adds a multi-lake shared-downstream test.
3. **Mandatory non-empty `HydrologyValidationDiagnostic` fields (§8.5):** Added exact population contract requiring world coords `(wx, wy, wz)`, closed-set `invariantCode`, applicable IDs, `terrainY`, `waterSurfaceY`, and concise `detail` on every emitted failure.
4. **Worst-case `WaterBlockBucket` object-overhead testing (§13.1, §13.2, §14.2):** Explicitly required accounting for object headers, 8-byte alignment padding, references, and backing array headers, and added a worst-case synthetic checkerboard/multi-body bucket test.
5. **Canonical deterministic ID allocation table (§12, §14.2):** Documented exact sort keys for every ID namespace across Pass 2 → Pass 4b (prohibiting hash/thread iteration order) and added a shuffled-order permutation test.
6. **Edge-clamped TWI note (§10.1):** Reiterated explicitly that V7 uses nominal grid geometry rather than a fully area-corrected geographic grid.
- All accepted Rev 11 contracts preserved unchanged.

---

## 1. Purpose and Scope

### 1.1 Purpose
This specification eliminates architectural, algorithmic, and integration ambiguity for **E5.5 Hydrology** (generation version **V7**) in Journal-MC, ensuring:
- Strict isolation from frozen **V1–V6** terrain, geography, biome, tint, and save behavior.
- Clear distinction between the primary marine basin, disconnected secondary inland seas, inland lakes, elevated alpine tarns, rivers, wetland peat pools, and dry terrain.
- Deterministic endorheic drainage inside the raised finite-world perimeter.
- Strictly acyclic 4-pass initialization with provably cycle-free Priority-Flood + D8 routing.
- A single authoritative water-surface & voxel-coordinate contract replacing global `SEA_LEVEL = 62` assumptions.
- Exact 4-connected river rasterization, lateral channel containment, monotone post-interpolation validation, atomic nested-safe lake containment, calibrated wetness modeling, and complete consumer integration.

### 1.2 In Scope (E5.5 / V7)
- Inactive `HYDROLOGY_GENERATION_VERSION = 7` gate and dedicated `generateChunkV7()` path.
- Immutable, seed-deterministic `WorldHydrologyField` constructed once per `TerrainGenerator` instance.
- Connected downhill river networks, tributary junctions, river mouths, stepped waterfalls, laterally contained channels, and zero dry active channel blocks.
- Independent water-surface elevations for inland seas, endorheic lakes, and qualifying Tier-3 alpine **Mirror Tarn** lakes.
- Drainage-coupled wetness and shallow peat pools in **Static Moor** (reusing `Blocks.WATER`).
- Subtle valley routing bias toward genuine **Lantern Valley** corridors without altering `baseY`.
- Consumer integration **inside V7 only** (terrain, surfaces, ice, flora, trees, structures, spawn, water rendering compatibility).

### 1.3 Explicitly Out of Scope
- Modifying V1–V6 generation, `BiomeSampler.evaluateV6Scores()`, `WorldGeographyField` outputs, or existing V1–V6 save hashes.
- Reopening E5.4 biome scoring or geography invariants.
- Dynamic fluid physics, infinite-source depletion, river discharge simulation, or pressure equalization (`FluidPhysicsManager` stays unchanged).
- Underground cavern water (`Y=9..11`, separate system).
- New fluid or peat block types / texture atlas slots (reuse `Blocks.WATER` + `BiomeTintMap` tints).
- Partial-height / sloped-water custom meshes (1-block stepped drops accepted initially pending Stage 6 visual review).
- Artificial drainage cuts through the finite-world mountain perimeter wall.

---

## 2. Repository Baseline and Evidence

### 2.1 Git & Engine Baseline `[Observed]`

| Item | Verified Value | Source Reference |
| :--- | :--- | :--- |
| Branch / HEAD | `main` / `c3eb7724f524fc3ba20bff80d8f8e8f32396aa75` | `git branch --show-current`, `git log -n 5 --oneline` |
| Working tree | Clean prior to `E5_5_HYDROLOGY_AUDIT.md` | `git status -s` |
| `CURRENT_GENERATION_VERSION` | `6` (`GEOGRAPHY_BIOME_GENERATION_VERSION = 6`) | [WorldConfiguration.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/WorldConfiguration.java#L37-L40) |
| `DEFAULT_GENERATION_VERSION` | `1` (`LEGACY_GENERATION_VERSION = 1`) | [WorldConfiguration.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/WorldConfiguration.java#L41-L45) |
| Finite world dimensions | `2500 × 2500 × 256` (`157 × 157 = 24,649` chunks; `16 × 256 × 16` voxels/chunk) | [WorldConfiguration.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/WorldConfiguration.java#L23-L25), [EngineConstants.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/EngineConstants.java#L11-L16) |
| Global sea level | `TerrainGenerator.SEA_LEVEL = 62` | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L38) |
| Existing water voxel convention | Solid top at `surfaceY`; water cubes at `surfaceY + 1 .. SEA_LEVEL` inclusive; surface lowered `-0.1f` (`y + 0.9f`) | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1257-L1261), [ChunkMeshBuilder.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/ChunkMeshBuilder.java#L267-L272) |
| `WorldGeographyField` grid | `251 × 251 = 63,001` cells (`step = 10`, clamped to `2499`), `51 B/cell = 3,213,051 B (3.06 MiB)` | [WorldGeographyField.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/WorldGeographyField.java#L249-L290) |
| Registered water block | `Blocks.WATER` (`legacyId = 10`, `fluid = true`, `solid = false`, `transparent = true`, `LEVEL 0..7`, slot `11`) | [Blocks.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/block/Blocks.java#L41-L42), [BlockTextureSlots.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/block/BlockTextureSlots.java#L42) |
| Registered ice block | `Blocks.PACKED_ICE` (`legacyId = 28`, solid, opaque, slot `34`) | [Blocks.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/block/Blocks.java#L95-L96) |
| Unused fluid property | `BlockProperties.WATERLOGGED` defined, **not attached to any registered block** | [BlockProperties.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/block/BlockProperties.java#L31) |

### 2.2 Missing / Out-of-Date Repository Documentation Limitations `[Observed]`

> [!WARNING]
> **`E5_4_CLOSEOUT_AND_E5_5_HANDOFF.md` and `E5_4_TECHNICAL_DESIGN.md` are absent from this repository and its git history.**  
> Recursive search and `git log --all --full-history -- "*E5_4*" "*HANDOFF*" "*TECHNICAL_DESIGN*"` returned only [docs/PRE_E5_4_BIOME_AUDIT_REPORT.md](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/docs/PRE_E5_4_BIOME_AUDIT_REPORT.md) (written at HEAD `a679655`, prior to E5.4 commit `c3eb772`) and inline Javadoc references to *"Rev 5.2.1"*.  
> All E5.4 contracts in this specification are reconstructed strictly from committed source code at `c3eb772`. No undocumented requirements from missing files are invented.

> [!NOTE]
> **Other root architecture/roadmap documents predate E5.4/E5.5 `[Observed]`:**  
> - [CURRENT_ARCHITECTURE.md](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/CURRENT_ARCHITECTURE.md) (`16,616 B`, `2026-12-27`) is a Phase 0 snapshot of branch `docs/phase0-integration-assessment` (`eef1c18`, `generationVersion = 1`) recording **what existed then**. It is intentionally left unedited during Stage 0 so it never misrepresents unimplemented V7 features as active.  
> - [DEVELOPMENT_ROADMAP.md](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/DEVELOPMENT_ROADMAP.md) (`69,558 B`, `2026-12-27`) covers through V1/V2 planning and does not yet contain E5.4/E5.5 entries. [E5_5_HYDROLOGY_AUDIT.md](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/E5_5_HYDROLOGY_AUDIT.md) is the authoritative Stage 0 specification and staged roadmap for E5.5 until Stage 1+ implementation updates tracked docs.  
> - **Benchmark harness present `[Observed]`:** [EnginePerformanceBaseline.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/test/EnginePerformanceBaseline.java) (`830` lines, standalone runner excluded from `MasterTestSuite`) exists for chunk snapshot/mesh/serialize/save baselines, but **no V7 `WorldHydrologyField` Java implementation or V7 benchmark exists yet**.

### 2.3 Live Read-Only Evidence Across 6 Canonical Seeds `[Observed]`

Executed on HEAD `c3eb772` against `build/classes/java/main` with `-ea -Djava.awt.headless=true` across `20261223`, `8847291034`, `12345`, `987654321`, `424242`, `777888999` (`378,006` coarse cells):

- **`GeographyBiomeV6Test` (PASSED):** `3,213,051 B (3.06 MiB)`, `geo=ebc5ffac12..`, `grid=9a5bb71c1f..`, `0` resolver/tint mismatches, `0` dry oceans, `0` `driftcoast > 80m`, `0` invalid `mirror_tarn`, `6/6` seeds pass 9-biome presence.
  - Per-biome coverage: `plains 19.06%`, `forest 15.74%`, `mountains 19.49%`, `desert 9.06%`, `ocean 13.69%`, `driftcoast 6.63%`, `static_moor 8.54%`, `stormwood 6.62%`, `lantern_valley 1.12%`, `mirror_tarn 0.04%` (`150` cells).
  - §6B metrics: `driftcoast gentle-shore 99.49%`, `driftcoast <= 60m 93.74%`, `mirror_tarn cold Tier-3 86.71% (150/173)`, `lantern_valley sheltered 97.55% / flat 7.72%`, `static_moor dry 0.00% / steep 1.09%`, `stormwood medianY 100`, `desert submerged 0.00%`, `mountains Y>=126 99.60%`.
- **`Stage6SurfaceMaterialsTest` (PASSED):** `driftcoast gravel 3.11%`, `plains inland sand 0.00%`, `forest inland sand 0.00%`, `stormwood moss 36.29% (6 blocks)`, `desert non-sand variety 27.12% (6 blocks)`, `inland bed sand 0.00%`.
- **Scratch Probe [HydrologyAuditProbe.java](file:///C:/Users/aadhi/.gemini/antigravity/brain/ca04696b-b6cf-4edf-bfb5-224278a1c9b8/scratch/HydrologyAuditProbe.java) (read-only, outside repo):**
  - `TerrainGenerator + WorldGeographyField` avg init: **`504.4 ms`** (`324.8–967.0 ms` across 6 seeds).
  - **Rivers (noise zero-crossing):** `14,428` cells total — **`45.84%` dry (`> Y=62`, `6,614` cells)**, range `40.6%–52.5%` per seed; elevation `[47.1..132.8]`, `p50=61.4`, `p90=88.5`; `riverStrength p10=0.383`.
  - **River connectivity & pits:** **`739`** disconnected 8-connected components (`84–149`/seed); **`568` (`76.9%`)** never touch qualifying ocean; **`174`** dry 8-neighbor local minima (`1.21%`); **`355`** dry river-only pits.
  - **Submerged basins (`preRiverY <= 62`):** `main = 6` (`26,000` cells), `secondary = 17` (`25,761` cells, area ratio `0.39–2.03×` primary), `inlandDep = 827` (`15,095` cells).
  - **Alpine basins:** `T1 = 42`, `T2 = 15`, `T3 = 20` (`T3` spillY `[96.5..217.1]`, `p50=183.4`; `maxDepDepth [4.3..26.2]`, `p50=9.9`). **Seed `20261223` has `T1=3, T2=2, T3=0` (`0` `mirror_tarn` cells).**
  - **Mirror Tarn:** `150` cells total; `preY [102.4..212.4, p50=174.7]`; `depDepth > 0` for `100.0%` (`[2.3..26.2]`); **`0` submerged** (`postY <= 62 = 0`, `preY <= 62 = 0`).
  - **Lantern Valley:** `4,238` cells; `4.13%` (`175`) in river channel; `29.45%` (`1,248`) within 30m of a river cell.
  - **Static Moor:** `32,266` cells; `0.00%` dry; `1.09%` (`352`) steep (`> 0.40`); `34.81%` (`11,232`) `depressionDepth > 0`; `4.01%` (`1,294`) in river channel.
  - **Perimeter wall (outer ring):** `6,000 / 6,000` cells dry (`sub <= 62 = 0`), `minY = 90.7`, `avgY = 123.4`, `maxY = 164.8`.
  - **121-chunk voxel scan (`20261223`, `30,976` columns):** `waterAtY=62 = 7,423`, **`waterAboveY=62 = 0`**, `caveWater(Y=1..15) = 3,303`, `iceSurfaceAbove62 = 46` (from `highGlacier`), river cols `1,052` wet / `416` dry (`28.3%` dry).
  - **Seed `20261223` `preRiverY` depressions (ocean-seeded):** `>0m = 21,179 (33.6%)`, `>2m = 10,157 (16.1%)`, `>5m = 3,845 (6.1%)`, `max = 16.1m`.

---

## 3. Existing Architecture and Integration Points `[Observed]`

### 3.1 Verified Defect Summary

| ID | Confirmed Defect | Source Location |
| :--- | :--- | :--- |
| **HYD-01** | Noise rivers taper `riverStrength` over `Y=72..110` while water stops at `Y=62`, carving **`45.84%` dry trenches** | [RegionalTerrainV3.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L303-L326), [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1257-L1261) |
| **HYD-02** | `739` disconnected river components with no flow graph, direction, or tributary hierarchy | [RegionalTerrainV3.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L301-L304) |
| **HYD-03** | Boundary shaping (`edgeDist < 240`) runs **after** river carving, lifting rivers up to `Y=132.8` and creating `174` dry local minima & `355` dry river pits | [RegionalTerrainV3.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L339-L344), [L455-L460](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L455-L460) |
| **HYD-04** | `76.9%` (`568/739`) of river components fail to reach qualifying ocean | Probe output; `RegionalTerrainV3` noise rivers |
| **HYD-05** | Global `SEA_LEVEL = 62` water-fill loops make surface water above `Y=62` impossible (`waterAboveY=62 = 0`) | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L607-L619), [L858-L864](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L858-L864), [L1257-L1261](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1257-L1261) |
| **HYD-06** | `mirror_tarn` has `0` submerged cells across all 6 seeds (`150` dry cells at `Y=102.4..212.4`) | `GeographyBiomeV6Test` & probe |
| **HYD-07** | Mirror Tarn ice checks (`frozenTarnEdge`, `freezeSurface`) require `surfaceY <= SEA_LEVEL (+2)` — **unreachable dead code in V6** | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1123), [L1258](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1258) |
| **HYD-08** | `17` secondary seas (`25,761` cells) and `827` inland depressions (`15,095` cells) all fill flat to `Y=62` without independent water levels | [WorldGeographyField.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/WorldGeographyField.java#L294-L355), [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1257-L1261) |
| **HYD-09** | Raised perimeter (`Y=90.7..164.8`) creates a completely closed endorheic world (0 ocean border exits) | [RegionalTerrainV3.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L32), [L339-L344](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L339-L344) |
| **HYD-10** | Hard-coded `SEA_LEVEL` checks across surface material, flora, trees, 2×2 Dark Oak, `SpawnLocator`, and `StructurePlacementManager` | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1374-L1779), [SpawnLocator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/SpawnLocator.java#L158), [StructurePlacementManager.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/structure/StructurePlacementManager.java#L238) |
| **HYD-11** | Cavern water (`Y=9..11`) is independent of surface hydrology | [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L568-L572), [L813-L817](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L813-L817), [L1207-L1211](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1207-L1211) |
| **HYD-12** | *(Latent hypothesis)* `ChunkMeshBuilder.buildWaterBlock()` lowers top corners by `topOffset = -0.1f`; untested on stepped 1-block river drops | [ChunkMeshBuilder.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/ChunkMeshBuilder.java#L267-L272) |
| **HYD-13** | Duplicate river math in `RegionalTerrainV3.computeRawHeight()` and `sampleDetail()` | [RegionalTerrainV3.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L303-L326), [L420-L448](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L420-L448) |

### 3.2 Existing Subsystem Inventory `[Observed]`
- **`TerrainGenerator`:** Owns `ClimateSampler`, `BiomeSampler`, `RegionalTerrainV3`, `TerrainModifierPipeline` (frozen for V6), `FloraEcologyModel` (V4+), `WorldGeographyField` (V6+), and `StructurePlacementManager`.
- **`WorldGeographyField`:** Pure immutable `251×251` field (`51 B/cell`) built from `preRiverY`, `cont`, `valleyDepth`, and `edgeWall`. Uses **4-connected** BFS for marine components (`FLAG_MAIN_OCEAN`, `FLAG_SECONDARY_OCEAN`, `FLAG_INLAND_DEPRESSION`) and **4-connected** minimax Dijkstra Priority-Flood (`computeMinimaxPriorityFlood()`, line `599`), **8-connected** chamfer distances, `riseDirs*`, `shoreContinuity`, `tpi30`, `tpi60`, `slope`, `relief60`, `ridgeConvexity`, `depressionDepth` (`filled[]` discarded after build), `submergedBasinId`, and `alpineBasinId` (Tiers 1–3).
- **`ChunkGenerator` / `ChunkManager`:** Worker pool calls `ChunkGenerator.generateChunk(pos)` → disk load (`ChunkPersistence`) or `TerrainGenerator.generateChunk()` → partial chunk sanitization → delta overlay.
- **`ChunkMeshBuilder` / `ChunkNeighborhood` / `ChunkRenderer` / `GameRenderer` / `chunk_fragment.glsl`:** Translucent water pass meshes `Blocks.WATER` at any `Y ∈ [0..255]`, skips unloaded interior horizontal chunk walls (`!isNeighborLoaded()`, line `254`), lowers surface top corners `-0.1f`, packs `(depth/8, shoreline, overhangAO, skyVis)` into existing 52-byte vertex layout, applies `BiomeTintMap` layer `2`, and renders M4 3-octave waves, Beer-Lambert depth (`0.30..0.92`), Fresnel sky/cloud reflection, shoreline foam, and Snell underwater underside.
- **`FluidPhysicsManager`:** Runtime-only `LEVEL 0..7` queue triggered exclusively by `onBlockChanged()` (max 64 updates / 2 ticks, chunk-loaded & bounds-checked). Never runs passively on generated chunks.
- **`ChunkSerializer` V3 / `WorldMetadata` / `WorldSaveManager`:** Paletted Deflate persisting UTF state names (`water`, `water[level=N]`) at any `Y`, plus `generationVersion` in binary save headers and `world_metadata.json`.
- **`PhysicsSystem` / `CollisionDetector` / `SpawnLocator`:** Full-body 3-point `.isWater()` checks (feet, mid, eye), drag `0.80`, swim/sink velocities, water ledge step-up; `SpawnLocator` rejects submerged/water spawns.

---

## 4. V7 Architecture `[Proposed]`

### 4.1 Explicit Generation Dispatch & Frozen V1–V6 Isolation

```text
TerrainGenerator.generateChunk(cx, cz)
    ├── V1–V2: frozen legacy path (unchanged)
    ├── V3:    frozen generateChunkV3() (unchanged)
    ├── V4–V6: frozen generateChunkV4() (unchanged — resolveV4SurfaceMaterial,
    │          resolveV6Surface, placeGroundFloraV4, generateTreesCrossChunkV4 untouched)
    └── V7:    new dedicated generateChunkV7() (hydrology-aware, consumes WorldHydrologyField)
```

**Isolation rules:**
1. **`WorldConfiguration`:** Add `HYDROLOGY_GENERATION_VERSION = 7`. Keep `CURRENT_GENERATION_VERSION = 6` until Stage 7 explicit approval.
2. **`RegionalTerrainV3`:** Add immutable boolean flag `hydrologyV7` (`false` for V3–V6). When `true`, skip block 4 (noise river carving) inside both `computeRawHeight()` and `sampleDetail()`. **Zero** behavior change for V3–V6.
3. **`BiomeSampler`:** Keep `evaluateV6Scores()` **completely untouched**. Any future V7 water-aware biome logic must live in a separate V7-gated `evaluateV7Scores()` method.
4. **Modifier-pipeline contract:** Both `WorldGeographyField` and `WorldHydrologyField` build **once** inside `TerrainGenerator`'s constructor strictly **after** `modifierPipeline.freeze()`, reading post-modifier uncarved `baseY`. Authored `TerrainModifier` height adjustments are reflected automatically at world init with zero per-chunk rebuilds.
5. **Version-neutral reuse only:** `generateChunkV7()` may call pure version-neutral utilities (bedrock/cave/vein math, tree crown builders, `clamp01`/`smoothstep`), without refactoring frozen V1–V6 callers.
6. **Read-only E5.4 consumption:** V7 consumes `WorldGeographyField` strictly via its public getters. `WorldGeographyField` is never mutated.

### 4.2 Strictly Acyclic 4-Pass World Initialization Sequence (V7)

```mermaid
flowchart TD
    B["Uncarved baseY (RegionalTerrainV3 hydrologyV7=true + frozen TerrainModifierPipeline)"] --> WGF["WorldGeographyField (frozen E5.4 contract)"]
    WGF --> P1["Pass 1: Provisional 8-conn Priority-Flood (PRIMARY_OCEAN seeded) + CandidateBasin discovery & rawSpillY"]
    P1 --> P2["Pass 2: Nested-Safe Atomic 1-block Lake Registration (claimedBlockOwner barrier) → acceptedBodyId[] & WaterBodyRecord[]"]
    P2 --> P3["Pass 3: Partitioned Flat Resolution (routeFilledY, ownerKey), 5-tuple rank + D8 receiver[], Canonical sinkId, Kahn accumRunoff[]"]
    P3 --> P4["Pass 4: 4a River Extraction/Raster/Levee/Validator + 4b Static Moor WETLAND_POOL Registration (immutable buckets)"]
    P4 --> CHV7["generateChunkV7(cx, cz) (immutable, lock-free, order-independent)"]
```

### 4.3 `TerrainGenerator` V7 Read API
- `public boolean isHydrologyV7()`
- `public WorldHydrologyField getHydrologyField()` (`null` on V1–V6)
- `public WaterSample sampleWaterAt(int wx, int wz)` — on V7 combines `WorldHydrologyField.queryRawWater(wx, wz, baseYInt)` with `finalTerrainY` (§5.4); on V1–V6 **throws `IllegalStateException`**.
- `public int getWaterSurfaceY(int wx, int wz)` — convenience returning `sampleWaterAt(wx, wz).waterSurfaceY()` (`NO_WATER` when dry/unregistered).

---

## 5. Hydrological Terminology and Data Contracts `[Proposed]`

### 5.1 Core Terminology
- **Coarse cell:** Node `(ix, iz)` on the `251 × 251` grid (`idx = iz * 251 + ix`, `step = 10` blocks, world coords `(Math.min(ix * 10, width - 1), Math.min(iz * 10, depth - 1))`).
- **Terminal cell:** Any coarse cell with `receiver[u] == -1` (stops D8 traversal).
- **Disjoint identifier namespaces (`C1`, Phase 3 Option A — NEVER interchangeable):**
  - **`bodyId`** (`0` reserved for `PRIMARY_OCEAN`, `1..B` Pass 2 seas/lakes, `B+1..B+R_net` Pass 4a connected **`RIVER`** networks / `riverBodyId`, `B+R_net+1..B+R_net+P` Pass 4b `WETLAND_POOL`s, `-1` none): indexes `waterBodies` (`List<WaterBodyRecord>`). Every `RawWaterQuery` / `WaterSample` resolves a real `waterBodies` index here (`-1` iff `NONE`).
  - **`segmentId`** (`0..R_seg-1`, `-1` for non-river bodies): indexes `riverSegments` (`List<RiverSegment>`). **Never reused as `bodyId`.** Multiple segments (mainstem, tributaries, and narrow spillway connectors) share one parent `riverBodyId` (`WaterBodyRecord.kind == RIVER`).
  - **`componentId`** (`0..C-1`, `-1` none): indexes `bodyComponents` (`List<BodyComponentRecord>` — coarse routing lobes of accepted Pass 2 bodies only; empty for `RIVER` and `WETLAND_POOL`).
  - **`sinkId`** (`0` reserved for `PRIMARY_OCEAN`, `1..S_wet` **physically terminal** inland-sea/lake components incl. downgraded `SPILLWAY_UNREALIZED`, `S_wet+1..S-1` closed `DRY_MICRO_DEPRESSION` cells): indexes dense `sinks` (`List<SinkRecord>`). **Never shares a numeric contract with `bodyId`.**
  - **`traceId`** (`0..T-1`, `-1` none): indexes `spillwayTraces` (`List<SpillwayTraceRecord>`).
  - **`watershedId`:** Semantic name for the propagated per-cell **physical** terminal `cellSinkId[u]` (`{u : cellSinkId[u] == k}`), **always** indexing `sinks`, never `waterBodies`.
- **Wetted column:** Integer block `(wx, wz)` belonging to a registered water body **with** `finalTerrainY < waterSurfaceY`.

### 5.2 Explicit Connectivity Policy Matrix

| Operation | Connectivity | Policy & Rationale |
| :--- | :---: | :--- |
| **Drainage routing** (Priority-Flood, flat BFS, D8 receiver) | **8-connected (D8)** | Permits realistic diagonal downslope drainage without staircase artifacts. |
| **Water-body identity & merging** (primary ocean, inland seas, lakes, peat pools) | **4-connected (cardinal)** | Matches V6 `WorldGeographyField` 4-connected marine BFS. Basins touching only diagonally stay **distinct** water bodies. |
| **Lake containment & rim sealing** (block-level validator) | **4-conn fill + 8-nbr leak check** | Wetted lake expands 4-connected; a diagonal outside block below `waterSurfaceY` counts as a **leak unless both** cardinal bridge blocks `(x+dx, z)` and `(x, z+dz)` are `>= waterSurfaceY`. |
| **River continuity & voxel rasterization** | **4-connected voxel mask** | Supercover bridge + Euclidean disk dilation (§8.2) guarantees an unbroken 4-connected voxel mask across diagonal bends. |

### 5.3 Enumerations & Separate `RawWaterQuery` vs `WaterSample` Records

```java
public enum SinkKind {
    NONE,
    PRIMARY_OCEAN,          // Reserved sinkId = 0 (isPresent = false when world has no primary ocean)
    SECONDARY_INLAND_SEA,   // Terminal component of disconnected FLAG_SECONDARY_OCEAN
    ENDORHEIC_LAKE,         // Terminal component of closed inland depression passing criteria & containment
    ALPINE_TARN,            // Terminal component of Tier-3 FLAG_ALPINE_BASIN_COHERENT passing criteria & containment
    DRY_MICRO_DEPRESSION    // Closed dry/divide flat failing criteria or containment (NO water, bodyId = -1)
}

public enum WaterBodyKind {
    NONE, PRIMARY_OCEAN, INLAND_SEA, INLAND_LAKE, RIVER, WETLAND_POOL
}

public enum CoarseCellOwnership {
    UNOWNED,          // 0 blocks in the cell's Voronoi tile belong to any accepted body
    PARTIALLY_OWNED,  // >= 1 block claimed, but < 100% of tile OR > 1 distinct bodyId (multi-body uses ownerKey = -2, acceptedBodyId = -1)
    FULLY_OWNED       // 100% of tile blocks belong to a single accepted bodyId
}

public enum OutletState {
    NONE_TERMINAL,          // (1) No proven block-level spillway; physically & logically terminal
    SPILLWAY_UNREALIZED,    // (2) Pass 3 proved a sill, but Pass 4 failed carving/containment/wetted-sink reach -> downgraded to physically terminal!
    CARVED_SPILLWAY,        // (3) Physically carved, laterally contained spillway (incl. narrow low-runoff connector or W==62 ocean sill)
    RIVER_CONNECTED_OUTLET  // (4) Physically carved spillway connected directly into an active RiverSegment (>= STREAM_THRESHOLD)
}

public enum DrainKind {
    ACTIVE_RIVER,   // First downstream cell with isRiverCell == true
    WATER_BODY,     // First downstream cell with acceptedBodyId >= 0
    TERMINAL_DRY    // Reached DRY_MICRO_DEPRESSION with no river or lake encountered
}

public record RawWaterQuery(
    WaterBodyKind kind,
    int bodyId,           // -1 NONE | 0 PRIMARY_OCEAN | 1..B sea/lake | B+1..B+R_net riverBodyId | B+R_net+1..+P pool
    int segmentId,        // -1 for non-river bodies | 0..R_seg-1 owning RiverSegment (incl. spillway connectors)
    int waterSurfaceY,    // Top water block Y index; NO_WATER (Integer.MIN_VALUE) when NONE
    int hydroBedTargetY,  // Integer bed/bank/levee modification target (equals baseYInt if unchanged)
    int bankHeightY,      // Reference bank/levee height along rivers/pools, else baseYInt
    boolean isChannelCore // true iff inside carved river / spillway wetted core
) {
    public static final int NO_WATER = Integer.MIN_VALUE;
}

public record WaterSample(
    WaterBodyKind kind,
    int bodyId,           // Indexes waterBodies() for ALL 5 water kinds (-1 iff NONE)
    int segmentId,        // -1 for non-river bodies | 0..R_seg-1 for RIVER
    int waterSurfaceY,    // Top water block Y index; NO_WATER when NONE
    int baseYInt,         // Uncarved integer post-modifier terrain height
    int finalTerrainY,    // Final integer solid bed/surface block index (== computeHeight())
    int waterDepth,       // isWetted ? (waterSurfaceY - finalTerrainY) : 0
    int bankHeightY,
    boolean isWetted      // true iff kind != NONE && finalTerrainY < waterSurfaceY
) {}
```

### 5.4 Authoritative Voxel Coordinate Convention & Integerization Rule (Resolves B-4)

Matching HEAD [TerrainGenerator.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/TerrainGenerator.java#L1257-L1261) and [ChunkMeshBuilder.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/ChunkMeshBuilder.java#L267-L272):

- **Solid surface/bed voxel:** Top solid block occupies integer voxel index **`y = finalTerrainY`** (world-Y cube `[finalTerrainY, finalTerrainY + 1]`).
- **Water column voxels:** When `isWetted == true` (`finalTerrainY < waterSurfaceY`), `Blocks.WATER` (or top `PACKED_ICE` when frozen) occupies integer voxel indices **`finalTerrainY + 1 .. waterSurfaceY` inclusive**.
- **`waterSurfaceY` meaning:** **`waterSurfaceY` IS the voxel index of the TOP water block** (cube `[waterSurfaceY, waterSurfaceY + 1]`; rendered plane sits at **`waterSurfaceY + 0.9`** due to `ChunkMeshBuilder`'s `topOffset = -0.1f`).
- **Exact block depth:** `waterDepth = waterSurfaceY - finalTerrainY` equals the exact count of water voxels placed.
- **Concrete example (`waterSurfaceY = 62`):**
  - `finalTerrainY = 60` → solid bed at `y = 60`, water blocks at `y = 61` and `y = 62` (`waterDepth = 2`, rendered surface `y = 62.9`).
  - `finalTerrainY = 62` → solid block at `y = 62`, **zero** water blocks (`isWetted = false`, dry shoreline/beach).
- **Single integerization helpers (applied once before Pass 2 containment, carving, and voxel fill):**
  - **Terrain block Y:** `baseYInt(wx, wz) = Math.clamp((int) Math.round(rawBaseY(wx, wz)), 40, 245)` (matches `RegionalTerrainV3.clampHeight()`).
  - **Water-surface block Y:** `floorToBlockY(double rawY) = (int) Math.floor(rawY)`.

### 5.5 Non-Circular Evaluation Order & Water-Surface Semantics

```text
1. baseY / baseYInt(wx, wz) = RegionalTerrainV3(hydrologyV7=true) + frozen modifiers  [no hydro dep]
2. WorldGeographyField      = built from coarse baseY                                 [no hydro dep]
3. WorldHydrologyField      = built from WorldGeographyField + block-level baseYInt   [never calls computeHeight()]
                              → produces RawWaterQuery(kind, bodyId, waterSurfaceY, hydroBedTargetY, ...)
4. finalTerrainY(wx, wz)    = computeHeightV7(wx, wz) = applyHydroBedBankLevee(baseYInt, rawQuery)
5. WaterSample(wx, wz)      = combine(rawQuery, baseYInt, finalTerrainY)
```

| Water Classification | Required `waterSurfaceY` | Bed / Depth / Bank Contract |
| :--- | :--- | :--- |
| **`PRIMARY_OCEAN`** | Fixed **`SEA_LEVEL (62)`** | Wetted iff `finalTerrainY < 62`; uncarved marine bed. |
| **`INLAND_SEA`** | Validated **`sea.waterSurfaceY`** (`floorToBlockY(rawSpillY)`) | Wetted iff `finalTerrainY < sea.waterSurfaceY`. Never defaulted to `62`. |
| **`INLAND_LAKE`** | Validated **`lake.waterSurfaceY`** (`floorToBlockY(rawSpillY)`) | Wetted iff `finalTerrainY < lake.waterSurfaceY` (endorheic lakes & Tier-3 tarns). |
| **`RIVER`** | Locally monotone integer **`river.waterSurfaceY(wx, wz)`** | Carving enforces `finalTerrainY <= waterSurfaceY - 1` on wetted core; lateral banks satisfy §8.3. |
| **`WETLAND_POOL`** | Validated **`pool.waterSurfaceY`** | Shallow `1–2` block pool; wetted iff `finalTerrainY < pool.waterSurfaceY` & rim-contained. |
| **`DRY_DEPRESSION`** / **`UNREGISTERED_LOW_TERRAIN`** | **`NO_WATER` (`Integer.MIN_VALUE`)** | `isWetted = false`; even if `finalTerrainY <= 62`, **zero automatic water filling**. |

- **Out-of-world coordinates:** return dry `WaterSample(NONE, -1, -1, NO_WATER, 0, 0, 0, 0, false)`.
- **Invalid/missing registration:** fail fast with `IllegalStateException` during build/validation — never fall back to `62`.
- **Overlap precedence:** `PRIMARY_OCEAN` → `INLAND_SEA` → `INLAND_LAKE` → `RIVER` (clamped `>= targetSink.waterSurfaceY`) → `WETLAND_POOL` → `NONE`.

---

## 6. Basin Classification and Water Registration `[Proposed]`

### 6.1 Authoritative Three-Tier Taxonomy (Unified Single Source of Truth)

| Classification | Source Candidate Rule | V7 Qualification Thresholds | Water-Surface Ownership |
| :--- | :--- | :--- | :--- |
| **`PRIMARY_OCEAN`** | `FLAG_MAIN_OCEAN` (`submergedBasinId == 0`; 1/seed, 26,000 cells across 6 seeds) | Always accepted (single global marine basin) | Fixed `62`; `bodyId = 0`; `sinkId = 0` |
| **`INLAND_SEA`** | Disconnected `FLAG_SECONDARY_OCEAN` (17 basins / 25,761 cells across 6 seeds) | V6 coarse (`area >= 500`, `meanDepth >= 2.0`, `meanCont <= -0.20`) **AND** §9.2 block containment (`wettedBlocks >= 500`, `maxDepth >= 2`) | Independent `floorToBlockY(rawSpillY)` (mathematically `>= 62` since V6 secondary cells start `<= 62`) |
| **`INLAND_LAKE` (Alpine Tarn)** | Tier-3 `FLAG_ALPINE_BASIN_COHERENT` (`area >= 4`, `min(w,h) >= 2`) | `maxDepth >= 2` *(provisional)*, `wettedBlocks >= 64` *(provisional)*, §9.2 containment. **0 Tier-3 basins on `20261223` is valid.** | Independent `floorToBlockY(rawSpillY)` (`> 62`) |
| **`INLAND_LAKE` (Endorheic / Lowland)** | Closed depression (`depressionDepth > 0` or `FLAG_INLAND_DEPRESSION`) not claimed by higher body | `coarseArea >= 4` *(provisional)*, `maxDepth >= 2` *(provisional)*, `wettedBlocks >= 64` *(provisional)*, §9.2 containment | Independent `floorToBlockY(rawSpillY)` |
| **`DRY_MICRO_DEPRESSION`** | Closed depression failing any criterion above | Rejected atomically | **`WaterBodyKind.NONE`** (`NO_WATER`; stays dry) |

### 6.2 Immutable Registry Schemas (`WaterBodyRecord`, `BodyComponentRecord`, `SinkRecord`, `SpillwayTraceRecord`, `RiverSegment`)

`bodyId`, `segmentId`, `componentId`, `sinkId`, and `traceId` occupy **five strictly distinct dense namespaces** (`§5.1`, `C1`, Phase 3 Option A). Physical body records never hold drainage-component state (`B1`), `sinks` never shares IDs with `waterBodies` (`B2`), and **`segmentId` is never reused as `bodyId`**.

```java
public record WaterBodyRecord(
    int bodyId,                  // 0 = reserved PRIMARY_OCEAN | 1..B = Pass 2 sea/lake | B+1..B+R_net = RIVER network | B+R_net+1..+P = WETLAND_POOL
    WaterBodyKind kind,
    int sourceGeoBasinId,        // V6 submergedBasinId / alpineBasinId, or -1 if new endorheic / RIVER / WETLAND_POOL
    int waterSurfaceY,           // Authoritative top water block Y index (for RIVER: terminal mouth Y; per-block Y lives on segments)
    int minBedY,
    int maxDepth,
    int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ,
    int wettedBlockCount,
    int targetSinkId,            // For RIVER: terminal wetted SinkRecord.sinkId; else -1
    int mainstemSegmentId,       // For RIVER: root terminal segmentId; else -1
    List<Integer> componentIds,  // Pass 2 bodies only (empty for RIVER and WETLAND_POOL)
    List<Integer> segmentIds     // RIVER networks only (empty for non-river bodies)
) {}

public record BodyComponentRecord(
    int componentId,             // Unique 0..C-1 (ascending bodyId, minCellIdx)
    int bodyId,                  // Owning WaterBodyRecord.bodyId (0..B; never RIVER or WETLAND_POOL)
    int minCellIdx,              // Canonical lowest coarse cell index inside component F
    OutletState outletState,     // Final post-Pass-4 physical state (NONE_TERMINAL | SPILLWAY_UNREALIZED | CARVED_SPILLWAY | RIVER_CONNECTED_OUTLET)
    boolean isTerminal,          // true iff outletState ∈ {NONE_TERMINAL, SPILLWAY_UNREALIZED} OR PRIMARY_OCEAN
    int ownSinkId,               // Dense SinkRecord.sinkId if isTerminal (0 for all PRIMARY_OCEAN lobes); else -1
    int outletTraceId,           // -1 if NONE_TERMINAL; retained diagnostic/carving SpillwayTraceRecord.traceId otherwise
    int outletCellIdx,           // -1 if isTerminal; else proven & carved coarse cell u* ∈ F
    int outletTargetCellIdx,     // -1 if isTerminal; else proven & carved 8-adjacent exterior cell v*
    int outletSegmentId          // -1 if isTerminal or W==62 ocean-direct spillway; else RiverSegment ID (incl. narrow spillway connector)
) {}

public record SinkRecord(
    int sinkId,                  // Dense index 0..S-1 in WorldHydrologyField.sinks() (0 reserved PRIMARY_OCEAN)
    SinkKind sinkKind,           // PRIMARY_OCEAN (0 only), SECONDARY_INLAND_SEA, ENDORHEIC_LAKE, ALPINE_TARN, DRY_MICRO_DEPRESSION
    boolean isPresent,           // false only for reserved sinkId=0 on worlds with zero PRIMARY_OCEAN
    int bodyId,                  // 0 PRIMARY_OCEAN | 1..B terminal sea/lake body | -1 DRY_MICRO_DEPRESSION
    int componentId,             // >=0 terminal sea/lake BodyComponentRecord | -1 multi-lobe PRIMARY_OCEAN or DRY_MICRO_DEPRESSION
    int terminalCellIdx          // >=0 unique min cell s for DRY_MICRO_DEPRESSION | -1 for water-body sinks
) {}

public record SpillwayTraceRecord(
    int traceId,                 // Unique 0..T-1 in WorldHydrologyField.spillwayTraces()
    int componentId,             // Owning BodyComponentRecord.componentId
    int bodyId,                  // Owning WaterBodyRecord.bodyId
    int originCellIdx,           // u* ∈ F
    int targetCellIdx,           // v* (8-adjacent exterior receiver)
    boolean targetsPrimaryOcean, // true iff case (b) W == 62 sill to PRIMARY_OCEAN
    boolean isCarved,            // true iff Pass 4 physically carved unclaimed sill blocks <= W - 1 passing §8.5 retaining walls
    int sillWaterSurfaceY,       // W
    List<Long> blockPath,        // Immutable [w*, r*, ..., e*] encoded as packed (wx, wz) coords (no raw array exposed!)
    int boundSegmentId           // Set once during Pass 4 before freeze; -1 if W==62 ocean-direct or SPILLWAY_UNREALIZED
) {}

public record RiverSegment(
    int segmentId,               // Unique 0..R_seg-1 in WorldHydrologyField.riverSegments() (NEVER used as bodyId!)
    int riverBodyId,             // Parent WaterBodyRecord.bodyId (kind == RIVER; shared across mainstem + all tributaries in one network)
    int parentSegmentId,         // -1 for terminal mainstem entering a wetted sink; else downstream trunk segmentId at registered confluence
    int watershedSinkId,         // Terminal wetted SinkRecord.sinkId (matches waterBodies.get(riverBodyId).targetSinkId())
    boolean isSpillwayConnector, // true iff narrow 1-block low-runoff CARVED_SPILLWAY connector (halfWidth = 0.0, depth = 1)
    int minWaterY,
    int maxWaterY,
    double maxAccumRunoff,
    List<Integer> coarsePath     // Ordered coarse cell indices P(S) defining allowed Voronoi drainage corridor (Phase 2)
) {}
```

**Fail-fast identity consistency invariant (Phase 3):** Every `RiverSegment` satisfies `waterBodies.get(seg.riverBodyId()).kind() == RIVER`, `waterBodies.get(seg.riverBodyId()).segmentIds().contains(seg.segmentId())`, and `waterBodies.get(seg.riverBodyId()).targetSinkId() == seg.watershedSinkId()`. If `seg.parentSegmentId() >= 0`, `riverSegments.get(seg.parentSegmentId()).riverBodyId() == seg.riverBodyId()`. *(Rivers separated by an intervening lake form **distinct** river networks with distinct `riverBodyId`s!)*

*(Note: `WorldHydrologyField.waterBodies()` holds reserved `bodyId = 0` slot as absent/null-free marker via `hasPrimaryOcean()` when no primary ocean exists; callers must check `hasPrimaryOcean()` before reading `PRIMARY_OCEAN`.)*

---

## 7. Drainage Algorithm (`WorldHydrologyField`) `[Proposed]`

### 7.1 Strictly Acyclic 4-Pass Execution & Ownership Mapping
- **Grid:** `251 × 251 = 63,001` cells, `step = 10` blocks, coordinates clamped to `[0, width - 1]` / `[0, depth - 1]`.
- **Pass 1 — Provisional Priority-Flood & Candidate Basin Discovery:**
  - Read `baseY[u] = geo.getPreRiverYAtCell(ix, iz)`.
  - Run 8-connected minimax Priority-Flood seeded strictly at `PRIMARY_OCEAN` (`filledY = 62.0f`). **No-ocean fallback (`M5`):** if zero `FLAG_MAIN_OCEAN` cells exist, `hasPrimaryOcean = false`, reserve `bodyId = 0` / `sinkId = 0` (`isPresent = false`, **never** manufacture ocean water or route cells to `0`), and seed the perimeter numerically at `baseY[u]` solely to compute `filledY[]` for inland depression discovery (perimeter cells remain ordinary `UNOWNED` land in Pass 2–3). Queue order: `(Float.compare(hA, hB), Integer.compare(idxA, idxB))`.
  - Extract 4-connected candidate basins (`FLAG_SECONDARY_OCEAN`, Tier-3 `FLAG_ALPINE_BASIN_COHERENT`, and 4-connected `depressionDepth > 0` components). Record `rawSpillY` (minimum `filledY` on boundary) and provisional saddle cell.
  - Raised perimeter (`Y=90.7..164.8`) is ordinary high terrain — never seeded as an outlet on normal seeds.
- **Pass 2 — Nested-Safe Block Registration & Coarse Ownership Projection:**
  - Pre-claim `PRIMARY_OCEAN` blocks (`claimedBlockOwner(wx, wz) = 0` where connected 4-way to `FLAG_MAIN_OCEAN` centers and `baseYInt < 62`).
  - Sort remaining candidates deterministically: `rawSpillY` desc → `coarseArea` desc → `firstCell` asc (higher basins first).
  - Validate atomically via §9.2 using `claimedBlockOwner` as a **hard barrier** (no subsequent fill may enter, overwrite, or merge an already accepted body).
  - Assign sequential `bodyId >= 1` to each accepted body and stamp its exact block footprint into immutable `claimedBlockOwner`.
  - **Full-tile Voronoi block-to-coarse projection rule (Resolves B1):** Partition `[0..2499] × [0..2499]` into non-overlapping center-aligned tiles owned uniquely by each coarse cell `(ix, iz)` (`ix, iz ∈ [0..250]`):
    - `tileMin(i) = (i == 0) ? 0 : i * 10 - 5`
    - `tileMax(i) = (i == 250) ? 2499 : Math.min(2499, i * 10 + 4)`
    - *(Every block in `[0..2499]²` belongs to exactly one tile: `0` gaps, `0` overlaps.)*
  - Scan **every** block inside `(ix, iz)`'s tile against `claimedBlockOwner`:
    - `0` claimed blocks → **`coarseOwnership[u] = UNOWNED`**, `acceptedBodyId[u] = -1`.
    - `100%` of tile blocks claimed by one `bodyId = b` → **`coarseOwnership[u] = FULLY_OWNED`**, `acceptedBodyId[u] = b`.
    - Otherwise, if **exactly `1` distinct accepted `bodyId = b`** appears inside the tile (`< 100%` of blocks claimed) → **`coarseOwnership[u] = PARTIALLY_OWNED`**, **`acceptedBodyId[u] = b`**, `isMultiBodyTile[u] = false`.
    - Otherwise (**`> 1` distinct accepted `bodyId`s** appear inside the tile) → **`coarseOwnership[u] = PARTIALLY_OWNED`**, **`isMultiBodyTile[u] = true`**, **`acceptedBodyId[u] = -1`** *(no dominant-body override!)*, and record an immutable sparse `MultiBodyTileEntry(cellIdx, sortedDistinctBodyIds)` diagnostic entry.
    - **Routing semantics by ownership class (`UNOWNED` / `PARTIALLY_OWNED` / `FULLY_OWNED`):**
      - **`UNOWNED`:** Ordinary land or rejected depression (`ownerKey = -1`, `routeFilledY[u] = filledY[u]`). Eligible for Pass 4 river extraction (`isRiverCell`).
      - **`FULLY_OWNED`:** Pure interior tile of a single accepted body `b` (`ownerKey = b`, `routeFilledY[u] = body(b).waterSurfaceY`). Routes inside its owning component `F_c`; **excluded** from `isRiverCell`.
      - **`PARTIALLY_OWNED`:** Boundary/shoreline tile containing accepted water plus dry land and/or a second sealed body.
        - *Single-body shoreline tile (exactly one body `b` + dry rim/bank):* Sets `ownerKey = b`, `acceptedBodyId[u] = b`, and `routeFilledY[u] = body(b).waterSurfaceY` as body `b`'s **shoreline routing cell** inside its owning component `F_c`. Adjacent `UNOWNED` land drains into `u` without jumping the shore. `u` can serve as component `c`'s outlet cell `u*` **only** if `proveBlockLevelOutlet(F_c)` (§7.2) proves a real block-level spillway from a wetted block of `b` inside `u` across a `baseYInt == body(b).waterSurfaceY` sill crest — **never** from coarse `routeFilledY` drops alone.
        - *Multi-body tile (`> 1` distinct accepted `bodyId`s inside one Voronoi tile — `MULTI_BODY_DIVIDE`):* Per §9.2, distinct bodies have zero 8-neighbor block contact and are separated inside the tile by solid rim terrain `>= max(waterSurfaceY)`. Assigns sentinel **`ownerKey = -2` (`MULTI_BODY_DIVIDE`)**, **`acceptedBodyId[u] = -1`**, **`routeFilledY[u] = filledY[u]`** (un-lifted Pass 1 elevation — prevents artificially raising a divide tile above neighbors), and **`bodyPriority[u] = 2`** (same tier as non-body terrain). Neither body steals the tile's routing identity, the sparse `multiBodyTiles` list retains the exact sorted `bodyId` set for Stage 3 diagnostics, `ownerKey = -2` never merges into any `ownerKey == 0`, `>= 1`, or `-1` component, and no component may place its `outletCellIdx` on `u` (any wetted block inside `u` cannot prove an outlet through `ownerKey = -2`, logged via `multiBodyOutletSkipped`). Block-level `claimedBlockOwner` keeps every body's voxel footprint 100% intact.
        - **River-extraction exclusion:** Pass 4 strictly checks **`coarseOwnership[u] == UNOWNED`**, so **no** `FULLY_OWNED` or `PARTIALLY_OWNED` cell (single-body *or* `MULTI_BODY_DIVIDE`) can ever host a river centerline!
    - **Block-level placement authority & `PRIMARY_OCEAN` projection invariant (`M3`):** `claimedBlockOwner` + per-body footprints are the sole truth for voxel placement, `acceptedBodyId[]`, `ownerKey[]`, and `coarseOwnership[]` — **never** the raw V6 `FLAG_MAIN_OCEAN` bit alone! For every coarse cell flagged `FLAG_MAIN_OCEAN`:
      - `100%` of tile blocks claimed by `0` → `FULLY_OWNED`, `ownerKey = 0`, `acceptedBodyId = 0`.
      - `1..99%` of tile blocks claimed by `0` and **zero** other bodies → `PARTIALLY_OWNED`, `ownerKey = 0`, `acceptedBodyId = 0` (shoreline lobe of `F_0`, excluded from `isRiverCell`).
      - `>= 1` block claimed by `0` **and** `>= 1` block claimed by another body `b >= 1` → `PARTIALLY_OWNED` (`MULTI_BODY_DIVIDE`), `ownerKey = -2`, `acceptedBodyId = -1` (excluded from `F_0` and `isRiverCell`).
      - **`0` blocks claimed by `0`** (e.g., narrow fringe where `preRiverY <= 62` at the sample yet integerized `baseYInt >= 62` across the tile, or disconnected from 4-connected ocean fill) → **`UNOWNED`**, `ownerKey = -1`, `acceptedBodyId = -1`, `routeFilledY = filledY[u]` (ordinary dry land; **zero** phantom ocean water!). Count recorded in diagnostic `geoOceanCellsUnclaimed`.
      - **Invariant:** `ownerKey[u] == 0` iff `u`'s Voronoi tile has `>= 1` block claimed by `0` and zero blocks claimed by any other body.
  - Set `routeFilledY[u]`:
    - `UNOWNED` (`ownerKey == -1`) or `MULTI_BODY_DIVIDE` (`ownerKey == -2`): Pass 1 `filledY[u]`.
    - `acceptedBodyId[u] == 0` (`PRIMARY_OCEAN`): `62.0f`.
    - `acceptedBodyId[u] == b >= 1` (single-body `INLAND_SEA` / `INLAND_LAKE`): `(float) body(b).waterSurfaceY`.
- **Pass 3 — Partitioned Flat Resolution, D8 Routing, Canonical Sinks & Accumulation:** Runs strictly on finalized `acceptedBodyId[]` and `routeFilledY[]` (§7.2–§7.5). Optional routing-only discount (`<= 0.5` blocks) inside `FLAG_VALLEY_SHELTERED` cells breaks equal-slope ties toward **Lantern Valley** corridors without modifying `baseY`, `routeFilledY`, or `waterSurfaceY`.

### 7.2 Partitioned Flat-Area Resolution & Equal-Height Body Matrix (Resolves B-1 & B4)

> **Critical correction:** Flat components are **NEVER** partitioned by `routeFilledY` alone. Partition strictly into 8-connected maximal components `F` sharing **both exact bit-equal `routeFilledY` AND exact `ownerKey`**, where `ownerKey(u)` is `0` (`PRIMARY_OCEAN`), `b >= 1` (single-body accepted sea/lake `b`), `-1` (`UNOWNED` land / rejected depression), or **`-2` (`MULTI_BODY_DIVIDE` tile)**.

**Complete equal-height adjacency matrix for accepted pairs `(A, B)` (`A.waterSurfaceY == B.waterSurfaceY`, `A.bodyId != B.bodyId`):**

| Pair `(A, B)` at Equal `routeFilledY` | Block-Level Contact | Pass 2 Containment Result | Pass 3 Routing & Ownership Result |
| :--- | :--- | :--- | :--- |
| `PRIMARY_OCEAN` ↔ `PRIMARY_OCEAN` | Any | Single body (`bodyId = 0`) | Same `ownerKey = 0`, single canonical `sinkId = 0` |
| `PRIMARY_OCEAN` ↔ `INLAND_SEA`/`INLAND_LAKE` | Cardinal open water (no solid rim `>= waterY`) | **Rejected/lowered in Pass 2** (no contact allowed with pre-claimed `0`, §9.2) | Never occurs unsealed |
| `PRIMARY_OCEAN` ↔ `INLAND_SEA`/`INLAND_LAKE` | Sealed rim `> 62` (no continuous `baseYInt == 62` sill) | Accepted in Pass 2 | **No block-level outlet:** component stays **terminal** (`isTerminal = true`, `bodyPriority = 0`, dedicated `SinkRecord` `ownSinkId != 0`). No coarse-only ocean drain. |
| `PRIMARY_OCEAN` ↔ `INLAND_SEA`/`INLAND_LAKE` | Continuous sill (`baseYInt == 62`, `claimedBlockOwner == -1`, `len <= MAX_SPILLWAY_SEARCH_BLOCKS`) to `PRIMARY_OCEAN` (`W == 62`) | Accepted in Pass 2 | **Proven block-level outlet (finalized in Pass 4a):** once carved & retaining-wall validated (`OutletState.CARVED_SPILLWAY`, `isCarved = true`), drains into `PRIMARY_OCEAN` via pinned `(u*, v*)` (`isTerminal = false`, `ownSinkId = -1`, `bodyPriority 1 → 0`, propagated `cellSinkId = 0`, `outletSegmentId = -1`) preserving distinct `bodyId`; if uncarvable, downgraded to `SPILLWAY_UNREALIZED` (terminal, own `SinkRecord`, `receiver[u*] = -1`). |
| `PRIMARY_OCEAN` ↔ `INLAND_SEA`/`INLAND_LAKE` | Diagonal only | Sealed iff **both** cardinal bridges `>= waterY`; else rejected in Pass 2 | Sealed: remains distinct terminal component (`ownSinkId != 0`) — no diagonal ocean merge |
| `INLAND_*` (`A`) ↔ `INLAND_*` (`B`) | Cardinal open water OR unsealed diagonal | **Rejected/lowered in Pass 2** (B2 atomic non-collision rule — zero implicit merge!) | Never occurs unsealed |
| `INLAND_*` (`A`) ↔ `INLAND_*` (`B`) | Sealed rim on block level (`>= waterY`), coarse cells 8-adjacent (cardinal or diagonal) | Accepted in Pass 2 | **Sealed separation:** neither body drains across the solid rim into the other; each component resolves `proveBlockLevelOutlet` solely against `UNOWNED` `< waterSurfaceY` or `PRIMARY_OCEAN` at `W == 62`. Distinct `bodyId`, distinct `SinkRecord`! |
| `LAND` (`ownerKey = -1`) or `MULTI_BODY_DIVIDE` (`ownerKey = -2`) ↔ any accepted body | Cardinal or diagonal | Valid shoreline / solid divide | Enters `L_land` / `L_divide` and drains cleanly into adjacent body (`bodyPriority 2 > 0/1`) without merging identities |

**Block-level outlet proof — `proveBlockLevelOutlet(F)` (runs at the start of Pass 3 on finalized Pass 2 state):**
For a partitioned component `F` (`componentId = c`) with `ownerKey == b >= 1` and `W = body(b).waterSurfaceY`, never classify `F` as draining from coarse `routeFilledY[v] < W` alone (a sealed rim `>= W + 1` above a steep dry valley has **no** outlet). Instead:
1. **Candidate sill crests (`C2`):** Enumerate all dry blocks `r` with `claimedBlockOwner(r) == -1` and **`baseYInt(r) == W`** (exact integer spill lip — never `> W`, and never `< W` since §9.2 rejects leaks) that are **4-adjacent** to a wetted block `w ∈ S_b` located inside a coarse cell `originU ∈ F`. **Single-body `PARTIALLY_OWNED` tiles have `ownerKey == b` and therefore belong to `F`, so their shoreline wetted blocks `w` legitimately participate; multi-body `PARTIALLY_OWNED` tiles (`MULTI_BODY_DIVIDE`) have `ownerKey == -2 ∉ F` and are conservatively excluded (incrementing `multiBodyOutletSkipped`) to prevent ambiguous cross-body ownership.**
2. **Bounded 4-connected non-rising spillway trace:** Run BFS from each `(originU, w, r)` over 4-connected blocks `p` with `dist <= MAX_SPILLWAY_SEARCH_BLOCKS` *(provisional: `16` blocks)*, `baseYInt(p) <= curY` (monotonically non-increasing — traverses flat `W` sill plateaus and descends without hopping any ridge bump), inside world bounds, and with `claimedBlockOwner(p) == -1` (except target case (b) below).
3. **Valid outlet target `e` in coarse cell `v`:** Accept `e` **iff** `chebyshevCoarseDist(originU, v) == 1` (`v` is a valid 8-neighbor of `originU`, guaranteeing a genuine D8 edge) **AND** either:
   - **(a) Exterior dry downhill drop:** `claimedBlockOwner(e) == -1`, `baseYInt(e) < W`, **`coarseOwnership[v] == UNOWNED`**, and **`routeFilledY[v] < W`**; **OR**
   - **(b) Sea-level sill to `PRIMARY_OCEAN`:** `W == SEA_LEVEL (62)`, `claimedBlockOwner(e) == 0`, and `acceptedBodyId[v] == 0`, reached strictly across `claimedBlockOwner == -1, baseYInt == 62` sill blocks (`dist >= 1`, zero contact with any non-ocean body).
4. **Deterministic single winner (`M4`, `M6`):** Select **exactly one** winning tuple `(originU*, v*, w*, r*, ..., e*)` minimizing `(dist asc, baseYInt(e) asc, routeFilledY[v] asc, originU asc, v asc, r_z asc, r_x asc, e_z asc, e_x asc)`, and emit one immutable **`SpillwayTraceRecord`** (`traceId`). **Any losing valid spillway traces are discarded — never registered and never carved in Pass 4.** If none exists, `F` has **no** outlet and stays **terminal**.

Assign deterministic `componentId = 0..C-1` (ascending `(ownerKey, minCellIdx)`) to every partitioned component `F` with `ownerKey >= 0`, writing `cellComponentId[u] = componentId` (`-1` for `ownerKey ∈ {-1, -2}`) and populating `WaterBodyRecord.componentIds`. For each partitioned component `F`:
1. **`ownerKey == 0` (`PRIMARY_OCEAN` component `c`):** Every cell is terminal (`receiver[u] = -1`, `flatDistLow[u] = 0`, `flatDistHigh[u] = 0`, `bodyPriority[u] = 0`). `BodyComponentRecord(c, bodyId=0, ..., isTerminal=true, ownSinkId=0, outletTraceId=-1, outletCellIdx=-1, outletTargetCellIdx=-1, outletSegmentId=-1)` — all `PRIMARY_OCEAN` lobes share reserved `sinkId = 0`.
2. **`ownerKey == b >= 1` (Accepted `INLAND_SEA` / `INLAND_LAKE` component `c`):**
   - Run `proveBlockLevelOutlet(F)` independently **per component `F`** (`B1`): if a `MULTI_BODY_DIVIDE` splits body `b` into multiple coarse lobes, each lobe gets its own `BodyComponentRecord` and may be draining while another stays terminal!
   - **If no outlet is proven (`OutletState.NONE_TERMINAL`):** Every cell in `F` is terminal (`receiver[u] = -1`, `flatDistLow[u] = 0`, `bodyPriority[u] = 0`). Allocate a unique dense `SinkRecord` (`ownSinkId = nextWetSinkId++`, starting at `1`, `bodyId = b`, `componentId = c`, `terminalCellIdx = -1`); set `isTerminal = true`, `outletTraceId = -1`, `outletCellIdx = -1`, `outletTargetCellIdx = -1`, `outletSegmentId = -1`.
   - **If a proven outlet `(u*, v*, traceId)` exists (provisional logical/proven state — finalized physically in Pass 4a!):** `bodyPriority[u] = 1`; store `SpillwayTraceRecord` (`isCarved = false` initially) immutably in `spillwayTraces()` and provisionally route `F` through `u* → v*` to compute logical `accumCells`/`accumRunoff`. **Phase 1 rule:** *A Pass 3 proven trace is NOT final physical drainage until Pass 4a successfully carves and laterally validates it (`CARVED_SPILLWAY` or `RIVER_CONNECTED_OUTLET`); otherwise Pass 4a marks it `SPILLWAY_UNREALIZED`, sets `isTerminal = true`, allocates its own `SinkRecord`, sets `receiver[u*] = -1`, and reconciles `cellSinkId[]` / `accum*[]` to a fixed point!* Compute multi-source BFS `flatDistLow` from `{u*}` inside `F` and `flatDistHigh` from high-boundary `H_b` (`routeFilledY[v] > routeFilledY[u]`).
3. **`ownerKey == -1` (`UNOWNED` land & rejected dry depressions):**
   - `bodyPriority[u] = 2`.
   - High boundary `H_land`: cells in `F` with ≥ 1 valid 8-neighbor `v` having `routeFilledY[v] > routeFilledY[u]`. BFS inside `F` → `flatDistHigh[u]`.
   - Low boundary `L_land`: cells in `F` with ≥ 1 valid 8-neighbor `v` where **either** (a) `routeFilledY[v] < routeFilledY[u]`, **or** (b) `acceptedBodyId[v] >= 0 && routeFilledY[v] == routeFilledY[u]`.
   - **If `L_land` is non-empty (Draining land flat):** Multi-source BFS from `L_land` inside `F` → `flatDistLow[u]`.
   - **If `L_land` is empty (Closed `DRY_MICRO_DEPRESSION`):** Choose unique representative `s ∈ F` minimizing `(baseY[s], s)`; set `receiver[s] = -1`, `flatDistLow[s] = 0`; BFS from `s` inside `F` → `flatDistLow[u]`.
4. **`ownerKey == -2` (`MULTI_BODY_DIVIDE` tiles):**
   - Identical boundary, `bodyPriority[u] = 2`, BFS, and closed-flat fallback rules as `ownerKey == -1` above (strictly partitioned inside its own `ownerKey = -2` component `F`, **never** merged into `F_{-1}`, `F_0`, or any `F_c`). Does **not** carry a water-body `acceptedBodyId` and is excluded from `proveBlockLevelOutlet` and `isRiverCell`.

### 7.3 Strict 5-Tuple Routing Rank, D8 Receiver & Conditional Acyclicity Proof
Define the **strict total order** on `[0, N-1]`:

```text
rank(u) = (routeFilledY[u], bodyPriority[u], flatDistLow[u], -flatDistHigh[u], u)
```

Compare component-by-component:
1. `Float.compare(routeFilledY[a], routeFilledY[b])`
2. `Integer.compare(bodyPriority[a], bodyPriority[b])` (`0` terminal body < `1` draining body < `2` land)
3. `Integer.compare(flatDistLow[a], flatDistLow[b])`
4. `Integer.compare(flatDistHigh[b], flatDistHigh[a])`
5. `Integer.compare(a, b)` (canonical row-major tie-break)

**Receiver rule (`receiver[u]`):**
- **Neighbor filtering (`C3`):** Before evaluating `rank(v)` on any non-pinned cell, iterate the fixed 8 D8 offsets `(dx, dz)` and discard any candidate `(ix+dx, iz+dz)` outside `[0, 250] × [0, 250]` (out-of-world grid bounds; never wrap toroidally).
- Terminal cells (`PRIMARY_OCEAN`, terminal `BodyComponentRecord` cells, closed dry-flat / divide-flat minimum `s`): `receiver[u] = -1`.
- Draining component proven outlet cell (`u == comp.outletCellIdx` for `comp = bodyComponents.get(cellComponentId[u])`, `!comp.isTerminal`): **pin `receiver[u] = comp.outletTargetCellIdx (v*)`** (strictly overrides steepest descent so a sheer sealed cliff elsewhere on `u`'s border can never hijack the outlet!).
- Draining component non-outlet cells (`u ∈ F_c`, `u != comp.outletCellIdx`): restrict candidates strictly to **in-component valid 8-neighbors `v ∈ F_c` with `flatDistLow[v] < flatDistLow[u]`**; break ties by smallest `rank(v)`. *(Prevents any non-outlet lake cell from jumping across a sealed rim cliff into an unproved exterior valley!)*
- All other non-terminal cells (`ownerKey ∈ {-1, -2}`): inspect valid 8-neighbors `v` with `rank(v) < rank(u)`:
  - If any has `routeFilledY[v] < routeFilledY[u]`, choose the one maximizing `(routeFilledY[u] - routeFilledY[v]) / stepDist(u, v)` (`10.0` cardinal, `10√2` diagonal); break ties by smallest `rank(v)`.
  - Otherwise, choose the neighbor minimizing `rank(v)`.

**Conditional acyclicity & completeness proof:** *Assuming §7.2 partitioning and `proveBlockLevelOutlet(F)` have been applied accurately:*
- Every draining body's proven outlet cell `u*` targets `v*` with either `routeFilledY[v*] < routeFilledY[u*]` (case (a)) or `routeFilledY[v*] == routeFilledY[u*] && bodyPriority[v*] = 0 < 1 = bodyPriority[u*]` (case (b)) — hence `rank(v*) < rank(u*)` strictly.
- Every other cell `u ∈ F_c \ {u*}` has an in-component BFS neighbor `v ∈ F_c` with `flatDistLow[v] = flatDistLow[u] - 1 < flatDistLow[u]` (same `routeFilledY` and `bodyPriority`) — hence `rank(v) < rank(u)` strictly.
- Every non-terminal cell in a draining `UNOWNED` (`-1`) or `MULTI_BODY_DIVIDE` (`-2`) flat has either a lower-`routeFilledY` neighbor, an adjacent water-body neighbor with `bodyPriority ∈ {0, 1} < 2` at equal `routeFilledY`, or an in-component BFS neighbor with strictly smaller `flatDistLow`.
- Every non-terminal interior cell in a closed dry/divide flat has an in-component BFS neighbor with strictly smaller `flatDistLow`.
- Hence `{v : rank(v) < rank(u)}` (and the restricted valid receiver set for `F_c`) is non-empty for every non-terminal cell. Because `rank` is a strict total order on finite `[0, N-1]` and every edge strictly decreases `rank`, **cycles are impossible**, out-degree is `1` (non-terminal) / `0` (terminal), and every path terminates in `< N` steps.

### 7.4 Collision-Proof `SinkRecord` Table, Watershed Propagation & Worked Outlet Example (`B1`, `B2`, `C4`, `M4`, `M5`)
- **Persistent metadata vs. propagated arrays (`C4`):**
  - *Persistent immutable metadata:* `waterBodies` (`bodyId`), `bodyComponents` (`componentId`), `sinks` (`sinkId`), and `spillwayTraces` (`traceId`).
  - *Propagated per-cell lookup arrays:* `cellComponentId[u]` (`-1` outside Pass 2 bodies) and `cellSinkId[u]` (`watershedId` — always indexes `sinks`, **never** `waterBodies`!).
- **Collision-proof `SinkRecord` population (`B2`, `M5`):**
  - **`sinkId = 0` (always reserved):** `SinkRecord(0, PRIMARY_OCEAN, isPresent = hasPrimaryOcean, bodyId = hasPrimaryOcean ? 0 : -1, componentId = -1, terminalCellIdx = -1)`. On no-ocean worlds (`isPresent = false`), **zero** cells receive `cellSinkId = 0`.
  - **`sinkId = 1..S_wet`:** One `SinkRecord` per **terminal** inland-sea/lake `BodyComponentRecord` (`!PRIMARY_OCEAN && isTerminal == true`), assigned sequentially in ascending `componentId` order (`bodyId = comp.bodyId`, `componentId = comp.componentId`, `terminalCellIdx = -1`).
  - **`sinkId = (S_wet+1)..(S-1)`:** One `SinkRecord` per closed `DRY_MICRO_DEPRESSION` minimum cell `s` (`ownerKey ∈ {-1, -2}`), assigned sequentially in ascending `s` (`bodyId = -1`, `componentId = -1`, `terminalCellIdx = s`).
  - **Zero collision invariant:** `sinks` is densely indexed `0..S-1`; no `DRY_MICRO_DEPRESSION` can ever share an ID with any water body or water-body sink!
- **Watershed propagation:** Reverse BFS from all terminal cells (`receiver[t] == -1`) initializes `cellSinkId[t]` from its component's `ownSinkId` (or dry-depression `SinkRecord.sinkId`) and assigns every upstream non-terminal cell (including draining `BodyComponentRecord` lobes!) its downstream terminal `cellSinkId[u]` (alias: `watershedId`).

**Worked example — Elevated lake `L` (`bodyId = 7`, component `c = 12`, `waterSurfaceY = 95`) above coarse valley `D` (`88`):**

```text
Coarse chain (routeFilledY, ownerKey):
  [A: 98, -1 (land)] -> [B: 95, 7 (comp 12)] -> [C: 95, 7 (comp 12)] -> [D: 88, -1 (UNOWNED land)] -> ... -> [O: 62, 0 (PRIMARY_OCEAN)]
  [E: 95, 7 (comp 12)] -------------------------^
```
1. **Pass 2:** Lake `L` accepted at `waterSurfaceY = 95` (`bodyId = 7`). `C`'s outer rim passed §9.2 containment at block resolution (`baseYInt >= 95`), while adjacent `UNOWNED` coarse neighbor `D` has `routeFilledY[D] = 88 < 95`.
2. **Pass 3 → Pass 4a — Branch (i) Proven sill outlet (4-state physical realization, Phase 1):** Suppose a wetted block `w ∈ S_7` inside `C` is 4-adjacent to a dry sill crest `r` (`claimedBlockOwner(r) == -1`, **`baseYInt(r) == 95`**), and a 4-connected non-rising (`<= 95`) trace `r → ... → e` (`len <= MAX_SPILLWAY_SEARCH_BLOCKS`, zero contact with any other body) reaches `e` (`baseYInt(e) < 95`) inside `UNOWNED` 8-neighbor `D` (`routeFilledY[D] = 88 < 95`).
   - *Pass 3 (logical/proven):* `proveBlockLevelOutlet(F_12)` succeeds, emitting `SpillwayTraceRecord(traceId = 5, componentId = 12, bodyId = 7, ...)` (`isCarved = false` provisionally), pinning **`receiver[C] = D`**, routing `B`/`E` in-component (`F_12`) to `C`, and propagating provisional `logicalSinkId = 0`.
   - *Pass 4a — High runoff (`accumRunoff[D] >= STREAM_THRESHOLD`):* `D` starts `RiverSegment` `42` (inside `riverBodyId = R`). Carve unclaimed sill block(s) `r* .. e*` along `trace(5).blockPath` to `<= 94` (`W - 1`). If §8.5 retaining walls `>= 95` hold → **`OutletState.RIVER_CONNECTED_OUTLET`**, `trace(5).isCarved = true`, `trace(5).boundSegmentId = 42`, `comp(12).outletSegmentId = 42`, `comp(12).isTerminal = false`, `cellSinkId = 0` (`PRIMARY_OCEAN`).
   - *Pass 4a — Low runoff (`accumRunoff[D] < STREAM_THRESHOLD`):* **Do NOT leave the lake blocked behind an uncarved sill while claiming `PRIMARY_OCEAN`!** Attempt carving a **narrow 1-block-wide spillway connector** (`isSpillwayConnector = true`, `halfWidth = 0.0`, depth `1`) along `trace(5).blockPath` and downstream D8 path until joining a wetted sink or active river segment. If laterally contained and non-dangling → **`OutletState.CARVED_SPILLWAY`**, `trace(5).isCarved = true`, `comp(12).outletSegmentId = connectorSegId`, `comp(12).isTerminal = false`, `cellSinkId = 0` (no visually prominent river required!).
   - *Pass 4a — Uncarvable / blocked / dangling spillway:* If carving fails §8.5 lateral containment, hits another accepted body, or ends in a `DRY_MICRO_DEPRESSION` → **`OutletState.SPILLWAY_UNREALIZED`**, `trace(5).isCarved = false`, `boundSegmentId = -1`, `outletSegmentId = -1`; **downgrade `comp(12)` to `isTerminal = true`**, cut `receiver[C] = -1`, allocate a fresh terminal `SinkRecord` (`ownSinkId = k >= 1`), and re-run reverse-BFS `cellSinkId[]` propagation (and Kahn `accum*[]` fixed-point check). **Lake `L` NEVER falsely claims `PRIMARY_OCEAN`!**
   - **Ownership vs. geometric overlap (`M4`):** Carving along `trace(5).blockPath` **never** converts `FULL`/`PARTIAL` lake cells (`B`, `C`, `E`) into `isRiverCell = true`, **never** alters `claimedBlockOwner`, and **never** overrides `INLAND_LAKE` precedence (§5.5).
3. **Pass 3 — Branch (ii) Sealed rim above steep valley (`OutletState.NONE_TERMINAL`):** Same coarse heights (`C` at `95`, `D` at `88`), **except** every rim block separating `S_7` from `D` has `baseYInt >= 96` (or no non-rising `<= 95` trace reaches `D` within `MAX_SPILLWAY_SEARCH_BLOCKS`).
   - `proveBlockLevelOutlet(F_12)` returns **NONE** → component `12` stays **terminal** (`bodyPriority = 0`, `outletState = NONE_TERMINAL`, `isTerminal = true`, allocated unique dense `ownSinkId = k >= 1` inside `sinks` with `bodyId = 7, componentId = 12`, `outletTraceId = -1`, `outletCellIdx = -1`, `outletTargetCellIdx = -1`, `outletSegmentId = -1`). Dry hillside `D` routes onward independently as `UNOWNED` land (`ownerKey = -1`) with **zero** outlet river leaving `L`. *(If another disconnected coarse lobe `c = 13` of the same body `L` proved and carved an outlet, `comp(13)` would drain cleanly without conflicting with `comp(12)`!)*

### 7.5 Iterative Flow Accumulation (Kahn's Topological Sort — `B3`)
- Compute `inDegree[u]` across final `receiver[]`; seed `ArrayDeque<Integer>` with `inDegree == 0` in ascending index order.
- `localRunoff(u) = clamp((climate.moisture(u) + 0.35) / 1.35, 0.05, 1.0)` (dimensionless moisture weight; `double`).
- Initialize `accumCells[u] = 1` (`int[]`), **`accumRunoff[u] = localRunoff(u)` (`double[]` — stored directly as `double[]`, never narrowed to `float[]`!)**.
- Pop `u`; if `v = receiver[u] != -1`: add `accumCells[u]` & `accumRunoff[u]` to `v`, decrement `inDegree[v]`, enqueue if `0`.
- **Two exact storage/conservation invariants (`B3`):**
  1. **Integer cell-count invariant:** `accumCells[u] == 1 + sum(accumCells[p] : receiver[p] == u)` (exact integer equality on every cell).
  2. **Stored `double[]` runoff conservation invariant:** `Math.abs(accumRunoff[u] - (localRunoff(u) + sum(accumRunoff[p] : receiver[p] == u))) <= 1e-9` on every cell (IEEE 754 `double` precision at full-world `accumRunoff <= 63,001.0` easily clears `1e-9` and `1e-5` simultaneously; any external `float` cast is strictly for visual display and **never** used for conservation checks or `STREAM_THRESHOLD` comparisons).

---

## 8. River Construction `[Proposed]`

### 8.1 Coarse Stream Extraction, River Networks & Spillway Realization (Pass 4a — Phases 1 & 3)
- Coarse cell `u` is an **active stream node** (`isRiverCell[u] = true`) iff:
  1. `accumRunoff[u] >= STREAM_THRESHOLD` *(provisional target: `18.0` moisture-weighted cell units)*, AND
  2. **`coarseOwnership[u] == CoarseCellOwnership.UNOWNED`** (excludes **both** `FULLY_OWNED` and `PARTIALLY_OWNED` ocean/inland-sea/lake cells — closes the Rev 6 partial-cell overlap hole!), AND
  3. `sinks.get(cellSinkId[u]).isPresent() && sinks.get(cellSinkId[u]).sinkKind() != SinkKind.DRY_MICRO_DEPRESSION` (terminates in a **wetted** ocean/sea/lake — never collides with `bodyId`, `B2`, and yields zero dry-terminating rivers on no-ocean worlds, `M5`).
- **Deterministic batch fixed-point spillway reconciliation (`reconcileRealizedSpillways()`, Phase 1):**
  - Process every Pass 3 `SpillwayTraceRecord` in deterministic ascending `(sillWaterSurfaceY desc, traceId asc)` order inside a fixed-point loop (`iter = 0, 1, ...`):
    1. Evaluate each remaining candidate outlet against current `accumRunoff[]`, `cellSinkId[]`, `isRiverCell[]`, and §8.5 retaining-wall checks:
       - *`targetsPrimaryOcean` (`W == 62`):* Carve unclaimed sill blocks `r*..` down to `<= 61` iff §8.5 walls `>= 62` pass → `OutletState.CARVED_SPILLWAY`, `isCarved = true`, `boundSegmentId = -1`, `isTerminal = false`, `cellSinkId = 0`.
       - *`accumRunoff[v*] >= STREAM_THRESHOLD` & wetted downstream sink:* Carve `r*..e*` connecting to the `RiverSegment` starting at `v*` → `OutletState.RIVER_CONNECTED_OUTLET`, `isCarved = true`.
       - *`accumRunoff[v*] < STREAM_THRESHOLD` & wetted downstream sink:* Attempt carving a **narrow 1-block-wide spillway connector** (`isSpillwayConnector = true`, `halfWidth = 0.0`, depth `1`, §8.5 walls mandatory) along `trace.blockPath` and downstream D8 path until entering a wetted sink or active `RiverSegment` → `OutletState.CARVED_SPILLWAY`, `isCarved = true`.
       - *Any failure (containment, body collision, pruned reach, or `DRY_MICRO_DEPRESSION` sink):* Add component to `failedBatch`.
    2. If `failedBatch` is empty, **fixed point reached — exit loop**.
    3. Otherwise, sort `failedBatch` strictly by **`componentId asc`** and downgrade **every** component in the batch atomically: set **`OutletState.SPILLWAY_UNREALIZED`**, `isCarved = false`, `boundSegmentId = -1`, `outletSegmentId = -1`, **`isTerminal = true`**, cut **`receiver[u*] = -1`**, and restore any temporarily carved sill blocks to `baseYInt` (`W`).
    4. **Full from-scratch recomputation (no incremental deltas!):** Reassign `ownSinkId` for newly terminal components in deterministic ascending `componentId` order, then recompute from scratch: (a) reverse-BFS `cellSinkId[]` from all terminal cells, (b) Kahn topological sort for `accumCells[]` and `double[] accumRunoff[]`, and (c) `isRiverCell[]` (`accumRunoff >= STREAM_THRESHOLD && UNOWNED && wetted sink`).
  - **Termination & uniqueness guarantee:** Let `D_t` be the set of non-downgraded draining components at iteration `t`. Every non-final iteration satisfies `|D_{t+1}| < |D_t|`, guaranteeing termination in **`<= |D_0| + 1` iterations**. Because failing components downgrade in deterministic sorted batches and all downstream state recomputes from scratch, the final graph is **unique and order-independent**, even when downgrading Lake A reduces downstream `accumRunoff` below `STREAM_THRESHOLD` and forces Lake B to transition from `RIVER_CONNECTED_OUTLET` to `CARVED_SPILLWAY` or `SPILLWAY_UNREALIZED` on iteration `t + 1`.
- **Connected river-network `bodyId` assignment (Phase 3 Option A):** Group directed `RiverSegment` reaches (incl. narrow `isSpillwayConnector` segments) between headwaters, junctions, lake outlets, and terminal mouths. Sort networks canonically by `(targetSinkId asc, mainstemMouthCellIdx asc, mainstemHeadCellIdx asc)` and assign sequential **`riverBodyId`** values in `waterBodies` (`B+1 .. B+R_net`, `WaterBodyKind.RIVER`, immutable `segmentIds`, `targetSinkId`, `mainstemSegmentId`).

### 8.2 Exact Horizontal Smoothing, Executable `corridor(S)` Construction & Rasterization (Phase 2)
1. **Exact mathematical `corridor(S)` construction, boundary handling & failure fallback:**
   - Each `RiverSegment` `S` stores its immutable `watershedSinkId`, `riverBodyId`, and ordered coarse path `P(S) = [u_0, u_1, ..., u_k]`.
   - Define each world-clamped Voronoi tile (`0` out-of-bounds blocks): `tile(ix, iz) = [tileMin(ix), tileMax(ix)] × [tileMin(iz), tileMax(iz)]` with `tileMin(i) = (i == 0) ? 0 : i * 10 - 5`, `tileMax(i) = (i == 250) ? 2499 : Math.min(2499, i * 10 + 4)`.
   - Define **`corridor(S)`** explicitly as the finite integer block set:
     ```text
     corridor(S) = (⋃_{u ∈ P(S)} tile(u)) ∪ spillwayBlocks(S) ∪ mouthOverlapBlocks(S)
     ```
     - `spillwayBlocks(S)` = unclaimed `[r*, ..., e*]` blocks from `S`'s bound `SpillwayTraceRecord.blockPath()` (empty if `S` is not a lake outlet).
     - `mouthOverlapBlocks(S)` = `>= 2` blocks inside `S`'s **own** target sink's `claimedBlockOwner` footprint at the terminal mouth (empty if `S` is a tributary).
   - **Diagonal step rule `(u_j = (ix, iz) → u_{j+1} = (ix+dx, iz+dz))` where `|dx| == 1 && |dz| == 1`:** Inspect side cells `c1 = (ix+dx, iz)` and `c2 = (ix, iz+dz)` (discarding any outside `[0, 250]²`):
     - *Both in-bounds & in `S.watershedSinkId` (`UNOWNED`):* pick the closer corner bridge block deterministically (tie-break smaller `(bx, bz)`).
     - *Exactly one (`c*`) in-bounds & in `S.watershedSinkId` (`UNOWNED`):* add only the minimal 1-block-wide edge strip of `tile(c*)` adjoining the corner to `corridor(S)` and constrain the curve span to pass strictly on the `c*` side.
     - *Neither belongs to `S.watershedSinkId` (1-diagonal pinch):* add **zero** foreign blocks to `corridor(S)`; the straight `tau = 0.0` segment crosses strictly at the shared corner inside `tile(u_j) ∪ tile(u_{j+1})` with solid retaining wall `>= max(y_w1, y_w2)` against any other network's wetted voxels.
   - **Adaptive smoothing & failure fallback:** Smooth `(x, z)` control points with centripetal Catmull-Rom / Bézier fillet using deterministic descending tension **`tau ∈ {1.0, 0.5, 0.25, 0.0}`** per span. The first `tau` whose dense samples (`ds <= 0.5`) **AND** 4-connected supercover bridge blocks all satisfy `∈ corridor(S)` (and never touch an unrelated `watershedSinkId` or unregistered `riverBodyId` wetted mask) is accepted. **If even `tau = 0.0` fails** (e.g., an impossible diagonal pinch colliding with an existing wetted network), **NEVER silently cross a divide:** reject/prune the offending segment and re-run `reconcileRealizedSpillways()` if it severs any lake outlet (downgrading that component to `OutletState.SPILLWAY_UNREALIZED`).
   - *(Note: clamping lateral deviation to `<= 0.45 * step` is NOT relied upon for topological correctness — explicit `corridor(S)` membership is enforced!)*
2. **Dense sampling:** Sample at arc-length step `ds <= 0.5` blocks (`p_0 .. p_M`), mapping to `(ix_k, iz_k) = ((int) Math.floor(x_k), (int) Math.floor(z_k))`.
3. **4-connected supercover centerline bridge:** Whenever `|dx| == 1 && |dz| == 1`, deterministically insert the single cardinal bridge block inside `corridor(S)` closest to `((x_k+x_{k+1})*0.5, (z_k+z_{k+1})*0.5)` (tie-break smaller `(bx, bz)`). If `max(|dx|, |dz|) > 1`, run exact 4-connected supercover Bresenham constrained to `corridor(S)`.
4. **Width dilation (Euclidean disk SDF, clipped to watershed/network):** A block `(wx, wz)` belongs to `S`'s wetted channel mask iff it lies in `S`'s 4-connected centerline bridge set **OR** minimum Euclidean distance `d` from `(wx + 0.5, wz + 0.5)` to `S`'s sampled polyline satisfies `d <= halfWidth(s)` (`halfWidth = 0.0` for `isSpillwayConnector == true`) **AND** `(wx, wz)` does **not** cross into an unrelated `watershedSinkId` tile or come into contact with an unregistered `riverBodyId` (taper local dilation down to centerline-only width near divides!). Because the bridge set is 4-connected and dilation only adds blocks, each individual segment mask is 4-connected; **final connectivity is additionally re-verified after ALL overlap resolution, tributary shifts, and reach pruning (§8.5)**.
5. **Deterministic overlap ownership (`C5`, Phase 2):** Overlap resolution operates **strictly between segments sharing the same `watershedSinkId` AND the same `riverBodyId` (via a registered confluence)**. Unrelated watersheds or unregistered networks **may NEVER merge through voxel overlap** even at equal elevation! Within one registered network: lowest `waterSurfaceY` wins (trunk owns confluence); tie-break highest `accumRunoff`, then lowest `segmentId`; bed target takes `Math.min(hydroBedTargetY)`. Every rasterized wetted river block `(wx, wz)` stores **exactly one winning `ownerSegmentId`** (and its immutable parent `riverBodyId`) — used unambiguously by §8.5 and `RawWaterQuery`.
6. **Chunk-boundary invariance:** `32 × 32` spatial buckets (`79 × 79 = 6,241`), each segment inserted into buckets covering its AABB expanded by `Math.ceil(MAX_HALF_WIDTH + MAX_BANK_WIDTH)` (`7 + 6 = 13` blocks).

### 8.3 Width, Depth, Bed, Bank & Lateral Containment Policy (Resolves B-3)
- **Half-width (provisional, bounded):** `halfWidth(s) = clamp(1.0 + 0.55 * Math.sqrt(Math.max(0.0, accumRunoff(s) - STREAM_THRESHOLD)), 1.0, 7.0)` (~2–3 blk creeks to ~8–14 blk trunks).
- **Center depth (provisional):** `centerDepth(s) = clamp((int) Math.round(1.0 + 0.35 * Math.sqrt(Math.max(0.0, accumRunoff(s) - STREAM_THRESHOLD))), 1, 4)`.
- **Wetted core bed target (`d <= halfWidth` or centerline bridge):**
  ```text
  rawBed = waterSurfaceY - Math.round(lerp(1.0, centerDepth, smoothstep(halfWidth, 0.0, d)))
  hydroBedTargetY = Math.min(waterSurfaceY - 1, Math.min(baseYInt, rawBed))
  ```
- **Lateral Containment & Anti-Aqueduct Contract (NO uncontained floating water walls):**
  Define `MAX_LEVEE_RAISE = 3` blocks *(provisional)*. **Authoritative integer bank-height rounding rule (`C6`):** compute continuous smoothed `targetBankFloat` and round via **`Math.ceil(targetBankFloat)`** (never `Math.round` / `floor`, preventing adjacent bank blocks from rounding down to `waterSurfaceY - 1` and leaking!). For every bank block `b` in the transition ring (`halfWidth < d <= halfWidth + bankWidth`, `bankWidth = clamp(halfWidth * 1.2, 2.0, 6.0)`):
  - **Case A — Incised channel (`baseYInt(b) >= waterSurfaceY`):** Smoothly cut overhanging steep banks down toward `waterSurfaceY + 1..2`: `bankHeightY(b) = Math.max(waterSurfaceY, Math.min(baseYInt(b), (int) Math.ceil(targetCutFloat)))` (never below `waterSurfaceY`!).
  - **Case B — Shallow lateral dip (`1 <= waterSurfaceY - baseYInt(b) <= MAX_LEVEE_RAISE`):** Build a smooth **natural earthen bank / levee** raising `bankHeightY(b) = Math.max(waterSurfaceY + 1, (int) Math.ceil(targetLeveeFloat))` across `bankWidth`, physically retaining the river inside its channel!
  - **Case C — Deep lateral dip (`waterSurfaceY - baseYInt(b) > MAX_LEVEE_RAISE`):** **Do NOT build a floating sky-high levee, and do NOT expand ad-hoc floodplains in initial V7.** *(Floodplain expansion is deferred to post-V7 scope until pocket ownership, area accounting, and competing-reach semantics are designed separately.)* In initial V7 Stage 4:
    - Attempt to **lower upstream `waterSurfaceY`** across the dipping reach (re-running downstream monotonicity + shallow lip breach `<= BREACH_MAX_DEPTH`); if still exceeding `MAX_LEVEE_RAISE`, **prune/reject the non-viable reach** (if that severs a lake outlet, downgrade the component to `OutletState.SPILLWAY_UNREALIZED`, `isTerminal = true`, Phase 1!) so zero uncontained floating river edges can ship!
- **Mouth & proven-outlet overlap (geometric only, `M4`, Phase 1):** Terminal segment extends `>= 2` blocks inside the target sink's wetted footprint (`riverY >= sinkY`), and a draining component's outlet segment (incl. narrow `isSpillwayConnector` when `accumRunoff < STREAM_THRESHOLD`) extends backward strictly along its **immutable `SpillwayTraceRecord.blockPath()`** (`[w*, r*, ..., e*]`, §7.2, carving unclaimed sill blocks to `<= W - 1` only if lateral retaining walls `>= W` pass §8.5 item 4 — otherwise leaving the sill uncarved and downgrading the component to **`OutletState.SPILLWAY_UNREALIZED`**, `isTerminal = true`, `receiver[u*] = -1`, fresh `SinkRecord`, `outletSegmentId = -1`, `boundSegmentId = -1`). Sink-owned coarse cells and block ownership remain unchanged (`PRIMARY_OCEAN`/`INLAND_SEA`/`INLAND_LAKE` strictly precede `RIVER` in §5.5).

### 8.4 Water-Surface Profile, Initialization & Tributary Conflict Rule
- **Decoupled vertical profile:** Never apply Catmull-Rom or quadratic splines to `waterY`. Sample raw `rawY[i]` from local `Math.min(baseY(p_i), filledY(p_i))` using monotone piecewise-linear (or Fritsch-Carlson bounded) interpolation.
- **Exact integer initialization & running minimum:**
  - `headCapY = isLakeOutlet ? lake.waterSurfaceY : Integer.MAX_VALUE`.
  - `intY[0] = Math.min(headCapY, Math.max(sinkWaterSurfaceY, floorToBlockY(rawY[0])))`
  - `intY[i] = Math.max(sinkWaterSurfaceY, Math.min(floorToBlockY(rawY[i]), intY[i - 1]))` (`i >= 1`).
- **Tributary confluence conflict rule:** Process mainstems before tributaries (descending `accumRunoff`). At junction `J` with receiving trunk surface `mainY = main.waterSurfaceY(J)`:
  - If the tributary's monotonic profile ends **above or equal** to `mainY`, clamp cleanly into `mainY` (`tribEndY >= mainY`, vertical step allowed as a waterfall inflow).
  - If a tributary's raw `baseY` dips **below `mainY`** along its final approach: raise smoothly to `mainY` **only** if `mainY - baseYInt <= MAX_LEVEE_RAISE (3)` (Case B levee). If `> 3` blocks below `mainY`, shift the tributary's join point downstream to a trunk block satisfying `main.waterSurfaceY <= tribBaseY + MAX_LEVEE_RAISE` using a deterministic tie-break: **(1)** smallest downstream arc-length `s` along the receiving trunk's ordered centerline samples, **(2)** minimum Euclidean distance to the tributary's original confluence endpoint, **(3)** lexicographically smallest `(wx, wz)`. If no valid join block exists within the receiving trunk reach, prune the conflicting non-viable tail reach and re-validate (never leave a floating tributary aqueduct!).

### 8.5 Mandatory Post-Overlap, Post-Pruning Merged-World Validation Gate (Stage 4 — Resolves B3, `M2`, Phase 6)
Execute on the **FINAL merged world physical water mask** — *after* all overlap resolution, tributary join shifts, levee adjustments, spillway realization/downgrades, and reach pruning — spanning **across chunk boundaries** (`x=15 → x=16`, `z=15 → z=16`). Emit immutable **`HydrologyValidationDiagnostic`** entries on any violation:

```java
public record HydrologyValidationDiagnostic(
    int bodyId,            // Owning WaterBodyRecord ID (-1 only if genuinely N/A)
    int componentId,       // Owning BodyComponentRecord ID (-1 if non-lake/sea)
    int sinkId,            // Owning SinkRecord ID (-1 only if genuinely N/A)
    int riverNetworkId,    // (= riverBodyId) -1 if non-river
    int segmentId,         // Owning RiverSegment ID (-1 if non-river)
    String invariantCode,  // Closed set: DISCONNECTED_SEGMENT | UPHILL_STEP | UNSUPPORTED_WATER | LEAK_EXPOSED_WALL | LEAK_DIAGONAL_BRIDGE | INVERTED_CONFLUENCE | UNCARVED_OUTLET | WATERSHED_CROSSING | UNREGISTERED_MERGE | CHUNK_BORDER_MISMATCH | GRAPH_MASK_DIVERGENCE
    int wx, int wy, int wz,// Exact offending world coordinates (coarse checks use representative cell center)
    int terrainY,          // Final integer terrain elevation at (wx, wz)
    int waterSurfaceY,     // Water surface Y at (wx, wz), or NO_WATER if dry
    String detail          // Non-empty message naming the violating neighbor/block/threshold
) {}
```

**Mandatory diagnostic population rule:** Every emitted diagnostic MUST populate exact `(wx, wy, wz)`, a code from the closed `invariantCode` set above, every applicable ID (using `-1` strictly when genuinely N/A), `terrainY`, `waterSurfaceY`, and a non-empty `detail` string — generic messages omitting coordinates or identifiers are forbidden (enforced via unit test / compact constructor validation).

**All 9 mandatory checks (zero violations allowed):**
1. **Final 4-connectivity:** Every active reach/network in the **final merged mask** forms a single 4-connected wetted component from headwater to sink mouth (re-verified post-overlap & post-pruning).
2. **Zero uphill steps:** Along every consecutive downstream rasterized centerline block `(b_i → b_{i+1})`, `waterSurfaceY(b_{i+1}) <= waterSurfaceY(b_i)` (including tributary confluences, spillway connectors, and mouths).
3. **Zero dry active core blocks & vertical bed support:** `40 <= finalTerrainY(x, z) <= waterSurfaceY(x, z) - 1` at 100% of wetted voxels (zero water over open air / unsupported terrain).
4. **Strict outward retaining-wall containment (3-case neighbor partition):** For **every** wetted river/spillway voxel `(x, z)` at elevation `y_w = waterSurfaceY(x, z)`, classify each of its **4 cardinal neighbors** `n ∈ {(x±1,z), (x,z±1)}` into exactly one mutually exclusive case:
   - **(i) Interior wetted-channel adjacency (no wall required):** `n` is a wetted voxel belonging to the **same** `segmentId`'s final wetted mask (including lateral width blocks side-by-side inside multi-block channels) at **equal elevation** (`waterSurfaceY(n) == y_w`), **OR** across an explicitly stepped consecutive upstream/downstream cross-section interface of that same segment matching its monotone step profile.
   - **(ii) Permitted external wetted connection (no wall required):** `n` is a wetted voxel belonging to (a) a **different** `segmentId` in the **same `riverBodyId`** across a **registered tributary confluence** recorded in the river graph **whose post-overlap interface satisfies item 5 (`M2`)**, **OR** (b) a **registered terminal mouth** entering (or **registered physically carved lake outlet** leaving) a wetted `PRIMARY_OCEAN`, `INLAND_SEA`, or `INLAND_LAKE` with `waterSurfaceY(n) <= y_w`.
   - **(iii) Exposed outward side (wall mandatory):** **All other neighbors** — dry terrain, any *unregistered* nearby river reach/bend, any *unrelated watershed/network*, or any *unconnected* water body (`sinkY > y_w` or unregistered mouth). MUST have solid retaining terrain **`finalTerrainY(n) >= y_w`** (sealing voxel `y = y_w` and every water voxel beneath it!).
   - **Diagonal neighbors `d = (x+dx, z+dz)`:** Apply the same 3-case classification; if `d` falls into **(iii) exposed outward side** AND `finalTerrainY(d) < y_w`, **BOTH** cardinal bridge blocks `(x+dx, z)` and `(x, z+dz)` **MUST** be solid retaining terrain with `finalTerrainY >= y_w` (eliminating diagonal corner escapes at bends, junctions, mouths, and chunk borders!).
5. **Confluence vertical interface & valid sink/junction overlap (`M2`):**
   - **Confluence ownership & face contact:** After §8.2 overlap resolution, the receiving trunk segment (`mainSeg`) owns the shared junction block(s). The tributary's final owned wetted block `t_end` MUST be **4-adjacent** to ≥ 1 owned wetted block `m_join` of `mainSeg` (diagonal-only join or gap fails validation).
   - **Permitted vertical step:** **`mainSeg.waterSurfaceY(m_join) <= tribSeg.waterSurfaceY(t_end)`** (equal-level merge `==` or downward waterfall inflow `trib > main`). **Any inverted step (`tribY < mainY`) fails validation** even on a registered confluence! All other cardinal sides of `t_end` and `m_join` still obey item 4 Case (i)/(ii)/(iii). Log `confluenceDrop = tribY - mainY >= 0` for Stage 6 visual review of `HYD-12`.
   - **Sink mouth:** Terminal river block is inside/4-adjacent to its expected wetted sink (`riverY >= sinkY`).
6. **Physical spillway realization (Phase 1):** Every component with `isTerminal == false` (`OutletState ∈ {CARVED_SPILLWAY, RIVER_CONNECTED_OUTLET}`) has a continuous 4-connected carved spillway (`<= W - 1`, `trace.isCarved == true`, laterally contained) connecting directly to its expected downstream `PRIMARY_OCEAN`, `RiverSegment`, or wetted sink. Zero `SPILLWAY_UNREALIZED` / `NONE_TERMINAL` components claim a downstream sink!
7. **Watershed & network ownership integrity (Phases 2 & 3):** Every active `RiverSegment` (incl. spillway connectors) has valid `watershedSinkId` and `riverBodyId` matching `waterBodies` and `sinks`; every centerline/bridge voxel stays inside `corridor(S)`; **zero** unrelated river networks or watersheds merge through voxel overlap.
8. **Chunk-boundary continuity:** Neighboring chunk borders (`x=15 → x=16`, `z=15 → z=16`) agree 1-to-1 on connectivity, `waterSurfaceY`, `bodyId`, `segmentId`, and wall sealing.
9. **Physical-vs-graph agreement:** Final merged physical water mask agrees identically with `BodyComponentRecord`, `SinkRecord`, `cellSinkId[]`, and `WaterBodyRecord` registries (zero orphan wetted blocks, zero missing expected outlets).

---

## 9. Lake Construction and Containment `[Proposed]`

### 9.1 Authoritative Qualification Table (Unified)

| Basin Type | Coarse Eligibility | Block-Level Validation Thresholds | Water Level Formula |
| :--- | :--- | :--- | :--- |
| **`PRIMARY_OCEAN`** | `FLAG_MAIN_OCEAN` (`submergedBasinId == 0`) | Always accepted (single global marine basin) | Fixed `62` |
| **`INLAND_SEA`** | `FLAG_SECONDARY_OCEAN` (`area >= 500`, `meanDepth >= 2.0`, `meanCont <= -0.20`) | `wettedBlocks >= 500`, `maxDepth >= 2`, §9.2 containment | `floorToBlockY(rawSpillY)` |
| **`ALPINE_TARN`** | Tier-3 `FLAG_ALPINE_BASIN_COHERENT` (`area >= 4`, `min(w,h) >= 2`) | `wettedBlocks >= 64` *(provisional)*, `maxDepth >= 2` *(provisional)*, §9.2 containment | `floorToBlockY(rawSpillY)` (`> 62`) |
| **`ENDORHEIC_LAKE`** | Closed depression (`depressionDepth > 0` or `FLAG_INLAND_DEPRESSION`), `area >= 4` *(provisional)* | `wettedBlocks >= 64` *(provisional)*, `maxDepth >= 2` *(provisional)*, §9.2 containment | `floorToBlockY(rawSpillY)` |

### 9.2 Nested-Safe Atomic Block-Level Containment Validation (Resolves B2 & B-4)
Given candidate lake sorted `rawSpillY` desc → `coarseArea` desc → `firstCell` asc, initialize `int candidateY = floorToBlockY(rawSpillY)`:
1. **Seed barrier check:** If the candidate's deepest interior block already has `claimedBlockOwner != -1`, skip it (already owned by a higher accepted body).
2. **Bounded 4-connected flood fill with strict non-collision rule (NO partial nested acceptance):** Expand from the deepest interior seed over 4-connected `(wx, wz)` where `baseYInt(wx, wz) < candidateY`, strictly inside the coarse basin AABB expanded by `+10` blocks.
   - Reaching world bounds or the `+10` margin counts as a **leak**.
   - **Strict collision rule (closes Rev 6 B2 loophole):** If the flood fill touches or encounters **any** block with `claimedBlockOwner != -1` (either inside the fill or on an 8-neighbor contact), **do NOT clip the fill at the higher lake and accept the remaining unclaimed fragment!** Record `collidedWithAccepted = true` and reject at this `candidateY` (proceeding to step 4).
   - *(An independent lower valley lake separated from a higher mountain tarn by a solid ridge `>= candidateY` never contacts `claimedBlockOwner != -1` and therefore passes cleanly!)*
3. **8-neighbor rim check on every wetted boundary block `b = (x, z)`:**
   - **Cardinal leak:** any cardinal neighbor `n` outside the wetted set has `baseYInt(n) < candidateY` (or belongs to `claimedBlockOwner != -1`).
   - **Diagonal leak:** any diagonal neighbor `d = (x+dx, z+dz)` outside the wetted set has `baseYInt(d) < candidateY` (or belongs to `claimedBlockOwner != -1`) **and is NOT sealed by both cardinal bridge blocks** `(x+dx, z)` and `(x, z+dz)` having `baseYInt >= candidateY` and `claimedBlockOwner == -1`.
4. **Atomic integerized fallback or rejection (zero partial fills, `C7`):**
   - If `collidedWithAccepted` or any leak exists, compute **`int safeY = min(leakingRimBaseYInt)`** (order-independent scalar minimum across equal-height ties; diagnostic log reports the representative tie block with cardinal leaks before diagonal leaks, then lexicographically smallest `(z, x)`. If `collidedWithAccepted` with no lower rim notch, no retry is allowed — reject directly!).
   - If `safeY - minBedY >= MIN_LAKE_DEPTH`, re-run steps 2–3 **once** with `candidateY = safeY`. It succeeds **only** if the re-flood has **zero** 8-neighbor contact with any `claimedBlockOwner != -1` block, **zero** cardinal/diagonal leaks, and meets all §9.1 depth/block thresholds.
   - Otherwise, **reject the entire candidate atomically** (do **not** stamp `claimedBlockOwner`, zero water blocks emitted).
5. **Accepted ownership commit:** Only after steps 2–3 pass cleanly, stamp every wetted block in the footprint with `claimedBlockOwner(wx, wz) = bodyId` and append the immutable `WaterBodyRecord`. *(No explicit Pass 2 merging is enabled in initial V7.)*

---

## 10. Wetness and Moisture Model `[Proposed]`

### 10.1 Specific-Catchment TWI Parameters, Units & Physical Interpretation (`B4`, `C8`, Phase 4)
All normalization constants are fixed globally (zero per-seed min/max scaling). **Conventional geometric Beven–Kirkby TWI uses specific catchment area `a_s(u)` (per unit contour width) and NEVER includes climate moisture weighting.** Moisture-weighted `accumRunoff` is a **separate** custom runoff proxy used solely for `STREAM_THRESHOLD` and river sizing.

| Metric | Formula & Units | Constants / Physical Interpretation |
| :--- | :--- | :--- |
| **Grid spacing / contour width (`C8`)** | `step` | **`CONTOUR_WIDTH_M = 10.0` m** (`1 block = 1 m` **nominal game-world grid geometry**, NOT a fully area-corrected geographic grid; outer edge-clamped cells at `2499` retain this nominal constant uniformly). |
| **Nominal cell area (`C8`)** | `step × step` | **`NOMINAL_CELL_AREA_M2 = 100.0` m²**. |
| **Total catchment area `A(u)`** | `accumCells[u] * NOMINAL_CELL_AREA_M2` | Upslope geometric catchment area (`100.0 .. 6,300,100.0 m²`). |
| **Specific catchment area `a_s(u)` (Phase 4)** | **`A(u) / CONTOUR_WIDTH_M = accumCells[u] * 10.0`** | Contributing area per unit contour width (`m² / m = m`; range **`10.0 .. 630,010.0 m`**; strictly invariant to `climate.moisture`). |
| **Local runoff weight `r(u)` (custom proxy)** | `clamp((climate.moisture(u) + 0.35) / 1.35, 0.05, 1.0)` | Dimensionless `[0.05 .. 1.0]`. Used **only** inside `accumRunoff`, **never** inside TWI! |
| **Moisture-weighted runoff `accumRunoff[u]`** | Sum of `localRunoff` (`double[]`, §7.5) | Dimensionless discharge proxy for `STREAM_THRESHOLD` & river width/depth (never labeled TWI or m²). |
| **Slope floor `tanBeta(u)`** | `Math.max(SLOPE_EPS, geo.getSlopeAtCell(ix, iz))` | **`SLOPE_EPS = 0.02`** (`0.2 m` drop per `10 m`; prevents `ln(∞)` on zero-slope plateaus). |
| **Raw TWI** | **`twiRaw(u) = Math.log(a_s(u) / tanBeta(u))`** | Standard Beven–Kirkby natural log (exact `-ln(10) ≈ -2.3026` shift vs. total-area form; theoretical range **`2.30 .. 17.27`** over `1..63,001` cells & `slope ∈ [0.02, 1.0]`). |
| **Normalized TWI** | `twiNorm(u) = clamp01((twiRaw(u) - TWI_MIN) / (TWI_MAX - TWI_MIN))` | **`TWI_MIN = 4.7`, `TWI_MAX = 10.7`** *(provisional calibration targets, pending 6-seed Stage 2/6 calibration!)*:<br>• `4.7` (`a_s / tanβ ≈ 110 m`) ≈ single steep hillslope cell (`accumCells = 1`, `slope = 0.09 → 4.71`).<br>• `6.21` ≈ single flat plateau cell (`accumCells = 1`, `slope = 0.02 → 6.21`).<br>• `10.7` (`a_s / tanβ ≈ 44,356 m`) ≈ flat saturated valley/bog (`accumCells ≈ 89`, `slope = 0.02 → 10.70`). |

### 10.2 Exact `HAND` Definition, $O(N)$ Resolution & Negative-Value Contract
For each coarse cell `u`, `HAND` references the **first** cell `d` along `u`'s finalized acyclic D8 chain matching:
1. **`ACTIVE_RIVER`:** `isRiverCell[d] == true`.
2. **`WATER_BODY`:** `acceptedBodyId[d] >= 0` (`PRIMARY_OCEAN`, `INLAND_SEA`, or `INLAND_LAKE`).
3. **`TERMINAL_DRY`:** `DRY_MICRO_DEPRESSION` sink (no river or water body encountered).

**Linear-time $O(N)$ computation (avoids $O(N^2)$ per-cell D8 walks on long chains):**
- Run a single **non-recursive reverse-order tree traversal** (`ArrayDeque<Integer>`) seeded at all terminal cells (`receiver[t] == -1`) following reversed receiver adjacency lists (`children[v] = {p : receiver[p] == v}`):
  - When visiting `u`:
    - If `isRiverCell[u]`: set `drainCell[u] = u`, `drainKind[u] = ACTIVE_RIVER`.
    - Else if `acceptedBodyId[u] >= 0`: set `drainCell[u] = u`, `drainKind[u] = WATER_BODY`. *(Note: `MULTI_BODY_DIVIDE` tiles have `acceptedBodyId == -1`, so they inherit downstream drain just like divide terrain.)*
    - Else if `receiver[u] == -1`: set `drainCell[u] = u`, `drainKind[u] = TERMINAL_DRY`.
    - Else: inherit `drainCell[u] = drainCell[receiver[u]]`, `drainKind[u] = drainKind[receiver[u]]`.
  - Push all upstream `children[u]` onto the deque. *(Equivalently, iterative memoized D8 walks writing `drainCell[]` once per visited node also run in $O(N)$ total time — both avoid recursion stack overflow and visit every cell exactly once.)*

- If `DrainKind == TERMINAL_DRY`: `handRaw[u] = Float.POSITIVE_INFINITY` (ineligible for drainage-connected peat pools).
- Else: **`handRaw[u] = baseY[u] - baseY[d]`** (signed blocks; **may be negative** inside pockets lower than their downstream lip — negative count reported explicitly in Stage 2 tests!). Comparisons use `handEffective = Math.max(0.0f, handRaw[u])` strictly when `DrainKind != TERMINAL_DRY`.

### 10.3 Static Moor Peat Pool Eligibility & Pass 4b Registration Lifecycle (`M1`)
**Construction lifecycle (immutable before chunk generation — zero Stage 5 mutation):**
1. Built inside **`WorldHydrologyField` Pass 4b** immediately after Pass 4a rivers finalize, reading frozen pre-pool V7/V6 `static_moor` biome eligibility, Pass 3 `twiNorm`/`drainKind`/`handEffective`, and Pass 4a river/levee footprints (**zero** circular dependency with chunk generation or biomes).
2. **ID allocation:** Sequential `bodyId = B + R_net + 1 .. B + R_net + P` (strictly disjoint from `PRIMARY_OCEAN = 0`, Pass 2 seas/lakes `1..B`, and Pass 4a `RIVER` networks `B+1..B+R_net`). Pools are shallow micro-surface features: **`componentIds = List.of()`**, **`segmentIds = List.of()`**, **never** added to `bodyComponents` or `sinks`, and **never** act as river sinks.
3. **Barrier & storage contract:** Expand each candidate 4-connected over eligible blocks (`1–2` block depth), validating §9.2 atomic 8-neighbor containment using Pass 2 `claimedBlockOwner != -1`, Pass 4a river/bank blocks, and previously accepted pools as **hard non-collision barriers**. Store accepted footprints immutably inside `32 × 32` spatial pool buckets (same lock-free read pattern as rivers) and append `WaterBodyRecord(kind = WETLAND_POOL, ...)` to `WorldHydrologyField.waterBodies()`. `queryRawWater()` enforces §5.5 precedence: `PRIMARY_OCEAN` → `INLAND_SEA` → `INLAND_LAKE` → `RIVER` → `WETLAND_POOL` → `NONE`.

**All eligibility rules (mandatory):**
1. Active V7 biome is `static_moor`.
2. `geo.slope() <= 0.25` (no steep exposed slopes).
3. `geo.tpi30() <= 0.5` (no convex ridges or hilltops).
4. `climate.moisture() >= 0.0` (wet climate only — moisture gating stays explicit here, outside geometric TWI).
5. `drainKind != TERMINAL_DRY` **AND** (`twiNorm >= 0.65` **OR** (`handEffective <= 2.5` **AND** `geo.depressionDepth() >= 0.5`)). *(All numeric thresholds provisional pending Stage 2/6 calibration.)*
6. Shallow `1–2` block depth using existing `Blocks.WATER` (tinted by `static_moor` palette `0.82, 0.93, 1.04`), passing §9.2 atomic 8-neighbor containment with zero overlap.

---

## 11. Consumer Integration Contract

| Consumer | Current Behavior `[Observed]` | Required V7 Behavior `[Proposed]` | API / Data Dependency | Compatibility | Required Tests |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Terrain generation** (`generateChunk`) | V1–V2, V3, V4–V6; hard `SEA_LEVEL=62` water fill | New dedicated `generateChunkV7()`; carves beds/banks/levees & fills `finalTerrainY+1 .. waterSurfaceY` | `WorldHydrologyField` + `WaterSample` | V1–V6 frozen untouched | V1–V6 parity; `0` dry river core blocks |
| **Surface block placement** | `resolveV6Surface` uses `surfaceY <= SEA_LEVEL` & `isQualOcean` | V7 distinguishes `PRIMARY_OCEAN` (`SAND`/`GRAVEL`), `INLAND_SEA`/`INLAND_LAKE`/`RIVER`/`WETLAND_POOL` (`DIRT`/`COARSE_DIRT`/`GRAVEL`), and wet bank transitions | `WaterSample.kind()` + `WorldGeographyField` | `resolveV4SurfaceMaterial` / `resolveV6Surface` frozen | `0` marine sand on inland beds; bed matches kind |
| **Water rendering** (`ChunkMeshBuilder`, `ChunkRenderer`, `chunk_fragment.glsl`) | Meshes `Blocks.WATER` at any `Y`; `topOffset = -0.1f`; skips unloaded neighbor walls | Reuse existing renderer unchanged initially; visually inspect stepped drops (`HYD-12`) & narrow stream foam in Stage 6 | `Chunk` voxels + `ChunkNeighborhood` | Zero vertex/shader changes initially | Waterfall, creek foam, elevated lake & underwater alpine captures |
| **Water depth & bed behavior** (`ChunkNeighborhood`) | `computeWaterColumnDepth` counts water down (max 17); symmetric 2×2+ring shoreline | Works unchanged at any `Y`; verify exact depth `waterSurfaceY - finalTerrainY >= 1` | `Chunk` voxels | Compatible | F11 depth debug + voxel bed check |
| **Ice placement** (`frozenTarnEdge`, `freezeSurface`) | Dead code in V6 (`surfaceY <= SEA_LEVEL + 2`) | V7 evaluates elevated lake/tarn ice strictly at `wy == waterSurfaceY` using lapse-adjusted `effTemp(wx, wz, waterSurfaceY)` *(thresholds calibrated in Stage 5–6)* | `WaterSample.waterSurfaceY()` + `computeEffectiveTemperature()` | V3–V6 dead code preserved untouched | Frozen & unfrozen elevated tarn voxel tests |
| **Biome tinting** (`BiomeTintMap`, `BiomeVisualPalette`) | V6 aligned softmax (`waterR/G/B` in layer 2) | Reuse existing tint pipeline; `static_moor` (`0.82, 0.93, 1.04`) & `mirror_tarn` (`0.82, 1.00, 1.18`) tint pools/tarns automatically | `sampleBiomeVisualWeights()` | Zero V1–V6 change | Tint alignment & visual check |
| **Flora & vegetation** (`placeGroundFloraV4` / V7 equiv.) | Rejects `surfaceY <= SEA_LEVEL` | V7 rejects any column where `water.isWetted()` or `finalTerrainY <= waterSurfaceY` | `WaterSample` | `placeGroundFloraV4()` frozen | `0` underwater flora in elevated water |
| **Tree placement** (`generateTreesCrossChunkV4`, Dark Oak) | Rejects `rootY < SEA_LEVEL + 3` & corners `< SEA_LEVEL + 3` | V7 rejects `water.isWetted()` and enforces clearance above local `waterSurfaceY` for trunks & all 4 Dark Oak corners | `WaterSample` | V4–V6 tree builders frozen | `0` submerged trunks/Dark Oak corners across chunk borders |
| **Spawn selection** (`SpawnLocator`) | Rejects `surfaceY < SEA_LEVEL + 2` (V3+) & `.isWater()` | V7 also rejects `sampleWaterAt(wx, wz).isWetted()` | `TerrainGenerator.sampleWaterAt()` | V1–V6 unchanged | 6-seed safe spawn test (`0` underwater spawns) |
| **Structure placement** (`StructurePlacementManager`) | Checks `!isAllowWater() && minH <= SEA_LEVEL` | V7 checks all 4 corners + center against `sampleWaterAt().isWetted()` when `!isAllowWater()` | `TerrainGenerator.sampleWaterAt()` | V1–V6 unchanged | `0` dry-only structures in elevated lakes/rivers |
| **Wetland generation** (`static_moor` peat pools) | None (moss/coarse dirt only) | V7 emits `1–2` block `Blocks.WATER` pools registered in Pass 4b (`bodyId = B+R_net+1..B+R_net+P`, immutable `32×32` buckets, §10.3) | `WorldHydrologyField` `WETLAND_POOL` buckets | V6 untouched | `0` ridge/steep/unconnected pools; rim leak & disjoint `bodyId` test |
| **Existing cave water** (`Y=9..11`) | `isCavern && !isWormCave && y in 9..11` | **Unchanged** inside `generateChunkV7()` | Existing cave noise | Zero change | Existing cave tests pass |
| **Player water interaction** (`PhysicsSystem`, `CollisionDetector`, `FluidPhysicsManager`) | 3-point `.isWater()` check; `LEVEL 0..7` on `onBlockChanged()` | **Unchanged** (no infinite-source depletion or pressure sim; intact elevated water stays static until player breaks a bank) | `Chunk` water voxels | Zero change | `PhysicsAndFluidTest` passes |

---

## 12. Determinism and Concurrency `[Proposed]`

- **Post-freeze construction:** `WorldHydrologyField` builds strictly after `TerrainModifierPipeline.freeze()` and `WorldGeographyField.build(...)`.
- **Immutability:** Stores only `private final` primitive arrays, `List.copyOf` `WaterBodyRecord` / `RiverSegment` lists, and `private final RiverSegment[][]` (or `private final List<RiverSegment>[]`) spatial bucket tables. Because Java arrays are mutable by reference, **no backing array is ever mutated after construction finishes** and **no getter ever returns a raw backing array reference** — bucket queries expose immutable `List<RiverSegment>` views (`List.of` / `List.copyOf`, empty buckets share `List.of()`) or read-only iteration methods. Zero mutable state is exposed after construction.
- **Lock-free chunk workers:** Concurrent `ChunkManager.chunkWorkers` read `WorldHydrologyField` with zero locks, zero `ThreadLocal` mutation, and zero cross-chunk write dependencies.
- **Canonical deterministic ID allocation across ALL stages (independent of `HashMap`/`HashSet`/thread iteration order):**

| Identifier | Stage | Exact Allocation Sort Key |
| :--- | :---: | :--- |
| **`bodyId`** (`0`) | Init | Reserved constant `PRIMARY_OCEAN_BODY_ID = 0` (`isPresent = hasPrimaryOcean`) |
| **`bodyId`** (`1..B`) | Pass 2 | `(rawSpillY desc, coarseArea desc, firstCellIdx asc)` |
| **`componentId`** (`0..C-1`) | Pass 3 | `(ownerKey asc, minCellIdx asc)` |
| **`traceId`** (`0..T-1`) | Pass 3 | `(componentId asc)` (unique winning trace per component; within component per §7.2 tuple) |
| **`sinkId`** (`0`) | Init | Reserved constant `PRIMARY_OCEAN_SINK_ID = 0` (`isPresent = hasPrimaryOcean`) |
| **`sinkId`** (`1..S_wet`) | Pass 3 / 4a | `(componentId asc)` for terminal Pass 2 components (incl. `SPILLWAY_UNREALIZED` downgrades) |
| **`sinkId`** (`S_wet+1..S-1`) | Pass 3 | `(terminalCellIdx asc)` for closed `DRY_MICRO_DEPRESSION` cells |
| **`segmentId`** (`0..R_seg-1`) | Pass 4a | `(targetSinkId asc, maxAccumRunoff desc, headCellIdx asc, tailCellIdx asc)` |
| **`riverBodyId`** (`B+1..B+R_net`) | Pass 4a | `(targetSinkId asc, mainstemMouthCellIdx asc, mainstemHeadCellIdx asc)` |
| **`bodyId`** (`B+R_net+1..+P`) | Pass 4b | `(firstPoolBlockZ asc, firstPoolBlockX asc)` for `WETLAND_POOL`s |

- **Canonical tie-breaks:** Every sort, heap, BFS, overlap resolution, and bridge-block choice uses explicit total-order rules (`row-major index`, `segmentId`, `accumRunoff`, `SCORE_QUANTIZATION`). No `HashMap` iteration order or wall-clock input participates.
- **SHA-256 verification (`C9`):** Expose `WorldHydrologyField.computeSha256()` covering **all** deterministic state: coarse grid arrays (`routeFilledY`, `receiver`, `cellComponentId`, `cellSinkId`, `accumCells`, `accumRunoff`, `twiNorm`, `handRaw`, `drainKind`, `coarseOwnership`, `acceptedBodyId`, `isRiverCell`, `isMultiBodyTile`), **all** immutable metadata lists (`waterBodies`, `bodyComponents` incl. `outletState`, `sinks`, `spillwayTraces` incl. `isCarved`, `blockPath` & `boundSegmentId`, `riverSegments` incl. `riverBodyId` & `watershedSinkId`, `multiBodyTiles`), and **all** diagnostic counters (`geoOceanCellsUnclaimed`, `multiBodyOutletSkipped`, `negativeHandCount`). Sequential vs 8-thread shuffled chunk builds must match bit-for-bit.

---

## 13. Memory Lifecycle Audit, Performance & Benchmark Requirements (Phase 5)

> **STRICT HONESTY NOTICE:** **NO V7 `WorldHydrologyField` implementation exists in Stage 0.** Every V7 byte/timing figure below is either exact array-size arithmetic (`N × elementBytes`) or an **`[Estimate / Unverified]`** budget — **NOT a measured result**. The `6 MiB` retained-heap target is **NOT** claimed achieved until Stage 6 measures it across all 6 canonical seeds.

### 13.1 Temporary Construction Memory vs. Retained Runtime Memory (`2500×2500` World)

A naive full-world `int[2500 × 2500]` (`6,250,000` elements) occupies **`25,000,000 B` (`23.84 MiB`)** — **4× over the `6 MiB` retained target!** Therefore `WorldHydrologyField` **MUST** release all full-world scratch arrays before returning and store retained block footprints in compact `32×32` `WaterBlockBucket`s:

| Allocation | Lifetime | Structure / Element Count | Exact Formula / Size | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `claimedBlockOwner` (Pass 2–4b) | **Temporary (released pre-return)** | `short[6,250,000]` (auto-widen to `int[]` only if `> 32,767` bodies) | **`11.92 MiB`** (`short[]`) / `23.84 MiB` (`int[]`) | Reused across Passes 2→4b; zero per-pass reallocation |
| `baseYInt` evaluation | **Temporary / on-demand** | Evaluated inside bounded lake AABBs & river corridors (optional `byte[6,250,000]` `[40..245]` cache only if profiled faster) | **`0 MiB`** on-demand / `5.96 MiB` (`byte[]`) | **Never** allocate full-world `int[]` (`23.84 MiB`) |
| BFS / Flood scratch stamps | **Temporary (reused via epoch)** | `int[]` epoch stamps + primitive `int[]` queue rings (no boxed `Integer`!) | **`~1.5–2.5 MiB`** `[Estimate]` | Avoids reallocating `boolean[6.25M]` per lake |
| Coarse Pass 1–3 scratch (`251×251`) | **Temporary (released pre-return)** | `baseY`, `filledY`, `bodyPriority`, `flatDistLow/High`, `inDegree`, `logicalReceiver`, CSR `children` | **`~2.2 MiB`** exact primitives + heap `[Estimate]` | Discarded before constructor returns |
| **Peak construction heap (above V6)** | **Builder peak** | Sum of simultaneous temporary + retained allocations | **`~16–22 MiB`** (`short[]`, on-demand `baseYInt`) `[Estimate / Unverified]` | Tracked separately from retained heap! |
| **Retained coarse arrays (`251×251`)** | **Retained** | `8 × 4B` (`routeFilledY`, `receiver`, `cellComponentId`, `cellSinkId`, `accumCells`, `twiNorm`, `handRaw`, `acceptedBodyId`) + `1 × 8B` (`accumRunoff`) + `4 × 1B` (`drainKind`, `coarseOwnership`, `isRiverCell`, `isMultiBodyTile`) | **`2,772,044 B` (`2.64 MiB`)** exact payload *(+`252,004 B` if `twiRaw` kept)* | `ownerKey` derived; `watershedId` aliases `cellSinkId` |
| **Retained `WaterBlockBucket[6241]`** | **Retained** | `79×79` ref array (`24.4 KiB` compressed oops); `null` dry; `int uniformBodyId` uniform interior; `byte[128]` single-body shoreline bitset; palette only if multi-body in bucket | **`~0.3–1.2 MiB`** typical `[Estimate / Unverified]` *(MUST include 12 B object headers, 8-B padding, ref arrays & 16 B array headers — NOT raw payloads alone!)* | Replaces retained `23.84 MiB` `int[]`! |
| **Retained `RiverSegment` + `WETLAND_POOL` buckets** | **Retained** | `79×79` refs (`24.4 KiB` each), empty shares `List.of()`, sparse active buckets | **`~0.15–0.7 MiB`** typical `[Estimate / Unverified]` | Zero duplicate segment copies |
| **Retained metadata records & lists** | **Retained** | `waterBodies`, `bodyComponents`, `sinks`, `spillwayTraces`, `riverSegments`, `multiBodyTiles` | **`~0.1–0.3 MiB`** typical `[Estimate / Unverified]` | Immutable `List.copyOf` |
| **Per-chunk query (`queryRawWater`)** | **Per column** | Primitive lookup in `WaterBlockBucket` + local bucket segment loop (typ. `0–3`) | **`0` hot-path allocations** target | Scalar-replace / primitive helper option |

### 13.2 Observed V6 Baseline vs. Unverified V7 Stage 6 Targets

| Metric | Measured V6 Baseline `[Observed]` | V7 Complexity / Structure | Target Gate `[Estimate / Unverified]` |
| :--- | :--- | :--- | :--- |
| **Priority-Flood (Pass 1)** | — | $O(N \log N)$ binary heap (`N = 63,001`) | ~5–15 ms |
| **Flat BFS + D8 + Kahn + HAND (Pass 3)** | — | $O(N)$ linear iterative passes | ~5–12 ms |
| **Lake containment & river SDF (Passes 2, 4)** | — | $O(\text{lakeBlocks} + \text{riverSamples})$ | ~10–35 ms |
| **Total init time** (`TG + Geo + Hydro`) | **`504.4 ms` avg** (`324.8–967.0 ms`, 6 seeds) | Once per `TerrainGenerator` (never per chunk) | **≤ +100 ms warm** over V6 (to measure) |
| **Retained `WorldHydrologyField` graph** | `WorldGeographyField` = **`3,213,051 B` (`3.06 MiB`)** *(array payload only)* | Entire retained object graph (coarse arrays + `WaterBlockBucket` + river/pool buckets + metadata + wrappers) | **≤ 6 MiB** total retained graph (to measure — **NOT yet achieved**) |
| **Peak construction heap / temp alloc / GC** | Not yet captured | Tracked separately in Stage 6 (`ThreadMXBean`, `GarbageCollectorMXBean`) | Measure across all 6 seeds; report verbatim |
| **Per-chunk generation & query latency** | To capture V6 baseline in `EnginePerformanceBaseline` | O(1) bucket + O(local segments, typ. 0–3) | **≤ +15%** chunk gen vs V6; measure ns/query |

**Stage 6 Benchmark Suite Requirements (all 6 canonical seeds + worst-case bucket stress):** Measure (1) peak heap during init, (2) retained heap after forced GC, (3) `WorldHydrologyField` live object-graph size **including object headers, 8-byte alignment padding, references, backing array headers, and sparse bucket overhead**, (4) construction time (cold & warm), (5) per-chunk water-query latency, (6) temporary allocation volume, and (7) GC count & pause time — plus a **synthetic worst-case `WaterBlockBucket` stress test** (checkerboard shoreline / dense disjoint lakes & pools populating `3,000+` mixed & multi-body palette buckets) to verify upper-bound retained overhead and GC behavior.

**Budget failure policy (`M7`):** The `≤ +100 ms` warm init, `≤ 6 MiB` total retained heap, and `≤ +15%` per-chunk generation targets are **soft-blocking Stage 6 acceptance gates** — NOT mere observations:
1. If **any** target is exceeded during Stage 6 benchmarking, **Stage 7 activation is BLOCKED**.
2. Profile, optimize allocations/hotspots, and re-measure across all 6 canonical seeds.
3. If a target still cannot be met without compromising hydrology correctness or V1–V6 parity (e.g., worst-case shoreline bucket overhead pushing retained size slightly above `6 MiB`), Stage 7 may proceed **only** after documenting the measured result and obtaining explicit written user approval of a revised budget (or smallest architectural adjustment, e.g., RLE row compression in shoreline buckets).

---

## 14. Test Strategy and Acceptance Criteria

Canonical seeds: `20261223`, `8847291034`, `12345`, `987654321`, `424242`, `777888999`.

### 14.1 Exact V1–V6 Compatibility Coverage Matrix

| Version | Permanent Suite `[Observed]` | Coverage Scope / Honest Limitation | Stage 1 Prerequisite |
| :--- | :--- | :--- | :--- |
| **V1** | [FastNoiseLiteIntegrationTest.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/test/FastNoiseLiteIntegrationTest.java) (`PRE_REFACTOR_SIMPLEX_BASELINE`) | 21 chunk SHA-256 + height + climate fixtures (3 seeds × 7 chunks, `WorldBounds.DEFAULT`, V1); no V1 tint/structure fixture | Run unchanged & pass |
| **V2** | [V2ToV5CompatibilityGoldenTest.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/test/V2ToV5CompatibilityGoldenTest.java) | 6 chunk/height/biome/tint + 3 structure fixtures (`a679655`) — defined-coverage sample only | Run unchanged & pass |
| **V3** | `V2ToV5CompatibilityGoldenTest` + `LargeScaleTerrainV3Test` | 6 chunk/height/biome/tint + 3 structure fixtures + terrain invariants | Run unchanged & pass |
| **V4** | `V2ToV5CompatibilityGoldenTest` + `EcologicalFloraV4Test` | 6 chunk/height/biome/tint + 3 structure fixtures + flora invariants | Run unchanged & pass |
| **V5** | `V2ToV5CompatibilityGoldenTest` + `HybridTerrainV5IntegrationTest` + `HybridTerrainV5ConfigTest` | 6 chunk/height/biome/tint + 3 structure fixtures + V5 integration | Run unchanged & pass |
| **V6** | [GeographyBiomeV6Test.java](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/engine/src/com/mcjournal/test/GeographyBiomeV6Test.java) + `Stage6SurfaceMaterialsTest` | Only `20261223` `geo` & `grid` hashes currently exist; **missing permanent V6 chunk/tint/structure/save-load golden suite** | **HARD PREREQUISITE (after Stage 0 approval, before any Stage 1 source edit):** capture V6 golden hashes on unmodified `c3eb772` (chunks across ≥ 3 seeds incl. interior + edge `156,156`, `WorldGeographyField.computeSha256()`, 251×251 biome grid, tint weights, structure placements, and `ChunkSerializer` + `WorldMetadata` save/load round-trip) |

### 14.2 Permanent V7 Acceptance Criteria
1. **Priority-Flood, Partitioned Flats, D8 Routing & ID Namespaces (Stage 2):** Synthetic full-array DEMs covering simple bowl, nested double-basin, large draining flat, closed flat minimum, equal-height twin saddles, diagonal 8-nbr path, disconnected sinks, perimeter wall, **flat land at `Y=62` bordering `PRIMARY_OCEAN` at `Y=62`**, **flat land at `Y=100` bordering a terminal lake at `Y=100`**, **equal-height lake-to-lake contact (sealed-rim vs colliding-open-water)**, **equal-height lake-to-inland-sea contact**, **multi-body `PARTIALLY_OWNED` Voronoi tile (`MULTI_BODY_DIVIDE`, `ownerKey = -2`, `acceptedBodyId = -1`, `multiBodyTiles` recorded, neither body steals identity, `0` cross-body drainage, `0` river placement, acyclic routing)**, **split body with 2 components (`B1`: `comp A` draining + `comp B` terminal on the same `bodyId`, verified independently for receivers, `cellSinkId`, `accumRunoff`, and `outletSegmentId`)**, and **no-ocean fallback world (`M5`: `hasPrimaryOcean == false`, `sinks.get(0).isPresent() == false`, `0` cells with `cellSinkId == 0`, all chains terminate, `0` dry-terminating rivers)** + 6 seeds: **`0` cycles**, **every non-terminal cell explicitly verified to have `rank(receiver[u]) < rank(u)`**, land adjacent to ocean/lake stays `UNOWNED` (`acceptedBodyId == -1`) and routes into the body, **`SinkRecord` / `bodyId` / `componentId` / `traceId` uniqueness verified (`B2`, `C10`: zero ID collisions across multiple accepted bodies and dry depressions; `sinks.get(cellSinkId[u]).sinkKind()` matches terminal class for `100%` of cells)**, `PRIMARY_OCEAN` `sinkId == 0` count `== 1` when present, **`double[]` `accumRunoff` conservation `<= 1e-9` (`B3`, tested on both small headwaters AND a `50,000+` cell convergent basin) + exact integer `accumCells` equality**, and deterministic `HAND` sign diagnostics (`handRaw < 0` counted explicitly, `TERMINAL_DRY` gives `+∞`).
2. **Drainage-Watershed vs River-Network Termination:**
   - **Drainage-watershed termination:** `100%` of coarse cells terminate in `{PRIMARY_OCEAN, SECONDARY_INLAND_SEA, ENDORHEIC_LAKE, ALPINE_TARN, DRY_MICRO_DEPRESSION}` (`sinks.get(cellSinkId[u]).isPresent() == true`).
   - **River-network termination:** `100%` of **active river networks** terminate in a **wetted** `{PRIMARY_OCEAN, SECONDARY_INLAND_SEA, ENDORHEIC_LAKE, ALPINE_TARN}` (`0%` terminate in `DRY_MICRO_DEPRESSION`).
3. **Lake Registration, Containment, Projection & Physical Outlet Proof (Stage 3 & Phase 1):** Synthetic + 6-seed tests for cardinal leaks, **diagonal corner leaks**, **equal-height multi-leak tie logging (`C7`)**, **nested collision**, **`PRIMARY_OCEAN` shoreline/narrow-fringe projection (`M3`)**, **partial Voronoi-tile coarse projection (single-body `PARTIALLY_OWNED` & `MULTI_BODY_DIVIDE` excluded from river extraction; `multiBodyOutletSkipped` verified)**, equal-height spill saddles, boundary-adjacent basins, **all 6 Phase 1 physical drainage cases + multi-lake reconciliation**: (i) proven outlet w/ sufficient runoff → `RIVER_CONNECTED_OUTLET`; (ii) **proven outlet w/ insufficient runoff (`< STREAM_THRESHOLD`) → narrow `CARVED_SPILLWAY` reaching wetted sink/river (no prominent river required)**; (iii) **uncarvable spillway (fails retaining walls) → `SPILLWAY_UNREALIZED`, downgraded to `isTerminal = true`, own `SinkRecord`, `receiver[u*] = -1`, never claims `PRIMARY_OCEAN`**; (iv) spillway blocked by another accepted water body; (v) independent terminal lake (`NONE_TERMINAL`); (vi) lake physically connected to `PRIMARY_OCEAN` (`W == 62` carved sill or river-connected, `cellSinkId == 0`); **(vii) 2+ lakes sharing one downstream valley where Lake A downgrades to `SPILLWAY_UNREALIZED`, dropping downstream `accumRunoff` below `STREAM_THRESHOLD` and deterministically reconciling Lake B (`CARVED_SPILLWAY` or `SPILLWAY_UNREALIZED`, identical SHA-256 across shuffled input orders)**; plus **multiple-valid-spillway lake (`M6`)**, **negative sealed-rim-above-steep-valley**, and invalid/disconnected outlets. **`0` leaks**, **`0` accidental partial fills**, **`0` physically blocked lakes claiming ocean**. **`100%` of accepted Tier-3 tarns are wetted (`waterSurfaceY > 62`, `finalTerrainY < waterSurfaceY`); surface ice is applied only where local temperature meets freeze criteria.** **Zero qualifying alpine tarns or endorheic lakes on a given seed (e.g., `20261223` for Tier-3 tarns) is valid.**
4. **River Rasterization, Watershed Corridors, Unified Identity & Merged-World Validator (Stage 4 — Phases 2, 3 & 6):** Tested on the **FINAL merged voxel mask *after* overlap resolution, tributary shifts, spillway realization, and pruning**, spanning chunk boundaries, emitting **`HydrologyValidationDiagnostic`** (verified non-empty coords, closed `invariantCode`, IDs, elevations, `detail`) on failure: **`0` disconnected segments**, **`0` uphill steps**, **`0` dry/unsupported wetted voxels**, **all 6 Phase 2 watershed-preservation tests + `tau = 0.0` diagonal-pinch fallback** (river near divide, narrow corridor, equal-elevation adjacent watersheds, two approaching rivers w/o confluence, legitimate tributary confluence, chunk-border watershed transition, unresolvable pinch prunes/downgrades without crossing divide), **all 6 Phase 3 identity tests + shuffled registration-order ID determinism test** (multiple independent networks, network w/ multiple tributaries, multiple segments per `riverBodyId`, river-vs-lake ID disjointness, invalid `segmentId → riverBodyId` rejection, `RawWaterQuery` chunk-border consistency, identical IDs & SHA-256 under reversed/shuffled registration order), **unique `ownerSegmentId` per wetted river block (`C5`)**, **confluence vertical interface tests (`M2`)**, **`0` outward-side escape paths**, **`0` uncontained floating aqueduct edges**, and **all 9 §8.5 checks passing (incl. carved spillways matching `BodyComponentRecord` & `SinkRecord`)**.
5. **Negative Low-Terrain Test:** **`0` `WaterBodyKind.NONE` columns** (even where `finalTerrainY <= 62`) contain surface water.
6. **Wetness, Specific-Catchment TWI & `WETLAND_POOL` Lifecycle (Stage 5 — Phase 4 & `M1`):** **All 7 Phase 4 TWI tests** (single steep hillslope `≈ 4.71`, large flat catchment, small flat plateau `≈ 6.21`, high area/low slope, low area/high slope, zero-slope `SLOPE_EPS` clamping, deterministic 6-seed results + equal-geometry/different-moisture invariance verifying identical `twiRaw`/`twiNorm` and distinct `accumRunoff`); **`0` pools** on `slope > 0.25`, `tpi30 > 0.5`, `moisture < 0.0`, or `TERMINAL_DRY`; `100%` rim-contained; disjoint `bodyId = B+R_net+1..B+R_net+P` (`M1`), empty `componentIds` & `segmentIds`, zero overlap with Pass 2 bodies or Pass 4a rivers.
7. **Consumer Integration (Stage 5):** **`0` underwater** flora, tree roots, 2×2 Dark Oak corners, dry-only structures, or spawns; elevated tarn ice respects `waterSurfaceY` + local temperature; cave water (`Y=9..11`) and `PhysicsAndFluidTest` pass.
8. **Determinism & Benchmarks (Stage 6):** `100%` identical `WorldHydrologyField.computeSha256()` across repeated runs and sequential vs 8-thread shuffled chunk hashes; `0` chunk-border `waterSurfaceY` / `WaterBodyKind` mismatches; visual review captures (rivers, stepped drops `HYD-12`, narrow stream foam, inland seas, tarns, peat pools, Lantern Valley); actual init, peak temp alloc, **full retained object-graph heap (incl. headers/padding/refs + worst-case `WaterBlockBucket` stress test)**, GC counts, and chunk-gen measurements recorded.

---

## 15. Staged Implementation Plan & Mandatory Gates

Execute sequentially; **no** gate may be collapsed or started early. **Stage 1 (including V6 baseline capture) must wait until Stage 0 is explicitly approved.**

| Stage | Entry Criteria | Scope | Deliverables | Exit Criteria |
| :--- | :--- | :--- | :--- | :--- |
| **0 — Design decisions** | Rev 12 reviewed | Confirm `U-1` (recommended: preserve V6 biome labels), `U-3` (missing E5.4 docs), and final Stage 0 sign-off | Approved Rev 12 sign-off | Explicit user approval recorded (§17.1 checklist) |
| **1 — V6 baseline capture & V7 foundation** | Stage 0 passed | **(1a)** Capture & lock V6 golden fixture on unmodified `c3eb772` **before any source edit** (§14.1); **(1b)** Add inactive `HYDROLOGY_GENERATION_VERSION = 7` (`CURRENT` stays `6`) and V7 noise-river bypass in `RegionalTerrainV3` | V6 golden test + inactive V7 gate | **100% V1–V6 parity** (`0` diffs across `FastNoiseLiteIntegrationTest`, `V2ToV5CompatibilityGoldenTest`, V6 golden, `GeographyBiomeV6Test`, save/load) |
| **2 — Provisional routing core (Pass 1 + reusable Pass 3 modules)** | Stage 1 passed | Implement Pass 1 Priority-Flood (incl. no-ocean fallback) & candidate basin/spill discovery, plus reusable partitioned Barnes flat-rank / D8 / Kahn (`double[]`) / `SinkRecord` / `BodyComponentRecord` modules exercised on **provisional ownership** in synthetic DEMs (incl. land-touching-ocean, equal-height dual lake/inland-sea, `MULTI_BODY_DIVIDE`, split body, and no-ocean world) | Provisional Pass 1 routing + reusable Pass 3 library + synthetic tests | `0` cycles, every non-terminal cell `rank(receiver[u]) < rank(u)`, disjoint ID namespaces, exact `double[]` conservation `<= 1e-9` *(provisional ownership only — NOT final world routing)* |
| **3 — Lakes & inland seas (Pass 2 final ownership + authoritative Pass 3)** | Stage 2 passed | Implement unified §9.1 qualification, atomic 4-conn fill with strict §9.2 non-collision rule + 8-nbr cardinal/diagonal containment, integerized `safeY` + leak-tie logging, **full Voronoi-tile** `coarseOwnership[]`/`acceptedBodyId[]`/`MULTI_BODY_DIVIDE` + `PRIMARY_OCEAN` projection (`geoOceanCellsUnclaimed`), **`proveBlockLevelOutlet(F)`** emitting `SpillwayTraceRecord` (single winner, `isCarved = false` provisionally), and `BodyComponentRecord` / `SinkRecord` population; **replace provisional ownership and re-run Pass 3** | Finalized lake/sea registry + `SpillwayTraceRecord` + provisional logical routing + nested-collision/multi-body/outlet-proof/twin-spillway tests | `0` cardinal/diagonal leaks, `0` partial fills, `0` partial nested acceptances, `0` unproved draining components, `0` ID collisions, `HAND` diagnostics |
| **4 — Rivers, spillway realization & Pass 4b pools** | Stage 3 passed | **(4a)** Realize every `SpillwayTraceRecord` (`CARVED_SPILLWAY` / `RIVER_CONNECTED_OUTLET` / `SPILLWAY_UNREALIZED` downgrade + fixed-point reconciliation, Phase 1), assign unified `riverBodyId` networks (Phase 3 Option A), extract rivers (`UNOWNED`, wetted sink), adaptive Catmull-Rom constrained to `corridor(S)` (Phase 2), monotone `waterY`, tributary conflict rule, 4-conn supercover + clipped disk SDF + unique `ownerSegmentId`, `Math.ceil` bank/levee/Case-C containment, `32×32` padded buckets, **9-check merged-world validator + `HydrologyValidationDiagnostic`** (Phase 6); **(4b)** Build immutable `WETLAND_POOL` registry & `WaterBlockBucket` compact runtime index (`M1`, Phase 5) | `RiverSegment` + `riverBodyId` + `WaterBlockBucket` + `WETLAND_POOL` + `RawWaterQuery` + 9-check validator & tests | `0` `HydrologyValidationDiagnostic` errors across all 9 checks (`0` blocked lakes claiming ocean, `0` watershed crossings, `0` unregistered merges, `0` escape paths) |
| **5 — Consumer integration** | Stage 4 passed | Implement explicit `generateChunkV7()`, `WaterSample`, surface/bed/bank materials, elevated tarn ice, read-only Pass 4b peat pool emission, V7 flora/tree/Dark Oak/spawn/structure checks; V1–V6 frozen | Complete V7 chunk path + consumer tests | `0` underwater flora/trees/structures/spawns; V1–V6 untouched |
| **6 — Validation & performance** | Stage 5 passed | Full 6-seed suite, 8-thread determinism, visual inspection (waterfalls `HYD-12`, narrow foam, lakes, moor, valley), init/peak-alloc/retained-heap/chunk-gen benchmarks (**enforcing `M7` budget failure policy**); calibrate provisional `U-2` values | Test report, visual captures, measured perf table | All correctness **and** budget gates pass (or revised budget explicitly approved per `M7`) |
| **7 — Activation** | Stage 6 passed | Flip `CURRENT_GENERATION_VERSION = 7` & update version assertions | Active V7 world creation; V1–V6 saves frozen | Explicit user approval obtained |

---

## 16. Risks, Limitations, and Unresolved Decisions

### 16.1 Technical Risks
- **R-1 — Stepped waterfall visuals (`HYD-12`):** `ChunkMeshBuilder`'s `topOffset = -0.1f` lip may expose thin seams on 1-block stepped drops. *Mitigation:* Visual verification in Stage 6 before touching meshing.
- **R-2 — Narrow stream foam saturation:** `computeWaterShoreline()` returns `1.0` across 2–3 block creeks. *Mitigation:* Visual verification in Stage 6.
- **R-3 — Coarse-to-block rim notches:** 10m cell spacing can hide 1–2 block leaks. *Mitigation:* Atomic block-level §9.2 cardinal + diagonal validation.
- **R-4 — `INLAND_SEA` elevation distribution:** 17 secondary seas (`25,761` cells) nearly match primary ocean area; Stage 3 must inspect actual per-seed `floorToBlockY(rawSpillY)` distributions before Stage 4.
- **R-5 — Memory & init cost:** Block-level flood fills over large secondary seas and `WorldHydrologyField` retained heap are `[Estimate / Unverified]`; benchmark in Stage 3 & Stage 6.
- **R-6 — Missing E5.4 closeout/design docs:** Undocumented E5.4 requirements cannot be verified (§2.2).

### 16.2 Remaining Stage 0 Decisions & Provisional Calibration Values
- **`U-1` — Biome labels around V7 `INLAND_SEA` (awaiting explicit user sign-off):**
  - **(a) Recommended:** Preserve V6 biome labels (`ocean`/`driftcoast`) around disconnected inland seas for the initial V7 milestone so hydrology regressions remain isolated (revisit inland-sea biome identity in a later milestone).
  - **(b) Alternative:** Add a V7-gated `BiomeSampler.evaluateV7Scores()` to reclassify inland-sea interiors/shores. *(Never modifies `evaluateV6Scores()`.)*
- **`U-2` — Provisional calibration constants (intentionally unfinalized until Stage 2–6 measurements):** `STREAM_THRESHOLD = 18.0`, `MIN_LAKE_COARSE_CELLS = 4`, `MIN_LAKE_DEPTH = 2`, `MIN_LAKE_BLOCKS = 64`, `BREACH_MAX_DEPTH = 2.0`, `MAX_LEVEE_RAISE = 3`, `MAX_SPILLWAY_SEARCH_BLOCKS = 16`, `TWI_MIN = 4.7`, `TWI_MAX = 10.7`, `HAND_MAX = 2.5`, elevated tarn freeze temperatures, and river width/depth coefficients. *(Case C floodplain expansion deferred to post-V7.)*
- **`U-3` — Missing E5.4 documentation:** Confirm whether `E5_4_CLOSEOUT_AND_E5_5_HANDOFF.md` / `E5_4_TECHNICAL_DESIGN.md` exist outside this repository before treating the reconstructed source-code contract as the complete historical record.

---

## 17. Explicit Activation and Approval Requirements

1. **This specification does NOT authorize Stage 1 implementation or V6 baseline capture.** Explicit user approval of Rev 12 (plus decisions on `U-1` and `U-3`) is required before Stage 1 begins.
2. **Stage 7 activation (`CURRENT_GENERATION_VERSION = 7`) requires a separate explicit approval** after Stage 6 delivers passing 6-seed tests, multithread determinism proof, visual captures, and measured memory/performance benchmarks.
3. **Locked Policies Carried Forward:** V7 isolation (V1–V6 frozen); Mirror Tarn accepts `0` Tier-3 basins on `20261223`; disconnected secondary seas are independently registered `INLAND_SEA` bodies; endorheic terminal lakes permitted with no forced perimeter cuts; initial river widths ~2–3 blk creeks to ~8–14 blk trunks (flow-bounded); stepped waterfalls accepted initially pending visual review; elevated tarn ice uses local temp & `waterSurfaceY`; existing `FluidPhysicsManager` & player interaction unchanged; cave water (`Y=9..11`) unchanged; Static Moor peat pools reuse `Blocks.WATER` + tint; missing E5.4 docs explicitly recorded.

### 17.1 Stage 0 Final Acceptance Checklist
- [x] **Phase 1 (P0):** Physical vs. logical lake drainage separated via `OutletState` (`NONE_TERMINAL`, `SPILLWAY_UNREALIZED`, `CARVED_SPILLWAY`, `RIVER_CONNECTED_OUTLET`); blocked lakes downgrade to terminal and never claim `PRIMARY_OCEAN`.
- [x] **Phase 2 (P0):** Watershed-preserving `corridor(S)` constraint with adaptive Catmull-Rom tension (`1.0 → 0.5 → 0.25 → 0.0`), clipped dilation, and no cross-watershed/unregistered overlap merging.
- [x] **Phase 3 (P0):** Unified `bodyId` (`riverBodyId` Option A) + explicit `segmentId` on `RawWaterQuery` / `WaterSample` + fail-fast cross-reference invariants; `segmentId` never reused as `bodyId`.
- [x] **Phase 4 (P1):** Specific-catchment Beven–Kirkby TWI (`a_s = accumCells * 10.0`, `ln(a_s / max(0.02, tan β))`, provisional `TWI_MIN = 4.7`, `TWI_MAX = 10.7`), separate from `accumRunoff`; signed `handRaw` preserved.
- [x] **Phase 5 (P1):** Temporary full-world construction memory (`short[]` = `11.92 MiB`, naive `int[]` = `23.84 MiB`) separated from retained `WorldHydrologyField` graph (`2.64 MiB` exact coarse arrays + compact `WaterBlockBucket`s); zero unmeasured benchmark claims.
- [x] **Phase 6 (P1):** 9-check merged-world validator + immutable `HydrologyValidationDiagnostic` record schema.
- [x] **Phase 7:** V1–V6 frozen untouched (`CURRENT_GENERATION_VERSION = 6`); `CURRENT_ARCHITECTURE.md` / `DEVELOPMENT_ROADMAP.md` staleness noted without misrepresenting unimplemented V7 as active.
- [ ] **User decision `U-1`:** Confirm biome labels around `INLAND_SEA` (recommended: **(a)** preserve V6 labels).
- [ ] **User decision `U-3`:** Confirm external E5.4 docs status (or accept committed `c3eb772` source).
- [ ] **Explicit Stage 0 sign-off:** Approve Rev 12 to begin Stage 1a (V6 golden capture on unmodified `c3eb772`).

---

### Stop Condition Verification `[Observed]`
- Production Java edits: **None.**
- Test edits / new tests: **None.**
- Shader / asset / config edits: **None.**
- Generation version change: **None** (`CURRENT_GENERATION_VERSION = 6`).
- Commits / pushes / branch changes: **None.**
- Stage 1 / V6 baseline capture started: **No.**
- Only repository file touched: [E5_5_HYDROLOGY_AUDIT.md](file:///c:/Users/aadhi/OneDrive/Desktop/mc-journal/E5_5_HYDROLOGY_AUDIT.md) (Rev 12).
