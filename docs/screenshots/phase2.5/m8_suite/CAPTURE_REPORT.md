# Phase 2.5 Visual Capture Report — `m8_suite`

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
| `m8_01_forest_midday` | `(1378.5, 68.5, 1314.5)` | `120.0° / 6.0°` | `6000` (`0.944`) | `6.33` | `4.69` | `19.49` | `23.17` | `157 / 875` |
| `m8_02_plains_midday` | `(1314.5, 70.5, 1250.5)` | `35.0° / 6.0°` | `6000` (`0.944`) | `3.29` | `3.28` | `3.82` | `4.05` | `130 / 875` |
| `m8_03_desert_midday` | `(1250.5, 72.5, 1234.5)` | `25.0° / 8.0°` | `6000` (`0.944`) | `3.13` | `3.07` | `3.54` | `3.94` | `126 / 875` |
| `m8_04_cave_dust` | `(1244.5, 41.6, 1235.5)` | `-90.0° / 3.0°` | `6000` (`0.944`) | `3.48` | `3.46` | `3.96` | `4.87` | `108 / 875` |
| `m8_05_dense_foliage` | `(1418.5, 71.6, 1370.5)` | `60.0° / -10.0°` | `5200` (`0.931`) | `3.28` | `3.42` | `3.98` | `4.11` | `146 / 875` |
| `m8_06_shoreline_mist` | `(1418.5, 67.5, 938.5)` | `135.0° / 14.0°` | `6000` (`0.944`) | `2.43` | `2.24` | `3.34` | `6.46` | `107 / 875` |
| `m8_07_sunset` | `(1378.5, 68.5, 1314.5)` | `-115.2° / -4.0°` | `11450` (`0.172`) | `3.16` | `3.13` | `3.51` | `3.72` | `163 / 875` |
| `m8_08_night_fireflies` | `(1378.5, 68.0, 1314.5)` | `-62.4° / -4.0°` | `22200` (`-0.516`) | `1.77` | `1.77` | `1.96` | `2.24` | `169 / 875` |

## Reproducibility Check (Pass 2 vs Pass 1)

| Viewpoint | Mean Abs Error (0–255) | Max Channel Diff | Identical Pixels |
| :--- | :---: | :---: | :---: |
| `m8_01_forest_midday` | 0.0000 | 0 | 100.00% |
| `m8_02_plains_midday` | 0.0000 | 0 | 100.00% |
| `m8_03_desert_midday` | 0.0000 | 0 | 100.00% |
| `m8_04_cave_dust` | 0.0000 | 0 | 100.00% |
| `m8_05_dense_foliage` | 0.0000 | 0 | 100.00% |
| `m8_06_shoreline_mist` | 0.0000 | 0 | 100.00% |
| `m8_07_sunset` | 0.0000 | 0 | 100.00% |
| `m8_08_night_fireflies` | 0.0000 | 0 | 100.00% |

*(Note: minor differences on water viewpoints are expected because `GameRenderer` feeds live `glfwGetTime()` into animated wave normals.)*
