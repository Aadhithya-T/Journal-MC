# Journal-MC — Pre-E5.4 Biome Geography & Distribution Audit

> **Status:** Investigation and simulation complete — awaiting review and approval before E5.4 implementation.
> **Scope:** Read-only audit of current `main` (HEAD `a679655`). No production source, shader, asset, test, or world-save changes were made.
> **Simulation Script:** `C:/Users/aadhi/.gemini/antigravity/brain/fec421c8-0cd2-41c6-a246-db9de8b3fad6/scratch/BiomeAuditSim.java`
> **Generated Maps:** `C:/Users/aadhi/.gemini/antigravity/brain/fec421c8-0cd2-41c6-a246-db9de8b3fad6/scratch/maps/`
> **Raw Simulation Output:** `C:/Users/aadhi/.gemini/antigravity/brain/fec421c8-0cd2-41c6-a246-db9de8b3fad6/.system_generated/steps/103/output.txt`

---

## A. Executive Summary

V5 (`CAL_FINAL_UPL`) materially improved macro-region coherence compared to V4 (larger continents/oceans, fewer tiny speckles, and working elevated-ocean edge guard at `Y >= 72`). **However, biome classification in current `main` is still almost purely a function of `(effTemp, moisture, continentalness, elevation, regionalMassif)` with zero landform, slope, drainage, basin, valley-shelter, or coastline-connectivity inputs.**

The audit uncovered **six major systemic problems** affecting every biome tier:

1. **Critical — Drift Coast & Ocean are decoupled from real marine connectivity:**
   - **55.62%** of all `ocean` samples across 6 seeds are **disconnected inland marine pockets** (`71.4%` disconnected on seed `8847291034`). Because `RegionalTerrainV3` raises all 4 finite-world edges to `Y ≈ 98–158`, `edgeCells = 0` everywhere — every ocean is technically landlocked.
   - **76.4%** of `driftcoast` samples lie **> 60 blocks** from the main connected ocean (`p50 = 510` blocks, **70.5%** > 100 blocks, **64.3%** > 200 blocks), and **10.0%** lie > 60 blocks from *any* water (`Y <= 62`) at all. Meanwhile, **only 37.8%** of actual main-ocean shoreline cells are labeled `driftcoast`.
