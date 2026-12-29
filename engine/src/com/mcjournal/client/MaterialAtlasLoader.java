package com.mcjournal.client;

import com.mcjournal.block.BlockTextureSlots;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Optional albedo-only PNG override loader for {@link TextureAtlas}, backed by
 * LWJGL's already-bundled {@link STBImage}.
 *
 * <p>Preserves {@link ProceduralTextureGenerator} as the default fallback for any
 * missing or invalid slot file, and matches the exact atlas grid, UV convention,
 * and bottom-left OpenGL row layout used by {@link TextureAtlas}.</p>
 *
 * <p>Only the albedo channel is loaded at runtime; normal, roughness, metallic,
 * and emission maps are intentionally out of scope for the current shader.</p>
 */
public final class MaterialAtlasLoader {
    public static final int TILE_SIZE = ProceduralTextureGenerator.TILE_SIZE; // 64x64
    public static final int REQUIRED_CHANNELS = 4; // Strict RGBA
    public static final long MAX_OVERRIDE_FILE_BYTES = 1024L * 1024L; // 1 MiB safety cap per 64x64 tile
    public static final String OVERRIDE_DIR_PROPERTY = "mcjournal.materialOverrides";

    /**
     * Authoritative slot-to-filename mapping for all active atlas tiles.
     * Delegates directly to {@link BlockTextureSlots#SLOT_FILENAMES} so face
     * resolution, procedural generation, and PNG overrides share one source of truth.
     */
    public static final Map<Integer, String> DEFAULT_SLOT_FILES = BlockTextureSlots.SLOT_FILENAMES;

    private MaterialAtlasLoader() {}

    /**
     * Immutable summary of an override load pass.
     */
    public record LoadReport(
        Path overrideDir,
        List<Integer> loadedSlots,
        List<Integer> fallbackSlots,
        Map<Integer, String> rejectedSlots
    ) {
        public LoadReport {
            loadedSlots = List.copyOf(loadedSlots);
            fallbackSlots = List.copyOf(fallbackSlots);
            rejectedSlots = Collections.unmodifiableMap(new LinkedHashMap<>(rejectedSlots));
        }

        public boolean hasRejections() {
            return !rejectedSlots.isEmpty();
        }

        public String summary() {
            return "dir=" + overrideDir
                + " loaded=" + loadedSlots.size()
                + " fallback=" + fallbackSlots.size()
                + " rejected=" + rejectedSlots.size();
        }
    }

    /**
     * Applies optional PNG albedo overrides from {@code overrideDir} onto an already-populated
     * procedural {@code atlasBuffer} (size {@code atlasGrid * TILE_SIZE}^2 × 4 RGBA bytes).
     */
    public static LoadReport applyOverrides(ByteBuffer atlasBuffer, int atlasGrid, Path overrideDir) {
        return applyOverrides(atlasBuffer, atlasGrid, overrideDir, DEFAULT_SLOT_FILES);
    }

    /**
     * Applies optional PNG albedo overrides using an explicit slot-to-filename map.
     * Missing or invalid files leave the existing procedural pixels in {@code atlasBuffer} intact.
     */
    public static LoadReport applyOverrides(
        ByteBuffer atlasBuffer,
        int atlasGrid,
        Path overrideDir,
        Map<Integer, String> slotFiles
    ) {
        Objects.requireNonNull(atlasBuffer, "atlasBuffer must not be null");
        if (atlasGrid <= 0) {
            throw new IllegalArgumentException("atlasGrid must be > 0, got: " + atlasGrid);
        }
        int atlasSize = atlasGrid * TILE_SIZE;
        int expectedBytes = atlasSize * atlasSize * REQUIRED_CHANNELS;
        if (atlasBuffer.capacity() < expectedBytes) {
            throw new IllegalArgumentException(
                "atlasBuffer capacity too small: " + atlasBuffer.capacity() + " < " + expectedBytes
            );
        }

        List<Integer> loaded = new ArrayList<>();
        List<Integer> fallback = new ArrayList<>();
        Map<Integer, String> rejected = new LinkedHashMap<>();

        if (overrideDir == null || slotFiles == null || slotFiles.isEmpty()) {
            return new LoadReport(overrideDir, loaded, fallback, rejected);
        }
        if (!Files.isDirectory(overrideDir)) {
            fallback.addAll(slotFiles.keySet());
            return new LoadReport(overrideDir, loaded, fallback, rejected);
        }

        int totalSlots = atlasGrid * atlasGrid;
        for (Map.Entry<Integer, String> entry : slotFiles.entrySet()) {
            int slot = entry.getKey();
            String fileName = entry.getValue();

            if (slot < 0 || slot >= totalSlots) {
                rejected.put(slot, "Slot index out of range [0.." + (totalSlots - 1) + "]");
                continue;
            }
            if (fileName == null || fileName.isBlank()) {
                rejected.put(slot, "Blank filename");
                continue;
            }
            if (fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
                rejected.put(slot, "Path escapes override directory: " + fileName);
                continue;
            }
            if (!fileName.toLowerCase(Locale.ROOT).endsWith(".png")) {
                rejected.put(slot, "Unsupported extension (expected .png): " + fileName);
                continue;
            }

            Path filePath = overrideDir.resolve(fileName).normalize();
            if (!filePath.startsWith(overrideDir.toAbsolutePath().normalize())
                && !filePath.startsWith(overrideDir.normalize())) {
                rejected.put(slot, "Path escapes override directory: " + fileName);
                continue;
            }
            if (!Files.exists(filePath)) {
                fallback.add(slot);
                continue;
            }
            if (!Files.isRegularFile(filePath)) {
                rejected.put(slot, "Not a regular file: " + fileName);
                continue;
            }

            String error = loadAndBlitTile(atlasBuffer, atlasGrid, atlasSize, slot, filePath);
            if (error == null) {
                loaded.add(slot);
            } else {
                rejected.put(slot, error);
                System.err.println("[MaterialAtlasLoader] Rejected slot " + slot + " (" + fileName + "): " + error + " — falling back to procedural tile.");
            }
        }

        return new LoadReport(overrideDir, loaded, fallback, rejected);
    }

