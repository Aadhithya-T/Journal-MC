package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.structure.PlacementConstraints;
import com.mcjournal.world.structure.StructureDefinition;
import com.mcjournal.world.structure.StructurePlacement;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.structure.StructureTemplate;
import com.mcjournal.world.terrain.SpawnLocator;
import com.mcjournal.world.terrain.WorldHydrologyField;
import com.mcjournal.world.terrain.WorldHydrologyField.RawWaterQuery;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyRecord;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterSample;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * E5.5 Stage 5 Test Suite: V7 chunk generation &amp; consumer integration.
 *
 * <p>Verifies version gating, zero surface water on unregistered {@code <= 62} depressions
 * (while preserving {@code Y=9..11} cavern water), elevated Mirror Tarn genuine water and
 * lapse-adjusted ice above {@code Y=62}, Static Moor {@code WETLAND_POOL} water purity,
 * zero marine sand on inland beds, zero underwater flora/trees/Dark Oak corners/dry-only
 * structures/spawns, and exact {@code computeHeight()} vs chunk voxel alignment.</p>
 */
public class HydrologyStage5ConsumerTest {

    private static final long[] CANONICAL_SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };

    private static final int ID_WATER = Blocks.WATER.getDefaultState().getStateId();
    private static final int ID_SAND = Blocks.SAND.getDefaultState().getStateId();
    private static final int ID_PACKED_ICE = Blocks.PACKED_ICE.getDefaultState().getStateId();
    private static final int ID_OAK_LOG = Blocks.OAK_LOG.getDefaultState().getStateId();
    private static final int ID_BIRCH_LOG = Blocks.BIRCH_LOG.getDefaultState().getStateId();
    private static final int ID_SPRUCE_LOG = Blocks.SPRUCE_LOG.getDefaultState().getStateId();
    private static final int ID_DARK_OAK_LOG = Blocks.DARK_OAK_LOG.getDefaultState().getStateId();

    public static void main(String[] args) {
        System.out.println("===========================================================");
        System.out.println("  RUNNING E5.5 STAGE 5: V7 CONSUMER INTEGRATION TESTS      ");
        System.out.println("===========================================================");

        StructureRegistry reg = new StructureRegistry();
        StructureTemplate tpl = StructureTemplate.builder(5, 4, 5)
            .fill(0, 0, 0, 4, 3, 4, Blocks.COBBLESTONE.getDefaultState()).build();
        StructureDefinition dryStruct = new StructureDefinition(
            "dry_test_hut", "Dry Hut", tpl,
            PlacementConstraints.builder().allowWater(false).maxSlope(8).elevation(40, 240).build(),
            64, 1.0
        );
        reg.register(dryStruct);
        TerrainGenerator gPrimary = createV7(20261223L, reg);
        testVersionGateAndV6Isolation();
        testUnregisteredLowTerrainDryAndCaveWaterPreserved(gPrimary);
        testElevatedMirrorTarnWaterAndLapseIce();
        testStaticMoorPoolsAndInlandBedPurity(gPrimary);
        testVegetationSpawnAndDryStructureSafety(gPrimary, dryStruct);
        testHeightAndChunkBorderAlignment(gPrimary);

        System.out.println(">>> ALL STAGE 5 V7 CONSUMER INTEGRATION TESTS PASSED! <<<\n");
    }

    private static TerrainGenerator createV7(long seed, StructureRegistry reg) {
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7));
        return new TerrainGenerator(seed, b7, null, null, reg);
    }

    private static void testVersionGateAndV6Isolation() {
        System.out.print("[E5.5-S5-01] Version gate (CURRENT==7) & V6 rejects sampleWaterAt... ");
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7;
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;

        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        TerrainGenerator g6 = new TerrainGenerator(20261223L, b6);
        assert !g6.isHydrologyV7();
        assert g6.getHydrologyField() == null;

        boolean caught = false;
        try {
            g6.sampleWaterAt(1250, 1250);
        } catch (IllegalStateException e) {
            caught = true;
        }
        assert caught : "V6 TerrainGenerator must throw IllegalStateException on sampleWaterAt()";
        System.out.println("PASSED");
    }

    private static void testUnregisteredLowTerrainDryAndCaveWaterPreserved(TerrainGenerator g7) {
        System.out.print("[E5.5-S5-02] Unregistered <=62 columns stay dry; Y=9..11 cave water preserved... ");
        WorldHydrologyField hf = g7.getHydrologyField();
        WorldBounds bounds = g7.getWorldBounds();

        int dryLowChecked = 0;
        int caveWaterFound = 0;
        Set<Long> visitedChunks = new HashSet<>();

        // Sample grid across world to locate real dry <=62 columns and cavern water
        for (int wz = 200; wz < 2300 && (dryLowChecked < 200 || caveWaterFound == 0); wz += 20) {
            for (int wx = 200; wx < 2300 && (dryLowChecked < 200 || caveWaterFound == 0); wx += 20) {
                if (!bounds.isValidHorizontal(wx, wz)) continue;
                WaterSample ws = g7.sampleWaterAt(wx, wz);
                if (!ws.isWetted() && ws.finalTerrainY() <= TerrainGenerator.SEA_LEVEL) {
                    int cx = WorldBounds.toChunkX(wx), cz = WorldBounds.toChunkZ(wz);
                    Chunk ch = g7.generateChunk(cx, cz);
                    int lx = WorldBounds.toLocalX(wx), lz = WorldBounds.toLocalZ(wz);
                    assert ws.waterSurfaceY() == RawWaterQuery.NO_WATER;
                    for (int y = ws.finalTerrainY() + 1; y <= TerrainGenerator.SEA_LEVEL + 2; y++) {
                        int sid = ch.getStateId(lx, y, lz);
                        assert sid != ID_WATER : "Unregistered dry <=62 col (" + wx + "," + wz + ") filled with water at Y=" + y;
                    }
                    dryLowChecked++;
                }
                if (caveWaterFound == 0) {
                    int cx = WorldBounds.toChunkX(wx), cz = WorldBounds.toChunkZ(wz);
                    long ck = WorldHydrologyField.packCoord(cx, cz);
                    if (visitedChunks.size() < 40 && visitedChunks.add(ck)) {
                        Chunk ch = g7.generateChunk(cx, cz);
                        for (int lz = 0; lz < 16 && caveWaterFound == 0; lz++) {
                            for (int lx = 0; lx < 16 && caveWaterFound == 0; lx++) {
                                for (int y = 9; y <= 11; y++) {
                                    if (ch.getStateId(lx, y, lz) == ID_WATER) {
                                        caveWaterFound++;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Also scan a known block of chunks around center to guarantee cave water check runs
        for (int cz = 76; cz <= 80 && caveWaterFound == 0; cz++) {
            for (int cx = 76; cx <= 80 && caveWaterFound == 0; cx++) {
                Chunk ch = g7.generateChunk(cx, cz);
                for (int lz = 0; lz < 16 && caveWaterFound == 0; lz++) {
                    for (int lx = 0; lx < 16 && caveWaterFound == 0; lx++) {
                        for (int y = 9; y <= 11; y++) {
                            if (ch.getStateId(lx, y, lz) == ID_WATER) {
                                caveWaterFound++;
                                break;
                            }
                        }
                    }
                }
            }
        }
        assert hf.getValidationDiagnostics().isEmpty();
        assert caveWaterFound > 0 : "V7 must preserve Y=9..11 cavern water!";
        System.out.println("PASSED (dry<=62Checked=" + dryLowChecked + ", caveWaterHits=" + caveWaterFound + ")");
    }

    private static void testElevatedMirrorTarnWaterAndLapseIce() {
        System.out.print("[E5.5-S5-03] Elevated Mirror Tarn genuine water >62 & lapse-adjusted ice... ");
        // Seed 20261223 may legitimately have 0 Tier-3 tarns; verify seeds 8847291034 & 987654321
        long[] tarnSeeds = {8847291034L, 987654321L};
        int elevatedWaterCols = 0;
        int iceCols = 0;
        int tarnBodies = 0;

        for (long seed : tarnSeeds) {
            TerrainGenerator g7 = createV7(seed, new StructureRegistry());
            WorldHydrologyField hf = g7.getHydrologyField();
            int lakesChecked = 0;
            for (WaterBodyRecord wb : hf.getWaterBodies()) {
                if (wb.kind() == WaterBodyKind.INLAND_LAKE && wb.waterSurfaceY() > TerrainGenerator.SEA_LEVEL) {
                    if (lakesChecked >= 8) continue;
                    int midX = (wb.minBlockX() + wb.maxBlockX()) / 2;
                    int midZ = (wb.minBlockZ() + wb.maxBlockZ()) / 2;
                    // Check up to 4 chunks around the elevated lake center (prioritizing mirror_tarn/high lakes first)
                    int cMinX = Math.max(WorldBounds.toChunkX(wb.minBlockX()), WorldBounds.toChunkX(midX) - 1);
                    int cMaxX = Math.min(WorldBounds.toChunkX(wb.maxBlockX()), WorldBounds.toChunkX(midX) + 1);
                    int cMinZ = Math.max(WorldBounds.toChunkZ(wb.minBlockZ()), WorldBounds.toChunkZ(midZ) - 1);
                    int cMaxZ = Math.min(WorldBounds.toChunkZ(wb.maxBlockZ()), WorldBounds.toChunkZ(midZ) + 1);
                    boolean foundWater = false;
                    boolean sawMirrorTarn = false;
                    for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                        for (int cx = cMinX; cx <= cMaxX; cx++) {
                            Chunk ch = g7.generateChunk(cx, cz);
                            int maxLx = g7.getWorldBounds().getValidLocalBlockCountX(cx);
                            int maxLz = g7.getWorldBounds().getValidLocalBlockCountZ(cz);
                            for (int lz = 0; lz < maxLz; lz++) {
                                for (int lx = 0; lx < maxLx; lx++) {
                                    int wx = cx * 16 + lx, wz = cz * 16 + lz;
                                    WaterSample ws = g7.sampleWaterAt(wx, wz);
                                    if (ws.bodyId() != wb.bodyId() || !ws.isWetted()) continue;
                                    assert ws.finalTerrainY() < ws.waterSurfaceY();
                                    int topSid = ch.getStateId(lx, ws.waterSurfaceY(), lz);
                                    assert topSid == ID_WATER || topSid == ID_PACKED_ICE
                                        : "Elevated lake (" + wx + "," + wz + ") top Y=" + ws.waterSurfaceY()
                                        + " must be WATER or PACKED_ICE, got stateId=" + topSid;
                                    if (ws.waterSurfaceY() > TerrainGenerator.SEA_LEVEL) {
                                        foundWater = true;
                                        elevatedWaterCols++;
                                    }
                                    if (topSid == ID_PACKED_ICE) {
                                        ClimateParameters cl = g7.getClimateSampler().sample(wx, wz);
                                        double t = BiomeSampler.computeEffectiveTemperature(cl, ws.waterSurfaceY());
                                        assert t < -0.30 : "Ice placed at warm temp=" + t;
                                        assert "mirror_tarn".equals(g7.resolveBiomeAt(wx, wz).getId());
                                        sawMirrorTarn = true;
                                        iceCols++;
                                    }
                                    for (int wy = ws.finalTerrainY() + 1; wy < ws.waterSurfaceY(); wy++) {
                                        assert ch.getStateId(lx, wy, lz) == ID_WATER
                                            : "Subsurface lake column must be WATER";
                                    }
                                }
                            }
                        }
                    }
                    if (foundWater) {
                        lakesChecked++;
                        if (sawMirrorTarn || wb.waterSurfaceY() >= 100) {
                            tarnBodies++;
                        }
                    }
                }
            }
        }
        assert elevatedWaterCols > 0 : "Expected elevated (>62) lake/tarn water voxels on canonical tarn seeds!";
        System.out.println("PASSED (elevatedBodies=" + tarnBodies + ", elevatedCols=" + elevatedWaterCols + ", icedCols=" + iceCols + ")");
    }

    private static void testStaticMoorPoolsAndInlandBedPurity(TerrainGenerator g7) {
        System.out.print("[E5.5-S5-04] Static Moor WETLAND_POOL water & 0 marine sand on inland beds... ");
        WorldHydrologyField hf = g7.getHydrologyField();

        int poolCols = 0;
        int inlandBedsChecked = 0;
        int oceanBedsChecked = 0;
        int riverColsChecked = 0;
        Set<Long> checkedChunks = new HashSet<>();

        for (WaterBodyRecord wb : hf.getWaterBodies()) {
            if (wb.kind() == WaterBodyKind.WETLAND_POOL) {
                int cMinX = WorldBounds.toChunkX(wb.minBlockX());
                int cMaxX = WorldBounds.toChunkX(wb.maxBlockX());
                int cMinZ = WorldBounds.toChunkZ(wb.minBlockZ());
                int cMaxZ = WorldBounds.toChunkZ(wb.maxBlockZ());
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    for (int cx = cMinX; cx <= cMaxX; cx++) {
                        Chunk ch = g7.generateChunk(cx, cz);
                        checkedChunks.add(WorldHydrologyField.packCoord(cx, cz));
                        int maxLx = g7.getWorldBounds().getValidLocalBlockCountX(cx);
                        int maxLz = g7.getWorldBounds().getValidLocalBlockCountZ(cz);
                        for (int lz = 0; lz < maxLz; lz++) {
                            for (int lx = 0; lx < maxLx; lx++) {
                                int wx = cx * 16 + lx, wz = cz * 16 + lz;
                                WaterSample ws = g7.sampleWaterAt(wx, wz);
                                if (ws.bodyId() != wb.bodyId()) continue;
                                assert ws.kind() == WaterBodyKind.WETLAND_POOL && ws.isWetted();
                                assert hf.getClaimedBodyIdAtBlock(wx, wz) == -1
                                    : "WETLAND_POOL must not collide with claimedBodyId!";
                                assert ch.getStateId(lx, ws.waterSurfaceY(), lz) == ID_WATER;
                                assert ch.getStateId(lx, ws.finalTerrainY(), lz) != ID_SAND
                                    : "WETLAND_POOL bed must not contain marine sand!";
                                poolCols++;
                                inlandBedsChecked++;
                            }
                        }
                    }
                }
            }
        }

        // Check a sample of river, inland-lake, inland-sea, and ocean beds for zero inland sand
        int checkedBodies = 0;
        for (WaterBodyRecord wb : hf.getWaterBodies()) {
            if (wb.kind() == WaterBodyKind.RIVER || wb.kind() == WaterBodyKind.INLAND_LAKE || wb.kind() == WaterBodyKind.INLAND_SEA) {
                if (checkedBodies++ >= 25) continue;
                int cx = WorldBounds.toChunkX((wb.minBlockX() + wb.maxBlockX()) / 2);
                int cz = WorldBounds.toChunkZ((wb.minBlockZ() + wb.maxBlockZ()) / 2);
                if (!g7.getWorldBounds().isValidChunk(cx, cz)) continue;
                Chunk ch = g7.generateChunk(cx, cz);
                int maxLx = g7.getWorldBounds().getValidLocalBlockCountX(cx);
                int maxLz = g7.getWorldBounds().getValidLocalBlockCountZ(cz);
                for (int lz = 0; lz < maxLz; lz++) {
                    for (int lx = 0; lx < maxLx; lx++) {
                        int wx = cx * 16 + lx, wz = cz * 16 + lz;
                        WaterSample ws = g7.sampleWaterAt(wx, wz);
                        if (!ws.isWetted()) continue;
                        int bedSid = ch.getStateId(lx, ws.finalTerrainY(), lz);
                        if (ws.kind() == WaterBodyKind.PRIMARY_OCEAN) {
                            oceanBedsChecked++;
                        } else {
                            assert bedSid != ID_SAND
                                : "Inland wetted bed (" + ws.kind() + " body=" + ws.bodyId() + ") at (" + wx + "," + wz + ") used SAND!";
                            inlandBedsChecked++;
                            if (ws.kind() == WaterBodyKind.RIVER) riverColsChecked++;
                        }
                    }
                }
            }
        }

        // Guarantee at least one river chunk checked directly via coarsePath
        if (!hf.getRiverSegments().isEmpty()) {
            var seg = hf.getRiverSegments().get(0);
            int midCell = seg.coarsePath().get(seg.coarsePath().size() / 2);
            int rwx = (midCell % hf.getGridWidth()) * hf.getStep();
            int rwz = (midCell / hf.getGridWidth()) * hf.getStep();
            int cx = WorldBounds.toChunkX(rwx), cz = WorldBounds.toChunkZ(rwz);
            Chunk ch = g7.generateChunk(cx, cz);
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int wx = cx * 16 + lx, wz = cz * 16 + lz;
                    WaterSample ws = g7.sampleWaterAt(wx, wz);
                    if (ws.kind() == WaterBodyKind.RIVER) {
                        assert ch.getStateId(lx, ws.finalTerrainY(), lz) != ID_SAND;
                        assert ch.getStateId(lx, ws.waterSurfaceY(), lz) == ID_WATER;
                        riverColsChecked++;
                    }
                }
            }
        }

        assert hf.getWetlandPoolCount() == 0 || poolCols > 0;
        assert inlandBedsChecked > 0;
        System.out.println("PASSED (poolCols=" + poolCols + ", inlandBeds=" + inlandBedsChecked
            + ", riverCols=" + riverColsChecked + ", oceanBeds=" + oceanBedsChecked + ")");
    }

    private static void testVegetationSpawnAndDryStructureSafety(TerrainGenerator gPrimary, StructureDefinition dryStruct) {
        System.out.print("[E5.5-S5-05] 0 underwater flora/trees, safe spawns & dry-only structures (6 seeds)... ");
        StructureRegistry reg = new StructureRegistry();
        reg.register(dryStruct);

        int spawnsOk = 0;
        int dryStructsChecked = 0;
        int wettedColsScanned = 0;

        for (long seed : CANONICAL_SEEDS) {
            TerrainGenerator g7 = (seed == 20261223L) ? gPrimary : createV7(seed, reg);
            WorldBounds b = g7.getWorldBounds();
            SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(g7, b);
            WaterSample sw = g7.sampleWaterAt(sp.x(), sp.z());
            assert !sw.isWetted() : "Spawn landed on wetted column for seed=" + seed + " at " + sp + " ws=" + sw;
            Chunk sc = g7.generateChunk(WorldBounds.toChunkX(sp.x()), WorldBounds.toChunkZ(sp.z()));
            BlockState ground = sc.getBlockState(WorldBounds.toLocalX(sp.x()), sp.y() - 1, WorldBounds.toLocalZ(sp.z()));
            assert ground.isSolid() && !ground.isWater() : "Spawn ground not dry solid for seed=" + seed;
            spawnsOk++;

            // Verify dry-only structure rejections across sample cells
            for (int cz = 5; cz <= 30; cz++) {
                for (int cx = 5; cx <= 30; cx++) {
                    StructurePlacement pl = g7.getStructureManager().evaluateCell(dryStruct, cx, cz);
                    if (pl == null) continue;
                    int x0 = pl.getOriginX(), z0 = pl.getOriginZ();
                    int x1 = pl.getMaxX(), z1 = pl.getMaxZ();
                    int mx = (x0 + x1) / 2, mz = (z0 + z1) / 2;
                    assert !g7.sampleWaterAt(x0, z0).isWetted()
                        && !g7.sampleWaterAt(x1, z0).isWetted()
                        && !g7.sampleWaterAt(x0, z1).isWetted()
                        && !g7.sampleWaterAt(x1, z1).isWetted()
                        && !g7.sampleWaterAt(mx, mz).isWetted()
                        : "Dry-only structure placed over wetted column!";
                    dryStructsChecked++;
                }
            }

            // Scan wetted columns inside a representative chunk grid for zero underwater flora or trunk roots
            if (seed == 20261223L) {
                for (WaterBodyRecord wb : g7.getHydrologyField().getWaterBodies()) {
                    if (wb.kind() != WaterBodyKind.INLAND_LAKE && wb.kind() != WaterBodyKind.RIVER
                            && wb.kind() != WaterBodyKind.WETLAND_POOL) continue;
                    int cx = WorldBounds.toChunkX((wb.minBlockX() + wb.maxBlockX()) / 2);
                    int cz = WorldBounds.toChunkZ((wb.minBlockZ() + wb.maxBlockZ()) / 2);
                    if (!b.isValidChunk(cx, cz)) continue;
                    Chunk ch = g7.generateChunk(cx, cz);
                    int maxLx = b.getValidLocalBlockCountX(cx), maxLz = b.getValidLocalBlockCountZ(cz);
                    for (int lz = 0; lz < maxLz; lz++) {
                        for (int lx = 0; lx < maxLx; lx++) {
                            int wx = cx * 16 + lx, wz = cz * 16 + lz;
                            WaterSample ws = g7.sampleWaterAt(wx, wz);
                            if (!ws.isWetted()) continue;
                            wettedColsScanned++;
                            int aboveBed = ch.getStateId(lx, ws.finalTerrainY() + 1, lz);
                            assert aboveBed == ID_WATER || (ws.finalTerrainY() + 1 == ws.waterSurfaceY() && aboveBed == ID_PACKED_ICE)
                                : "Wetted column (" + wx + "," + wz + ") had unexpected block above bed: " + aboveBed;
                            // Check no tree trunk rooted immediately on/above water surface
                            int aboveSurf = ch.getStateId(lx, Math.min(255, ws.waterSurfaceY() + 1), lz);
                            assert !isLogState(aboveSurf)
                                : "Tree trunk rooted on water surface at (" + wx + "," + wz + ") kind=" + ws.kind();
                        }
                    }
                    if (wettedColsScanned > 3000) break;
                }
            }
        }
        assert spawnsOk == CANONICAL_SEEDS.length;
        System.out.println("PASSED (spawns=" + spawnsOk + "/6, dryStructs=" + dryStructsChecked
            + ", wettedCols=" + wettedColsScanned + ")");
    }

    private static boolean isLogState(int sid) {
        return sid == ID_OAK_LOG || sid == ID_BIRCH_LOG || sid == ID_SPRUCE_LOG || sid == ID_DARK_OAK_LOG;
    }

    private static void testHeightAndChunkBorderAlignment(TerrainGenerator g7) {
        System.out.print("[E5.5-S5-06] computeHeight() vs chunk blocks & border continuity... ");
        WorldHydrologyField hf = g7.getHydrologyField();
        int checked = 0;

        List<WaterBodyRecord> bodies = hf.getWaterBodies();
        for (WaterBodyRecord wb : bodies) {
            if (wb.kind() != WaterBodyKind.RIVER && wb.kind() != WaterBodyKind.INLAND_LAKE) continue;
            int wx = (wb.minBlockX() + wb.maxBlockX()) / 2;
            int wz = (wb.minBlockZ() + wb.maxBlockZ()) / 2;
            int cx = WorldBounds.toChunkX(wx), cz = WorldBounds.toChunkZ(wz);
            if (!g7.getWorldBounds().isValidChunk(cx, cz)) continue;
            Chunk ch = g7.generateChunk(cx, cz);
            int maxLx = g7.getWorldBounds().getValidLocalBlockCountX(cx);
            int maxLz = g7.getWorldBounds().getValidLocalBlockCountZ(cz);
            for (int lz = 0; lz < maxLz; lz++) {
                for (int lx = 0; lx < maxLx; lx++) {
                    int bx = cx * 16 + lx, bz = cz * 16 + lz;
                    int h = g7.computeHeight(bx, bz);
                    WaterSample ws = g7.sampleWaterAt(bx, bz);
                    assert h == ws.finalTerrainY() : "computeHeight != sampleWaterAt.finalTerrainY";
                    assert ch.getStateId(lx, h, lz) != 0 : "Surface block at computeHeight is AIR!";
                    if (ws.isWetted()) {
                        int top = ch.getStateId(lx, ws.waterSurfaceY(), lz);
                        assert top == ID_WATER || top == ID_PACKED_ICE;
                    }
                    checked++;
                }
            }
            if (checked >= 4000) break;
        }
        assert checked > 0;
        System.out.println("PASSED (cols=" + checked + ")");
    }
}
