package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Robustness and failure-mode test suite for RegionFile (.jmc):
 * 1. V2 framed envelope round-trip & backward compatibility with legacy unframed payloads
 * 2. Truncated header recovery
 * 3. Invalid header offsets & lengths quarantined safely
 * 4. Overlapping header sector claims quarantined without clobbering valid chunks
 * 5. Payload bit-flip CRC32 detection
 * 6. Simulated split-header crash mismatch (newOffset + oldLength)
 * 7. Copy-on-write non-overlapping overwrite & bounded fragmentation under repeated churn
 * 8. Failed-save handling (closed region + dirty flag restoration in ChunkPersistence)
 */
public class RegionFileRobustnessTest {

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("         RUNNING REGION FILE ROBUSTNESS & CRASH-SAFETY TEST SUITE (C)          ");
        System.out.println("===============================================================================");

        File tempDir = Files.createTempDirectory("mcj_region_robust_").toFile();
        try {
            testV2EnvelopeAndLegacyCompatibility(tempDir);
            testTruncatedHeaderRecovery(tempDir);
            testInvalidHeaderEntriesQuarantined(tempDir);
            testOverlappingSectorClaimsQuarantined(tempDir);
            testPayloadBitFlipDetectedByCrc32(tempDir);
            testSplitHeaderMismatchDetected(tempDir);
            testRepeatedOverwritesAndBoundedFragmentation(tempDir);
            testFailedSaveRestoresDirtyFlag(tempDir);

            System.out.println("\n>>> ALL REGION FILE ROBUSTNESS TESTS PASSED! <<<\n");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    private static void testV2EnvelopeAndLegacyCompatibility(File tempDir) throws Exception {
        System.out.print("[C1] V2 envelope round-trip & legacy unframed payload compatibility... ");

        File regionFile = new File(tempDir, "r.0.0.jmc");

        // Write a raw legacy (unframed) ChunkSerializer payload directly into sector 2
        Chunk legacyChunk = new Chunk(1, 0);
        legacyChunk.setBlockState(4, 64, 4, Blocks.COBBLESTONE.getDefaultState());
        byte[] legacyPayload = ChunkSerializer.serialize(legacyChunk);

        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            raf.write(new byte[RegionFile.HEADER_SECTORS * RegionFile.SECTOR_SIZE]);
            int slotIdx = 1; // (localCx=1, localCz=0)
            raf.seek((long) slotIdx * 4);
            raf.writeInt(2); // sector 2
            raf.seek((long) (RegionFile.TOTAL_CHUNKS + slotIdx) * 4);
            raf.writeInt(legacyPayload.length);
            raf.seek(2L * RegionFile.SECTOR_SIZE);
            raf.write(legacyPayload);
            raf.write(new byte[RegionFile.SECTOR_SIZE - (legacyPayload.length % RegionFile.SECTOR_SIZE)]);
        }

        // Open with hardened RegionFile, verify legacy chunk reads, then write a new V2 chunk
        Chunk v2Chunk = new Chunk(0, 0);
        v2Chunk.setBlockState(8, 70, 8, Blocks.OAK_LOG.getDefaultState());
        byte[] v2Payload = ChunkSerializer.serialize(v2Chunk);

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0 : "Legacy valid region must have 0 quarantined entries";
            byte[] readLegacy = rf.readChunkData(1, 0);
            assert Arrays.equals(legacyPayload, readLegacy) : "Legacy unframed chunk payload must load intact";

            rf.writeChunkData(0, 0, v2Payload);
            byte[] readV2 = rf.readChunkData(0, 0);
            assert Arrays.equals(v2Payload, readV2) : "V2 framed chunk payload must round-trip intact";
        }

