# Phase 1 — FastNoise Lite Integration Notes & Benchmark Report

- **Branch:** `feat/phase1-fastnoise-lite` (branched from `feat/pr6-ownership-performance` at `eef1c18`)
- **Upstream repository:** https://github.com/Auburn/FastNoiseLite
- **Vendored version:** `VERSION: 1.1.1` (pinned commit `785f37a9ad76e283586a379675085f2063ae03f7`, `2026-06-21T19:35:59Z`)
- **License:** MIT License (preserved verbatim inside `FastNoiseLite.java` and `LICENSE-FASTNOISELITE.txt`)
- **New Gradle / runtime dependencies:** **None** (pure Java 21 single-file vendor)
- **Default behavior change:** **None** (`NoiseConfig.DEFAULT` = `SIMPLEX`; `WorldConfiguration.DEFAULT_GENERATION_VERSION` remains `1`)

---

## 1. Files Added & Modified

### Added
- `engine/src/com/mcjournal/noise/NoiseGenerator.java` — minimal 2-method interface (`noise2D`, `noise3D`).
- `engine/src/com/mcjournal/noise/SimplexNoiseGenerator.java` — thin adapter delegating directly to `com.mcjournal.SimplexNoise`.
- `engine/src/com/mcjournal/noise/FastNoiseLite.java` — official Java implementation vendored verbatim from commit `785f37a9ad76e283586a379675085f2063ae03f7` (only `package com.mcjournal.noise;` + origin comment added).
- `engine/src/com/mcjournal/noise/LICENSE-FASTNOISELITE.txt` — upstream MIT license file.
- `engine/src/com/mcjournal/noise/NoiseConfig.java` — immutable config record using engine-owned enums (`Backend`, `NoiseType`, `FractalType`, `DomainWarpType`) with strict parameter validation.
- `engine/src/com/mcjournal/noise/FastNoiseLiteGenerator.java` — thread-safe adapter wrapping `FastNoiseLite` with 64-to-32-bit seed folding (`seed ^ (seed >>> 32)`), optional per-call domain warping, and `[-1.0, 1.0]` clamping.
- `engine/src/com/mcjournal/test/FastNoiseLiteIntegrationTest.java` — automated integration & exact SHA-256 voxel parity suite.
- `engine/src/com/mcjournal/test/FastNoiseLiteBenchmark.java` — standalone headless benchmark comparing `SIMPLEX` vs `FastNoiseLite` presets.
- `docs/PHASE1_FASTNOISE_LITE.md` — this document.

### Modified (Minimal Integration Seam)
- `engine/src/com/mcjournal/TerrainGenerator.java` — field types changed from `SimplexNoise` to `NoiseGenerator`; added overloaded constructor accepting `NoiseConfig` and `getNoiseConfig()`. Existing constructors default to `NoiseConfig.DEFAULT` (`SIMPLEX`).
- `engine/src/com/mcjournal/world/biome/ClimateSampler.java` — field types changed from `SimplexNoise` to `NoiseGenerator`; added overloaded constructor accepting `NoiseConfig`. Existing constructor defaults to `NoiseConfig.DEFAULT` (`SIMPLEX`).
- `engine/src/com/mcjournal/test/MasterTestSuite.java` — registered `FastNoiseLiteIntegrationTest` (headless suite count: `35 → 36`).

### Unchanged (Explicitly Preserved)
- `SimplexNoise.java`, `WorldConfiguration.java`, `ChunkSerializer.java`, `RegionFile.java`, `ChunkPersistence.java`, `ChunkMesher.java`, `ChunkRenderer.java`, `build.gradle`, and all PR 6 code.

---

## 2. Configuration & Opt-In Usage

```java
// Default v1 behavior (exact bit-for-bit SimplexNoise parity)
TerrainGenerator defaultGen = new TerrainGenerator(seed);

// Opt-in FastNoise Lite preset (does not affect existing saved worlds unless explicitly passed)
NoiseConfig cfg = NoiseConfig.fastNoiseLiteWithDomainWarp(
    NoiseConfig.NoiseType.OPEN_SIMPLEX_2,
    NoiseConfig.FractalType.FBM,
    3,
    NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2,
    1.5f,
    1.0f
);
TerrainGenerator experimentalGen = new TerrainGenerator(
    seed,
    WorldBounds.DEFAULT,
    BiomeRegistry.createDefaultRegistry(),
    TerrainModifierPipeline.empty(),
    new StructureRegistry(),
    cfg
);
```

