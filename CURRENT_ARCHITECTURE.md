# Journal-MC — Current Architecture (Phase 0 Snapshot)

Snapshot verified directly against source code on branch `docs/phase0-integration-assessment` (branched from `feat/pr6-ownership-performance` at `eef1c18`). This document records **what exists today** before any open-source technology integration begins.

> See also [OWNERSHIP.md](OWNERSHIP.md) for enforced concurrency/ownership contracts and [PERFORMANCE_BASELINE.md](PERFORMANCE_BASELINE.md) for PR 6 benchmark methodology and raw measurements.

---

## 1. Runtime, Build & CI

| Area | Current Implementation | Source |
| :--- | :--- | :--- |
| **Language** | Java 21 (`sourceCompatibility`, `targetCompatibility`, `options.release = 21`, UTF-8) | [build.gradle](build.gradle) |
| **Build Tool** | Gradle `9.2.0` (`application` + `java` plugins); `package.json` scripts wrap `scripts/run-gradle.js` | [build.gradle](build.gradle), [package.json](package.json) |
| **Dependencies** | LWJGL `3.3.3` BOM (`lwjgl`, `lwjgl-glfw`, `lwjgl-opengl`, `lwjgl-stb`, `lwjgl-openal` + OS/arch-resolved natives), JOML `1.10.8`, Gson `2.11.0` from `mavenCentral()` | [build.gradle](build.gradle) |
| **Legacy Local Jars** | `engine/lib/` retains Windows-only copies of `gson-2.11.0`, `joml-1.10.8`, and `lwjgl*-3.3.3` jars (unused by Gradle) | `engine/lib/` |
| **Source Layout** | `engine/src` (Java sources), `engine/resources` (shaders, fonts) | [build.gradle](build.gradle) |
| **Graphics API** | OpenGL 3.3 Core Profile via LWJGL 3.3.3 | [ShaderProgram.java](engine/src/com/mcjournal/client/ShaderProgram.java), [chunk_vertex.glsl](engine/resources/shaders/chunk_vertex.glsl) |
| **CI Workflow** | Runs `./gradlew build headlessTest --no-daemon` and checks `printLwjglNatives` on `ubuntu-latest`, `windows-latest`, `macos-latest` | [.github/workflows/ci.yml](.github/workflows/ci.yml) |
| **Gradle Tasks** | `run`, `headlessTest` (`--headless`, default for `test`), `fullTest`, `perfBaseline`, `printLwjglNatives` | [build.gradle](build.gradle) |

---

## 2. World Dimensions, Coordinates & Bounds

| Constant | Value | Notes |
| :--- | :--- | :--- |
| World Size | `2500 × 2500 × 256` | Finite bounded world (`WorldBounds.DEFAULT`); `UNBOUNDED` also supported for tests |
| Chunk Grid | `157 × 157 = 24,649` chunks | `cx: 0..156`, `cz: 0..156`; edge chunks at `156` are partial (`4` valid blocks along the boundary axis; corner `156,156` is `4×4`) |
| Chunk Volume | `16 × 256 × 16 = 65,536` voxels | Stored as `short[65536]` (`131,072` B = `128.00 KiB`) |
| Default Spawn | `(1250, 66, 1250)` | Resolved by `SpawnLocator` with dry-ground, clearance, and AABB bounds checks |
| Sea / Base Level | `62` / `64` | `TerrainGenerator.SEA_LEVEL`, `BASE_GROUND_LEVEL` |
| Generation Version | `1` | `WorldConfiguration.DEFAULT_GENERATION_VERSION` |
| Region Size | `32 × 32 = 1,024` chunks | `EngineConstants.REGION_SIZE_CHUNKS` |

Source: [EngineConstants.java](engine/src/com/mcjournal/EngineConstants.java), [WorldConfiguration.java](engine/src/com/mcjournal/world/WorldConfiguration.java).

---

## 3. Terrain Generation, Biomes & Noise

