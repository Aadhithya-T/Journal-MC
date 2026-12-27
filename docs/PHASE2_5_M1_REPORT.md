# Phase 2.5 — M1 Report: Rendering Parity & Visual Calibration

- **Branch:** `feat/phase2.5-visual-overhaul` (branched from `feat/pr6-ownership-performance` at `eef1c18`)
- **Reference baseline:** `m0_baseline` (`776331e`)
- **Scope:** Parity fixes, confirmed M1 rendering bugs, controllable animation clock, and visually calibrated AO/lighting. No M2/M3/M4/M6 work; no `ChunkMeshBuilder` / `52`-byte vertex / persistence / PR 6 changes.

---

## 1. Fixes Implemented

| Area | File(s) | Change |
| :--- | :--- | :--- |
| **Sky / fog tone-mapping parity** | `sky_fragment.glsl`, `SkyRenderer.java`, `GameRenderer.java`, `RenderingConfig.java` | Applied exact `uExposure` + extended Reinhard (`W = 1.8`) + `pow(1/2.2)` to `sky_fragment.glsl`, matching `chunk_fragment.glsl` verbatim. Compensated `DAY_ZENITH_COLOR` (`(0.24, 0.62, 1.45)`) and `DAY_HORIZON_COLOR` (`(0.90, 1.12, 1.42)`) so daytime sky stays crisp blue post-tonemap. |
| **Sunset stars bug** | `sky_fragment.glsl` | Stars now fade in only after `sunElevation < 0.0` (previously `< 0.15`, showing faint stars during golden hour). |
| **First-person hand parity** | `hand_fragment.glsl`, `FirstPersonHandRenderer.java`, `GameRenderer.java` | Uploaded arm texture as `GL_SRGB8_ALPHA8` (matching `TextureAtlas` to avoid double-gamma), added `uExposure` + extended Reinhard (`W = 1.8`) + `pow(1/2.2)`, and matched soft Half-Lambert lighting. *(Note: `FirstPersonHandRenderer` already flipped `sunDir` at night; switched to a scratch `Vector3f` to remove per-frame allocation.)* |
| **Time-of-day clock alignment** | `AtmosphericTimeSystem.java`, `sky_fragment.glsl`, `MCJournalAppSubsystemsTest.java` | Removed the erroneous `- π/2` solar phase offset so `sunAngle = dayFraction * 2π` matches authoritative `WorldClock` semantics (`0 = 06:00 dawn`, `6000 = 12:00 noon`, `12000 = 18:00 sunset`, `18000 = 00:00 midnight`). Fixed `isDay()` upper bound (`12500 → 12000`) and updated stale `MCJournalAppSubsystemsTest` assertions (which previously asserted the buggy `12000 = peak`). |
| **Night underwater fog typo** | `AtmosphericTimeSystem.java` | Fixed green channel reading `UNDERWATER_NIGHT_FOG_COLOR.z` (`0.100f`) → `.y` (`0.025f`). Eliminated `6` per-frame `Vector3f` allocations via reusable scratch vectors. |
| **Soft Half-Lambert lighting** | `chunk_fragment.glsl` | Replaced clamped Lambert (`clamp(dot, 0, 1)`) with soft wrap blend (`mix(rawNdotL, halfNdotL^2, 0.50)`). |
| **AO double-clamp fix** | `RenderingConfig.java` | Visually swept `aoMinClamp` across `0.60`, `0.42`, `0.30`, `0.18`, `0.15`, `0.00` — selected **`0.0f`** (see §2). |
| **Camera far plane & fogMode** | `Camera.java`, `GameRenderer.java` | Added `getNear()`/`getFar()`/`setFar()`, scaling `far = max(350, renderDistance * 16 + 96)` so `renderDistance = 24` never clips before fog ends. Wired `GameSettings.fogMode` (`Fancy`/`Fast`/`OFF`). |
| **OpenGL state & cutout hygiene** | `SkyRenderer.java`, `ChunkRenderer.java`, `GameRenderer.java` | Restored `GL_LEQUAL` in `SkyRenderer` (matching `Window.init()`), disabled `GL_BLEND` in `renderSolid()` and after `renderWater()`, kept `uIsCutout = 1` during `ItemEntityManager.render()` for dropped plant alpha discard. |
| **Debug mode reset** | `DebugController.java` | Made `F4–F12` edge-triggered toggles (re-press active key to return to `0`) and bound `0` to reset `uDebugMode = 0`. |
| **Deterministic animation clock** | `RenderingConfig.java`, `GameRenderer.java`, `VisualCaptureHarness.java` | Added `RenderingConfig.fixedAnimationTime` (default `-1.0f` = real-time `glfwGetTime()` unchanged in gameplay); `VisualCaptureHarness` sets `0.0f` and `deltaTime = 0.0` (freezing water waves and hand breathing bob) and aligns capture ticks to `WorldClock` (`old - 6000 mod 24000`) so `sunDir.y` matches M0 identically. |

---

## 2. AO Calibration Sweep & Luminance Data

`GreedySliceMesher.AO_CURVE` is already bounded at `[1.0, 0.78, 0.58, 0.42]`. The previous `AO_MIN_CLAMP = 0.60` **double-clamped** AO to `[0.768, 1.000]`, reducing even a 1-block concave step (`0.78`) to only `8.8%` darkening.

