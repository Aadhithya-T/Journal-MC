package com.mcjournal;

import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;

import java.io.*;
import java.util.*;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Compact binary serializer for Chunk voxel data.
 * Version 1: Raw 128 KB block state arrays compressed with Deflate.
 * Version 2: Paletted chunk encoding (palette table + packed byte/short indices compressed with Deflate).
 */
public class ChunkSerializer {
    public static final byte FORMAT_VERSION_V1 = 1;
    public static final byte FORMAT_VERSION_V2 = 2;
    public static final byte FORMAT_VERSION_V3 = 3;
    public static final byte CURRENT_FORMAT_VERSION = FORMAT_VERSION_V3;

    public static byte[] serialize(Chunk chunk) throws IOException {
        return serialize(chunk, CURRENT_FORMAT_VERSION);
    }

    public static byte[] serialize(Chunk chunk, byte version) throws IOException {
        return serialize(chunk.createSnapshot(), version);
    }

    public static byte[] serialize(Chunk.VoxelSnapshot snapshot) throws IOException {
        return serialize(snapshot, CURRENT_FORMAT_VERSION);
    }

    public static byte[] serialize(Chunk.VoxelSnapshot snapshot, byte version) throws IOException {
        if (version == FORMAT_VERSION_V1) {
            return serializeV1(snapshot);
        } else if (version == FORMAT_VERSION_V2 || version == FORMAT_VERSION_V3) {
            return serializePaletted(snapshot, version);
        } else {
            throw new IllegalArgumentException("Unsupported chunk serialization version: " + version);
        }
    }

    private static byte[] serializeV1(Chunk.VoxelSnapshot snapshot) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        DataOutputStream dos = new DataOutputStream(baos);

        dos.writeByte(FORMAT_VERSION_V1);
        dos.writeInt(snapshot.cx());
        dos.writeInt(snapshot.cz());

