# Phase 2.5 Visual Capture Report — `e3_biomes`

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
| `e3_01_skyreach_snowline` | `(1537.8, 196.0, 975.3)` | `-135.0° / -6.0°` | `4600` (`0.904`) | `6.94` | `6.98` | `7.72` | `8.77` | `143 / 1034` |
| `e3_02_mirror_tarn` | `(1424.5, 148.0, 1160.5)` | `35.0° / 16.0°` | `4800` (`0.915`) | `7.25` | `7.56` | `8.65` | `9.03` | `192 / 1034` |
| `e3_03_static_moor` | `(1376.5, 113.0, 1136.5)` | `120.0° / 12.0°` | `5200` (`0.931`) | `5.41` | `5.37` | `5.68` | `6.74` | `201 / 1034` |
| `e3_04_stormwood` | `(1400.5, 100.0, 1184.5)` | `210.0° / 14.0°` | `5400` (`0.937`) | `4.52` | `4.54` | `4.97` | `5.35` | `208 / 1034` |
| `e3_05_lantern_valley` | `(1448.5, 91.0, 1424.5)` | `45.0° / 10.0°` | `5600` (`0.941`) | `4.75` | `4.77` | `5.64` | `5.79` | `136 / 1034` |
| `e3_06_driftcoast` | `(1256.5, 76.0, 1232.5)` | `160.0° / 14.0°` | `5800` (`0.943`) | `4.79` | `4.60` | `5.97` | `6.41` | `158 / 1034` |
