# Phase 2.5 — M7 Audit: Biome Atmosphere & Sky-Visibility Lighting

- **Date:** 2026-12-27
- **Branch:** `main` (HEAD `338c65c`, ahead 3 commits from `origin/main`)
- **Working Tree:** Clean prior to M7
- **Scope:** Gate 0 architecture audit before any M7 code changes

---

## 1. Current Biome Architecture

Biomes live under `engine/src/com/mcjournal/world/biome/` and are intentionally rendering-independent:

- **`Biome.java`:** Immutable definition holding `id`, `displayName`, climate targets (`targetTemperature`, `targetMoisture`, `targetContinentalness`), terrain shape (`baseHeight`, `heightVariation`, `roughness`), block palette (`surfaceBlock`, `subsurfaceBlock`, `deepBlock`, `underwaterBlock`), `waterLevel`, `treeDensity`, and `foliageDensity`.
- **`BiomeRegistry.java`:** Thread-safe registry capped at `MAX_BIOMES = 10` with a required fallback `defaultBiome`. `createDefaultRegistry()` registers **5 biomes**:
  1. `plains` (*Lush Plains*, default) — climate `(0.2, 0.1, 0.2)`, grass/dirt/stone/sand, `treeDensity=0.12`, `foliageDensity=0.35`.
  2. `forest` (*Oak & Birch Forest*) — climate `(0.1, 0.6, 0.3)`, grass/dirt/stone/dirt, `treeDensity=0.65`, `foliageDensity=0.40`.
  3. `mountains` (*Craggy Mountains*) — climate `(-0.3, -0.1, 0.7)`, stone/stone/stone/cobblestone, `treeDensity=0.04`, `foliageDensity=0.08`.
  4. `desert` (*Arid Dunes*) — climate `(0.8, -0.8, 0.3)`, sand/sand/stone/sand, `treeDensity=0.0`, `foliageDensity=0.0`.
  5. `ocean` (*Coastal Ocean*) — climate `(0.0, 0.4, -0.6)`, sand/dirt/stone/sand, `treeDensity=0.0`, `foliageDensity=0.0`.
- **`ClimateSampler.java`:** Deterministic thread-safe sampler returning `ClimateParameters(temperature, moisture, continentalness)` strictly in `[-1.0, 1.0]` using 6 2D `NoiseGenerator` octaves (`0.0012..0.0060` frequency, ~550–800 block macro zones).
- **`BiomeSampler.java`:**
  - `getBiome(wx, wz)` picks the nearest biome by squared Euclidean distance in 3D climate space.
  - `sampleBlendedParams(wx, wz)` computes continuous inverse-distance weighting (`w = 1 / (distSq + EPSILON)^2`, `EPSILON = 0.001`) across all registered biomes for smooth terrain height transitions.

### How Biome Data Currently Reaches Terrain, Chunks & Rendering
- `TerrainGenerator` calls `biomeSampler.getBiome(wx, wz)` (plus `modifierPipeline.applyBiomeModifiers(...)`) for block palette selection, tree species (`pickTreeType`), and vegetation scatter.
- `WorldSession.tick()` polls `biomeSampler.getBiome(curBx, curBz)` when the player crosses a block coordinate and emits `BiomeEnteredEvent` (used by HUD/context only).
- **Zero biome data currently reaches `Chunk`, `VoxelSnapshot`, `ChunkMeshBuilder`, `GameRenderer`, or any GLSL shader.**

---

## 2. Existing Rendering Data Flow (M0–M6)

- **Vertex Format (`EngineConstants.BYTES_PER_VERTEX = 52`, 13 floats):**
  - `loc 0`: `aPos` (`vec3`) — world position
  - `loc 1`: `aUV` (`vec4`) — `(localU, localV, tileBaseU, tileBaseV)`
  - `loc 2`: `aColor` (`vec3`) — channel-dependent payload:
    - **Solid (`GreedySliceMesher.emitQuad`):** `(ao, ao, ao)` — `g` and `b` are exact duplicates of `r` (`AO_CURVE = [1.0, 0.78, 0.58, 0.42]`).
    - **Cutout foliage (`ChunkMeshBuilder.buildLeafBlock` / `addFoliageQuad`):** `(ao, foliageTypeCode, windWeight)` where `foliageTypeCode` is 6 discrete values (`0.15, 0.35, 0.55, 0.75, 0.90, 1.00`).
    - **Water (`ChunkMeshBuilder.buildWaterBlock`):** `(depth/8.0, shorelineFactor, waterCornerAO)` and `aUV.zw = (0, 0)` (unused on water!).
  - `loc 3`: `aNormal` (`vec3`) — unit face normal
