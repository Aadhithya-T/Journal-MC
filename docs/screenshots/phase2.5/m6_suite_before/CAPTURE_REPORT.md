# Phase 2.5 Visual Capture Report — `m6_suite_before`

- **Seed:** `20261223`
- **Resolution:** `1280×720` | **Render Distance:** `12` | **FOV:** `70.0°` | **Fog Mode:** `Fancy`
- **Load Radius:** `8` chunks synchronously meshed/uploaded before each shot
- **Timing:** `10` warmup + `25` timed frames (`glFinish()`)
- **AO Min Clamp:** `0.0` | **Fixed Animation Time:** `0.0`
- **M2–M6 Feature Toggles:** `sky=true` | `clouds=true` | `fog=true` | `m3Var=true` | `m4Water=true` | `m5Foliage=true` | `m6Shadows=false (res=2048, dist=72.0, str=0.85, pcf=1)`
- **GL Renderer:** `NVIDIA GeForce RTX 4050 Laptop GPU/PCIe/SSE2` (`3.3.0 NVIDIA 621.24`)

## Canonical Viewpoints & Frame Times

| Viewpoint | Position `(x, y, z)` | Yaw / Pitch | Tick (`sunDir.y`) | Avg ms | p50 ms | p95 ms | Max ms | Chunks (ren/load) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `m6_01_plains_noon` | `(1314.5, 72.0, 1250.5)` | `35.0° / 10.0°` | `6000` (`0.944`) | `5.76` | `3.97` | `10.43` | `11.61` | `136 / 1214` |
| `m6_02_forest_shadows` | `(1378.5, 69.5, 1314.5)` | `120.0° / 12.0°` | `3200` (`0.772`) | `2.31` | `2.24` | `2.97` | `4.03` | `112 / 1214` |
| `m6_03_mountain_terrain` | `(1470.5, 88.0, 664.5)` | `116.6° / -2.0°` | `3600` (`0.821`) | `2.56` | `2.52` | `3.01` | `3.33` | `118 / 1214` |
| `m6_04_sunset_long` | `(1474.5, 102.0, 898.5)` | `19.8° / 11.0°` | `11450` (`0.172`) | `2.80` | `2.74` | `3.36` | `3.78` | `168 / 1214` |
| `m6_05_sunrise` | `(1474.5, 102.0, 898.5)` | `-19.8° / 11.0°` | `520` (`0.163`) | `2.60` | `2.55` | `3.03` | `4.08` | `165 / 1214` |
| `m6_06_night_atmosphere` | `(1314.5, 70.0, 1250.5)` | `-62.4° / -18.0°` | `22200` (`-0.516`) | `2.57` | `2.38` | `3.52` | `3.84` | `186 / 1214` |
| `m6_07_structure_contact` | `(1367.5, 74.8, 1262.5)` | `46.6° / 15.0°` | `3200` (`0.772`) | `1.24` | `1.22` | `1.46` | `1.76` | `117 / 1214` |
| `m6_08_overhang_cave` | `(1148.5, 85.5, 1101.5)` | `0.0° / 6.0°` | `4500` (`0.898`) | `1.69` | `1.63` | `1.94` | `2.77` | `116 / 1214` |
