# Phase 2.5 — Visual Overhaul: Prioritized Implementation Plan

Companion plan to [PHASE2_5_VISUAL_AUDIT.md](PHASE2_5_VISUAL_AUDIT.md).

**Target aesthetic:** Polished, soft-shaded voxel adventure (OpenGL 3.3 Core, custom Java/LWJGL engine, block geometry preserved, no photorealistic PBR rewrite).

**Mandatory rule for every milestone:** A milestone is **NOT complete** until it produces real in-game before/after screenshots captured from the exact same seed, camera pose, time of day, and settings — plus a quick FPS / frame-time check where GPU cost increases.

---

## 1. Visual Proof & Screenshot Capture Strategy (Prerequisite M0)

Journal-MC already contains:
- [ScreenshotHelper.java](../engine/src/com/mcjournal/client/ScreenshotHelper.java) (`glReadPixels` → PNG in `screenshots/`)
- [GuiScreenCaptureHelper.java](../engine/src/com/mcjournal/test/GuiScreenCaptureHelper.java) (hidden offscreen GLFW 3.3 Core context verified working on Windows 11 / RTX 4050)

**Deterministic Capture Harness (`VisualCaptureHarness` — built in M0):**
- Uses a fixed hidden GLFW 3.3 Core window at **`1280×720`** (fixed seed `20261223`, fixed `renderDistance = 12`, `fov = 70°`, `fogMode = Fancy`, HUD hidden so only world pixels compare).
- Synchronously loads/meshes the visible chunk ring around each viewpoint before capturing (zero async pop-in variance).
- Captures **6 standardized canonical viewpoints** covering every visual system:
  1. `01_plains_day.png` — open meadow, trees, sky horizon, fog, grass & flowers (`tick = 12000`, noon).
  2. `02_golden_hour.png` — sunset lighting across ridges, clouds, water reflection (`tick = 17800`, sunset).
  3. `03_night_atmosphere.png` — stars, moon, fireflies, night fog, hand silhouette (`tick = 0`, midnight).
  4. `04_forest_foliage.png` — shaded canopy, cross-foliage, shadows, AO contact (`tick = 10000`).
  5. `05_shoreline_water.png` — shallow riverbed, shoreline foam, caustics, deep absorption (`tick = 12000`).
  6. `06_mountain_cave_edge.png` — craggy peaks, cliffs, overhang/cave mouth occlusion, valley mist (`tick = 13000`).
- Outputs PNGs to `docs/screenshots/phase2.5/<milestone>/` and generates a side-by-side `compare_<shot>.png` against the previous milestone (plus average GPU frame time via `glFinish` / `System.nanoTime()` over 30 warmup + 60 timed frames).
- **Fallback:** If a future CI/headless environment cannot create a GLFW context, report the limitation explicitly and never substitute mockups.

---

## 2. Prioritized Milestone Roadmap

Ordered by **Visible Impact ÷ (Complexity + Risk + Performance Cost)**.

| Milestone | Focus | Impact | Complexity | Perf Risk | Branch / Gate |
| :---: | :--- | :---: | :---: | :---: | :--- |
| **M0** | Deterministic visual capture harness + baseline shots | Tooling | Low | None | Required before M1 |
| **M1** | Visual bug-fix & lighting/AO/sky-fog parity pass | **High** | **Low** | **None (faster)** | Screenshot proof |
| **M2** | Stylized sky dome, clouds & atmospheric scattering fog | **Very High** | **Low–Med** | **Low** | Screenshot proof |
| **M3** | Material palette harmony & world-space variation | **High** | **Low** | **None** | Screenshot proof |
| **M4** | Stylized water overhaul (foam, caustics, waves, reflections) | **High** | **Med** | **Low–Med** | Screenshot proof |
| **M5** | Foliage life (wind sway, canopy AO, translucency, cleanup) | **High** | **Med** | **Low** | Screenshot proof |
| **M6** | Soft stylized directional shadow mapping (toggleable) | **Very High** | **Med–High** | **Med** | Screenshot + FPS proof |
| **M7** | Biome visual tinting & sky-visibility darkening (caves) | **High** | **Med** | **Low** | Complete (`3a01f08`, `bdb478b`) |
| **M8** | Atmospheric particles & gentle environmental polish | **Med–High** | **Low–Med** | **Low** | Complete (see `PHASE2_5_M8_REPORT.md`) |

