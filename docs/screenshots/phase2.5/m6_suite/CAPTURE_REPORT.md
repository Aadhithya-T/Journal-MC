# Phase 2.5 Visual Capture Report — `m6_suite`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M6 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true` | `m6Shadows=true (res=2048, dist=72.0, str=0.85, pcf=1)`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m6_01_plains_noon` | `(1314.5, 72.0, 1250.5)` | `35.0° / 10.0°` | `6000` (`0.944`) | `5.21` | `5.17` | `6.22` | `15.79` | `136 / 1214` |
| `m6_02_forest_shadows` | `(1378.5, 69.5, 1314.5)` | `120.0° / 12.0°` | `3200` (`0.772`) | `3.05` | `3.10` | `3.81` | `4.34` | `112 / 1214` |
| `m6_03_mountain_terrain` | `(1470.5, 88.0, 664.5)` | `116.6° / -2.0°` | `3600` (`0.821`) | `3.70` | `3.58` | `4.52` | `4.95` | `118 / 1214` |
| `m6_04_sunset_long` | `(1474.5, 102.0, 898.5)` | `19.8° / 11.0°` | `11450` (`0.172`) | `3.19` | `3.12` | `3.69` | `4.40` | `168 / 1214` |
| `m6_05_sunrise` | `(1474.5, 102.0, 898.5)` | `-19.8° / 11.0°` | `520` (`0.163`) | `3.33` | `3.33` | `3.92` | `4.24` | `165 / 1214` |
| `m6_06_night_atmosphere` | `(1314.5, 70.0, 1250.5)` | `-62.4° / -18.0°` | `22200` (`-0.516`) | `1.76` | `1.75` | `1.97` | `2.12` | `186 / 1214` |
| `m6_07_structure_contact` | `(1367.5, 74.8, 1262.5)` | `46.6° / 15.0°` | `3200` (`0.772`) | `2.88` | `2.80` | `3.53` | `3.86` | `117 / 1214` |
| `m6_08_overhang_cave` | `(1148.5, 85.5, 1101.5)` | `0.0° / 6.0°` | `4500` (`0.898`) | `3.23` | `3.21` | `3.65` | `4.03` | `116 / 1214` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `m6_01_plains_noon` | 0.0000 | 0 | 100.00% |
| `m6_02_forest_shadows` | 0.0000 | 0 | 100.00% |
| `m6_03_mountain_terrain` | 0.0000 | 0 | 100.00% |
| `m6_04_sunset_long` | 0.0000 | 0 | 100.00% |
| `m6_05_sunrise` | 0.0000 | 0 | 100.00% |
| `m6_06_night_atmosphere` | 0.0000 | 0 | 100.00% |
| `m6_07_structure_contact` | 0.0000 | 0 | 100.00% |
| `m6_08_overhang_cave` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
