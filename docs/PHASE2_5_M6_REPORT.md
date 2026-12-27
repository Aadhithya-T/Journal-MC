# Phase 2.5 — M6 Report: Directional Shadow Mapping

- **Branch:** `main` (active development branch)
- **Prerequisite Gate (M5):** Passed directly on committed `main` (`bf9934c`) prior to any M6 change — clean working tree, `docs/PHASE2_5_M5_REPORT.md` and all M5 capture suites verified, `headlessTest` **`37/37` (`35,021 ms`)**, `fullTest` **`42/42` (`40,051 ms`)**.
- **Scope:** OpenGL 3.3 Core single stabilized directional sun shadow map (`GL_DEPTH_COMPONENT24`, hardware `sampler2DShadow` comparison + configurable PCF), texel-snapped orthographic light frustum, independent shadow frustum culling, matching M5 wind sway for cutout foliage shadows, water excluded from shadow casting, strict `rawSunDir.y` day/night fade (night skips depth pass completely). **Zero 52-byte vertex layout changes, zero changes to `GreedySliceMesher`, zero extra dependencies, zero per-frame Java allocations.**
- **Independent toggles & config (`RenderingConfig`):**
  - `m6ShadowsEnabled = true`
  - `m6ShadowResolution = 2048` (clamped `[256..4096]`, dynamic reallocation only on change)
  - `m6ShadowDistance = 72.0f` (`144×144` block ortho coverage, centered `0.35 * halfExtent` ahead along horizontal look vector)
  - `m6ShadowStrength = 0.85f` (attenuates direct sunlight only; ambient hemisphere sky/ground light stays intact)
  - `m6ShadowPcfMode = 1` (`0` = 1-tap hardware bilinear, `1` = 3×3 PCF default, `2` = 5×5 PCF)
  - `m6ShadowBiasMin = 0.00035f`, `m6ShadowBiasSlope = 0.0014f`, `m6ShadowNormalOffset = 0.042f`, `m6ShadowPolyOffsetFactor = 1.6f`, `m6ShadowPolyOffsetUnits = 2.0f`

---

## 1. Architecture & Implementation Decisions

### Depth FBO & Light-Space Projection (`ShadowMapRenderer.java`)
- Single depth-only FBO (`GL_DEPTH_COMPONENT24`, `GL_DRAW_BUFFER = GL_NONE`, `GL_READ_BUFFER = GL_NONE`, ~12 MB at `2048×2048`).
- Hardware comparison sampling (`GL_LINEAR`, `GL_COMPARE_REF_TO_TEXTURE`, `GL_LEQUAL`) with `GL_CLAMP_TO_BORDER` white `(1,1,1,1)` so fragments outside the ortho box remain cleanly lit.
- **Texel snapping:** Origin-anchored `lookAt` matrix + snapping `(focusLS.x, focusLS.y, focusLS.z)` to integer multiples of `(2 * halfExtent) / resolution` locks shadow texels in world space during camera movement and rotation. Depth half-span is `±260.0` blocks (`520` total blocks, ~`0.00003` blocks per 24-bit depth step).
- **Independent shadow frustum culling:** Reuses a second zero-allocation `FrustumCuller` updated with `(lightProjection, lightView)` in `ChunkRenderer.updateShadowVisibility()` so sun-side trees and mountain peaks outside the camera frustum still cast accurate shadows into view without altering `lastRenderedChunks` for the F3 HUD.
- **Smooth frustum edge fade:** `edgeFade = 1.0 - smoothstep(0.41, 0.495, max(|u-0.5|, |v-0.5|))` dissolves shadows gracefully at the box perimeter with zero hard rectangular border.

### Bias, Polygon Offset & Filtering (`chunk_fragment.glsl`)
- Combines shadow-pass `GL_POLYGON_OFFSET_FILL(1.6, 2.0)`, small receiver normal offset (`0.042 * (1 - 0.5 * rawNdotL)` solid, `0.45x` on foliage), and slope-scaled depth bias (`max(0.0014 * (1 - rawNdotL), 0.00035)`).
- Eliminates flat-surface shadow acne and vertical striping without peter-panning at pillar bases, corners, or overhanging eaves.
- Default `3×3` hardware bilinear PCF (`uShadowPcfMode == 1`) balances crisp voxel readability with soft stylized edges.

