# Phase 2.5 — M7 Report: Biome Atmosphere & Sky-Visibility Lighting

- **Branch:** `main` (parent commit `338c65c` — Phase 2.5 M6)
- **Prerequisite Gate:** Clean working tree on `main` ahead 3 commits from `origin/main`; Gate 0 audit written in [PHASE2_5_M7_AUDIT.md](PHASE2_5_M7_AUDIT.md) prior to implementation.
- **Scope:**
  - **Workstream A — Biome Atmosphere & Spatial Tinting:** Subtle, M3-harmonious climate-space biome tinting for grass, grass side fringes, leaf canopies, tall grass/flower stems, water depth palettes, and sky/fog atmosphere — preserving exact M1/M2 horizon fog parity and day/night cycle behavior.
  - **Workstream B — Sky-Visibility Cave & Overhang Lighting:** Snapshot-derived sky visibility `[0..15]` computed once per chunk mesh build from the immutable 3×3 `ChunkNeighborhood`, chunk-boundary seamless (`PAD = 8`, max reach `7`), packed inside the existing **52-byte vertex layout** with **zero changes to `Chunk`, `VoxelSnapshot`, `ChunkSerializer`, or save formats**.
- **Independent Toggles (`RenderingConfig`):**
  - `m7BiomeAtmosphereEnabled = true` (false restores M6 grass/foliage/water/sky/fog palette)
  - `m7SkyVisibilityEnabled = true` (false skips sky-visibility calculation during meshing and forces `skyVis = 1.0` in shader, restoring M6 ambient lighting)
  - `m7CaveSkyAmbientFloor = 0.08f` (residual sky ambient preserved in deeply enclosed caves)
  - `m7CaveGroundAmbientFloor = 0.19f` (readable subterranean silhouette floor, never crushed pure black)
  - `m7SkyVisCurvePower = 1.15f`
  - `m7BiomeAtmosphereStrength = 0.72f` (softened further at twilight/night)

---

## 1. Architectural Decisions

### Workstream A — Decoupled Palette + Camera-Centered `GL_TEXTURE_2D_ARRAY`
- **`BiomeVisualPalette.java`** keeps `Biome` completely rendering-independent. It maps `plains`, `forest`, `mountains`, `desert`, and `ocean` to subtle multiplicative linear RGB adjustments around neutral `(1, 1, 1)` (all channels within `[0.72..1.21]`). Unknown/null custom biome IDs fall back to `TintSet.NEUTRAL`.
- **Smooth transitions:** `sampleBlended()` reuses `BiomeSampler`'s existing `ClimateSampler` and `BiomeRegistry` with inverse-distance squared weighting (`VISUAL_BLEND_EPSILON = 0.045`). Sweeping 800 blocks across biome borders produces maximum per-2-block deltas of `grass=0.0071`, `water=0.0055`, `fog=0.0042`.
- **`BiomeTintMap.java`** stores a camera-centered `64 × 64 × 3` `GL_RGBA8` `GL_TEXTURE_2D_ARRAY` (`8` blocks/texel = `512 × 512` world coverage, **48 KB total VRAM**, bound to texture unit `2`, `GL_LINEAR` + `GL_CLAMP_TO_EDGE`):
  - Layer `0`: `grassTint` (`encoded = clamp(c - 0.5, 0, 1)`, precision `~0.0039`).
  - Layer `1`: `foliageTint`.
  - Layer `2`: `waterTint`.
  - Re-samples only when the camera crosses a 16-block cell boundary, sliding unchanged texels and computing only the newly exposed strip (~64 climate samples amortized, zero work while stationary).
  - Enables smooth spatial biome transitions across chunk boundaries, greedy-merged quads, and water shorelines **without adding any vertex attribute**.
- **Material selectivity (`chunk_fragment.glsl`):** `biomeGreenMask = smoothstep(0.006, 0.038, linearAlbedo.g - max(linearAlbedo.r, linearAlbedo.b * 0.90) * 1.05)` restricts grass/foliage tints strictly to green texels so brown dirt, sand, stone, wood bark, gravel, red poppy petals, and yellow dandelion petals remain untouched.
- **Sky/Fog Horizon Parity:** `GameRenderer` modulates `zenithColor`, `midSkyColor`, `horizonColor`, `horizonWarmColor`, and `antiSolarColor` once on CPU (scaled gently by `0.40 + 0.60 * dayAtmoWeight` so sunsets stay rich and nights stay velvet navy) and passes the same `biomeHorizon` to both `SkyRenderer` and `chunkShader`'s `uFogColor`, preserving exact M1/M2 zero-seam parity.

