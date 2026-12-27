# Journal-MC — Milestone Dependencies & Shared-System Coordination

> Companion to [DEVELOPMENT_ROADMAP.md](DEVELOPMENT_ROADMAP.md) and [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md).
> **Branch:** `main` only. **Execution:** strictly sequential (`E1 → V1 → E2 → V2 → E3 → V3 → E4 → V4 → E5 → E6`). Only one milestone may be active at a time.

---

## 1. Sequential Execution & Dependency Graph

```mermaid
flowchart LR
    E1["E1: Chunk Ownership\n& Memory Efficiency"]
    V1["V1: Vegetation\nIdentity"]
    E2["E2: Mesh\nScheduling"]
    V2["V2: Block\nIdentity"]
    E3["E3: Chunk Streaming\nStability"]
    V3["V3: Terrain\n& Biomes"]
    E4["E4: World\nReliability"]
    V4["V4: Environmental\nRefinement"]
    E5["E5: Resource\nInfrastructure"]
    E6["E6: Final\nVerification"]

    E1 --> V1 --> E2 --> V2 --> E3 --> V3 --> E4 --> V4 --> E5 --> E6

    E1 -. "memory headroom &\nMeshData accounting" .-> V1
    E1 -. "unified ChunkMesher\npublication contract" .-> E2
    V1 -. "real canopy cutout\nrebuild cost" .-> E2
    V1 -. "final bark/leaf/plant\nroster" .-> V2
    V1 -. "extensible species\nbuilders" .-> V3
    E2 -. "reduced CPU contention\n& queue stability" .-> E3
    V2 -. "material tiles &\nslot conventions" .-> V3
    E3 -. "cross-thread save ordering\n& streaming stability" .-> E4
    E3 -. "fast gen/save under\nsustained travel" .-> V3
    V3 -. "full biome roster &\nelevation profiles" .-> V4
    V3 -. "generationVersion /\nmetadata schema" .-> E4
    V4 -. "final shaders, FBOs\n& asset set" .-> E5
    E4 -. "world shutdown &\nbackup hooks" .-> E5
```

Solid arrows show the **mandatory sequential implementation order**; dashed arrows show **technical data/contract dependencies** explaining why each milestone sits where it does.

---

## 2. Why This Exact Sequence Matters

| Transition | Coupling Reason | What Breaks If Reordered |
| :--- | :--- | :--- |
| **E1 → V1** | E1 removes 12 legacy mesh arrays (−57.4% `MeshData` bytes) and locks down ownership/publication. | Building denser organic trees before E1 doubles wasted cutout array memory and muddies before/after profiling. |
| **V1 → E2** | V1 establishes the real post-overhaul cutout/leaf vertex cost per forest chunk. | Scheduling/coalescing thresholds tuned on old sparse lollipop trees may be miscalibrated for organic canopies. |
| **E2 → V2** | E2 stabilizes rebuild frequency and eliminates ~37–49% stale mesh churn. | Tuning materials and inspecting visuals across streaming borders is cleaner once rebuild scheduling settles. |
| **V2 → E3** | V2 finalizes block material slots (including Birch Log top) and texture atlas behavior. | Keeps visual asset churn out of persistence/streaming benchmarks. |
| **E3 → V3** | E3 resolves cross-thread save ordering, unload queue deduplication, and `fsync`/queue pressure. | Richer biomes and noise rivers increase generation/save diversity — E3 ensures streaming holds up first. |
| **V3 → E4** | V3 settles `MAX_BIOMES` roster and whether `generationVersion = 2` is introduced. | E4's backup/restore and metadata reconciliation should cover the final `WorldMetadata` / `generationVersion` schema. |
| **E4 → V4** | E4 locks down save/backup/lock/shutdown hooks and world-loading UX. | Final environmental calibration (V4) runs against finalized worlds, biomes (V3), blocks (V2), and trees (V1). |
| **V4 → E5** | V4 finalizes the exact set of shaders, FBOs, textures, and particle buffers. | Consolidating GPU resource cleanup before V4 finishes causes rework on newly tweaked shaders/buffers. |
| **E5 → E6** | E5 guarantees clean resource lifecycle, leak-free teardown, and fallback diagnostics. | Final soak/memory/cross-platform verification (E6) is only meaningful once every subsystem is stable. |

---

## 3. Shared Files & Cross-Milestone Coordination Matrix

Files touched by **multiple** milestones carry the highest conflict and regression risk. Never carry unfinished edits in these files across milestones.

