package com.mcjournal.test;

import com.mcjournal.block.*;
import com.mcjournal.block.property.Axis;
import com.mcjournal.client.MaterialAtlasLoader;
import com.mcjournal.client.ProceduralTextureGenerator;
import com.mcjournal.client.TextureAtlas;

import java.nio.ByteBuffer;
import java.util.*;

/**
 * Automated verification suite for V2 — Block Identity.
 *
 * Covers:
 * 1. Exact stability of all existing block legacy IDs and pre-V2 atlas slot assignments
 *    (+ dedicated birch log end-cap slot 16).
 * 2. Authoritative BlockTextureSlots validation (zero missing, orphaned, duplicate, or invalid mappings).
 * 3. Deterministic atlas generation and performance sanity check.
 * 4. Grass/dirt material continuity and non-flat drooping turf fringe.
 * 5. Birch bark & end-cap visual distinctiveness from Oak.
 * 6. Stone / Cobblestone / Andesite / Diorite / Gravel material separation.
 * 7. M7 shader green-mask separation (green grass/leaves tinted; earth/stone/wood/flowers neutral).
 * 8. Binary cutout alpha integrity on all leaves and plants; full opacity on solid terrain/logs.
 * 9. Seamless edge continuity on horizontally/vertically tiling terrain blocks.
 */
public class BlockTextureIdentityTest {

    private static final int GRID = TextureAtlas.ATLAS_GRID;
    private static final int TILE = ProceduralTextureGenerator.TILE_SIZE;
    private static final int ATLAS_SIZE = GRID * TILE;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("     RUNNING V2: BLOCK TEXTURE IDENTITY TESTS    ");
        System.out.println("=================================================");

        testBlockIdsAndSlotStability();
        testMappingValidationAndOverrideSync();
        testAtlasDeterminismAndAlphaPolicies();
        testGrassDirtConnectedSystem();
        testBirchIdentityAndOrientation();
        testStoneFamilyDistinction();
        testBiomeGreenMaskCompatibility();
        testSeamlessTileBorders();