### 3.1 Noise Implementation
- [SimplexNoise.java](engine/src/com/mcjournal/SimplexNoise.java) (`183` lines): custom 2D/3D simplex noise using `java.util.Random` permutation tables (`p[256]`, `perm[512]`, `permMod12[512]`).
- **Only two call sites exist in the entire repository:**
  1. [TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java) — 6 instances:
     - `baseNoise` (`seed`)
     - `detailNoise` (`seed + 1337L`)
     - `mountainNoise` (`seed + 9999L`)
     - `boundaryNoise` (`seed + 5555L`)
     - `caveNoise1` (`seed + 4242L`)
     - `caveNoise2` (`seed + 8484L`)
  2. [ClimateSampler.java](engine/src/com/mcjournal/world/biome/ClimateSampler.java) — 6 instances:
     - `tempBaseNoise` (`seed + 101L`), `tempDetailNoise` (`seed + 102L`)
     - `moistBaseNoise` (`seed + 201L`), `moistDetailNoise` (`seed + 202L`)
     - `contBaseNoise` (`seed + 301L`), `contDetailNoise` (`seed + 302L`)

### 3.2 Climate & Biome Pipeline
- [ClimateSampler.java](engine/src/com/mcjournal/world/biome/ClimateSampler.java): deterministic 2-octave sampling returning `ClimateParameters(temperature, moisture, continentalness)` within `[-1.0, 1.0]`.
- [Biome.java](engine/src/com/mcjournal/world/biome/Biome.java): immutable biome specification (climate targets, `baseHeight`, `heightVariation`, `roughness`, block palette, `waterLevel`, `treeDensity`, `foliageDensity`).
- [BiomeRegistry.java](engine/src/com/mcjournal/world/biome/BiomeRegistry.java): thread-safe registry enforcing `MAX_BIOMES = 10` and unique lowercase IDs.
- [BiomeSampler.java](engine/src/com/mcjournal/world/biome/BiomeSampler.java): nearest-neighbor biome selection and inverse-distance squared climate-space blending (`weight = 1 / (distSq + 0.001)^2`).

### 3.3 Terrain Synthesis Pipeline
[TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java):
1. Blended biome parameters (`baseHeight`, `variation`, `roughness`).
2. Continental (`0.012`), detail (`0.035`), and ridged mountain (`0.008`, exponent `2.2`) 2D noise.
3. Analytic river channel (`sin`/`cos` curve) with boundary damping (`edgeDist < 64`).
4. Natural world-boundary elevation shaping (`edgeDist <= 200`, Hermite smoothstep + `boundaryNoise`).
5. `TerrainModifierPipeline` height and biome hooks.
6. Final height clamp `[40, 245]`.
7. Column fill: bedrock (`Y=0..3`), 3D worm/cavern caves (`Y >= 5`), mineral veins (andesite, diorite, gravel, cobblestone), subsurface/surface/shoreline/water layering, foliage scatter, 4 tree species (`OAK`, `BIRCH`, `SPRUCE`, `DARK_OAK`), and deterministic `StructurePlacementManager` clipping.
8. Strict partial-edge isolation: invalid columns outside `maxLx`/`maxLz` remain Air (`0`).

[ChunkGenerator.java](engine/src/com/mcjournal/ChunkGenerator.java) wraps `TerrainGenerator` and `ChunkPersistence`, loads persisted chunks first when available, sanitizes out-of-bounds partial voxels, and overlays `chunkDeltas`.

---

## 4. Blocks, Materials & Texture Loading

- [BlockType.java](engine/src/com/mcjournal/block/BlockType.java): immutable block type definitions; `getTextureSlot(BlockState, int faceIndex)` maps block `legacyId`, face direction, and `Axis` orientation to a 0-based `TextureAtlas` slot index.
- [ProceduralTextureGenerator.java](engine/src/com/mcjournal/client/ProceduralTextureGenerator.java) (`1,302` lines): generates all **64×64** RGBA pixel-art tiles procedurally using deterministic integer hashes. Current populated slots include:
  - `0` Grass Top, `1` Grass Side, `2` Dirt, `3` Stone, `4` Cobblestone, `5` Sand, `6` Bedrock
  - `7` Oak Log Side, `8` Oak Log Top, `9` Oak Leaves, `11` Water, `12` Tall Grass, `13` Poppy, `14` Dandelion
  - `15` Birch Log Side, `19` Gravel, `20` Andesite, `21` Diorite, `22` Birch Leaves
  - `23` Spruce Log Side, `24` Spruce Log Top, `25` Spruce Leaves
  - `26` Dark Oak Log Side, `27` Dark Oak Log Top, `28` Dark Oak Leaves
