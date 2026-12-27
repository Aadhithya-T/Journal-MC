# Phase 2.5 Visual Capture Report — `m4_suite`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M4 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m4_01_shoreline_day` | `(1418.5, 69.0, 938.5)` | `135.0° / 20.0°` | `6000` (`0.944`) | `5.17` | `2.59` | `12.20` | `13.08` | `178 / 1051` |
| `m4_02_shoreline_sunset` | `(1510.5, 76.0, 990.5)` | `-115.1° / -2.0°` | `11700` (`0.095`) | `1.77` | `1.72` | `2.20` | `2.40` | `141 / 1051` |
| `m4_03_shoreline_night` | `(990.5, 72.0, 850.5)` | `-62.4° / 4.0°` | `22200` (`-0.516`) | `1.33` | `1.29` | `1.62` | `2.89` | `99 / 1051` |
| `m4_04_shallow_water` | `(1418.5, 66.0, 938.5)` | `135.0° / 28.0°` | `6000` (`0.944`) | `1.59` | `1.56` | `1.97` | `2.87` | `188 / 1051` |
| `m4_05_deep_water` | `(418.5, 68.5, 1762.5)` | `135.0° / 8.0°` | `6000` (`0.944`) | `1.08` | `1.06` | `1.24` | `1.37` | `106 / 1051` |
| `m4_06_underwater` | `(418.5, 60.0, 1762.5)` | `135.0° / -12.0°` | `6000` (`0.944`) | `1.13` | `1.11` | `1.37` | `1.51` | `137 / 1051` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `m4_01_shoreline_day` | 0.0000 | 0 | 100.00% |
| `m4_02_shoreline_sunset` | 0.0000 | 0 | 100.00% |
| `m4_03_shoreline_night` | 0.0000 | 0 | 100.00% |
| `m4_04_shallow_water` | 0.0000 | 0 | 100.00% |
| `m4_05_deep_water` | 0.0000 | 0 | 100.00% |
| `m4_06_underwater` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