| Shared File | Milestones Touching It | Coordination Contract / Constraint |
| :--- | :--- | :--- |
| [TerrainGenerator.java](engine/src/com/mcjournal/TerrainGenerator.java) | **V1**, **V3** | **V1** extracts tree/vegetation placement cleanly without changing base height/climate math. **V3** modifies height/rivers/biome-driven rules (and coordinates `generationVersion`). Check `FastNoiseLiteIntegrationTest` SHA-256 parity before either edit. |
| [ChunkMeshBuilder.java](engine/src/com/mcjournal/ChunkMeshBuilder.java) | **E1**, **V1**, **V2** | **E1** finalizes interleaved-only `MeshData` (stride 13 = 52 B). **V1** preserves `packFoliageChannel(speciesIdx, skyVis)` margin and monitors cutout vertex growth. **V2** updates slot lookups/face conventions without re-introducing legacy arrays. |
| [GreedySliceMesher.java](engine/src/com/mcjournal/GreedySliceMesher.java) | **E1**, **V2** | Preserve `packKey` 34/64-bit layout (stateId, rot, 4×AO, 4×skyVis), `AO_CURVE`, and `getTileBounds` UV epsilon (`0.5 / ATLAS_SIZE`). |
| [ChunkManager.java](engine/src/com/mcjournal/ChunkManager.java) | **E1**, **E2**, **E3**, **E6** | **E1** owns immutable accessor snapshots + `flushDirtyChunks()` routing. **E2** owns neighbor coalescing & worker scheduling (removing `getWorkerExecutorForTest()` dependency). **E3** owns queue backpressure & unload stability. Never edit `ChunkManager` for visual milestones (V1–V4). |
| [ChunkMesher.java](engine/src/com/mcjournal/ChunkMesher.java) | **E1**, **E2**, **E3** | Preserve atomic `chunkStatuses.compute` claim, chunk-identity check, and revision check across all three engine milestones. |
| [Chunk.java](engine/src/com/mcjournal/Chunk.java) | **E1**, **E3** | Keep `VoxelSnapshot` immutable and `stateIds` guarded by `stateLock`. Coordinate E1's `meshRevision`-under-`stateLock` fix before E3 touches save ordering. |
| [ChunkPersistence.java](engine/src/com/mcjournal/ChunkPersistence.java) | **E1**, **E3**, **E4**, **E6** | Preserve unified `beginSave`/`completeSave`, immediate rejection rollback, `Error` rethrow, deadlock guard, and controlled `shutdownAndFlush()`. |
| [RegionFile.java](engine/src/com/mcjournal/RegionFile.java) | **E3**, **E4**, **E6** | Preserve PR 5 `JMCR` V2 CRC32 + 240 B `.jmc.journal` 6-step durability boundary. Any E3 batching/group-commit must pass all `RegionJournalRecoveryTest` crash points. |
| [WorldSaveManager.java](engine/src/com/mcjournal/client/WorldSaveManager.java) & [WorldSession.java](engine/src/com/mcjournal/client/WorldSession.java) | **E1** *(`82006b7`)*, **E4**, **E6** | Preserve UUID per-world storage (`saves/<worldId>/`), path-traversal/symlink guards, non-destructive migration, and `WorldShutdownReport`. **E4** adds backups, restore, locking, and executor shutdown. |
| [Biome.java](engine/src/com/mcjournal/world/biome/Biome.java) & [BiomeRegistry.java](engine/src/com/mcjournal/world/biome/BiomeRegistry.java) | **V1**, **V3** | Keep completely free of rendering/GL imports. Keep `MAX_BIOMES = 10` enforced. Add species weights/properties cleanly without breaking existing `Biome.builder(...)` tests. |
| [BiomeVisualPalette.java](engine/src/com/mcjournal/client/BiomeVisualPalette.java) | **V2**, **V3**, **V4** | **V2** ensures block albedo stays neutral enough for tint multiplication. **V3** adds palette entries for every new biome ID. **V4** calibrates final sky/fog/water/warm harmony. |
| [BlockType.java](engine/src/com/mcjournal/block/BlockType.java) & [Blocks.java](engine/src/com/mcjournal/block/Blocks.java) | **V1**, **V2**, **V3** | Never alter existing `legacyId` values or serialized `BlockState` names (breaks saved `.jmc` regions). Keep `Birch Log` ring slot addition backward-compatible. |
| [TextureAtlas.java](engine/src/com/mcjournal/client/TextureAtlas.java) & [MaterialAtlasLoader.java](engine/src/com/mcjournal/client/MaterialAtlasLoader.java) | **V2**, **E5** | **V2** fills/maps atlas slots in the existing `8×8` (`512×512`) grid. **E5** hardens idempotent `cleanup()` and missing/corrupt fallback diagnostics. |
| [GameRenderer.java](engine/src/com/mcjournal/client/GameRenderer.java) & [RenderingConfig.java](engine/src/com/mcjournal/client/RenderingConfig.java) | **V4**, **E5**, **E6** | **V4** calibrates existing M1–M8 parameters and keeps all toggles working. **E5** audits ordered/idempotent `cleanup()` across all 11 owned renderers. |
| [ShaderProgram.java](engine/src/com/mcjournal/client/ShaderProgram.java) | **V4**, **E5** | **V4** only adjusts GLSL uniforms/shaders if needed; **E5** hardens compile/link cleanup, double-delete safety, and missing-uniform warnings. |
| `chunk_vertex.glsl` / `chunk_fragment.glsl` / `shadow_vertex.glsl` | **V1**, **V2**, **V4**, **E5** | **CRITICAL:** `chunk_vertex.glsl` and `shadow_vertex.glsl` must keep identical M5 foliage wind-sway math and `packFoliageChannel` unpacking (`speciesIdx * 2.0 + skyVis`) so shadows stay locked to swaying canopies! |
| [ParticleManager.java](engine/src/com/mcjournal/client/ParticleManager.java) | **V3**, **V4**, **E5** | Keep ambient pool bounded (`MAX_AMBIENT_PARTICLES = 256`, single instanced draw). **V4** aligns species/biome colors; **E5** verifies `memFree` + idempotent cleanup. |
| [MasterTestSuite.java](engine/src/com/mcjournal/test/MasterTestSuite.java) | **E1–E6**, **V1–V4** | Add new regression suites cleanly; keep `--headless` CI-safe (no GLFW/OpenGL calls in headless suites). |

