# Phase 2.5 Visual Capture Report — `v2_after`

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
| `v2_01_grass_dirt_transition` | `(1170.5, 71.5, 1154.5)` | `-90.0° / 18.0°` | `5600` (`0.941`) | `9.38` | `9.34` | `12.42` | `12.51` | `117 / 932` |
| `v2_02_material_showcase` | `(1383.5, 71.4, 1261.2)` | `0.0° / 15.0°` | `4800` (`0.915`) | `9.24` | `9.64` | `13.50` | `14.20` | `143 / 932` |
| `v2_03_stone_formation` | `(1470.5, 88.0, 664.5)` | `116.6° / -2.0°` | `5400` (`0.937`) | `7.41` | `6.01` | `11.20` | `11.37` | `93 / 932` |
| `v2_04_oak_birch_trees` | `(1397.5, 72.2, 1299.5)` | `40.9° / 2.0°` | `5200` (`0.931`) | `8.72` | `7.89` | `12.91` | `15.22` | `120 / 932` |
| `v2_05_spruce_darkoak_trees` | `(1385.5, 73.5, 1313.5)` | `41.8° / -2.0°` | `5200` (`0.931`) | `8.34` | `6.68` | `11.97` | `12.11` | `138 / 932` |
| `v2_06_biome_transition` | `(1314.5, 72.5, 1250.5)` | `35.0° / 10.0°` | `6000` (`0.944`) | `11.77` | `9.50` | `26.68` | `34.64` | `145 / 932` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `v2_01_grass_dirt_transition` | 0.0000 | 0 | 100.00% |
| `v2_02_material_showcase` | 0.0000 | 0 | 100.00% |
| `v2_03_stone_formation` | 0.0000 | 0 | 100.00% |
| `v2_04_oak_birch_trees` | 0.0000 | 0 | 100.00% |
| `v2_05_spruce_darkoak_trees` | 0.0000 | 0 | 100.00% |
| `v2_06_biome_transition` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
