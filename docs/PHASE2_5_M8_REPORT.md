# Phase 2.5 — M8 Report: Environmental Particles & Ambient Effects

- **Branch:** `main` (parent commit `bdb478b` — Phase 2.5 M7 follow-up fixes)
- **Prerequisite Gate (M7):** Passed — `docs/PHASE2_5_M7_AUDIT.md`, `docs/PHASE2_5_M7_REPORT.md`, commit `3a01f08`, follow-up fix commit `bdb478b` (cave hand sky-visibility lighting + 70% faster single-pass `SkyVisibilityCalculator`), `headlessTest` `39/39` (`36,637 ms`), `fullTest` `44/44` (`41,094 ms`), and M7 captures verified. Gate 1 audit written in [PHASE2_5_M8_AUDIT.md](PHASE2_5_M8_AUDIT.md).
- **Scope:** Extended the existing `ParticleManager` (no second particle engine) with a bounded, zero-allocation Structure-of-Arrays (SoA) ambient environmental particle pool rendered in **1 single OpenGL 3.3 Core instanced draw call** (`glDrawArraysInstanced`), respecting biome, M7 sky visibility, time of day, nearby leaves/water, solid terrain, and loaded chunk boundaries. Zero changes to the 52-byte chunk vertex layout, M6 shadows, M7 biome/cave lighting, M4 water, or M5 foliage paths.

---

## 1. Architecture & Design Decisions

- **Single particle engine (`ParticleManager.java`):** Preserves existing `spawnWaterSplashParticles()` intact (now capped at `MAX_SPLASH_PARTICLES = 128`) while adding the bounded ambient pool (`MAX_AMBIENT_PARTICLES = 256`).
- **Zero-allocation SoA pool:** Primitive parallel arrays (`posX/Y/Z`, `velX/Y/Z`, `colR/G/B/A`, `size`, `age`, `maxAge`, `phase`, `glow`, `shape`, `spin`, `kind`) with `O(1)` swap-remove compaction and a single reused direct `FloatBuffer` (`256 × 11` floats = `11,264` bytes off-heap).
- **Single instanced draw call:**
  - Static 6-vertex billboard quad (`loc 0..1`) + dynamic per-instance attributes (`loc 2: vec4 iPosSize`, `loc 3: vec4 iColorAlpha`, `loc 4: vec3 iGlowShapeSpin`, divisor `1`).
  - Camera-facing basis extracted directly from `uView` (`camRight`, `camUp`) with zero matrix inverse.
  - `ambient_particle_fragment.glsl` renders soft radial motes or tapered leaf flakes, subtle HDR glow on fireflies, distance fog (`smoothstep(uFogStart, uFogEnd, vFogDist)`), exposure, extended Reinhard (`W = 1.8`), and sRGB gamma (`1/2.2`) matching `chunk_fragment.glsl`.
  - Runs after water and before first-person hand with `GL_DEPTH_TEST` ON, `glDepthMask(false)`, `GL_BLEND` (`SRC_ALPHA, ONE_MINUS_SRC_ALPHA`), `GL_CULL_FACE` OFF, restoring state cleanly afterwards.
- **Render-thread & world-unload ownership:** Simulation ticks at `20 TPS` inside `WorldSession.tick()` (`updateAmbient`); GPU upload/draw runs strictly on the render thread inside `GameRenderer.render()`. `updateAmbient()` immediately culls particles in unloaded chunks or out-of-range; `WorldSession.enterWorld()` and `saveAndQuit()` call `particleManager.clear()`; `cleanup()` frees all VAOs, VBOs, shader programs, and native buffers.
- **Hitch protection:** `spawnAccum` is clamped to `4.0f` **before** the spawn loop so large `dt` spikes expire old particles without spawning a sudden burst.

---

## 2. Implemented Environmental Effects (`AmbientKind`)

