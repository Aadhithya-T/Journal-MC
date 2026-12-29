package com.mcjournal.client;

import com.mcjournal.world.biome.BiomeSampler;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Camera-centered 2D texture array storing smoothly blended world-space biome tints (M7).
 *
 * Uses zero vertex-layout changes and zero per-chunk mesh attributes:
 * - Size: 64x64x3 GL_RGBA8 (48 KB total VRAM)
 * - Texel size: 8 blocks (covers 512x512 blocks around the camera, > RD=12 diameter)
 * - Layer 0: grassTint RGB   (encoded as tint - 0.5 in [0..1])
 * - Layer 1: foliageTint RGB (encoded as tint - 0.5 in [0..1])
 * - Layer 2: waterTint RGB   (encoded as tint - 0.5 in [0..1])
 *
 * Re-samples only when the camera crosses a 16-block cell boundary, sliding unchanged
 * texels and computing only the newly exposed strip (~64 samples amortized).
 */
public class BiomeTintMap {
    public static final int MAP_SIZE = 64;
    public static final int BLOCKS_PER_TEXEL = 8;
    public static final int WORLD_SPAN = MAP_SIZE * BLOCKS_PER_TEXEL; // 512 blocks
    public static final int LAYERS = 3;
    private static final int LAYER_BYTES = MAP_SIZE * MAP_SIZE * 4;
    private static final int TOTAL_BYTES = LAYER_BYTES * LAYERS;
    private static final int RECENTER_STEP_TEXELS = 2; // 16 blocks

    private int textureId = 0;
    private ByteBuffer cpuBuffer;
    private byte[] scratchCopy;
    private final BiomeVisualPalette.BlendedTints tmpTints = new BiomeVisualPalette.BlendedTints();

    private int originCellX = Integer.MIN_VALUE;
    private int originCellZ = Integer.MIN_VALUE;
    private BiomeSampler lastSampler = null;
    private long lastUpdateNanos = 0L;
    private int lastSampledTexels = 0;

