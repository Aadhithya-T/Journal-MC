# Phase 2.5 — M4 Report: Stylized Water Visual Overhaul

- **Branch:** `feat/phase2.5-visual-overhaul`
- **Reference baselines:** `m3_materials` (`3ab1d24`), `m2_final` (`53f7751`), `m1_parity` (`085e985`), and `m0_baseline` (`776331e`)
- **Scope:** Water geometry `yOffset` fix, symmetric vertex-corner shoreline factor & overhang AO, rotated 3-octave anti-aliased wave heightfield normals, animated organic shoreline foam, 4-stop Beer-Lambert depth/transparency gradient, analytical sky/horizon/cloud/sun reflections, and underwater Snell-window underside blending. **No vertex layout changes (`52` bytes intact), no extra render passes/FBOs, no SSR or ray marching, zero new dependencies, zero per-frame allocations.**
- **Independent toggle:** `RenderingConfig.m4StylizedWaterEnabled` (`uM4StylizedWater`, default `true`) + `--m4-water on|off` in `VisualCaptureHarness`. When `false`, `chunk_fragment.glsl` runs the M1 baseline water shader verbatim.

---

## 1. Architecture & Implementation Decisions

| Area | File(s) | Decision |
| :--- | :--- | :--- |
| **Water surface `yOffset` fix** | `ChunkMeshBuilder.java` | Applied `yOffset = -0.1f` **only to top corners (`c[i][1] == 1`) of surface water blocks (`!isWater(x, y+1, z)`)** instead of shifting all faces/bottoms down `-0.1f`. Keeps submerged water blocks flush (`0..1`) and vertical sides watertight against terrain floors. |
| **Symmetric shoreline factor & overhang AO** | `ChunkNeighborhood.java`, `ChunkMeshBuilder.java` | Replaced binary 4-neighbor `computeWaterShoreline` with a **symmetric 2×2 vertex-core + outer ring distance factor** (`1.00` touching solid core, `0.48` ring-1 cardinal, `0.22` diagonal, `0.00` open water), eliminating `+X/-X` directional bias while staying strictly inside the `3×3` neighborhood. Packed soft symmetric overhang AO (`1.00 / 0.86 / 0.74 / 0.64` from `y+1` solid occluders) into the previously unused `vColor.b` channel (zero vertex-size increase). Zeroed shoreline foam weight on submerged vertical/bottom faces (`!isSurface`). |
| **Rotated 3-octave waves + anti-aliasing** | `chunk_fragment.glsl` | Replaced the axis-aligned 2-sine normal (which caused checkerboard moiré) with true analytical partial derivatives `(dh/dx, dh/dz)` of 3 non-orthogonal rotated wave octaves (`0.866/0.500`, `-0.530/0.848`, `0.292/-0.956`) plus gentle cross-domain swell warp, shallow-water damping, per-octave distance fades (`14..42`, `22..68`, `34..102` blocks), and grazing-angle softening (`smoothstep(0.05, 0.34, viewDir.y)`). Eliminates both checkerboard moiré and parallel horizon stripes. |
| **Animated organic shoreline foam** | `chunk_fragment.glsl` | Rendered **only** on top faces above water (`norm.y > 0.5 && uIsUnderwater == 0`), combining the symmetric `shorelineFactor` (`vColor.g`) and `waterDepth` (`vColor.r * 8.0`) with rotated multi-sine breakup and inward lapping motion driven by `uTime` (deterministic when `fixedAnimationTime = 0.0`). Distance-faded (`55..140` blocks) and lit by scene ambient/direct light so foam adapts naturally from crisp ivory at noon to peach-gold at sunset and silver-navy at night. |
| **4-stop Beer-Lambert depth & transparency** | `RenderingConfig.java`, `chunk_fragment.glsl` | Preserved Beer-Lambert transmission (`exp(-0.36 * waterDepth)`), mapping alpha smoothly from `0.30` (clear shallow sandy coves) to `0.92` (deep ocean). Smooth `smoothstep` transitions across 4 linear HDR stops (`M4_WATER_EDGE_COLOR → M4_WATER_SHALLOW_COLOR → M4_WATER_MID_COLOR → M4_WATER_DEEP_COLOR`) plus subtle daytime shallow-water under-surface sunlight shimmer. |
| **Analytical reflections & specular** | `GameRenderer.java`, `chunk_fragment.glsl` | Replaced flat single-color sky reflection with an analytical reflection matching M2's actual sky gradient (`uZenithColor`, `uMidSkyColor`, `uHorizonColor`, `uHorizonWarmColor`, azimuthal solar Mie glow), capped Schlick Fresnel (`F0 = 0.03`, max `0.64`) to preserve stylized blue identity, an ultra-cheap optional analytical cloud reflection tint (`uCloudsEnabled == 1`), and distance-stabilized dual-lobe sun/moon specular (`broadSheen` + `coreSparkle`). |
| **Underwater underside** | `chunk_fragment.glsl` | When `uIsUnderwater == 1 && norm.y < -0.5`, draws a soft aquatic Snell-window sky glow blended directly into `uFogColor` (underwater fog) with zero surface foam. M1's underwater fog and fixed night green channel remain completely untouched. |
| **Validation & multi-run benchmarking** | `VisualCaptureHarness.java` | Added `--m4-water on|off`, `--bench-runs N` (multi-run warmed-up median timing), and `--m4-suite` (6 dedicated water validation views: daytime shoreline, sunset shoreline, night shoreline, shallow water, deep ocean, underwater). |