### Supported Parameters (`NoiseConfig`)
| Parameter | Type | Default (`NoiseConfig.DEFAULT`) | Notes |
| :--- | :--- | :--- | :--- |
| `backend` | `SIMPLEX` \| `FAST_NOISE_LITE` | `SIMPLEX` | Must stay `SIMPLEX` for v1 seeds |
| `noiseType` | `OPEN_SIMPLEX_2`, `OPEN_SIMPLEX_2S`, `PERLIN`, `VALUE`, `VALUE_CUBIC`, `CELLULAR` | `OPEN_SIMPLEX_2` | Ignored when `backend == SIMPLEX` |
| `fractalType` | `NONE`, `FBM`, `RIDGED`, `PING_PONG` | `NONE` | Multi-octave layering inside FastNoise Lite |
| `domainWarpType` | `NONE`, `OPEN_SIMPLEX_2`, `OPEN_SIMPLEX_2_REDUCED`, `BASIC_GRID` | `NONE` | Enabled when `!= NONE && domainWarpAmplitude > 0` |
| `frequency` | `float` (`> 0`) | `1.0f` | Kept at `1.0f` so existing caller coordinate scales apply 1:1 |
| `octaves` | `int` (`1..16`) | `1` | Applied when `fractalType != NONE` |
| `lacunarity` | `float` (`> 0`) | `2.0f` | Octave frequency multiplier |
| `gain` | `float` (finite) | `0.5f` | Octave amplitude multiplier |
| `domainWarpAmplitude` | `float` (`>= 0`) | `0.0f` | Coordinate warp strength |
| `domainWarpFrequency` | `float` (`> 0`) | `0.5f` | Warp noise frequency |

---

## 3. Compatibility & Test Results

- **Pre-refactor parity capture:** 21 full `65,536`-voxel chunks captured on unmodified `feat/pr6-ownership-performance` (`eef1c18`) across 3 seeds (`20261223`, `8847291034`, `12345`) and 7 chunk coordinates (`(0,0)`, `(10,10)`, `(71,71)`, `(78,78)`, `(156,10)`, `(10,156)`, `(156,156)`).
- **Exact parity verification:** **`21/21` SHA-256 voxel-array hashes, `computeHeight` values, and IEEE-754 `ClimateSampler` doubles matched bit-for-bit.**
- **FastNoise Lite checks (`FastNoiseLiteIntegrationTest`):**
  - Default backend is `SIMPLEX` (`null` config also falls back to `SIMPLEX`).
  - Determinism across repeated runs and divergence across distinct seeds, including 64-bit seeds differing **only** in the upper 32 bits.
  - Strict `[-1.0, 1.0]` output bounds across all `6 × 4` `NoiseType × FractalType` combinations (2D & 3D) and `ClimateSampler` with domain warp.
  - Finite height bounds `[40, 245]`, natural edge rise (`>= 70`) on all 4 borders, chunk-border continuity (`delta <= 5`), and strict Air (`0`) isolation in partial edge chunks `(156,10)`, `(10,156)`, and corner `(156,156)`.
  - Concurrent (`8` threads) vs sequential chunk generation produces identical SHA-256 voxel hashes (including domain warping).
  - `ChunkSerializer` V3 binary round-trip succeeds without any persistence changes (`3,560 bytes` on chunk `(71,71)`).
  - `NoiseConfig` rejects invalid parameters (`frequency <= 0`, `octaves` outside `1..16`, negative warp amplitude, `NaN`).
- **Full headless suite:** `.\gradlew.bat clean headlessTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` → **`36/36` suites PASSED** in `35,073 ms` (`BUILD SUCCESSFUL in 55s`).

*(Note on build environment: an earlier incremental run encountered a missing `Blocks.class` in `build/classes/java/main` while two background IDE Gradle daemons — JDK 21 and JDK 26 — were alive. Running `clean headlessTest` resolved it cleanly and was unrelated to Phase 1 code.)*

---

## 4. Benchmark Comparison (2 Runs)

Environment: Windows 11, Java `21.0.13.1`, seed `20261223`, `2,000,000` isolated samples (`200,000` warmup) and `100` complete `65,536`-voxel chunks (`40` warmup).

