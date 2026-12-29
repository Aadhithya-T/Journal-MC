package com.mcjournal.test;

import com.mcjournal.GreedySliceMesher;
import com.mcjournal.client.MaterialAtlasLoader;
import com.mcjournal.client.ProceduralTextureGenerator;
import com.mcjournal.client.TextureAtlas;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.*;
import java.util.*;

/**
 * Headless test suite for Phase 2: MaterialAtlasLoader (optional albedo-only PNG overrides).
 *
 * Verifies:
 * 1. Loading all 6 representative 64x64 RGBA8 PNG fixtures from assets/materials/fixtures/.
 * 2. Exact vertical flip orientation (top edge of grass_side.png lands at top of OpenGL atlas slot).
 * 3. Un-overridden slots remain bit-identical to ProceduralTextureGenerator.
 * 4. Missing-file fallback leaves procedural pixels intact with zero rejections.
 * 5. Strict rejection of wrong dimensions (32x32), non-RGBA channels (3-channel RGB),
 *    empty files, and corrupt image bytes.
 * 6. Invalid slot indices and path traversal filenames rejected safely.
 * 7. Atlas UV convention unchanged across all 6 overridden slots.
 * 8. Calling thread's STBImage vertical flip state is restored to false after load.
 */
public class MaterialAtlasLoaderTest {

    private static final int GRID = TextureAtlas.ATLAS_GRID;
    private static final int TILE = ProceduralTextureGenerator.TILE_SIZE;
    private static final int ATLAS_SIZE = GRID * TILE;

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING PHASE 2: MATERIAL ATLAS LOADER TESTS  ");
        System.out.println("=================================================");

        testLoadAllSixRepresentativeFixtures();
        testVerticalFlipOrientationMatchesOpenGL();
        testMissingFileFallbackPreservesProcedural();
        testInvalidDimensionChannelAndCorruptRejection();
        testNullMissingDirInvalidSlotAndTraversalGuards();
        testUvConventionUnchanged();
        testThreadLocalFlipStateRestored();

