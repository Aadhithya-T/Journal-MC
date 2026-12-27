# Phase 2.5 Visual Capture Report — `m5_wind_t2`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `2.0`
- **M2–M5 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m5_01_plains_grass` | `(1378.5, 66.6, 1314.5)` | `120.0° / 12.0°` | `6000` (`0.944`) | `7.53` | `9.68` | `11.98` | `14.19` | `153 / 430` |
| `m5_02_forest_exterior` | `(1378.5, 68.0, 1314.5)` | `120.0° / 2.0°` | `5000` (`0.924`) | `2.26` | `2.21` | `2.76` | `2.91` | `140 / 430` |
| `m5_03_forest_interior` | `(1448.5, 73.5, 1256.5)` | `-116.1° / -24.0°` | `10800` (`0.362`) | `3.05` | `3.05` | `3.47` | `3.82` | `254 / 430` |
| `m5_04_forest_sunset` | `(1378.5, 68.5, 1314.5)` | `-115.1° / -6.0°` | `11700` (`0.095`) | `2.10` | `2.08` | `2.49` | `2.51` | `126 / 430` |
| `m5_05_forest_night` | `(1378.5, 68.5, 1314.5)` | `-62.4° / -10.0°` | `22200` (`-0.516`) | `1.91` | `1.88` | `2.10` | `2.35` | `153 / 430` |
| `m5_06_foliage_closeup` | `(1380.5, 66.2, 1312.5)` | `145.0° / 4.0°` | `5500` (`0.939`) | `1.71` | `1.65` | `2.11` | `2.15` | `122 / 430` |