### Geometry, Cutout Foliage & Water
- **Solid pass (`renderShadowSolid`):** `GL_BACK` culling, depth-only write, skips texture fetch in `shadow_fragment.glsl`.
- **Cutout foliage pass (`renderShadowCutout`):** `GL_CULL_FACE` disabled (matches main cutout pass), `shadow_vertex.glsl` executes the **exact same M5 analytical wind displacement** as `chunk_vertex.glsl`, and `shadow_fragment.glsl` samples `textureLod(..., 0.0)` with identical sub-tile UV clamping (`alpha < 0.5` discard) so distant oak/birch/spruce canopies preserve crisp silhouette shadows locked to moving leaves and tall grass.
- **Water:** Excluded from casting opaque shadows; shallow/top water softly attenuates direct sunlight, sun specular glints, and foam direct light when inside cast shadows. Underwater mode disables shadow pass/sampling to preserve M1/M4 underwater rendering verbatim.
- **M5 Translucency interplay:** Backlit foliage translucency uses `mix(0.32, 1.0, shadowVis)` so sunlit edges stay warm and dappled without overly glowing inside cast mountain shadows.

### Time-of-Day Integration (WorldClock / `AtmosphericTimeSystem`)
- `shadowFade = smoothstep(0.02, 0.14, rawSunDir.y)` uses **raw astronomical sun elevation** rather than flipped moon `effectiveSunDir`.
- At tick `11450` (`sunY = 0.172`) and `520` (`sunY = 0.163`): full long sunset/sunrise shadows.
- At canonical golden hour `11700` (`sunY = 0.095`): smoothly faded long twilight shadows.
- Below `rawSunDir.y <= 0.02` (dusk/midnight/tick `22200`): `shadowFade == 0.0`, shadow pass skipped entirely (`sh=0(0.00ms)`), guaranteeing nighttime moon lighting never uses daytime sun shadows.
- Projection elevation clamps gently at `MIN_PROJ_SUN_Y = 0.10` with collinear-up guard (`abs(dir.y) > 0.95`) for stable matrices across all 24,000 ticks.

---

## 2. Files Added & Modified

**Added:**
- `engine/src/com/mcjournal/client/ShadowMapRenderer.java` — depth FBO management, texel-snapped projection math, `shadowFade`, lifecycle cleanup.
- `engine/resources/shaders/shadow_vertex.glsl` — light-space vertex pass with verbatim M5 foliage wind displacement.
- `engine/resources/shaders/shadow_fragment.glsl` — mip-0 sub-tile alpha cutout discard (opaque skips texture lookup).
- `engine/src/com/mcjournal/test/ShadowMappingTest.java` — headless math test suite (resolution clamp, day/night fade, 24k-tick stability, texel snapping, depth ordering, defaults).

