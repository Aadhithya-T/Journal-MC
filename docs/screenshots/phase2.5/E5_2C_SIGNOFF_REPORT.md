# Journal-MC — E5.2c Final Integration, Visual Validation & Performance Sign-Off

- **Date:** 2026-12-29
- **Branch / Base Commit:** `main` at `cbf7a3f` (5 unpushed commits ahead of `origin/main`; zero E5.2 commits made)
- **Execution Mode:** Verification-only (zero production, shader, renderer, or test edits in E5.2c)
- **Environment:**
  - CPU: `13th Gen Intel(R) Core(TM) i5-13420H`
  - GPU: `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`OpenGL 3.3.0 NVIDIA 621.24`)
  - JVM: `Java 26.0.1+8-34` (HotSpot 64-Bit Server VM)

---

## 1. Automated Test Verification (Headless)

- **Command:** `java -ea "-Djava.library.path=.lwjgl/3.3.3+5/x64" -cp "build/install/mc-journal/lib/*" com.mcjournal.test.MasterTestSuite --headless`
- **Log:** `docs/screenshots/phase2.5/e52c_master_test_log.txt`
- **Result:** **`50/50 SUITES PASSED` (`Total Time: 83,242 ms`, exit 0)**

Key suite results from this single run:
- `[E2-13]` Per-chunk generation performance (V3 vs V2): **PASSED** (`V2=6.72 ms/chunk`, `V3=12.05 ms/chunk`; full E2 suite `2,139 ms`)
- **E5.1** (`12/12`, `[E5-P1-01]`..`[E5-P1-12]`): **PASSED** in `700 ms`
  - `RegionalWeatherModel.sample`: `med=253 ns | p95=307 ns | p99=330 ns`
  - `EnvironmentSampler` cached (324-slot stride-4, `14,904` bytes): `med=444 ns | p95=569 ns | p99=866 ns`
  - `EnvironmentSampler` uncached: `med=7208 ns | p95=8871 ns | p99=10487 ns`
- **E5.2a** (`10/10`, `[E5-2A-01]`..`[E5-2A-09]` incl. `[E5-2A-05b]`): **PASSED** in `2,611 ms`
  - `[E5-2A-08]` Combined `EnvironmentSampler + AtmosphereState`: `med=838 ns | p95=1468 ns | p99=1545 ns`
  - `[E5-2A-09]` `WorldSession` failed-load cleanup & prior-session safety: **PASSED**

---

## 2. Full-Resolution Baseline Pixel Parity (`v5_pre_e52b` vs `e52b_parity_off_v2`)

Every pixel (`1280×720 = 921,600` pixels/image, `11,059,200` total) and all 4 RGBA channels compared via locked 32-bpp ARGB buffers (no subsampling):

| Image | Resolution | Diff Pixels | Max Ch Diff | Diff % |
| :--- | :---: | :---: | :---: | :---: |
| `v5_01_dawnfield_plains.png` | `1280×720` | `1` | `1` | `0.000109%` |
| `v5_02_bloomgrove_clearing.png` | `1280×720` | `1` | `1` | `0.000109%` |
| `v5_03_bloomgrove_interior.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_04_stormwood.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_05_lantern_valley.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_06_static_moor.png` | `1280×720` | `4` | `1` | `0.000434%` |
| `v5_07_mirror_tarn.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_08_skyreach_timberline.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_09_driftcoast.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_10_ocean.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_11_desert.png` | `1280×720` | `0` | `0` | `0.000000%` |
| `v5_12_world_edge.png` | `1280×720` | `0` | `0` | `0.000000%` |
| **Total** | **11,059,200 px** | **6** | **1** | **0.000054%** |

- **Strict bit-identity:** **No** (9/12 exact `0`-diff; 3/12 differ by `6` total sky/cloud-edge pixels, each exactly `1 LSB` on a single G/B channel: `v5_01 (841,172)`, `v5_02 (145,94)`, `v5_06 (1181,38)/(1183,119)/(367,275)/(675,321)`). Consistent with GLSL floating-point rounding after adding neutral-pass-through `mix`/`smoothstep` expressions in `sky_fragment.glsl`.

---

## 3. Final Visual Capture Inventory & Acceptance

All final captures post-date the last shader edits (`sky_fragment.glsl` `06:41:30`, `chunk_fragment.glsl` `06:30:40`):
- `e52b_scenarios/` (`06:42:47`, 14 scenarios): clear, overcast, storm clouds, lightning, clear/overcast sunset, clear/overcast night, deep cave under lightning, underwater under storm, mountain haze, valley mist, clear/overcast ocean water reflection.
- `e52b_parity_off_v2/` (`06:43:46`, 12 V5 viewpoints, `e5Weather=false`).
- `e52b_natural_v5/` (re-run in E5.2c, log: `e52c_natural_v5_log.txt`, 12 V5 viewpoints, `e5Weather=true`, `benchRuns=3`).

Visual inspection checklist (all 12 final `e52b_natural_v5` PNGs + `e52b_scenarios` PNGs):
- **Cloud holes / harsh transitions:** None observed; final overcast relief/shift produces layered slate stratus clouds (`v5_01`, `v5_02`, `v5_09`, `v5_12`, `e52b_02..04`).
- **Celestial visibility:** Stars/Milky Way visible on clear night (`e52b_07`), naturally veiled on overcast night (`e52b_08`); sunset glow retained (`e52b_05`, `e52b_06`).
- **Terrain exposure / readability:** No crushed shadows or washed-out highlights under overcast/storm (`v5_07`, `v5_08`, `v5_12`, `e52b_03`).
- **Fog discontinuities:** No chunk- or biome-boundary fog seams; sky horizon matches terrain fog across clear, overcast, and storm views.
- **Cave / underwater contamination:** Deep cave under `lightningFlash=0.85` stays dark (`e52b_09`); underwater under storm retains exact teal aquatic fog and neutral weather telemetry (`e52b_10`).
- **Sky / water cloud reflection sync:** `uCloudOffset`, `uCloudCover`, `uOvercast`, and `uLightningFlash` shared verbatim; clear vs overcast water reflections match sky state (`e52b_13`, `e52b_14`).
- **Main / shadow foliage wind equality:** Asserted programmatically on every shot (`|lastMainWind - lastShadowWind| <= 1e-6f`, `sync=OK` on 12/12 `e52b_natural_v5` and 14/14 `e52b_scenarios`). Animated shadow-sway parity relies on identical vertex displacement in unmodified `chunk_vertex.glsl` / `shadow_vertex.glsl`.

---

## 4. Performance Comparison (`v5_pre_e52b` vs Final `e52b_natural_v5`)

- **Methodology:** `Seed=20261223`, `1280×720`, `RD=12`, `FOV=70.0°`, `fixedTime=0.0`, `10` warmup + `25 × 3 = 75` timed frames/shot with `glFinish()`.

| Viewpoint | `v5_pre_e52b` p50 | Final `e52b_natural_v5` p50 | Δ p50 | `v5_pre_e52b` p95 | Final `e52b_natural_v5` p95 | Weather State |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `v5_01_dawnfield_plains` | `5.01 ms` | `5.47 ms` | `+0.46 ms (+9.2%)` | `8.23 ms` | `8.33 ms` | `cover=0.95 over=0.54` |
| `v5_02_bloomgrove_clearing` | `3.69 ms` | `3.44 ms` | `-0.25 ms (-6.8%)` | `4.40 ms` | `4.56 ms` | `cover=1.00 over=0.77` |
| `v5_03_bloomgrove_interior` | `3.85 ms` | `4.10 ms` | `+0.25 ms (+6.5%)` | `4.29 ms` | `5.15 ms` | `cover=0.73 over=0.14` |
| `v5_04_stormwood` | `3.38 ms` | `4.08 ms` | `+0.70 ms (+20.7%)` | `3.83 ms` | `5.22 ms` | `cover=0.00 over=0.00` |
| `v5_05_lantern_valley` | `2.66 ms` | `3.56 ms` | `+0.90 ms (+33.8%)` | `3.16 ms` | `4.30 ms` | `cover=0.85 over=0.31` |
| `v5_06_static_moor` | `4.18 ms` | `4.56 ms` | `+0.38 ms (+9.1%)` | `4.97 ms` | `7.80 ms` | `cover=0.00 over=0.00` |
| `v5_07_mirror_tarn` | `4.02 ms` | `4.08 ms` | `+0.06 ms (+1.5%)` | `4.56 ms` | `5.85 ms` | `cover=1.00 over=1.00 stm=0.75` |
| `v5_08_skyreach_timberline` | `5.12 ms` | `4.71 ms` | `-0.41 ms (-8.0%)` | `5.92 ms` | `5.07 ms` | `cover=1.00 over=1.00 stm=0.19` |
| `v5_09_driftcoast` | `2.17 ms` | `2.36 ms` | `+0.19 ms (+8.8%)` | `2.68 ms` | `2.93 ms` | `cover=1.00 over=0.95` |
| `v5_10_ocean` | `2.14 ms` | `2.23 ms` | `+0.09 ms (+4.2%)` | `2.60 ms` | `2.70 ms` | `cover=0.06 over=0.00` |
| `v5_11_desert` | `2.93 ms` | `3.03 ms` | `+0.10 ms (+3.4%)` | `3.58 ms` | `3.66 ms` | `cover=0.00 over=0.00` |
| `v5_12_world_edge` | `3.26 ms` | `2.94 ms` | `-0.32 ms (-9.8%)` | `5.47 ms` | `3.24 ms` | `cover=1.00 over=1.00 stm=0.59` |
| **Mean (12 shots)** | **`3.53 ms`** | **`3.71 ms`** | **`+0.18 ms (+5.1%)`** | **`4.47 ms`** | **`4.90 ms`** | `sync=OK` on 12/12 |

- **Outliers & variance:** Worst-case percentage deltas occurred on clear/light shots (`v5_04_stormwood` `+0.70 ms`, `v5_05_lantern_valley` `+0.90 ms`, `v5_06_static_moor` p95 `7.80 ms` with `amb` update spike `26.743 ms`). Prior identical-code `e52b_natural_v5` run averaged `3.29 ms` p50 / `4.04 ms` p95, and `v5_07`/`v5_08`/`v5_12` under full overcast/storm ran near or faster than baseline — pointing to laptop thermal/power frequency variance rather than shader cost.

---

## 5. Architecture, Scope & `WorldSession.enterWorld()` Audit

- **7-uniform contract intact:** `uCloudCover`, `uOvercast`, `uCloudOffset`, `uLightningFlash`, `uMistStrength`, `uMountainHaze`, `uWeatherFogScale` (4 in `sky_fragment.glsl`, all 7 in `chunk_fragment.glsl`).
- **No global mutable weather state:** Only pure static helpers in `AtmosphereState` and the existing `RenderingConfig.e5WeatherAtmosphereEnabled` validation toggle.
- **Unwrapped `uCloudOffset`:** Retained as double-precision CPU accumulation (cloud noise is non-periodic).
- **Version & frozen paths:** `CURRENT_GENERATION_VERSION = 5`, `DEFAULT_GENERATION_VERSION = 1`. Zero edits to `world/`, `E5WeatherModelTest.java`, `chunk_vertex.glsl`, `shadow_vertex.glsl`, `ChunkManager.java`, `WorldSaveManager.java`, `block/`, or `TextureAtlas.java`. No E5.3 precipitation, hydrology, fauna, audio, or gameplay added.
- **`WorldSession.enterWorld()` transactional audit (NOT full rollback):**
  - Rolled back safely on failure: `newChunkManager` (via `shutdown()`), `newWeatherModel`, `newEnvironmentSampler`, and `inWorld` (assigned only on commit).
  - **Not** rolled back if entry fails after line 237: `currentBiome`, `currentWorldName`, `currentSeed`, `worldCreatedAt`, `currentPlayer`, `storageDirectory`, `metadata`, `worldClock`, `landmarkRegistry`, `blockPlacementManager.setWorldId`, `itemEntityManager.setWorldId`, plus side effects (`chunkRenderer.cleanup()`, `atmosphericSystem.setWorldTimeTicks`, `player.*`, `camera.*`, `particleManager.clear()`). Direct world switching without calling `saveAndQuit()` first remains a documented pre-existing unsafe path.

---

## 6. Known Limitations
1. 6/11,059,200 pixels (`0.000054%`) differ by `1 LSB` in neutral parity captures (`v5_pre_e52b` vs `e52b_parity_off_v2`).
2. `uCloudOffset` grows unboundedly over extreme continuous playtimes (no periodic wrap exists in current cloud FBM/sine noise).
3. Pre-existing M8 ambient motes remain visible over overcast night skies (`e52b_08`) and in some daylight shots.
4. `WorldSession.enterWorld()` performs scoped resource rollback, not full transactional session rollback.
5. `docs/screenshots/phase2.5/e52b_parity_off/` is a superseded duplicate of `e52b_parity_off_v2/` and can be deleted before commit.

---

## 7. Changed Files & Git Status
- Tracked modified (`9 files changed, 525 insertions(+), 143 deletions(-)`):
  - `engine/resources/shaders/chunk_fragment.glsl`
  - `engine/resources/shaders/sky_fragment.glsl`
  - `engine/src/com/mcjournal/client/GameRenderer.java`
  - `engine/src/com/mcjournal/client/RenderingConfig.java`
  - `engine/src/com/mcjournal/client/ShadowMapRenderer.java`
  - `engine/src/com/mcjournal/client/SkyRenderer.java`
  - `engine/src/com/mcjournal/client/WorldSession.java`
  - `engine/src/com/mcjournal/test/MasterTestSuite.java`
  - `engine/src/com/mcjournal/test/VisualCaptureHarness.java`
- Untracked:
  - `engine/src/com/mcjournal/client/AtmosphereState.java`
  - `engine/src/com/mcjournal/test/E5AtmosphereStateTest.java`
  - `docs/screenshots/phase2.5/{v5_pre_e52b,e52b_parity_off,e52b_parity_off_v2,e52b_natural_v5,e52b_scenarios}/`
  - `docs/screenshots/phase2.5/{e52c_master_test_log.txt,e52c_natural_v5_log.txt,E5_2C_SIGNOFF_REPORT.md}`
