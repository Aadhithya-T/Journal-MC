package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkGenerator;
import com.mcjournal.ChunkPos;
import com.mcjournal.ChunkSerializer;
import com.mcjournal.block.BlockProperties;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;
import com.mcjournal.block.property.Axis;
import com.mcjournal.world.WorldBounds;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;

public class ChunkSerializerRoundTripTest {
    public static void main(String[] args) {
        System.out.println("=== Running ChunkSerializer Round-Trip Tests ===");

        testEmptyChunk();
        testComplexBlockStates();
        testBoundaryPositions();
        testCorruptedDataHandling();
        testVersion1BackwardCompatibility();
        testV3SerializerByteForByteParity();

        System.out.println("\n🎉 ALL CHUNK SERIALIZER TESTS PASSED!");
    }

    private static void testEmptyChunk() {
        System.out.print("Testing empty/air chunk round-trip...");
        try {
            Chunk emptyChunk = new Chunk(10, -20);
            byte[] bytes = ChunkSerializer.serialize(emptyChunk);
            assert bytes != null && bytes.length > 0 : "Empty chunk serialization should produce bytes";

            Chunk deserialized = ChunkSerializer.deserialize(bytes);
            assert deserialized.getCx() == 10 && deserialized.getCz() == -20 : "Chunk coordinates mismatch";

            for (int y = 0; y < Chunk.HEIGHT; y += 32) {
                for (int z = 0; z < Chunk.SIZE; z += 4) {
                    for (int x = 0; x < Chunk.SIZE; x += 4) {
                        assert deserialized.getBlockState(x, y, z).isAir() : "Expected AIR at (" + x + "," + y + "," + z + ")";
                    }
                }
            }
            System.out.println(" PASSED (" + bytes.length + " bytes)");
        } catch (IOException e) {
            throw new RuntimeException("Empty chunk test failed", e);
        }
    }