- [TextureAtlas.java](engine/src/com/mcjournal/client/TextureAtlas.java): `8×8` grid (`512×512` `GL_SRGB8_ALPHA8`), `GL_CLAMP_TO_EDGE`, `GL_NEAREST_MIPMAP_LINEAR` / `GL_NEAREST`, 8× anisotropic filtering, UV inset epsilon `0.5 / 512.0`.
- **No external image/material loading exists today:** neither `STBImage` nor any PNG/PBR texture map loader is used anywhere in `engine/src`, despite `lwjgl-stb` already being declared in [build.gradle](build.gradle).
- **Asset tests coupled to `ProceduralTextureGenerator`:** `StoneAndCobblestoneRedesignTest` and `TreeFoliageAndNewTreesTest` directly inspect procedurally generated tile buffers.

---

## 5. Renderer, Shaders, Vertex Layout & Static Assets

### 5.1 Multi-Pass Rendering Pipeline
- [GameRenderer.java](engine/src/com/mcjournal/client/GameRenderer.java): orchestrates `SkyRenderer`, `ChunkRenderer`, `BlockSelectionRenderer`, `ParticleManager`, `FirstPersonHandRenderer`, `HudRenderer`, `GuiRenderer`, `FontRenderer`.
- [RenderingConfig.java](engine/src/com/mcjournal/client/RenderingConfig.java): centralizes gamma (`2.2`), tone-map white point (`1.8`), day/sunset/night lighting palettes, fog ranges, water optical constants (`F0 = 0.02`, `mu = 0.42`), AO min clamp (`0.60`), leaf alpha cutoff (`0.50`), and debug modes.
- [ShaderProgram.java](engine/src/com/mcjournal/client/ShaderProgram.java): loads GLSL resources from classpath first, falling back to `engine/resources/<path>`.

### 5.2 Chunk Shaders & Vertex Format
[chunk_vertex.glsl](engine/resources/shaders/chunk_vertex.glsl) & [chunk_fragment.glsl](engine/resources/shaders/chunk_fragment.glsl) (OpenGL 3.3 Core):

| Attrib Location | Name | Type | Offset (bytes) | Contents |
| :---: | :--- | :--- | :---: | :--- |
| `0` | `aPos` | `vec3` | `0` | World-space vertex position |
| `1` | `aUV` | `vec4` | `12` | `xy`: local greedy quad UV (`0..w`, `0..h`), `zw`: atlas tile base UV |
| `2` | `aColor` | `vec3` | `28` | Solid: baked vertex AO; Water: `r=depth/8`, `g=shorelineFactor` |
| `3` | `aNormal` | `vec3` | `40` | Face normal |

- **Stride:** `13 floats = 52 bytes` (`EngineConstants.BYTES_PER_VERTEX`).
- **Index buffer:** `int[]` (`GL_UNSIGNED_INT`), `GL_STATIC_DRAW`.
- **Single texture sampler:** `uniform sampler2D uAtlas` with `fract(vUV)` + `textureGrad(...)` for seam-free greedy-quad mipmapping.
- **Render passes** ([ChunkRenderer.java](engine/src/com/mcjournal/client/ChunkRenderer.java)):
  - **Solid:** back-face culled, hardware Early-Z (no `discard`).
  - **Cutout:** double-sided, binary alpha test (`alpha < 0.5`).
  - **Water:** alpha blended, `glDepthMask(false)`, Beer-Lambert absorption, 3-stop depth color gradient, Schlick Fresnel, world-space animated wave normal, sun specular.
