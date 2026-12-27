# Journal-MC — Open-Source Integration Roadmap

Sequenced execution roadmap derived from [CURRENT_ARCHITECTURE.md](CURRENT_ARCHITECTURE.md) and [INTEGRATION_ASSESSMENT.md](INTEGRATION_ASSESSMENT.md).

**Branching policy (Rule 14):** Never commit directly to `main`. Do not modify or merge PR 6 (`feat/pr6-ownership-performance`). Each phase runs on an isolated branch and requires explicit approval before advancing.

---

## Phase Overview & Gates

| Phase | Branch | Status | Deliverable / Gate |
| :--- | :--- | :---: | :--- |
| **0 — Reconnaissance** | `docs/phase0-integration-assessment` | **In progress** | `CURRENT_ARCHITECTURE.md`, `INTEGRATION_ASSESSMENT.md`, `INTEGRATION_ROADMAP.md`, headless suite verification |
| **1 — FastNoise Lite** | `feat/phase1-fastnoise-lite` | Pending approval | `NoiseGenerator` abstraction, vendored MIT `FastNoiseLite.java`, opt-in `NoiseConfig` (default `SIMPLEX`), tests, benchmark report |
| **2 — Material Maker** | `feat/phase2-material-maker-workflow` | Pending | Manual Material Maker export guide/presets (tool not locally installed), optional `STBImage` albedo-only loader, PNG fixtures, compatibility report |
| **3 — meshoptimizer** | `eval/phase3-meshoptimizer` | Pending | Temporary isolated `org.lwjgl:lwjgl-meshoptimizer:3.3.3` benchmark comparing real chunk meshes vs synthetic static meshes; explicit **ADOPT** or **REJECT/DEFER** |
| **4 — Secondary Research** | `docs/phase4-secondary-research` | Pending | Architecture study report on Effekseer, Jolt, Recast, ozz, `godot_voxel`, Terrain3D, Wicked Engine (no code) |
| **5 — Validation & Report** | `verify/phase5-integration-validation` | Pending | Full regression, determinism, boundary, persistence, concurrency, dependency audit, PR 6 baseline delta, `FINAL_INTEGRATION_REPORT.md` |

---

## Detailed Phase Contracts

### Phase 1 — FastNoise Lite (Opt-In Pure Java)
- **Base:** `feat/pr6-ownership-performance` (or approved Phase 0 docs commit if chained).
- **Hard constraints:**
  - Default noise backend **must remain `SIMPLEX`** so existing `generationVersion = 1` worlds and seeds produce bit-for-bit identical output.
  - Zero new Gradle dependencies (vendor official MIT `FastNoiseLite.java` preserving license header).
  - Do not couple `TerrainGenerator` or `ClimateSampler` directly to `FastNoiseLite`'s API.
  - Do not modify `WorldConfiguration.DEFAULT_GENERATION_VERSION`, `RegionFile`, or `ChunkSerializer`.
- **Exit criteria:**
  - Default `SIMPLEX` parity test passes bit-for-bit.
  - `FAST_NOISE_LITE` determinism, divergence, `[-1, 1]` climate range, chunk-border continuity, partial edge chunk isolation, and concurrent-vs-sequential thread-safety tests pass.
  - Micro & 100-chunk generation benchmarks compare `SimplexNoise` vs `FastNoiseLite` modes (`OpenSimplex2`, `OpenSimplex2S`, `Perlin`, FBm, Domain Warp).
  - `headlessTest` passes cleanly.

### Phase 2 — Material Maker (Albedo-Only Workflow)
- **Local tool status:** Material Maker is **not installed locally** — Phase 2 will deliver documented manual authoring/export instructions and presets, plus representative `64×64` RGBA PNG fixtures to validate the loader end-to-end.
- **Hard constraints:**
  - Focus on **albedo only** initially; do not rewrite `chunk_fragment.glsl`, vertex layout (`52` bytes), or introduce a PBR framework.
  - Reuse existing `org.lwjgl:lwjgl-stb` (`STBImage`) — zero new Gradle dependencies.
  - Keep `ProceduralTextureGenerator` as the default fallback so `StoneAndCobblestoneRedesignTest` and `TreeFoliageAndNewTreesTest` remain untouched.
  - Cover at least: Stone (slot `3`), Dirt (slot `2`), Grass Top/Side (slots `0`, `1`), Wood/Oak Log Side & Top (slots `7`, `8`).
- **Exit criteria:**
  - Headless loader test validates PNG loading, dimension/channel checks, missing-file fallback, and UV slot bounds.
  - Compatibility report documents what would be required later for normal, roughness, metallic, and emission maps.

### Phase 3 — meshoptimizer (Isolated Evaluation)
- **Authorization:** Temporary evaluation dependency on `org.lwjgl:lwjgl-meshoptimizer:3.3.3` (already part of LWJGL `3.3.3` BOM) on `eval/phase3-meshoptimizer` only.
- **Hard constraints:**
  - Do not retain `lwjgl-meshoptimizer` in production unless benchmarks show clear, practical benefit.
  - Do not modify `GreedySliceMesher` / `ChunkMeshBuilder` architecture or simplify dynamic chunk meshes.
  - Evaluate both actual chunk `MeshData` (disjoint quads) and synthetic static indexed meshes (shared vertices).
- **Metrics required:** Vertex/index counts, buffer bytes, ACMR/ATVR/overdraw ratio, CPU optimization latency, native JAR size delta per platform, GPU render timing (where measurable).
- **Rollback criteria:** If disjoint-quad voxel gains are negligible and no static model loader exists, record **DEFER/REJECT** and remove the dependency cleanly.

### Phase 4 — Secondary Repository Research
- **Hard constraints:** Zero code integration. Evaluate ideas only against real Journal-MC gaps (e.g., future ambient VFX, future NPC navigation, distant LOD, GPU resource lifecycle).
- **Exit criteria:** Prioritized shortlist of pure-Java architectural ideas with clear use cases vs explicit rejections.

### Phase 5 — Final Validation
- Merge only explicitly approved phase branches into the verification branch.
- Run `headlessTest` (and `fullTest` where OpenGL is available), `perfBaseline` comparison against PR 6, dependency tree audit, cross-platform native classifier check, and full `git diff` review.
- Deliver `FINAL_INTEGRATION_REPORT.md`.

---

## Rollback & Stop Conditions
Stop immediately and report trade-offs instead of proceeding if:
- An integration requires modifying `RegionFile`, `ChunkSerializer`, `VoxelSnapshot`, or `ChunkMesher` ownership contracts.
- Default world-generation determinism or chunk boundaries regress.
- A benchmark cannot demonstrate a claimed performance improvement.
- Cross-platform CI compatibility (`windows`, `linux`, `macos`) or Java 21 / LWJGL 3.3.3 compatibility is compromised.