---

## 2. Iterative Visual Review Adjustments (Pass 1 → Pass 2)
The initial M4 capture pass caught three issues that were fixed before final validation:
1. **Parallel horizon wave stripes (`m4_05_deep_water`, `m4_02_shoreline_sunset`):** Broad swell octave remained too strong at low grazing angles. Added domain-warp crest curvature, tightened octave distance fades (`34..102` max), added grazing-angle softening, and softened cloud reflection opacity (`0.28..0.34 → 0.18..0.24`). Result: calm, seamless horizon ocean with zero zebra stripes or moiré.
2. **Over-broad shallow shoreline foam (`m4_04_shallow_water`):** Tightened `contactBand` threshold (`0.56..0.96 → 0.75..0.98`) and thinned `shallowRibbon` so foam forms delicate frothy lace hugging bank blocks while leaving adjacent shallow sand crystal clear.
3. **Bright sharp underwater ceiling (`m4_06_underwater`):** Replaced flat bright sky-blue underside tint with soft `uFogColor`-blended Snell-window glow matching the deep ocean fog volume below.

---

## 3. Performance Measurements (3 Warmed-Up Runs, Median `p50` ms)

`NVIDIA GeForce RTX 4050 Laptop GPU` | `1280×720` | `RD=12` | `10` warmup + `3 × 25 = 75` timed frames (`glFinish()`) per shot | `fixedAnimationTime=0.0`:

### Dedicated M4 Water Suite (`m4_suite_before` vs `m4_suite`)
| Viewpoint | Before `m4Water=off` (`avg / p50 / p95`) | After `m4Water=on` (`avg / p50 / p95`) | Median Δ | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: |
| `m4_01_shoreline_day` | `5.35 / 3.30 / 11.04 ms` | `5.17 / 2.59 / 12.20 ms` | `-0.71 ms` | `100.00%` (`0.0000 / 0`) |
| `m4_02_shoreline_sunset` | `1.84 / 1.77 / 2.42 ms` | `1.77 / 1.72 / 2.20 ms` | `-0.05 ms` | `100.00%` (`0.0000 / 0`) |
| `m4_03_shoreline_night` | `1.36 / 1.32 / 1.64 ms` | `1.33 / 1.29 / 1.62 ms` | `-0.03 ms` | `100.00%` (`0.0000 / 0`) |
| `m4_04_shallow_water` | `1.93 / 1.88 / 2.14 ms` | `1.59 / 1.56 / 1.97 ms` | `-0.32 ms` | `100.00%` (`0.0000 / 0`) |
| `m4_05_deep_water` | `1.08 / 1.02 / 1.40 ms` | `1.08 / 1.06 / 1.24 ms` | `+0.04 ms` | `100.00%` (`0.0000 / 0`) |
| `m4_06_underwater` | `1.32 / 1.31 / 1.66 ms` | `1.13 / 1.11 / 1.37 ms` | `-0.20 ms` | `100.00%` (`0.0000 / 0`) |

