# Phase 2.5 Visual Capture Report — `m7_suite_before`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M7 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true` | `m6Shadows=true (res=2048, dist=72.0, str=0.85, pcf=1)` | `m7Biome=false` | `m7Sky=false`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m7_01_plains_midday` | `(1314.5, 72.0, 1250.5)` | `35.0° / 8.0°` | `6000` (`0.944`) | `5.22` | `5.15` | `6.72` | `9.27` | `151 / 1631` |
| `m7_02_forest_midday` | `(1378.5, 69.5, 1314.5)` | `120.0° / 8.0°` | `6000` (`0.944`) | `4.19` | `3.68` | `6.01` | `19.91` | `160 / 1631` |
| `m7_03_forest_canopy` | `(1418.5, 71.6, 1370.5)` | `60.0° / -14.0°` | `5200` (`0.931`) | `3.29` | `3.03` | `4.21` | `5.08` | `162 / 1631` |
| `m7_04_biome_transition` | `(1170.5, 77.0, 1154.5)` | `-90.0° / 14.0°` | `6000` (`0.944`) | `3.48` | `3.37` | `4.40` | `5.00` | `115 / 1631` |
| `m7_05_mountain_slopes` | `(1470.5, 88.0, 664.5)` | `116.6° / -2.0°` | `4500` (`0.898`) | `3.71` | `3.66` | `4.39` | `5.37` | `131 / 1631` |
| `m7_06_cave_entrance` | `(1491.5, 91.6, 686.5)` | `82.0° / 4.0°` | `6000` (`0.944`) | `3.24` | `3.19` | `3.69` | `4.37` | `116 / 1631` |
| `m7_07_deep_cave` | `(1244.5, 41.6, 1235.5)` | `-90.0° / 3.0°` | `6000` (`0.944`) | `3.21` | `3.16` | `3.56` | `4.26` | `157 / 1631` |
| `m7_08_water_biome_boundary` | `(1202.5, 71.0, 446.5)` | `45.0° / 18.0°` | `6000` (`0.944`) | `2.15` | `2.13` | `2.28` | `2.47` | `118 / 1631` |
| `m7_09_sunset` | `(1510.5, 77.0, 990.5)` | `-115.2° / -3.0°` | `11450` (`0.172`) | `3.52` | `3.48` | `4.22` | `4.63` | `116 / 1631` |
| `m7_10_night` | `(1314.5, 70.0, 1250.5)` | `-62.4° / -18.0°` | `22200` (`-0.516`) | `2.05` | `1.96` | `2.40` | `4.94` | `230 / 1631` |
