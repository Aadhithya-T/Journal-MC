# Phase 2.5 — Visual Overhaul: Renderer Audit & Gap Analysis

- **Art direction:** **Polished, soft-shaded voxel adventure** (cohesive materials, soft stylized light & shadow, crisp contact AO, atmospheric sky/fog, stylized water with reflections, lively foliage, distinct biome moods — keeping block geometry, OpenGL 3.3 Core, and the custom Java/LWJGL engine; **no photorealistic PBR rewrite**).
- **Branch:** `feat/phase2.5-visual-overhaul` (branched from `feat/pr6-ownership-performance` at `eef1c18`).
- **Scope:** **Audit only.** Zero rendering, meshing, persistence, or PR 6 code modified.

---

## 1. Branch History & Baseline State

Verified via `git log --all --graph --oneline --decorate`:

```text
* f172e0c (origin/main, origin/HEAD) Merge pull request #8 (PR 6)
* eef1c18 (feat/pr6-ownership-performance, HEAD base of feat/phase2.5-visual-overhaul)
* e022750 docs(perf): ownership contracts & PR 6 baseline
* e484142 (local main — behind origin/main) Merge pull request #7 (PR 5)
```

Independent unmerged side branches also off `eef1c18`:
- `docs/phase0-integration-assessment` (`1f4e019`) — Phase 0 docs only.
- `feat/phase1-fastnoise-lite` (`e421c7e`) — opt-in `FastNoiseLite` backend (`NoiseGenerator`, `NoiseConfig`). **Not present** on this branch.
- `feat/phase2-material-maker-workflow` (`1240ddd`) — optional `MaterialAtlasLoader.java` (`STBImage` albedo overrides + 6 test fixtures + `TextureAtlas.init(Path)`). **Not present** on this branch.

**Implication:** Phase 2.5 does **not** assume Phase 1, Phase 2, or `origin/main` updates are already merged. See [PHASE2_5_IMPLEMENTATION_PLAN.md](PHASE2_5_IMPLEMENTATION_PLAN.md) §6 for the recommended merge sequence.

---

## 2. Current Renderer Architecture (Verified from Source)