**Modified:**
- `engine/src/com/mcjournal/client/RenderingConfig.java` — M6 shadow toggles and parameters.
- `engine/src/com/mcjournal/client/ChunkRenderer.java` — `shadowChunks`, `updateShadowVisibility()`, `renderShadowSolid()`, `renderShadowCutout()`.
- `engine/src/com/mcjournal/client/GameRenderer.java` — `ShadowMapRenderer` init/cleanup, shadow pass before sky/world, texture unit `1` binding & restore.
- `engine/resources/shaders/chunk_fragment.glsl` — `computeShadowVisibility()`, direct-light/specular/foam/translucency integration.
- `engine/src/com/mcjournal/test/MasterTestSuite.java` — registered `ShadowMappingTest`.
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` — `--m6-shadows`, `--shadow-res`, `--shadow-dist`, `--shadow-strength`, `--shadow-pcf`, `--m6-suite` (8 viewpoints including temporary harness-only contact pavilion in `_visual_capture_tmp`).

---

## 3. Performance Measurements (RTX 4050 Laptop, `1280×720`, `RD=12`, 3 Warmed-Up Runs)

All measurements use `10` warmup + `3 × 25 = 75` timed frames (`glFinish()`) with `fixedAnimationTime=0.0`.

### M6.5 Dedicated Suite: `m6Shadows=off` vs `m6Shadows=on` (`2048×2048`, `3×3 PCF`)
| Viewpoint | `off` (`p50` ms) | `on` (`avg / p50 / p95` ms) | Δ `p50` | Shadow Chunks | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `m6_01_plains_noon` | `3.97` | `5.21 / 5.17 / 6.22` | `+1.20 ms` | `160` | `100.00%` (`0.0000 / 0`) |
| `m6_02_forest_shadows` | `2.24` | `3.05 / 3.10 / 3.81` | `+0.86 ms` | `191` | `100.00%` (`0.0000 / 0`) |
| `m6_03_mountain_terrain` | `2.52` | `3.70 / 3.58 / 4.52` | `+1.06 ms` | `198` | `100.00%` (`0.0000 / 0`) |
| `m6_04_sunset_long` | `2.74` | `3.19 / 3.12 / 3.69` | `+0.38 ms` | `214` | `100.00%` (`0.0000 / 0`) |
| `m6_05_sunrise` | `2.55` | `3.33 / 3.33 / 3.92` | `+0.78 ms` | `199` | `100.00%` (`0.0000 / 0`) |
| `m6_06_night_atmosphere` | `2.38` | `1.76 / 1.75 / 1.97` | `-0.63 ms` *(pass skipped)* | `0` (`0.00 ms`) | `100.00%` (`0.0000 / 0`) |
| `m6_07_structure_contact` | `1.22` | `2.88 / 2.80 / 3.53` | `+1.58 ms` | `208` | `100.00%` (`0.0000 / 0`) |
| `m6_08_overhang_cave` | `1.63` | `3.23 / 3.21 / 3.65` | `+1.58 ms` | `194` | `100.00%` (`0.0000 / 0`) |

### Resolution & PCF Kernel Sweep (`p50` ms, 3×25 warmed-up frames)
| Viewpoint | `off` | `1024 / 3×3` | `2048 / 1-tap` | **`2048 / 3×3` (default)** | `2048 / 5×5` | `4096 / 3×3` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| `m6_01_plains_noon` | `3.97` | `5.92` | `5.11` | **`5.17`** | `5.77` | `5.58` |
| `m6_02_forest_shadows` | `2.24` | `3.46` | `3.26` | **`3.10`** | `3.48` | `4.03` |
| `m6_03_mountain_terrain` | `2.52` | `4.31` | `3.61` | **`3.58`** | `4.39` | `5.49` |
| `m6_04_sunset_long` | `2.74` | `3.49` | `3.26` | **`3.12`** | `3.64` | `4.19` |
| `m6_05_sunrise` | `2.55` | `3.29` | `3.35` | **`3.33`** | `3.80` | `5.22` |
| `m6_06_night_atmosphere` | `2.38` | `1.74` | `1.71` | **`1.75`** | `1.74` | `2.29` |
| `m6_07_structure_contact` | `1.22` | `2.65` | `2.83` | **`2.80`** | `3.13` | `4.55` |
| `m6_08_overhang_cave` | `1.63` | `3.04` | `3.15` | **`3.21`** | `3.62` | `4.10` |

*(`2048×2048` + `3×3 PCF` is the sweet spot: `12 MB` depth texture, `193–357 FPS` daytime, no meaningful speedup from dropping to `1024` because the depth pass is mostly draw-call/vertex bound rather than fill-rate bound, and avoids the `+0.4–1.9 ms` / `48 MB` cost of `4096`.)*

### Canonical 6-Shot Suite: M5 (`m5_foliage`) vs M6 (`m6_canonical`)
| Viewpoint | M5 `p50` ms | M6 `avg / p50 / p95` ms | Δ `p50` | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: |
| `01_plains_day` | `2.71` | `5.86 / 4.34 / 18.42` | `+1.63 ms` | `100.00%` (`0.0000 / 0`) |
| `02_golden_hour` | `2.03` | `3.79 / 3.78 / 4.41` | `+1.75 ms` | `100.00%` (`0.0000 / 0`) |
| `03_night_atmosphere` | `1.69` | `1.63 / 1.58 / 1.99` | `-0.11 ms` | `100.00%` (`0.0000 / 0`) |
| `04_forest_foliage` | `1.30` | `2.56 / 2.50 / 2.98` | `+1.20 ms` | `100.00%` (`0.0000 / 0`) |
| `05_shoreline_water` | `1.76` | `2.86 / 2.67 / 3.63` | `+0.91 ms` | `100.00%` (`0.0000 / 0`) |
| `06_mountain_cave_edge` | `1.35` | `2.86 / 2.86 / 3.11` | `+1.51 ms` | `100.00%` (`0.0000 / 0`) |

---

## 4. Screenshots & Visual Review
- **`docs/screenshots/phase2.5/m6_suite/`** (and `m6_suite_before/`): 8 dedicated viewpoints (`m6_01_plains_noon`, `m6_02_forest_shadows`, `m6_03_mountain_terrain`, `m6_04_sunset_long`, `m6_05_sunrise`, `m6_06_night_atmosphere`, `m6_07_structure_contact`, `m6_08_overhang_cave`) + side-by-side `compare_*.png`.
  - Note: `m6_07_structure_contact` renders a deterministic cobblestone/oak-log/leaf-pergola test shelter placed **only** inside the temporary `_visual_capture_tmp` world (`TerrainGenerator` has no default registered structures and was not modified).
- **`docs/screenshots/phase2.5/m6_canonical/`:** Canonical 6-shot suite with side-by-side `compare_*.png` against `m5_foliage`. All M1–M5 elements (sky, clouds, fog, material palette, water/foam/depth, foliage wind/translucency/AO, hand exposure) verified intact with zero regressions.
- **`docs/screenshots/phase2.5/m6_wind_t2/`:** `uTime = 2.0` vs `m6_suite` (`uTime = 0.0`) confirming swaying tall grass and foliage stay locked to their cast shadows with zero detachment.

---

## 5. Test Results
- `ShadowMappingTest`: **PASSED** (resolution clamp, day/night shadow fade against `AtmosphericTimeSystem` / `WorldClock`, 24k-tick finite/non-degenerate matrix stability, texel-snapping invariance, depth ordering & sun-side near-plane clearance, defaults).
- `headlessTest`: **`38/38` suites PASSED** in `35,008 ms`.
- `fullTest`: **`43/43` suites PASSED** in `40,067 ms` (`BUILD SUCCESSFUL in 1m 26s`).

---

## 6. Known Limitations
- **Single-map ortho coverage (`144×144` blocks):** Terrain beyond `72` blocks from the forward-biased focus fades smoothly to lit (no cascades implemented yet; avoids cascade seam complexity while keeping near/mid shadows sharp at `0.070` blocks/texel).
- **Per-chunk draw calls:** Shadow pass adds ~`158–254` solid+cutout chunk draws during daytime (`0` at night). Total frame time remains `2.5–5.2 ms` on RTX 4050; lower-cost `1024`/`pcf=0` settings and `m6ShadowsEnabled = false` are available for weaker hardware.
- **`m6_08_overhang_cave` framing:** Seed `20261223` did not expose a large horizontal cave arch with a clear open-air sightline near spawn; the shot captures a real shadowed steep cliff transition instead. True sky-visibility cave darkening belongs to **M7**.
- **`m6_07_structure_contact` pergola angle:** From the diagonal front camera, the oak-leaf pergola on the right side of the pavilion is partially occluded by the shelter wall; the stone pillar, oak corner logs, recessed doorway, and overhanging roof eaves clearly show tight zero-gap contact shadows.
- **No dropped-item shadows:** `ItemEntityManager` meshes are not rendered into the shadow pass.
- **Pre-existing non-M6 observations:** Flowers spawning on sheer stone cliffs, diagonal cobblestone tile cadence, and `VisualCaptureHarness` shutdown log noise (`RegionFile is closed` / `Stream Closed`).