- **Texture Units in `GameRenderer`:**
  - Unit `0`: `uAtlas` (`GL_SRGB8_ALPHA8`, 512×512, 8×8 grid of 64×64 tiles).
  - Unit `1`: `uShadowMap` (`sampler2DShadow`, M6 directional depth FBO, `GL_DEPTH_COMPONENT24`).
- **M3 Material Variation (`chunk_fragment.glsl`):** Analytical sine macro/mid value drift (`±9.5%`), vertical cliff strata (`±9%`), mineral warmth drift, and lush grass shift keyed by `greenMask = smoothstep(0.01, 0.055, linearAlbedo.g - linearAlbedo.r * 1.15)`.
- **M4 Water (`chunk_fragment.glsl`):** 3-octave domain-warped anti-aliased wave normals, 4-stop Beer-Lambert depth gradient (`uWaterEdgeColor`, `uM4WaterShallowColor`, `uM4WaterMidColor`, `uM4WaterDeepColor`), animated shoreline foam, analytical sky/cloud Fresnel reflection, and dual-lobe specular glint. Underwater mode preserves separate aquatic fog and underside Snell glow.
- **M5 Foliage (`chunk_vertex.glsl`, `shadow_vertex.glsl`, `chunk_fragment.glsl`):** Analytical wind sway driven by `aColor.g` (species) and `aColor.b` (rigidity/root weight), symmetric 2×2×2 canopy AO, root-to-tip grass AO, and backlit subsurface translucency modulated by M6 `shadowVis`.
- **M6 Directional Shadows (`ShadowMapRenderer.java`):** Texel-snapped `2048×2048` orthographic sun depth map (`m6ShadowDistance = 72.0`, `144×144` block coverage), 3×3 hardware PCF, strict `rawSunDir.y` fade (`0.02..0.14` -> night skips depth pass). Shadows attenuate **direct sunlight only**; `ambientIllum` remains untouched.
- **Sky, Fog, Ambient & Day/Night (`AtmosphericTimeSystem.java`, `SkyRenderer.java`, `sky_fragment.glsl`, `chunk_fragment.glsl`):**
  - Authoritative `WorldClock` ticks: `0` dawn, `6000` noon, `12000` dusk/sunset, `18000` midnight.
  - `chunk_fragment.glsl` and `sky_fragment.glsl` share identical exposure (`RenderingConfig.exposure`), extended Reinhard tone mapping (`W = 1.8`), and sRGB gamma (`1 / 2.2`) so `uFogColor == uHorizonColor` produces zero horizon seam.
  - `uIsUnderwater` overrides sky/fog colors with `underwaterFogColor`.
- **Dropped Items (`ItemEntityManager.java`):** Uses `chunkShader` with `uIsCutout = 1, uIsFoliage = 0, uIsWater = 0` and writes `aColor = (1, 1, 1)`.
- **Visual Capture Harness (`VisualCaptureHarness.java`):** Offscreen GLFW 3.3 Core `1280×720`, seed `20261223`, `RD=12`, `FOV=70°`, `CHUNK_LOAD_RADIUS=8`, `fixedAnimationTime=0.0`, `10` warmup + `25 × benchRuns` timed frames with `glFinish()`. Baseline M6 captures exist under `docs/screenshots/phase2.5/m6_canonical/` and `docs/screenshots/phase2.5/m6_suite/`.

---

## 3. Existing Sky-Visibility Information

**None.** Repository search across `engine/src/` confirms there is no stored skylight, sky-visibility array, opaque heightmap cache, or cave-occlusion factor anywhere in `Chunk`, `VoxelSnapshot`, `ChunkNeighborhood`, `TerrainGenerator`, or shaders.