### 2.1 Context & Frame Lifecycle
- [Window.java](../engine/src/com/mcjournal/client/Window.java): GLFW OpenGL `3.3` Core Profile (`FORWARD_COMPAT`), V-Sync on, `GL_DEPTH_TEST` (`GL_LEQUAL`), `GL_CULL_FACE` (`GL_BACK`), `GL_BLEND` (`SRC_ALPHA`, `ONE_MINUS_SRC_ALPHA`).
- [GameRenderer.java](../engine/src/com/mcjournal/client/GameRenderer.java) executes passes in strict order:
  1. `FrustumCuller.update(...)` + `ChunkRenderer.updateVisibility(...)` (radial distance + 6-plane frustum).
  2. `SkyRenderer.render(...)` — cube skybox rendered at `clipPos.xyww` (`depth = 1.0`), `glDepthMask(false)`.
  3. `chunkShader` (`chunk_vertex.glsl` / `chunk_fragment.glsl`):
     - Solid pass (`uIsWater=0, uIsCutout=0`, back-face culled, Early-Z).
     - Cutout pass (`uIsCutout=1`, double-sided, `alpha < 0.5` discard).
     - `ItemEntityManager.render(...)` (still `uIsCutout=0` — see bug #6 below).
     - Water pass (`uIsWater=1, uIsCutout=0`, alpha blended, `glDepthMask(false)`).
  4. `BlockSelectionRenderer.render(...)`.
  5. `ParticleManager.render(...)` (flat untextured mini-cubes).
  6. `FirstPersonHandRenderer.render(...)` (separate `hand_vertex.glsl` / `hand_fragment.glsl`).
  7. `HudRenderer` / `ScreenManager` (logical GUI coordinates via `GuiScaleManager`).
- [Camera.java](../engine/src/com/mcjournal/client/Camera.java): `fov = 70°`, `near = 0.02f`, `far = 350.0f` (note: `GameSettings.RENDER_DISTANCE_PRESETS` reaches `24` chunks = `384` blocks — see bug #8).

### 2.2 Vertex Layout & Meshing
- Interleaved `52`-byte vertex (`13` floats, [EngineConstants.java](../engine/src/com/mcjournal/EngineConstants.java)):
  - `loc 0`: `vec3 aPos` (offset `0`)
  - `loc 1`: `vec4 aUV` (offset `12`) — `xy`: local greedy quad UV (`0..w`, `0..h`), `zw`: atlas tile base
  - `loc 2`: `vec3 aColor` (offset `28`) — Solid: baked corner AO (`0.42..1.0`); Water: `r = depth/8`, `g = shoreline (0 or 1)`
  - `loc 3`: `vec3 aNormal` (offset `40`)
- [GreedySliceMesher.java](../engine/src/com/mcjournal/GreedySliceMesher.java): 2D greedy meshing with 4-level AO (`AO_CURVE = [1.0, 0.78, 0.58, 0.42]`) and diagonal flip.
- [ChunkMeshBuilder.java](../engine/src/com/mcjournal/ChunkMeshBuilder.java): per-block cutout leaves & cross-foliage (`tall_grass`, `poppy`, `dandelion`) and per-block water quads (un-merged; all faces offset `yOffset = -0.1f`).
- [ChunkNeighborhood.java](../engine/src/com/mcjournal/ChunkNeighborhood.java): 3×3 snapshot cache; `isAOSolid` excludes leaves; `computeWaterColumnDepth` walks down up to `16` blocks; `computeWaterShoreline` checks `4` cardinal neighbors.

### 2.3 Textures & Shaders
- [TextureAtlas.java](../engine/src/com/mcjournal/client/TextureAtlas.java) (`8×8` grid, `512×512` `GL_SRGB8_ALPHA8`, `GL_NEAREST_MIPMAP_LINEAR` / `GL_NEAREST`, 8× anisotropy, `0.5 / 512.0` UV inset).
- [ProceduralTextureGenerator.java](../engine/src/com/mcjournal/client/ProceduralTextureGenerator.java): `25` populated `64×64` pixel-art slots. *(Optional PNG override loader `MaterialAtlasLoader` is on separate branch `feat/phase2-material-maker-workflow`.)*
- [chunk_fragment.glsl](../engine/resources/shaders/chunk_fragment.glsl): clamped Lambert diffuse + hemisphere sky/ground ambient + clamped AO + Beer-Lambert water + exposure + extended Reinhard (`W = 1.8`) + gamma `1/2.2` + debug modes `F1–F12`.
- [sky_fragment.glsl](../engine/resources/shaders/sky_fragment.glsl): vertical `pow(h, 0.65)` gradient + hash stars + square sun/moon disc + exponential corona.
- [hand_fragment.glsl](../engine/resources/shaders/hand_fragment.glsl): basic diffuse + hemisphere ambient, **no tone mapping or gamma**.
- [particle_fragment.glsl](../engine/resources/shaders/particle_fragment.glsl): flat `vColor` passthrough.

### 2.4 Existing Visual Tooling & Screenshot Support
- [ScreenshotHelper.java](../engine/src/com/mcjournal/client/ScreenshotHelper.java): `glReadPixels` → PNG in `screenshots/` (wired to `F2` in [DebugController.java](../engine/src/com/mcjournal/client/DebugController.java)).
- [GuiScreenCaptureHelper.java](../engine/src/com/mcjournal/test/GuiScreenCaptureHelper.java): proves hidden offscreen GLFW OpenGL 3.3 Core capture (`GLFW_VISIBLE = GLFW_FALSE`) works on this machine.
- Debug shader modes `F4–F12` already exist (`F1` HUD toggle, `F2` screenshot, `F3` metrics overlay).

---

## 3. Concrete Bugs & Discrepancies Found During Audit

These are verified defects in the current code (distinct from missing art features):

1. **Sky vs Fog tone-mapping mismatch ([sky_fragment.glsl](../engine/resources/shaders/sky_fragment.glsl#L89) vs [chunk_fragment.glsl](../engine/resources/shaders/chunk_fragment.glsl#L158)):** `chunk_fragment.glsl` applies `uExposure` + extended Reinhard (`W = 1.8`) + `pow(1/2.2)`, whereas `sky_fragment.glsl` skips exposure & tone mapping (`pow(clamp(skyColor, 0, 1.5), 1/2.2)`). Distant horizon fog therefore **cannot color-match the sky directly behind it**, creating a visible seam.
2. **Time-of-day phase mismatch ([AtmosphericTimeSystem.java](../engine/src/com/mcjournal/client/AtmosphericTimeSystem.java#L31-L36)):** With `sunAngle = dayFraction * 2π - π/2`, `worldTimeTicks = 0` is midnight (`sin = -1`), `6000` (the default spawn time!) is **sunrise** (`sin = 0`), `12000` is **noon** (`sin = +1`), and `18000` is **sunset** — contradicting the comments in `AtmosphericTimeSystem.java` (`0.0 = Noon, 0.25 = Sunset`), `sky_fragment.glsl`, and `WorldSaveManager.java` (`6000 = Mid-Morning/Noon`).
3. **Night underwater fog channel typo ([AtmosphericTimeSystem.java](../engine/src/com/mcjournal/client/AtmosphericTimeSystem.java#L111)):** Green channel multiplies `UNDERWATER_NIGHT_FOG_COLOR.z` (`0.100f`) instead of `.y` (`0.025f`).
4. **First-person hand shader & night lighting ([hand_fragment.glsl](../engine/resources/shaders/hand_fragment.glsl), [GameRenderer.java](../engine/src/com/mcjournal/client/GameRenderer.java#L172)):** Hand shader lacks exposure, tone mapping, and gamma correction (linear output directly to sRGB display), and receives the unflipped `sunDir` at night (lit from below).
5. **Mislabelled "Half-Lambert" diffuse ([chunk_fragment.glsl](../engine/resources/shaders/chunk_fragment.glsl#L57)):** Comment claims Half-Lambert, but code runs clamped Lambert (`clamp(dot(norm, lightDir), 0.0, 1.0)`), producing harsh dark unlit faces when facing away from low sun.
6. **Dropped plant items skip alpha cutout ([GameRenderer.java](../engine/src/com/mcjournal/client/GameRenderer.java#L153)):** `ItemEntityManager.render(...)` executes while `uIsCutout = 0`, so transparent texels on dropped flowers/tall grass are not discarded.
7. **Unused `fogMode` & `FOG_START`/`FOG_END` ([GameSettings.java](../engine/src/com/mcjournal/client/GameSettings.java#L26), [GameRenderer.java](../engine/src/com/mcjournal/client/GameRenderer.java#L103-L104)):** `options.json`'s `fogMode` (`Fancy`/`Fast`/`OFF`) and `RenderingConfig.FOG_START`/`FOG_END` are never read by `GameRenderer`.
8. **Camera far plane clips high render distances ([Camera.java](../engine/src/com/mcjournal/client/Camera.java#L13)):** `far = 350.0f`, shorter than `renderDistance = 24` (`384` blocks) and `curFogEnd = 376` blocks.
9. **Render-state hygiene ([SkyRenderer.java](../engine/src/com/mcjournal/client/SkyRenderer.java#L102), [ChunkRenderer.java](../engine/src/com/mcjournal/client/ChunkRenderer.java#L276)):** `SkyRenderer` resets `glDepthFunc(GL_LESS)` instead of restoring `Window.init()`'s `GL_LEQUAL`; `ChunkRenderer.renderWater()` never disables `GL_BLEND` afterward, leaving blending active for subsequent solid frames.
10. **No debug-mode reset hotkey ([DebugController.java](../engine/src/com/mcjournal/client/DebugController.java#L42-L50)):** Once `F4–F12` sets a debug mode, there is no key to return to `DEBUG_MODE_NORMAL (0)`.
11. **Per-frame temp allocations:** `AtmosphericTimeSystem.update()` allocates `6` `Vector3f`s every frame; `GameRenderer.render()` allocates `new Vector3f(sunDir).negate()` at night.
12. **Water `yOffset` on all faces & duplicate foliage faces ([ChunkMeshBuilder.java](../engine/src/com/mcjournal/ChunkMeshBuilder.java#L259,L340-L353)):** Water applies `yOffset = -0.1f` to vertical sides/bottoms too (leaving tiny gaps); cross-foliage manually emits both front and back faces even though `renderCutout()` already disables `GL_CULL_FACE` (2× unnecessary triangles).

---

## 4. Visual Gap Analysis

| System | Current implementation | Visual limitation | Proposed improvement |
| :--- | :--- | :--- | :--- |
| **Lighting** | Clamped Lambert diffuse + hemisphere sky/ground ambient + dynamic day/sunset/night color palettes + auto-exposure (`chunk_fragment.glsl`, `AtmosphericTimeSystem.java`). No block/sky voxel lightmap. | Harsh dark shadow faces; caves/overhangs receive full open-sky ambient and sunlight; hand viewmodel missing tone mapping/gamma and night sun flip; time-of-day phase offset makes default spawn start at horizon sunrise. | Wrap/soft Half-Lambert diffuse with warm-sun/cool-shadow tinting; fix time-of-day phase & hand shader parity; add lightweight column sky-occlusion factor (skylight attenuation in caves/overhangs without rewriting chunk format); optional subtle warm rim/horizon wrap. |
| **Shadows** | None (no shadow map FBO, no depth pass). Only `NdotL` and corner AO differentiate lit vs shadowed faces. | No cast shadows from hills, cliffs, trees, or overhangs — scenes feel flat and ungrounded, especially at golden hour. | Single stylized directional PCF soft shadow map (`1024`–`2048` depth FBO following snapped camera frustum, updated on camera/sun movement, solid+cutout casters, warm/cool tinted shadow fill, toggleable in `GameSettings`). |
| **Ambient occlusion** | 4-level Minecraft-style corner AO on solid greedy quads (`AO_CURVE = [1.0, 0.78, 0.58, 0.42]`, diagonal flip). Leaves excluded from `isAOSolid`. | `uAoMinClamp = 0.60` compresses effective AO to `[0.768, 1.000]` (barely 23% darkening — almost invisible contact depth). Leaves and cross-foliage hardcode `1.0` AO; water ignores AO under overhangs. | Retune `AO_MIN_CLAMP` (e.g., `0.38–0.45`) with subtle warm/cool AO tint so block creases ground naturally; add base-to-tip darkening on cross-foliage and canopy interior shading on leaf blocks; allow partial AO on water under overhangs. |
| **Materials** | 25 procedural `64×64` pixel-art tiles in `512×512` `GL_SRGB8_ALPHA8` atlas, nearest mag / `NEAREST_MIPMAP_LINEAR` min, 8× anisotropy. Optional `MaterialAtlasLoader` exists on unmerged Phase 2 branch. | Uniform repeating tiles across large greedy surfaces (visible grid tiling on plains/stone cliffs); some colors slightly flat or overly noisy under lighting. | Harmonize palette saturation/contrast toward cohesive warm adventure tones; add subtle world-space low-frequency tint/value variation in `chunk_fragment.glsl` (zero extra atlas memory or vertex bytes) to break up repetition; merge Phase 2 `MaterialAtlasLoader` cleanly when ready for optional Material Maker assets. |
| **Sky** | `SkyRenderer` cube dome with 2-color `pow(h, 0.65)` gradient, hash stars at night, square sun/moon disc, exponential corona. | Tone-mapping mismatch creates horizon seam against chunk fog; **no clouds**; flat zenith-to-horizon transition without Rayleigh/Mie scattering band at sunrise/sunset. | Match sky exposure + extended Reinhard + gamma verbatim to `chunk_fragment.glsl`; add smooth horizon scattering + golden-hour azimuth glow; add drifting stylized layered cloud plane (or crisp translucent voxel-layer clouds) with sun-lit tops and shaded undersides. |
| **Fog** | Linear `smoothstep(uFogStart, uFogEnd, vFogDist)` using flat `horizonColor`; underwater exponential-style blue tint; `GameSettings.fogMode` ignored; `Camera.far = 350`. | Flat fog washes out silhouettes uniformly and mismatches un-tonemapped sky; no directional sun haze (aerial perspective); no gentle valley/low-altitude mist; high render distances clip at `350` blocks. | Wire `GameSettings.fogMode` and raise `Camera.far` dynamically above `fogEnd`; match tonemapped sky horizon; add soft exponential aerial perspective with subtle directional sun in-scattering and gentle low-altitude valley mist. |
| **Water** | Un-merged per-block quads (`yOffset = -0.1f` on all faces), Beer-Lambert absorption from baked column depth (`1..16`), 3-stop cyan/cobalt/sapphire gradient, binary shoreline flag, 2-sine normal, Schlick Fresnel reflecting sky ambient, sun specular. | Single-color sky reflection (no sun-side sheen or clouds), no shoreline foam, no underwater caustics on sand/gravel, binary shoreline edge looks blocky, `yOffset` creates tiny side/bottom gaps, unshaded under overhangs. | Apply `yOffset` to top faces only; multi-wave world-space normal (layered rotated sine/hash waves); soft shoreline foam driven by smooth depth/shoreline gradient; subtle animated caustics projected onto shallow underwater ground; richer sky-gradient + cloud + sun reflection approximation; subtle wave crest shimmer. |
| **Foliage** | Cross-quads for `tall_grass`, `poppy`, `dandelion` (with XZ jitter, upward normal, `1.0` color, doubled front+back geometry) and cutout leaf cubes (`alpha < 0.5` discard, `1.0` color). | Static/frozen world (no wind sway); cross-foliage has no root darkening or translucent backlighting; leaves look uniformly bright inside canopies and have flat shading; dropped plant items skip cutout discard. | Fix cutout discard for dropped plant items; drop redundant back-face cross-quad geometry (2× triangle savings while `GL_CULL_FACE` is disabled); add subtle vertex-shader wind sway weighted by local height/world position; add root-to-tip darkening, canopy depth shading, and warm sun-direction subsurface translucency approximation. |
| **Biomes** | 5 biomes (`plains`, `forest`, `mountains`, `desert`, `ocean`) defined in `BiomeRegistry` using block swaps only (grass vs stone vs sand). | Zero biome color tinting — grass, leaves, water, fog, and sky look identical across every biome; exploring from plains to forest to mountains feels visually monotonous. | Add per-biome visual palette table (`grassTint`, `foliageTint`, `waterTint`, `fogTint`, `skyTint`, `ambientMood`) blended smoothly by `BiomeSampler` (chunk/region uniform or low-cost biome tint texture/vertex blend — no `ChunkSerializer` changes). |
| **Environmental effects** | `ParticleManager` renders only water-splash mini-cubes via flat unlit, un-fogged, un-tonemapped `particle_fragment.glsl`. | World feels empty and static during exploration; no atmospheric motion (falling leaves, dust motes, fireflies, morning mist, sun shafts); splash particles ignore lighting/fog/tone mapping. | Upgrade particle shader to support soft fog + lighting/tone mapping + optional additive glow; add gentle biome-aware ambient particles (floating pollen in plains, drifting leaves in forest, fireflies at dusk/night, alpine dust/snow motes on high peaks); optional lightweight screen-space radial sun glow / subtle bloom or vignette. |

---

## 5. Summary of Highest-Impact Opportunities & Key Risks

- **Highest immediate visual return (zero new geometry, low risk):**
  1. Bug fixes & parity pass (sky/fog tone-mapping match, time-of-day phase fix, night underwater fog typo, hand shader tone-map/gamma, `Camera.far`, `fogMode`, `GL_LEQUAL`/`GL_BLEND` hygiene, debug reset key, dropped-plant cutout).
  2. Retuned soft Half-Lambert lighting + effective AO range (`AO_MIN_CLAMP` `0.60 → ~0.40`).
  3. Stylized drifting cloud deck + Rayleigh/Mie twilight horizon scattering + aerial sun-haze fog.
- **Transformational "adventure game" leaps (medium complexity):**
  4. Soft PCF directional shadow map (single cascade, camera-snapped, optional toggle).
  5. Multi-wave water with shoreline foam, shallow caustics, and sky/cloud reflection.
  6. Biome visual tinting + wind-swaying foliage with translucency & canopy AO.
- **Primary performance risks to watch:**
  - Shadow map pass doubles opaque draw calls (mitigate with frustum culling, distance limit, `1024`/`2048` resolution, configurable Off/Low/High, and cache/snap stability).
  - Fragment shader ALU growth on integrated/laptop GPUs (keep water waves, clouds, and variation math analytical with zero extra texture lookups where possible).
  - Biome tinting or vertex wind affecting `GreedySliceMesher` merge keys (prefer shader-side world-space uniforms / small biome lookup texture over adding attributes that break greedy quad merging or widen the `52`-byte vertex!).
  - Do **not** touch `ChunkSerializer`, `RegionFile`, `VoxelSnapshot`, or PR 6 ownership contracts.
