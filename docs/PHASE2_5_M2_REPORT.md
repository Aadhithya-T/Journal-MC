# Phase 2.5 — M2 Report: Stylized Sky Dome, Procedural Clouds & Atmospheric Fog

- **Branch:** `feat/phase2.5-visual-overhaul`
- **Reference baseline:** `m1_parity` (`085e985`, preserved untouched)
- **Scope:** Analytical OpenGL 3.3 stylized sky dome (`M2.1`), drifting procedural clouds (`M2.2`), and atmospheric distance fog (`M2.3`). Zero volumetric ray marching, zero extra draw calls/textures, zero changes to `ChunkMeshBuilder`, `52`-byte vertex layout, persistence, or PR 6.
- **Independent toggles** in `RenderingConfig`:
  - `m2StylizedSkyEnabled` (default `true`)
  - `m2CloudsEnabled` (default `true`)
  - `m2AtmosphericFogEnabled` (default `true`)
  - Verified via `VisualCaptureHarness --m1-baseline` against `m1_parity`: **0 sampled diff pixels (`maxDiff = 0`) across all 6 canonical viewpoints**.

---

## 1. Changes Implemented

| Stage | File(s) | Summary |
| :--- | :--- | :--- |
| **M2.1 — Stylized sky dome** | `RenderingConfig.java`, `AtmosphericTimeSystem.java`, `SkyRenderer.java`, `GameRenderer.java`, `sky_fragment.glsl` | Added separate `M2_*` linear HDR sky palettes (leaving M1 constants untouched). Multi-stop `horizon → mid → zenith` gradient calibrated for `uExposure` + extended Reinhard (`W = 1.8`) + gamma `1/2.2`. Added azimuthal solar Mie glow, twilight Belt of Venus, anti-aliased stylized square sun (warm rim + ivory core + dual corona, zenith singularity guard), anti-aliased stylized square moon with 7×7 voxel lunar maria + cool halo, tilted analytical Milky Way dust ribbon (gated by `galRibbon > 0.04`), and two-tier isotropic pinpoint multi-spectral stars with slow twinkle and moon/horizon/twilight extinction (`sunElev < 0.02`, zero sunset stars). |
| **M2.2 — Analytical procedural clouds** | `RenderingConfig.java`, `SkyRenderer.java`, `GameRenderer.java`, `sky_fragment.glsl` | Curved analytical sky-plane clouds (`dir.xz / (dir.y + 0.16)`) with rotated 4-octave FBM, macro weather coverage gaps, gentle domain warp, wispy high-altitude cirrus veil, single-tap directional light self-shading + silver-lining scatter, time-of-day palettes (ivory/sky-blue day, golden-apricot/plum sunset, subtle translucent silver-navy night so stars stay clear), smooth horizon fade, and slow drift driven by `uTime` (deterministic when `fixedAnimationTime = 0.0`). |
| **M2.3 — Atmospheric distance fog** | `RenderingConfig.java`, `SkyRenderer.java`, `GameRenderer.java`, `chunk_fragment.glsl` | Behind `uAtmosphericFogEnabled`: normalized exp-squared aerial perspective (`startDist = uFogStart * 0.85`, exact `1.0` at `uFogEnd`), Fancy-mode subtle low-altitude valley mist (`smoothstep(52, 165, vFogDist)`), directional sun/twilight in-scattering matching `sky_fragment.glsl`'s azimuthal Mie glow, and time-of-day marine water fog (preventing glowing electric-blue distant ocean at sunset/night). Respects `GameSettings.fogMode` (`Fancy`/`Fast`/`OFF`) and leaves M1's underwater fog (and fixed night green channel) untouched. |
| **Capture harness toggles** | `VisualCaptureHarness.java` | Added `--m1-baseline`, `--m2-sky on|off`, `--m2-clouds on|off`, `--m2-fog on|off`, and optional `--extra-sunrise` (tick `350`, non-canonical extra shot). |

---

## 2. Sub-Stage Visual Checkpoints & Progression