### Canonical 6-Shot Suite (`m4_water`, `benchRuns=3`)
| Viewpoint | M3 `avg` (1 run) | M4 `avg / p50 / p95` (3 runs) | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: |
| `01_plains_day` | `10.28 ms` | `4.40 / 3.01 / 10.86 ms` | `100.00%` (`0.0000 / 0`) |
| `02_golden_hour` | `2.63 ms` | `2.46 / 2.34 / 3.21 ms` | `100.00%` (`0.0000 / 0`) |
| `03_night_atmosphere` | `3.02 ms` | `1.89 / 1.85 / 2.28 ms` | `100.00%` (`0.0000 / 0`) |
| `04_forest_foliage` | `2.38 ms` | `1.41 / 1.37 / 1.70 ms` | `100.00%` (`0.0000 / 0`) |
| `05_shoreline_water` | `2.73 ms` | `1.70 / 1.65 / 2.15 ms` | `100.00%` (`0.0000 / 0`) |
| `06_mountain_cave_edge` | `2.56 ms` | `1.65 / 1.56 / 2.26 ms` | `100.00%` (`0.0000 / 0`) |

No performance regression detected; all steady-state medians stay within **`1.06–3.01 ms`** (`330–940` GPU FPS equivalent on RTX 4050).

---

## 4. Screenshots & Comparisons
- **`docs/screenshots/phase2.5/m4_water/`:** canonical 6 shots, `compare_<shot>.png` vs `m3_materials`, and `compare_m0_vs_m4_{01_plains_day,02_golden_hour,05_shoreline_water}.png`.
- **`docs/screenshots/phase2.5/m4_suite/`:** dedicated 6 water validation shots (`m4_01_shoreline_day`, `m4_02_shoreline_sunset`, `m4_03_shoreline_night`, `m4_04_shallow_water`, `m4_05_deep_water`, `m4_06_underwater`) and `compare_<shot>.png` vs `m4_suite_before` (`m4Water=false`).
- **`docs/screenshots/phase2.5/m4_suite_before/`:** baseline captures with `m4Water=false` and M1–M3 active.
- Regression check: `04_forest_foliage`, `06_mountain_cave_edge`, sky/fog parity, clouds, hand exposure, AO, and M3 palette are visually unchanged.

---

## 5. Test Results
- `headlessTest` (`.\gradlew.bat headlessTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"`): **`35/35` suites PASSED** in `33,112 ms` (including `ChunkMeshingTest`, `PhysicsAndFluidTest`, `FiniteTerrainGenerationTest`).
- `fullTest` (`.\gradlew.bat fullTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"`): **`40/40` suites PASSED** in `38,933 ms` (`BUILD SUCCESSFUL in 50s`).

---

## 6. Known Limitations & Deliberately Deferred Features
- **Projected caustics on submerged solid terrain:** Deliberately **deferred**. Because the `52`-byte solid vertex layout has no `isSubmerged` flag, projecting caustics purely by `vWorldPos.y < SEA_LEVEL` would leak caustics onto dry underground caves below `y = 62`. Shallow water instead uses an under-surface daytime sunlight shimmer strictly inside the water pass.
- **Screen-space reflections / planar mirror FBO / volumetric ray marching:** Deliberately avoided per scope and performance budget; analytical sky + gentle cloud reflections preserve voxel-adventure style at near-zero cost.
- **Meshing note:** Water quads remain un-merged per block (matching existing `ChunkMeshBuilder` architecture). `computeWaterColumnDepth` was kept unchanged to minimize scope; only `computeWaterShoreline` was upgraded to symmetric 4-cell vertex centering.
- **M4.6 live `glfwGetTime()` animation:** Verified deterministically at `fixedAnimationTime = 0.0` (`100.00%` reproducibility). Continuous motion uses smooth bounded `uTime` phase multipliers.
- **Pre-existing non-M4 items:** `TerrainGenerator` flowers on sheer stone cliffs, diagonal cobblestone tile pattern, and `VisualCaptureHarness` shutdown log noise (`RegionFile is closed` / `Stream Closed`).
- **M5–M8 not started:** Foliage wind/translucency/cleanup, directional shadow mapping, biome tinting/cave darkening, and ambient particles await authorization.