### Isolated Noise Throughput (Run 1 / Run 2)
| Backend / Preset | 2D ns/sample | 2D MSamples/s | 3D ns/sample | 3D MSamples/s |
| :--- | :---: | :---: | :---: | :---: |
| `SIMPLEX` (default v1) | `52.02` / `52.47` | `19.22` / `19.06` | `75.18` / `75.22` | `13.30` / `13.29` |
| `FNL OpenSimplex2` | `36.80` / `36.67` | `27.17` / `27.27` | `62.99` / `61.51` | `15.88` / `16.26` |
| `FNL OpenSimplex2S` | `102.49` / `100.48` | `9.76` / `9.95` | `104.83` / `106.93` | `9.54` / `9.35` |
| `FNL Perlin` | `46.80` / `43.85` | `21.37` / `22.81` | `89.95` / `92.03` | `11.12` / `10.87` |
| `FNL OpenSimplex2 FBm(3)` | `158.76` / `184.25` | `6.30` / `5.43` | `205.66` / `207.66` | `4.86` / `4.82` |
| `FNL OpenSimplex2 + Warp` | `97.20` / `96.14` | `10.29` / `10.40` | `162.99` / `166.74` | `6.14` / `6.00` |

### Complete Chunk Generation (`100` full chunks, Run 1 / Run 2)
| Backend / Preset | Avg ms/chunk | chunks/s | MVoxels/s |
| :--- | :---: | :---: | :---: |
| `SIMPLEX` (default v1) | `5.04` / `5.68` | `198.3` / `176.0` | `12.99` / `11.53` |
| `FNL OpenSimplex2` | `9.09` / `7.58` | `110.0` / `132.0` | `7.21` / `8.65` |
| `FNL OpenSimplex2S` | `7.93` / `7.03` | `126.1` / `142.2` | `8.26` / `9.32` |
| `FNL Perlin` | `3.49` / `3.44` | `286.6` / `290.4` | `18.78` / `19.03` |
| `FNL OpenSimplex2 FBm(3)` | `14.47` / `14.49` | `69.1` / `69.0` | `4.53` / `4.52` |
| `FNL OpenSimplex2 + Warp` | `12.53` / `12.73` | `79.8` / `78.6` | `5.23` / `5.15` |

### Interpretation
- `FNL OpenSimplex2` is **`~1.42×` faster** in isolated 2D sampling and **`~1.21×` faster** in isolated 3D sampling, yet **slower (`7.58–9.09 ms` vs `5.04–5.68 ms`) in full chunk generation**, likely due to differences in generated surface height / cave carving branches per column.
- `FNL Perlin` is slower in isolated 3D sampling (`~90 ns` vs `75 ns`), yet **`~1.5×` faster** in full chunk generation on this 100-chunk grid — demonstrating why end-to-end terrain profiling matters before adopting any new default.
- Recommendation: **keep `SIMPLEX` as default for `generationVersion = 1`**; use `FAST_NOISE_LITE` as an opt-in backend for future world-gen presets (`generationVersion = 2+`) after visual terrain tuning.

---

## 5. Known Limitations
1. **32-bit internal seed:** `FastNoiseLite.SetSeed(int)` accepts 32-bit seeds; `foldSeed(long)` XOR-folds upper/lower 32 bits to preserve divergence, though theoretical birthday collisions remain possible in 32 bits vs 64 bits.
2. **Float input coordinates:** Vendored `FastNoiseLite` uses `float` coordinates (upstream default). Precision is more than sufficient for `2500×2500` finite worlds, and could be switched to `double` via upstream's documented `/*FNLfloat*/` replacement if ever needed for giant worlds.
3. **Single shared `NoiseConfig` per `TerrainGenerator`:** Elevation, mountains, climate, and caves share the configured preset rather than independent per-layer `NoiseConfig`s — intentionally kept minimal in Phase 1.
4. **Domain warp allocation:** When domain warping is enabled, each sample allocates a tiny `Vector2` or `Vector3` for thread safety without mutable shared state; a `ThreadLocal` scratch vector could eliminate that allocation if domain warp is adopted in production later.
5. **No UI/world-creation selector wired yet:** Opt-in is at the `TerrainGenerator` / `ClimateSampler` API level only so `WorldSaveManager` / `world.jmc` format remains untouched.
