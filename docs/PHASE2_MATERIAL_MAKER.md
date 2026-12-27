# Phase 2 — Material Maker Asset Workflow & Compatibility Report

- **Branch:** `feat/phase2-material-maker-workflow` (branched from `feat/pr6-ownership-performance` at `eef1c18`, isolated from Phase 1 and PR 6)
- **Material Maker local availability:** **Not installed** on this machine (checked `PATH`, `Program Files`, `Program Files (x86)`, `LOCALAPPDATA`, `Downloads`, `Desktop`, `C:\Tools`)
- **Asset provenance:** All 6 PNGs in `assets/materials/fixtures/` are **synthetic `64×64` RGBA8 test fixtures** created to validate the loader — **NOT** Material Maker exports
- **New Gradle / runtime dependencies:** **None** (reuses already-bundled `org.lwjgl:lwjgl-stb:3.3.3`)
- **Runtime shader / vertex layout changes:** **None** (OpenGL 3.3 Core, `chunk_vertex.glsl`, `chunk_fragment.glsl`, and `52`-byte vertex stride unchanged)

---

## 1. `.ptex` Format & Headless Export Investigation

- Material Maker stores procedural node graphs in **`.ptex`**, which is a **plain JSON** document describing nodes, parameters, and connections.
- Upstream supports headless CLI batch export (built on Godot):
  ```bash
  material_maker --export-material --target Blender -o assets/materials/exported <material_files.ptex>
  ```
- Because Material Maker is **not installed locally**, we **cannot** execute the CLI exporter or validate hand-authored `.ptex` node schemas against a real binary. Rather than shipping unverified `.ptex` files, this phase provides:
  - Machine-readable export specification: [journal_mc_albedo_preset.json](../assets/materials/presets/journal_mc_albedo_preset.json)
  - Exact manual authoring & export instructions below
  - Validated synthetic `64×64` RGBA8 test fixtures: [assets/materials/fixtures/](../assets/materials/fixtures/)

---

## 2. Manual Material Maker Authoring & Export Instructions

1. Install Material Maker (MIT License) from https://www.materialmaker.org/ or https://github.com/RodZill4/material-maker.
2. Create one `.ptex` graph per material in the table below:
   - Set the **Material** output node export size to **`64×64`** (power-of-two, exact match for `ProceduralTextureGenerator.TILE_SIZE`).
   - Connect your procedural albedo graph to the **Albedo** input of the Material node.
   - Ensure the graph is **seamless / tileable** along both X and Y axes.
   - For **solid blocks**, keep alpha opaque (`255`) and export as **RGBA8 PNG** (4 channels, sRGB color space).
   - For **`grass_side.png`**, orient the grass fringe along the **top edge** (`y = 0` in top-down PNG). `MaterialAtlasLoader` flips vertically on the calling thread during load to match OpenGL's bottom-left atlas layout.
3. Export via GUI (`File → Export Material → Blender` or `Export PNG`) **or** CLI:
   ```bash
   material_maker --export-material --target Blender -o assets/materials/exported \
     grass_top.ptex grass_side.ptex dirt.ptex stone.ptex oak_log_side.ptex oak_log_top.ptex
   ```
4. Ensure exported **albedo** PNGs are renamed to the exact slot filenames below (no extra suffixes):

| Slot | Filename | Block Face Mapping | Orientation / Alpha |
| :---: | :--- | :--- | :--- |
| `0` | `grass_top.png` | `grass` top (`+Y`) | Seamless, RGBA8 opaque (`a=255`) |
| `1` | `grass_side.png` | `grass` sides (`±X`, `±Z`) | Grass fringe at top edge (`y=0`), RGBA8 opaque |
| `2` | `dirt.png` | `dirt` all faces, `grass` bottom (`-Y`) | Seamless, RGBA8 opaque |
| `3` | `stone.png` | `stone` all faces | Seamless, RGBA8 opaque |
| `7` | `oak_log_side.png` | `oak_log` bark sides (axis-aware) | Seamless vertical grain, RGBA8 opaque |
| `8` | `oak_log_top.png` | `oak_log` rings end caps (axis-aware) | Centered concentric rings, RGBA8 opaque |

