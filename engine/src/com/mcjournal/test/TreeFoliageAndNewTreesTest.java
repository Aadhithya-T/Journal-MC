package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkMeshBuilder;
import com.mcjournal.ChunkNeighborhood;
import com.mcjournal.ChunkPos;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockProperties;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.Blocks;
import com.mcjournal.block.property.Axis;
import com.mcjournal.client.ProceduralTextureGenerator;
import com.mcjournal.client.TextureAtlas;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.terrain.SpawnLocator;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

public class TreeFoliageAndNewTreesTest {

    public static void main(String[] args) throws Exception {
        testBlockPropertiesAndRegistration();
        testAxisOrientationsAndDrops();
        testTextureAtlasFoliagePalettes();
        testTreeHeightsAndSpruceDominance();
        testWorldGenerationTreeSpecies();
        testBranchAxesAndConnectivityAcrossSeeds();
        testCrossChunkBoundaryAndCornerContinuity();
        testPartialEdgeChunkIsolation();
        testDataDrivenBiomeSpeciesAndFloraWeights();
        testGenerationVersionCompatibilityAndPersistence();
        testSpawnLocatorClearanceOnV2();
        testV2CutoutMeshingAndFoliagePacking();
        System.out.println("All TreeFoliageAndNewTreesTest assertions passed successfully!");
    }

    private static void testBlockPropertiesAndRegistration() {
        assert Blocks.SPRUCE_LOG.getLegacyId() == 19 : "Spruce Log ID mismatch: " + Blocks.SPRUCE_LOG.getLegacyId();
        assert Blocks.SPRUCE_LEAVES.getLegacyId() == 20 : "Spruce Leaves ID mismatch: " + Blocks.SPRUCE_LEAVES.getLegacyId();
        assert Blocks.DARK_OAK_LOG.getLegacyId() == 21 : "Dark Oak Log ID mismatch: " + Blocks.DARK_OAK_LOG.getLegacyId();
        assert Blocks.DARK_OAK_LEAVES.getLegacyId() == 22 : "Dark Oak Leaves ID mismatch: " + Blocks.DARK_OAK_LEAVES.getLegacyId();
        assert Blocks.FERN.getLegacyId() == 23 : "Fern ID mismatch: " + Blocks.FERN.getLegacyId();
        assert Blocks.CORNFLOWER.getLegacyId() == 24 : "Cornflower ID mismatch: " + Blocks.CORNFLOWER.getLegacyId();
        assert Blocks.OXEYE_DAISY.getLegacyId() == 25 : "Oxeye Daisy ID mismatch: " + Blocks.OXEYE_DAISY.getLegacyId();
        assert Blocks.DEAD_BUSH.getLegacyId() == 26 : "Dead Bush ID mismatch: " + Blocks.DEAD_BUSH.getLegacyId();

        assert Blocks.FERN.isPlant() && !Blocks.FERN.isSolid() && Blocks.FERN.isTransparent() : "Fern plant flags invalid";
        assert Blocks.CORNFLOWER.isPlant() && !Blocks.CORNFLOWER.isSolid() && Blocks.CORNFLOWER.isTransparent() : "Cornflower plant flags invalid";
        assert Blocks.OXEYE_DAISY.isPlant() && !Blocks.OXEYE_DAISY.isSolid() && Blocks.OXEYE_DAISY.isTransparent() : "Oxeye Daisy plant flags invalid";
        assert Blocks.DEAD_BUSH.isPlant() && !Blocks.DEAD_BUSH.isSolid() && Blocks.DEAD_BUSH.isTransparent() : "Dead Bush plant flags invalid";

        assert Blocks.SPRUCE_LOG.isLog() : "Spruce Log must be recognized as log";
        assert Blocks.DARK_OAK_LOG.isLog() : "Dark Oak Log must be recognized as log";
        assert Blocks.OAK_LOG.isLog() : "Oak Log must be recognized as log";
        assert Blocks.BIRCH_LOG.isLog() : "Birch Log must be recognized as log";

        assert Blocks.SPRUCE_LEAVES.isLeaves() : "Spruce Leaves must be recognized as leaves";
        assert Blocks.DARK_OAK_LEAVES.isLeaves() : "Dark Oak Leaves must be recognized as leaves";
        assert Blocks.OAK_LEAVES.isLeaves() : "Oak Leaves must be recognized as leaves";
        assert Blocks.BIRCH_LEAVES.isLeaves() : "Birch Leaves must be recognized as leaves";

        assert Blocks.SPRUCE_LEAVES.isTransparent() : "Spruce leaves must be transparent (cutout)";
        assert Blocks.DARK_OAK_LEAVES.isTransparent() : "Dark oak leaves must be transparent (cutout)";

        // State helpers
        BlockState spruceLeafState = Blocks.SPRUCE_LEAVES.getDefaultState();
        assert spruceLeafState.isLeaves() : "BlockState.isLeaves() failed on spruce";
        assert !spruceLeafState.isLog() : "Spruce leaves should not be log";

        BlockState darkOakLogState = Blocks.DARK_OAK_LOG.getDefaultState();
        assert darkOakLogState.isLog() : "BlockState.isLog() failed on dark oak";
        assert !darkOakLogState.isLeaves() : "Dark oak log should not be leaves";
    }