Consequence:
- Open-air shadows inside M6's 144×144 block cascade receive cool sky ambient (desirable).
- Deep caves and enclosed overhangs receive **100% full open-sky `ambientIllum`** — and deep caves beyond `m6ShadowDistance` (72 blocks) also receive **100% unshadowed direct sunlight**.

---

## 4. Existing Test Constraints Discovered

- `MutationAndGpuPipelineTest.testDirtyChunkBoundaryTracking()` asserts that `DirtyChunkSet.markBlockModified(5, 64, 5)` marks **only** chunk `(0, 0)` dirty. Therefore **`DirtyChunkSet.markBlockModified` must not be widened.**
- `MutationAndGpuPipelineTest.testChunkManagerBatchedMutation()` modifies `(2..6, 64, 2..5)` with only `(0, 0)` loaded and asserts `dirtyChunks.size() == 1`. Therefore neighbor sky-light dirty marking in `ChunkManager` must only mark **already-loaded** neighbor chunks (`chunks.containsKey(neighborPos)`).
- `ChunkMeshingTest.testAmbientOcclusionFidelity()` inspects `mesh.solidColors[i]` (the `r` channel only) for AO `< 0.9` and `>= 0.99`.
- `ChunkMeshingTest.testGreedyMeshingVertexReduction()` asserts a flat 16×16 stone slab generates `< 100` quads. With uniform sky visibility (`15`), merge count stays unchanged.
- `StoneAndCobblestoneRedesignTest` validates procedural stone/cobblestone pixel values, so `ProceduralTextureGenerator` should remain untouched.

---

## 5. Proposed Implementation (Zero Vertex-Layout Change)

### Workstream A — Biome Atmosphere & Spatial Tinting
1. **`BiomeVisualPalette.java` (new, `com.mcjournal.client`):**
   - Sidecar palette mapping biome IDs (`plains`, `forest`, `mountains`, `desert`, `ocean`) to subtle, M3-harmonious linear multipliers: `grassTint`, `foliageTint`, `waterTint`, `fogTint`, `skyTint`, and `horizonWarmTint`.
   - Unknown/custom biome IDs fall back gracefully to neutral `(1, 1, 1)` (preserving M3/M6 visuals verbatim).
   - Provides `sampleBlendedPalette(BiomeSampler, wx, wz)` reusing `BiomeSampler`'s `ClimateSampler` and `BiomeRegistry` with a softer climate-space falloff (`EPSILON = 0.045`) for smooth, natural environmental transitions across biome borders.
2. **`BiomeTintMap.java` (new, `com.mcjournal.client`):**
   - Camera-centered `64 × 64` `GL_TEXTURE_2D_ARRAY` with 3 `GL_RGBA8` layers (`GL_LINEAR`, `GL_CLAMP_TO_EDGE`, `8` blocks/texel -> `512 × 512` world coverage, **48 KB total VRAM**), bound to **texture unit `2`**.
   - Layer `0`: `grassTint` (`encoded = clamp(c - 0.5, 0, 1)`, decoded `rgb + 0.5` -> `±0.004` precision).
   - Layer `1`: `foliageTint` (same encoding).
   - Layer `2`: `waterTint` (same encoding).
   - Only updates when the camera moves into a new 16-block chunk cell (sliding shift copies existing texels and recomputes only the newly exposed border strip — typically 64 climate samples, ~0.02 ms amortized). Fully deterministic from `(seed, originX, originZ)`.
3. **Shader Integration (`chunk_fragment.glsl`):**
   - Samples `uBiomeTintMap` using `vWorldPos.xz` (chunk-seamless, smooth across greedy-merged quads and biome boundaries, zero vertex attributes!).
   - **Grass & foliage:** Applies `grassTint` to green pixels of solid grass top/side fringes (`greenMask`, leaving brown dirt, stone, sand, bark, gravel untouched). Applies `foliageTint` to green pixels of leaves, tall grass, and flower stems (leaving red poppy and yellow dandelion petals crisp).
   - **Water:** Gently modulates `waterBodyColor` stops with `waterTint` (keeping white seafoam, sky Fresnel reflections, and underwater fog untouched).
   - **Atmosphere & fog parity:** `GameRenderer` samples `BiomeVisualPalette` at the camera XZ position and softly modulates `zenithColor`, `midSkyColor`, `horizonColor`, `horizonWarmColor`, and `curFogColor` identically for both `SkyRenderer` and `chunkShader`, keeping zero horizon seam and full dawn/midday/sunset/night coherence.
   - Toggle: `RenderingConfig.m7BiomeAtmosphereEnabled = true`.

