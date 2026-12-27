# Phase 2.5 — M8 Audit: Environmental Particles & Ambient Effects

- **Date:** 2026-12-27
- **Branch:** `main` (HEAD `bdb478b` — M7 + post-review cave hand & sky-visibility optimizations)
- **Working Tree:** Clean prior to M8
- **Prerequisite Gate (M7):**
  - `docs/PHASE2_5_M7_AUDIT.md` and `docs/PHASE2_5_M7_REPORT.md` present and committed.
  - `BiomeAndSkyVisibilityTest` PASSED (`9/9`), `ChunkMeshingTest` PASSED (`68` quads, `88.2%` reduction), `headlessTest` **`39/39` (`36,637 ms`)**, `fullTest` **`44/44` (`41,094 ms`)**.
  - M7 captures verified (`m7_suite/`, `m7_suite_before/`, `m7_canonical/`, `100.00%` reproducible).
  - User directed to fix M7 follow-up items, redo tests, update report, and proceed to M8.

---

## 1. Existing Systems Audited & Reused

- **`ParticleManager.java` (`engine/src/com/mcjournal/client/`):**
  - Already owned by `WorldSession`, initialized in `WorldSession.init()`, ticked in `WorldSession.tick()` at `20 TPS` (`0.050s`), rendered in `GameRenderer.render()` pass `4` (after water, before first-person hand), and cleaned up in `WorldSession.shutdown()`.
  - **Existing limitations found:**
    - Uses an unbounded `ArrayList<Particle>` with `new Particle()` per splash spawn and `new Vector4f(...)` per particle per frame.
    - Renders 3D cube debris using **1 draw call per particle** (`glDrawArrays(GL_TRIANGLES, 0, 36)`).
    - `particle_fragment.glsl` outputs raw `vColor` without exposure, extended Reinhard (`W = 1.8`), gamma (`1/2.2`), distance fog, or soft shaping.
    - `WorldSession.saveAndQuit()` does not clear lingering particles across world exits.
  - **Decision:** Extend `ParticleManager` directly — **do not create a second particle engine.** Preserve `spawnWaterSplashParticles()` intact (adding a cap of `128` splash particles and `clear()` on world exit).
- **Biome & Environmental Data (M7):**
  - `BiomeSampler.getBiome(wx, wz)` + `BiomeVisualPalette.getForBiome(biome)` (reused for biome gating and foliage leaf tints).
  - `SkyVisibilityCalculator.samplePointSkyVisibility(cm, wx, wy, wz)` (reused to restrict cave dust to sheltered areas and pollen/leaves/fireflies/mist to open sky).
  - `AtmosphericTimeSystem.getSunDir().y` (authoritative day/twilight/night solar elevation for firefly vs pollen/dust gating).
  - `RenderingConfig` (exposure, tone mapping constants, and new M8 toggles).
- **Chunk & World Lifecycle:**
  - `ChunkManager.isChunkLoaded(cx, cz)` and `getBlockStateAt(wx, wy, wz)` guard spawning inside loaded open air only and cull particles immediately if their owning chunk unloads.
- **Render Thread & M0–M7 Compatibility:**
  - Runs solely on the OpenGL/render thread after `chunkRenderer.renderWater(...)` and before `handRenderer.render(...)`.
  - Does **not** touch `52`-byte chunk vertex format, `GreedySliceMesher`, `ShadowMapRenderer` (M6), `BiomeTintMap` (M7), water depth/foam shaders (M4), or foliage wind/translucency (M5).

---

## 2. Proposed M8 Architecture

### Bounded Zero-Allocation Instanced Ambient Pool (inside `ParticleManager`)
- **Storage:** Flat Structure-of-Arrays (SoA) primitive arrays capped at `MAX_AMBIENT_PARTICLES = 256` (~`15 KB` heap): `posX/Y/Z`, `velX/Y/Z`, `colR/G/B/A`, `size`, `age`, `maxAge`, `phase`, `kind`, `glow`, `shape`, `skyVis`. Swap-remove compaction keeps removal `O(1)` with zero object allocation per frame.
- **GPU Upload:** Pre-allocated direct `FloatBuffer` (`256 × 10 = 2,560` floats = **`10 KB`** native buffer) uploaded via `glBufferSubData` into a single dynamic instance VBO:
  - `loc 0`: billboard quad `vec2 aQuadPos` (`-0.5..0.5`, static 6-vertex VBO)
  - `loc 1`: `vec2 aQuadUV` (`0..1`, static)
  - `loc 2`: `vec4 iPosSize` (divisor `1`)
  - `loc 3`: `vec4 iColorAlpha` (divisor `1`)
  - `loc 4`: `vec2 iGlowShape` (divisor `1`: `x = HDR glow boost`, `y = shape [0=soft mote, 1=tilted leaf flake]`)
