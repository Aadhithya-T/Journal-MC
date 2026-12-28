# Phase 2.5 Visual Capture Report — `e2_v3_terrain`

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
| `v3_01_mountain_range` | `(1333.5, 162.0, 1220.5)` | `22.6° / 4.0°` | `4600` (`0.904`) | `7.23` | `7.26` | `8.19` | `8.26` | `166 / 1200` |
| `v3_02_massif_summit` | `(1345.7, 239.0, 1107.7)` | `42.6° / 8.0°` | `4200` (`0.877`) | `7.15` | `6.97` | `8.43` | `9.13` | `122 / 1200` |
| `v3_03_foothills_transition` | `(1483.5, 103.0, 1320.5)` | `-15.0° / -4.0°` | `5200` (`0.931`) | `4.30` | `4.17` | `4.89` | `4.93` | `158 / 1200` |
| `v3_04_valley_pass` | `(632.5, 160.0, 1328.5)` | `90.0° / 8.0°` | `5000` (`0.924`) | `5.63` | `5.43` | `6.72` | `9.36` | `125 / 1200` |
| `v3_05_interior_river` | `(832.5, 80.0, 1760.5)` | `90.0° / 18.0°` | `5800` (`0.943`) | `3.71` | `3.67` | `4.08` | `5.13` | `134 / 1200` |
| `v3_06_aerial_overview` | `(1333.5, 285.0, 1220.5)` | `22.6° / 26.0°` | `4800` (`0.915`) | `4.14` | `4.14` | `4.53` | `4.65` | `224 / 1200` |
