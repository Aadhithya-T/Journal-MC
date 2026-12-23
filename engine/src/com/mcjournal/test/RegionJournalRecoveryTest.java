package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkSerializer;
import com.mcjournal.RegionFile;
import com.mcjournal.block.Blocks;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * PR 5 deterministic crash-recovery and journal integrity test suite for RegionFile (.jmc + .jmc.journal).
 *
 * Uses reflection against RegionFile's package-private CrashPoint / CrashHook so crash injection stays
 * out of the public production API.
 */
public class RegionJournalRecoveryTest {

    // Mirrors RegionFile's fixed companion journal layout constants for raw corruption tests
    private static final int JOURNAL_MAGIC = 0x4A4D434A;       // "JMCJ"
    private static final short JOURNAL_VERSION = 1;
    private static final short JOURNAL_SLOT_COUNT = 4;
    private static final int JOURNAL_HEADER_BYTES = 16;
    private static final int JOURNAL_RECORD_MAGIC = 0x4A524543; // "JREC"
    private static final int JOURNAL_COMMIT_OFFSET = 40;
    private static final int JOURNAL_SLOT_BYTES = 56;
    private static final int JOURNAL_FILE_BYTES = JOURNAL_HEADER_BYTES + JOURNAL_SLOT_COUNT * JOURNAL_SLOT_BYTES;

    public static void main(String[] args) throws Exception {
        System.out.println("===============================================================================");
        System.out.println("       RUNNING PR 5: REGION JOURNAL CRASH RECOVERY TEST SUITE                  ");
        System.out.println("===============================================================================");

        File tempDir = Files.createTempDirectory("mcj_pr5_journal_").toFile();
        try {
            testInterruptedPayloadWrite(tempDir);
            testInterruptedJournalWrite(tempDir);
            testPreparedUncommittedRecordIgnored(tempDir);
            testInvalidJournalRecordChecksum(tempDir);
            testCrashAfterJournalCommit(tempDir);
            testCrashDuringHeaderCheckpoint(tempDir);
            testCrashAfterHeaderCheckpointBeforeRetire(tempDir);
            testCrashDuringJournalCleanup(tempDir);
            testMultipleJournalGenerationsLatestWins(tempDir);
            testInvalidNewPayloadRestoresOldEntry(tempDir);
            testBothNewAndOldInvalidQuarantinesSlot(tempDir);
            testRingSlotReuseSafetyNeverOverwritesUnretiredCommitted(tempDir);
            testJournalHeaderValidationTruncatedCorruptUnsupported(tempDir);
            testFirstTimeJournalCreationAndReadOnlyOpen(tempDir);
            testNeighborPreservationAndRepeatedIdempotentReopen(tempDir);

            System.out.println("\n>>> ALL PR 5 REGION JOURNAL RECOVERY TESTS PASSED! <<<\n");
        } finally {
            deleteRecursive(tempDir);
        }
    }

    // 1. Interrupted payload write -> previous chunk remains readable
    private static void testInterruptedPayloadWrite(File tempDir) throws Exception {
        System.out.print("[PR5.1] Interrupted payload write preserves previous chunk... ");

        File regionFile = new File(tempDir, "r.mid_payload.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.COBBLESTONE);
        byte[] neighbor = serializedChunk(1, 0, Blocks.SAND);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(1, 0, neighbor);

            installCrashAt(rf, "MID_PAYLOAD_WRITE");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "MID_PAYLOAD_WRITE");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0 : "No slot should be quarantined";
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Previous chunk must survive mid-payload crash";
            assert Arrays.equals(neighbor, rf.readChunkData(1, 0)) : "Neighbor chunk must remain intact";
        }

