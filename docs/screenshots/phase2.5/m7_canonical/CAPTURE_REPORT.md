# Phase 2.5 Visual Capture Report — `m7_canonical`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M7 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true` | `m6Shadows=true (res=2048, dist=72.0, str=0.85, pcf=1)` | `m7Biome=true` | `m7Sky=true`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `01_plains_day` | `(1314.5, 72.0, 1250.5)` | `35.0° / 8.0°` | `6000` (`0.944`) | `4.76` | `4.33` | `5.86` | `19.00` | `139 / 1122` |
| `02_golden_hour` | `(1510.5, 77.0, 990.5)` | `-115.1° / -3.0°` | `11700` (`0.095`) | `4.23` | `4.25` | `4.67` | `5.06` | `160 / 1122` |
| `03_night_atmosphere` | `(1314.5, 70.0, 1250.5)` | `-62.4° / -18.0°` | `22200` (`-0.516`) | `2.21` | `2.17` | `2.51` | `4.15` | `147 / 1122` |
| `04_forest_foliage` | `(1378.5, 68.0, 1314.5)` | `120.0° / 6.0°` | `4000` (`0.860`) | `3.20` | `3.14` | `3.78` | `4.39` | `106 / 1122` |
| `05_shoreline_water` | `(1418.5, 69.0, 938.5)` | `135.0° / 20.0°` | `6000` (`0.944`) | `3.49` | `3.42` | `3.92` | `4.42` | `184 / 1122` |
| `06_mountain_cave_edge` | `(1470.5, 88.0, 664.5)` | `116.6° / -2.0°` | `7000` (`0.924`) | `3.96` | `3.93` | `4.32` | `4.57` | `108 / 1122` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `01_plains_day` | 0.0000 | 0 | 100.00% |
| `02_golden_hour` | 0.0000 | 0 | 100.00% |
| `03_night_atmosphere` | 0.0000 | 0 | 100.00% |
| `04_forest_foliage` | 0.0000 | 0 | 100.00% |
| `05_shoreline_water` | 0.0000 | 0 | 100.00% |
| `06_mountain_cave_edge` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
