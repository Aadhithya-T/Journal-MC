package com.mcjournal.client;

import com.mcjournal.block.BlockTextureSlots;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.file.Path;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL30.*;

public class TextureAtlas {
    public static final int ATLAS_GRID = BlockTextureSlots.ATLAS_GRID; // 8x8 tiles = 64 slots
    public static final int ATLAS_SIZE = ATLAS_GRID * ProceduralTextureGenerator.TILE_SIZE; // 512x512 atlas
    public static final float TILE_UV_SIZE = 1.0f / ATLAS_GRID; // 0.125 UV per block

    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;

    private int textureId;
    private MaterialAtlasLoader.LoadReport lastLoadReport;

    public void init() {
        String configured = System.getProperty(MaterialAtlasLoader.OVERRIDE_DIR_PROPERTY);
        Path overrideDir = (configured != null && !configured.isBlank()) ? Path.of(configured.trim()) : null;
        init(overrideDir);
    }

    public MaterialAtlasLoader.LoadReport init(Path overrideDir) {
        ByteBuffer atlasBuffer = MemoryUtil.memAlloc(ATLAS_SIZE * ATLAS_SIZE * 4);
        MaterialAtlasLoader.LoadReport report = null;

        try {
            // Generate procedural pixel-art atlas in memory (default fallback for all slots)
            ProceduralTextureGenerator.generateAtlas(atlasBuffer, ATLAS_GRID);

            // Optionally apply validated 64x64 RGBA PNG albedo overrides when configured
            if (overrideDir != null) {
                report = MaterialAtlasLoader.applyOverrides(atlasBuffer, ATLAS_GRID, overrideDir);
                System.out.println("[TextureAtlas] Material overrides applied (" + report.summary() + ")");
            }

            if (textureId != 0) {
                glDeleteTextures(textureId);
                textureId = 0;
            }
            textureId = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, textureId);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

            // Enable 8x/16x Anisotropic Filtering if supported
            try {
                glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, 8.0f);
            } catch (Exception ignored) {}

            // Upload as sRGB texture: GPU automatically converts to Linear RGB during texture sampling
            glTexImage2D(GL_TEXTURE_2D, 0, GL_SRGB8_ALPHA8, ATLAS_SIZE, ATLAS_SIZE, 0, GL_RGBA, GL_UNSIGNED_BYTE, atlasBuffer);
            glGenerateMipmap(GL_TEXTURE_2D);

            glBindTexture(GL_TEXTURE_2D, 0);
        } finally {
            MemoryUtil.memFree(atlasBuffer);
        }

        this.lastLoadReport = report;
        System.out.println("[TextureAtlas] Procedural 64x Pixel-Art Atlas Generated & Uploaded (Texture ID: " + textureId + ")");
        return report;
    }

    public MaterialAtlasLoader.LoadReport getLastLoadReport() {
        return lastLoadReport;
    }

    public void bind(int textureUnit) {
        glActiveTexture(GL_TEXTURE0 + textureUnit);
        glBindTexture(GL_TEXTURE_2D, textureId);
    }

    public void unbind() {
        glBindTexture(GL_TEXTURE_2D, 0);
    }

    public void cleanup() {
        if (textureId != 0) {
            glDeleteTextures(textureId);
            textureId = 0;
        }
    }

    public static float[] getTileUV(int slotIndex) {
        int col = slotIndex % ATLAS_GRID;
        int row = slotIndex / ATLAS_GRID;
        float eps = 0.5f / (float) ATLAS_SIZE;

        float uMin = (float) col / (float) ATLAS_GRID + eps;
        float uMax = (float) (col + 1) / (float) ATLAS_GRID - eps;
        float vMin = 1.0f - (float) (row + 1) / (float) ATLAS_GRID + eps;
        float vMax = 1.0f - (float) row / (float) ATLAS_GRID - eps;

        return new float[]{uMin, uMax, vMin, vMax};
    }

    public int getTextureId() {
        return textureId;
    }
}