---

## 3. Detailed Milestone Specifications

### M0 — Visual Baseline & Deterministic Capture Harness
- **Files:** *Add* `engine/src/com/mcjournal/test/VisualCaptureHarness.java` (standalone, not part of CI `headlessTest`).
- **Reuse:** `GameRenderer`, `WorldSession`, `AtmosphericTimeSystem`, `ScreenshotHelper`, hidden GLFW setup from `GuiScreenCaptureHelper`.
- **Approach:** Load deterministic world (seed `20261223`), locate canonical coordinates (plains, forest, shoreline, mountains/cave mouth), render all 6 shots at `1280×720`, save baseline PNGs + frame-time log.
- **Visual difference:** None (captures the true "BEFORE" baseline).
- **Perf impact:** Zero runtime cost.
- **Tests:** Verify all 6 PNGs are non-blank, exact `1280×720`, and repeatable byte-for-byte / near-identical across two runs.

---

### M1 — Parity, Bug Fixes & Soft Lighting / AO Calibration
Fixes the concrete defects uncovered in [PHASE2_5_VISUAL_AUDIT.md](PHASE2_5_VISUAL_AUDIT.md) §3 without adding new passes:
- **Files:**
  - `engine/resources/shaders/chunk_fragment.glsl`
  - `engine/resources/shaders/sky_fragment.glsl`
  - `engine/resources/shaders/hand_fragment.glsl`
  - `engine/src/com/mcjournal/client/AtmosphericTimeSystem.java`
  - `engine/src/com/mcjournal/client/RenderingConfig.java`
  - `engine/src/com/mcjournal/client/GameRenderer.java`
  - `engine/src/com/mcjournal/client/SkyRenderer.java`
  - `engine/src/com/mcjournal/client/ChunkRenderer.java`
  - `engine/src/com/mcjournal/client/Camera.java`
  - `engine/src/com/mcjournal/client/DebugController.java`
- **Reuse:** Existing shaders, `RenderingConfig`, `AtmosphericTimeSystem`, `DebugController`.
- **Approach:**
  1. Match `sky_fragment.glsl` exposure + extended Reinhard (`W = 1.8`) + gamma `1/2.2` verbatim to `chunk_fragment.glsl` — **eliminates the horizon fog seam**.
  2. Fix `hand_fragment.glsl` to apply exposure, tone mapping, gamma, and the flipped moon direction at night.
  3. Fix `AtmosphericTimeSystem`: `.y` typo on night underwater fog green channel; align time-of-day comment/phase (`12000 = noon`, adjust default spawn start or document clearly — verify no save/test breaks!).
  4. Replace clamped Lambert with true soft wrap / Half-Lambert diffuse + subtle warm-sun / cool-shadow tint shift.
  5. Lower `AO_MIN_CLAMP` from `0.60` to `~0.40` (effective contact darkening becomes `~50%` instead of `23%`) with a slight cool tint in occluded crevices.
  6. Wire `GameSettings.fogMode` (`Fancy`/`Fast`/`OFF`), raise `Camera.far` dynamically to `max(350.0f, renderDistance * 16.0f + 96.0f)`.
  7. Fix `ItemEntityManager` pass (`uIsCutout = 1`), restore `GL_LEQUAL` in `SkyRenderer`, disable `GL_BLEND` after `renderWater()`, eliminate per-frame `Vector3f` temps, and add `F1`-free debug reset key (e.g., `0` / `Shift+F3` / `F4` toggle? — check input conflicts first!).
- **Expected visual difference:** Immediately cleaner horizon blend, noticeably grounded block corners from real AO depth, brighter/warmer stylized shadows instead of muddy black faces, accurate held-hand lighting at day & night.
- **Perf impact:** **Neutral to slightly faster** (fewer temp allocations, proper `GL_BLEND` off for solid chunks).
- **Tests:** `headlessTest`, `fullTest`, `MCJournalAppSubsystemsTest`, plus `VisualCaptureHarness` comparison on all 6 shots (especially `01`, `02`, `03`, `06`).

---