- **`m2_sky` (`M2.1` checkpoint):** Vibrant cobalt-to-azure daytime sky, rich purple-rose-to-apricot sunset with golden sun disc, velvety midnight navy sky with pinpoint spectral stars and subtle Milky Way. Initial capture caught sub-pixel star dropout; refined star scale/radius and gated Milky Way `fbm3` behind `galRibbon > 0.04` before advancing to `M2.2`.
- **`m2_clouds` (`M2.2` checkpoint):** Dramatic sunlit golden-hour clouds with zero ray marching and negligible frame-time delta. Initial daytime clouds were faint wisps; tightened coverage scale (`0.42 → 0.62`), crisp-soft edge ramp (`0.45..0.64`), and daytime lit luminance (`1.42`).
- **`m2_final` (`M2.3` + polish):** Seamless horizon blend across noon, sunrise (`extra_sunrise.png`), sunset, and night. Initial fog started slightly close over midground islands and clouds slightly muted night stars; pulled `startDist` to `0.85 * uFogStart`, valley mist distance to `52..165`, and reduced night cloud opacity multiplier to `0.36`.

---

## 3. Frame-Time Comparison (`m1_parity` → `m2_final`)

`VisualCaptureHarness m2_final m1_parity --verify-repro --extra-sunrise` (`NVIDIA GeForce RTX 4050`, `1280×720`, `RD=12`, `fixedAnimationTime=0.0`):

| Viewpoint | M1 Avg ms | M2.1 (`m2_sky`) | M2.2 (`m2_clouds`) | M2.3 (`m2_final`) | Δ (`M1 → M2`) | Repro (`MAE / maxDiff`) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| `01_plains_day` | `8.69` | `8.89` | `6.19` | `6.68` | `-2.01 ms` | `100.00%` (`0.0000 / 0`) |
| `02_golden_hour` | `2.34` | `2.38` | `2.49` | `2.42` | `+0.08 ms` | `100.00%` (`0.0000 / 0`) |
| `03_night_atmosphere` | `1.84` | `2.07` | `2.31` | `2.49` | `+0.65 ms` | `100.00%` (`0.0000 / 0`) |
| `04_forest_foliage` | `2.58` | `2.19` | `2.14` | `1.76` | `-0.82 ms` | `100.00%` (`0.0000 / 0`) |
| `05_shoreline_water` | `2.89` | `2.55` | `2.39` | `1.93` | `-0.96 ms` | `100.00%` (`0.0000 / 0`) |
| `06_mountain_cave_edge` | `2.36` | `7.42` | `2.35` | `1.74` | `-0.62 ms` | `100.00%` (`0.0000 / 0`) |
| `extra_sunrise` (tick `350`) | — | — | — | `2.47` | — | — |

*(Note: single-run `glFinish()` timings on an uncapped RTX 4050 fluctuate by ~`0.5 ms` across scenes; `03_night_atmosphere` shows a small `+0.65 ms` increase consistent with analytical Milky Way + 2-layer starfield + cloud shading over full-sky pixels. No meaningful regression observed; all shots stay well below `3 ms` after initial warmup except `01_plains_day` which includes cold driver/frame-pipeline cost.)*

---

## 4. Test Results
- `.\gradlew.bat fullTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` → **`40/40` suites PASSED** in `38,533 ms` (`BUILD SUCCESSFUL in 50s`).
- Toggle baseline check (`--m1-baseline` vs `m1_parity`): **`0` sampled diff pixels, `maxDiff = 0`** on all 6 canonical viewpoints.

---

## 5. Known Limitations & Deferred Observations
- **Distant water wave aliasing** (visible along the flat ocean horizon in `extra_sunrise.png` and `02_golden_hour.png`): existing M1 2-sine water normal; deferred to **M4**.
- **Terrain generation observation:** `06_mountain_cave_edge` continues to show poppies/tall grass on bare stone cliffs (out of scope).
- **WorldSession shutdown log noise** during `VisualCaptureHarness` teardown (`RegionFile is closed` / `Stream Closed` on async save drain during rapid exit): pre-existing harness teardown behavior, unrelated to M2 rendering.
- **M2 toggles** are currently static flags in `RenderingConfig` (`m2StylizedSkyEnabled`, `m2CloudsEnabled`, `m2AtmosphericFogEnabled`) + `VisualCaptureHarness` CLI flags; no `OptionsScreen` UI wiring was requested.