- **Draw Calls:** **1 single `glDrawArraysInstanced(GL_TRIANGLES, 0, 6, activeAmbientCount)`** draw call (0 draw calls when empty or disabled).
- **Shaders (new resource files owned by `ParticleManager`):**
  - `ambient_particle_vertex.glsl` — camera-facing billboard from `uView` right/up axes, gentle leaf flutter, fog distance calculation.
  - `ambient_particle_fragment.glsl` — soft radial mote / tapered stylized leaf flake, subtle HDR firefly glow, distance fog blend, matching exposure + extended Reinhard (`W = 1.8`) + sRGB gamma (`1/2.2`).
- **OpenGL State:** `GL_DEPTH_TEST` enabled (terrain occludes particles), `glDepthMask(false)`, `GL_BLEND` (`GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA`), `GL_CULL_FACE` disabled; cleanly restores `glDepthMask(true)`, `GL_BLEND` off, `GL_CULL_FACE` back on after draw.

### Context-Aware Ambient Effects (`AmbientKind`)
| Kind | Biome / Environment Gate | Time Gate | Sky Vis Gate | Visual Style |
| :--- | :--- | :--- | :---: | :--- |
| `POLLEN` | `plains`, `forest` (open air) | Day & twilight (`sunY > -0.05`) | `>= 0.45` | Soft cream-gold sunlit drifting motes (`0.05–0.075` blocks) |
| `FOREST_LEAF` | `forest` (near/below `isLeaves()` blocks) | Day & twilight (`sunY > -0.10`) | `>= 0.25` | Gentle fluttering leaf flakes tinted by `BiomeVisualPalette` |
| `FIREFLY` | `plains`, `forest` (above grass/water) | Dusk & night (`sunY < 0.08`) | `>= 0.35` | Sparse pulsing amber-lime luminous motes (1–3 blocks above ground) |
| `CAVE_DUST` | Any biome (open cave air below solid roof) | Any time | `<= 0.35` | Subtle cool-gray suspended dust motes drifting slowly |
| `DESERT_DUST` | `desert` (open air above sand) | Day & twilight (`sunY > -0.08`) | `>= 0.50` | Sparse warm pale-ochre wind-swept wisps |
| `SHORE_MIST` | `ocean` or near exposed `Blocks.WATER` surface | Day & twilight (`sunY > -0.10`) | `>= 0.55` | Delicate sparse sea-mist motes hugging water surface (`y = 62.2..63.8`) |

- **Strictly Excluded:** No forest pollen/leaves in desert; no fireflies during bright midday; no particles inside solid blocks or underwater; no particles spawned in unloaded chunks.
- **Deterministic Visual Capture:** Pure-CPU `populateDeterministic(seed, world, camPos, sunDirY, animTime)` produces 100% reproducible particle layouts for `VisualCaptureHarness`.
- **Configuration (`RenderingConfig`):**
  - `m8AmbientParticlesEnabled = true` (false immediately clears pool & skips draw, preserving M7 exactly).
  - `m8ParticleDensity = 2` (`0 = Off`, `1 = Low [cap 64]`, `2 = Medium / Default [cap 144]`, `3 = High [cap 256]`).

---

## 3. Files to Add & Modify

**Add:**
- `engine/resources/shaders/ambient_particle_vertex.glsl`
- `engine/resources/shaders/ambient_particle_fragment.glsl`
- `engine/src/com/mcjournal/test/AmbientParticlesTest.java`
- `docs/PHASE2_5_M8_AUDIT.md` (this document)
- `docs/PHASE2_5_M8_REPORT.md`

**Modify:**
- `engine/src/com/mcjournal/client/RenderingConfig.java` (M8 toggle & density level)
- `engine/src/com/mcjournal/client/ParticleManager.java` (bounded SoA ambient pool, spawning rules, deterministic populate, single instanced draw call, splash cap & cleanup)
- `engine/src/com/mcjournal/client/WorldSession.java` (pass camera/sunDir/time to `particleManager.updateAmbient`, clear on `saveAndQuit`)
- `engine/src/com/mcjournal/client/GameRenderer.java` (pass fog/exposure/time/sunDir to `particleManager.render`)
- `engine/src/com/mcjournal/test/MasterTestSuite.java` (register `AmbientParticlesTest`)
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` (`--m8-particles`, `--m8-density`, `--m8-suite`)
- `docs/PHASE2_5_IMPLEMENTATION_PLAN.md` (mark M8 complete only after all gates pass)

---

## 4. Risks & Mitigations

| Risk | Mitigation |
| :--- | :--- |
| Excessive overdraw / visual clutter | Cap density (`144` default), small world-space radii (`0.04..0.13` blocks), low soft alphas (`0.24..0.60`), short camera radius (`18` blocks). |
| Per-frame CPU/GC spikes | Pre-allocated primitive SoA arrays + single reused direct `FloatBuffer`; zero per-particle heap allocation. |
| Orphaned particles on chunk/world unload | Every update culls particles in unloaded chunks or out-of-range; `saveAndQuit()` clears both pools. |
| M6/M7 lighting or M4/M5 parity regression | Separate pass after water, before hand; zero vertex-layout changes; disabling `m8AmbientParticlesEnabled` skips draw completely for pixel-identical M7 output. |
| Headless test safety | All simulation/spawning/deterministic methods are pure CPU (zero GL calls). |