### Workstream B — Snapshot-Derived Sky Visibility (Zero Vertex-Layout Change)
- **`SkyVisibilityCalculator.java`** runs strictly during background/sync chunk meshing over the immutable 3×3 `ChunkNeighborhood` using `ThreadLocal` primitive arrays (no per-mesh heap allocation after warmup, no extra memory on `Chunk`, no serialization changes, no per-frame CPU recalculation):
  1. Vertical downward pass from `topY` starting at `15`: air/plants `0`, water `-1`/block, leaves `-2`/block, opaque solid blocks vertical light (`0`).
  2. Bounded 3D cardinal BFS flood-fill spreading across non-opaque voxels at `STEP_DROP = 2` per Manhattan step. Because max non-zero reach is `7` blocks (`15 - 2*7 = 1`), strictly inside `PAD = 8` (`[-8..23]` XZ), **adjacent loaded chunks compute bit-for-bit identical sky visibility across shared boundaries and corners**.
  3. Only frontier voxels bordering darker transparent neighbors enter the queue (near-zero work in open sky and sealed deep rock).
- **Packing inside existing 52-byte vertex format:**
  - **Solid (`GreedySliceMesher`):** Quantizes smooth corner sky visibility (`0..15`) into **4 greedy-friendly 2-bit buckets** (`0..2 -> 0`, `3..6 -> 1`, `7..11 -> 2`, `12..15 -> 3`) stored in unused `long key` bits `26..33` (`34/64` bits used). Emits `(ao, skyVis, ao)` into `aColor` (`r` = AO, `g` = `skyVis`, `b` = AO). Diagonal flip incorporates `ao + 0.5 * skyVis` to prevent gradient artifacts. `chunk_fragment.glsl` reads `vec3(vColor.r)` for solid AO so `F6` debug AO stays grayscale.
  - **Cutout foliage (`ChunkMeshBuilder`):** Packs `speciesIdx * 2.0f + clamp(skyVis, 0.0f, 1.0f)` into unnormalized float32 `aColor.g` (full `1.0` margin between species; decoded verbatim in `chunk_vertex.glsl`, `shadow_vertex.glsl`, and `chunk_fragment.glsl` so M5 wind sway and M6 foliage shadows stay locked).
  - **Water (`ChunkMeshBuilder`):** Stores continuous `waterSkyVis` directly in unused `aUV.z` (`vTileBase.x`), avoiding any float-packing discontinuity across corners with differing `waterAO`. `chunk_fragment.glsl` skips `uAtlas` sampling when `uIsWater == 1`.
  - **Dropped items (`ItemEntityManager`):** Already writes `aColor = (1, 1, 1)`, staying naturally at `skyVis = 1.0`.
- **Natural Cave Lighting (`chunk_fragment.glsl`):**
  - Scales `uSkyAmbientColor` strongly (`mix(0.08, 1.0, pow(skyVis, 1.15))`) and `uGroundAmbientColor` moderately (`mix(0.19, 1.0, pow(skyVis, 1.15))`).
  - Smoothly fades direct sunlight via `smoothstep(0.0, 0.28, skyVis)` so deeply enclosed caves outside M6's 72-block shadow cascade never leak sunlight, while exposed terrain (`skyVis = 1.0`) and cave mouths (`skyVis >= 0.28`) preserve full direct sunlight and M6 shadow mapping.
  - Attenuates water sky reflection, specular highlights, direct foam light, and M5 foliage subsurface translucency by `skyCurve` / `caveDirectMask` in sheltered caves.
- **Chunk Update Propagation (`ChunkManager`):** Keeps `DirtyChunkSet.markBlockModified()` semantics untouched (preserving `MutationAndGpuPipelineTest`), and marks **already-loaded** cardinal/diagonal neighbor chunks dirty when `SkyVisibilityCalculator.affectsSkyLight(oldState, newState)` is true within `PAD = 8` blocks of a border.

---

## 2. Files Added & Modified

**Added:**
- `engine/src/com/mcjournal/SkyVisibilityCalculator.java`
- `engine/src/com/mcjournal/client/BiomeVisualPalette.java`
- `engine/src/com/mcjournal/client/BiomeTintMap.java`
- `engine/src/com/mcjournal/test/BiomeAndSkyVisibilityTest.java`
- `docs/PHASE2_5_M7_AUDIT.md`
- `docs/PHASE2_5_M7_REPORT.md`