        // Verify V2 chunk actually contains JMCR magic header on disk
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "r")) {
            raf.seek(0);
            int offset0 = raf.readInt();
            raf.seek((long) offset0 * RegionFile.SECTOR_SIZE);
            int magic = raf.readInt();
            byte version = raf.readByte();
            assert magic == RegionFile.CHUNK_ENVELOPE_MAGIC : "Written chunk must carry JMCR magic";
            assert version == RegionFile.CHUNK_ENVELOPE_VERSION_V2 : "Written chunk must use envelope version 2";
        }

        System.out.println("PASSED");
    }

    private static void testTruncatedHeaderRecovery(File tempDir) throws Exception {
        System.out.print("[C2] Truncated header (< 8 KB) recovery... ");

        File regionFile = new File(tempDir, "r.truncated.jmc");
        Files.write(regionFile.toPath(), new byte[123]); // Partial corrupt header

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.hadTruncatedHeader() : "RegionFile must detect truncated header";
            assert !rf.hasChunk(0, 0) : "Recovered region must start empty";
            assert rf.getTotalSectorCount() == RegionFile.HEADER_SECTORS : "Header must occupy 2 sectors";

            byte[] payload = "recovery-test-payload".getBytes();
            rf.writeChunkData(3, 5, payload);
            assert Arrays.equals(payload, rf.readChunkData(3, 5)) : "Recovered region must accept new writes";
        }

        System.out.println("PASSED");
    }

    private static void testInvalidHeaderEntriesQuarantined(File tempDir) throws Exception {
        System.out.print("[C3] Invalid header offsets & lengths quarantined safely... ");

        File regionFile = new File(tempDir, "r.invalid_headers.jmc");
        byte[] goodPayload = "valid-chunk-payload".getBytes();

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, goodPayload);
        }

        // Inject 4 corrupted header entries without touching slot 0
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            // Slot 1: offset points into header (sector 1)
            setHeaderEntry(raf, 1, 1, 64);
            // Slot 2: negative offset
            setHeaderEntry(raf, 2, -5, 64);
            // Slot 3: length extends past EOF
            setHeaderEntry(raf, 3, 2, 50000);
            // Slot 4: implausible length (> MAX_CHUNK_PAYLOAD_BYTES)
            setHeaderEntry(raf, 4, 2, RegionFile.MAX_CHUNK_PAYLOAD_BYTES + 10);
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 4 : "Expected 4 quarantined entries, got: " + rf.getQuarantinedEntryCount();
            assert rf.hasChunk(0, 0) : "Valid slot 0 must remain accessible";
            assert Arrays.equals(goodPayload, rf.readChunkData(0, 0)) : "Valid slot 0 payload must remain intact";
            for (int bad = 1; bad <= 4; bad++) {
                assert !rf.hasChunk(bad, 0) : "Quarantined slot " + bad + " must report absent";
                assert rf.readChunkData(bad, 0) == null : "Quarantined slot " + bad + " must return null";
            }
        }

        System.out.println("PASSED");
    }

    private static void testOverlappingSectorClaimsQuarantined(File tempDir) throws Exception {
        System.out.print("[C4] Overlapping header sector claims quarantined without clobber... ");

        File regionFile = new File(tempDir, "r.overlap.jmc");
        byte[] chunkA = "chunk-A-data-stays-safe".getBytes();
        byte[] chunkB = "chunk-B-after-recovery".getBytes();

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, chunkA);
        }

        int sectorOfA;
        int lengthOfA;
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            raf.seek(0);
            sectorOfA = raf.readInt();
            raf.seek((long) RegionFile.TOTAL_CHUNKS * 4);
            lengthOfA = raf.readInt();
            // Slot 5 fraudulently claims the exact same sector as slot 0
            setHeaderEntry(raf, 5, sectorOfA, lengthOfA);
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 1 : "Overlapping slot must be quarantined";
            assert rf.hasChunk(0, 0) : "First valid chunk must remain present";
            assert !rf.hasChunk(5, 0) : "Overlapping duplicate slot must be quarantined";
            assert Arrays.equals(chunkA, rf.readChunkData(0, 0)) : "Original chunk A must remain intact";

            // Writing a new chunk must NOT overwrite sectorOfA
            rf.writeChunkData(6, 0, chunkB);
            assert Arrays.equals(chunkA, rf.readChunkData(0, 0)) : "Chunk A must stay intact after new write";
            assert Arrays.equals(chunkB, rf.readChunkData(6, 0)) : "Chunk B must read back accurately";
        }

        System.out.println("PASSED");
    }

    private static void testPayloadBitFlipDetectedByCrc32(File tempDir) throws Exception {
        System.out.print("[C5] Payload bit-flip detected by CRC32 checksum... ");

        File regionFile = new File(tempDir, "r.bitflip.jmc");
        byte[] payload = "deterministic-voxel-payload-bytes".getBytes();

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(2, 3, payload);
        }

        // Flip one bit inside the stored payload (after the 13-byte JMCR envelope header)
        int slotIdx = 3 * RegionFile.CHUNKS_PER_AXIS + 2;
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            raf.seek((long) slotIdx * 4);
            int offset = raf.readInt();
            long targetByte = (long) offset * RegionFile.SECTOR_SIZE + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES + 2;
            raf.seek(targetByte);
            int b = raf.readUnsignedByte();
            raf.seek(targetByte);
            raf.writeByte(b ^ 0x01);
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            boolean threw = false;
            try {
                rf.readChunkData(2, 3);
            } catch (IOException expected) {
                threw = expected.getMessage().contains("CRC32 mismatch");
            }
            assert threw : "Bit-flipped V2 chunk must throw IOException mentioning CRC32 mismatch";
        }

        // RegionManager must handle the IOException gracefully and return null rather than crashing
        File worldDir = new File(tempDir, "crc_world");
        File regionsDir = new File(worldDir, "regions");
        regionsDir.mkdirs();
        Files.copy(regionFile.toPath(), new File(regionsDir, "r.0.0.jmc").toPath());
        try (RegionManager rm = new RegionManager(worldDir)) {
            assert rm.loadChunk(2, 3) == null : "RegionManager must return null for corrupt chunk";
        }

        System.out.println("PASSED");
    }

    private static void testSplitHeaderMismatchDetected(File tempDir) throws Exception {
        System.out.print("[C6] Simulated split-header crash mismatch (newOffset + oldLength)... ");

        File regionFile = new File(tempDir, "r.split_header.jmc");
        byte[] oldPayload = new byte[100];
        Arrays.fill(oldPayload, (byte) 0x11);
        byte[] newPayload = new byte[250];
        Arrays.fill(newPayload, (byte) 0x22);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldPayload);
            int oldFramedLen = oldPayload.length + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES;
            rf.writeChunkData(0, 0, newPayload);

            // Simulate power loss after updating offset (sector 0) but before updating length (sector 1)
            try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
                raf.seek((long) RegionFile.TOTAL_CHUNKS * 4);
                raf.writeInt(oldFramedLen);
            }
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            boolean threw = false;
            try {
                rf.readChunkData(0, 0);
            } catch (IOException expected) {
                threw = expected.getMessage().contains("length mismatch") || expected.getMessage().contains("CRC32 mismatch");
            }
            assert threw : "Split-header mismatch must be detected via V2 envelope length/CRC check";
        }

        System.out.println("PASSED");
    }

    private static void testRepeatedOverwritesAndBoundedFragmentation(File tempDir) throws Exception {
        System.out.print("[C7] Repeated COW overwrites reuse freed sectors with bounded growth... ");

        File regionFile = new File(tempDir, "r.churn.jmc");
        int maxObservedSectors = 0;

        try (RegionFile rf = new RegionFile(regionFile, false)) {
            for (int iter = 0; iter < 60; iter++) {
                // Vary payload size between 1, 2, and 3 sectors
                int size = 500 + (iter % 3) * RegionFile.SECTOR_SIZE;
                byte[] payload = new byte[size];
                Arrays.fill(payload, (byte) (iter & 0x7F));
                rf.writeChunkData(0, 0, payload);

                // Neighbor chunk must stay untouched across all overwrites
                if (iter == 0) {
                    byte[] anchor = "anchor-chunk".getBytes();
                    rf.writeChunkData(1, 0, anchor);
                }

                byte[] readBack = rf.readChunkData(0, 0);
                assert Arrays.equals(payload, readBack) : "Overwrite iteration " + iter + " failed round-trip";
                assert Arrays.equals("anchor-chunk".getBytes(), rf.readChunkData(1, 0)) : "Anchor chunk corrupted";

                maxObservedSectors = Math.max(maxObservedSectors, rf.getTotalSectorCount());
            }
            rf.sync();

            // Header(2) + anchor(1) + 2 copies of max 3-sector chunk (6) = 9 sectors max; allow tiny headroom
            assert maxObservedSectors <= 12 : "Sector allocation leaked during repeated COW overwrites! maxSectors=" + maxObservedSectors;
        }

        System.out.println("PASSED (maxSectors=" + maxObservedSectors + ")");
    }

    private static void testFailedSaveRestoresDirtyFlag(File tempDir) throws Exception {
        System.out.print("[C8] Failed RegionFile write throws cleanly & restores dirty flag... ");

        File closedFile = new File(tempDir, "r.closed.jmc");
        RegionFile rf = new RegionFile(closedFile);
        rf.close();
        boolean threw = false;
        try {
            rf.writeChunkData(0, 0, "should-fail".getBytes());
        } catch (IOException expected) {
            threw = true;
        }
        assert threw : "Writing to a closed RegionFile must throw IOException";

        // Test ChunkPersistence restores dirty flag when RegionManager fails to write (worldDir = file instead of dir)
        File badWorldDir = new File(tempDir, "not_a_directory.lock");
        Files.writeString(badWorldDir.toPath(), "blocker");
        ChunkPersistence persistence = new ChunkPersistence(badWorldDir);
        try {
            Chunk c = new Chunk(0, 0);
            c.setBlockState(1, 2, 3, Blocks.STONE.getDefaultState());
            assert c.isDirty();
            boolean failedExceptionally = false;
            try {
                persistence.saveAllDirtyAsync(List.of(c)).get(5, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException expected) {
                failedExceptionally = expected.getCause() instanceof ChunkPersistence.BatchPersistenceException;
            }
            assert failedExceptionally : "Failed background save must complete exceptionally";
            assert c.isDirty() : "Chunk dirty flag must be restored when background save fails";
        } finally {
            persistence.close();
        }

        System.out.println("PASSED");
    }

    private static void setHeaderEntry(RandomAccessFile raf, int slotIdx, int offset, int length) throws IOException {
        raf.seek((long) slotIdx * 4);
        raf.writeInt(offset);
        raf.seek((long) (RegionFile.TOTAL_CHUNKS + slotIdx) * 4);
        raf.writeInt(length);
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