        byte[] compressedData;
        ByteArrayOutputStream chunkBuffer = new ByteArrayOutputStream(4096);
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(chunkBuffer);
             DataOutputStream chunkDos = new DataOutputStream(deflater)) {
            short[] states = snapshot.ownedStateIds();
            for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                chunkDos.writeShort(states[i]);
            }
            chunkDos.flush();
            deflater.finish();
        }
        compressedData = chunkBuffer.toByteArray();

        dos.writeInt(compressedData.length);
        dos.write(compressedData);
        dos.flush();

        return baos.toByteArray();
    }

    private static final int FAST_LUT_SIZE = 4096;

    private static byte[] serializePaletted(Chunk.VoxelSnapshot snapshot, byte version) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        DataOutputStream dos = new DataOutputStream(baos);

        dos.writeByte(version);
        dos.writeInt(snapshot.cx());
        dos.writeInt(snapshot.cz());

        short[] globalStates = snapshot.ownedStateIds();

        // 1. Build local palette using a flat int[] lookup table for common state IDs (zero boxing)
        //    with a HashMap fallback for state IDs >= FAST_LUT_SIZE.
        int[] fastLut = new int[FAST_LUT_SIZE];
        Arrays.fill(fastLut, -1);
        Map<Integer, Integer> overflowMap = null;
        List<BlockState> palette = new ArrayList<>(32);
        int[] localIndices = new int[Chunk.TOTAL_VOXELS];

        for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
            int gId = globalStates[i] & 0xFFFF;
            int localIdx;
            if (gId < FAST_LUT_SIZE) {
                localIdx = fastLut[gId];
                if (localIdx < 0) {
                    localIdx = palette.size();
                    fastLut[gId] = localIdx;
                    palette.add(BlockStateRegistry.getStateById(gId));
                }
            } else {
                if (overflowMap == null) {
                    overflowMap = new HashMap<>();
                }
                Integer existing = overflowMap.get(gId);
                if (existing == null) {
                    localIdx = palette.size();
                    overflowMap.put(gId, localIdx);
                    palette.add(BlockStateRegistry.getStateById(gId));
                } else {
                    localIdx = existing;
                }
            }
            localIndices[i] = localIdx;
        }

        int paletteSize = palette.size();
        dos.writeShort(paletteSize);
        for (BlockState state : palette) {
            dos.writeUTF(state.getSerializedName());
        }

        // 2. Pack local palette indices into a single contiguous byte[] before Deflate
        //    (bit-for-bit identical payload format, eliminates 65,536 synchronized DataOutputStream calls).
        boolean useByteIndices = (paletteSize <= 256);
        byte[] rawPayload;
        if (useByteIndices) {
            rawPayload = new byte[1 + Chunk.TOTAL_VOXELS];
            rawPayload[0] = 1; // DataOutputStream.writeBoolean(true)
            for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                rawPayload[1 + i] = (byte) localIndices[i];
            }
        } else {
            rawPayload = new byte[1 + Chunk.TOTAL_VOXELS * 2];
            rawPayload[0] = 0; // DataOutputStream.writeBoolean(false)
            int pos = 1;
            for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                int idx = localIndices[i];
                rawPayload[pos++] = (byte) (idx >>> 8);
                rawPayload[pos++] = (byte) idx;
            }
        }

        ByteArrayOutputStream chunkBuffer = new ByteArrayOutputStream(4096);
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(chunkBuffer)) {
            deflater.write(rawPayload);
            deflater.finish();
        }
        byte[] compressedData = chunkBuffer.toByteArray();

        dos.writeInt(compressedData.length);
        dos.write(compressedData);
        dos.flush();

        return baos.toByteArray();
    }

    public static Chunk deserialize(byte[] data) throws IOException {
        if (data == null || data.length < 9) {
            throw new IOException("Corrupted chunk data: payload too short");
        }

        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data));
        byte version = dis.readByte();

        if (version == FORMAT_VERSION_V1) {
            return deserializeV1(dis);
        } else if (version == FORMAT_VERSION_V2 || version == FORMAT_VERSION_V3) {
            return deserializeV2(dis);
        } else {
            throw new IOException("Unsupported chunk format version: " + version);
        }
    }

    private static Chunk deserializeV1(DataInputStream dis) throws IOException {
        int cx = dis.readInt();
        int cz = dis.readInt();
        int compressedLen = dis.readInt();

        byte[] compressedData = new byte[compressedLen];
        dis.readFully(compressedData);

        short[] stateIds = new short[Chunk.TOTAL_VOXELS];
        try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(compressedData));
             DataInputStream chunkDis = new DataInputStream(inflater)) {
            for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                stateIds[i] = chunkDis.readShort();
            }
        }

        return new Chunk(cx, cz, stateIds);
    }

    private static Chunk deserializeV2(DataInputStream dis) throws IOException {
        int cx = dis.readInt();
        int cz = dis.readInt();

        int paletteSize = dis.readUnsignedShort();
        short[] localToGlobal = new short[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            String stateName = dis.readUTF();
            BlockState state = BlockStateRegistry.parse(stateName);
            localToGlobal[i] = (short) state.getStateId();
        }

        int compressedLen = dis.readInt();
        byte[] compressedData = new byte[compressedLen];
        dis.readFully(compressedData);

        short[] stateIds = new short[Chunk.TOTAL_VOXELS];
        try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(compressedData));
             DataInputStream chunkDis = new DataInputStream(inflater)) {
            boolean useByteIndices = chunkDis.readBoolean();
            if (useByteIndices) {
                for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                    int localIdx = chunkDis.readUnsignedByte();
                    stateIds[i] = localToGlobal[localIdx];
                }
            } else {
                for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                    int localIdx = chunkDis.readUnsignedShort();
                    stateIds[i] = localToGlobal[localIdx];
                }
            }
        }

        return new Chunk(cx, cz, stateIds);
    }
}