        System.out.println("PASSED");
    }

    // 2. Interrupted journal write -> incomplete record ignored, previous chunk remains readable
    private static void testInterruptedJournalWrite(File tempDir) throws Exception {
        System.out.print("[PR5.2] Interrupted journal write ignored cleanly... ");

        File regionFile = new File(tempDir, "r.mid_journal.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.DIRT);
        byte[] neighbor = serializedChunk(2, 1, Blocks.OAK_LOG);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(2, 1, neighbor);

            installCrashAt(rf, "MID_JOURNAL_WRITE");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "MID_JOURNAL_WRITE");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert getIntAccessor(rf, "getRecoveredEntryCount") == 0 : "Incomplete journal record must not be replayed";
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Previous chunk must remain readable";
            assert Arrays.equals(neighbor, rf.readChunkData(2, 1)) : "Neighbor chunk must remain intact";
        }

        System.out.println("PASSED");
    }

    // 2b. Journal body prepared & forced, crash before commit trailer -> ignored
    private static void testPreparedUncommittedRecordIgnored(File tempDir) throws Exception {
        System.out.print("[PR5.3] Prepared (uncommitted) journal record ignored... ");

        File regionFile = new File(tempDir, "r.prepared_only.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.GRASS);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);

            installCrashAt(rf, "AFTER_JOURNAL_PREPARE_BEFORE_COMMIT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_JOURNAL_PREPARE_BEFORE_COMMIT");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert getIntAccessor(rf, "getRecoveredEntryCount") == 0 : "Uncommitted record must not be applied";
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords");
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Previous chunk must survive pre-commit crash";
        }

        System.out.println("PASSED");
    }

    // 3. Invalid journal record checksum (body CRC32 and commit CRC32) -> previous valid generation recovered
    private static void testInvalidJournalRecordChecksum(File tempDir) throws Exception {
        System.out.print("[PR5.4] Invalid journal body/commit checksum falls back to previous valid entry... ");

        // Case A: Corrupt body CRC32 on an unretired committed record
        File regionA = new File(tempDir, "r.bad_body_crc.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.COBBLESTONE);
        try (RegionFile rf = new RegionFile(regionA)) {
            rf.writeChunkData(0, 0, oldData);
            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
        }
        File journalA = new File(regionA.getParentFile(), regionA.getName() + ".journal");
        flipLastUnretiredSlotByte(journalA, 16); // Inside newOffset field (covered by body CRC32)
        try (RegionFile rf = new RegionFile(regionA)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Bad body CRC32 must ignore record and keep old chunk";
        }

        // Case B: Corrupt commit CRC32 on an unretired committed record
        File regionB = new File(tempDir, "r.bad_commit_crc.jmc");
        try (RegionFile rf = new RegionFile(regionB)) {
            rf.writeChunkData(0, 0, oldData);
            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
        }
        File journalB = new File(regionB.getParentFile(), regionB.getName() + ".journal");
        flipLastUnretiredSlotByte(journalB, JOURNAL_COMMIT_OFFSET + 5); // Inside commitCrc32
        try (RegionFile rf = new RegionFile(regionB)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Bad commit CRC32 must ignore record and keep old chunk";
        }

        // Case C: Newer committed record corrupt, older committed record valid -> older valid generation wins
        File regionC = new File(tempDir, "r.corrupt_new_gen_keeps_old_gen.jmc");
        byte[] gen1 = serializedChunk(0, 0, Blocks.STONE);
        byte[] gen2 = serializedChunk(0, 0, Blocks.SAND);
        byte[] gen3 = serializedChunk(0, 0, Blocks.GRAVEL);
        try (RegionFile rf = new RegionFile(regionC)) {
            rf.writeChunkData(0, 0, gen1);
            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, gen2), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, gen3), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
        }
        // Flip a byte in gen3's commit CRC so gen2 must be recovered instead
        File journalC = new File(regionC.getParentFile(), regionC.getName() + ".journal");
        flipHighestGenSlotByte(journalC, JOURNAL_COMMIT_OFFSET + 5);
        try (RegionFile rf = new RegionFile(regionC)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert Arrays.equals(gen2, rf.readChunkData(0, 0)) : "Corrupt gen3 must recover valid committed gen2";
        }

        System.out.println("PASSED");
    }

    // 4. Crash after journal commit (before primary header checkpoint) -> new chunk recovered
    private static void testCrashAfterJournalCommit(File tempDir) throws Exception {
        System.out.print("[PR5.5] Crash after journal commit recovers new chunk... ");

        File regionFile = new File(tempDir, "r.after_commit.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.SPRUCE_LOG);
        byte[] neighbor = serializedChunk(3, 4, Blocks.BIRCH_LOG);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(3, 4, neighbor);

            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert getIntAccessor(rf, "getRecoveredEntryCount") == 1 : "Expected 1 recovered entry";
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords") : "Recovered record must be retired";
            assert Arrays.equals(newData, rf.readChunkData(0, 0)) : "Committed new chunk must be recovered";
            assert Arrays.equals(neighbor, rf.readChunkData(3, 4)) : "Neighbor chunk must remain intact";
        }

        System.out.println("PASSED");
    }

    // 5. Crash during header checkpoint (sector 0 updated, sector 1 stale) -> journal replay restores metadata
    private static void testCrashDuringHeaderCheckpoint(File tempDir) throws Exception {
        System.out.print("[PR5.6] Crash mid-header checkpoint (split header) recovered via journal... ");

        File regionFile = new File(tempDir, "r.mid_checkpoint.jmc");
        byte[] oldData = new byte[120];
        Arrays.fill(oldData, (byte) 0x11);
        byte[] newData = new byte[5000]; // Different length & multi-sector to guarantee mismatch if unrecovered
        Arrays.fill(newData, (byte) 0x22);
        byte[] neighbor = serializedChunk(5, 5, Blocks.DIRT);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(5, 5, neighbor);

            installCrashAt(rf, "MID_HEADER_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "MID_HEADER_CHECKPOINT");
        }

        // Confirm raw primary header really was torn (sector 0 != oldOffset, sector 1 == oldFramedLen)
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "r")) {
            raf.seek(0);
            int rawOffset0 = raf.readInt();
            raf.seek((long) RegionFile.TOTAL_CHUNKS * 4);
            int rawLength0 = raf.readInt();
            int expectedOldLen = oldData.length + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES;
            assert rawLength0 == expectedOldLen : "Expected torn length in sector 1 before recovery";
            assert rawOffset0 >= RegionFile.HEADER_SECTORS : "Expected valid new offset in sector 0";
        }

        // Reopen: journal replay must heal BOTH sectors and preserve the new committed chunk
        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0 : "Recovered split header must not be quarantined";
            assert getIntAccessor(rf, "getRecoveredEntryCount") == 1;
            assert Arrays.equals(newData, rf.readChunkData(0, 0)) : "New chunk must be recovered from torn header";
            assert Arrays.equals(neighbor, rf.readChunkData(5, 5)) : "Neighbor chunk must remain intact";
        }

        // Confirm raw primary header is now repaired on disk
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "r")) {
            raf.seek((long) RegionFile.TOTAL_CHUNKS * 4);
            int repairedLen = raf.readInt();
            assert repairedLen == newData.length + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES : "Sector 1 must be repaired";
        }

        System.out.println("PASSED");
    }

    // 6. Crash after header checkpoint before retire -> idempotent replay
    private static void testCrashAfterHeaderCheckpointBeforeRetire(File tempDir) throws Exception {
        System.out.print("[PR5.7] Crash after header checkpoint before retire replays idempotently... ");

        File regionFile = new File(tempDir, "r.before_retire.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.COBBLESTONE);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            installCrashAt(rf, "AFTER_HEADER_CHECKPOINT_BEFORE_RETIRE");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_HEADER_CHECKPOINT_BEFORE_RETIRE");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords");
            assert Arrays.equals(newData, rf.readChunkData(0, 0));
        }

        System.out.println("PASSED");
    }

    // 7. Crash during journal cleanup (partial retire trailer) -> reopening remains safe
    private static void testCrashDuringJournalCleanup(File tempDir) throws Exception {
        System.out.print("[PR5.8] Crash during journal retire/cleanup recovers safely... ");

        File regionFile = new File(tempDir, "r.mid_retire.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.ANDESITE);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            installCrashAt(rf, "MID_JOURNAL_RETIRE");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "MID_JOURNAL_RETIRE");
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords") : "Torn retire trailer must be completed on reopen";
            assert Arrays.equals(newData, rf.readChunkData(0, 0));
        }

        // Subsequent write after recovery must succeed
        byte[] nextData = serializedChunk(0, 0, Blocks.DIORITE);
        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, nextData);
            assert Arrays.equals(nextData, rf.readChunkData(0, 0));
        }

        System.out.println("PASSED");
    }

    // 8. Multiple journal generations -> latest valid committed generation wins
    private static void testMultipleJournalGenerationsLatestWins(File tempDir) throws Exception {
        System.out.print("[PR5.9] Multiple unretired journal generations: latest valid generation wins... ");

        File regionFile = new File(tempDir, "r.multi_gen.jmc");
        byte[] base = serializedChunk(0, 0, Blocks.STONE);
        byte[] genA = serializedChunk(0, 0, Blocks.COBBLESTONE);
        byte[] genB = serializedChunk(0, 0, Blocks.SAND);
        byte[] genC = serializedChunk(0, 0, Blocks.DARK_OAK_LOG);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, base);

            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, genA), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, genB), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, genC), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            assert getIntAccessor(rf, "getUnretiredCommittedRecordCount") == 3;
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords") : "All superseded records must be retired";
            assert Arrays.equals(genC, rf.readChunkData(0, 0)) : "Latest valid committed generation (genC) must win";
        }

        System.out.println("PASSED");
    }

    // 9. Correction #1a: committed journal record with invalid NEW payload restores valid OLD entry
    private static void testInvalidNewPayloadRestoresOldEntry(File tempDir) throws Exception {
        System.out.print("[PR5.10] Invalid new payload in committed record restores valid old entry... ");

        File regionFile = new File(tempDir, "r.invalid_new_restores_old.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.GRASS);
        byte[] neighbor = serializedChunk(4, 4, Blocks.OAK_LOG);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(4, 4, neighbor);

            installCrashAt(rf, "MID_HEADER_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "MID_HEADER_CHECKPOINT");
        }

        // Flip a byte inside the NEW payload referenced by the committed journal record
        File journalFile = new File(regionFile.getParentFile(), regionFile.getName() + ".journal");
        int newOffset = readHighestGenField(journalFile, 16);
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            long corruptByte = (long) newOffset * RegionFile.SECTOR_SIZE + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES + 1;
            raf.seek(corruptByte);
            int b = raf.readUnsignedByte();
            raf.seek(corruptByte);
            raf.writeByte(b ^ 0xFF);
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0 : "Valid old entry should be restored instead of quarantining";
            assert getIntAccessor(rf, "getRestoredOldEntryCount") == 1 : "Expected old entry fallback count = 1";
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords");
            assert Arrays.equals(oldData, rf.readChunkData(0, 0)) : "Previous valid chunk must be restored";
            assert Arrays.equals(neighbor, rf.readChunkData(4, 4)) : "Neighbor chunk must remain intact";
        }

        // Verify persistence of restored old entry across reopen
        try (RegionFile rf = new RegionFile(regionFile)) {
            assert Arrays.equals(oldData, rf.readChunkData(0, 0));
            assert Arrays.equals(neighbor, rf.readChunkData(4, 4));
        }

        System.out.println("PASSED");
    }

    // 10. Correction #1b: BOTH new and old payloads invalid -> explicitly quarantine slot
    private static void testBothNewAndOldInvalidQuarantinesSlot(File tempDir) throws Exception {
        System.out.print("[PR5.11] Both new and old payloads invalid explicitly quarantines slot... ");

        File regionFile = new File(tempDir, "r.both_invalid_quarantine.jmc");
        byte[] oldData = serializedChunk(0, 0, Blocks.STONE);
        byte[] newData = serializedChunk(0, 0, Blocks.GRAVEL);
        byte[] neighbor = serializedChunk(1, 2, Blocks.DIRT);

        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, oldData);
            rf.writeChunkData(1, 2, neighbor);

            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, newData), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
        }

        // Corrupt BOTH new and old payloads referenced by the committed journal record
        File journalFile = new File(regionFile.getParentFile(), regionFile.getName() + ".journal");
        int newOffset = readHighestGenField(journalFile, 16);
        int oldOffset = readHighestGenField(journalFile, 24);
        try (RandomAccessFile raf = new RandomAccessFile(regionFile, "rw")) {
            flipByte(raf, (long) newOffset * RegionFile.SECTOR_SIZE + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES + 1);
            flipByte(raf, (long) oldOffset * RegionFile.SECTOR_SIZE + RegionFile.CHUNK_ENVELOPE_HEADER_BYTES + 1);
        }

        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 1 : "Slot with both invalid payloads must be explicitly quarantined";
            assert !rf.hasChunk(0, 0) : "Quarantined slot must report absent";
            assert rf.readChunkData(0, 0) == null : "Quarantined slot must return null";
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords") : "Quarantined record must be retired";
            assert Arrays.equals(neighbor, rf.readChunkData(1, 2)) : "Neighbor chunk must remain intact";
        }

        // Confirm primary header entry on disk was explicitly zeroed and stays clean on reopen
        try (RegionFile rf = new RegionFile(regionFile)) {
            assert !rf.hasChunk(0, 0);
            assert rf.readChunkData(0, 0) == null;
            assert Arrays.equals(neighbor, rf.readChunkData(1, 2));
        }

        System.out.println("PASSED");
    }

    // 11. Correction #2: Ring-slot reuse safety — never overwrite an unretired committed record
    private static void testRingSlotReuseSafetyNeverOverwritesUnretiredCommitted(File tempDir) throws Exception {
        System.out.print("[PR5.12] Journal ring-slot reuse safety refuses to overwrite unretired records... ");

        File regionFile = new File(tempDir, "r.ring_full.jmc");
        byte[] c0 = serializedChunk(0, 0, Blocks.STONE);
        byte[] c1 = serializedChunk(1, 0, Blocks.COBBLESTONE);
        byte[] c2 = serializedChunk(2, 0, Blocks.SAND);
        byte[] c3 = serializedChunk(3, 0, Blocks.DIRT);
        byte[] c4 = serializedChunk(4, 0, Blocks.GRAVEL);

        try (RegionFile rf = new RegionFile(regionFile)) {
            installCrashAt(rf, "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            // Fill all 4 ring slots with unretired committed records for distinct chunks
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, c0), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(1, 0, c1), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(2, 0, c2), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(3, 0, c3), "AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT");
            assert getIntAccessor(rf, "getUnretiredCommittedRecordCount") == JOURNAL_SLOT_COUNT;

            // 5th write must fail cleanly instead of overwriting any unretired committed slot
            clearCrashHook(rf);
            boolean refused = false;
            try {
                rf.writeChunkData(4, 0, c4);
            } catch (IOException expected) {
                refused = expected.getMessage().contains("ring buffer is full");
            }
            assert refused : "5th write must refuse to overwrite unretired committed records";
        }

        // Reopening must recover all 4 committed chunks intact!
        try (RegionFile rf = new RegionFile(regionFile)) {
            assert rf.getQuarantinedEntryCount() == 0;
            assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords");
            assert Arrays.equals(c0, rf.readChunkData(0, 0));
            assert Arrays.equals(c1, rf.readChunkData(1, 0));
            assert Arrays.equals(c2, rf.readChunkData(2, 0));
            assert Arrays.equals(c3, rf.readChunkData(3, 0));
            assert !rf.hasChunk(4, 0) : "Refused 5th write must not appear";

            // After recovery retires all 4 slots, writing c4 must now succeed
            rf.writeChunkData(4, 0, c4);
            assert Arrays.equals(c4, rf.readChunkData(4, 0));
        }

        System.out.println("PASSED");
    }

    // 12. Correction #3: Journal header CRC32 validation — truncated, corrupt, and unsupported headers
    private static void testJournalHeaderValidationTruncatedCorruptUnsupported(File tempDir) throws Exception {
        System.out.print("[PR5.13] Journal header validation (truncated, corrupt CRC, bad slotCount, unsupported version)... ");

        byte[] base = serializedChunk(0, 0, Blocks.STONE);

        // A. Truncated journal header (< 16 bytes)
        File truncRegion = new File(tempDir, "r.jhdr_trunc.jmc");
        try (RegionFile rf = new RegionFile(truncRegion)) {
            rf.writeChunkData(0, 0, base);
        }
        File truncJournal = new File(truncRegion.getParentFile(), truncRegion.getName() + ".journal");
        Files.write(truncJournal.toPath(), new byte[]{0x4A, 0x4D, 0x43, 0x4A, 0x00});
        try (RegionFile rf = new RegionFile(truncRegion)) {
            assert getBoolAccessor(rf, "hadCorruptOrTruncatedJournalHeader") : "Must flag truncated journal header";
            assert "TRUNCATED".equals(getStringAccessor(rf, "getJournalHeaderStateName"));
            assert Arrays.equals(base, rf.readChunkData(0, 0)) : "Primary .jmc data must remain intact";
            byte[] updated = serializedChunk(0, 0, Blocks.SAND);
            rf.writeChunkData(0, 0, updated);
            assert Arrays.equals(updated, rf.readChunkData(0, 0));
        }

        // B. Corrupt journal header CRC32 (flip a bit in headerCrc32)
        File badCrcRegion = new File(tempDir, "r.jhdr_badcrc.jmc");
        try (RegionFile rf = new RegionFile(badCrcRegion)) {
            rf.writeChunkData(0, 0, base);
        }
        File badCrcJournal = new File(badCrcRegion.getParentFile(), badCrcRegion.getName() + ".journal");
        try (RandomAccessFile raf = new RandomAccessFile(badCrcJournal, "rw")) {
            flipByte(raf, 14); // Inside headerCrc32
        }
        try (RegionFile rf = new RegionFile(badCrcRegion)) {
            assert getBoolAccessor(rf, "hadCorruptOrTruncatedJournalHeader") : "Must flag corrupt journal header CRC32";
            assert "CORRUPT".equals(getStringAccessor(rf, "getJournalHeaderStateName"));
            assert Arrays.equals(base, rf.readChunkData(0, 0)) : "Primary .jmc data must remain intact";
        }

        // C. Valid magic + CRC32, but unexpected slotCount
        File badSlotsRegion = new File(tempDir, "r.jhdr_badslots.jmc");
        try (RegionFile rf = new RegionFile(badSlotsRegion)) {
            rf.writeChunkData(0, 0, base);
        }
        File badSlotsJournal = new File(badSlotsRegion.getParentFile(), badSlotsRegion.getName() + ".journal");
        writeCustomJournalHeader(badSlotsJournal, JOURNAL_MAGIC, JOURNAL_VERSION, (short) 8);
        try (RegionFile rf = new RegionFile(badSlotsRegion)) {
            assert getBoolAccessor(rf, "hadCorruptOrTruncatedJournalHeader") : "Must flag invalid slot count";
            assert "CORRUPT".equals(getStringAccessor(rf, "getJournalHeaderStateName"));
            assert Arrays.equals(base, rf.readChunkData(0, 0));
        }

        // D. Valid magic + valid CRC32, but unsupported newer version -> throw IOException without altering files
        File unsupRegion = new File(tempDir, "r.jhdr_unsup_ver.jmc");
        try (RegionFile rf = new RegionFile(unsupRegion)) {
            rf.writeChunkData(0, 0, base);
        }
        File unsupJournal = new File(unsupRegion.getParentFile(), unsupRegion.getName() + ".journal");
        writeCustomJournalHeader(unsupJournal, JOURNAL_MAGIC, (short) 2, JOURNAL_SLOT_COUNT);
        byte[] journalSnapshotBefore = Files.readAllBytes(unsupJournal.toPath());
        boolean threwUnsupported = false;
        try (RegionFile ignored = new RegionFile(unsupRegion)) {
            // Expected to throw
        } catch (IOException expected) {
            threwUnsupported = expected.getMessage().contains("Unsupported region journal version");
        }
        assert threwUnsupported : "Unsupported journal version with valid CRC32 must throw IOException";
        assert Arrays.equals(journalSnapshotBefore, Files.readAllBytes(unsupJournal.toPath()))
                : "Unsupported journal file must not be overwritten or modified";

        System.out.println("PASSED");
    }

    // 13. Correction #4: First-time companion journal creation is lazy & produces valid 240-byte CRC-protected header
    private static void testFirstTimeJournalCreationAndReadOnlyOpen(File tempDir) throws Exception {
        System.out.print("[PR5.14] First-time journal creation lazy & header CRC32 valid... ");

        File regionFile = new File(tempDir, "r.lazy_journal.jmc");
        File journalFile = new File(regionFile.getParentFile(), regionFile.getName() + ".journal");

        // Read-only open must NOT create a companion journal file
        try (RegionFile rf = new RegionFile(regionFile)) {
            assert !journalFile.exists() : "Read-only open must not create sidecar journal";
            assert !rf.hasChunk(0, 0);
        }
        assert !journalFile.exists() : "Journal must still not exist after empty open/close";

        // First write creates the 240-byte journal file with valid header CRC32
        byte[] payload = serializedChunk(0, 0, Blocks.STONE);
        try (RegionFile rf = new RegionFile(regionFile)) {
            rf.writeChunkData(0, 0, payload);
            assert journalFile.exists() : "First write must create companion journal";
            assert journalFile.length() == JOURNAL_FILE_BYTES : "Expected 240-byte journal file, got " + journalFile.length();
        }

        byte[] jBytes = Files.readAllBytes(journalFile.toPath());
        ByteBuffer hb = ByteBuffer.wrap(jBytes);
        assert hb.getInt() == JOURNAL_MAGIC;
        assert hb.getShort() == JOURNAL_VERSION;
        assert hb.getShort() == JOURNAL_SLOT_COUNT;
        hb.getInt(); // reserved
        int storedCrc = hb.getInt();
        assert storedCrc == crc32(jBytes, 0, 12) : "Journal header CRC32 must verify cleanly";

        System.out.println("PASSED");
    }

    // 14. Neighboring chunk preservation & repeated idempotent reopen after recovery
    private static void testNeighborPreservationAndRepeatedIdempotentReopen(File tempDir) throws Exception {
        System.out.print("[PR5.15] Neighbor preservation & repeated idempotent reopen after recovery... ");

        File regionFile = new File(tempDir, "r.idempotent.jmc");
        byte[][] neighbors = new byte[6][];
        try (RegionFile rf = new RegionFile(regionFile)) {
            for (int i = 0; i < neighbors.length; i++) {
                neighbors[i] = serializedChunk(i + 1, i, Blocks.STONE);
                rf.writeChunkData(i + 1, i, neighbors[i]);
            }
            byte[] v1 = serializedChunk(0, 0, Blocks.DIRT);
            byte[] v2 = serializedChunk(0, 0, Blocks.COBBLESTONE);
            rf.writeChunkData(0, 0, v1);

            installCrashAt(rf, "MID_HEADER_CHECKPOINT");
            expectSimulatedCrash(() -> rf.writeChunkData(0, 0, v2), "MID_HEADER_CHECKPOINT");
        }

        byte[] expectedTarget = serializedChunk(0, 0, Blocks.COBBLESTONE);
        byte[] journalAfterFirstRecovery = null;
        for (int reopen = 1; reopen <= 4; reopen++) {
            try (RegionFile rf = new RegionFile(regionFile)) {
                assert rf.getQuarantinedEntryCount() == 0;
                assert !getBoolAccessor(rf, "hasUnretiredCommittedRecords");
                assert Arrays.equals(expectedTarget, rf.readChunkData(0, 0)) : "Reopen #" + reopen + " failed";
                for (int i = 0; i < neighbors.length; i++) {
                    assert Arrays.equals(neighbors[i], rf.readChunkData(i + 1, i))
                            : "Neighbor " + i + " altered on reopen #" + reopen;
                }
                if (reopen > 1) {
                    assert getIntAccessor(rf, "getRecoveredEntryCount") == 0 : "Subsequent reopen must be a no-op";
                }
            }
            File journalFile = new File(regionFile.getParentFile(), regionFile.getName() + ".journal");
            byte[] snapshot = Files.readAllBytes(journalFile.toPath());
            if (journalAfterFirstRecovery == null) {
                journalAfterFirstRecovery = snapshot;
            } else {
                assert Arrays.equals(journalAfterFirstRecovery, snapshot)
                        : "Journal bytes must stay identical across repeated reopens (reopen #" + reopen + ")";
            }
        }

        System.out.println("PASSED");
    }

    // --- Reflection helpers for package-private crash hook & diagnostics ---

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void installCrashAt(RegionFile rf, String crashPointName) throws Exception {
        Class<?> crashPointClass = Class.forName("com.mcjournal.RegionFile$CrashPoint");
        Class<?> crashHookClass = Class.forName("com.mcjournal.RegionFile$CrashHook");
        Object targetPoint = Enum.valueOf((Class<Enum>) crashPointClass, crashPointName);

        Object proxyHook = Proxy.newProxyInstance(
                crashHookClass.getClassLoader(),
                new Class<?>[]{crashHookClass},
                (proxy, method, args) -> {
                    if ("onPoint".equals(method.getName()) && args != null && args.length == 1 && args[0] == targetPoint) {
                        throw new IOException("SIMULATED_CRASH:" + crashPointName);
                    }
                    return null;
                }
        );

        Method setCrashHook = RegionFile.class.getDeclaredMethod("setCrashHook", crashHookClass);
        setCrashHook.setAccessible(true);
        setCrashHook.invoke(rf, proxyHook);
    }

    private static void clearCrashHook(RegionFile rf) throws Exception {
        Class<?> crashHookClass = Class.forName("com.mcjournal.RegionFile$CrashHook");
        Method setCrashHook = RegionFile.class.getDeclaredMethod("setCrashHook", crashHookClass);
        setCrashHook.setAccessible(true);
        setCrashHook.invoke(rf, new Object[]{null});
    }

    private static int getIntAccessor(RegionFile rf, String methodName) throws Exception {
        Method m = RegionFile.class.getDeclaredMethod(methodName);
        m.setAccessible(true);
        return (int) m.invoke(rf);
    }

    private static boolean getBoolAccessor(RegionFile rf, String methodName) throws Exception {
        Method m = RegionFile.class.getDeclaredMethod(methodName);
        m.setAccessible(true);
        return (boolean) m.invoke(rf);
    }

    private static String getStringAccessor(RegionFile rf, String methodName) throws Exception {
        Method m = RegionFile.class.getDeclaredMethod(methodName);
        m.setAccessible(true);
        return (String) m.invoke(rf);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void expectSimulatedCrash(ThrowingRunnable action, String expectedPoint) throws Exception {
        try {
            action.run();
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("SIMULATED_CRASH:" + expectedPoint)) {
                return;
            }
            throw e;
        }
        throw new AssertionError("Expected simulated crash at " + expectedPoint + " but write completed");
    }

    // --- Raw binary test helpers ---

    private static int findHighestGenSlot(File journalFile) throws IOException {
        byte[] all = Files.readAllBytes(journalFile.toPath());
        long bestGen = -1;
        int bestSlot = -1;
        for (int s = 0; s < JOURNAL_SLOT_COUNT; s++) {
            int pos = JOURNAL_HEADER_BYTES + s * JOURNAL_SLOT_BYTES;
            ByteBuffer b = ByteBuffer.wrap(all, pos, JOURNAL_SLOT_BYTES);
            if (b.getInt() == JOURNAL_RECORD_MAGIC) {
                long gen = b.getLong();
                if (gen > bestGen) {
                    bestGen = gen;
                    bestSlot = s;
                }
            }
        }
        if (bestSlot < 0) {
            throw new AssertionError("No valid journal slot found in " + journalFile.getName());
        }
        return bestSlot;
    }

    private static int readHighestGenField(File journalFile, int relativeFieldOffset) throws IOException {
        int slot = findHighestGenSlot(journalFile);
        byte[] all = Files.readAllBytes(journalFile.toPath());
        return ByteBuffer.wrap(all, JOURNAL_HEADER_BYTES + slot * JOURNAL_SLOT_BYTES + relativeFieldOffset, 4).getInt();
    }

    private static void flipHighestGenSlotByte(File journalFile, int relativeByteOffset) throws IOException {
        int slot = findHighestGenSlot(journalFile);
        try (RandomAccessFile raf = new RandomAccessFile(journalFile, "rw")) {
            flipByte(raf, JOURNAL_HEADER_BYTES + (long) slot * JOURNAL_SLOT_BYTES + relativeByteOffset);
        }
    }

    private static void flipLastUnretiredSlotByte(File journalFile, int relativeByteOffset) throws IOException {
        flipHighestGenSlotByte(journalFile, relativeByteOffset);
    }

    private static void flipByte(RandomAccessFile raf, long offset) throws IOException {
        raf.seek(offset);
        int b = raf.readUnsignedByte();
        raf.seek(offset);
        raf.writeByte(b ^ 0x01);
    }

    private static void writeCustomJournalHeader(File journalFile, int magic, short version, short slotCount) throws IOException {
        byte[] hdr = new byte[JOURNAL_HEADER_BYTES];
        ByteBuffer b = ByteBuffer.wrap(hdr);
        b.putInt(magic);
        b.putShort(version);
        b.putShort(slotCount);
        b.putInt(0);
        b.putInt(crc32(hdr, 0, 12));
        try (RandomAccessFile raf = new RandomAccessFile(journalFile, "rw")) {
            raf.seek(0);
            raf.write(hdr);
        }
    }

    private static int crc32(byte[] data, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, offset, length);
        return (int) crc.getValue();
    }

    private static byte[] serializedChunk(int cx, int cz, com.mcjournal.block.BlockType block) throws IOException {
        Chunk chunk = new Chunk(cx, cz);
        chunk.setBlockState(cx & 15, 64, cz & 15, block.getDefaultState());
        return ChunkSerializer.serialize(chunk);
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