### M2 — Stylized Sky Dome, Clouds & Atmospheric Fog
- **Files:**
  - `engine/resources/shaders/sky_fragment.glsl`
  - `engine/resources/shaders/chunk_fragment.glsl`
  - `engine/src/com/mcjournal/client/SkyRenderer.java`
  - `engine/src/com/mcjournal/client/RenderingConfig.java`
  - `engine/src/com/mcjournal/client/GameRenderer.java` (pass `uTime` and `uSunDir` to sky, sun color for fog)
- **Reuse:** Existing `SkyRenderer` cube dome & `AtmosphericTimeSystem` weights.
- **Approach:**
  1. Multi-stop atmospheric sky gradient with **directional Mie sun haze** around the sun/moon azimuth (warm apricot/gold band during sunrise/sunset).
  2. Crisp **stylized drifting clouds** rendered analytically on an elevated curved sky plane inside `sky_fragment.glsl` (layered value/simplex noise, soft edge cutoff, sun-lit tops / sky-tinted undersides, fades gently toward the horizon — zero extra geometry or textures!).
  3. Upgrade chunk distance fog to **exponential-squared + directional sun in-scattering** (aerial perspective) plus subtle **low-altitude valley mist** below `y ≈ 72`.
  4. Softer twinkling stars & subtle moon halo at night.
- **Expected visual difference:** Dramatic "adventure world" atmosphere — drifting clouds, glowing golden-hour horizon, misty valleys, cohesive depth layering.
- **Perf impact:** Low (analytic ALU on sky fragments only — zero extra draw calls, zero texture fetches).
- **Tests:** `fullTest` + all 6 screenshots (big jump on `01_plains_day`, `02_golden_hour`, `03_night_atmosphere`, `06_mountain_cave_edge`).

---

### M3 — Cohesive Material Palette & World-Space Texture Variation
- **Files:**
  - `engine/src/com/mcjournal/client/ProceduralTextureGenerator.java` (only targeted palette/contrast tuning, keeping tests green!)
  - `engine/resources/shaders/chunk_fragment.glsl`
  - *(No edits to `TextureAtlas` slot indices or `52`-byte vertex layout.)*
- **Reuse:** `ProceduralTextureGenerator`, `TextureAtlas`, existing `StoneAndCobblestoneRedesignTest` and `TreeFoliageAndNewTreesTest`.
- **Approach:**
  1. Audit color harmony across Grass, Dirt, Stone, Cobblestone, Sand, Andesite, Diorite, Gravel, and Logs under the new M1/M2 tone mapping; tune only colors that look harsh or overly desaturated.
  2. Add subtle **world-space low-frequency tonal variation** in `chunk_fragment.glsl` (`±4–6%` brightness/warmth drift from cheap world-pos hash/sine — breaks up greedy-merged repetition across meadows and stone cliffs with zero extra atlas memory).
  3. Document optional hookup path for Phase 2's `MaterialAtlasLoader` (`feat/phase2-material-maker-workflow`) once merged.
- **Expected visual difference:** Less "tiled wall" look on cliffs/plains, warmer and more cohesive painterly palette.
- **Perf impact:** Negligible (a few ALU ops per solid fragment).
- **Tests:** `StoneAndCobblestoneRedesignTest`, `TreeFoliageAndNewTreesTest`, `headlessTest`, `fullTest`, screenshots `01`, `04`, `06`.

---

### M4 — Stylized Water Overhaul (Waves, Foam, Caustics & Reflections)
- **Files:**
  - `engine/src/com/mcjournal/ChunkMeshBuilder.java` (apply `yOffset = -0.1f` to top faces only; keep sides watertight!)
  - `engine/src/com/mcjournal/ChunkNeighborhood.java` (smoother 8-neighbor/distance shoreline factor — verify no snapshot contract change)
  - `engine/resources/shaders/chunk_fragment.glsl`
  - `engine/src/com/mcjournal/client/RenderingConfig.java`
- **Reuse:** Existing water pass, Beer-Lambert depth attribute `vColor.r`, `vColor.g` shoreline attribute, `uTime`, `uCameraPos`, sky colors.
- **Approach:**
  1. Fix `yOffset` on vertical/bottom water faces.
  2. Upgrade 2-sine wave normal to **3-octave rotated stylized wave normals** (world-space, seamless across chunks).
  3. Add **animated soft shoreline foam** along `shorelineFactor` edges using scrolling noise mask.
  4. Add **stylized sky + cloud + horizon + sun-glint Fresnel reflection** matching M2's analytical sky formula (no extra reflection render pass!).
  5. Optional lightweight **underwater sun caustics** projected onto submerged solid faces (`vWorldPos.y < SEA_LEVEL` or simple underwater flag) — evaluate cleanly in screenshot `05_shoreline_water`.
