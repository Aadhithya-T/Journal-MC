# Journal-MC — Open-Source Technology Integration Assessment (Phase 0)

Evaluation of all 10 candidate repositories against the verified codebase documented in [CURRENT_ARCHITECTURE.md](CURRENT_ARCHITECTURE.md). No integration code is introduced in Phase 0.

---

## Summary Decision Matrix

| # | Repository | Role | License | Java 21 / LWJGL 3.3.3 | Complexity | Verdict |
| :-: | :--- | :--- | :--- | :--- | :---: | :--- |
| 1 | [FastNoise Lite](https://github.com/Auburn/FastNoiseLite) | Noise generation | MIT | Pure Java single file (zero deps) | Low | **JUSTIFIED — Phase 1 (opt-in behind abstraction)** |
| 2 | [Material Maker](https://github.com/RodZill4/material-maker) | Offline asset authoring | MIT | External tool (PNG export; no runtime dep) | Low | **JUSTIFIED — Phase 2 (albedo-only workflow)** |
| 3 | [meshoptimizer](https://github.com/zeux/meshoptimizer) | Mesh optimization | MIT / BSD-3 (LWJGL) | `org.lwjgl:lwjgl-meshoptimizer:3.3.3` (native binding) | Low–Med | **EVALUATE ONLY — Phase 3 (expect defer/reject for voxels)** |
| 4 | [Effekseer](https://github.com/effekseer/Effekseer) | Particle VFX | MIT | C++ native (JNI bridge required) | High | **NOT JUSTIFIED NOW — Phase 4 research** |
| 5 | [Jolt Physics](https://github.com/jrouwe/JoltPhysics) | Rigid-body physics | MIT | C++ native (JNI bridge required) | High | **NOT JUSTIFIED NOW — Phase 4 research** |
| 6 | [Recast Navigation](https://github.com/recastnavigation/recastnavigation) | Navmesh / pathing | zlib | C++ native (or third-party Java port) | High | **NOT JUSTIFIED NOW — Phase 4 research** |
| 7 | [ozz-animation](https://github.com/guillaumeblanc/ozz-animation) | Skeletal animation | MIT | C++ native (JNI bridge required) | High | **NOT JUSTIFIED NOW — Phase 4 research** |
| 8 | [Voxel Tools](https://github.com/Zylann/godot_voxel) | Reference voxel engine | MIT | C++ Godot module (ideas only) | N/A | **CONCEPT STUDY ONLY — Phase 4** |
| 9 | [Terrain3D](https://github.com/TokisanGames/Terrain3D) | Reference terrain system | MIT | C++ Godot plugin (ideas only) | N/A | **CONCEPT STUDY ONLY — Phase 4** |
| 10 | [Wicked Engine](https://github.com/turanszkij/WickedEngine) | Reference 3D engine | MIT | C++ engine (ideas only) | N/A | **CONCEPT STUDY ONLY — Phase 4** |

---

## Primary Candidates

### 1. FastNoise Lite (`Auburn/FastNoiseLite`)
- **What already exists:** Custom [SimplexNoise.java](engine/src/com/mcjournal/SimplexNoise.java) (`183` lines) instantiated in exactly two classes: [TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java) (`6` instances) and [ClimateSampler.java](engine/src/com/mcjournal/world/biome/ClimateSampler.java) (`6` instances).
- **What it can improve:** Adds OpenSimplex2/2S, Perlin, Value, Cellular, built-in FBm/Ridged/PingPong fractals, and domain warping for richer terrain, mountain ridges, caves, and climate variation — plus potentially faster float-based noise sampling.
- **What would need modification:** Add a minimal `NoiseGenerator` interface, `SimplexNoiseGenerator` adapter (default), vendored `FastNoiseLite.java`, `FastNoiseLiteGenerator` adapter, and `NoiseConfig`. Swap field types in `TerrainGenerator` and `ClimateSampler` while keeping existing constructors defaulting to `SIMPLEX`.
- **Java compatibility:** Official single-file Java implementation (`FastNoiseLite.java`), zero external dependencies, compatible with Java 21.
- **Licensing:** MIT License — permissive; retain copyright notice header in vendored file.
- **Integration complexity:** **Low.** Only 2 consumer classes; zero impact on persistence, meshing, rendering, or concurrency.
- **Potential regressions:**
  - Changing the default noise would break seed determinism and chunk continuity for existing `generationVersion = 1` worlds. **Mitigation:** keep `SIMPLEX` as default; `FAST_NOISE_LITE` is strictly opt-in.
  - Float vs double precision differences at extreme coordinates — negligible on finite `2500×2500` worlds, but still verified in tests.
  - Potential range differences outside `[-1, 1]` for certain fractal modes. **Mitigation:** clamp/verify in tests (especially `ClimateSampler`).
- **Expected benefits:** Cleaner noise abstraction, configurable terrain/climate/cave generation options, domain warping capability, and benchmarkable CPU speed comparison against `SimplexNoise`.
- **Justification:** **YES (Phase 1).** Lowest-risk, pure-Java integration with immediate architectural and procedural-generation upside.

---

### 2. Material Maker (`RodZill4/material-maker`)
- **What already exists:** 100% procedural `64×64` pixel-art tiles in [ProceduralTextureGenerator.java](engine/src/com/mcjournal/client/ProceduralTextureGenerator.java) uploaded into a single `8×8` (`512×512`) `GL_SRGB8_ALPHA8` atlas by [TextureAtlas.java](engine/src/com/mcjournal/client/TextureAtlas.java). [chunk_fragment.glsl](engine/resources/shaders/chunk_fragment.glsl) samples only one albedo `sampler2D uAtlas`. No PNG loader is wired up yet, though `org.lwjgl:lwjgl-stb` is already a dependency.
- **Local tool check (Phase 0):** Material Maker is **not installed locally** on this machine (checked `PATH`, `Program Files`, `Program Files (x86)`, `LOCALAPPDATA`, `Downloads`, `Desktop`, `C:\Tools`).
- **What it can improve:** Enables repeatable offline authoring of tileable textures with richer surface detail, consistent shading/wear, and export presets for future material upgrades.
- **What would need modification:** Keep scope strictly to **albedo** initially:
  - Add an optional `MaterialAtlasLoader` helper using existing `org.lwjgl.stb.STBImage` to load RGBA PNG tile overrides per atlas slot, falling back to `ProceduralTextureGenerator` when absent.
  - Document manual Material Maker export presets & slot mapping (`0` Grass Top, `1` Grass Side, `2` Dirt, `3` Stone, `7/8` Oak Log).
  - Store exported representative PNG fixtures (and optional reference PBR maps documented for compatibility analysis only — not loaded by default shader).
  - No shader, VBO, or `ProceduralTextureGenerator` replacement.
- **Java compatibility:** Not a runtime library; exported PNG files are loaded via already-present `lwjgl-stb`.
- **Licensing:** MIT License — generated textures/materials may be used freely.
- **Integration complexity:** **Low.** Zero new Gradle dependencies; procedural atlas remains default so `StoneAndCobblestoneRedesignTest` and `TreeFoliageAndNewTreesTest` stay intact.
- **Potential regressions:**
  - Unintended visual style drift if procedural tiles are overwritten globally. **Mitigation:** opt-in override loading; default behavior unchanged.
  - Atlas bleed or UV mismatch if PNG dimensions differ from `TILE_SIZE` (`64×64`). **Mitigation:** validate exact dimensions & RGBA format in loader and tests.
- **Expected benefits:** Repeatable material-authoring pipeline and concrete compatibility report for future PBR expansion (normal, roughness, metallic, emission) without premature renderer churn.
- **Justification:** **YES (Phase 2, albedo-only scope).**

---

### 3. meshoptimizer (`zeux/meshoptimizer`)
- **What already exists:**
  - Dynamic voxel chunk meshes built by [GreedySliceMesher.java](engine/src/com/mcjournal/GreedySliceMesher.java) and [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java) using 52-byte interleaved vertices and `int[]` indices.
  - **Every quad emits 4 unique vertices and 6 indices** — virtually zero vertex sharing across quads due to per-corner AO and atlas UVs.
  - **No imported static 3D model loader** (`.obj`/`.gltf`/Assimp) exists in Journal-MC today.
  - PR 6 baseline already identified a much larger guaranteed mesh memory waste: `1.30 MiB` (`57.4%` of chunk mesh bytes) in retained legacy unindexed arrays.
- **What it can improve:** Vertex cache optimization (ACMR/ATVR), overdraw reduction, vertex fetch optimization, static mesh simplification, and vertex/index compression — primarily effective on **indexed triangle meshes with shared vertices** (imported models/props).
- **What would need modification:** For evaluation only (Phase 3), add `org.lwjgl:lwjgl-meshoptimizer:3.3.3` temporarily on an isolated branch (`eval/phase3-meshoptimizer`) and benchmark both real chunk `MeshData` and synthetic static indexed meshes. Do **not** alter `ChunkMeshBuilder` or production dependencies unless benchmarks show meaningful gains.
- **Java compatibility:** Official LWJGL `3.3.3` bindings already exist in the current `lwjgl-bom` (`org.lwjgl:lwjgl-meshoptimizer:3.3.3`) — no hand-written JNI needed, though it adds platform-specific native binaries (`windows`/`linux`/`macos`).
- **Licensing:** Core C++ library is MIT; LWJGL binding wrapper is BSD 3-Clause.
- **Integration complexity:** **Low–Medium** (small API surface via LWJGL, but adds cross-platform native distribution weight and off-heap `ByteBuffer` marshalling cost).
- **Potential regressions:**
  - Simplifying dynamic voxel chunk meshes breaks grid alignment, AO corners, and watertightness across chunk seams.
  - Per-chunk CPU optimization adds latency to the already-contended `ChunkWorker` meshing path (`15.7–16.9 ms` exec, `124–217 ms` e2e).
- **Expected benefits:** Potentially valuable **only if/when** Journal-MC introduces a static 3D prop/landmark model loader. Likely negligible on current disjoint-quad greedy voxel meshes.
- **Justification:** **EVALUATE ONLY (Phase 3).** Authorized as a temporary isolated dependency solely to produce hard benchmark evidence before deciding to retain or reject.

---

## Secondary Candidates (Phase 4 — Research Only, No Code Integration)

| Candidate | Existing Equivalent in Journal-MC | Why Deferred / Rejected for Integration Today | What to Research in Phase 4 |
| :--- | :--- | :--- | :--- |
| **4. Effekseer** (MIT) | Lightweight [ParticleManager.java](engine/src/com/mcjournal/client/ParticleManager.java) | C++ native runtime requiring custom JNI + OpenGL 3.3 backend bridge; heavy relative to current peaceful voxel journaling scope | Portal/environmental effect authoring patterns and whether pure-Java particle enhancements suffice |
| **5. Jolt Physics** (MIT) | Fixed-step 20 TPS [PhysicsSystem.java](engine/src/com/mcjournal/physics/PhysicsSystem.java) + AABB `CollisionDetector` | C++ native library with significant JNI & voxel-collider sync cost; no rigid-body gameplay requirement exists today | Broad-phase/collision-layer patterns if dynamic props are ever added |
| **6. Recast Navigation** (zlib) | None (no AI/NPC entities yet) | C++ native (or third-party Java port like `recast4j`); no consumer subsystem exists yet | Tiled navmesh invalidation for dynamic voxel chunks when NPCs/wildlife enter scope |
| **7. ozz-animation** (MIT) | None (no skeletal models yet) | C++ native; voxel entities currently use simple procedural transforms | Runtime blending/pose-compression concepts if rigged entities are later introduced |
| **8. Voxel Tools (`godot_voxel`)** (MIT) | Custom `ChunkManager` / `ChunkNeighborhood` / `GreedySliceMesher` | Tightly coupled to Godot C++ APIs; cannot/should not be embedded | Chunk streaming priorities, LOD/transvoxel strategies, compressed palette storage |
| **9. Terrain3D** (MIT) | Finite voxel terrain (`2500×2500`) | Heightmap clipmap plugin for Godot; incompatible with caves/overhangs/editable voxels | Distant-horizon LOD representation and GPU foliage instancing ideas |
| **10. Wicked Engine** (MIT) | `GameRenderer` / `ChunkRenderer` / `ChunkUploadQueue` | Full C++ engine; must not replace custom engine | Deferred GPU resource deletion, frame staging buffers, and minimal ECS patterns |

---

## Non-Integration Priorities Observed (Keep Separate — Rule 13)

From PR 6's [PERFORMANCE_BASELINE.md](PERFORMANCE_BASELINE.md), the largest measurable engine bottlenecks today are **internal**, not missing third-party libraries:
1. `ChunkSerializer.serialize()` CPU time (`23.8 ms` avg isolated).
2. Retained legacy unindexed arrays in `MeshData` (`1.30 MiB` = `57.4%` of mesh bytes).
3. Stale mesh rebuild churn (`37%–40%` discarded; e2e latency ~10× exec time).
4. `RegionFile` fsync barriers (`9.41 ms` sync vs `0.055 ms` nosync).

These should be addressed in dedicated future optimization PRs, never mixed into Phases 1–4.