        System.out.println(">>> ALL PHASE 2 MATERIAL ATLAS LOADER TESTS PASSED! <<<\n");
    }

    private static ByteBuffer createProceduralAtlas() {
        ByteBuffer buf = MemoryUtil.memAlloc(ATLAS_SIZE * ATLAS_SIZE * 4);
        ProceduralTextureGenerator.generateAtlas(buf, GRID);
        return buf;
    }

    private static int pixelOffset(int slot, int localX, int openGlY) {
        int col = slot % GRID;
        int row = slot / GRID;
        int slotX = col * TILE;
        int slotY = ((GRID - 1) - row) * TILE;
        return ((slotY + openGlY) * ATLAS_SIZE + (slotX + localX)) * 4;
    }

    private static boolean slotBytesEqual(ByteBuffer a, ByteBuffer b, int slot) {
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                int off = pixelOffset(slot, x, y);
                for (int c = 0; c < 4; c++) {
                    if (a.get(off + c) != b.get(off + c)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void testLoadAllSixRepresentativeFixtures() {
        System.out.print("[Phase 2 Mat] Load all 6 64x64 RGBA PNG fixtures... ");
        Path fixturesDir = Path.of("assets/materials/fixtures");
        assert Files.isDirectory(fixturesDir) : "Fixtures directory missing: " + fixturesDir;

        ByteBuffer baseline = createProceduralAtlas();
        ByteBuffer modified = createProceduralAtlas();
        try {
            MaterialAtlasLoader.LoadReport report = MaterialAtlasLoader.applyOverrides(modified, GRID, fixturesDir);
            int expectedTotal = MaterialAtlasLoader.DEFAULT_SLOT_FILES.size();
            assert expectedTotal == 34 : "Expected 34 active atlas override mappings (30 V2 + 4 E3), got " + expectedTotal;
            assert report.loadedSlots().size() == 6 : "Expected 6 loaded fixture slots, got " + report.summary();
            assert report.fallbackSlots().size() == expectedTotal - 6 : "Expected " + (expectedTotal - 6) + " fallbacks, got " + report.summary();
            assert !report.hasRejections() : "Expected 0 rejections, got " + report.rejectedSlots();

            int[] expectedLoaded = {0, 1, 2, 3, 7, 8};
            for (int slot : expectedLoaded) {
                assert report.loadedSlots().contains(slot) : "Missing loaded slot " + slot;
                assert !slotBytesEqual(baseline, modified, slot) : "Slot " + slot + " was not updated by override";
            }

            // Un-overridden slots (including new dedicated birch_log_top slot 16) must stay bit-for-bit identical
            int[] untouchedSlots = {4, 5, 6, 9, 11, 15, 16, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36};
            for (int slot : untouchedSlots) {
                assert slotBytesEqual(baseline, modified, slot) : "Untouched slot " + slot + " was corrupted";
            }
        } finally {
            MemoryUtil.memFree(baseline);
            MemoryUtil.memFree(modified);
        }
        System.out.println("PASSED");
    }

    private static void testVerticalFlipOrientationMatchesOpenGL() throws IOException {
        System.out.print("[Phase 2 Mat] Vertical flip orientation (top-down PNG -> OpenGL bottom-left)... ");
        Path tempDir = Files.createTempDirectory("mcj_phase2_flip_");
        ByteBuffer buf = createProceduralAtlas();
        try {
            // Top half (PNG y=0..31) pure RED, bottom half (PNG y=32..63) pure BLUE
            BufferedImage img = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < TILE; y++) {
                int argb = (y < TILE / 2) ? 0xFFFF0000 : 0xFF0000FF;
                for (int x = 0; x < TILE; x++) {
                    img.setRGB(x, y, argb);
                }
            }
            ImageIO.write(img, "PNG", tempDir.resolve("grass_side.png").toFile());

            MaterialAtlasLoader.LoadReport report = MaterialAtlasLoader.applyOverrides(
                buf, GRID, tempDir, Map.of(1, "grass_side.png")
            );
            assert report.loadedSlots().equals(List.of(1)) : "Expected slot 1 loaded";

            // In OpenGL bottom-left layout, openGlY=63 is TOP (must be RED), openGlY=0 is BOTTOM (must be BLUE)
            int topOff = pixelOffset(1, 10, TILE - 1);
            assert (buf.get(topOff) & 255) == 255 && (buf.get(topOff + 2) & 255) == 0
                : "Top row in OpenGL atlas should be RED from PNG y=0";

            int botOff = pixelOffset(1, 10, 0);
            assert (buf.get(botOff) & 255) == 0 && (buf.get(botOff + 2) & 255) == 255
                : "Bottom row in OpenGL atlas should be BLUE from PNG y=63";
        } finally {
            MemoryUtil.memFree(buf);
            cleanup(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void testMissingFileFallbackPreservesProcedural() throws IOException {
        System.out.print("[Phase 2 Mat] Missing-file fallback preserves procedural tiles... ");
        Path tempDir = Files.createTempDirectory("mcj_phase2_fallback_");
        ByteBuffer baseline = createProceduralAtlas();
        ByteBuffer modified = createProceduralAtlas();
        try {
            Files.copy(Path.of("assets/materials/fixtures/stone.png"), tempDir.resolve("stone.png"));

            MaterialAtlasLoader.LoadReport report = MaterialAtlasLoader.applyOverrides(modified, GRID, tempDir);
            assert report.loadedSlots().equals(List.of(3)) : "Only slot 3 should load";
            assert report.fallbackSlots().size() == MaterialAtlasLoader.DEFAULT_SLOT_FILES.size() - 1
                : "Expected " + (MaterialAtlasLoader.DEFAULT_SLOT_FILES.size() - 1) + " fallbacks, got " + report.fallbackSlots().size();
            assert !report.hasRejections() : "Missing files must not be reported as rejections";

            assert !slotBytesEqual(baseline, modified, 3);
            for (int slot : new int[]{0, 1, 2, 7, 8}) {
                assert slotBytesEqual(baseline, modified, slot) : "Fallback slot " + slot + " was altered";
            }
        } finally {
            MemoryUtil.memFree(baseline);
            MemoryUtil.memFree(modified);
            cleanup(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void testInvalidDimensionChannelAndCorruptRejection() throws IOException {
        System.out.print("[Phase 2 Mat] Reject wrong size, RGB (no alpha), empty & corrupt files... ");
        Path tempDir = Files.createTempDirectory("mcj_phase2_invalid_");
        ByteBuffer baseline = createProceduralAtlas();
        ByteBuffer modified = createProceduralAtlas();
        try {
            // Slot 0: wrong dimension (32x32 RGBA)
            BufferedImage small = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
            ImageIO.write(small, "PNG", tempDir.resolve("grass_top.png").toFile());

            // Slot 1: wrong channel count (64x64 RGB without alpha)
            BufferedImage rgbOnly = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB);
            ImageIO.write(rgbOnly, "PNG", tempDir.resolve("grass_side.png").toFile());

            // Slot 2: corrupt non-PNG bytes
            Files.write(tempDir.resolve("dirt.png"), "not a valid png file".getBytes());

            // Slot 3: empty 0-byte file
            Files.write(tempDir.resolve("stone.png"), new byte[0]);

            // Slot 4: oversized file (> MAX_OVERRIDE_FILE_BYTES)
            Files.write(tempDir.resolve("cobblestone.png"), new byte[(int) MaterialAtlasLoader.MAX_OVERRIDE_FILE_BYTES + 1]);

            MaterialAtlasLoader.LoadReport report = MaterialAtlasLoader.applyOverrides(modified, GRID, tempDir);
            assert report.loadedSlots().isEmpty() : "No invalid files should load";
            assert report.rejectedSlots().size() == 5 : "Expected 5 rejections, got " + report.rejectedSlots();
            assert report.fallbackSlots().size() == MaterialAtlasLoader.DEFAULT_SLOT_FILES.size() - 5
                : "Expected missing-file fallbacks for remaining active slots, got " + report.fallbackSlots().size();

            assert report.rejectedSlots().get(0).contains("32x32");
            assert report.rejectedSlots().get(1).contains("channel count 3");
            assert report.rejectedSlots().get(2).contains("Invalid");
            assert report.rejectedSlots().get(3).contains("Empty");
            assert report.rejectedSlots().get(4).contains("maximum allowed size");

            // All slots must stay untouched procedural pixels
            for (int slot : new int[]{0, 1, 2, 3, 7, 8}) {
                assert slotBytesEqual(baseline, modified, slot) : "Rejected slot " + slot + " corrupted atlas";
            }
        } finally {
            MemoryUtil.memFree(baseline);
            MemoryUtil.memFree(modified);
            cleanup(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void testNullMissingDirInvalidSlotAndTraversalGuards() throws IOException {
        System.out.print("[Phase 2 Mat] Null/missing dir, slot range & path traversal guards... ");
        Path tempDir = Files.createTempDirectory("mcj_phase2_guard_");
        ByteBuffer buf = createProceduralAtlas();
        try {
            MaterialAtlasLoader.LoadReport rNull = MaterialAtlasLoader.applyOverrides(buf, GRID, null);
            assert rNull.loadedSlots().isEmpty() && !rNull.hasRejections();

            MaterialAtlasLoader.LoadReport rMissing = MaterialAtlasLoader.applyOverrides(buf, GRID, tempDir.resolve("does_not_exist"));
            assert rMissing.loadedSlots().isEmpty() && rMissing.fallbackSlots().size() == MaterialAtlasLoader.DEFAULT_SLOT_FILES.size();

            Map<Integer, String> badMap = new LinkedHashMap<>();
            badMap.put(-1, "stone.png");
            badMap.put(GRID * GRID, "stone.png");
            badMap.put(3, "../escape.png");
            badMap.put(4, "sub/cobblestone.png");
            badMap.put(5, "sand.jpg");
            MaterialAtlasLoader.LoadReport rBad = MaterialAtlasLoader.applyOverrides(buf, GRID, tempDir, badMap);
            assert rBad.loadedSlots().isEmpty();
            assert rBad.rejectedSlots().size() == 5 : "Expected 5 rejections, got " + rBad.rejectedSlots();

            // Verify overriding dedicated birch_log_top (slot 16) isolates cleanly from oak_log_top (8) and birch_log_side (15)
            ByteBuffer beforeBirch = createProceduralAtlas();
            try {
                Files.copy(Path.of("assets/materials/fixtures/oak_log_top.png"), tempDir.resolve("birch_log_top.png"));
                MaterialAtlasLoader.LoadReport rBirch = MaterialAtlasLoader.applyOverrides(buf, GRID, tempDir);
                assert rBirch.loadedSlots().equals(List.of(16)) : "Expected only slot 16 override loaded, got " + rBirch.loadedSlots();
                assert !slotBytesEqual(beforeBirch, buf, 16) : "Slot 16 must reflect birch_log_top.png override";
                assert slotBytesEqual(beforeBirch, buf, 8) : "Oak log top (slot 8) must remain untouched";
                assert slotBytesEqual(beforeBirch, buf, 15) : "Birch log side (slot 15) must remain untouched";
            } finally {
                MemoryUtil.memFree(beforeBirch);
            }
        } finally {
            MemoryUtil.memFree(buf);
            cleanup(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void testUvConventionUnchanged() {
        System.out.print("[Phase 2 Mat] TextureAtlas UV convention matches GreedySliceMesher... ");
        for (int slot : MaterialAtlasLoader.DEFAULT_SLOT_FILES.keySet()) {
            float[] atlasUv = TextureAtlas.getTileUV(slot);
            float[] mesherUv = GreedySliceMesher.getTileBounds(slot);
            for (int i = 0; i < 4; i++) {
                assert Math.abs(atlasUv[i] - mesherUv[i]) < 1e-6f
                    : "UV mismatch at slot " + slot + " idx " + i;
            }
        }
        System.out.println("PASSED");
    }

    private static void testThreadLocalFlipStateRestored() throws IOException {
        System.out.print("[Phase 2 Mat] Thread-local STBImage flip state restored... ");
        ByteBuffer buf = createProceduralAtlas();
        Path tempDir = Files.createTempDirectory("mcj_phase2_flip_reset_");
        ByteBuffer encoded = null;
        ByteBuffer decoded = null;
        try {
            MaterialAtlasLoader.applyOverrides(buf, GRID, Path.of("assets/materials/fixtures"));

            // Create 2x2 PNG where top row (y=0) is GREEN, bottom row (y=1) is MAGENTA
            BufferedImage tiny = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
            tiny.setRGB(0, 0, 0xFF00FF00); tiny.setRGB(1, 0, 0xFF00FF00);
            tiny.setRGB(0, 1, 0xFFFF00FF); tiny.setRGB(1, 1, 0xFFFF00FF);
            Path tinyPath = tempDir.resolve("tiny.png");
            ImageIO.write(tiny, "PNG", tinyPath.toFile());
            byte[] bytes = Files.readAllBytes(tinyPath);

            encoded = MemoryUtil.memAlloc(bytes.length);
            encoded.put(bytes).flip();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                IntBuffer c = stack.mallocInt(1);
                decoded = STBImage.stbi_load_from_memory(encoded, w, h, c, 4);
                assert decoded != null;
                // With flip=false (default restored), byte 0..2 must be GREEN (y=0)
                assert (decoded.get(0) & 255) == 0 && (decoded.get(1) & 255) == 255 && (decoded.get(2) & 255) == 0
                    : "STBImage thread-local vertical flip remained enabled after applyOverrides";
            }
        } finally {
            if (decoded != null) STBImage.stbi_image_free(decoded);
            if (encoded != null) MemoryUtil.memFree(encoded);
            MemoryUtil.memFree(buf);
            cleanup(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void cleanup(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