- **Expected visual difference:** Rich, crystal-clear turquoise shallows transitioning smoothly into deep cobalt, sparkling animated ripples, gentle white shoreline foam, grounded water under cliffs.
- **Perf impact:** Low–Medium (fragment ALU only on visible water pixels; zero extra render passes or FBOs).
- **Tests:** `ChunkMeshingTest`, `PhysicsAndFluidTest`, `headlessTest`, `fullTest`, screenshot `05_shoreline_water` + `02_golden_hour` + frame-time check.

---

### M5 — Foliage Life, Canopy Shading & Cutout Optimization
- **Files:**
  - `engine/src/com/mcjournal/ChunkMeshBuilder.java` (remove redundant manual back-faces on cross-foliage; pack base-to-tip height weight or reuse UV `v`!)
  - `engine/resources/shaders/chunk_vertex.glsl`
  - `engine/resources/shaders/chunk_fragment.glsl`
  - `engine/src/com/mcjournal/client/GameRenderer.java` (pass `uIsCutout` & `uTime` to vertex shader)
  - `engine/src/com/mcjournal/client/ChunkRenderer.java` (keep `GL_CULL_FACE` off for cutout)
- **Reuse:** Existing cutout pass (`uIsCutout == 1`) and `52`-byte vertex layout (**zero new attributes** — `vUV.y` already encodes `0` at base → `1` at tip on cross-foliage!).
- **Approach:**
  1. Remove doubled back-face triangles on cross-foliage (**cuts cross-foliage triangle count in half!**).
  2. **Vertex wind sway** in `chunk_vertex.glsl` gated by `uIsCutout == 1`: gentle layered sine wave scaled by `vUV.y` (roots stay anchored to ground!) for tall grass/flowers, and subtle slow breathing sway for leaves.
  3. **Root-to-tip AO** on cross-foliage (`mix(0.65, 1.0, vUV.y)`) so grass bases sit firmly in turf.
  4. **Leaf translucency / subsurface glow** in `chunk_fragment.glsl`: when facing opposite the sun (`dot(viewDir, -sunDir)`), warm sunlight bleeds softly through leaves.
  5. Subtle **canopy self-shading** computed during `buildLeafBlock` from adjacent solid/leaf neighbor count (reusing existing `vColor` AO channel — zero format change!).
- **Expected visual difference:** Living swaying meadows, sunlit glowing forest canopies, grounded grass tufts, richer tree depth.
- **Perf impact:** **Neutral to faster** (50% fewer cross-foliage triangles; tiny ALU in vertex shader).
- **Tests:** `ChunkMeshingTest`, `TreeFoliageAndNewTreesTest`, `headlessTest`, `fullTest`, screenshots `01_plains_day`, `04_forest_foliage`.

---

### M6 — Soft Stylized Directional Shadow Mapping (Toggleable)
- **Files:**
  - *Add* `engine/src/com/mcjournal/client/ShadowMapRenderer.java` (owns depth FBO, orthographic light matrix snapped to texel grid to eliminate shadow shimmering, `shadow_vertex.glsl` / `shadow_fragment.glsl`)
  - *Add* `engine/resources/shaders/shadow_vertex.glsl`, `shadow_fragment.glsl`
  - `engine/src/com/mcjournal/client/GameRenderer.java` (optional pass before main render; bind shadow map to texture unit `1`)
  - `engine/src/com/mcjournal/client/ChunkRenderer.java` (reuse `solid` + `cutout` VAOs with simplified depth draw)
  - `engine/resources/shaders/chunk_vertex.glsl`, `chunk_fragment.glsl` (light-space pos, `3×3` PCF soft sampling, distance fade into ambient shadow, **warm/cool tinted shadow fill**)
  - `engine/src/com/mcjournal/client/GameSettings.java` (`shadowQuality`: `0=Off`, `1=Soft 1024`, `2=High 2048`)
