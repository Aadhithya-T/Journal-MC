# Phase 2.5 Visual Capture Report — `v1_after`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M7 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true` | `m6Shadows=true (res=2048, dist=72.0, str=0.85, pcf=1)` | `m7Biome=true` | `m7Sky=true` | `m8Particles=true(den=2)`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `v1_01_plains_meadow` | `(1314.5, 71.5, 1250.5)` | `35.0° / 10.0°` | `6000` (`0.944`) | `10.41` | `5.86` | `22.81` | `23.15` | `136 / 859` |
| `v1_02_forest_canopy` | `(1378.5, 76.0, 1314.5)` | `120.0° / 16.0°` | `5200` (`0.931`) | `6.46` | `6.63` | `7.24` | `7.26` | `163 / 859` |
| `v1_03_canopy_underside` | `(1453.5, 72.0, 1270.5)` | `45.0° / -28.0°` | `5500` (`0.939`) | `5.46` | `5.31` | `6.23` | `7.08` | `171 / 859` |
| `v1_04_mountain_spruce` | `(1470.5, 88.0, 664.5)` | `116.6° / 6.0°` | `6500` (`0.939`) | `4.69` | `4.59` | `5.37` | `6.40` | `96 / 859` |
| `v1_05_desert_scrub` | `(1250.5, 72.5, 1234.5)` | `25.0° / 12.0°` | `6000` (`0.944`) | `4.24` | `3.87` | `6.94` | `10.70` | `125 / 859` |
| `v1_06_sunset_backlight` | `(1378.5, 70.5, 1314.5)` | `-115.2° / -2.0°` | `11450` (`0.172`) | `5.28` | `5.26` | `5.85` | `6.07` | `141 / 859` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `v1_01_plains_meadow` | 0.0000 | 0 | 100.00% |
| `v1_02_forest_canopy` | 0.0000 | 0 | 100.00% |
| `v1_03_canopy_underside` | 0.0000 | 0 | 100.00% |
| `v1_04_mountain_spruce` | 0.0000 | 0 | 100.00% |
| `v1_05_desert_scrub` | 0.0000 | 0 | 100.00% |
| `v1_06_sunset_backlight` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