    private static void testAxisOrientationsAndDrops() {
        // Drops
        assert Blocks.SPRUCE_LOG.getDrop(Blocks.SPRUCE_LOG.getDefaultState()) == Blocks.SPRUCE_LOG;
        assert Blocks.SPRUCE_LEAVES.getDrop(Blocks.SPRUCE_LEAVES.getDefaultState()) == Blocks.SPRUCE_LEAVES;
        assert Blocks.DARK_OAK_LOG.getDrop(Blocks.DARK_OAK_LOG.getDefaultState()) == Blocks.DARK_OAK_LOG;
        assert Blocks.DARK_OAK_LEAVES.getDrop(Blocks.DARK_OAK_LEAVES.getDefaultState()) == Blocks.DARK_OAK_LEAVES;
        assert Blocks.FERN.getDrop(Blocks.FERN.getDefaultState()) == Blocks.FERN;
        assert Blocks.CORNFLOWER.getDrop(Blocks.CORNFLOWER.getDefaultState()) == Blocks.CORNFLOWER;
        assert Blocks.OXEYE_DAISY.getDrop(Blocks.OXEYE_DAISY.getDefaultState()) == Blocks.OXEYE_DAISY;
        assert Blocks.DEAD_BUSH.getDrop(Blocks.DEAD_BUSH.getDefaultState()) == Blocks.DEAD_BUSH;

        // Axis orientations
        BlockState birchY = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y);
        BlockState birchX = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X);
        BlockState birchZ = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z);
        // Birch log: side texture slot = 15, dedicated end-ring slot = 16 (distinct from oak cap slot 8)
        assert Blocks.BIRCH_LOG.getTextureSlot(birchY, 2) == 16 && Blocks.BIRCH_LOG.getTextureSlot(birchY, 3) == 16
            : "Birch Y top/bottom should be dedicated birch ring (16)";
        assert Blocks.BIRCH_LOG.getTextureSlot(birchY, 0) == 15 && Blocks.BIRCH_LOG.getTextureSlot(birchY, 4) == 15
            : "Birch Y sides should be birch bark (15)";
        assert Blocks.BIRCH_LOG.getTextureSlot(birchX, 0) == 16 && Blocks.BIRCH_LOG.getTextureSlot(birchX, 1) == 16
            && Blocks.BIRCH_LOG.getTextureSlot(birchX, 2) == 15 : "Birch X axis mapping mismatch";
        assert Blocks.BIRCH_LOG.getTextureSlot(birchZ, 4) == 16 && Blocks.BIRCH_LOG.getTextureSlot(birchZ, 5) == 16
            && Blocks.BIRCH_LOG.getTextureSlot(birchZ, 2) == 15 : "Birch Z axis mapping mismatch";
        assert Blocks.BIRCH_LOG.getTextureSlot(birchY, 2) != Blocks.OAK_LOG.getTextureSlot(Blocks.OAK_LOG.getDefaultState(), 2)
            : "Birch log top must not reuse oak log top slot";

        BlockState spruceY = Blocks.SPRUCE_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y);
        BlockState spruceX = Blocks.SPRUCE_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X);
        BlockState darkOakZ = Blocks.DARK_OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z);

        // Spruce log: side texture slot = 23, top ring slot = 24
        assert Blocks.SPRUCE_LOG.getTextureSlot(spruceY, 2) == 24 : "Spruce Y top should be ring (24)";
        assert Blocks.SPRUCE_LOG.getTextureSlot(spruceY, 0) == 23 : "Spruce Y side should be bark (23)";
        assert Blocks.SPRUCE_LOG.getTextureSlot(spruceX, 0) == 24 : "Spruce X face 0 should be ring (24)";
        assert Blocks.SPRUCE_LOG.getTextureSlot(spruceX, 2) == 23 : "Spruce X face 2 should be bark (23)";

        // Dark oak log: side texture slot = 26, top ring slot = 27
        assert Blocks.DARK_OAK_LOG.getTextureSlot(darkOakZ, 4) == 27 : "Dark Oak Z face 4 should be ring (27)";
        assert Blocks.DARK_OAK_LOG.getTextureSlot(darkOakZ, 2) == 26 : "Dark Oak Z face 2 should be bark (26)";

        // Leaves texture slots: Birch = 22, Spruce = 25, Dark Oak = 28, Oak = 9
        assert Blocks.BIRCH_LEAVES.getTextureSlot(Blocks.BIRCH_LEAVES.getDefaultState(), 0) == 22 : "Birch leaves slot mismatch";
        assert Blocks.SPRUCE_LEAVES.getTextureSlot(Blocks.SPRUCE_LEAVES.getDefaultState(), 0) == 25 : "Spruce leaves slot mismatch";
        assert Blocks.DARK_OAK_LEAVES.getTextureSlot(Blocks.DARK_OAK_LEAVES.getDefaultState(), 0) == 28 : "Dark oak leaves slot mismatch";
        assert Blocks.OAK_LEAVES.getTextureSlot(Blocks.OAK_LEAVES.getDefaultState(), 0) == 9 : "Oak leaves slot mismatch";
        assert Blocks.FERN.getTextureSlot(Blocks.FERN.getDefaultState(), 0) == 29 : "Fern slot mismatch";
        assert Blocks.CORNFLOWER.getTextureSlot(Blocks.CORNFLOWER.getDefaultState(), 0) == 30 : "Cornflower slot mismatch";
        assert Blocks.OXEYE_DAISY.getTextureSlot(Blocks.OXEYE_DAISY.getDefaultState(), 0) == 31 : "Oxeye Daisy slot mismatch";
        assert Blocks.DEAD_BUSH.getTextureSlot(Blocks.DEAD_BUSH.getDefaultState(), 0) == 32 : "Dead Bush slot mismatch";
    }

    private static void testTextureAtlasFoliagePalettes() {
        ByteBuffer buf = ByteBuffer.allocateDirect(TextureAtlas.ATLAS_SIZE * TextureAtlas.ATLAS_SIZE * 4);
        ProceduralTextureGenerator.generateAtlas(buf, TextureAtlas.ATLAS_GRID);

        // Verify leaf textures have valid alpha channel (strict binary cutout 0 or 255)
        int[] leafSlots = {9, 22, 25, 28};
        for (int slot : leafSlots) {
            int col = slot % TextureAtlas.ATLAS_GRID;
            int row = slot / TextureAtlas.ATLAS_GRID;
            int slotX = col * ProceduralTextureGenerator.TILE_SIZE;
            int slotY = ((TextureAtlas.ATLAS_GRID - 1) - row) * ProceduralTextureGenerator.TILE_SIZE;

            int solidCount = 0;
            int cutoutCount = 0;

            for (int y = 0; y < ProceduralTextureGenerator.TILE_SIZE; y++) {
                for (int x = 0; x < ProceduralTextureGenerator.TILE_SIZE; x++) {
                    int idx = ((slotY + y) * TextureAtlas.ATLAS_SIZE + (slotX + x)) * 4;
                    int a = buf.get(idx + 3) & 0xFF;
                    assert a == 0 || a == 255 : "Alpha must be strict binary (0 or 255) for slot " + slot + ", got: " + a;
                    if (a == 255) solidCount++;
                    else cutoutCount++;
                }
            }

            assert solidCount > 2500 : "Leaves slot " + slot + " must have solid pixels, found: " + solidCount;
            assert cutoutCount > 50 : "Leaves slot " + slot + " must have cutout holes, found: " + cutoutCount;
        }

        // Verify distinct leaf color identities:
        // Birch leaves (slot 22) should be lighter and more yellowish than Dark Oak (slot 28)
        int birchR = sampleAverageChannel(buf, 22, 0);
        int birchG = sampleAverageChannel(buf, 22, 1);
        int darkOakG = sampleAverageChannel(buf, 28, 1);

        assert birchG > darkOakG : "Birch foliage must be significantly brighter green than dark oak (" + birchG + " vs " + darkOakG + ")";
        assert birchR > 60 : "Birch foliage must have warm yellow-green tint, R: " + birchR;

        // Spruce leaves (slot 25) cool blue-green tint: blue channel ratio to red
        int spruceR = sampleAverageChannel(buf, 25, 0);
        int spruceB = sampleAverageChannel(buf, 25, 2);
        assert spruceB > spruceR : "Spruce conifer foliage must have cool blue-green undertone (B: " + spruceB + " > R: " + spruceR + ")";

        // Verify new V1 ground vegetation textures have strict binary cutout alpha and visible pixels
        int[] plantSlots = {29, 30, 31, 32};
        for (int slot : plantSlots) {
            int col = slot % TextureAtlas.ATLAS_GRID;
            int row = slot / TextureAtlas.ATLAS_GRID;
            int slotX = col * ProceduralTextureGenerator.TILE_SIZE;
            int slotY = ((TextureAtlas.ATLAS_GRID - 1) - row) * ProceduralTextureGenerator.TILE_SIZE;

            int solidCount = 0;
            int cutoutCount = 0;
            for (int y = 0; y < ProceduralTextureGenerator.TILE_SIZE; y++) {
                for (int x = 0; x < ProceduralTextureGenerator.TILE_SIZE; x++) {
                    int idx = ((slotY + y) * TextureAtlas.ATLAS_SIZE + (slotX + x)) * 4;
                    int a = buf.get(idx + 3) & 0xFF;
                    assert a == 0 || a == 255 : "Alpha must be strict binary (0 or 255) for plant slot " + slot + ", got: " + a;
                    if (a == 255) solidCount++;
                    else cutoutCount++;
                }
            }
            assert solidCount >= 180 : "Plant slot " + slot + " has too few opaque pixels: " + solidCount;
            assert cutoutCount > 1500 : "Plant slot " + slot + " must have transparent cutout background: " + cutoutCount;
        }
    }

    private static int sampleAverageChannel(ByteBuffer buf, int slot, int channelOffset) {
        int col = slot % TextureAtlas.ATLAS_GRID;
        int row = slot / TextureAtlas.ATLAS_GRID;
        int slotX = col * ProceduralTextureGenerator.TILE_SIZE;
        int slotY = ((TextureAtlas.ATLAS_GRID - 1) - row) * ProceduralTextureGenerator.TILE_SIZE;

        long sum = 0;
        int count = 0;
        for (int y = 0; y < ProceduralTextureGenerator.TILE_SIZE; y++) {
            for (int x = 0; x < ProceduralTextureGenerator.TILE_SIZE; x++) {
                int idx = ((slotY + y) * TextureAtlas.ATLAS_SIZE + (slotX + x)) * 4;
                int a = buf.get(idx + 3) & 0xFF;
                if (a == 255) {
                    sum += (buf.get(idx + channelOffset) & 0xFF);
                    count++;
                }
            }
        }
        return count > 0 ? (int)(sum / count) : 0;
    }

    private static void testTreeHeightsAndSpruceDominance() {
        Chunk testChunk = new Chunk(0, 0);
        TerrainGenerator gen = new TerrainGenerator(12345L);

        // Plant each tree type on a flat test chunk column
        // ty = 64
        int ty4 = gen.computeHeight(4, 4);
        testChunk.setStateId(4, ty4, 4, Blocks.GRASS.getDefaultState().getStateId());
        gen.plantTree(testChunk, 0, 0, 4, 4, TerrainGenerator.TreeType.OAK, 0, 16, 16);
        int oakHeight = measureTreeHeight(testChunk, 4, 4, ty4);

        int ty8 = gen.computeHeight(8, 4);
        testChunk.setStateId(8, ty8, 4, Blocks.GRASS.getDefaultState().getStateId());
        gen.plantTree(testChunk, 0, 0, 8, 4, TerrainGenerator.TreeType.BIRCH, 0, 16, 16);
        int birchHeight = measureTreeHeight(testChunk, 8, 4, ty8);

        int ty12 = gen.computeHeight(12, 4);
        testChunk.setStateId(12, ty12, 4, Blocks.GRASS.getDefaultState().getStateId());
        gen.plantTree(testChunk, 0, 0, 12, 4, TerrainGenerator.TreeType.DARK_OAK, 0, 16, 16);
        int darkOakHeight = measureTreeHeight(testChunk, 12, 4, ty12);

        int tySpruce = gen.computeHeight(8, 12);
        testChunk.setStateId(8, tySpruce, 12, Blocks.GRASS.getDefaultState().getStateId());
        gen.plantTree(testChunk, 0, 0, 8, 12, TerrainGenerator.TreeType.SPRUCE, 0, 16, 16);
        int spruceHeight = measureTreeHeight(testChunk, 8, 12, tySpruce);

        System.out.println(String.format("[Tree Heights] Oak: %d blocks | Birch: %d blocks | Dark Oak: %d blocks | Spruce: %d blocks",
                oakHeight, birchHeight, darkOakHeight, spruceHeight));

        assert oakHeight >= 5 && oakHeight <= 8 : "Oak tree height out of expected range: " + oakHeight;
        assert birchHeight >= 6 && birchHeight <= 9 : "Birch tree height out of expected range: " + birchHeight;
        assert darkOakHeight >= 7 && darkOakHeight <= 11 : "Dark oak tree height out of expected range: " + darkOakHeight;
        assert spruceHeight >= 13 && spruceHeight <= 17 : "Spruce tree height out of expected range: " + spruceHeight;

        // Core requirement: "whilst spruce being the tallest of them all"
        assert spruceHeight > oakHeight : "Spruce (" + spruceHeight + ") must be taller than Oak (" + oakHeight + ")";
        assert spruceHeight > birchHeight : "Spruce (" + spruceHeight + ") must be taller than Birch (" + birchHeight + ")";
        assert spruceHeight > darkOakHeight : "Spruce (" + spruceHeight + ") must be taller than Dark Oak (" + darkOakHeight + ")";

        // Detailed verification of 2x2 trunk and 8x8 canopy spread for Dark Oak
        testDarkOak2x2Structure(gen);
    }

    private static void testDarkOak2x2Structure(TerrainGenerator gen) {
        Chunk darkOakChunk = new Chunk(0, 0);
        int tyCenter = gen.computeHeight(7, 7);
        darkOakChunk.setStateId(7, tyCenter, 7, Blocks.GRASS.getDefaultState().getStateId());
        darkOakChunk.setStateId(8, tyCenter, 7, Blocks.GRASS.getDefaultState().getStateId());
        darkOakChunk.setStateId(7, tyCenter, 8, Blocks.GRASS.getDefaultState().getStateId());
        darkOakChunk.setStateId(8, tyCenter, 8, Blocks.GRASS.getDefaultState().getStateId());
        gen.plantTree(darkOakChunk, 0, 0, 7, 7, TerrainGenerator.TreeType.DARK_OAK, 0, 16, 16);

        int idDarkOakLog = Blocks.DARK_OAK_LOG.getDefaultState().getStateId();
        int idDarkOakLeaves = Blocks.DARK_OAK_LEAVES.getDefaultState().getStateId();

        // 1. Verify 2x2 trunk
        assert darkOakChunk.getStateId(7, tyCenter + 1, 7) == idDarkOakLog : "Dark Oak trunk (7, 7) must be log";
        assert darkOakChunk.getStateId(8, tyCenter + 1, 7) == idDarkOakLog : "Dark Oak trunk (8, 7) must be log";
        assert darkOakChunk.getStateId(7, tyCenter + 1, 8) == idDarkOakLog : "Dark Oak trunk (7, 8) must be log";
        assert darkOakChunk.getStateId(8, tyCenter + 1, 8) == idDarkOakLog : "Dark Oak trunk (8, 8) must be log";

        // 2. Verify 8x8 canopy width
        int minLeafX = 16, maxLeafX = -1;
        int minLeafZ = 16, maxLeafZ = -1;
        for (int y = tyCenter + 1; y < Chunk.HEIGHT; y++) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (darkOakChunk.getStateId(x, y, z) == idDarkOakLeaves) {
                        if (x < minLeafX) minLeafX = x;
                        if (x > maxLeafX) maxLeafX = x;
                        if (z < minLeafZ) minLeafZ = z;
                        if (z > maxLeafZ) maxLeafZ = z;
                    }
                }
            }
        }
        int canopyWidthX = maxLeafX - minLeafX + 1;
        int canopyWidthZ = maxLeafZ - minLeafZ + 1;
        System.out.println(String.format("[Dark Oak Structure] Trunk: 2x2 | Canopy Spread: %dx%d blocks", canopyWidthX, canopyWidthZ));
        assert canopyWidthX >= 8 && canopyWidthZ >= 8 : "Dark Oak canopy must be at least 8x8 wide, got: " + canopyWidthX + "x" + canopyWidthZ;
    }

    private static int measureTreeHeight(Chunk chunk, int tx, int tz, int groundY) {
        int highestY = groundY;
        for (int y = groundY + 1; y < Chunk.HEIGHT; y++) {
            int stateId = chunk.getStateId(tx, y, tz);
            if (stateId != Blocks.AIR.getDefaultState().getStateId()) {
                highestY = y;
            }
        }
        return highestY - groundY;
    }

    private static void testWorldGenerationTreeSpecies() {
        TerrainGenerator gen = new TerrainGenerator(987654321L, new WorldBounds(WorldConfiguration.createWithGenerationVersion(987654321L, WorldConfiguration.VEGETATION_GENERATION_VERSION)));

        int spruceLogs = 0;
        int spruceLeaves = 0;
        int darkOakLogs = 0;
        int darkOakLeaves = 0;
        int birchLogs = 0;
        int birchLeaves = 0;
        int oakLogs = 0;
        int oakLeaves = 0;
        int ferns = 0, cornflowers = 0, daisies = 0, poppies = 0, dandelions = 0;

        // Sample a wide region spanning forest and plains (V2 generationVersion = 2)
        for (int cx = 2; cx <= 15; cx++) {
            for (int cz = 2; cz <= 15; cz++) {
                Chunk chunk = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int y = 50; y < 140; y++) {
                            BlockState st = chunk.getBlockState(lx, y, lz);
                            if (st.is(Blocks.SPRUCE_LOG)) spruceLogs++;
                            else if (st.is(Blocks.SPRUCE_LEAVES)) spruceLeaves++;
                            else if (st.is(Blocks.DARK_OAK_LOG)) darkOakLogs++;
                            else if (st.is(Blocks.DARK_OAK_LEAVES)) darkOakLeaves++;
                            else if (st.is(Blocks.BIRCH_LOG)) birchLogs++;
                            else if (st.is(Blocks.BIRCH_LEAVES)) birchLeaves++;
                            else if (st.is(Blocks.OAK_LOG)) oakLogs++;
                            else if (st.is(Blocks.OAK_LEAVES)) oakLeaves++;
                            else if (st.is(Blocks.FERN)) ferns++;
                            else if (st.is(Blocks.CORNFLOWER)) cornflowers++;
                            else if (st.is(Blocks.OXEYE_DAISY)) daisies++;
                            else if (st.is(Blocks.POPPY)) poppies++;
                            else if (st.is(Blocks.DANDELION)) dandelions++;
                        }
                    }
                }
            }
        }

        System.out.println(String.format("[World Generation Trees V2] Oak: %d/%d | Birch: %d/%d | Dark Oak: %d/%d | Spruce: %d/%d | Flora(fern=%d corn=%d daisy=%d poppy=%d dand=%d)",
                oakLogs, oakLeaves, birchLogs, birchLeaves, darkOakLogs, darkOakLeaves, spruceLogs, spruceLeaves,
                ferns, cornflowers, daisies, poppies, dandelions));

        assert oakLogs > 0 && oakLeaves > 0 : "Expected natural Oak trees in V2 world";
        assert birchLogs > 0 && birchLeaves > 0 : "Expected natural Birch trees in V2 world";
        assert darkOakLogs > 0 && darkOakLeaves > 0 : "Expected natural Dark Oak trees in V2 world";
        assert spruceLogs > 0 && spruceLeaves > 0 : "Expected natural Spruce trees in V2 world";
        assert ferns > 0 && cornflowers > 0 && daisies > 0 && poppies > 0 && dandelions > 0
                : "Expected diverse ground flora in V2 world";
    }

    private static void testBranchAxesAndConnectivityAcrossSeeds() {
        TerrainGenerator gen = new TerrainGenerator(20261223L, new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, WorldConfiguration.VEGETATION_GENERATION_VERSION)));
        int sawDarkOakBranchX = 0;
        int sawDarkOakBranchZ = 0;
        int sawOakBranch = 0;
        int birchTotalWidth = 0;
        int oakTotalWidth = 0;
        int spruceTotalHeight = 0;
        int darkOakTotalWidth = 0;
        int samples = 12;

        for (int s = 0; s < samples; s++) {
            // Dark Oak
            Chunk dc = new Chunk(0, 0);
            int ty = gen.computeHeight(7, 7);
            for (int ox = 0; ox <= 1; ox++) {
                for (int oz = 0; oz <= 1; oz++) {
                    dc.setStateId(7 + ox, ty, 7 + oz, Blocks.GRASS.getDefaultState().getStateId());
                }
            }
            gen.plantTree(dc, 0, 0, 7, 7, TerrainGenerator.TreeType.DARK_OAK, s * 7919 + 13, 16, 16);

            // Trunk columns must strictly be Axis.Y
            for (int ox = 0; ox <= 1; ox++) {
                for (int oz = 0; oz <= 1; oz++) {
                    BlockState baseLog = dc.getBlockState(7 + ox, ty + 1, 7 + oz);
                    assert baseLog.is(Blocks.DARK_OAK_LOG) && baseLog.get(BlockProperties.AXIS) == Axis.Y
                            : "Dark Oak trunk must be Axis.Y";
                }
            }
            int[] dStats = inspectTreeLogsAndCanopy(dc, 7, ty + 1, 7, ty, Blocks.DARK_OAK_LOG.getId(), Blocks.DARK_OAK_LEAVES.getId());
            sawDarkOakBranchX += dStats[2];
            sawDarkOakBranchZ += dStats[3];
            darkOakTotalWidth += dStats[0];
            assert dStats[4] == 0 : "Disconnected Dark Oak log detected at seed " + s;
            assert dStats[0] >= 8 && dStats[1] >= 8 : "Dark Oak canopy must be >= 8x8, got " + dStats[0] + "x" + dStats[1];

            // Oak
            Chunk oc = new Chunk(0, 0);
            int oty = gen.computeHeight(7, 7);
            oc.setStateId(7, oty, 7, Blocks.GRASS.getDefaultState().getStateId());
            gen.plantTree(oc, 0, 0, 7, 7, TerrainGenerator.TreeType.OAK, s * 3571 + 7, 16, 16);
            int[] oStats = inspectTreeLogsAndCanopy(oc, 7, oty + 1, 7, oty, Blocks.OAK_LOG.getId(), Blocks.OAK_LEAVES.getId());
            sawOakBranch += oStats[2] + oStats[3];
            oakTotalWidth += oStats[0];
            assert oStats[4] == 0 : "Disconnected Oak log detected at seed " + s;

            // Birch
            Chunk bc = new Chunk(0, 0);
            int bty = gen.computeHeight(7, 7);
            bc.setStateId(7, bty, 7, Blocks.GRASS.getDefaultState().getStateId());
            gen.plantTree(bc, 0, 0, 7, 7, TerrainGenerator.TreeType.BIRCH, s * 6199 + 11, 16, 16);
            int[] bStats = inspectTreeLogsAndCanopy(bc, 7, bty + 1, 7, bty, Blocks.BIRCH_LOG.getId(), Blocks.BIRCH_LEAVES.getId());
            birchTotalWidth += bStats[0];
            assert bStats[4] == 0 : "Disconnected Birch log detected at seed " + s;

            // Spruce
            Chunk sc = new Chunk(0, 0);
            int sty = gen.computeHeight(7, 7);
            sc.setStateId(7, sty, 7, Blocks.GRASS.getDefaultState().getStateId());
            gen.plantTree(sc, 0, 0, 7, 7, TerrainGenerator.TreeType.SPRUCE, s * 9973 + 3, 16, 16);
            int[] sStats = inspectTreeLogsAndCanopy(sc, 7, sty + 1, 7, sty, Blocks.SPRUCE_LOG.getId(), Blocks.SPRUCE_LEAVES.getId());
            assert sStats[4] == 0 : "Disconnected Spruce log detected at seed " + s;
            int sh = measureTreeHeight(sc, 7, 7, sty);
            assert sh >= 13 && sh <= 17 : "Spruce height out of range: " + sh;
            spruceTotalHeight += sh;
        }

        assert sawDarkOakBranchX > 0 && sawDarkOakBranchZ > 0
                : "Dark Oak must emit horizontal Axis.X (" + sawDarkOakBranchX + ") and Axis.Z (" + sawDarkOakBranchZ + ") branches";
        assert sawOakBranch > 0 : "Expected organic Oak horizontal branch stubs";
        assert darkOakTotalWidth > oakTotalWidth && oakTotalWidth > birchTotalWidth
                : "Expected distinct width hierarchy Dark Oak (" + darkOakTotalWidth + ") > Oak (" + oakTotalWidth + ") > Birch (" + birchTotalWidth + ")";
        System.out.printf("[V1 Tree Silhouettes] DarkOak avgW=%.1f (branchX=%d, branchZ=%d) | Oak avgW=%.1f | Birch avgW=%.1f | Spruce avgH=%.1f%n",
                darkOakTotalWidth / (double) samples, sawDarkOakBranchX, sawDarkOakBranchZ,
                oakTotalWidth / (double) samples, birchTotalWidth / (double) samples,
                spruceTotalHeight / (double) samples);
    }

    /**
     * Returns [canopyWidthX, canopyWidthZ, horizXLogs, horizZLogs, disconnectedLogs].
     */
    private static int[] inspectTreeLogsAndCanopy(Chunk chunk, int rootX, int rootY, int rootZ, int groundY,
                                                  String logId, String leafId) {
        int minLx = 16, maxLx = -1, minLz = 16, maxLz = -1;
        int branchX = 0, branchZ = 0;
        Set<Integer> allLogs = new HashSet<>();
        for (int y = groundY + 1; y < Chunk.HEIGHT; y++) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    BlockState st = chunk.getBlockState(x, y, z);
                    if (st.getBlock().getId().equals(leafId)) {
                        if (x < minLx) minLx = x;
                        if (x > maxLx) maxLx = x;
                        if (z < minLz) minLz = z;
                        if (z > maxLz) maxLz = z;
                    } else if (st.getBlock().getId().equals(logId)) {
                        allLogs.add((y << 8) | (z << 4) | x);
                        Axis axis = st.get(BlockProperties.AXIS);
                        if (axis == Axis.X) branchX++;
                        else if (axis == Axis.Z) branchZ++;
                    }
                }
            }
        }
        // BFS from trunk root to ensure zero disconnected/floating logs
        int rootKey = (rootY << 8) | (rootZ << 4) | rootX;
        Set<Integer> visited = new HashSet<>();
        Deque<Integer> queue = new ArrayDeque<>();
        if (allLogs.contains(rootKey)) {
            visited.add(rootKey);
            queue.add(rootKey);
        }
        int[][] dirs = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        while (!queue.isEmpty()) {
            int k = queue.poll();
            int x = k & 15, z = (k >> 4) & 15, y = k >>> 8;
            for (int[] d : dirs) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < 0 || ny >= Chunk.HEIGHT) continue;
                int nk = (ny << 8) | (nz << 4) | nx;
                if (allLogs.contains(nk) && visited.add(nk)) {
                    queue.add(nk);
                }
            }
        }
        int disconnected = allLogs.size() - visited.size();
        int widthX = (maxLx >= minLx) ? (maxLx - minLx + 1) : 0;
        int widthZ = (maxLz >= minLz) ? (maxLz - minLz + 1) : 0;
        return new int[]{widthX, widthZ, branchX, branchZ, disconnected};
    }

    private static void testCrossChunkBoundaryAndCornerContinuity() throws Exception {
        long seed = 20261223L;
        TerrainGenerator gen = new TerrainGenerator(seed, new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.VEGETATION_GENERATION_VERSION)));

        // Pick a dense forest patch (cx=84..89, cz=78..83 — or scan around spawn for forest chunks)
        int startCx = 78, startCz = 78;
        outer:
        for (int cx = 40; cx <= 110; cx += 4) {
            for (int cz = 40; cz <= 110; cz += 4) {
                if ("forest".equals(gen.getBiomeSampler().getBiome(cx * 16 + 8, cz * 16 + 8).getId())) {
                    startCx = cx;
                    startCz = cz;
                    break outer;
                }
            }
        }

        // 1. Forward sequential generation
        Map<ChunkPos, short[]> forward = new HashMap<>();
        int crossBorderFoliagePairs = 0;
        int crossCornerFoliage = 0;
        for (int cx = startCx; cx < startCx + 4; cx++) {
            for (int cz = startCz; cz < startCz + 4; cz++) {
                forward.put(new ChunkPos(cx, cz), gen.generateChunk(cx, cz).getStateIds());
            }
        }

        // Verify actual trees cross both edges and 4-chunk corners in this patch
        for (int cx = startCx; cx < startCx + 3; cx++) {
            for (int cz = startCz; cz < startCz + 3; cz++) {
                short[] a = forward.get(new ChunkPos(cx, cz));
                short[] east = forward.get(new ChunkPos(cx + 1, cz));
                short[] south = forward.get(new ChunkPos(cx, cz + 1));
                short[] se = forward.get(new ChunkPos(cx + 1, cz + 1));
                for (int y = 55; y < 140; y++) {
                    for (int z = 0; z < 16; z++) {
                        boolean leafW = isTreeVoxel(a[Chunk.getIndex(15, y, z)]);
                        boolean leafE = isTreeVoxel(east[Chunk.getIndex(0, y, z)]);
                        if (leafW && leafE) crossBorderFoliagePairs++;
                    }
                    if (isTreeVoxel(a[Chunk.getIndex(15, y, 15)])
                            && isTreeVoxel(east[Chunk.getIndex(0, y, 15)])
                            && isTreeVoxel(south[Chunk.getIndex(15, y, 0)])
                            && isTreeVoxel(se[Chunk.getIndex(0, y, 0)])) {
                        crossCornerFoliage++;
                    }
                }
            }
        }
        assert crossBorderFoliagePairs > 0 : "Expected trees seamlessly crossing chunk edges in forest patch";

        // 2. Reverse order determinism
        for (int cx = startCx + 3; cx >= startCx; cx--) {
            for (int cz = startCz + 3; cz >= startCz; cz--) {
                short[] rev = gen.generateChunk(cx, cz).getStateIds();
                assert Arrays.equals(forward.get(new ChunkPos(cx, cz)), rev)
                        : "Reverse-order generation mismatch at (" + cx + "," + cz + ")";
            }
        }

        // 3. 8-thread concurrent vs sequential bit-for-bit parity
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Map.Entry<ChunkPos, short[]>>> futures = new ArrayList<>();
            for (ChunkPos pos : forward.keySet()) {
                futures.add(pool.submit(() -> Map.entry(pos, gen.generateChunk(pos.x(), pos.z()).getStateIds())));
            }
            for (Future<Map.Entry<ChunkPos, short[]>> f : futures) {
                Map.Entry<ChunkPos, short[]> entry = f.get(15, TimeUnit.SECONDS);
                assert Arrays.equals(forward.get(entry.getKey()), entry.getValue())
                        : "8-thread generation mismatch at " + entry.getKey();
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.printf("[V1 Cross-Chunk] Verified 16 forest chunks at (%d,%d): edgePairs=%d cornerHits=%d | order-independent & 8-thread identical%n",
                startCx, startCz, crossBorderFoliagePairs, crossCornerFoliage);
    }

    private static boolean isTreeVoxel(short stateId) {
        BlockState st = com.mcjournal.block.BlockStateRegistry.getStateById(stateId & 0xFFFF);
        return st.isLeaves() || st.isLog();
    }

    private static void testPartialEdgeChunkIsolation() {
        WorldBounds bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(543216789L, WorldConfiguration.VEGETATION_GENERATION_VERSION));
        TerrainGenerator gen = new TerrainGenerator(543216789L, bounds);
        int[][] edgeCoords = {{156, 10}, {10, 156}, {156, 156}};
        for (int[] ec : edgeCoords) {
            Chunk c = gen.generateChunk(ec[0], ec[1]);
            int maxLx = bounds.getValidLocalBlockCountX(ec[0]);
            int maxLz = bounds.getValidLocalBlockCountZ(ec[1]);
            for (int y = 0; y < Chunk.HEIGHT; y++) {
                for (int lz = 0; lz < Chunk.SIZE; lz++) {
                    for (int lx = 0; lx < Chunk.SIZE; lx++) {
                        if (lx >= maxLx || lz >= maxLz) {
                            assert c.getStateId(lx, y, lz) == 0
                                    : "Non-air voxel leaked past partial edge chunk (" + ec[0] + "," + ec[1] + ") at (" + lx + "," + y + "," + lz + ")";
                        }
                    }
                }
            }
        }
        System.out.println("[V1 Partial Edge] Zero leaked logs/leaves/flora outside valid bounds in (156,10), (10,156), (156,156)");
    }

    private static void testDataDrivenBiomeSpeciesAndFloraWeights() {
        BiomeRegistry reg = BiomeRegistry.createDefaultRegistry();
        TerrainGenerator gen = new TerrainGenerator(20261223L, new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, WorldConfiguration.VEGETATION_GENERATION_VERSION)));

        // Plains: ONLY Oak & Birch (zero Spruce, zero Dark Oak)
        Biome plains = reg.get("plains");
        assert plains.supportsTreeSpecies(Biome.TreeSpecies.OAK);
        assert plains.supportsTreeSpecies(Biome.TreeSpecies.BIRCH);
        assert !plains.supportsTreeSpecies(Biome.TreeSpecies.SPRUCE);
        assert !plains.supportsTreeSpecies(Biome.TreeSpecies.DARK_OAK);
        for (int i = 0; i < 500; i++) {
            TerrainGenerator.TreeType t = gen.pickTreeType(plains, i * 11, i * 17, i * 31);
            assert t == TerrainGenerator.TreeType.OAK || t == TerrainGenerator.TreeType.BIRCH
                    : "Unsupported species picked in plains: " + t;
        }

        // Mountains: ONLY Spruce
        Biome mountains = reg.get("mountains");
        for (int i = 0; i < 500; i++) {
            assert gen.pickTreeType(mountains, i * 13, i * 19, i * 37) == TerrainGenerator.TreeType.SPRUCE
                    : "Non-spruce picked in mountains";
        }

        // Desert & Ocean: NO trees
        assert gen.pickTreeType(reg.get("desert"), 100, 100, 7) == null : "Desert must never pick a tree species";
        assert gen.pickTreeType(reg.get("ocean"), 100, 100, 7) == null : "Ocean must never pick a tree species";

        // Forest: verify all 4 configured species appear with non-zero frequency
        Biome forest = reg.get("forest");
        Map<TerrainGenerator.TreeType, Integer> counts = new EnumMap<>(TerrainGenerator.TreeType.class);
        for (int i = 0; i < 400; i++) {
            TerrainGenerator.TreeType t = gen.pickTreeType(forest, i * 29, i * 41, i * 53);
            counts.merge(t, 1, Integer::sum);
        }
        assert counts.size() == 4 : "Expected all 4 species in forest, got: " + counts;

        // Custom biome works directly through pickTreeType without editing TerrainGenerator
        Biome customGrove = Biome.builder("birch_grove", "Silver Birch Grove")
                .climate(0.0, 0.5, 0.2)
                .terrain(66.0, 4.0, 1.0)
                .treeDensity(0.5)
                .foliageDensity(0.4)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 1.0)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 1.0)
                .build();
        for (int i = 0; i < 100; i++) {
            assert gen.pickTreeType(customGrove, i * 7, i * 13, i * 19) == TerrainGenerator.TreeType.BIRCH
                    : "Custom biome species selection failed";
        }
        assert customGrove.selectGroundFlora(0.5).is(Blocks.OXEYE_DAISY) : "Custom biome flora selection failed";

        // Verify biome-specific ground flora in real desert chunks (only DEAD_BUSH, zero trees)
        int deadBushes = 0;
        for (int cx = 20; cx <= 130; cx += 3) {
            for (int cz = 20; cz <= 130; cz += 3) {
                Biome cb = gen.getBiomeSampler().getBiome(cx * 16 + 8, cz * 16 + 8);
                if (!"desert".equals(cb.getId())) continue;
                Chunk c = gen.generateChunk(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        if (!"desert".equals(gen.getBiomeSampler().getBiome(cx * 16 + lx, cz * 16 + lz).getId())) continue;
                        for (int y = TerrainGenerator.SEA_LEVEL; y < 120; y++) {
                            BlockState st = c.getBlockState(lx, y, lz);
                            if (st.is(Blocks.DEAD_BUSH)) {
                                deadBushes++;
                                BlockState below = c.getBlockState(lx, y - 1, lz);
                                assert below.is(Blocks.SAND) || below.is(Blocks.DIRT) : "Dead bush on invalid substrate: " + below;
                            } else if (st.isPlant()) {
                                throw new AssertionError("Non-desert plant " + st + " spawned inside desert");
                            }
                        }
                    }
                }
            }
        }
        assert deadBushes > 0 : "Expected sparse DEAD_BUSH flora inside desert biome";
        System.out.printf("[V1 Biome Weights] Forest sample=%s | Desert deadBushes=%d (zero foreign flora)%n", counts, deadBushes);
    }

    private static void testGenerationVersionCompatibilityAndPersistence() throws Exception {
        long seed = 20261223L;
        WorldConfiguration cfgV1 = WorldConfiguration.createDefault(seed);
        WorldConfiguration cfgV2 = WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.VEGETATION_GENERATION_VERSION);
        assert cfgV1.generationVersion() == 1 : "Legacy default generationVersion must remain 1";
        assert cfgV2.generationVersion() == 2 : "V2 vegetation generationVersion must remain 2";

        TerrainGenerator genV1 = new TerrainGenerator(seed, new WorldBounds(cfgV1));
        TerrainGenerator genV2 = new TerrainGenerator(seed, new WorldBounds(cfgV2));

        // Terrain heightmap MUST stay identical between v1 and v2
        for (int wx = 1200; wx <= 1400; wx += 17) {
            for (int wz = 1200; wz <= 1400; wz += 17) {
                assert genV1.computeHeight(wx, wz) == genV2.computeHeight(wx, wz)
                        : "V2 vegetation changed terrain height at (" + wx + "," + wz + ")";
            }
        }

        // At least one chunk differs in vegetation between v1 and v2
        boolean vegetationChanged = false;
        for (int cx = 75; cx <= 82; cx++) {
            if (!Arrays.equals(genV1.generateChunk(cx, 78).getStateIds(), genV2.generateChunk(cx, 78).getStateIds())) {
                vegetationChanged = true;
                break;
            }
        }
        assert vegetationChanged : "Expected V2 vegetation chunks to differ from frozen V1 chunks";

        // Binary world.jmc persistence preserves generationVersion=1 and generationVersion=2 distinctly
        File tempDir = Files.createTempDirectory("mcj_v1_genver_").toFile();
        try {
            for (int ver : new int[]{1, 2}) {
                File f = new File(tempDir, "world_v" + ver + ".jmc");
                WorldSaveManager.SavedWorld sw = new WorldSaveManager.SavedWorld();
                sw.formatVersion = WorldSaveManager.FORMAT_VERSION;
                sw.worldId = UUID.randomUUID().toString();
                sw.name = "GenVer" + ver;
                sw.seed = seed;
                sw.generationVersion = ver;
                WorldSaveManager.saveBinaryDirect(sw, f);
                WorldSaveManager.SavedWorld loaded = WorldSaveManager.loadWorld(f);
                assert loaded != null && loaded.generationVersion == ver
                        : "generationVersion mismatch after round-trip for v" + ver;
                assert loaded.toWorldConfiguration().generationVersion() == ver;
            }
        } finally {
            deleteRecursive(tempDir);
        }
        System.out.println("[V1 Compatibility] V1 heightmap preserved, V2 vegetation distinct, world.jmc round-trips v1 & v2");
    }

    private static void testSpawnLocatorClearanceOnV2() {
        long[] seeds = {20261223L, 12345L, 987654321L, 8847291034L};
        for (long seed : seeds) {
            WorldBounds bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.VEGETATION_GENERATION_VERSION));
            TerrainGenerator gen = new TerrainGenerator(seed, bounds);
            SpawnLocator.SpawnPosition sp = SpawnLocator.findSafeSpawn(gen, bounds);
            assert SpawnLocator.isSafeSpawnPosition(gen, bounds, sp.x(), sp.y(), sp.z())
                    : "Unsafe spawn on V2 world for seed=" + seed + " at " + sp;
        }
        System.out.println("[V1 SpawnLocator] Safe unobstructed spawn verified across 4 seeds on V2");
    }

    private static void testV2CutoutMeshingAndFoliagePacking() {
        long seed = 20261223L;
        WorldBounds bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, WorldConfiguration.VEGETATION_GENERATION_VERSION));
        ChunkManager mgr = new ChunkManager(2, seed, null, bounds);
        int forestCx = 86, forestCz = 82;
        for (int cx = 40; cx <= 110; cx += 4) {
            if ("forest".equals(mgr.getGenerator().getBiomeSampler().getBiome(cx * 16 + 8, 82 * 16 + 8).getId())) {
                forestCx = cx;
                break;
            }
        }
        mgr.waitForInitialChunks(forestCx, forestCz, 1);
        Chunk c = mgr.getChunk(forestCx, forestCz);
        ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(ChunkNeighborhood.of(c, mgr));
        assert mesh.cutoutVertices.length > 0 && mesh.cutoutVertices.length % 13 == 0 : "Expected valid stride-13 cutout vertices";
        assert mesh.cutoutIndices.length > 0 && mesh.cutoutIndices.length % 6 == 0 : "Expected valid cutout indices";
        int expectedBytes = (mesh.solidVertices.length + mesh.cutoutVertices.length + mesh.waterVertices.length) * Float.BYTES
                + (mesh.solidIndices.length + mesh.cutoutIndices.length + mesh.waterIndices.length) * Integer.BYTES;
        assert mesh.getTotalBytes() == expectedBytes : "MeshData.getTotalBytes() mismatch";
        for (int i = 0; i < mesh.cutoutVertices.length; i += 13) {
            float packedG = mesh.cutoutVertices[i + 8];
            int sp = (int) Math.floor(packedG * 0.5f + 0.001f);
            float skyVis = packedG - sp * 2.0f;
            assert sp >= 0 && sp <= 5 : "Out-of-range packed foliage species: " + sp;
            assert skyVis >= -1e-4f && skyVis <= 1.0001f : "Out-of-range packed skyVis: " + skyVis;
        }
        mgr.shutdown();
        System.out.printf("[V1 Meshing] Cutout verts=%d indices=%d totalBytes=%,d B (packing intact)%n",
                mesh.cutoutVertices.length / 13, mesh.cutoutIndices.length, mesh.getTotalBytes());
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }
}