---

## 4. Critical Inter-System Budget Constraints

1. **Trees vs Mesh Memory & Shadow Cost (V1 ↔ E1, E2, V4):** Every exposed leaf face emits 4 verts / 6 indices (208 B vertices + 24 B indices = `232 B/face`) in both the cutout render pass **and** the directional shadow depth pass. Organic canopies must stay compact enough that forest chunks remain comfortably within HP Victus RAM and 60 FPS GPU budgets.
2. **Block Materials vs Atlas & M7 Tinting (V2 ↔ V3, V4, E5):** Keep the `8×8` (`512×512`) atlas grid (`~1.33 MiB` VRAM with mipmaps) unless explicitly approved to expand. Base grass/leaf tiles must be brightness-neutral so `BiomeVisualPalette` tints never clip or muddy colors.
3. **Biomes vs Determinism & Persistence (V3 ↔ E3, E4):** Any biome/terrain change that alters `computeHeight()` or surface palettes must respect `WorldConfiguration.generationVersion` so existing saved worlds are not silently corrupted with cliff walls at chunk borders between old and newly generated chunks.
4. **Streaming Speed vs Crash Durability (E3 ↔ E4):** Any persistence throughput optimization in E3 must preserve PR 5's `RegionFile` crash-recovery guarantee (`COMT` durability boundary before `.jmc` header checkpoint) verified by `RegionJournalRecoveryTest`.
5. **Visual Polish vs Laptop GPU Frame Budget (V4 ↔ E6):** Do not add costly extra full-screen passes (e.g., SSR, volumetric raymarching, 4-cascade CSM) without explicit approval and HP Victus frame-time measurements proving headroom.

---

## 5. Sequential Execution Rules (Mandatory)

1. **One milestone at a time:** No code for milestone *N+1* until milestone *N* passes all gates in [MILESTONE_ACCEPTANCE.md](MILESTONE_ACCEPTANCE.md) and is explicitly approved by the user.
2. **`main` branch only:** Never create feature branches, switch branches, or use worktrees.
3. **No speculative refactors:** Every diff hunk must trace back to an identified weakness or explicit requirement of the active milestone.
4. **Baseline before edit:** Capture `perfBaseline` and/or `VisualCaptureHarness` *before* modifying code in every milestone that touches performance or visuals.
5. **Review before commit:** Run full required gates, inspect `git diff`, report results, wait for explicit approval, commit only that milestone on `main`, and never push without explicit permission.