    /**
     * Loads a single 64×64 RGBA PNG from disk into memory, validates dimensions and
     * channel count strictly, flips vertically on the calling thread to match
     * OpenGL bottom-left atlas layout, and blits into {@code atlasBuffer}.
     *
     * @return {@code null} on success, or a human-readable rejection reason on failure.
     */
    private static String loadAndBlitTile(ByteBuffer atlasBuffer, int atlasGrid, int atlasSize, int slot, Path filePath) {
        try {
            long size = Files.size(filePath);
            if (size > MAX_OVERRIDE_FILE_BYTES) {
                return "File exceeds maximum allowed size (" + size + " > " + MAX_OVERRIDE_FILE_BYTES + " bytes)";
            }
        } catch (IOException e) {
            return "Failed to inspect file size: " + e.getMessage();
        }
        byte[] rawBytes;
        try {
            rawBytes = Files.readAllBytes(filePath);
        } catch (IOException e) {
            return "Failed to read file: " + e.getMessage();
        }
        if (rawBytes.length == 0) {
            return "Empty file";
        }

        ByteBuffer encoded = null;
        ByteBuffer decoded = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            encoded = MemoryUtil.memAlloc(rawBytes.length);
            encoded.put(rawBytes).flip();

            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer channelsInFile = stack.mallocInt(1);

            // Validate header metadata first before full decode when possible
            STBImage.stbi_set_flip_vertically_on_load_thread(1);
            try {
                if (!STBImage.stbi_info_from_memory(encoded, w, h, channelsInFile)) {
                    String reason = STBImage.stbi_failure_reason();
                    return "Invalid or unsupported image data" + (reason != null ? ": " + reason : "");
                }

                int width = w.get(0);
                int height = h.get(0);
                int channels = channelsInFile.get(0);

                if (width != TILE_SIZE || height != TILE_SIZE) {
                    return "Invalid dimensions " + width + "x" + height + " (expected " + TILE_SIZE + "x" + TILE_SIZE + ")";
                }
                if (channels != REQUIRED_CHANNELS) {
                    return "Invalid channel count " + channels + " (expected " + REQUIRED_CHANNELS + " RGBA)";
                }

                encoded.rewind();
                decoded = STBImage.stbi_load_from_memory(encoded, w, h, channelsInFile, REQUIRED_CHANNELS);
                if (decoded == null) {
                    String reason = STBImage.stbi_failure_reason();
                    return "Failed to decode PNG" + (reason != null ? ": " + reason : "");
                }
            } finally {
                STBImage.stbi_set_flip_vertically_on_load_thread(0);
            }

            blitTile(atlasBuffer, atlasGrid, atlasSize, slot, decoded);
            return null;
        } finally {
            if (decoded != null) {
                STBImage.stbi_image_free(decoded);
            }
            if (encoded != null) {
                MemoryUtil.memFree(encoded);
            }
        }
    }

    private static void blitTile(ByteBuffer atlasBuffer, int atlasGrid, int atlasSize, int slot, ByteBuffer tileRgba) {
        int col = slot % atlasGrid;
        int row = slot / atlasGrid;

        int slotX = col * TILE_SIZE;
        int slotY = ((atlasGrid - 1) - row) * TILE_SIZE;

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int srcIdx = (y * TILE_SIZE + x) * REQUIRED_CHANNELS;
                int dstIdx = ((slotY + y) * atlasSize + (slotX + x)) * REQUIRED_CHANNELS;

                atlasBuffer.put(dstIdx, tileRgba.get(srcIdx));
                atlasBuffer.put(dstIdx + 1, tileRgba.get(srcIdx + 1));
                atlasBuffer.put(dstIdx + 2, tileRgba.get(srcIdx + 2));
                atlasBuffer.put(dstIdx + 3, tileRgba.get(srcIdx + 3));
            }
        }
    }
}