        System.out.println(">>> ALL V2 BLOCK TEXTURE IDENTITY TESTS PASSED! <<<\n");
    }

    private static ByteBuffer generateAtlasTimed(String label) {
        ByteBuffer buf = ByteBuffer.allocateDirect(ATLAS_SIZE * ATLAS_SIZE * 4);
        long t0 = System.nanoTime();
        ProceduralTextureGenerator.generateAtlas(buf, GRID);
        double ms = (System.nanoTime() - t0) / 1_000_000.0;
        if (label != null) {
            System.out.printf("  [Atlas Gen] %s: %.2f ms%n", label, ms);
        }
        return buf;
    }

    private static int pixelOffset(int slot, int x, int openGlY) {
        int col = slot % GRID;
        int row = slot / GRID;
        int slotX = col * TILE;
        int slotY = ((GRID - 1) - row) * TILE;
        return ((slotY + openGlY) * ATLAS_SIZE + (slotX + x)) * 4;
    }

    private static double srgbToLinear(int c) {
        double v = c / 255.0;
        return Math.pow(v, 2.2);
    }

    private static double greenMaskScore(int r, int g, int b) {
        double lr = srgbToLinear(r);
        double lg = srgbToLinear(g);
        double lb = srgbToLinear(b);
        return lg - Math.max(lr, lb * 0.90) * 1.05;
    }

    private static int[] avgRgb(ByteBuffer buf, int slot, boolean opaqueOnly) {
        long rSum = 0, gSum = 0, bSum = 0, count = 0;
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                int off = pixelOffset(slot, x, y);
                int a = buf.get(off + 3) & 0xFF;
                if (opaqueOnly && a < 128) continue;
                rSum += buf.get(off) & 0xFF;
                gSum += buf.get(off + 1) & 0xFF;
                bSum += buf.get(off + 2) & 0xFF;
                count++;
            }
        }
        assert count > 0 : "No sampled pixels in slot " + slot;
        return new int[]{(int) (rSum / count), (int) (gSum / count), (int) (bSum / count)};
    }

    private static double avgLuma(int[] rgb) {
        return (rgb[0] + rgb[1] + rgb[2]) / 3.0;
    }

    private static void testBlockIdsAndSlotStability() {
        System.out.print("[V2] Preserved block IDs & atlas slot assignments... ");

        Map<BlockType, Integer> expectedLegacyIds = new LinkedHashMap<>();
        expectedLegacyIds.put(Blocks.AIR, 0);
        expectedLegacyIds.put(Blocks.GRASS, 1);
        expectedLegacyIds.put(Blocks.DIRT, 2);
        expectedLegacyIds.put(Blocks.STONE, 3);
        expectedLegacyIds.put(Blocks.COBBLESTONE, 4);
        expectedLegacyIds.put(Blocks.SAND, 5);
        expectedLegacyIds.put(Blocks.BEDROCK, 6);
        expectedLegacyIds.put(Blocks.OAK_LOG, 7);
        expectedLegacyIds.put(Blocks.OAK_LEAVES, 8);
        expectedLegacyIds.put(Blocks.WATER, 10);
        expectedLegacyIds.put(Blocks.BIRCH_LOG, 11);
        expectedLegacyIds.put(Blocks.BIRCH_LEAVES, 12);
        expectedLegacyIds.put(Blocks.TALL_GRASS, 13);
        expectedLegacyIds.put(Blocks.POPPY, 14);
        expectedLegacyIds.put(Blocks.DANDELION, 15);
        expectedLegacyIds.put(Blocks.GRAVEL, 16);
        expectedLegacyIds.put(Blocks.ANDESITE, 17);
        expectedLegacyIds.put(Blocks.DIORITE, 18);
        expectedLegacyIds.put(Blocks.SPRUCE_LOG, 19);
        expectedLegacyIds.put(Blocks.SPRUCE_LEAVES, 20);
        expectedLegacyIds.put(Blocks.DARK_OAK_LOG, 21);
        expectedLegacyIds.put(Blocks.DARK_OAK_LEAVES, 22);
        expectedLegacyIds.put(Blocks.FERN, 23);
        expectedLegacyIds.put(Blocks.CORNFLOWER, 24);
        expectedLegacyIds.put(Blocks.OXEYE_DAISY, 25);
        expectedLegacyIds.put(Blocks.DEAD_BUSH, 26);
        // E3 ecological surface blocks (strictly IDs >= 27)
        expectedLegacyIds.put(Blocks.SNOW, 27);
        expectedLegacyIds.put(Blocks.PACKED_ICE, 28);
        expectedLegacyIds.put(Blocks.MOSS_BLOCK, 29);
        expectedLegacyIds.put(Blocks.COARSE_DIRT, 30);

        assert Blocks.getAll().size() == expectedLegacyIds.size()
            : "Unexpected block count change: " + Blocks.getAll().size();
        for (Map.Entry<BlockType, Integer> e : expectedLegacyIds.entrySet()) {
            assert (e.getKey().getLegacyId() & 0xFF) == e.getValue()
                : "Legacy ID changed for " + e.getKey().getId();
        }

        // Exact pre-V2 slot assignments (plus new dedicated BIRCH_LOG_TOP = 16)
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 2) == 0;
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 0) == 1;
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 1) == 1;
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 4) == 1;
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 5) == 1;
        assert Blocks.GRASS.getTextureSlot(Blocks.GRASS.getDefaultState(), 3) == 2;
        assert Blocks.DIRT.getTextureSlot(Blocks.DIRT.getDefaultState(), 0) == 2;
        assert Blocks.STONE.getTextureSlot(Blocks.STONE.getDefaultState(), 0) == 3;
        assert Blocks.COBBLESTONE.getTextureSlot(Blocks.COBBLESTONE.getDefaultState(), 0) == 4;
        assert Blocks.SAND.getTextureSlot(Blocks.SAND.getDefaultState(), 0) == 5;
        assert Blocks.BEDROCK.getTextureSlot(Blocks.BEDROCK.getDefaultState(), 0) == 6;
        assert Blocks.OAK_LOG.getTextureSlot(Blocks.OAK_LOG.getDefaultState(), 0) == 7;
        assert Blocks.OAK_LOG.getTextureSlot(Blocks.OAK_LOG.getDefaultState(), 2) == 8;
        assert Blocks.OAK_LEAVES.getTextureSlot(Blocks.OAK_LEAVES.getDefaultState(), 0) == 9;
        assert Blocks.WATER.getTextureSlot(Blocks.WATER.getDefaultState(), 0) == 11;
        assert Blocks.TALL_GRASS.getTextureSlot(Blocks.TALL_GRASS.getDefaultState(), 0) == 12;
        assert Blocks.POPPY.getTextureSlot(Blocks.POPPY.getDefaultState(), 0) == 13;
        assert Blocks.DANDELION.getTextureSlot(Blocks.DANDELION.getDefaultState(), 0) == 14;
        assert Blocks.BIRCH_LOG.getTextureSlot(Blocks.BIRCH_LOG.getDefaultState(), 0) == 15;
        assert Blocks.BIRCH_LOG.getTextureSlot(Blocks.BIRCH_LOG.getDefaultState(), 2) == 16;
        assert Blocks.GRAVEL.getTextureSlot(Blocks.GRAVEL.getDefaultState(), 0) == 19;
        assert Blocks.ANDESITE.getTextureSlot(Blocks.ANDESITE.getDefaultState(), 0) == 20;
        assert Blocks.DIORITE.getTextureSlot(Blocks.DIORITE.getDefaultState(), 0) == 21;
        assert Blocks.BIRCH_LEAVES.getTextureSlot(Blocks.BIRCH_LEAVES.getDefaultState(), 0) == 22;
        assert Blocks.SPRUCE_LOG.getTextureSlot(Blocks.SPRUCE_LOG.getDefaultState(), 0) == 23;
        assert Blocks.SPRUCE_LOG.getTextureSlot(Blocks.SPRUCE_LOG.getDefaultState(), 2) == 24;
        assert Blocks.SPRUCE_LEAVES.getTextureSlot(Blocks.SPRUCE_LEAVES.getDefaultState(), 0) == 25;
        assert Blocks.DARK_OAK_LOG.getTextureSlot(Blocks.DARK_OAK_LOG.getDefaultState(), 0) == 26;
        assert Blocks.DARK_OAK_LOG.getTextureSlot(Blocks.DARK_OAK_LOG.getDefaultState(), 2) == 27;
        assert Blocks.DARK_OAK_LEAVES.getTextureSlot(Blocks.DARK_OAK_LEAVES.getDefaultState(), 0) == 28;
        assert Blocks.FERN.getTextureSlot(Blocks.FERN.getDefaultState(), 0) == 29;
        assert Blocks.CORNFLOWER.getTextureSlot(Blocks.CORNFLOWER.getDefaultState(), 0) == 30;
        assert Blocks.OXEYE_DAISY.getTextureSlot(Blocks.OXEYE_DAISY.getDefaultState(), 0) == 31;
        assert Blocks.DEAD_BUSH.getTextureSlot(Blocks.DEAD_BUSH.getDefaultState(), 0) == 32;
        // E3 ecological surface slots (strictly >= 33)
        assert Blocks.SNOW.getTextureSlot(Blocks.SNOW.getDefaultState(), 0) == 33;
        assert Blocks.PACKED_ICE.getTextureSlot(Blocks.PACKED_ICE.getDefaultState(), 0) == 34;
        assert Blocks.MOSS_BLOCK.getTextureSlot(Blocks.MOSS_BLOCK.getDefaultState(), 0) == 35;
        assert Blocks.COARSE_DIRT.getTextureSlot(Blocks.COARSE_DIRT.getDefaultState(), 0) == 36;

        // Every block's display tile stays aligned with its face mapping
        for (BlockType block : Blocks.getAll()) {
            if (block == Blocks.AIR) continue;
            assert block.getDisplayFaceTile() == BlockTextureSlots.getDisplayTile(block.getLegacyId())
                : "Display tile mismatch for " + block.getId();
        }
        System.out.println("PASSED");
    }

    private static void testMappingValidationAndOverrideSync() {
        System.out.print("[V2] Explicit override architecture & validator... ");
        List<String> errors = BlockTextureSlots.validateMappings(Blocks.getAll());
        assert errors.isEmpty() : "Mapping validation failed: " + errors;
        assert MaterialAtlasLoader.DEFAULT_SLOT_FILES == BlockTextureSlots.SLOT_FILENAMES
            : "MaterialAtlasLoader.DEFAULT_SLOT_FILES must delegate directly to BlockTextureSlots.SLOT_FILENAMES";
        assert BlockTextureSlots.SLOT_FILENAMES.size() == 34 : "Expected 34 active override filenames (30 V2 + 4 E3)";

        // Confirm validator catches a missing mapping when given a synthetic unmapped block
        BlockType unmapped = new BlockType.Builder("test_unmapped", (byte) 99).name("Unmapped").build();
        List<String> caught = BlockTextureSlots.validateMappings(List.of(unmapped));
        assert !caught.isEmpty() && caught.get(0).contains("test_unmapped")
            : "Validator must catch unmapped blocks, got: " + caught;

        System.out.println("PASSED");
    }

    private static void testAtlasDeterminismAndAlphaPolicies() {
        System.out.println("[V2] Determinism, active slot coverage & alpha policies...");
        ByteBuffer a = generateAtlasTimed("run 1");
        ByteBuffer b = generateAtlasTimed("run 2");

        // Bit-for-bit determinism across repeated generations
        assert a.capacity() == b.capacity();
        for (int i = 0; i < a.capacity(); i++) {
            assert a.get(i) == b.get(i) : "Non-deterministic atlas byte at index " + i;
        }

        // Every active slot must contain non-empty pixels and obey its block's alpha contract
        Set<Integer> leafAndPlantSlots = Set.of(
            BlockTextureSlots.OAK_LEAVES, BlockTextureSlots.BIRCH_LEAVES,
            BlockTextureSlots.SPRUCE_LEAVES, BlockTextureSlots.DARK_OAK_LEAVES,
            BlockTextureSlots.TALL_GRASS, BlockTextureSlots.POPPY, BlockTextureSlots.DANDELION,
            BlockTextureSlots.FERN, BlockTextureSlots.CORNFLOWER, BlockTextureSlots.OXEYE_DAISY,
            BlockTextureSlots.DEAD_BUSH
        );

        for (int slot : BlockTextureSlots.SLOT_FILENAMES.keySet()) {
            int opaque = 0;
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    int alpha = a.get(pixelOffset(slot, x, y) + 3) & 0xFF;
                    if (slot == BlockTextureSlots.WATER) {
                        assert alpha > 0 && alpha < 255 : "Water slot should remain semi-translucent";
                        opaque++;
                    } else if (leafAndPlantSlots.contains(slot)) {
                        assert alpha == 0 || alpha == 255 : "Cutout slot " + slot + " must use strict binary alpha, got " + alpha;
                        if (alpha == 255) opaque++;
                    } else {
                        assert alpha == 255 : "Solid slot " + slot + " must be fully opaque, got " + alpha;
                        opaque++;
                    }
                }
            }
            assert opaque > 150 : "Active slot " + slot + " looks empty (opaque=" + opaque + ")";
        }

        // Unused slots remain transparent zero
        for (int slot = 0; slot < BlockTextureSlots.TOTAL_SLOTS; slot++) {
            if (BlockTextureSlots.SLOT_FILENAMES.containsKey(slot)) continue;
            for (int y = 0; y < TILE; y += 8) {
                for (int x = 0; x < TILE; x += 8) {
                    assert (a.get(pixelOffset(slot, x, y) + 3) & 0xFF) == 0
                        : "Unused slot " + slot + " should stay empty";
                }
            }
        }
        System.out.println("  PASSED");
    }

    private static void testGrassDirtConnectedSystem() {
        System.out.print("[V2] Grass & dirt connected material identity... ");
        ByteBuffer buf = generateAtlasTimed(null);

        // 1. Bottom half (rows 0..31) of grass_side matches dirt pixel-for-pixel
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < TILE; x++) {
                int gsOff = pixelOffset(BlockTextureSlots.GRASS_SIDE, x, y);
                int dtOff = pixelOffset(BlockTextureSlots.DIRT, x, y);
                for (int c = 0; c < 4; c++) {
                    assert buf.get(gsOff + c) == buf.get(dtOff + c)
                        : "Grass side lower soil diverged from dirt at (" + x + "," + y + ")";
                }
            }
        }

        // 2. Grass fringe is NOT a flat green stripe — depth varies meaningfully across X
        int minGreenRow = TILE, maxGreenRow = 0;
        for (int x = 0; x < TILE; x++) {
            int lowestGreenY = TILE - 1;
            for (int y = TILE - 1; y >= 0; y--) {
                int off = pixelOffset(BlockTextureSlots.GRASS_SIDE, x, y);
                int r = buf.get(off) & 0xFF;
                int g = buf.get(off + 1) & 0xFF;
                int b = buf.get(off + 2) & 0xFF;
                if (g > r + 15 && g > b + 15) {
                    lowestGreenY = y;
                } else {
                    break;
                }
            }
            if (lowestGreenY < minGreenRow) minGreenRow = lowestGreenY;
            if (lowestGreenY > maxGreenRow) maxGreenRow = lowestGreenY;
        }
        int depthSpread = maxGreenRow - minGreenRow;
        assert depthSpread >= 6 : "Grass side fringe looks too flat (spread=" + depthSpread + " px)";

        // 3. Top row of grass_side aligns closely with grass_top average tone
        int[] topAvg = avgRgb(buf, BlockTextureSlots.GRASS_TOP, true);
        long rs = 0, gs = 0, bs = 0;
        for (int x = 0; x < TILE; x++) {
            int off = pixelOffset(BlockTextureSlots.GRASS_SIDE, x, TILE - 1);
            rs += buf.get(off) & 0xFF;
            gs += buf.get(off + 1) & 0xFF;
            bs += buf.get(off + 2) & 0xFF;
        }
        int[] rimAvg = {(int) (rs / TILE), (int) (gs / TILE), (int) (bs / TILE)};
        assert Math.abs(topAvg[1] - rimAvg[1]) <= 25
            : "Grass side top rim green (" + rimAvg[1] + ") clashes with grass top (" + topAvg[1] + ")";

        System.out.println("PASSED (fringe spread=" + depthSpread + " px)");
    }

    private static void testBirchIdentityAndOrientation() {
        System.out.print("[V2] Birch bark & dedicated end-cap identity... ");
        ByteBuffer buf = generateAtlasTimed(null);

        // Axis orientation check across all 3 axes and 6 faces
        for (Axis axis : Axis.values()) {
            BlockState state = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, axis);
            for (int face = 0; face < 6; face++) {
                boolean expectCap = switch (axis) {
                    case X -> face == 0 || face == 1;
                    case Y -> face == 2 || face == 3;
                    case Z -> face == 4 || face == 5;
                };
                int expectedSlot = expectCap ? BlockTextureSlots.BIRCH_LOG_TOP : BlockTextureSlots.BIRCH_LOG_SIDE;
                int actualSlot = Blocks.BIRCH_LOG.getTextureSlot(state, face);
                assert actualSlot == expectedSlot
                    : "Birch axis=" + axis + " face=" + face + " expected slot " + expectedSlot + ", got " + actualSlot;
            }
        }

        // Birch bark must be noticeably paler than Oak bark AND contain dark charcoal lenticels
        int[] birchBark = avgRgb(buf, BlockTextureSlots.BIRCH_LOG_SIDE, true);
        int[] oakBark = avgRgb(buf, BlockTextureSlots.OAK_LOG_SIDE, true);
        assert avgLuma(birchBark) > avgLuma(oakBark) + 80.0
            : "Birch bark must read clearly lighter than oak bark (" + avgLuma(birchBark) + " vs " + avgLuma(oakBark) + ")";

        int darkLenticelPixels = 0;
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                int off = pixelOffset(BlockTextureSlots.BIRCH_LOG_SIDE, x, y);
                int luma = ((buf.get(off) & 0xFF) + (buf.get(off + 1) & 0xFF) + (buf.get(off + 2) & 0xFF)) / 3;
                if (luma < 85) darkLenticelPixels++;
            }
        }
        assert darkLenticelPixels >= 200 : "Birch bark missing distinct dark lenticel markings: " + darkLenticelPixels;

        // Birch end-cap must be visually lighter than Oak end-cap
        int[] birchCap = avgRgb(buf, BlockTextureSlots.BIRCH_LOG_TOP, true);
        int[] oakCap = avgRgb(buf, BlockTextureSlots.OAK_LOG_TOP, true);
        assert avgLuma(birchCap) > avgLuma(oakCap) + 20.0
            : "Birch end-cap must read paler than oak end-cap (" + avgLuma(birchCap) + " vs " + avgLuma(oakCap) + ")";

        // Dark Oak & Spruce bark lifted out of crushed black for readability
        int[] darkOakBark = avgRgb(buf, BlockTextureSlots.DARK_OAK_LOG_SIDE, true);
        int[] spruceBark = avgRgb(buf, BlockTextureSlots.SPRUCE_LOG_SIDE, true);
        assert avgLuma(darkOakBark) >= 42.0 : "Dark oak bark too crushed/black: " + avgLuma(darkOakBark);
        assert avgLuma(spruceBark) > avgLuma(darkOakBark) + 5.0 : "Spruce bark should read warmer/lighter than dark oak";

        System.out.println("PASSED");
    }

    private static void testStoneFamilyDistinction() {
        System.out.print("[V2] Stone, cobblestone, andesite, diorite & gravel separation... ");
        ByteBuffer buf = generateAtlasTimed(null);

        int[] stone = avgRgb(buf, BlockTextureSlots.STONE, true);
        int[] andesite = avgRgb(buf, BlockTextureSlots.ANDESITE, true);
        int[] diorite = avgRgb(buf, BlockTextureSlots.DIORITE, true);
        int[] gravel = avgRgb(buf, BlockTextureSlots.GRAVEL, true);

        // Diorite clearly brighter than stone & andesite
        assert avgLuma(diorite) > avgLuma(stone) + 30.0
            : "Diorite should be noticeably lighter than stone (" + avgLuma(diorite) + " vs " + avgLuma(stone) + ")";
        // Andesite subtly cooler than neutral stone/gravel
        assert andesite[2] >= andesite[0] + 4
            : "Andesite should have a subtle cool slate undertone: " + Arrays.toString(andesite);
        // Gravel warmer (R >= B) than cool andesite
        assert gravel[0] >= gravel[2] + 4
            : "Gravel should read warmer taupe than cool andesite: " + Arrays.toString(gravel);

        // Cobblestone must have significantly higher texture contrast (std-dev of luma) than calm monolithic Stone
        double stoneVar = lumaStdDev(buf, BlockTextureSlots.STONE);
        double cobbleVar = lumaStdDev(buf, BlockTextureSlots.COBBLESTONE);
        assert cobbleVar > stoneVar * 2.0
            : "Cobblestone should be clearly more sculpted/contrasted than calm Stone (" + cobbleVar + " vs " + stoneVar + ")";

        System.out.printf("PASSED (stoneStd=%.1f cobbleStd=%.1f)%n", stoneVar, cobbleVar);
    }

    private static double lumaStdDev(ByteBuffer buf, int slot) {
        double sum = 0;
        double sumSq = 0;
        int n = TILE * TILE;
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                int off = pixelOffset(slot, x, y);
                double l = ((buf.get(off) & 0xFF) + (buf.get(off + 1) & 0xFF) + (buf.get(off + 2) & 0xFF)) / 3.0;
                sum += l;
                sumSq += l * l;
            }
        }
        double mean = sum / n;
        return Math.sqrt(Math.max(0.0, sumSq / n - mean * mean));
    }

    private static void testBiomeGreenMaskCompatibility() {
        System.out.print("[V2] M7 shader biome green-mask compatibility... ");
        ByteBuffer buf = generateAtlasTimed(null);

        // Green surfaces must have high average green-mask score so M7 biome tint applies cleanly
        int[] tintedSlots = {
            BlockTextureSlots.GRASS_TOP,
            BlockTextureSlots.OAK_LEAVES,
            BlockTextureSlots.BIRCH_LEAVES,
            BlockTextureSlots.SPRUCE_LEAVES,
            BlockTextureSlots.DARK_OAK_LEAVES
        };
        for (int slot : tintedSlots) {
            int[] avg = avgRgb(buf, slot, true);
            double score = greenMaskScore(avg[0], avg[1], avg[2]);
            assert score > 0.025
                : "Biome-tinted slot " + slot + " fell outside M7 green mask (score=" + score + ", rgb=" + Arrays.toString(avg) + ")";
        }

        // Non-tinted solid materials must NOT trip the M7 green tint mask
        int[] neutralSlots = {
            BlockTextureSlots.DIRT, BlockTextureSlots.STONE, BlockTextureSlots.COBBLESTONE,
            BlockTextureSlots.SAND, BlockTextureSlots.BEDROCK, BlockTextureSlots.GRAVEL,
            BlockTextureSlots.ANDESITE, BlockTextureSlots.DIORITE,
            BlockTextureSlots.OAK_LOG_SIDE, BlockTextureSlots.OAK_LOG_TOP,
            BlockTextureSlots.BIRCH_LOG_SIDE, BlockTextureSlots.BIRCH_LOG_TOP,
            BlockTextureSlots.SPRUCE_LOG_SIDE, BlockTextureSlots.SPRUCE_LOG_TOP,
            BlockTextureSlots.DARK_OAK_LOG_SIDE, BlockTextureSlots.DARK_OAK_LOG_TOP
        };
        for (int slot : neutralSlots) {
            int tintedPixels = 0;
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    int off = pixelOffset(slot, x, y);
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    if (greenMaskScore(r, g, b) > 0.006) {
                        tintedPixels++;
                    }
                }
            }
            assert tintedPixels == 0
                : "Neutral slot " + slot + " has " + tintedPixels + " pixels bleeding into M7 green biome mask";
        }
        System.out.println("PASSED");
    }

    private static void testSeamlessTileBorders() {
        System.out.print("[V2] Seamless tiling border continuity... ");
        ByteBuffer buf = generateAtlasTimed(null);

        // Seamless in both X and Y
        int[] seamlessXY = {
            BlockTextureSlots.GRASS_TOP, BlockTextureSlots.DIRT, BlockTextureSlots.STONE,
            BlockTextureSlots.COBBLESTONE, BlockTextureSlots.SAND, BlockTextureSlots.GRAVEL,
            BlockTextureSlots.ANDESITE, BlockTextureSlots.DIORITE, BlockTextureSlots.BEDROCK
        };
        for (int slot : seamlessXY) {
            double avgXDiff = edgeDiffX(buf, slot);
            double avgYDiff = edgeDiffY(buf, slot);
            double maxInternalX = maxAdjacentColumnDiff(buf, slot);
            double maxInternalY = maxAdjacentRowDiff(buf, slot);
            // Wrapped seam must stay consistent with internal texel-to-texel contrast (no artificial border cut)
            assert avgXDiff <= Math.max(28.0, maxInternalX * 1.15 + 4.0)
                : "Visible horizontal seam in slot " + slot + " (edge=" + avgXDiff + ", maxInternal=" + maxInternalX + ")";
            assert avgYDiff <= Math.max(28.0, maxInternalY * 1.15 + 4.0)
                : "Visible vertical seam in slot " + slot + " (edge=" + avgYDiff + ", maxInternal=" + maxInternalY + ")";
        }

        // Seamless horizontally across side faces
        int[] seamlessX = {
            BlockTextureSlots.GRASS_SIDE, BlockTextureSlots.OAK_LOG_SIDE,
            BlockTextureSlots.BIRCH_LOG_SIDE, BlockTextureSlots.SPRUCE_LOG_SIDE,
            BlockTextureSlots.DARK_OAK_LOG_SIDE
        };
        for (int slot : seamlessX) {
            double avgXDiff = edgeDiffX(buf, slot);
            double maxInternalX = maxAdjacentColumnDiff(buf, slot);
            assert avgXDiff <= Math.max(32.0, maxInternalX * 1.15 + 4.0)
                : "Visible horizontal seam on side slot " + slot + " (edge=" + avgXDiff + ", maxInternal=" + maxInternalX + ")";
        }
        System.out.println("PASSED");
    }

    private static double maxAdjacentColumnDiff(ByteBuffer buf, int slot) {
        double max = 0.0;
        for (int x = 0; x < TILE - 1; x++) {
            long sum = 0;
            for (int y = 0; y < TILE; y++) {
                int l = pixelOffset(slot, x, y);
                int r = pixelOffset(slot, x + 1, y);
                sum += Math.abs((buf.get(l) & 0xFF) - (buf.get(r) & 0xFF))
                    + Math.abs((buf.get(l + 1) & 0xFF) - (buf.get(r + 1) & 0xFF))
                    + Math.abs((buf.get(l + 2) & 0xFF) - (buf.get(r + 2) & 0xFF));
            }
            double avg = sum / (double) (TILE * 3);
            if (avg > max) max = avg;
        }
        return max;
    }

    private static double maxAdjacentRowDiff(ByteBuffer buf, int slot) {
        double max = 0.0;
        for (int y = 0; y < TILE - 1; y++) {
            long sum = 0;
            for (int x = 0; x < TILE; x++) {
                int b = pixelOffset(slot, x, y);
                int t = pixelOffset(slot, x, y + 1);
                sum += Math.abs((buf.get(b) & 0xFF) - (buf.get(t) & 0xFF))
                    + Math.abs((buf.get(b + 1) & 0xFF) - (buf.get(t + 1) & 0xFF))
                    + Math.abs((buf.get(b + 2) & 0xFF) - (buf.get(t + 2) & 0xFF));
            }
            double avg = sum / (double) (TILE * 3);
            if (avg > max) max = avg;
        }
        return max;
    }

    private static double edgeDiffX(ByteBuffer buf, int slot) {
        long sum = 0;
        for (int y = 0; y < TILE; y++) {
            int l = pixelOffset(slot, 0, y);
            int r = pixelOffset(slot, TILE - 1, y);
            sum += Math.abs((buf.get(l) & 0xFF) - (buf.get(r) & 0xFF))
                + Math.abs((buf.get(l + 1) & 0xFF) - (buf.get(r + 1) & 0xFF))
                + Math.abs((buf.get(l + 2) & 0xFF) - (buf.get(r + 2) & 0xFF));
        }
        return sum / (double) (TILE * 3);
    }

    private static double edgeDiffY(ByteBuffer buf, int slot) {
        long sum = 0;
        for (int x = 0; x < TILE; x++) {
            int b = pixelOffset(slot, x, 0);
            int t = pixelOffset(slot, x, TILE - 1);
            sum += Math.abs((buf.get(b) & 0xFF) - (buf.get(t) & 0xFF))
                + Math.abs((buf.get(b + 1) & 0xFF) - (buf.get(t + 1) & 0xFF))
                + Math.abs((buf.get(b + 2) & 0xFF) - (buf.get(t + 2) & 0xFF));
        }
        return sum / (double) (TILE * 3);
    }
}