### Workstream B — Sky-Visibility Cave & Overhang Lighting
1. **`SkyVisibilityCalculator.java` (new, `com.mcjournal`):**
   - Pure snapshot-derived lighting computed once per chunk mesh build inside worker threads from the existing 3×3 immutable `ChunkNeighborhood` (`stateArrays[3][3]`). **Zero extra memory on `Chunk`, zero save-format change, zero concurrency races, zero per-frame CPU recalculation.**
   - Uses a `ThreadLocal` reusable scratch buffer covering `[-8..23]` XZ (`32 × 32`, `PAD = 8`) and `[0..topSolidY]`.
   - Caches a small `byte[]` state-opacity table per `BlockStateRegistry` size (`0=air/plant`, `1=water (-1 vertical)`, `2=leaves (-2 vertical)`, `3=opaque solid (blocks vertical)`).
   - Pass 1 (Column skylight): Scans downward from `topSolidY` per column with `colLight = 15`.
   - Pass 2 (Bounded 3D BFS scatter): Propagates horizontally/vertically across transparent voxels with `-2` per Manhattan step. Maximum non-zero reach is `7` blocks (`15 - 2*7 = 1`), strictly inside `PAD = 8`, guaranteeing **bit-for-bit identical sky visibility on shared chunk boundaries and corners** when neighboring chunks are loaded.
   - Pass 3 (Corner smoothing): Averages `skyLight` across transparent neighbors at each face corner (`0..15` quantized).
   - Exposes `affectsSkyLight(oldState, newState)` so `ChunkManager.setBlockStateAt` and `applyModifiedWorldBlockStates` mark already-loaded neighbor chunks (cardinal + diagonal) dirty whenever opacity changes within `PAD = 8` blocks of a border.
2. **Packing Inside Existing 52-Byte Vertex Layout:**
   - **Solid (`GreedySliceMesher`):** Uses unused bits `26..41` of `long key` (`4` bits × `4` corners = `16` bits; `42/64` bits used) to pack quantized corner sky visibility (`0..15`). Emits `(ao, skyVis, ao)` into `aColor` (`r` = AO, `g` = `skyVis`, `b` = AO). Uniform open terrain (`15`) and deep caves (`0`) incur **zero extra greedy quad splits**.
   - **Cutout foliage (`ChunkMeshBuilder`):** Packs `speciesIdx * 2.0f + clamp(skyVis, 0.0f, 1.0f)` into `aColor.g` (float32 unnormalized attribute, `±0.5` margin per species — zero interpolation error since `speciesIdx` is constant per quad). Decoded identically in `chunk_vertex.glsl`, `shadow_vertex.glsl`, and `chunk_fragment.glsl`.
   - **Water (`ChunkMeshBuilder`):** Writes `skyVis` (`0.0..1.0`) directly into unused `aUV.z` (`vTileBase.x`), avoiding any float-packing discontinuity across water corners where `waterAO` varies. Guards the atlas sample path in `chunk_fragment.glsl` with `uIsWater == 0`.
   - **Dropped items (`ItemEntityManager`):** Already writes `aColor = (1, 1, 1)`, so items stay naturally `skyVis = 1.0`.
3. **Shader Integration (`chunk_fragment.glsl`):**
   - Reduces `uSkyAmbientColor` substantially (`mix(m7CaveSkyAmbientFloor, 1.0, skyCurve)`) and `uGroundAmbientColor` softly (`mix(m7CaveGroundAmbientFloor, 1.0, skyCurve)`) where `skyCurve = pow(skyVis, 1.15)`.
   - Smoothly fades direct sunlight with `smoothstep(0.0, 0.28, skyVis)` so fully enclosed caves outside M6's 72-block shadow cascade never leak sunlight, while exposed terrain (`skyVis=1.0`) and cave mouths (`skyVis>=0.28`) keep 100% unmodified direct sun and M6 shadows.
   - Attenuates water sky reflection and foam direct light when `waterSkyVis < 1.0` so underground water pools sit naturally inside dark caves while open oceans/rivers remain untouched.
   - Toggle: `RenderingConfig.m7SkyVisibilityEnabled = true`.