- **Debug visualization:** `uDebugMode` supports modes `1–8` (albedo, normals, direct, ambient, AO, total light, pre-tonemap HDR, fog) and `11–13` (water albedo, depth, transmission).
- **Visibility culling:** per-frame radial distance check + 6-plane `FrustumCuller`, cached in `visibleChunks`.
- **No external 3D model loader:** no `.obj`, `.gltf`, or Assimp loader exists; [StructureTemplate.java](engine/src/com/mcjournal/world/structure/StructureTemplate.java) stores paletted voxel templates merged directly into chunks.

---

## 6. Chunk Meshing, Lifecycle & Upload Pipeline

- [GreedySliceMesher.java](engine/src/com/mcjournal/GreedySliceMesher.java): reusable `ThreadLocal` 2D slice greedy mesher (`mask[16*256]`), 4-level AO curve `[1.0, 0.78, 0.58, 0.42]`, diagonal flip to eliminate interpolation anisotropy.
- **Vertex sharing property:** Every emitted quad writes **4 unique vertices and 6 indices** (`[b, b+1, b+2, b, b+2, b+3]` or diagonal flip). There is **no inter-quad vertex sharing** across `solid`, `cutout`, or `water` channels.
- [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java): builds interleaved buffers **and** still populates 12 legacy unindexed arrays inside `MeshData` (`1,336,296 B = 1.30 MiB` on chunk `(71,71)`, which is **57.4%** of total mesh array bytes and excluded from `MeshData.getTotalBytes()`).
- [ChunkNeighborhood.java](engine/src/com/mcjournal/ChunkNeighborhood.java): captures a read-only 3×3 neighborhood of `VoxelSnapshot` arrays (`1.13 MiB` exact payload).
- [ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java): atomic `ChunkStatus.MESHING` claim, revision-checked publication (`MAX_SYNC_RETRIES = 8` before async fallback). Note: `ChunkManager.flushDirtyChunks()` bypasses `ChunkMesher` (tracked in [OWNERSHIP.md](OWNERSHIP.md) §4).
- [ChunkUploadQueue.java](engine/src/com/mcjournal/ChunkUploadQueue.java): budgeted upload/unload queues (`8` uploads/frame, `4 MiB`/frame).
- [ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java): coordinates `ChunkWorker` pool (`clamp(cpus - 1, 2, 8)`), `ChunkStreamer`, `ChunkPersistence`, `ChunkGenerator`, `ChunkMesher`, `ChunkUploadQueue`, and `DirtyChunkSet`.

---

## 7. Persistence & Storage

| Component | Format / Thread | Source |
| :--- | :--- | :--- |
| **`WorldSaveManager`** | `world.jmc` metadata (`MAGIC = "JMCW"`, `FORMAT_VERSION = 4`), `WorldSave-Worker` | [WorldSaveManager.java](engine/src/com/mcjournal/client/WorldSaveManager.java) |
| **`ChunkSerializer`** | `CURRENT_FORMAT_VERSION = FORMAT_VERSION_V3` (`3`), paletted Deflate (1-byte indices if palette ≤ 256, else 2-byte) | [ChunkSerializer.java](engine/src/com/mcjournal/ChunkSerializer.java) |
| **`RegionFile`** | `r.<rx>.<rz>.jmc` (8 KB header + 4 KB sectors, `JMCR` V2 CRC32 envelope) + lazy 240-byte `.jmc.journal` (`JMCJ`/`JREC`/`COMT`/`DONE`), COW allocation, 6-step durable commit | [RegionFile.java](engine/src/com/mcjournal/RegionFile.java) |
| **`ChunkPersistence`** | Single-threaded FIFO `ChunkPersistence-Worker`, `beginSave`/`completeSave` acknowledgement tracking | [ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java) |
| **`WorldStorageDirectory`** | Path-traversal-safe isolated per-world directory with atomic file writes | [WorldStorageDirectory.java](engine/src/com/mcjournal/storage/WorldStorageDirectory.java) |

---

## 8. Physics & Particle Subsystems (Context for Secondary Evaluation)