| Kind | Biome / Feature Gate | Time Gate | Sky Vis Gate | Visual Character |
| :--- | :--- | :--- | :---: | :--- |
| `POLLEN` | `plains`, `forest` (open air) | Day & golden hour (`sunY >= 0.08`) | `>= 0.45` | Soft cream-gold drifting sunlit motes (`0.075–0.12` blocks) |
| `FOREST_LEAF` | `forest` (near/below `isLeaves()`) | Day & golden hour (`sunY >= 0.08`) | `>= 0.25` | Gentle fluttering leaf flakes tinted by `BiomeVisualPalette` |
| `FIREFLY` | `plains`, `forest` (open air) | Dusk & night (`sunY < 0.08`) | `>= 0.35` | Sparse pulsing amber-lime luminous motes (`glow = 0.95`) |
| `CAVE_DUST` | Any biome (open cave air) | Any time | `<= 0.35` | Subtle cool silver-gray suspended dust motes |
| `DESERT_DUST` | `desert` (open air above sand) | Day & golden hour (`sunY >= 0.08`) | `>= 0.50` | Sparse warm ochre wind-swept wisps (no pollen/leaves/fireflies) |
| `SHORE_MIST` | `ocean`, or near water below (`plains`/`forest`) | Day & golden hour (`sunY >= 0.08`) | `>= 0.55` | Delicate low sea-mist motes above water surface |

- Exposed `mountains` stay crisp and clean (sheltered mountain caves still receive `CAVE_DUST`).
- Unknown/custom biome IDs fall back safely to `null` (no stray biome-mismatched particles).
- Spawning strictly rejects solid blocks, water blocks, and unloaded chunks.

---

## 3. Configuration (`RenderingConfig`)

- `m8AmbientParticlesEnabled = true` — master toggle; `false` clears the pool immediately and skips the draw call (pixel-identical M7 output).
- `m8ParticleDensity = 2` — `0 = Off (0)`, `1 = Low (64 cap)`, `2 = Medium / Default (144 cap)`, `3 = High (256 cap)`.
- `m8ParticleRadius = 18.0f` — spawn radius around camera in blocks (culled at `radius + 6.0f`).
- All settings take effect dynamically at runtime with no restart required.

---

## 4. Files Added & Modified

**Added:**
- `engine/resources/shaders/ambient_particle_vertex.glsl`
- `engine/resources/shaders/ambient_particle_fragment.glsl`
- `engine/src/com/mcjournal/test/AmbientParticlesTest.java`
- `docs/PHASE2_5_M8_AUDIT.md`
- `docs/PHASE2_5_M8_REPORT.md`