---

## 6. Files to Add & Modify

**Add:**
- `engine/src/com/mcjournal/SkyVisibilityCalculator.java`
- `engine/src/com/mcjournal/client/BiomeVisualPalette.java`
- `engine/src/com/mcjournal/client/BiomeTintMap.java`
- `engine/src/com/mcjournal/test/BiomeAndSkyVisibilityTest.java`
- `docs/PHASE2_5_M7_AUDIT.md` (this document)
- `docs/PHASE2_5_M7_REPORT.md`

**Modify:**
- `engine/src/com/mcjournal/GreedySliceMesher.java` (pack 4-bit corner sky visibility in `key`, emit `skyVis` in `aColor.g`)
- `engine/src/com/mcjournal/ChunkMeshBuilder.java` (compute `SkyVisibilityCalculator`, pass to `GreedySliceMesher`, pack foliage/water sky visibility)
- `engine/src/com/mcjournal/ChunkManager.java` (mark already-loaded neighbors within `PAD=8` dirty when sky opacity changes)
- `engine/src/com/mcjournal/client/RenderingConfig.java` (M7 feature toggles and cave floor tuning constants)
- `engine/src/com/mcjournal/client/GameRenderer.java` (own `BiomeTintMap`, blend camera biome atmosphere colors, bind unit `2`, pass M7 uniforms)
- `engine/resources/shaders/chunk_vertex.glsl` (decode `speciesIdx` from `aColor.g`)
- `engine/resources/shaders/shadow_vertex.glsl` (match `chunk_vertex.glsl` species decode verbatim)
- `engine/resources/shaders/chunk_fragment.glsl` (apply biome tints + sky-visibility ambient/cave lighting + `debugMode` solid AO fix)
- `engine/src/com/mcjournal/test/MasterTestSuite.java` (register `BiomeAndSkyVisibilityTest`)
- `engine/src/com/mcjournal/test/VisualCaptureHarness.java` (`--m7-biome`, `--m7-sky`, `--m7-suite` covering all 10 required viewpoints)

---

## 7. Performance & Compatibility Risks

| Risk | Severity | Mitigation |
| :--- | :---: | :--- |
| Sky-visibility BFS overhead during chunk meshing | Low–Med | `ThreadLocal` primitive arrays (zero alloc), `topSolidY` pruning, byte opacity LUT, and BFS only seeds boundary air voxels (nearly 0 on open plains and sealed rock). Benchmark chunk-mesh time before/after. |
| Greedy meshing split ratio regression near overhangs/trees | Low | Uniform `15` on open terrain and `0` in deep caves produces zero extra splits. Verify `ChunkMeshingTest`. |
| M6 shadow/foliage wind parity broken by `aColor.g` packing | Med | Shared `packFoliageChannel` formula matched verbatim across `ChunkMeshBuilder`, `chunk_vertex.glsl`, and `shadow_vertex.glsl`; verified by `m7_suite` forest & canopy captures. |
| Water corner interpolation discontinuity | High (if packed) | Avoided completely by placing `waterSkyVis` in unused `aUV.z` rather than packing with `waterAO` in `aColor.b`. |
| Horizon fog seam regression | Low | Atmosphere/fog tint is applied once on CPU in `GameRenderer` before passing matching `uHorizonColor`/`uFogColor` to both `SkyRenderer` and `chunkShader`. |
| `BiomeTintMap` CPU stall on movement | Low | Only recomputes when crossing a 16-block cell boundary, sliding old texels and sampling only the newly exposed strip (~64 samples). Zero per-frame work while stationary. |
| Tinting dirt, flowers, stone, or sand unintentionally | Low | `greenMask` restricts grass/foliage tint to green texels; water tint applies strictly when `uIsWater == 1`. |
| Unloaded neighbors during streaming | Low | `ChunkManager` already rebuilds cardinal neighbors on load; out-of-world returns air (`15`). |
| `m7*` disabled parity with M6 | Low | When both M7 toggles are `false`, shader skips biome tint & sets `skyVis = 1.0`, preserving M6 pixels cleanly. |
