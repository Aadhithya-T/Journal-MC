# Phase 2.5 Visual Capture Report — `e4_phase2`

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
| `e4_01_dawnfield_meadow` | `(1192.5, 73.5, 1128.5)` | `135.0° / 8.0°` | `5200` (`0.931`) | `8.26` | `8.53` | `9.55` | `9.58` | `118 / 2118` |
| `e4_02_bloomgrove_clearing` | `(1464.5, 95.5, 1368.5)` | `158.2° / 8.0°` | `5400` (`0.937`) | `8.44` | `7.80` | `12.43` | `13.02` | `185 / 2118` |
| `e4_03_bloomgrove_interior` | `(1248.5, 71.2, 624.5)` | `-158.2° / 6.0°` | `4800` (`0.915`) | `6.64` | `6.60` | `7.30` | `7.42` | `141 / 2118` |
| `e4_04_stormwood` | `(1344.5, 92.0, 720.5)` | `90.0° / 18.0°` | `5100` (`0.928`) | `5.29` | `5.17` | `6.10` | `6.66` | `138 / 2118` |
| `e4_05_lantern_valley` | `(1480.5, 94.0, 1480.5)` | `90.0° / 10.0°` | `5600` (`0.941`) | `5.62` | `5.61` | `5.95` | `5.97` | `183 / 2118` |
| `e4_06_static_moor` | `(1576.5, 85.0, 1704.5)` | `90.0° / 10.0°` | `5200` (`0.931`) | `4.45` | `4.22` | `5.43` | `5.52` | `133 / 2118` |
| `e4_07_mirror_tarn` | `(1608.5, 127.0, 1512.5)` | `-135.0° / 10.0°` | `4900` (`0.920`) | `5.90` | `5.61` | `7.36` | `11.50` | `191 / 2118` |
| `e4_08_skyreach_timberline` | `(1592.5, 114.0, 1040.5)` | `-90.0° / 4.0°` | `4700` (`0.910`) | `7.00` | `6.85` | `7.42` | `9.55` | `112 / 2118` |
| `e4_09_driftcoast` | `(1960.5, 75.5, 904.5)` | `90.0° / 10.0°` | `5800` (`0.943`) | `3.58` | `3.58` | `3.92` | `3.94` | `115 / 2118` |