- **Reuse:** Existing `ChunkRenderer` VAOs (no extra mesh builds or vertex bytes!), `AtmosphericTimeSystem.getSunDir()`.
- **Approach:**
  - Single orthographic cascade covering `~96–128` blocks around player, **texel-snapped** in light space to prevent crawl/shimmer.
  - Normal-offset + small slope-scale bias (`glPolygonOffset` / bias) to prevent shadow acne and peter-panning.
  - Soft `3×3` PCF kernel fading gracefully out at cascade edge (`80–120` blocks) so no hard seam appears.
  - Shadowed areas retain cool sky-ambient fill (never crushed black).
  - Default `Off` in headless CI; selectable in `OptionsScreen` (or separate tiny UI commit if desired).
- **Expected visual difference:** **Single biggest visual transformation** — crisp/soft tree shadows dappled across meadows, dramatic cliff shadows at golden hour, grounded architecture and overhangs.
- **Perf impact:** **Medium** (adds 1 depth-only pass over nearby visible chunks). Must benchmark frame time `Off` vs `1024` vs `2048` on RTX 4050 and document cost before deciding default!
- **Tests:** `headlessTest`, `fullTest` (verify FBO cleanup on shutdown/resize), screenshots across all 6 shots (comparing `Off` vs `Soft 1024`), explicit frame-time delta table.

---

### M7 — Biome Visual Tinting & Lightweight Sky Visibility
- **Files:**
  - `engine/src/com/mcjournal/world/biome/Biome.java` (optional visual palette record or sidecar `BiomeVisuals` class so `Biome` stays rendering-independent!)
  - *Add* `engine/src/com/mcjournal/client/BiomeVisualPalette.java` (maps `plains`, `forest`, `mountains`, `desert`, `ocean` to `grassTint`, `foliageTint`, `waterTint`, `fogTint`, `skyTint`, `horizonWarmth`)
  - `engine/src/com/mcjournal/client/GameRenderer.java` (smoothly blend active biome palette over time based on player position — zero hitching across borders!)
  - `engine/resources/shaders/chunk_fragment.glsl` (subtle biome tint uniforms; gentle sky-occlusion attenuation in enclosed spaces via height/column check or optional vertex light bit later — **keep `ChunkSerializer` & `VoxelSnapshot` untouched!**)
  - *Cave darkening note:* Evaluate **screen/fragment approximation first** (e.g., low-cost baked **sunlight-column visibility** in `vColor.g` or `vColor.b` of `aColor` — wait: `vColor` is **currently 3 floats `(ao, ao, ao)` on solid blocks**, so `vColor.r = AO`, `vColor.g = skyVisibility (0..1)` is completely free inside the existing `52`-byte vertex layout and zero save-format change! Just requires updating `GreedySliceMesher` AO key packing by 2–4 bits!). Let's verify in M7 implementation design so greedy merging stays fast and clean.
- **Reuse:** `BiomeSampler`, `EngineContext` / `WorldSession.getCurrentBiome()`, existing `aColor` vec3 channels.
- **Expected visual difference:** Lush warm plains, cool deep-green forests, crisp alpine blue-grey mountains, sun-baked golden deserts, rich dark-teal oceans, and **genuinely shadowed caves/overhangs** instead of glowing sunlit underground rooms.
- **Perf impact:** Low (uniform blending + optional 16-voxel vertical scan or heightmap check during meshing).
- **Tests:** `FiniteTerrainGenerationTest`, `ChunkMeshingTest`, `headlessTest`, `fullTest`, screenshots `01`, `04`, `06` + cave interior check.

---

### M8 — Ambient Environmental Particles & Final Polish
- **Files:**
  - `engine/resources/shaders/particle_vertex.glsl`, `particle_fragment.glsl` (distance fog, lighting tint, tone mapping + gamma, optional soft glow)
  - `engine/src/com/mcjournal/client/ParticleManager.java` (ring-buffer / capped pool of ambient biome particles: drifting pollen in plains, falling oak/birch leaves in forest, fireflies at dusk/night, subtle shoreline spray, high-altitude dust/mist motes)
  - `engine/src/com/mcjournal/client/RenderingConfig.java` (subtle exposure/saturation balance)