    private static void testComplexBlockStates() {
        System.out.print("Testing chunk with parameterized BlockStates...");
        try {
            Chunk chunk = new Chunk(-3, 7);

            BlockState logX = Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X);
            BlockState logZ = Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z);
            BlockState water3 = Blocks.WATER.getDefaultState().with(BlockProperties.LEVEL, 3);
            BlockState snowyGrass = Blocks.GRASS.getDefaultState().with(BlockProperties.SNOWY, true);
            BlockState birchLog = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z);
            BlockState poppy = Blocks.POPPY.getDefaultState();

            chunk.setBlockState(0, 0, 0, Blocks.BEDROCK.getDefaultState());
            chunk.setBlockState(5, 64, 5, logX);
            chunk.setBlockState(6, 64, 5, logZ);
            chunk.setBlockState(7, 60, 7, water3);
            chunk.setBlockState(8, 70, 8, snowyGrass);
            chunk.setBlockState(2, 30, 2, birchLog);
            chunk.setBlockState(14, 10, 14, poppy);

            byte[] serialized = ChunkSerializer.serialize(chunk);
            Chunk deserialized = ChunkSerializer.deserialize(serialized);

            assert deserialized.getCx() == -3 && deserialized.getCz() == 7 : "Coordinates mismatch";
            assert deserialized.getBlockState(0, 0, 0).is(Blocks.BEDROCK) : "Expected Bedrock at (0,0,0)";
            assert deserialized.getBlockState(5, 64, 5).equals(logX) : "Expected oak_log[axis=x] at (5,64,5)";
            assert deserialized.getBlockState(5, 64, 5).get(BlockProperties.AXIS) == Axis.X : "Axis property not preserved";
            assert deserialized.getBlockState(6, 64, 5).get(BlockProperties.AXIS) == Axis.Z : "Axis property not preserved";
            assert deserialized.getBlockState(7, 60, 7).equals(water3) : "Expected water[level=3]";
            assert deserialized.getBlockState(7, 60, 7).get(BlockProperties.LEVEL) == 3 : "Water level property not preserved";
            assert deserialized.getBlockState(8, 70, 8).equals(snowyGrass) : "Expected grass[snowy=true]";
            assert deserialized.getBlockState(8, 70, 8).get(BlockProperties.SNOWY) : "Snowy property not preserved";
            assert deserialized.getBlockState(2, 30, 2).is(Blocks.BIRCH_LOG) : "Expected birch log";
            assert deserialized.getBlockState(14, 10, 14).is(Blocks.POPPY) : "Expected poppy";

            System.out.println(" PASSED (Serialized size: " + serialized.length + " bytes)");
        } catch (IOException e) {
            throw new RuntimeException("Complex states test failed", e);
        }
    }

    private static void testBoundaryPositions() {
        System.out.print("Testing chunk boundary positions (corners & height limits)...");
        try {
            Chunk chunk = new Chunk(0, 0);
            chunk.setBlockState(0, 0, 0, Blocks.BEDROCK.getDefaultState());
            chunk.setBlockState(15, 0, 0, Blocks.STONE.getDefaultState());
            chunk.setBlockState(0, 0, 15, Blocks.DIRT.getDefaultState());
            chunk.setBlockState(15, 0, 15, Blocks.SAND.getDefaultState());

            chunk.setBlockState(0, 255, 0, Blocks.OAK_LEAVES.getDefaultState());
            chunk.setBlockState(15, 255, 0, Blocks.COBBLESTONE.getDefaultState());
            chunk.setBlockState(0, 255, 15, Blocks.BIRCH_LEAVES.getDefaultState());
            chunk.setBlockState(15, 255, 15, Blocks.ANDESITE.getDefaultState());

            byte[] serialized = ChunkSerializer.serialize(chunk);
            Chunk deserialized = ChunkSerializer.deserialize(serialized);

            assert deserialized.getBlockState(0, 0, 0).is(Blocks.BEDROCK);
            assert deserialized.getBlockState(15, 0, 0).is(Blocks.STONE);
            assert deserialized.getBlockState(0, 0, 15).is(Blocks.DIRT);
            assert deserialized.getBlockState(15, 0, 15).is(Blocks.SAND);

            assert deserialized.getBlockState(0, 255, 0).is(Blocks.OAK_LEAVES);
            assert deserialized.getBlockState(15, 255, 0).is(Blocks.COBBLESTONE);
            assert deserialized.getBlockState(0, 255, 15).is(Blocks.BIRCH_LEAVES);
            assert deserialized.getBlockState(15, 255, 15).is(Blocks.ANDESITE);

            System.out.println(" PASSED");
        } catch (IOException e) {
            throw new RuntimeException("Boundary test failed", e);
        }
    }

    private static void testCorruptedDataHandling() {
        System.out.print("Testing corrupted data error handling...");
        try {
            ChunkSerializer.deserialize(null);
            assert false : "Expected IOException for null payload";
        } catch (IOException ignored) {}

        try {
            ChunkSerializer.deserialize(new byte[]{1, 2, 3});
            assert false : "Expected IOException for truncated payload";
        } catch (IOException ignored) {}

        try {
            // Invalid version byte (e.g. version 99)
            byte[] invalidVersion = new byte[20];
            invalidVersion[0] = 99;
            ChunkSerializer.deserialize(invalidVersion);
            assert false : "Expected IOException for invalid version";
        } catch (IOException ignored) {}

        System.out.println(" PASSED");
    }

    private static void testVersion1BackwardCompatibility() {
        System.out.print("Testing Version 1 format backward compatibility...");
        try {
            Chunk chunk = new Chunk(42, -99);
            chunk.setBlockState(3, 64, 3, Blocks.ANDESITE.getDefaultState());
            chunk.setBlockState(4, 64, 4, Blocks.WATER.getDefaultState());
            chunk.setBlockState(5, 64, 5, Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z));

            // Force serialize with Version 1
            byte[] v1Bytes = ChunkSerializer.serialize(chunk, ChunkSerializer.FORMAT_VERSION_V1);
            assert v1Bytes[0] == 1 : "Expected format version 1 in header";

            // Deserialize with standard deserialize method
            Chunk deserialized = ChunkSerializer.deserialize(v1Bytes);
            assert deserialized.getCx() == 42 && deserialized.getCz() == -99 : "Coordinates mismatch";
            assert deserialized.getBlockState(3, 64, 3).is(Blocks.ANDESITE) : "Expected ANDESITE";
            assert deserialized.getBlockState(4, 64, 4).is(Blocks.WATER) : "Expected WATER";
            assert deserialized.getBlockState(5, 64, 5).get(BlockProperties.AXIS) == Axis.Z : "Expected axis=Z";

            // Verify Version 2 and Version 3 (current) paletted serialization
            byte[] v2Bytes = ChunkSerializer.serialize(chunk, ChunkSerializer.FORMAT_VERSION_V2);
            assert v2Bytes[0] == 2 : "Expected format version 2 in header";
            Chunk v2Deserialized = ChunkSerializer.deserialize(v2Bytes);
            assert v2Deserialized.getBlockState(3, 64, 3).is(Blocks.ANDESITE);
            assert v2Deserialized.getBlockState(5, 64, 5).get(BlockProperties.AXIS) == Axis.Z;

            byte[] currentBytes = ChunkSerializer.serialize(chunk);
            assert currentBytes[0] == ChunkSerializer.CURRENT_FORMAT_VERSION : "Expected current format version in header";
            Chunk currentDeserialized = ChunkSerializer.deserialize(currentBytes);
            assert currentDeserialized.getBlockState(3, 64, 3).is(Blocks.ANDESITE);

            System.out.println(" PASSED (V1: " + v1Bytes.length + " bytes, V2/V3 Paletted: " + currentBytes.length + " bytes)");
        } catch (IOException e) {
            throw new RuntimeException("V1 backward compatibility test failed", e);
        }
    }

    /**
     * Permanent regression test asserting that ChunkSerializer V3 output is byte-for-byte identical
     * to an independent implementation of the pre-82006b7 V3 wire specification (HashMap palette
     * ordering + DataOutputStream index writes through DeflaterOutputStream).
     * Never uses ChunkSerializer.deserialize() as a circular oracle.
     */
    private static void testV3SerializerByteForByteParity() {
        System.out.print("Testing V3 serializer byte-for-byte parity vs independent reference...");
        try {
            // 1. Empty / all-air chunk
            Chunk emptyChunk = new Chunk(10, -20);
            int emptyLen = verifyV3Parity("empty(10,-20)", emptyChunk);

            // 2. Mixed parameterized BlockStates and boundary corners
            Chunk mixedChunk = new Chunk(-3, 7);
            mixedChunk.setBlockState(0, 0, 0, Blocks.BEDROCK.getDefaultState());
            mixedChunk.setBlockState(15, 0, 0, Blocks.STONE.getDefaultState());
            mixedChunk.setBlockState(0, 0, 15, Blocks.DIRT.getDefaultState());
            mixedChunk.setBlockState(15, 0, 15, Blocks.SAND.getDefaultState());
            mixedChunk.setBlockState(1, 10, 1, Blocks.GRAVEL.getDefaultState());
            mixedChunk.setBlockState(2, 10, 1, Blocks.ANDESITE.getDefaultState());
            mixedChunk.setBlockState(3, 10, 1, Blocks.DIORITE.getDefaultState());
            mixedChunk.setBlockState(4, 10, 1, Blocks.COBBLESTONE.getDefaultState());
            mixedChunk.setBlockState(5, 64, 5, Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X));
            mixedChunk.setBlockState(6, 64, 5, Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y));
            mixedChunk.setBlockState(7, 64, 5, Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z));
            mixedChunk.setBlockState(8, 64, 5, Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z));
            mixedChunk.setBlockState(9, 64, 5, Blocks.SPRUCE_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X));
            mixedChunk.setBlockState(10, 64, 5, Blocks.DARK_OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y));
            mixedChunk.setBlockState(7, 60, 7, Blocks.WATER.getDefaultState().with(BlockProperties.LEVEL, 0));
            mixedChunk.setBlockState(8, 60, 7, Blocks.WATER.getDefaultState().with(BlockProperties.LEVEL, 3));
            mixedChunk.setBlockState(9, 60, 7, Blocks.WATER.getDefaultState().with(BlockProperties.LEVEL, 7));
            mixedChunk.setBlockState(8, 70, 8, Blocks.GRASS.getDefaultState().with(BlockProperties.SNOWY, false));
            mixedChunk.setBlockState(9, 70, 8, Blocks.GRASS.getDefaultState().with(BlockProperties.SNOWY, true));
            mixedChunk.setBlockState(10, 70, 8, Blocks.TALL_GRASS.getDefaultState());
            mixedChunk.setBlockState(11, 70, 8, Blocks.POPPY.getDefaultState());
            mixedChunk.setBlockState(12, 70, 8, Blocks.DANDELION.getDefaultState());
            mixedChunk.setBlockState(0, 255, 0, Blocks.OAK_LEAVES.getDefaultState());
            mixedChunk.setBlockState(15, 255, 0, Blocks.BIRCH_LEAVES.getDefaultState());
            mixedChunk.setBlockState(0, 255, 15, Blocks.SPRUCE_LEAVES.getDefaultState());
            mixedChunk.setBlockState(15, 255, 15, Blocks.DARK_OAK_LEAVES.getDefaultState());
            int mixedLen = verifyV3Parity("mixed(-3,7)", mixedChunk);

            // 3. All registered BlockStates (exercises full palette order & serialized state names)
            Chunk allStatesChunk = new Chunk(12, -34);
            int totalStates = BlockStateRegistry.getTotalStates();
            for (int i = 0; i < totalStates && i < Chunk.TOTAL_VOXELS; i++) {
                allStatesChunk.setStateIdAtIndex(i, i);
            }
            for (int i = totalStates; i < Math.min(Chunk.TOTAL_VOXELS, totalStates * 8); i++) {
                allStatesChunk.setStateIdAtIndex(i, i % totalStates);
            }
            int allStatesLen = verifyV3Parity("allStates(12,-34,states=" + totalStates + ")", allStatesChunk);

            // 4. Deterministic benchmark terrain chunk (71, 71) with perfBaseline seed 20261223
            ChunkGenerator generator = new ChunkGenerator(20261223L, null, WorldBounds.DEFAULT);
            Chunk terrainChunk = generator.generateChunk(new ChunkPos(71, 71));
            int terrainLen = verifyV3Parity("terrain(71,71,seed=20261223)", terrainChunk);

            System.out.println(" PASSED (empty=" + emptyLen + " B, mixed=" + mixedLen
                    + " B, allStates=" + allStatesLen + " B, terrain71_71=" + terrainLen + " B)");
        } catch (IOException e) {
            throw new RuntimeException("V3 byte-for-byte parity test failed", e);
        }
    }

    private static int verifyV3Parity(String label, Chunk chunk) throws IOException {
        byte[] expected = referenceSerializeV3(chunk);
        byte[] actualDefault = ChunkSerializer.serialize(chunk);
        byte[] actualExplicit = ChunkSerializer.serialize(chunk, ChunkSerializer.FORMAT_VERSION_V3);
        byte[] actualSnapshot = ChunkSerializer.serialize(chunk.createSnapshot(), ChunkSerializer.FORMAT_VERSION_V3);

        if (actualDefault.length == 0 || actualDefault[0] != 3) {
            throw new AssertionError(label + ": expected V3 version byte 3, got "
                    + (actualDefault.length == 0 ? "empty" : actualDefault[0]));
        }
        assertBytesEqual(label + " [serialize(chunk)]", expected, actualDefault);
        assertBytesEqual(label + " [serialize(chunk, V3)]", expected, actualExplicit);
        assertBytesEqual(label + " [serialize(snapshot, V3)]", expected, actualSnapshot);
        return expected.length;
    }

    private static void assertBytesEqual(String label, byte[] expected, byte[] actual) {
        if (expected.length != actual.length) {
            throw new AssertionError(label + ": length mismatch (expected " + expected.length
                    + " bytes, actual " + actual.length + " bytes)");
        }
        if (!Arrays.equals(expected, actual)) {
            int mismatchIdx = Arrays.mismatch(expected, actual);
            throw new AssertionError(String.format(
                    "%s: byte mismatch at offset %d (expected 0x%02X, actual 0x%02X, length %d)",
                    label, mismatchIdx, expected[mismatchIdx] & 0xFF, actual[mismatchIdx] & 0xFF, expected.length));
        }
    }

    /**
     * Independent reference encoder implementing the pre-82006b7 V3 paletted wire format:
     *   [version=3 (1B)][cx (4B)][cz (4B)][paletteSize (2B)][utf state names...]
     *   [compressedLen (4B)][deflate(useByteIndices (1B), byte|short indices[65536])]
     */
    private static byte[] referenceSerializeV3(Chunk chunk) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        DataOutputStream dos = new DataOutputStream(baos);

        dos.writeByte(3);
        dos.writeInt(chunk.getCx());
        dos.writeInt(chunk.getCz());

        short[] globalStates = chunk.getStateIds();

        Map<Integer, Integer> globalToLocal = new HashMap<>();
        List<BlockState> palette = new ArrayList<>();
        for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
            int gId = globalStates[i] & 0xFFFF;
            if (!globalToLocal.containsKey(gId)) {
                globalToLocal.put(gId, palette.size());
                palette.add(BlockStateRegistry.getStateById(gId));
            }
        }

        int paletteSize = palette.size();
        dos.writeShort(paletteSize);
        for (BlockState state : palette) {
            dos.writeUTF(state.getSerializedName());
        }

        ByteArrayOutputStream chunkBuffer = new ByteArrayOutputStream(4096);
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(chunkBuffer);
             DataOutputStream chunkDos = new DataOutputStream(deflater)) {
            boolean useByteIndices = (paletteSize <= 256);
            chunkDos.writeBoolean(useByteIndices);
            if (useByteIndices) {
                for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                    int gId = globalStates[i] & 0xFFFF;
                    chunkDos.writeByte(globalToLocal.get(gId));
                }
            } else {
                for (int i = 0; i < Chunk.TOTAL_VOXELS; i++) {
                    int gId = globalStates[i] & 0xFFFF;
                    chunkDos.writeShort(globalToLocal.get(gId));
                }
            }
            chunkDos.flush();
            deflater.finish();
        }
        byte[] compressedData = chunkBuffer.toByteArray();

        dos.writeInt(compressedData.length);
        dos.write(compressedData);
        dos.flush();

        return baos.toByteArray();
    }
}
