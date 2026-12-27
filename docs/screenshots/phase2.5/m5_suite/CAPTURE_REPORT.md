# Phase 2.5 Visual Capture Report — `m5_suite`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M5 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m5_01_plains_grass` | `(1378.5, 66.6, 1314.5)` | `120.0° / 12.0°` | `6000` (`0.944`) | `3.43` | `2.29` | `10.18` | `11.06` | `153 / 430` |
| `m5_02_forest_exterior` | `(1378.5, 68.0, 1314.5)` | `120.0° / 2.0°` | `5000` (`0.924`) | `1.81` | `1.75` | `2.32` | `3.51` | `140 / 430` |
| `m5_03_forest_interior` | `(1448.5, 73.5, 1256.5)` | `-116.1° / -24.0°` | `10800` (`0.362`) | `2.52` | `2.42` | `3.07` | `4.36` | `254 / 430` |
| `m5_04_forest_sunset` | `(1378.5, 68.5, 1314.5)` | `-115.1° / -6.0°` | `11700` (`0.095`) | `1.43` | `1.37` | `1.79` | `2.91` | `126 / 430` |
| `m5_05_forest_night` | `(1378.5, 68.5, 1314.5)` | `-62.4° / -10.0°` | `22200` (`-0.516`) | `1.62` | `1.58` | `1.93` | `2.26` | `153 / 430` |
| `m5_06_foliage_closeup` | `(1380.5, 66.2, 1312.5)` | `145.0° / 4.0°` | `5500` (`0.939`) | `1.50` | `1.33` | `2.52` | `5.72` | `122 / 430` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `m5_01_plains_grass` | 0.0000 | 0 | 100.00% |
| `m5_02_forest_exterior` | 0.0000 | 0 | 100.00% |
| `m5_03_forest_interior` | 0.0000 | 0 | 100.00% |
| `m5_04_forest_sunset` | 0.0000 | 0 | 100.00% |
| `m5_05_forest_night` | 0.0000 | 0 | 100.00% |
| `m5_06_foliage_closeup` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
