# Material Test Fixtures (NOT Material Maker Exports)

> **Important:** Material Maker is **not installed** in the development environment where these files were generated. These 6 PNG files are **synthetic `64×64` tileable RGBA8 test fixtures** created via a standalone generator script solely to validate `MaterialAtlasLoader`, vertical flip alignment, RGBA channel enforcement, atlas blitting, and visual comparison tooling.

| File | Slot | Format | Purpose |
| :--- | :---: | :--- | :--- |
| `grass_top.png` | `0` | `64×64` RGBA8 PNG | Grass top albedo override fixture |
| `grass_side.png` | `1` | `64×64` RGBA8 PNG | Grass side (top fringe verifies vertical flip) |
| `dirt.png` | `2` | `64×64` RGBA8 PNG | Dirt albedo override fixture |
| `stone.png` | `3` | `64×64` RGBA8 PNG | Stone albedo override fixture |
| `oak_log_side.png` | `7` | `64×64` RGBA8 PNG | Oak log bark side albedo override fixture |
| `oak_log_top.png` | `8` | `64×64` RGBA8 PNG | Oak log ring end-cap albedo override fixture |

To replace these fixtures with genuine Material Maker exports, follow [docs/PHASE2_MATERIAL_MAKER.md](../../../docs/PHASE2_MATERIAL_MAKER.md).