- [PhysicsSystem.java](engine/src/com/mcjournal/physics/PhysicsSystem.java): fixed-step 20 TPS physics (`GRAVITY = 0.08`, `DRAG_Y = 0.98`, `JUMP_IMPULSE = 0.42`), water buoyancy, AABB `CollisionDetector`. Peaceful exploration model (`fallDamage()` returns `0`).
- [ParticleManager.java](engine/src/com/mcjournal/client/ParticleManager.java): lightweight unit-cube particles rendered with `particle_vertex.glsl` / `particle_fragment.glsl`.

---

## 9. Existing Performance Baseline (PR 6, `PERFORMANCE_BASELINE.md`)

Recorded on Windows 11, Java `21.0.13.1`, 12 logical CPUs, seed `20261223`, `syncOnWrite=true`:

| Metric | Measurement |
| :--- | :--- |
| `Chunk.createSnapshot()` | avg `0.064 ms`, p50 `0.028 ms`, p95 `0.082 ms` (`128 KiB`) |
| `ChunkNeighborhood.of()` | avg `0.540 ms`, p50 `0.521 ms`, p95 `0.806 ms` (`1.13 MiB`) |
| `ChunkMeshBuilder.buildMesh()` | isolated avg `7.964 ms` (incl. 3×3 snapshot), `9.672 ms` (prebuilt) |
| `MeshData` array payload (chunk `71,71`) | `970.37 KiB` interleaved + `1,304.98 KiB` legacy = **`2.22 MiB`** |
| `ChunkSerializer.serialize()` V3 | avg **`23.812 ms`** (`131,072 B → 2,821 B`, `46.46×`) |
| `RegionFile.writeChunkData()` | `syncOnWrite=true`: avg `9.413 ms`; `syncOnWrite=false`: avg `0.055 ms` |
| Exploration sim (3 runs, 48 steps) | mesh exec avg `15.69–16.86 ms`; mesh e2e avg `124.26–217.39 ms` (p95 `322.55–505.68 ms`); stale discards `37%–40%`; save avg `34.71–42.95 ms`; heap sampled peak `1,030.2–1,321.0 MiB` |
| Phase 0 terrain gen check (`headlessTest`) | Avg `5.10 ms/chunk` (`196 chunks/s`, `12.9 MVoxels/s` across 100 chunks) |

---

## 10. Documentation Discrepancies Discovered During Audit

1. **Chunk serialization version:** [README.md](README.md) describes "Version 4 binary paletted chunk serialization"; actual [ChunkSerializer.java](engine/src/com/mcjournal/ChunkSerializer.java) uses `FORMAT_VERSION_V3` (`3`), while `WorldSaveManager.FORMAT_VERSION = 4` is for `world.jmc` metadata.
2. **Persistence worker thread naming:** [README.md](README.md) attributes binary chunk region writes to `WorldSave-Worker`; actual code splits chunk region I/O onto `ChunkPersistence-Worker` ([ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java)) and metadata I/O onto `WorldSave-Worker` ([WorldSaveManager.java](engine/src/com/mcjournal/client/WorldSaveManager.java)).
3. **Test suite count:** [README.md](README.md) lists "35 automated unit & integration test suites" (matching headless mode), while [MasterTestSuite.java](engine/src/com/mcjournal/test/MasterTestSuite.java) defines **40** suites total (`35` headless + `5` GLFW/OpenGL).
4. **Dependency source:** [README.md](README.md) points to `engine/lib/` as the dependency source; [build.gradle](build.gradle) resolves all artifacts from `mavenCentral()` and `engine/lib/` holds legacy Windows-only duplicates.
5. **Fall damage label:** [MasterTestSuite.java](engine/src/com/mcjournal/test/MasterTestSuite.java) titles `PhysicsSimulationTest` with "Fall Damage", while [PhysicsSystem.java](engine/src/com/mcjournal/physics/PhysicsSystem.java) returns `0` for `fallDamage()` (peaceful exploration model).

*(None of these discrepancies were modified in Phase 0, to keep the branch strictly scoped to documentation.)*