- **Reuse:** Existing `ParticleManager`, `AtmosphericTimeSystem`, `WorldSession.getCurrentBiome()`.
- **Expected visual difference:** Quiet, atmospheric living world — golden pollen drifting through sunbeams, fireflies hovering at twilight, leaves settling in forest clearings.
- **Perf impact:** Low (cap at `~128–256` lightweight particles; switch to instanced draw if profiling shows CPU overhead).
- **Tests:** `headlessTest`, `fullTest`, screenshots `01`, `03_night_atmosphere`, `04_forest_foliage`, final 6-shot showcase vs M0 baseline.

---

## 4. Required Assets & Tools
- **M0–M1, M2, M4, M5, M6, M7, M8:** **Zero external tools or new dependencies required** (pure Java 21 + LWJGL 3.3.3 + GLSL 330 Core).
- **M3 (optional external upgrade):** Material Maker (MIT, not currently installed locally) if you later want to replace procedural tiles with authored `64×64` RGBA8 PNGs via Phase 2's `MaterialAtlasLoader`.
- **Optional (not required):** RenderDoc or `apitrace` if debugging shadow-map depth/bias artifacts interactively.

---

## 5. Risks & Mitigations

| Risk | Mitigation |
| :--- | :--- |
| Shadow acne / shimmering in M6 | Texel-snapped orthographic light matrix + normal-offset bias + PCF `3×3` + configurable `Off`/`1024`/`2048` |
| Breaking `GreedySliceMesher` merge ratio in M7 | Check `packKey` bit budget carefully; keep sky visibility quantized to `4` levels (`2` bits) if packed in mesh, or skip if merge ratio regresses |
| Regressing `StoneAndCobblestoneRedesignTest` / `TreeFoliageAndNewTreesTest` in M3 | Keep tests green; prefer shader-side tonal variation before altering procedural tile pixel hashes |
| Time-of-day shift breaking `WorldClock` or `WorldSaveManager` tests in M1 | Audit every test asserting tick numbers before adjusting `AtmosphericTimeSystem` phase; keep `6000` compatible or adjust solar offset explicitly with tests |
| Unintended merge conflicts with Phases 1 & 2 | Minimal touch to `TextureAtlas.java` (M3 leaves it untouched) and zero touch to `TerrainGenerator`/`ClimateSampler` |

---

## 6. Intended Branch & Merge Strategy

Current branch topology (off `feat/pr6-ownership-performance` `eef1c18`):
- `origin/main` (`f172e0c`) already contains PR 6 (local `main` is behind at `e484142`).
- `feat/phase1-fastnoise-lite` (`e421c7e`) — touches `TerrainGenerator`, `ClimateSampler`, `noise/`, `MasterTestSuite`.
- `feat/phase2-material-maker-workflow` (`1240ddd`) — touches `TextureAtlas`, `MaterialAtlasLoader`, `assets/`, `MasterTestSuite`.
- `feat/phase2.5-visual-overhaul` (this branch, off `eef1c18`) — touches shaders, `GameRenderer`, `SkyRenderer`, `AtmosphericTimeSystem`, `ChunkRenderer`, `ChunkMeshBuilder`, `ParticleManager`, `ShadowMapRenderer`.

**Recommended merge order to `main` (after pulling `origin/main`):**
1. Merge `feat/phase1-fastnoise-lite` (disjoint files from Phases 2 & 2.5 except 3 lines in `MasterTestSuite.java`).
2. Merge `feat/phase2-material-maker-workflow` (disjoint from Phase 2.5 except 3 lines in `MasterTestSuite.java`, and `TextureAtlas.java` stays clean!).
3. Rebase or merge `feat/phase2.5-visual-overhaul` last, milestone-by-milestone (M0 → M8), keeping `MaterialAtlasLoader` compatible with M3's shader variation automatically.
4. Proceed to **Phase 3 (`meshoptimizer` evaluation)** only after approved Phase 2.5 milestones land.

---

## 7. Next Action (Awaiting Approval)
No rendering code has been modified in this audit. Confirm:
1. Whether to commit these two audit docs on `feat/phase2.5-visual-overhaul`.
2. Approval to begin **M0 (`VisualCaptureHarness` baseline)** + **M1 (bug-fix & parity pass)** as the first implementation step.
3. Whether `M6` (directional shadow map) should target `1024×1024` or `2048×2048` as the initial soft-shadow preset for benchmarking.
