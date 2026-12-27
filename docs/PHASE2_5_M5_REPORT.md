# Phase 2.5 — M5 Report: Foliage Animation, Translucency & Canopy AO

- **Branch:** `main` (active development branch)
- **Preceding integration commits:**
  - `2fb55fb` — `Merge pull request #12 from Aadhithya-T/feat/phase2.5-visual-overhaul` (M0–M4 merged on `origin/main` after PR #9 Phase 0, PR #10 Phase 1, PR #11 Phase 2; backup branch `backup/phase2.5-visual-overhaul-m4` created at `48fe22c`; `feat/pr6-ownership-performance` verified ancestor of `main`).
  - `3513472` — `fix(water): skip unloaded interior border walls and deduplicate ChunkUploadQueue` (live streaming chunk-border water wall fix committed separately before M5).
- **Scope:** Analytical world-space wind system, species-weighted leaf/grass/flower sway, single-sided cross-foliage optimization, analytical leaf/plant translucency, symmetric `2×2×2` canopy AO + root-to-tip plant AO. **Zero vertex-layout change (`52` bytes intact), zero extra draw calls, zero new textures, zero per-frame Java allocations, zero changes to `GreedySliceMesher`.**
- **Independent toggle:** `RenderingConfig.m5FoliageEnabled` (default `true`) + `RenderingConfig.m5WindStrength` (default `1.0f`) + `--m5-foliage on|off` and `--anim-time T` in `VisualCaptureHarness`.

---

## 1. Implementation Decisions

### Packing inside Existing 52-byte Vertex Layout
Cutout vertices (`buildLeafBlock` and `buildCrossFoliage`) previously hardcoded `aColor = (1, 1, 1)`. M5 packs three foliage attributes cleanly into `aColor` with **zero vertex format expansion** and passes `uIsFoliage = 1` **only** during `chunkRenderer.renderCutout()` (keeping `uIsFoliage = 0` for solid chunks, dropped 3D item entities, and water so items never sway or glow):

| Channel | Leaf blocks (`buildLeafBlock`) | Cross-foliage (`buildCrossFoliage`) |
| :--- | :--- | :--- |
| `aColor.r` | Symmetric `2×2×2` canopy corner AO (`[0.52..1.00]`) | Root-to-tip contact AO (`0.62` base → `1.00` tip) |
| `aColor.g` | Species code: Spruce `0.15`, Dark Oak `0.35`, Oak `0.55`, Birch `0.75` | Flowers (`poppy`/`dandelion`) `0.90`, Tall grass `1.00` |
| `aColor.b` | Symmetric `2×2×2` wind rigidity weight (`0.30` trunk-anchored .. `1.00` outer tips) | Root anchor (`0.00` base locked to ground → `1.00` tip) |

### M5.1 & M5.2 — Analytical Wind System & Sway (`chunk_vertex.glsl`)
- Consistent world-space breeze (`vec2(0.860, 0.510)`) modulated by a slow global swell (`sin(uTime * 0.37)`) and traveling gust fronts (`sin(dot(aPos.xz, vec2(0.055, 0.038)) - uTime * 0.58)`).
- World-position-based phase (`dot(aPos, vec3(0.73, 0.41, 0.59))`) eliminates synchronized motion and guarantees **zero chunk-boundary discontinuities**.
- Symmetric corner evaluation (`ChunkNeighborhood.computeLeafWindWeight`) guarantees adjacent leaf blocks displace identically at shared vertices (no cracking).
- Restrained per-species amplitudes (blocks): Spruce `0.018`, Dark Oak `0.024`, Oak `0.032`, Birch `0.042`, Flowers `0.052`, Tall Grass `0.088` (with slight quadratic tip dip on stems so grass bends instead of stretching).
- Deterministic via `uTime` (`RenderingConfig.fixedAnimationTime`). Verified animated displacement by capturing `uTime = 0.0` (`m5_suite`) vs `uTime = 2.0` (`m5_wind_t2`) with roots locked to turf.

### M5.3 — Analytical Leaf Translucency (`chunk_fragment.glsl`)
- Single-pass view-dependent backlight approximation (`pow(clamp(dot(viewToFrag, lightDir), 0, 1), 3.6)`) with a restrained wrap term (`0.08`), attenuated by `foliageAO` so outer leaves transmit warm green-gold sunlight while dense interiors stay shaded.
- Restrained per-species scales (tuned down after Pass 1 caught over-bright birch lift and high-contrast dark-oak cutout holes in `m5_03_forest_interior`): Birch `0.44`, Oak `0.38`, Spruce `0.28`, Dark Oak `0.24`, Grass/Flowers `0.20`.
- Alpha-test cutout rendering (`alpha < 0.5` discard), depth testing, and M3 material palettes remain completely untouched.

### M5.4 — Canopy & Root Ambient Occlusion (`ChunkNeighborhood.java`, `ChunkMeshBuilder.java`)
- `computeLeafCornerAO` inspects the symmetric `2×2×2` cell neighborhood around vertex `(vx, vy, vz)`: subtracts `1` for the owning leaf block so **isolated single leaves stay `1.00`**; adjacent leaves (`0.052` each) and solid occluders (`0.115` each) shade dense interiors smoothly down to `0.52` minimum (never crushed black), with a gentle crown cue (`+0.05` top face, `-0.08` underside).
- Cross-foliage (`tall_grass`, `poppy`, `dandelion`) uses `0.62` at base vertices and `1.00` at tips so stems sit firmly in grass blocks.

### M5.5 — Cross-Foliage Cleanup (`ChunkMeshBuilder.java`)
- Removed the redundant manual back-face quad in `addFoliageQuad()` since `ChunkRenderer.renderCutout()` already disables `GL_CULL_FACE` — **cutting cross-foliage triangle count in half**.

---

## 2. Files Modified
- `engine/src/com/mcjournal/ChunkNeighborhood.java` — `isLeaves`, `isLog`, `computeLeafCornerAO`, `computeLeafWindWeight`.
- `engine/src/com/mcjournal/ChunkMeshBuilder.java` — species codes, canopy/root AO & wind weight packing in `aColor`, single-sided cross-foliage quads.
- `engine/src/com/mcjournal/client/RenderingConfig.java` — `m5FoliageEnabled`, `m5WindStrength`.
- `engine/src/com/mcjournal/client/GameRenderer.java` — `uM5FoliageEnabled`, `uWindStrength`, `uIsFoliage` (strictly `1` only for `renderCutout()`).
- `engine/resources/shaders/chunk_vertex.glsl` — analytical world-space wind sway & gust system.
- `engine/resources/shaders/chunk_fragment.glsl` — foliage AO channel unpacking (`vColor.r`) and analytical green-tinted translucency.
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` — `--m5-foliage on|off`, `--anim-time T`, `--m5-suite` (6 dedicated foliage shots).

---

## 3. Performance Measurements (3 Warmed-Up Runs, Median `p50` ms)

`NVIDIA GeForce RTX 4050 Laptop GPU` | `1280×720` | `RD=12` | `10` warmup + `3 × 25 = 75` timed frames (`glFinish()`) | `fixedAnimationTime=0.0`:

### Dedicated M5 Foliage Suite (`m5_suite_before` vs `m5_suite`)
| Viewpoint | `m5Foliage=off` (`avg / p50 / p95`) | `m5Foliage=on` (`avg / p50 / p95`) | Median Δ | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: |
| `m5_01_plains_grass` | `2.79 / 2.32 / 3.33 ms` | `3.43 / 2.29 / 10.18 ms` | `-0.03 ms` | `100.00%` (`0.0000 / 0`) |
| `m5_02_forest_exterior` | `1.70 / 1.63 / 2.19 ms` | `1.81 / 1.75 / 2.32 ms` | `+0.12 ms` | `100.00%` (`0.0000 / 0`) |
| `m5_03_forest_interior` | `2.38 / 2.32 / 3.04 ms` | `2.52 / 2.42 / 3.07 ms` | `+0.10 ms` | `100.00%` (`0.0000 / 0`) |
| `m5_04_forest_sunset` | `1.47 / 1.43 / 1.68 ms` | `1.43 / 1.37 / 1.79 ms` | `-0.06 ms` | `100.00%` (`0.0000 / 0`) |
| `m5_05_forest_night` | `1.62 / 1.59 / 1.80 ms` | `1.62 / 1.58 / 1.93 ms` | `-0.01 ms` | `100.00%` (`0.0000 / 0`) |
| `m5_06_foliage_closeup` | `1.27 / 1.25 / 1.54 ms` | `1.50 / 1.33 / 2.52 ms` | `+0.08 ms` | `100.00%` (`0.0000 / 0`) |

### Canonical 6-Shot Suite (`m5_foliage` vs `m4_water`, `benchRuns=3`)
| Viewpoint | M4 `p50` ms | M5 `avg / p50 / p95` | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: |
| `01_plains_day` | `3.01 ms` | `3.95 / 2.71 / 10.25 ms` | `100.00%` (`0.0000 / 0`) |
| `02_golden_hour` | `2.34 ms` | `2.08 / 2.03 / 2.56 ms` | `100.00%` (`0.0000 / 0`) |
| `03_night_atmosphere` | `1.85 ms` | `1.74 / 1.69 / 2.16 ms` | `100.00%` (`0.0000 / 0`) |
| `04_forest_foliage` | `1.37 ms` | `1.36 / 1.30 / 1.70 ms` | `100.00%` (`0.0000 / 0`) |
| `05_shoreline_water` | `1.65 ms` | `1.81 / 1.76 / 2.15 ms` | `100.00%` (`0.0000 / 0`) |
| `06_mountain_cave_edge` | `1.56 ms` | `1.40 / 1.35 / 1.58 ms` | `100.00%` (`0.0000 / 0`) |

---

## 4. Screenshots & Comparisons
- **`docs/screenshots/phase2.5/m5_suite/`:** 6 dedicated foliage views (`m5_01_plains_grass`, `m5_02_forest_exterior`, `m5_03_forest_interior`, `m5_04_forest_sunset`, `m5_05_forest_night`, `m5_06_foliage_closeup`) and `compare_<shot>.png` vs `m5_suite_before/`.
- **`docs/screenshots/phase2.5/m5_wind_t2/`:** Wind animation verification at `uTime = 2.0` vs `m5_suite` (`uTime = 0.0`).
- **`docs/screenshots/phase2.5/m5_foliage/`:** Canonical 6 views, `compare_<shot>.png` vs `m4_water`, and `compare_m3_vs_m5_{01_plains_day,04_forest_foliage,05_shoreline_water,06_mountain_cave_edge}.png`.

---

## 5. Test Results
- `headlessTest`: **`37/37` suites PASSED** in `34,731 ms` (includes `TreeFoliageAndNewTreesTest`, `ChunkMeshingTest`, `MaterialAtlasLoaderTest`, `FastNoiseLiteIntegrationTest`, `ChunkConcurrencyRegressionTest`).
- `fullTest`: **`42/42` suites PASSED** in `39,932 ms` (`BUILD SUCCESSFUL in 51s`).
- Visual regression check confirms M1 lighting/AO, M2 sky/clouds/fog, M3 material palette, and M4 water remain intact.

---

## 6. Known Limitations
- **Dark-oak cutout pinholes in backlit interior shots:** In `m5_03_forest_interior.png`, a few dark-oak cutout holes reveal shadowed interior bark/leaves behind sunlit front faces, creating faint dark dots when viewed close up against direct sunlight.
- **No cast directional shadows (M6)** or **cave/sky-visibility darkening (M7)** yet — awaiting authorization.
- **Pre-existing non-M5 observations:** `TerrainGenerator` flowers on sheer stone cliffs, diagonal cobblestone tile cadence, and `VisualCaptureHarness` teardown log noise (`RegionFile is closed` / `Stream Closed`).
- **Note on `main` branch state:** PR #10 (`feat/phase1-fastnoise-lite`) and PR #11 (`feat/phase2-material-maker-workflow`) were already merged onto `origin/main` before this session; history was left untouched and not rewritten.