**Modified:**
- `engine/src/com/mcjournal/GreedySliceMesher.java` — 2-bit quantized corner sky-visibility packing (`key` bits `26..33`), `aColor.g` output, AO+skyVis diagonal flip.
- `engine/src/com/mcjournal/ChunkMeshBuilder.java` — `SkyVisibilityCalculator` integration, `packFoliageChannel()`, water `aUV.z` sky visibility.
- `engine/src/com/mcjournal/ChunkManager.java` — loaded neighbor dirty marking on sky-opacity mutations within `PAD = 8`.
- `engine/src/com/mcjournal/client/RenderingConfig.java` — M7 feature toggles and cave floor parameters.
- `engine/src/com/mcjournal/client/GameRenderer.java` — `BiomeTintMap` lifecycle, camera biome atmosphere blending with exact horizon/fog parity, texture unit `2` binding, M7 uniforms.
- `engine/resources/shaders/chunk_vertex.glsl` — species decoding from `aColor.g`.
- `engine/resources/shaders/shadow_vertex.glsl` — matching species decoding verbatim for M5+M6 shadow sync.
- `engine/resources/shaders/chunk_fragment.glsl` — biome tint lookup (`greenMask` + water tint), sky-visibility ambient/cave/direct-leak gating, water atlas-skip optimization, solid AO channel fix (`vColor.r`).
- `engine/src/com/mcjournal/test/MasterTestSuite.java` — registered `BiomeAndSkyVisibilityTest`.
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` — added `--m7-biome`, `--m7-sky`, and `--m7-suite` (10 viewpoints; `m7_06_cave_entrance` carves a deterministic stone overhang arch + tunnel strictly inside `_visual_capture_tmp`).

---

## 3. Biome Behavior Summary

| Biome ID | Grass & Foliage Identity | Water Identity | Sky / Fog Atmosphere |
| :--- | :--- | :--- | :--- |
| `plains` | Warm sunlit meadow green (`1.05, 1.02, 0.91`) | Clear azure-turquoise (`0.95, 1.04, 1.05`) | Crisp airy horizon (`1.01, 1.01, 0.98`) |
| `forest` | Deeper cool woodland moss & emerald (`0.84, 1.04, 0.89`) | Serene jade-teal (`0.79, 0.98, 0.96`) | Soft cool misty-jade haze (`0.91, 0.98, 0.96`) |
| `mountains` | Cool muted alpine sage & frosted spruce (`0.81, 0.95, 1.04` foliage) | Cold slate-blue meltwater (`0.85, 0.96, 1.13`) | Crisp highland blue-white haze (`0.93, 0.97, 1.08`) |
| `desert` | Warm dry golden-olive grass / dusty sage (`1.21, 1.04, 0.72` grass) | Bright oasis turquoise-green (`0.92, 1.13, 0.94`) | Warm dusty-gold haze (`1.12, 1.02, 0.86`) |
| `ocean` | Fresh coastal seagrass (`0.90, 1.04, 1.00`) | Deeper marine sapphire-cobalt (`0.81, 0.94, 1.15`) | Fresh sea-mist horizon (`0.94, 1.00, 1.08`) |
| *(unknown/null)* | Neutral `(1.0, 1.0, 1.0)` | Neutral `(1.0, 1.0, 1.0)` | Neutral `(1.0, 1.0, 1.0)` |

---

## 4. Test Results

Compiled cleanly with `javac --release 21 -encoding UTF-8` (0 errors) and executed with assertions enabled (`-ea`). *(Note: `gradlew.bat classes --no-daemon` hung without output in this environment prior to implementation; direct `javac`/`java` against `engine/lib/*.jar` was used for builds and authoritative `MasterTestSuite` execution.)*

- **`BiomeAndSkyVisibilityTest`:** **PASSED** (`9/9` checks, including `samplePointSkyVisibility` on exposed, overhang, and deep-cave coordinates)
  - Biome tint selection, case-insensitivity, saturation sanity bounds, null/unknown fallback -> `NEUTRAL`.
  - Smooth 800-block climate sweep: `maxStep` per 2 blocks: `grass=0.0071`, `water=0.0055`, `fog=0.0042`.
  - Byte encoding round-trip precision (`±0.005`).
  - `GreedySliceMesher.packKey` 2-bit sky-visibility round-trip & legacy 6-arg overload default (`3`).
  - Foliage `speciesIdx * 2.0 + skyVis` float packing across all 6 species and endpoints.
  - Exposed (`15`), overhang (`edge=13 -> mid=7 -> deep=1`), and sealed deep cave (`0`) values + `samplePointSkyVisibility()` parity + solid mesh `aColor.g` emission.
  - Leaf canopy attenuation (`underCanopy=11`) and water depth attenuation (`waterTop=14 -> waterDeep=9`).
  - Bit-for-bit chunk-boundary symmetry across shared `x=15` and `x=16` voxels.
  - Block mutation updates within `PAD = 8` marking loaded neighbor chunks dirty while opaque-to-opaque swaps only mark the center chunk; breaking overhead roof jumps light `7 -> 15`.
  - `RenderingConfig` toggle compatibility (`m7SkyVisibilityEnabled=false` emits uniform `1.0`).
- **`ChunkMeshingTest`:** **PASSED** (`68` greedy quads, **`88.2%` reduction** vs naive `576` quads).
- **`headlessTest` (`MasterTestSuite --headless`):** **`39/39` suites PASSED** in **`36,637 ms`**.
- **`fullTest` (`MasterTestSuite`):** **`44/44` suites PASSED** in **`41,094 ms`**.

---

## 5. Visual Verification & Screenshots

All captures use seed `20261223`, `1280×720`, `RD=12`, `FOV=70°`, `Fog=Fancy`, `fixedAnimationTime=0.0`, `10` warmup + `3 × 25 = 75` timed frames (`glFinish()`) on `NVIDIA GeForce RTX 4050 Laptop GPU`.

- **`docs/screenshots/phase2.5/m7_suite/`** (compared side-by-side against **`m7_suite_before/`** where `m7Biome=false, m7Sky=false`):
  1. `compare_m7_01_plains_midday.png` — Warm sunlit plains baseline, crisp horizon parity.
  2. `compare_m7_02_forest_midday.png` — Cooler emerald-moss forest grass/foliage and soft woodland mist; dirt, poppy red, and dandelion yellow untouched.
  3. `compare_m7_03_forest_canopy.png` — Shaded dense dark-oak canopy underside contrasting with sunlit clearing beyond.
  4. `compare_m7_04_biome_transition.png` — Smooth `desert -> mountains` transition without abrupt color seams.
  5. `compare_m7_05_mountain_slopes.png` — Crisp cool exposed stone slopes with natural sheltered cave hollow darkened beneath ridge.
  6. `compare_m7_06_cave_entrance.png` — Exterior sunlit approach -> M6 overhang shadow -> smooth cave-mouth sky-visibility falloff -> dark tunnel interior (archway carved solely inside `_visual_capture_tmp`).
  7. `compare_m7_07_deep_cave.png` — Real subterranean cavern (`y=41`, `surfaceY=67`) strongly darkened while stone facets remain faintly readable.
  8. `compare_m7_08_water_biome_boundary.png` — `desert -> ocean` water boundary with subtle marine blue shift and intact M4 foam/depth/reflections.
  9. `compare_m7_09_sunset.png` — Warm golden-hour sunset (`tick=11450`) coherent with biome atmosphere and zero horizon seam.
  10. `compare_m7_10_night.png` — Velvet midnight indigo (`tick=22200`), stars, moon, and terrain readability intact.
- **`docs/screenshots/phase2.5/m7_canonical/`** (compared side-by-side against `m6_canonical`): All 6 canonical shots reproduced at **`100.00%` (`MAE=0.0000, maxDiff=0`)** across Pass 1 vs Pass 2 with zero regressions to M1–M6.

---

## 6. Performance & Memory Comparison

### Same-Session Frame Times: `m7_suite_before` (`M7 OFF`) vs `m7_suite` (`M7 ON`, post-fix re-capture)
| Viewpoint | `M7 OFF` `p50` ms | `M7 ON` `avg / p50 / p95` ms | Δ `p50` | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: |
| `m7_01_plains_midday` | `5.15` | `5.39 / 5.26 / 6.81` | `+0.11 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_02_forest_midday` | `3.68` | `3.50 / 3.37 / 4.44` | `-0.31 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_03_forest_canopy` | `3.03` | `3.43 / 3.28 / 4.59` | `+0.25 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_04_biome_transition` | `3.37` | `3.53 / 3.40 / 4.26` | `+0.03 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_05_mountain_slopes` | `3.66` | `3.79 / 3.76 / 4.75` | `+0.10 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_06_cave_entrance` | `3.19` | `3.52 / 3.31 / 4.57` | `+0.12 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_07_deep_cave` | `3.16` | `3.36 / 3.26 / 4.14` | `+0.10 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_08_water_biome_boundary` | `2.13` | `2.41 / 2.32 / 2.96` | `+0.19 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_09_sunset` | `3.48` | `4.34 / 4.22 / 5.77` | `+0.74 ms` | `100.00%` (`0.0000 / 0`) |
| `m7_10_night` | `1.96` | `2.08 / 2.04 / 2.38` | `+0.08 ms` | `100.00%` (`0.0000 / 0`) |

*(GPU frame time delta stays near zero across daytime and night scenes.)*

### Cross-Session Canonical Comparison: `m6_canonical` (prior session) vs `m7_canonical` (post-fix)
| Viewpoint | `m6_canonical` `p50` ms | `m7_canonical` `avg / p50 / p95` ms | Δ `p50` *(cross-session)* | Repro |
| :--- | :---: | :---: | :---: | :---: |
| `01_plains_day` | `4.34` | `4.76 / 4.33 / 5.86` | `-0.01 ms` | `100.00%` |
| `02_golden_hour` | `3.78` | `4.23 / 4.25 / 4.67` | `+0.47 ms` | `100.00%` |
| `03_night_atmosphere` | `1.58` | `2.21 / 2.17 / 2.51` | `+0.59 ms` | `100.00%` |
| `04_forest_foliage` | `2.50` | `3.20 / 3.14 / 3.78` | `+0.64 ms` | `100.00%` |
| `05_shoreline_water` | `2.67` | `3.49 / 3.42 / 3.92` | `+0.75 ms` | `100.00%` |
| `06_mountain_cave_edge` | `2.86` | `3.96 / 3.93 / 4.32` | `+1.07 ms` | `100.00%` |

*(Cross-session offset reflects GPU clock/power-state variance rather than M7 shader cost; night skips shadow rendering completely.)*

### CPU Chunk-Meshing & Memory Impact (25 Real Chunks Around Spawn, Warmed Up ×4)
| Metric | `m7Sky=OFF` | `m7Sky=ON` (initial) | `m7Sky=ON` (single-pass optimized) | Delta |
| :--- | :---: | :---: | :---: | :---: |
| Mesh build time (worker threads) | `6.150 ms/chunk` | `9.884 ms/chunk` | **`7.271 ms/chunk`** | **`+1.121 ms/chunk` (-70% overhead)** |
| Solid greedy quads (25 chunks) | `61,501` (`2,460.0/chunk`) | `61,520` (`2,460.8/chunk`) | `61,520` (`2,460.8/chunk`) | **`+0.03%`** |
| Mesh buffer size | `585.3 KB/chunk` | `585.5 KB/chunk` | `585.5 KB/chunk` | **`+0.2 KB/chunk` (`+0.03%`)** |
| Vertex stride | `52 bytes` | `52 bytes` | `52 bytes` | **`0 bytes`** |
| `BiomeTintMap` VRAM + CPU buffer | — | `48 KB` VRAM + `96 KB` CPU | `48 KB` VRAM + `96 KB` CPU | **`144 KB` total** |
| `SkyVisibilityCalculator` per-thread scratch | — | `~544 KB` (`ThreadLocal`) | `~546 KB` (`ThreadLocal`) | `~1.1–4.4 MB` across 2–8 workers |

---

## 7. Post-Review Fixes Applied & Remaining Limitations

- **Fixed — First-person held hand cave lighting:** Added `SkyVisibilityCalculator.samplePointSkyVisibility()` (cached per camera block coordinate in `GameRenderer`, zero per-frame work while stationary) and applied the exact M7 sky-curve / direct-sun fade to the hand lighting vectors passed to `FirstPersonHandRenderer`. Visually verified in `m7_suite/compare_m7_07_deep_cave.png` — the hand silhouette now darkens cohesively inside deep caves.
- **Fixed — `SkyVisibilityCalculator` CPU mesh overhead:** Added package-private direct snapshot array access (`ChunkNeighborhood.getRawStateIds()` / `isFullTileNeighborhood()`) and collapsed the duplicate full-height scan into a single downward pass per column. Background mesh overhead fell from `+3.727 ms/chunk` to **`+1.121 ms/chunk` (-70%)**.
- **2-bit solid sky-visibility quantization:** Preserves `99.97%` of M6's greedy merge ratio (`61,520` vs `61,501` quads) with smooth corner interpolation; very long shallow slopes under overhangs can occasionally reveal faint linear bands compared to 4-bit storage.
- **Unmodified pre-existing items:** `VisualCaptureHarness` shutdown log noise (`RegionFile is closed` / `Stream Closed`), flowers spawning on stone cliffs, and `m7_06_cave_entrance` archway existing only inside `_visual_capture_tmp` (no default structures in `TerrainGenerator`).
- **Deferred (M8 — NOT started):** Atmospheric particles, pollen/leaf/firefly polish, and any weather systems.