5. Launch Journal-MC with overrides enabled (default remains procedural):
   ```powershell
   & "C:\Program Files\Java\jdk-21.0.13.1\bin\java.exe" `
     -Dmcjournal.materialOverrides=assets/materials/exported `
     -cp "build\classes\java\main;build\resources\main;engine\lib\*" `
     com.mcjournal.client.MCJournalApp
   ```
   *(Or pass `-Dmcjournal.materialOverrides=assets/materials/fixtures` to preview the included test fixtures. Note: `build.gradle`'s `run` task was intentionally left untouched so no unrelated build change was introduced.)*

---

## 3. Runtime Architecture & Loader Guarantees

- **New class:** [MaterialAtlasLoader.java](../engine/src/com/mcjournal/client/MaterialAtlasLoader.java)
  - Uses `STBImage.stbi_info_from_memory` + `stbi_load_from_memory` (Unicode/OneDrive-safe on Windows) with guaranteed `stbi_image_free` and `MemoryUtil.memFree` cleanup in `finally`.
  - Sets `STBImage.stbi_set_flip_vertically_on_load_thread(1)` strictly around decoding and resets it to `0` in `finally`.
  - **Strict validation:** rejects missing/non-regular files (clean silent fallback for missing), empty files, corrupt/non-PNG data, non-`64×64` dimensions, non-4-channel PNGs (e.g., 3-channel RGB without alpha), out-of-range slot indices, and path-traversal filenames.
  - Returns an immutable `LoadReport(overrideDir, loadedSlots, fallbackSlots, rejectedSlots)`.
- **Minimal hook:** [TextureAtlas.java](../engine/src/com/mcjournal/client/TextureAtlas.java)
  - `init()` keeps procedural generation as the default; applies overrides **only** when `-Dmcjournal.materialOverrides=<dir>` is set or `init(Path overrideDir)` is called explicitly.
  - Blits using the exact same `slotX`/`slotY` row formula as `ProceduralTextureGenerator.generateAtlas` and keeps `GL_SRGB8_ALPHA8`, `GL_NEAREST_MIPMAP_LINEAR` / `GL_NEAREST`, 8× anisotropy, and `0.5 / 512.0` UV epsilon unchanged.
  - Frees `atlasBuffer` inside `finally`.

---

## 4. Renderer Compatibility Report (Albedo vs Future PBR Channels)

| Channel | Current Support | Required Changes If Adopted Later | Recommended? |
| :--- | :--- | :--- | :--- |
| **Albedo (sRGB)** | **Supported today** (`GL_SRGB8_ALPHA8`, `uAtlas`) | None — works directly through `MaterialAtlasLoader` | **Yes** |
| **Normal Map** | Not supported | Second `512×512` linear `GL_RGBA8` atlas (`uNormalAtlas`), per-vertex tangent attribute (or screen-space `dFdx`/`dFdy` cotangent frame), shader edit in `chunk_fragment.glsl`, tangent-space lighting | Defer — evaluate subtle relief only after visual need is clear |
| **Roughness** | Not supported | Channel-packed linear atlas (`ORM`: Occlusion/Roughness/Metallic) + Cook-Torrance/GGX specular term in `chunk_fragment.glsl` | Defer — stylized voxel shading currently relies on half-Lambert + AO |
| **Metallic** | Not supported | Same packed linear atlas + F0 mixing (`mix(0.04, albedo, metallic)`) | Defer — very few metallic blocks exist today (`stone`/`dirt`/`grass`/`wood` are all dielectric) |
| **Emission** | Not supported | Emissive mask atlas (or alpha/channel flag) added before tone mapping in `chunk_fragment.glsl` | Defer — add only when light-emitting blocks (lanterns/glowstone/portals) are introduced |

**Bottom line:** Introducing a full PBR pipeline today would expand VRAM (`2–3×` atlas memory), widen or complicate fragment shading, and risk clashing with Journal-MC's crisp pixel-art aesthetic. Staying albedo-only preserves Early-Z, `52`-byte vertices, and OpenGL 3.3 Core simplicity.

---

## 5. Visual Comparison (Procedural vs Test Fixtures)

![Procedural default vs synthetic 64x64 RGBA8 test fixtures](images/phase2_procedural_vs_fixtures.png)

- **Left:** Default `ProceduralTextureGenerator` pixel-art tiles (chunky 4×4 texel clusters, high-contrast bark/rings).
- **Right:** Synthetic `64×64` RGBA8 test fixtures (distinct smoother shading, seamless tile edges, proper top-down orientation confirmed on `grass_side.png` fringe + contact shadow).
- **Style observation:** When authoring actual Material Maker textures later, add quantization/pixelate and sharper micro-contrast nodes if you want them to blend seamlessly with the remaining procedural blocks.

---

## 6. Test Results

- **Headless suite:** `.\gradlew.bat headlessTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` → **`36/36` suites PASSED** in `39,724 ms` (`BUILD SUCCESSFUL in 51s`).
  - `MaterialAtlasLoaderTest` verified all 6 fixtures load, OpenGL vertical flip orientation, un-overridden slot invariance, missing-file fallback, rejection of `32×32` PNG / 3-channel RGB PNG / corrupt bytes / empty file, null/missing dir & slot-range & path-traversal guards, UV parity with `GreedySliceMesher`, and thread-local `STBImage` flip reset.
- **Full OpenGL suite (`fullTest`):** `.\gradlew.bat fullTest --no-daemon --offline "-Dorg.gradle.java.home=C:\Program Files\Java\jdk-21.0.13.1"` → **`41/41` suites PASSED** in `39,756 ms` (`BUILD SUCCESSFUL in 56s`).

---

## 7. Remaining Limitations
1. **Not real Material Maker exports:** Fixtures are synthetic PNGs; actual `.ptex` graphs must be authored/exported once Material Maker is installed.
2. **Strict `64×64` RGBA8 requirement:** Higher-resolution packs (`128×128`) or RGB-only PNGs without an alpha channel are intentionally rejected until a configurable tile resolution is added.
3. **Albedo only:** Normal, roughness, metallic, and emission maps are documented only.
4. **No hot-reload or in-game resource-pack selector:** Overrides are loaded at startup via `-Dmcjournal.materialOverrides=<dir>`.
5. **No live in-world screenshot captured in Phase 2** (visual validation used the `3×` nearest-neighbor comparison sheet extracted directly from `ProceduralTextureGenerator` vs fixture PNGs; see `fullTest` status above for GLFW/OpenGL suite verification).