    public void init() {
        if (cpuBuffer == null) {
            cpuBuffer = MemoryUtil.memAlloc(TOTAL_BYTES);
            scratchCopy = new byte[TOTAL_BYTES];
            fillNeutral();
        }
        if (textureId == 0) {
            textureId = glGenTextures();
            glBindTexture(GL_TEXTURE_2D_ARRAY, textureId);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            cpuBuffer.position(0).limit(TOTAL_BYTES);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, MAP_SIZE, MAP_SIZE, LAYERS, 0, GL_RGBA, GL_UNSIGNED_BYTE, cpuBuffer);
            glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
        }
    }

    /**
     * Ensures the biome tint map covers the 512x512 block region centered near (camX, camZ).
     * Performs zero sampling when the camera remains within the current 16-block cell.
     */
    public void update(BiomeSampler sampler, float camX, float camZ) {
        if (textureId == 0 || cpuBuffer == null) return;
        if (sampler == null) {
            if (lastSampler != null) {
                fillNeutral();
                uploadAll();
                lastSampler = null;
                originCellX = Integer.MIN_VALUE;
                originCellZ = Integer.MIN_VALUE;
            }
            return;
        }

        int targetOriginX = Math.floorDiv((int) Math.floor(camX) - WORLD_SPAN / 2, BLOCKS_PER_TEXEL * RECENTER_STEP_TEXELS) * RECENTER_STEP_TEXELS;
        int targetOriginZ = Math.floorDiv((int) Math.floor(camZ) - WORLD_SPAN / 2, BLOCKS_PER_TEXEL * RECENTER_STEP_TEXELS) * RECENTER_STEP_TEXELS;

        if (sampler == lastSampler && targetOriginX == originCellX && targetOriginZ == originCellZ) {
            lastSampledTexels = 0;
            lastUpdateNanos = 0L;
            return;
        }

        long t0 = System.nanoTime();
        boolean fullRebuild = (sampler != lastSampler)
                || originCellX == Integer.MIN_VALUE
                || Math.abs(targetOriginX - originCellX) >= MAP_SIZE
                || Math.abs(targetOriginZ - originCellZ) >= MAP_SIZE;

        int sampled = 0;
        if (fullRebuild) {
            for (int tz = 0; tz < MAP_SIZE; tz++) {
                int wz = (targetOriginZ + tz) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                for (int tx = 0; tx < MAP_SIZE; tx++) {
                    int wx = (targetOriginX + tx) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                    sampleInto(sampler, wx, wz, tx, tz);
                    sampled++;
                }
            }
        } else {
            int shiftX = targetOriginX - originCellX;
            int shiftZ = targetOriginZ - originCellZ;
            cpuBuffer.position(0).limit(TOTAL_BYTES);
            cpuBuffer.get(scratchCopy, 0, TOTAL_BYTES);
            cpuBuffer.clear();

            for (int tz = 0; tz < MAP_SIZE; tz++) {
                int srcZ = tz + shiftZ;
                boolean zValid = (srcZ >= 0 && srcZ < MAP_SIZE);
                int wz = (targetOriginZ + tz) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                for (int tx = 0; tx < MAP_SIZE; tx++) {
                    int srcX = tx + shiftX;
                    if (zValid && srcX >= 0 && srcX < MAP_SIZE) {
                        int dstOff = (tz * MAP_SIZE + tx) * 4;
                        int srcOff = (srcZ * MAP_SIZE + srcX) * 4;
                        for (int layer = 0; layer < LAYERS; layer++) {
                            int lBase = layer * LAYER_BYTES;
                            cpuBuffer.put(lBase + dstOff, scratchCopy[lBase + srcOff]);
                            cpuBuffer.put(lBase + dstOff + 1, scratchCopy[lBase + srcOff + 1]);
                            cpuBuffer.put(lBase + dstOff + 2, scratchCopy[lBase + srcOff + 2]);
                            cpuBuffer.put(lBase + dstOff + 3, (byte) 255);
                        }
                    } else {
                        int wx = (targetOriginX + tx) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                        sampleInto(sampler, wx, wz, tx, tz);
                        sampled++;
                    }
                }
            }
        }

        originCellX = targetOriginX;
        originCellZ = targetOriginZ;
        lastSampler = sampler;
        lastSampledTexels = sampled;
        uploadAll();
        lastUpdateNanos = System.nanoTime() - t0;
    }

    /**
     * V6-aware update entry point. On V6 generators, samples tints from authoritative
     * {@link BiomeVisualPalette#sampleBlended(com.mcjournal.TerrainGenerator, int, int, BiomeVisualPalette.BlendedTints)}.
     * On V1–V5 generators, preserves the exact legacy {@link #update(BiomeSampler, float, float)} path.
     */
    public void update(com.mcjournal.TerrainGenerator generator, float camX, float camZ) {
        if (generator == null) {
            update((BiomeSampler) null, camX, camZ);
            return;
        }
        if (!generator.isGeographyV6()) {
            update(generator.getBiomeSampler(), camX, camZ);
            return;
        }
        if (textureId == 0 || cpuBuffer == null) return;
        BiomeSampler sampler = generator.getBiomeSampler();
        int targetOriginX = Math.floorDiv((int) Math.floor(camX) - WORLD_SPAN / 2, BLOCKS_PER_TEXEL * RECENTER_STEP_TEXELS) * RECENTER_STEP_TEXELS;
        int targetOriginZ = Math.floorDiv((int) Math.floor(camZ) - WORLD_SPAN / 2, BLOCKS_PER_TEXEL * RECENTER_STEP_TEXELS) * RECENTER_STEP_TEXELS;
        if (sampler == lastSampler && targetOriginX == originCellX && targetOriginZ == originCellZ) {
            lastSampledTexels = 0;
            lastUpdateNanos = 0L;
            return;
        }
        long t0 = System.nanoTime();
        boolean fullRebuild = (sampler != lastSampler)
                || originCellX == Integer.MIN_VALUE
                || Math.abs(targetOriginX - originCellX) >= MAP_SIZE
                || Math.abs(targetOriginZ - originCellZ) >= MAP_SIZE;
        int sampled = 0;
        if (fullRebuild) {
            for (int tz = 0; tz < MAP_SIZE; tz++) {
                int wz = (targetOriginZ + tz) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                for (int tx = 0; tx < MAP_SIZE; tx++) {
                    int wx = (targetOriginX + tx) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                    BiomeVisualPalette.sampleBlended(generator, wx, wz, tmpTints);
                    writeTexel(tx, tz);
                    sampled++;
                }
            }
        } else {
            int shiftX = targetOriginX - originCellX;
            int shiftZ = targetOriginZ - originCellZ;
            cpuBuffer.position(0).limit(TOTAL_BYTES);
            cpuBuffer.get(scratchCopy, 0, TOTAL_BYTES);
            cpuBuffer.clear();
            for (int tz = 0; tz < MAP_SIZE; tz++) {
                int srcZ = tz + shiftZ;
                boolean zValid = (srcZ >= 0 && srcZ < MAP_SIZE);
                int wz = (targetOriginZ + tz) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                for (int tx = 0; tx < MAP_SIZE; tx++) {
                    int srcX = tx + shiftX;
                    if (zValid && srcX >= 0 && srcX < MAP_SIZE) {
                        int dstOff = (tz * MAP_SIZE + tx) * 4;
                        int srcOff = (srcZ * MAP_SIZE + srcX) * 4;
                        for (int layer = 0; layer < LAYERS; layer++) {
                            int lBase = layer * LAYER_BYTES;
                            cpuBuffer.put(lBase + dstOff, scratchCopy[lBase + srcOff]);
                            cpuBuffer.put(lBase + dstOff + 1, scratchCopy[lBase + srcOff + 1]);
                            cpuBuffer.put(lBase + dstOff + 2, scratchCopy[lBase + srcOff + 2]);
                            cpuBuffer.put(lBase + dstOff + 3, (byte) 255);
                        }
                    } else {
                        int wx = (targetOriginX + tx) * BLOCKS_PER_TEXEL + BLOCKS_PER_TEXEL / 2;
                        BiomeVisualPalette.sampleBlended(generator, wx, wz, tmpTints);
                        writeTexel(tx, tz);
                        sampled++;
                    }
                }
            }
        }
        originCellX = targetOriginX;
        originCellZ = targetOriginZ;
        lastSampler = sampler;
        lastSampledTexels = sampled;
        uploadAll();
        lastUpdateNanos = System.nanoTime() - t0;
    }

    private void sampleInto(BiomeSampler sampler, int wx, int wz, int tx, int tz) {
        BiomeVisualPalette.sampleBlended(sampler, wx, wz, tmpTints);
        writeTexel(tx, tz);
    }

    private void writeTexel(int tx, int tz) {
        int off = (tz * MAP_SIZE + tx) * 4;

        // Layer 0: Grass tint
        cpuBuffer.put(off, BiomeVisualPalette.encodeTintByte(tmpTints.grassR));
        cpuBuffer.put(off + 1, BiomeVisualPalette.encodeTintByte(tmpTints.grassG));
        cpuBuffer.put(off + 2, BiomeVisualPalette.encodeTintByte(tmpTints.grassB));
        cpuBuffer.put(off + 3, (byte) 255);

        // Layer 1: Foliage tint
        int l1 = LAYER_BYTES + off;
        cpuBuffer.put(l1, BiomeVisualPalette.encodeTintByte(tmpTints.foliageR));
        cpuBuffer.put(l1 + 1, BiomeVisualPalette.encodeTintByte(tmpTints.foliageG));
        cpuBuffer.put(l1 + 2, BiomeVisualPalette.encodeTintByte(tmpTints.foliageB));
        cpuBuffer.put(l1 + 3, (byte) 255);

        // Layer 2: Water tint
        int l2 = LAYER_BYTES * 2 + off;
        cpuBuffer.put(l2, BiomeVisualPalette.encodeTintByte(tmpTints.waterR));
        cpuBuffer.put(l2 + 1, BiomeVisualPalette.encodeTintByte(tmpTints.waterG));
        cpuBuffer.put(l2 + 2, BiomeVisualPalette.encodeTintByte(tmpTints.waterB));
        cpuBuffer.put(l2 + 3, (byte) 255);
    }

    private void fillNeutral() {
        byte mid = BiomeVisualPalette.encodeTintByte(1.0f);
        for (int i = 0; i < TOTAL_BYTES; i += 4) {
            cpuBuffer.put(i, mid);
            cpuBuffer.put(i + 1, mid);
            cpuBuffer.put(i + 2, mid);
            cpuBuffer.put(i + 3, (byte) 255);
        }
    }

    private void uploadAll() {
        glBindTexture(GL_TEXTURE_2D_ARRAY, textureId);
        cpuBuffer.position(0).limit(TOTAL_BYTES);
        glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, 0, MAP_SIZE, MAP_SIZE, LAYERS, GL_RGBA, GL_UNSIGNED_BYTE, cpuBuffer);
        glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
    }

    public void bind(int textureUnit) {
        if (textureId == 0) return;
        glActiveTexture(GL_TEXTURE0 + textureUnit);
        glBindTexture(GL_TEXTURE_2D_ARRAY, textureId);
    }

    public void unbind(int textureUnit) {
        glActiveTexture(GL_TEXTURE0 + textureUnit);
        glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
    }

    public float getWorldOriginX() {
        return (originCellX == Integer.MIN_VALUE) ? 0.0f : (float) (originCellX * BLOCKS_PER_TEXEL);
    }

    public float getWorldOriginZ() {
        return (originCellZ == Integer.MIN_VALUE) ? 0.0f : (float) (originCellZ * BLOCKS_PER_TEXEL);
    }

    public float getInvWorldSpan() {
        return 1.0f / (float) WORLD_SPAN;
    }

    public long getLastUpdateNanos() {
        return lastUpdateNanos;
    }

    public int getLastSampledTexels() {
        return lastSampledTexels;
    }

    public static int getVramBytes() {
        return TOTAL_BYTES;
    }

    public void cleanup() {
        if (textureId != 0) {
            glDeleteTextures(textureId);
            textureId = 0;
        }
        if (cpuBuffer != null) {
            MemoryUtil.memFree(cpuBuffer);
            cpuBuffer = null;
        }
        scratchCopy = null;
        lastSampler = null;
        originCellX = Integer.MIN_VALUE;
        originCellZ = Integer.MIN_VALUE;
    }
}