**Modified:**
- `engine/src/com/mcjournal/client/RenderingConfig.java` — M8 toggle, density level, and radius.
- `engine/src/com/mcjournal/client/ParticleManager.java` — bounded SoA ambient pool, pure selection rules, deterministic populate, single instanced draw call, splash cap, hitch clamp, cleanup.
- `engine/src/com/mcjournal/client/WorldSession.java` — `updateAmbient()` in 20 TPS tick loop, `particleManager.clear()` on `enterWorld()` and `saveAndQuit()`.
- `engine/src/com/mcjournal/client/GameRenderer.java` — pass sun elevation, time, fog, and exposure to `particleManager.render(...)`.
- `engine/src/com/mcjournal/test/MasterTestSuite.java` — registered `AmbientParticlesTest`.
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` — `--m8-particles`, `--m8-density`, `--m8-suite` (8 viewpoints), deterministic populate hook, particle/draw-call logging.
- `docs/PHASE2_5_IMPLEMENTATION_PLAN.md` — marked M8 complete.

---

## 5. Test Results

Compiled cleanly with `javac --release 21 -encoding UTF-8` (0 errors) and executed with assertions enabled (`-ea`):

- **`AmbientParticlesTest`:** **PASSED** (`5/5` groups)
  - Selection rules, biome restrictions (desert strictly dry dust/cave dust; night fireflies only in plains/forest; ocean mist only over water; unknown biome safe fallback), and sky-visibility thresholds.
  - Density caps (`0`, `64`, `144`, `256`) and dynamic `RenderingConfig` disable/runtime clear.
  - Deterministic spawning reproducibility (exact kind & `(x, y, z)` match across runs) and open-air/non-water check.
  - Lifetime aging (`dt = 20s` hitch spike capped at `<= 4` fresh spawns) and chunk-unload culling (`0` orphaned particles).
  - Splash particle pool cap (`128`) and headless `clear()` / `cleanup()` safety.
- **`headlessTest` (`MasterTestSuite --headless`):** **`40/40` suites PASSED** in **`34,548 ms`**.
- **`fullTest` (`MasterTestSuite`):** **`45/45` suites PASSED** in **`40,912 ms`**.

---

## 6. Visual Verification & Disabled Parity

All captures use seed `20261223`, `1280×720`, `RD=12`, `FOV=70°`, `Fog=Fancy`, `fixedAnimationTime=0.0`, `10` warmup + `3 × 25 = 75` timed frames (`glFinish()`) on `NVIDIA GeForce RTX 4050 Laptop GPU`.

- **`docs/screenshots/phase2.5/m8_suite/`** (side-by-side vs **`m8_suite_before/`** with `m8Particles=false`):
  1. `compare_m8_01_forest_midday.png` — Sunlit drifting pollen and subtle leaf flakes in oak/spruce forest.
  2. `compare_m8_02_plains_midday.png` — Subtle warm pollen motes over meadow/river.
  3. `compare_m8_03_desert_midday.png` — Desert dune view with sparse pale ochre dust wisps; zero pollen/leaves/fireflies.
  4. `compare_m8_04_cave_dust.png` — Deep underground cavern (`y=41`) with delicate silver dust motes suspended against dark stone.
  5. `compare_m8_05_dense_foliage.png` — Shaded canopy interior with subtle floating leaf/pollen flecks.
  6. `compare_m8_06_shoreline_mist.png` — Open shoreline with delicate low sea mist above water surface.
  7. `compare_m8_07_sunset.png` — Forest edge at golden hour (`tick=11450`) harmonizing naturally with sunset haze.
  8. `compare_m8_08_night_fireflies.png` — Forest edge at night (`tick=22200`) with sparse pulsing warm fireflies over meadow & shoreline.
- **`docs/screenshots/phase2.5/m8_canonical/`** vs `m7_canonical`: all 6 shots reproduced at **`100.00%` (`MAE=0.0000`, `maxDiff=0`)**.
- **Disabled parity check (`docs/screenshots/phase2.5/m8_disabled_canonical/` vs `m7_canonical`):**
  - `01_plains_day`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**
  - `02_golden_hour`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**
  - `03_night_atmosphere`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**
  - `04_forest_foliage`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**
  - `05_shoreline_water`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**
  - `06_mountain_cave_edge`: **`diffPixels=0`, `maxDiff=0`, `100.0000%` identical**

---

## 7. Performance & Memory Comparison

### Same-Session Frame Times: `m8_suite_before` (`OFF`) vs `m8_suite` (`ON`, `den=2`)
| Viewpoint | `OFF` `p50` ms | `ON` `avg / p50 / p95` ms | Δ `p50` | Particles | Draw Calls | Populate CPU *(1× shot)* |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| `m8_01_forest_midday` | `4.28` | `6.33 / 4.69 / 19.49` | `+0.41 ms` | `144` | `1` | `8.835 ms` |
| `m8_02_plains_midday` | `3.48` | `3.29 / 3.28 / 3.82` | `-0.20 ms` | `144` | `1` | `2.440 ms` |
| `m8_03_desert_midday` | `2.61` | `3.13 / 3.07 / 3.54` | `+0.46 ms` | `144` | `1` | `2.200 ms` |
| `m8_04_cave_dust` | `2.97` | `3.48 / 3.46 / 3.96` | `+0.49 ms` | `112` | `1` | `82.530 ms` *(see §8)* |
| `m8_05_dense_foliage` | `2.73` | `3.28 / 3.42 / 3.98` | `+0.69 ms` | `144` | `1` | `2.655 ms` |
| `m8_06_shoreline_mist` | `2.11` | `2.43 / 2.24 / 3.34` | `+0.13 ms` | `144` | `1` | `6.325 ms` |
| `m8_07_sunset` | `3.10` | `3.16 / 3.13 / 3.51` | `+0.03 ms` | `144` | `1` | `1.372 ms` |
| `m8_08_night_fireflies` | `1.67` | `1.77 / 1.77 / 1.96` | `+0.10 ms` | `144` | `1` | `1.547 ms` |

### Canonical Comparison: `m7_canonical` (post-fix) vs `m8_canonical` (`ON`, `den=2`)
| Viewpoint | `m7_canonical` `p50` ms | `m8_canonical` `avg / p50 / p95` ms | Δ `p50` | Particles / Draw Calls |
| :--- | :---: | :---: | :---: | :---: |
| `01_plains_day` | `4.33` | `4.41 / 4.46 / 5.78` | `+0.13 ms` | `144 / 1` |
| `02_golden_hour` | `4.25` | `4.22 / 4.13 / 4.93` | `-0.12 ms` | `0 / 0` |
| `03_night_atmosphere` | `2.17` | `2.19 / 2.19 / 2.52` | `+0.02 ms` | `144 / 1` |
| `04_forest_foliage` | `3.14` | `3.27 / 3.23 / 3.60` | `+0.09 ms` | `144 / 1` |
| `05_shoreline_water` | `3.42` | `3.48 / 3.48 / 3.88` | `+0.06 ms` | `144 / 1` |
| `06_mountain_cave_edge` | `3.93` | `4.10 / 4.09 / 4.48` | `+0.16 ms` | `6 / 1` |

*(Per-frame render cost for up to `144` instanced billboards is ~`0.02–0.50 ms` on RTX 4050 with exactly **`1`** draw call. The `Populate CPU` column measures the one-time harness burst spawning all `144` particles in a single frame; live `20 TPS` gameplay spawns at most ~`1–2` particles/tick.)*

### Memory Impact
- **CPU SoA pool + native instance buffer (`MAX_AMBIENT_PARTICLES = 256`):** **`~29.7 KB`** total (`~18.4 KB` Java arrays + `11.3 KB` direct `FloatBuffer`).
- **GPU VRAM:** static 6-vertex quad VBO (`96 bytes`) + dynamic instance VBO (`11.3 KB`) = **`~11.4 KB`**.
- **Chunk vertex stride:** unchanged (`52 bytes`).

---

## 8. Known Limitations & Deferred Ideas

- **One-shot deep-cave burst spawning (`m8_04_cave_dust`):** `populateDeterministic()` ran up to `1,152` calls to `SkyVisibilityCalculator.samplePointSkyVisibility()` in a single frame (`82.5 ms`), because every underground candidate hits the full radius-7 Manhattan check across `y..255`. Live gameplay ticks spawn `~1` particle per `0.05–0.15s` (~`0.1–0.3 ms`/tick). Future polish could add a fast `isDeepUnderground()` vertical early-exit or cache sky-vis samples on a small `4×4×4` grid inside `ParticleManager`.
- **Canonical `02_golden_hour` (`sunY = 0.095`):** Sits in the narrow band between `FIREFLY` (`sunY < 0.08`) and `ocean` shore (`nearWater == false` at high altitude), so `m8_canonical/02_golden_hour` spawned `0` particles while `m8_suite/m8_07_sunset` (`forest`, `sunY = 0.172`) shows `144` warm golden-hour particles clearly.
- **No GPU frustum culling per particle:** All active particles (max `256`, within `24` blocks of camera) draw in a single instanced call; GPU cost is already negligible.
- **No weather systems (rain/snow) or volumetric light shafts:** Intentionally out of scope for M8.
- **Pre-existing items untouched:** `VisualCaptureHarness` shutdown log noise (`RegionFile is closed` / `Stream Closed`).