2. **Critical — Primary biome vs. visual/client/structure biome mismatch (58.35%–59.32%):**
   - `BiomeVisualPalette.sampleBlended()` (driving `BiomeTintMap` grass/foliage/water/sky/fog tints) and `BiomeSampler.sampleBlendedParams()` (driving terrain height/roughness) ignore elevation lapse, massif, and V5 scoring. **58.35%** of the world receives its dominant tint from a **different biome** than `getBiomeV5()` (worst: `static_moor` **84.2%**, `mirror_tarn` **74.4%**, `stormwood` **67.5%**, `plains` **66.2%**, `mountains` **66.1%**).
   - **Three non-rendering subsystems** still call climate-only `BiomeSampler.getBiome(x, z)` instead of `TerrainGenerator.resolveBiomeAt(x, z)`:
     - [WorldSession.java](../engine/src/com/mcjournal/client/WorldSession.java#L497) (`BiomeEnteredEvent`, HUD `currentBiome` / `currentBiomeId`)
     - [ParticleManager.java](../engine/src/com/mcjournal/client/ParticleManager.java#L518) (ambient particle selection & foliage tint)
     - [StructurePlacementManager.java](../engine/src/com/mcjournal/world/structure/StructurePlacementManager.java#L202) (structure biome eligibility)
3. **High — Landform-named biomes have no landform geometry checks:**
   - **Mirror Tarn:** **0.00% submerged**, **97.7%** on slopes/plateaus (only **2.3%** in true basins with `TPI30 <= -3` and ≥6/8 rising directions), and has the **highest mean slope of any biome (`1.17` vs `mountains` `0.91`)**.
   - **Lantern Valley:** **36.9%** flat (`relief60 < 10`), only **2.8%** sheltered (≥5/8 directions rising ≥10 blocks), and only **0.1%** overlaps `RegionalTerrainV3.valleyDepth > 4`.
   - **Static Moor:** **14.11%** of the world (2nd largest land biome), **50.5%** at `Y >= 100` (and forms an artificial ring around the entire finite-world border wall), **15.5%** dry (`moist < 0`), **35.4%** steep (`slope >= 0.5`), and **14.0%** on convex ridges/hilltops (`TPI30 > 2`).
4. **High — Surface assignment & river carving create severe visual artifacts:**
   - Shoreline noise (`shorelineGravelNoise > 0.65` at `Y <= SEA_LEVEL + 2`) turns **52.7%** of `driftcoast` into dark solid gravel caps (visible in [v5_09_driftcoast.png](screenshots/phase2.5/v5_phase2/v5_09_driftcoast.png) and [v5_10_ocean.png](screenshots/phase2.5/v5_phase2/v5_10_ocean.png)), and `Y <= 62` gravel speckle dots underwater sand & flat desert.
   - `Y <= SEA_LEVEL + 2` assigns `underwaterBlock` (`SAND`) to inland low terrain (`plains` **35.3%** sand, `forest` **9.0%** sand in sampled interior chunks).
   - **41.9%** of in-channel carved river samples remain **dry (`Y > 62`)**, carving straight dry V-trenches across hillsides ([v5_01_dawnfield_plains.png](screenshots/phase2.5/v5_phase2/v5_01_dawnfield_plains.png)).
5. **Medium — Desert uniformity & abrupt transitions:**
   - **98.4%** uniform sand in real chunks, **23.34%** submerged (`Y <= 62`), and **70.2%** of its boundary directly touches lush green biomes (`plains`/`forest`/`stormwood`/`lantern_valley`).
6. **Medium — Fragmentation & boundary-wall artifact:**
   - High micro-fragmentation across `plains` (`135.5` comps/seed, `60.5%` ≤4 cells), `forest` (`78.3`, `62.8%`), `lantern_valley` (`47.3`, `60.6%`), and `static_moor` (`86.8`, `56.4%`). Natural Boundary Shaping cools the entire 240-block perimeter into `static_moor` + `mountains` collars.

---

## B. Complete Biome Audit Table (All 10 Registered V5 Biomes)

Registry checked: [BiomeRegistry.java](../engine/src/com/mcjournal/world/biome/BiomeRegistry.java#L166-L350) (`MAX_BIOMES = 10`, all 10 active in V3/V4/V5).

| Biome | Intended Geography | Current Behaviour (6-seed V5) | Key Evidence | Severity | Required Correction |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`driftcoast`** (`Driftcoast`) | Narrow coastal strip bordering actual ocean shorelines | Broad continentalness band (`[-0.30, -0.02]`) wrapping inland depressions & leaking far inland; heavily gravel-capped | `6.20%` cov; **`76.4%` >60m** & **`64.3%` >200m** from main ocean (`p50=510m`); `10.0%` >60m from *any* water; only **`37.8%`** of ocean shore labeled `driftcoast`; `52.7%` gravel surface; `85.3` comps/seed | **Critical** | True ocean-shoreline distance/connectivity field (or coarse cached ocean mask), narrow shore-band scoring, stop gravel caps at `Y<=64`, add beach/dune transition |
| **`ocean`** (`Coastal Ocean`) | Connected marine basin distinguishable from inland lakes/rivers | Multiple disconnected inland seas across every seed; absorbs 80.5% of inland depressions; `elev>=72` guard works (`0%` ≥72) | `17.54%` cov; **`44.38%`** main-connected vs **`55.62%`** disconnected pockets; `0.28%` dry (`Y=63..71`); `edgeCells=0` (perimeter walls); `80.5%` of inland non-river submerged labeled `ocean`; `47.2%` boundary jumps straight to `plains` | **Critical** | Connected marine mask + basin differentiation so E5.5 separates oceans from inland lakes/rivers; tighten dry-ocean threshold (`Y=63..71`); reconcile finite-world edge bowl contract |
| **`mirror_tarn`** (`Mirror Tarn`) | Cold alpine lake / glacial basin | Collar wrapped around *outside* steep slopes of mountain massifs; completely dry | `1.03%` cov; **`0.00%` submerged**; **`2.3%` true basin** (`TPI30<=-3` & ≥6/8 rise); **`SlpAv = 1.17`** (steepest biome!); `56.6%` stone / `39.1%` coarse dirt; `74.4%` palette mismatch | **High** | Basin concavity/enclosure metric (pre-E5.4) + high-altitude lake water surface / basin carving (jointly with **E5.5 Hydrology**) |
| **`lantern_valley`** (`Lantern Valley`) | Sheltered warm verdant valley | Warm damp open lowland competing with `forest`; rarely in actual valleys | `4.10%` cov; **`36.9%` flat** (`relief60<10`); only **`2.8%` sheltered** (≥5/8 rise ≥10m); only **`0.1%`** `valleyDepth>4`; `47.3` comps/seed (`60.6%` tiny); `50.9%` borders `forest` | **High** | Feed local relief / `TPI` / directional shelter + `RegionalTerrainV3.valleyDepth` into resolver; narrow warm-valley niche separate from open `forest` |
| **`static_moor`** (`Static Moor`) | Cool, wet, poorly drained peatland/moorland | Oversized generic cool-upland catch-all, including dry/steep hills & world-border wall ring | **`14.11%` cov**; **`50.5%` ≥Y=100**; **`15.5%` dry (`moist<0`)**; **`35.4%` steep (`slp>=0.5`)**; `14.0%` convex ridges; `70.6%` moss + `12.8%` gravel; **`84.2%`** palette mismatch; wraps perimeter | **High** | Raise `moist0` above `0`, penalize steep slopes & convex ridges (`TPI > 0`), add wetness/drainage proxy (refined with E5.5), keep out of alpine peaks (`Y>=126`) & dampen perimeter-wall bias |
| **`desert`** (`Arid Dunes`) | Coherent arid regions with dunes, rock outcrops & dry basins | Nearly uniform flat sand; frequently submerged; abrupt green borders | `4.30%` cov; **`98.4%` sand**; **`23.34%` submerged (`Y<=62`)**; **`70.2%`** edges touch lush green biomes (`plains`/`forest`/`stormwood`/`valley`); `22.2%` touches `ocean` directly | **Medium** | Multi-material arid surface rules (sandstone/coarse dirt/gravel/rock outcrops/dunes), dry-basin vs submerged guard, arid-margin scrub transition |
| **`mountains`** (`Skyreach`) | Coherent mountain ranges & foothills | Most coherent land biome, but loses upper flanks to `static_moor`/`mirror_tarn`, abrupt drops to `plains`, checkerboard timberline cliff | `10.94%` cov; `81.6%` of `Y>=126` (`9.7%` moor, `6.8%` tarn); `42.7` comps/seed (`24.6%` tiny); `44.4%` borders `plains`, `40.7%` `static_moor`; `31.1%` grass / `18.1%` moss on flanks | **Medium** | Enforce massif/elevation dominance at `Y>=120`, smooth foothill/ridge/peak stratification, refine slope threshold to stop grass/stone checkerboard on timberline cliffs |
| **`stormwood`** (`Stormwood`) | Cool, wet spruce & dark-oak *mountain woodland* | Damp lowland moss forest — sits mostly at `Y=67..82`, almost never near mountains | `4.52%` cov; `Ymed=71` (`p90=82`, only **`3.55%` ≥Y=100**); **`0.1%`** borders `mountains` vs **`59.5%`** `static_moor`; **`86.7%` solid moss**; `67.5%` palette mismatch | **Medium** | Rebalance elevation/temp affinity so Stormwood occupies cool wet *montane slopes/foothills* (`Y≈78..120`), break solid moss carpet with forest floor soil variation |
| **`forest`** (`Bloomgrove`) | Oak & birch woodland groves | Squeezed to low coverage, heavily fragmented, inland sand bleed at `Y<=64` | `4.51%` cov; **`78.3` comps/seed (`62.8%` tiny)**; `9.0%` sand in real chunks; `39.5%` borders `plains`, `31.7%` `lantern_valley`; `60.5%` palette mismatch | **Medium** | De-conflict scoring overlap with `lantern_valley` & `plains`; restrict `underwaterBlock` (`SAND`) to actual shorelines instead of all inland `Y<=64` |
| **`plains`** (`Dawnfield`) | Warm sunlit open meadow anchor | Dominant & heavily fragmented fallback; significant inland sand bleed & submerged river noise | `32.75%` cov; **`135.5` comps/seed (`60.5%` tiny)**; **`35.3%` sand** in real chunks; `7.81%` submerged; **`66.2%`** palette mismatch; absorbs `47.2%` of ocean edges | **Medium** | Restrict shoreline sand to real water proximity; smooth biome-scoring dominance/margin to reduce tiny speckles; add desert-edge dry grass transition |

> **Note:** `BiomeBlender.java` does not exist in this repository. Its actual equivalents are [BiomeVisualPalette.java](../engine/src/com/mcjournal/client/BiomeVisualPalette.java) + [BiomeTintMap.java](../engine/src/com/mcjournal/client/BiomeTintMap.java) (visual tints) and `BiomeSampler.sampleBlendedParams()` (terrain height blending).

---

## C. Simulation Results & Visual Evidence

- **Seeds tested (6):** `20261223` (canonical V5 reference), `8847291034`, `12345`, `987654321`, `424242`, `777888999`.
- **Sampling:** `250×250` grid across `2500×2500` (`step = 10` blocks, `62,500` samples/seed = **`375,000` total samples**), plus real generated chunk surface sampling on `20261223` (up to 6 interior chunks per biome = `1,536` columns/biome, `768` for `mirror_tarn`).

### Per-Seed Variance Snapshot

| Seed | `ocean` conn / disc | `ocean` dry (`Y>62`) | `driftcoast` >60m / >100m from main ocean | `climateOnly` & `paletteTop` mismatch |
| :--- | :---: | :---: | :---: | :---: |
| `20261223` | `6,777` / `5,360` (55.8% conn) | `33` | `68.1%` / `51.3%` | `56.96%` |
| `8847291034` | `2,161` / `5,398` (28.6% conn) | `0` | `88.5%` / `85.7%` | `54.68%` |
| `12345` | `5,382` / `6,596` (44.9% conn) | `55` | `71.7%` / `66.3%` | `57.36%` |
| `987654321` | `6,489` / `4,433` (59.4% conn) | `16` | `74.2%` / `70.1%` | `61.16%` |
| `424242` | `4,558` / `6,486` (41.3% conn) | `78` | `71.8%` / `65.0%` | `60.81%` |
| `777888999` | `3,829` / `8,323` (31.5% conn) | `0` | `81.5%` / `79.2%` | `59.12%` |

### Aggregated Elevation Bands & Geography (6 Seeds)

| Biome | Cov % | `<=62` | `63–66` | `67–71` | `72–99` | `100–125` | `>=126` | `SlpAv` / `Slp90` | `eTemp` | `Moist` | `Cont` | `Comps` | `Tiny≤4` | `PaletteMis` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `plains` | 32.75% | 7.8% | 33.6% | 20.8% | 23.7% | 13.8% | 0.3% | 0.31 / 0.60 | -0.02 | -0.20 | 0.05 | 135.5 | 60.5% | 66.2% |
| `forest` | 4.51% | 2.2% | 25.5% | 30.0% | 28.5% | 13.8% | 0.0% | 0.35 / 0.70 | +0.15 | +0.37 | 0.16 | 78.3 | 62.8% | 60.5% |
| `mountains` | 10.94% | 0.1% | 0.7% | 2.2% | 5.9% | 20.2% | 71.0% | 0.91 / 2.00 | -0.60 | -0.11 | 0.32 | 42.7 | 24.6% | 66.1% |
| `desert` | 4.30% | 23.3% | 48.7% | 10.0% | 16.7% | 1.3% | 0.0% | 0.24 / 0.50 | +0.41 | -0.42 | 0.06 | 17.0 | 29.4% | 12.4% |
| `ocean` | 17.54% | 99.7% | 0.3% | 0.0% | 0.0% | 0.0% | 0.0% | 0.14 / 0.20 | -0.02 | +0.05 | -0.39 | 73.0 | 64.4% | 48.0% |
| `driftcoast` | 6.20% | 2.8% | 86.6% | 10.6% | 0.0% | 0.0% | 0.0% | 0.18 / 0.30 | -0.05 | +0.02 | -0.16 | 85.3 | 51.6% | 21.5% |
| `static_moor` | 14.11% | 1.1% | 8.2% | 7.8% | 32.4% | 44.0% | 6.5% | 0.45 / 0.80 | -0.41 | +0.20 | 0.09 | 86.8 | 56.4% | 84.2% |
| `stormwood` | 4.52% | 2.0% | 6.5% | 42.7% | 45.3% | 3.5% | 0.0% | 0.32 / 0.70 | -0.36 | +0.44 | 0.21 | 33.2 | 45.7% | 67.5% |
| `lantern_valley` | 4.10% | 4.1% | 35.5% | 33.0% | 24.0% | 1.6% | 1.8% | 0.30 / 0.60 | +0.42 | +0.46 | 0.14 | 47.3 | 60.6% | 17.7% |
| `mirror_tarn` | 1.03% | 0.0% | 0.5% | 0.0% | 9.1% | 27.3% | 63.1% | 1.17 / 2.50 | -0.60 | +0.42 | 0.32 | 16.8 | 49.5% | 74.4% |

*(Note: `blendedParamsPrimary != getBiomeV5` is **59.32%** overall, with `ocean` jumping to **53.7%** mismatch.)*

### Key Geography & Landform Measurements (6 Seeds)

- **Ocean:** `total=65,792` | `mainConn=44.38%` | `disconnPockets=55.62%` | `dry(Y>62)=0.28%` (`63-71=0.28%`, `>=72=0.00%`) | `edgeCells=0`. Inland submerged (non-main-water, non-river): `38,723`, labeled `ocean = 31,175` (**80.5%**).
- **Driftcoast:** `distMainOcean p50=510, p90=1220, max=2300` | `<=20: 11.7%`, `<=40: 19.1%`, `<=60: 23.6%`, `<=100: 29.5%`, `>100: 70.5%`, `>200: 64.3%`. vs ANY water (`Y<=62`): `<=20: 52.3%`, `<=40: 78.5%`, `<=60: 90.0%`. Shoreline with `driftcoast`: **37.8%** (`1,506/3,979`).
- **Mirror Tarn:** `submerged=0.00%` | `TPI30 mean=0.35 (p10=-5.39, p50=0.41, p90=5.82)` | `localMin(TPI<=-2)=27.0%` | **`trueBasin(TPI<=-3 & >=6/8 rise)=2.3%`** | `rise10>=6/8=2.7%` | `rise20>=6/8=2.0%` | `valleyDepth>4=18.5%`.
- **Lantern Valley:** `TPI60 mean=-1.43 (p10=-5.93, p50=-0.28, p90=2.21)` | **`flat(relief60<10)=36.9%`** | **`rise10>=5/8=2.8%`** | `rise20>=4/8=6.7%` | **`valleyDepth>4=0.1%`** | `inRiver=4.9%`.
- **Static Moor:** `moist p10=-0.04, p50=0.17, p90=0.50` | **`dry(moist<0)=15.5%`** | **`steep(slp>=0.5)=35.4%`** | **`convex(TPI30>2)=14.0%`** | `localMin=14.8%` | **`Y>=100=50.5%`**.
- **Desert:** `moist p10=-0.63, p50=-0.40, p90=-0.24` | `eTemp p10=0.25, p50=0.40, p90=0.59` | **`boundary touching lush (plains/forest/stormwood/valley)=70.2%`** (`3,911/5,570`).
- **Mountains:** `Y>=126 total=35,684` | `mountains=81.6%`, `mirror_tarn=6.8%`, `static_moor=9.7%`, `stormwood=0.0%`.
- **Rivers (in-channel):** `total=14,428` | `submerged(<=62)=58.1%` | **`dry(>62)=41.9%`**.

### Adjacency Matrix (row % of boundary edges, 6 Seeds)

| Biome | `plains` | `forest` | `mounta` | `desert` | `ocean` | `driftc` | `static` | `stormw` | `lanter` | `mirror` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `plains` | 0.0% | 13.2% | 12.4% | 9.6% | 23.6% | 18.7% | 15.1% | 1.7% | 5.7% | 0.0% |
| `forest` | 39.5% | 0.0% | 0.3% | 0.0% | 0.5% | 3.7% | 14.8% | 9.4% | 31.7% | 0.0% |
| `mountains` | 44.4% | 0.3% | 0.0% | 0.2% | 0.0% | 0.0% | 40.7% | 0.0% | 1.0% | 13.3% |
| `desert` | 70.2% | 0.0% | 0.3% | 0.0% | 22.2% | 7.2% | 0.0% | 0.0% | 0.0% | 0.0% |
| `ocean` | 47.2% | 0.3% | 0.0% | 6.1% | 0.0% | 39.5% | 4.1% | 0.2% | 2.6% | 0.0% |
| `driftcoast` | 39.4% | 2.6% | 0.0% | 2.1% | 41.6% | 0.0% | 4.3% | 4.3% | 5.8% | 0.0% |
| `static_moor` | 30.0% | 9.8% | 22.5% | 0.0% | 4.1% | 4.0% | 0.0% | 22.6% | 0.5% | 6.4% |
| `stormwood` | 9.1% | 16.3% | 0.1% | 0.0% | 0.6% | 10.5% | 59.5% | 0.0% | 0.0% | 3.9% |
| `lantern_valley` | 27.3% | 50.9% | 1.4% | 0.0% | 6.2% | 13.2% | 1.1% | 0.0% | 0.0% | 0.0% |
| `mirror_tarn` | 0.0% | 0.0% | 48.0% | 0.0% | 0.0% | 0.0% | 42.2% | 9.8% | 0.0% | 0.0% |

### Real Chunk Surface Material Audit (Seed `20261223`)

- **`plains`** (`n=1536, wet=12.2%`): `grass=62.8%`, **`sand=35.3%`**, `gravel=1.0%`, `moss=0.8%`, `dirt=0.1%`
- **`forest`** (`n=1536, wet=0.1%`): `grass=77.9%`, `moss=12.7%`, **`sand=9.0%`**, `gravel=0.3%`, `dirt=0.1%`
- **`mountains`** (`n=1536, wet=4.6%`): `grass=31.1%`, `stone=21.2%`, `moss=18.1%`, `snow=15.7%`, `cobblestone=7.2%`
- **`desert`** (`n=1536, wet=23.3%`): **`sand=98.4%`**, `gravel=1.2%`, `grass=0.3%`
- **`ocean`** (`n=1536, wet=83.9%`): `sand=90.5%`, `gravel=9.5%`
- **`driftcoast`** (`n=1536, wet=5.1%`): **`gravel=52.7%`**, `sand=47.1%`, `grass=0.2%`
- **`static_moor`** (`n=1536, wet=5.9%`): `moss=70.6%`, `gravel=12.8%`, `grass=12.6%`, `sand=4.0%`
- **`stormwood`** (`n=1536, wet=0.0%`): **`moss=86.7%`**, `grass=10.0%`, `gravel=3.3%`
- **`lantern_valley`** (`n=1536, wet=0.3%`): `grass=96.3%`, `moss=1.9%`, `sand=1.1%`, `dirt=0.7%`
- **`mirror_tarn`** (`n=768, wet=0.0%`): `stone=56.6%`, `coarse_dirt=39.1%`, `andesite=2.2%`, `diorite=2.0%`, `moss=0.1%`

### Generated Diagnostic Maps (Isolated Scratch Directory)

- `seed_20261223_biomes.png` — Full 10-biome map; perimeter `static_moor` wall collar, `mirror_tarn` massif collar, broad `driftcoast` bands.
- `seed_20261223_ocean_coast.png` — Disconnected ocean pockets (magenta) + inland Driftcoast leakage >60m (red).
- `seed_20261223_landforms.png` — `mirror_tarn` non-basin (pink), `lantern_valley` open/flat (yellow), `static_moor` dry or steep (orange).
- `seed_20261223_boundaries_mismatch.png` — Red overlay across **58.35%** of the map where `BiomeVisualPalette` disagrees with `getBiomeV5()`.
- `seed_20261223_elevation.png`, `seed_20261223_slope.png`, `seed_20261223_climate.png`.
- `seed_20261223_v4_vs_v5.png` — V4 vs V5 comparison confirming V5 reduced salt-and-pepper noise without fixing landform/coastal semantics.
- `seed_8847291034_biomes_coast.png`, `seed_12345_biomes_coast.png` — Multi-seed visual cross-checks.

### Existing V5 In-Game Renders Inspected (`docs/screenshots/phase2.5/v5_phase2/`)

- [v5_09_driftcoast.png](screenshots/phase2.5/v5_phase2/v5_09_driftcoast.png) & [v5_10_ocean.png](screenshots/phase2.5/v5_phase2/v5_10_ocean.png): Massive flat dark gravel sheets capping coastal islands at `Y <= 64`, plus single-block underwater gravel dots.
- [v5_07_mirror_tarn.png](screenshots/phase2.5/v5_phase2/v5_07_mirror_tarn.png): Bare steep mountain flank up to a snowy peak — zero basin, zero tarn water.
- [v5_05_lantern_valley.png](screenshots/phase2.5/v5_phase2/v5_05_lantern_valley.png): Flat open meadow facing coastal/desert sand — zero valley walls or shelter.
- [v5_06_static_moor.png](screenshots/phase2.5/v5_phase2/v5_06_static_moor.png): Straight canyon-like river slice cutting through mossy upland next to a mountain wall.
- [v5_11_desert.png](screenshots/phase2.5/v5_phase2/v5_11_desert.png): Uniform sand flat with random 1-block gravel speckles and abrupt lush green grass border.
- [v5_01_dawnfield_plains.png](screenshots/phase2.5/v5_phase2/v5_01_dawnfield_plains.png): Straight **dry sand-lined trench** carved up a grassy slope by the river field.
- [v5_08_skyreach_timberline.png](screenshots/phase2.5/v5_phase2/v5_08_skyreach_timberline.png): Birch trees directly against a vertical stone cliff with checkerboard dirt/grass/stone slope artifacts (`maxSlope >= 2`).

---

## D. Root-Cause Analysis

### Confirmed Defects

1. **Zero coastal proximity / connectivity in `DriftcoastScoring`:**
   - [HybridTerrainV5Config.java](../engine/src/com/mcjournal/world/terrain/HybridTerrainV5Config.java#L228-L263) & [BiomeSampler.java](../engine/src/com/mcjournal/world/biome/BiomeSampler.java#L291-L300) deliberately exclude neighbor probing (`SMOOTH_CONT_ELEV`). Any dry column with `cont` in `[-0.30, -0.02]` and `elev < 72` earns the coastal bonus — regardless of whether ocean is 10 blocks or 1,200 blocks away.
2. **No connected marine classification in `OceanScoring`:**
   - [BiomeSampler.java](../engine/src/com/mcjournal/world/biome/BiomeSampler.java#L279-L290) checks only local `elev` and `cont`. Any low noise trough with `cont < 0.02` becomes `ocean`, splitting marine areas into isolated inland seas and capturing inland depressions.
3. **No basin, valley, relief, or slope inputs in `getBiomeV5()`:**
   - [BiomeSampler.java](../engine/src/com/mcjournal/world/biome/BiomeSampler.java#L244-L364) receives only `(wx, wz, preRiverElev, regionalMassif, climate)`. It cannot see `detail.valleyDepth()` (already computed in `RegionalTerrainV3.sampleDetail()`), local slope, `TPI`, drainage, or surrounding ridge shelter.
4. **Inverted/overbroad moisture & elevation bands:**
   - `StaticMoorScoring.DEFAULT` ([HybridTerrainV5Config.java](../engine/src/com/mcjournal/world/terrain/HybridTerrainV5Config.java#L317-L335)) sets `moist0 = -0.14` (dry uplands qualify), `elevLow0 = 74..88`, `elevHigh0 = 124..150`, and `bonus = -0.32` (stronger than every other non-ocean/mountain biome).
   - `StormwoodScoring.DEFAULT` ([HybridTerrainV5Config.java](../engine/src/com/mcjournal/world/terrain/HybridTerrainV5Config.java#L363-L381)) sets `elevLow0 = 63..72`, keeping "mountain woodland" down at `Y = 67..82`.
   - `DesertScoring.DEFAULT` ([HybridTerrainV5Config.java](../engine/src/com/mcjournal/world/terrain/HybridTerrainV5Config.java#L409-L425)) has no submerged/low-elevation guard (`elev <= 62`), leaving `23.34%` of desert underwater.
5. **Visual/terrain/client biome resolver divergence:**
   - [BiomeVisualPalette.java](../engine/src/com/mcjournal/client/BiomeVisualPalette.java#L204-L249) calls `climate.distanceSquared()` with raw temperature, no lapse rate, no elevation/massif, no smoothstep scoring, and old `ocean` `targetContinentalness = -0.52` instead of V5's `-0.58`.
   - [BiomeSampler.java](../engine/src/com/mcjournal/world/biome/BiomeSampler.java#L386-L423) (`sampleBlendedParams`) similarly ignores lapse/elevation/massif/V5 scoring.
   - [WorldSession.java](../engine/src/com/mcjournal/client/WorldSession.java#L497), [ParticleManager.java](../engine/src/com/mcjournal/client/ParticleManager.java#L518), and [StructurePlacementManager.java](../engine/src/com/mcjournal/world/structure/StructurePlacementManager.java#L202) bypass `TerrainGenerator.resolveBiomeAt()` and call legacy climate-only `getBiome()`.
6. **Surface material rules override biome identity:**
   - [TerrainGenerator.java](../engine/src/com/mcjournal/TerrainGenerator.java#L1002-L1016) forces `ID_GRAVEL` / `underwaterBlock` (`SAND`) on **every** column with `surfaceY <= SEA_LEVEL + 2` (high-freq noise `0.12` / `0.15`), causing gravel-capped islands (`52.7%` of Driftcoast), 1-block underwater dots, and inland sand (`35.3%` of `plains`).
7. **Noise zero-crossing rivers ignore drainage:**
   - [RegionalTerrainV3.java](../engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L291-L326) carves rivers where `Math.min(|rA|, |rB| * 1.12) < threshold` with `riverElevMask = 1 - smoothstep(72, 110, height)`. Where `riverStrength < 1.0`, the riverbed never reaches `Y <= 62`, leaving **41.9%** dry trenches.

### Potential Defects

- **Perimeter wall artifact:** Natural Boundary Shaping ([RegionalTerrainV3.java](../engine/src/com/mcjournal/world/terrain/RegionalTerrainV3.java#L329-L335)) raises all 4 edges to `Y ≈ 98–158`, guaranteeing `edgeCells = 0` for oceans and causing a world-spanning `static_moor` ring inside the border.
- **Historical test gaps:** [HybridTerrainV5IntegrationTest.java](../engine/src/com/mcjournal/test/HybridTerrainV5IntegrationTest.java) only asserts elevated edge ocean (`Y >= 72`), pre-river riverbeds not flipping to `ocean`, and "all 10 biomes exist". [BiomeEcologyV3Test.java](../engine/src/com/mcjournal/test/BiomeEcologyV3Test.java) only checks average elevation ordering (`ocean < coast < plains < moor < mountains`). **Neither test checks ocean connectivity, coastal distance, basin/valley morphology, wetness, desert transition, fragmentation, or visual-tint agreement.**
- **V5 vs V4 reconciliation:** Existing `v5_phase2` captures verified rendering/perf only; `CAL_FINAL_UPL` comments in [HybridTerrainV5Config.java](../engine/src/com/mcjournal/world/terrain/HybridTerrainV5Config.java#L25-L34) explicitly acknowledge zero-neighbor Driftcoast scoring and Mirror Tarn score retention as deliberate V5 trade-offs that now conflict with pre-E5.5/E6 ecological requirements.

### Intentional Design Decisions (Keep Unless Explicitly Changed)

- `BiomeRegistry.MAX_BIOMES = 10` cap (no 11th biome slot without explicit architecture change).
- V1–V4 frozen parity paths (`generationVersion < 5`) remain untouched; any E5.4 changes must be gated behind a new version or explicit approval on V5.
- Pre-river elevation feeding biome selection (prevents river-carved `ocean` stripes).
- Finite `2500×2500` natural mountain perimeter containment (adjust biome scoring or accept inland-sea topology explicitly).

---

## E. E5.4 Implementation Proposal (Scope & Proposed Targets)

> Proposed numerical targets below are **recommendations derived from the design intent and measured data**, not fabricated requirements. Existing tests remain untouched.

### 1. Coastal & Marine Geography
- **Changes:** Add a deterministic, seed-derived **low-res world geography map** (e.g., `250×250` or `125×125` cells at 10–20 block stride, cached per `TerrainGenerator` — tiny ~64 KB RAM, computed once in <50 ms) computing: (a) connected marine region mask from the deepest/largest `cont` basin, and (b) exact signed distance to connected marine shoreline. Restrict `driftcoast` strictly to the shore band (e.g., `0..48` blocks inland from connected ocean, `Y = 63..72`), and tag non-marine submerged basins for E5.5 rather than labeling them `ocean`. Fix shoreline gravel/sand capping (`Y <= SEA_LEVEL + 2`) to require actual adjacent water & lower-frequency clustered patches.
- **Affected:** New small pure-worldgen helper (e.g., `WorldGeographyField`), `BiomeSampler.java`, `HybridTerrainV5Config.java`, `TerrainGenerator.java`.
- **Dependencies:** Independent of E5.5 *for coastal distance*, but **produces the ocean mask E5.5 needs**.
- **Risk:** Must remain 100% deterministic, thread-safe, and order-independent (read-only immutable array after construction).
- **Proposed targets:** `driftcoast` ≥90% within 40–60 blocks of connected ocean (currently **19.1% / 23.6%**); shoreline `driftcoast` coverage ≥75% (currently **37.8%**); `ocean` connected ≥90% (currently **44.4%**); `driftcoast` gravel ≤20% (currently **52.7%**).

### 2. Landform-Dependent Biomes (`lantern_valley`, `mirror_tarn`, `static_moor`)
- **Changes:** Pass `detail.valleyDepth()` plus cheap coarse-grid **TPI (30/60m), slope, and 8-direction enclosure** (reusing the same cached geography map from §1 — zero extra per-column neighbor noise during chunk gen) into `getBiomeV5()`.
  - `lantern_valley`: require negative `TPI` / positive `valleyDepth` / directional enclosure (stop matching flat open lowlands).
  - `mirror_tarn`: require alpine basin concavity (`TPI <= -2` / enclosed ring) *for placement* in E5.4 — defer actual high-altitude water fill to **E5.5**.
  - `static_moor`: raise `moist0` above `0.0`, penalize steep slopes and convex ridges (`TPI > 0`), cap upper elevation below `Y ≈ 115–120`, and damp artificial perimeter-wall biome misclassification.
- **Affected:** `WorldGeographyField`, `BiomeSampler.java`, `HybridTerrainV5Config.java`, `RegionalTerrainV3.java`.
- **Proposed targets:** `lantern_valley` ≥60% sheltered/concave (currently **2.8%**); `mirror_tarn` ≥60% basin-like (currently **2.3%**); `static_moor` <5% `moist < 0` (currently **15.5%**), <15% steep (currently **35.4%**), and coverage reduced from `14.1%` into ~`5–9%`.

### 3. Moisture, Aridity & Surface Material Variety
- **Changes:** Prevent `desert` from occupying `Y <= 62` (except explicit shoreline); add arid surface layering (sand, coarse dirt/sandstone-style rock strata, exposed stone outcrops, subtle dune ridge relief) and dry-grass/scrub transition belt around desert edges using existing `coarse_dirt` + `dead_bush` + tinted grass. De-conflict `forest` vs `lantern_valley` and lift `stormwood` into cool wet montane slopes (`Y ≈ 76..118`) while breaking up its `86.7%` solid moss floor. Restrict `underwaterBlock = SAND` strictly to true shoreline columns (fixing `35.3%` inland sand in `plains`).
- **Affected:** `TerrainGenerator.java` (`generateChunkV4`), `HybridTerrainV5Config.java`, `BiomeSampler.java`.
- **Proposed targets:** `desert` submerged <5% (currently **23.3%**), non-sand arid variety ≥15–25% (currently **1.6%**); `plains` inland sand <10% (currently **35.3%**); `forest` coverage raised from `4.5%` toward `10–14%` with lower fragmentation.

### 4. Mountain & Elevation Transitions
- **Changes:** Strengthen `mountains` massif dominance at `Y >= 120` (reclaiming the `9.7%` lost to `static_moor`), add smooth alpine foothill slope/material grading to reduce the timberline checkerboard cliff (`v5_08_skyreach_timberline.png`), and ensure perimeter walls don't create unnatural square `static_moor` borders.
- **Affected:** `HybridTerrainV5Config.java`, `BiomeSampler.java`, `TerrainGenerator.java`.
- **Proposed targets:** `mountains` holds ≥90% of non-basin `Y >= 126` terrain (currently **81.6%**).

### 5. Biome Blending, Client & Structure Consistency
- **Changes:** Route **every** biome query on V3–V5 worlds through a single authoritative biome/weight source:
  - Fix [WorldSession.java](../engine/src/com/mcjournal/client/WorldSession.java#L497), [ParticleManager.java](../engine/src/com/mcjournal/client/ParticleManager.java#L518), and [StructurePlacementManager.java](../engine/src/com/mcjournal/world/structure/StructurePlacementManager.java#L202) to call `resolveBiomeAt()`.
  - Update [BiomeVisualPalette.sampleBlended()](../engine/src/com/mcjournal/client/BiomeVisualPalette.java#L204-L249) and `BiomeTintMap` to accept `TerrainGenerator` / V5-aware scoring weights (including lapse-adjusted temp, `oceanTargetContinentalness`, elevation, and massif) with smooth spatial/softmax blending so visual tints match actual terrain biomes.
  - Evaluate aligning `sampleBlendedParams()` carefully (changing it feeds back into terrain height).
- **Regression risks:** Changing `sampleBlendedParams()` alters heightfields and world seed layouts; keep version-gated (`V6` or approved `V5` revision).
- **Proposed targets:** `WorldSession` / `ParticleManager` / `StructurePlacementManager` **0%** mismatch vs `resolveBiomeAt()` (currently **58.35%**); `BiomeVisualPalette` dominant-weight mismatch <10–15% (currently **58.35%**).

---

## F. E5.5 Hydrology Dependencies

| Problem / Feature | Independent (Safe in E5.4) | Requires E5.5 Hydrology | Notes |
| :--- | :---: | :---: | :--- |
| Connected `ocean` mask & distance-to-coastline (`driftcoast`) | **Yes** | Shared foundation | E5.4 creates the marine mask; E5.5 consumes it as river-mouth sink target |
| Fixing dry-ocean cells (`Y=63..71`), gravel caps & inland sand | **Yes** | — | Pure surface/scoring rules |
| Aligning `WorldSession`, `ParticleManager`, `StructurePlacementManager`, `BiomeVisualPalette` | **Yes** | — | Zero hydrology dependency |
| `desert` surface variety, dry margins & submerged guard | **Yes** | Oasis/wadi pools (optional) | Base arid biome works without hydrology |
| `mountains` upper dominance, `stormwood` elevation, `forest` recovery | **Yes** | — | Pure elevation/climate/massif tuning |
| `lantern_valley` terrain shelter (`TPI` / `valleyDepth`) | **Yes** | Valley streams | Landform classification ready before E5.5; streams flow through it in E5.5 |
| **`mirror_tarn` glacial lakes (actual water above `Y=62`)** | Basin detection only | **YES — Hard dep** | Cannot place genuine elevated alpine lake water without E5.5 multi-level water bodies |
| **Distinguishing inland lakes from `ocean`** | Coarse mask tagging | **YES — Hard dep** | E5.5 defines water-body identity & surface elevation |
| **`static_moor` true wetness / water retention / peat pools** | Slope/TPI/moist proxy | **YES — Joint** | Flow accumulation / wetness index in E5.5 makes moor placement physically accurate |
| **41.9% dry carved river trenches** | **Do not hack in E5.4** | **YES — Hard dep** | Replacing zero-crossing noise rivers with drainage-routed rivers is core E5.5 scope |

---

## G. Recommended Implementation Order

1. **Decision Gate (before coding):** Confirm whether E5.4 targets a new `generationVersion = 6` (preserving V5 saves/hashes) or updates V5 in place, and confirm whether finite-world perimeter walls should stay landlocked (making "ocean" an inland sea).
2. **Stage 1 — Authoritative Biome Lookup & Blending Consistency (§5, low risk):** Fix `WorldSession`, `ParticleManager`, `StructurePlacementManager` to use `resolveBiomeAt()`, and add V5-aware smooth blending to `BiomeVisualPalette`/`BiomeTintMap`.
3. **Stage 2 — Cached Coarse `WorldGeographyField` (§1 & §2 foundation):** Build immutable deterministic coarse grid (connected marine mask, coast distance, `TPI`, slope, directional enclosure, inland-basin flag) computed once per world seed.
4. **Stage 3 — Biome Scoring Rebalance (§1–§4):** Wire `WorldGeographyField` + `detail.valleyDepth()` into `getBiomeV5()` to fix `driftcoast`, `ocean`, `static_moor`, `lantern_valley`, `mirror_tarn` (basin-ready), `stormwood`, `forest`, `desert`, and `mountains` **in one unified pass** so thresholds aren't tuned twice.
5. **Stage 4 — Surface Material & Transition Polish (§1, §3, §4):** Fix `Y<=64` gravel caps, underwater speckle dots, inland `SAND` bleed, desert arid variety/margins, and mountain timberline slope transitions.
6. **Stage 5 — Automated Geography Acceptance Suite + Re-Run Audit:** Add permanent assertions for ocean connectivity, coastal distance, landform enclosure, surface consistency, and tint mismatch across the 6 seeds, plus visual captures.
7. **Stage 6 — E5.5 Hydrology:** Consume E5.4's marine mask, basin flags, and sheltered valleys for drainage-routed rivers, multi-elevation alpine lakes (`mirror_tarn`), inland lakes vs. oceans, and wetness/flow accumulation (`static_moor`).
