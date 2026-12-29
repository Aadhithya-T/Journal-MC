# Journal-MC — E5.3b-4 Visual Validation & Performance Sign-Off Report

- **Date:** 2026-12-29
- **Branch / Base Commit:** `main` at `cbf7a3f` (no commit or push performed)
- **Hardware & Runtime:**
  - GPU: `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`OpenGL 3.3.0 NVIDIA 621.24`, `GLSL 3.30 NVIDIA via Cg compiler`)
  - Capture config: `Seed=20261223`, `1280×720`, `RD=10`, `FOV=70.0°`, `fixedAnimationTime=1.25f`, HUD & first-person hand enabled.
  - Captures & raw metrics: `docs/screenshots/phase2.5/e53b4_scenarios/` (`metrics.txt` + 13 PNGs).

---

## 1. Visual Validation Inventory (12 Planned Scenarios + Clear Reference)

All 13 screenshots were rendered through the live `GameRenderer` + `WorldSession` pipeline and inspected directly:

| # | Screenshot | Biome | Eval / Vis | R / S / N | Draws | Visual Verdict & Observations |
| :---: | :--- | :--- | ---: | :--- | ---: | :--- |
| 0 | `00_open_plains_clear_ref.png` | plains | `0 / 0` | `0/0/0` | 0 | **PASS** — Clear blue sky, warm daylight, crisp shadows, clean HUD/hand parity. |
| 1 | `01_open_plains_rain.png` | plains | `1248 / 977` | `977/0/0` | 1 | **PASS** — Slanted wind-aligned rain streaks, overcast sky/fog match, crisp hand/HUD. |
| 2 | `02_sheltered_porch.png` | plains | `1248 / 898` | `898/0/0` | 1 | **PASS** — Dry interior under solid cobblestone roof; rain streaks cleanly visible outside doorway and pillars. |
| 3 | `03_cave.png` | mountains | `1600 / 14` | `14/0/0` | 1 | **PASS** — Deep cave stays dark under active lightning (`0.85`); zero visible rain inside. (14 `vis` particles are distant exterior columns within radius 24.) |
| 4 | `04_underwater.png` | ocean | `0 / 0` | `0/0/0` | 0 | **PASS** — Rich teal aquatic fog, sandy seabed, zero precipitation under storm override. |
| 5 | `05_dense_foliage_canopy.png` | forest | `1310 / 972` | `972/0/0` | 1 | **PASS** — Dry sheltered space under dense oak leaf canopy; rain clearly visible beyond canopy edge. |
| 6 | `06_alpine_snow.png` | mountains | `598 / 589` | `0/0/589` | 1 | **PASS w/ tuning note** — Pure snow phase above snowline, proper alpine fog & exposure. Flakes read slightly dim/gray against the bright overcast sky (see §4). |
| 7 | `07_sleet_snowline.png` | plains (slope) | `1310 / 839` | `602/78/159` | 1 | **PASS** — Open-air snowline slope shows coexisting rain, shorter sleet shards, and snow specks matching wind vector and fog. |
| 8 | `08_sunset.png` | plains | `1248 / 977` | `977/0/0` | 1 | **PASS** — Rain seamlessly matches warm sunset overcast clouds, horizon fog, and exposure. |
| 9 | `09_night.png` | plains | `1248 / 977` | `977/0/0` | 1 | **PASS** — Moody dark overcast night; cool rain streaks match exposure with no artificial glow. |
| 10 | `10_lightning.png` | plains | `1600 / 1283` | `1283/0/0` | 1 | **PASS** — Storm rain denser and slanted; single lightning flash (`0.85`) brightens sky and rain consistently. |
| 11 | `11_desert_override.png` | desert (sandy) | `0 / 0` | `0/0/0` | 0 | **PASS (by E5.1 design)** — Pure sandy desert interior stays dry because `EnvironmentSampler` applies desert `precipAffinity = 0.0` (earlier grassy-border desert capture `(1538, 962)` rained at `1,129` streaks via 5-tap bilinear blend, confirming `PrecipitationSystem` itself has zero hardcoded biome exclusion). |
| 12 | `12_rain_over_water.png` | ocean | `1310 / 1214` | `1214/0/0` | 1 | **PASS** — Overcast water reflection intact; rain streaks cleanly visible above surface with no submerged streaks. |

---

## 2. Performance Matrix (`1280×720`, Open Plains Storm, Async `GL_TIME_ELAPSED` Ring-8, No `glFinish()`)

Measured over `240` timed frames after `60` warmup frames using an isolated steady-state `perfPs` and `glfwSwapInterval(0)`. All GPU timings use ring-buffered asynchronous `GL_TIME_ELAPSED` queries over the actual 1280×720 terrain depth+color buffers (zero `glFinish()` calls).

| Target Cap | Packed | CPU Sim (med/p95/p99 ms) | CPU Pack (med/p95/p99 ms) | CPU Upload Sub (med/p95/p99 ms) | CPU Draw Sub (med/p95/p99 ms) | GPU Exec (med/p95/p99 ms) | Full Frame CPU (med/p95/p99 ms) |
| ---: | ---: | :--- | :--- | :--- | :--- | :--- | :--- |
| `0` | `0` | `0.003 / 0.005 / 0.041` | `0.000 / 0.000 / 0.000` | `0.000 / 0.000 / 0.000` | `0.000 / 0.000 / 0.000` | `0.001 / 0.002 / 0.002` | `16.564 / 17.561 / 17.955` |
| `400` | `338` | `0.073 / 0.354 / 0.377` | `0.009 / 0.045 / 0.085` | `0.002 / 0.007 / 0.042` | `0.007 / 0.023 / 0.114` | **`0.004 / 0.005 / 0.005`** | `16.498 / 17.252 / 18.352` |
| `800` | `665` | `0.063 / 0.088 / 0.121` | `0.011 / 0.015 / 0.020` | `0.003 / 0.006 / 0.009` | `0.004 / 0.011 / 0.013` | **`0.008 / 0.009 / 0.013`** | `16.566 / 17.164 / 17.687` |
| `1200` | `993` | `0.080 / 0.106 / 0.150` | `0.016 / 0.018 / 0.025` | `0.003 / 0.007 / 0.008` | `0.004 / 0.009 / 0.012` | **`0.011 / 0.013 / 0.023`** | `16.537 / 17.088 / 17.484` |
| `1600` | `1316` | `0.096 / 0.112 / 0.190` | `0.021 / 0.027 / 0.039` | `0.004 / 0.008 / 0.011` | `0.004 / 0.010 / 0.030` | **`0.015 / 0.016 / 0.017`** | `16.546 / 17.184 / 17.450` |
| `2400` | `1956` | `0.132 / 0.177 / 0.237` | `0.031 / 0.036 / 0.051` | `0.006 / 0.012 / 0.019` | `0.005 / 0.011 / 0.013` | **`0.023 / 0.025 / 0.040`** | `16.546 / 17.261 / 19.581` |

### Isolated CPU-Only Baseline (`PrecipitationSystem.update`, 2000 warmup / 200 timed)

| Cap | Visible | Median (ms) | p95 (ms) | p99 (ms) |
| ---: | ---: | ---: | ---: | ---: |
| `400` | `322` | `0.019` | `0.029` | `0.170` |
| `800` | `656` | `0.036` | `0.051` | `0.248` |
| `1200` | `974` | `0.053` | `0.095` | `0.237` |
| `1600` | `1299` | **`0.070`** | **`0.107`** | `0.345` |
| `2400` | `1931` | **`0.104`** | **`0.141`** | `0.266` |

- **Key takeaways:**
  - GPU cost scales linearly from **`0.004 ms` (4 µs)** at `400` to **`0.023 ms` (23 µs)** at `2,400` (**~0.14%** of a `16.6 ms` frame budget).
  - CPU total overhead (sim + pack + upload + draw) at default `1,600` cap is **`~0.125 ms` median** in-frame (`0.070 ms` isolated CPU sim, matching E5.3a's `0.060–0.063 ms` standalone baseline tightly).
  - Full-frame CPU time is completely flat across `0`–`2,400` particles (`16.498–16.566 ms` median, `17.088–17.561 ms` p95); zero disproportionate overhead at `0` or `400`.
  - All `1,600`- and `2,400`-particle tiers remain well within headroom without any shader or architecture changes.

---

## 3. Targeted Fixes & Automated Verification

1. **`PrecipitationSystem.reset()` lifecycle audit & isolated fix:**
   - Verified `reset()` previously retained `lastChunkManager`, holding a strong reference to an unloaded `ChunkManager` graph (maps, generator, noise samplers) across Title/Menu states and after `GameRenderer.cleanup()` until the next `update(..., cm, ...)`.
   - Added isolated one-line `lastChunkManager = null;` inside `PrecipitationSystem.reset()`.
   - Added regression assertion `[E5-3A-03]` step 9 in `E5PrecipitationTest.java` confirming `reset()` releases `lastChunkManager` to `null`.
2. **Stale shader comment fix:**
   - Corrected `precipitation_vertex.glsl:7` from `10 floats = 40 bytes/instance` to `11 floats = 44 bytes/instance`.
3. **Test results (post-fix):**
   - `.\gradlew.bat classes installDist --no-daemon --offline` — **`BUILD SUCCESSFUL in 15s`**
   - `E5PrecipitationGlIntegrationTest` (live OpenGL 3.3 Core) — **`6/6 PASSED` (exit 0)**, `handParity = 1.0000` over `1,828 / 1,828` px.
   - `MasterTestSuite --headless` — **`51/51 SUITES PASSED (Total Time: 76,870 ms)`, exit 0** (`E5.1: 678 ms`, `E5.2a: 2,301 ms`, `E5.3a: 338 ms`, `[E5-3A-07] med=0.060 ms, p95=0.106 ms, p99=0.241 ms`).

---

## 4. Visual Observations & Known Limitations (Deferred / Unchanged)

1. **Snow brightness vs overcast sky (`06_alpine_snow.png`, `07_sleet_snowline.png`):** Under heavy overcast, `baseAlbedo * envLight` is slightly dimmer than the sky dome behind it, making distant snowflakes read as subtle dark/gray specks rather than crisp pale flakes. No shader tuning was performed during E5.3b-4; recommended as a small optional visual polish item if desired.
2. **Near-camera rain streaks (`01`, `08`, `09`, `10`):** Occasional streaks passing just outside `nearFade` (`0.9–2.2 m`) appear slightly long/thick in still frames; visually acceptable and left untouched.
3. **Pre-existing `GL_INVALID_VALUE (0x501)` on 2nd `GameRenderer.cleanup()`:** Confirmed to originate from non-idempotent legacy `ShaderProgram.cleanup()` calls; `PrecipitationRenderer` repeated cleanup (3×) and 1st `GameRenderer.cleanup()` emit zero GL errors. Left untouched per strict scope boundary.
4. **HUD biome text in synthetic teleports:** `E5PrecipitationVisualAndPerfHarness` teleports without running `WorldSession.tick()`, so the HUD text continues to display the spawn biome label (`Plains`), while telemetry reports the true `BiomeSampler` biome at the camera coordinates.

---

## 5. Changed Files & Scope Verification

- **Modified (E5.3b-4):**
  - `engine/src/com/mcjournal/client/PrecipitationSystem.java` (`+1` line: `lastChunkManager = null;` in `reset()`)
  - `engine/resources/shaders/precipitation_vertex.glsl` (`+1/-1` comment fix: `11 floats = 44 bytes/instance`)
  - `engine/src/com/mcjournal/test/E5PrecipitationTest.java` (added `reset()` `lastChunkManager` release regression check)
- **Added (E5.3b-4):**
  - `engine/src/com/mcjournal/test/E5PrecipitationVisualAndPerfHarness.java`
  - `docs/screenshots/phase2.5/e53b4_scenarios/` (13 PNGs + `metrics.txt`)
  - `docs/screenshots/phase2.5/E5_3B4_SIGNOFF_REPORT.md`
- **Untouched:** `PrecipitationRenderer.java`, `precipitation_fragment.glsl`, `GameRenderer.java` (unchanged since E5.3b-3), `ParticleManager.java`, M8 ambient shaders, `ShaderProgram.java`, terrain/biome generation, and unrelated rendering systems. No commit or push performed.