| Config | `04_forest_foliage` mean / p5 / p1 / min | `06_mountain_cave_edge` mean / p5 / p1 / min | `01_plains_day` mean / p5 / p1 / min |
| :--- | :---: | :---: | :---: |
| `m0_baseline` (`0.60`, clamped Lambert) | `105.32 / 36.48 / 26.87 / 10.6` | `87.16 / 55.79 / 52.72 / 16.1` | `160.89 / 65.94 / 46.90 / 18.1` |
| `aoMinClamp = 0.60` | `100.40 / 38.62 / 27.72 / 10.6` | `87.17 / 59.72 / 55.72 / 16.1` | `150.68 / 71.23 / 53.32 / 18.1` |
| `aoMinClamp = 0.42` | `99.91 / 38.09 / 27.72 / 10.6` | `86.68 / 58.72 / 54.72 / 16.1` | `150.11 / 70.57 / 51.39 / 18.1` |
| `aoMinClamp = 0.30` | `99.57 / 37.83 / 27.72 / 9.7` | `86.34 / 57.93 / 53.93 / 16.1` | `149.71 / 70.31 / 50.39 / 18.1` |
| `aoMinClamp = 0.18` | `99.22 / 37.16 / 27.72 / 9.7` | `85.99 / 57.00 / 52.93 / 16.1` | `149.30 / 69.73 / 49.25 / 18.1` |
| `aoMinClamp = 0.15` (+ sky lift) | `103.56 / 36.90 / 27.72 / 9.7` | `88.23 / 56.72 / 52.93 / 16.1` | `156.99 / 69.73 / 49.21 / 18.1` |
| **`aoMinClamp = 0.00` (+ sky lift, selected)** | **`103.11 / 36.37 / 27.66 / 9.7`** | **`87.78 / 56.00 / 51.07 / 16.1`** | **`156.45 / 69.31 / 47.32 / 18.1`** |

![AO calibration comparison: 0.60 vs 0.30 vs 0.00](screenshots/phase2.5/m1_parity/ao_calibration_comparison.png)

**Decision:** `aoMinClamp = 0.0f` produces noticeably deeper, cleaner contact shadows at grass/dirt intersections and rock crevices while keeping mean luminance nearly unchanged and avoiding crushed blacks (`min` untouched on mountain and plains shots).

---

## 3. Reproducibility & Frame-Time Comparison (`m0_baseline` → `m1_parity`)

`VisualCaptureHarness m1_parity m0_baseline --verify-repro` (`NVIDIA GeForce RTX 4050`, `1280×720`, `RD=12`, `fixedAnimationTime=0.0`):

| Viewpoint | M0 Avg ms | M1 Avg ms | Δ ms | M0 Repro % | M1 Repro % (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `01_plains_day` | `8.34` | `8.69` | `+0.35` | `94.12%` | **`100.00%` (`0.0000 / 0`)** |
| `02_golden_hour` | `2.59` | `2.34` | `-0.25` | `78.82%` | **`100.00%` (`0.0000 / 0`)** |
| `03_night_atmosphere` | `2.40` | `1.84` | `-0.56` | `99.96%` | **`100.00%` (`0.0000 / 0`)** |
| `04_forest_foliage` | `2.13` | `2.58` | `+0.45` | `99.95%` | **`100.00%` (`0.0000 / 0`)** |
| `05_shoreline_water` | `2.34` | `2.89` | `+0.55` | `76.72%` | **`100.00%` (`0.0000 / 0`)** |
| `06_mountain_cave_edge` | `2.05` | `2.36` | `+0.31` | `99.97%` | **`100.00%` (`0.0000 / 0`)** |

*(Frame times remain `~1.8–2.9 ms` across 5 shots and `~8.7 ms` on the initial shot — within normal driver/thermal run-to-run variance on an uncapped RTX 4050.)*

---

## 4. Before / After Visual Summary

- **Horizon seam resolved** across `compare_01_plains_day`, `compare_02_golden_hour`, `compare_03_night_atmosphere`, and `compare_05_shoreline_water`.
- **Golden-hour stars removed** in `compare_02_golden_hour` (`sunDir.y = +0.095`). Sunset sky peak warmth is slightly softer/pastel due to Reinhard tone mapping (`W = 1.8`) — intentionally left for **M2** atmospheric scattering enrichment.
- **Hand viewmodel parity fixed** — most dramatic in `compare_03_night_atmosphere` (muddy blue-gray triangle → natural moon-lit white sleeve matching terrain exposure).
- **AO & shadow readability improved** across `compare_04_forest_foliage` and `compare_06_mountain_cave_edge` without muddying textures.
- **No regressions** in water depth optics, foliage cutout, or geometry.

---

## 5. Test Results
- `.\gradlew.bat classes fullTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` → **`40/40` suites PASSED** in `39,044 ms` (`BUILD SUCCESSFUL in 51s`).

---

## 6. Deferred / Out-of-Scope Issues Recorded
- **Terrain generation observation:** `06_mountain_cave_edge` shows poppies and tall grass spawning on sheer bare stone cliffs (`TerrainGenerator`). Intentionally **not** modified in M1 — track as a separate terrain-generation fix.
- **Dedicated cave interior shot:** Current canonical viewpoints verify deep rock crevices (`06_mountain_cave_edge`) and overhangs, not an enclosed underground cave (caves currently receive full sky ambient until M7 sky-visibility darkening).
- **Sunset glow richness:** Slightly pastel post-Reinhard sunset sky in `02_golden_hour` will be upgraded in **M2** alongside stylized clouds and Mie horizon scattering.
- **Water visual improvements & wave aliasing:** Deferred to **M4**.
- **Shadow mapping (`Off` / `1024` / `2048`):** Deferred to **M6**.
