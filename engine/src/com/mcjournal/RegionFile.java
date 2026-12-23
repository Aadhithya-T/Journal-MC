package com.mcjournal;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.zip.CRC32;

/**
 * High-performance 32x32 Chunk Region File Manager (.jmc) with crash-recoverable metadata journaling (PR 5).
 * Stores up to 1024 compressed chunks in a single random-access region file with 4 KB sector allocation.
 *
 * <h3>On-disk formats (backward compatible)</h3>
 * <ul>
 *   <li><b>Region file ({@code r.<rx>.<rz>.jmc}):</b> Preserves the legacy 2-sector (8 KB) offset/length
 *       header table (sector 0 = offsets, sector 1 = lengths) and sector-2+ data layout.</li>
 *   <li><b>Chunk envelope (V2 {@code JMCR}):</b> {@code magic(4) + version(1) + length(4) + crc32(4) + payload}.
 *       Legacy unframed payloads (no {@code JMCR} magic) remain readable without migration.</li>
 *   <li><b>Companion metadata journal ({@code r.<rx>.<rz>.jmc.journal}, 240 bytes fixed):</b>
 *       <ul>
 *         <li>Header (16 bytes): {@code magic("JMCJ", 4B) + version(2B) + slotCount(2B) + reserved(4B) + headerCrc32(4B)}.</li>
 *         <li>4 ring-buffered record slots (56 bytes each, offset {@code 16 + s * 56}):
 *           <ul>
 *             <li>Immutable body (0..39): {@code recordMagic("JREC", 4B) + generation(8B) + slotIndex(4B)
 *                 + newOffset(4B) + newLength(4B) + oldOffset(4B) + oldLength(4B) + bodyCrc32(4B) + reserved(4B)}.</li>
 *             <li>Commit trailer (40..47): {@code commitMagic("COMT", 4B) + commitCrc32(4B)} (CRC32 over 0..43).
 *                 Written ONLY in Step 4 — this is the single durability boundary.</li>
 *             <li>Retire trailer (48..55): {@code retireMagic("DONE", 4B) + retireCrc32(4B)} (CRC32 over 0..51).
 *                 Written ONLY in Step 6 after the primary {@code .jmc} header checkpoint is forced.</li>
 *           </ul>
 *         </li>
 *       </ul>
 *   </li>
 * </ul>
 *
 * <h3>Write &amp; Recovery Ordering</h3>
 * <ol>
 *   <li>Allocate new sector(s) via copy-on-write without freeing old sectors; write V2 framed payload + zero-pad.</li>
 *   <li>Force payload data (and file length metadata if extended) to storage.</li>
 *   <li>Write immutable journal record body (0..39) with zeroed trailers to a free (not unretired-committed)
 *       ring slot; force journal to storage.</li>
 *   <li>Write commit trailer (40..47) and force journal — <b>durability boundary</b>.</li>
 *   <li>Checkpoint primary {@code .jmc} header (sector 0 offset + sector 1 length) and force {@code .jmc}.</li>
 *   <li>Write retire trailer (48..55), force journal, update in-memory table, and only then free old sectors.</li>
 * </ol>
 *
 * <h3>First-Time Companion Journal Creation Durability</h3>
 * <p>The companion journal file is created lazily on the first write so read-only opens never create sidecar files.
 * After writing the initial 240-byte header and forcing the journal channel, a best-effort parent directory
 * {@code FileChannel.force(true)} is attempted on platforms that allow opening directories (e.g., Linux/macOS).
 * <b>Platform limitation:</b> Java cannot portably fsync parent directory entries on Windows (or filesystems that
 * reject directory channel open/force). A sudden power loss immediately after first-time creation may lose the
 * directory entry for the new journal file; however, because the primary {@code .jmc} header is never modified
 * until after a committed journal record is forced, losing a brand-new pre-checkpoint journal leaves the prior
 * committed {@code .jmc} contents intact. Once the journal file exists durably in the directory, all subsequent
 * updates reuse fixed offsets in place without creating, renaming, or deleting directory entries.</p>
 *
 * <h3>Un-journaled External Corruption</h3>
 * <p>When no unretired committed journal record exists for a slot, any out-of-band mismatch between sector 0
 * and sector 1 is still detected and rejected by the V2 {@code JMCR} length and CRC32 checks.</p>
 */
public class RegionFile implements AutoCloseable {
    public static final int CHUNKS_PER_AXIS = 32;
    public static final int TOTAL_CHUNKS = CHUNKS_PER_AXIS * CHUNKS_PER_AXIS; // 1024
    public static final int SECTOR_SIZE = 4096;
    public static final int HEADER_SECTORS = 2; // 8192 bytes (Table of offsets + Table of lengths)

    public static final int CHUNK_ENVELOPE_MAGIC = 0x4A4D4352; // "JMCR"
    public static final byte CHUNK_ENVELOPE_VERSION_V2 = 2;
    public static final int CHUNK_ENVELOPE_HEADER_BYTES = 13; // magic(4) + version(1) + length(4) + crc32(4)
    public static final int MAX_CHUNK_PAYLOAD_BYTES = 16 * 1024 * 1024; // 16 MB safety limit

    // Package-private companion journal layout constants
    static final int JOURNAL_MAGIC = 0x4A4D434A; // "JMCJ"
    static final short JOURNAL_VERSION = 1;
    static final short JOURNAL_SLOT_COUNT = 4;
    static final int JOURNAL_HEADER_BYTES = 16;
    static final int JOURNAL_RECORD_MAGIC = 0x4A524543; // "JREC"
    static final int JOURNAL_RECORD_BODY_BYTES = 40;
    static final int JOURNAL_COMMIT_MAGIC = 0x434F4D54; // "COMT"
    static final int JOURNAL_COMMIT_OFFSET = 40;
    static final int JOURNAL_COMMIT_BYTES = 8;
    static final int JOURNAL_RETIRE_MAGIC = 0x444F4E45; // "DONE"
    static final int JOURNAL_RETIRE_OFFSET = 48;
    static final int JOURNAL_RETIRE_BYTES = 8;
    static final int JOURNAL_SLOT_BYTES = 56;
    static final int JOURNAL_FILE_BYTES = JOURNAL_HEADER_BYTES + (JOURNAL_SLOT_COUNT * JOURNAL_SLOT_BYTES); // 240

    /**
     * Deterministic crash-injection points used exclusively by test code via reflection.
     * Kept package-private to avoid exposing crash simulation in the public production API.
     */
    enum CrashPoint {
        MID_PAYLOAD_WRITE,
        MID_JOURNAL_WRITE,
        AFTER_JOURNAL_PREPARE_BEFORE_COMMIT,
        AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT,
        MID_HEADER_CHECKPOINT,
        AFTER_HEADER_CHECKPOINT_BEFORE_RETIRE,
        MID_JOURNAL_RETIRE
    }

    @FunctionalInterface
    interface CrashHook {
        void onPoint(CrashPoint point) throws IOException;
    }

    private enum JournalHeaderState {
        ABSENT,
        VALID,
        TRUNCATED,
        CORRUPT
    }

    private static final class JournalRecord {
        final int ringSlot;
        final long generation;
        final int slotIndex;
        final int newOffset;
        final int newLength;
        final int oldOffset;
        final int oldLength;
        final boolean committed;
        final boolean retired;

        JournalRecord(int ringSlot, long generation, int slotIndex,
                      int newOffset, int newLength, int oldOffset, int oldLength,
                      boolean committed, boolean retired) {
            this.ringSlot = ringSlot;
            this.generation = generation;
            this.slotIndex = slotIndex;
            this.newOffset = newOffset;
            this.newLength = newLength;
            this.oldOffset = oldOffset;
            this.oldLength = oldLength;
            this.committed = committed;
            this.retired = retired;
        }
    }

    private final File file;
    private final File journalFile;
    private RandomAccessFile raf;
    private RandomAccessFile journalRaf;
    private final int[] sectorOffsets = new int[TOTAL_CHUNKS];
    private final int[] chunkLengths = new int[TOTAL_CHUNKS];
    private final List<Boolean> sectorFreeList = new ArrayList<>();
    private final boolean syncOnWrite;

    // Companion journal ring state
    private long lastJournalGeneration = 0L;
    private final boolean[] ringSlotUnretiredCommitted = new boolean[JOURNAL_SLOT_COUNT];
    private final JournalRecord[] activeUnretiredRecords = new JournalRecord[JOURNAL_SLOT_COUNT];
    private JournalHeaderState journalHeaderState = JournalHeaderState.ABSENT;
    private boolean journalParentDirSynced = false;
    private int recoveredEntryCount = 0;
    private int restoredOldEntryCount = 0;

    private int quarantinedEntryCount = 0;
    private boolean hadTruncatedHeader = false;
    private boolean hadCorruptOrTruncatedJournalHeader = false;

    // Package-private test hook (always null in production)
    private CrashHook crashHook = null;

    public RegionFile(File file) throws IOException {
        this(file, true);
    }

    public RegionFile(File file, boolean syncOnWrite) throws IOException {
        this.file = file;
        this.journalFile = new File(file.getParentFile(), file.getName() + ".journal");
        this.syncOnWrite = syncOnWrite;
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();

        this.raf = new RandomAccessFile(file, "rw");
        long fileLength = raf.length();

        Set<Integer> explicitlyQuarantinedSlots = new HashSet<>();

        if (fileLength < (long) HEADER_SECTORS * SECTOR_SIZE) {
            if (fileLength > 0) {
                hadTruncatedHeader = true;
                System.err.println("[RegionFile] Warning: truncated header (" + fileLength + " bytes) in "
                        + file.getName() + "; reinitializing empty 8 KB header.");
            }
            byte[] emptyHeader = new byte[HEADER_SECTORS * SECTOR_SIZE];
            raf.seek(0);
            raf.write(emptyHeader);
            raf.setLength(emptyHeader.length);
            if (syncOnWrite) {
                raf.getChannel().force(true);
            }
            fileLength = emptyHeader.length;
        } else {
            // Read raw primary header before running journal replay so torn headers can be healed
            raf.seek(0);
            for (int i = 0; i < TOTAL_CHUNKS; i++) {
                sectorOffsets[i] = raf.readInt();
            }
            for (int i = 0; i < TOTAL_CHUNKS; i++) {
                chunkLengths[i] = raf.readInt();
            }
        }

        // Open and replay companion journal if present (lazy creation happens on first write)
        if (journalFile.exists()) {
            try {
                fileLength = openAndRecoverJournal(fileLength, explicitlyQuarantinedSlots);
            } catch (IOException e) {
                closeQuietly(journalRaf);
                journalRaf = null;
                closeQuietly(raf);
                raf = null;
                throw e;
            }
        }

        // Build sector free list and validate/quarantine remaining primary header entries
        rebuildSectorFreeListAndValidate(fileLength, explicitlyQuarantinedSlots);
    }

    private long openAndRecoverJournal(long fileLength, Set<Integer> explicitlyQuarantinedSlots) throws IOException {
        journalRaf = new RandomAccessFile(journalFile, "rw");
        long jLen = journalRaf.length();

        if (jLen < JOURNAL_HEADER_BYTES) {
            journalHeaderState = JournalHeaderState.TRUNCATED;
            hadCorruptOrTruncatedJournalHeader = true;
            System.err.println("[RegionFile] Warning: truncated journal header (" + jLen + " bytes) in "
                    + journalFile.getName() + "; ignoring journal and reinitializing header.");
            initializeJournalFile();
            return fileLength;
        }

        byte[] header = new byte[JOURNAL_HEADER_BYTES];
        journalRaf.seek(0);
        journalRaf.readFully(header);
        ByteBuffer hb = ByteBuffer.wrap(header);
        int magic = hb.getInt();
        short version = hb.getShort();
        short slotCount = hb.getShort();
        hb.getInt(); // reserved
        int expectedHeaderCrc = hb.getInt();
        int actualHeaderCrc = computeCrc32(header, 0, 12);

        if (magic != JOURNAL_MAGIC || actualHeaderCrc != expectedHeaderCrc) {
            journalHeaderState = JournalHeaderState.CORRUPT;
            hadCorruptOrTruncatedJournalHeader = true;
            System.err.println("[RegionFile] Warning: corrupt journal header in "
                    + journalFile.getName() + "; ignoring journal and reinitializing header.");
            initializeJournalFile();
            return fileLength;
        }

        if (version != JOURNAL_VERSION) {
            // Valid magic and CRC32 for an unsupported version: refuse to overwrite or discard it
            throw new IOException("Unsupported region journal version " + version
                    + " in " + journalFile.getName() + " (supported: " + JOURNAL_VERSION + ")");
        }

        if (slotCount != JOURNAL_SLOT_COUNT) {
            journalHeaderState = JournalHeaderState.CORRUPT;
            hadCorruptOrTruncatedJournalHeader = true;
            System.err.println("[RegionFile] Warning: unexpected journal slot count " + slotCount
                    + " in " + journalFile.getName() + "; ignoring journal and reinitializing header.");
            initializeJournalFile();
            return fileLength;
        }

        journalHeaderState = JournalHeaderState.VALID;

        // Scan all complete 56-byte ring slots
        Map<Integer, List<JournalRecord>> unretiredByChunkSlot = new LinkedHashMap<>();
        byte[] slotBuf = new byte[JOURNAL_SLOT_BYTES];
        for (int s = 0; s < JOURNAL_SLOT_COUNT; s++) {
            long slotPos = JOURNAL_HEADER_BYTES + (long) s * JOURNAL_SLOT_BYTES;
            if (slotPos + JOURNAL_SLOT_BYTES > jLen) {
                break; // Truncated trailing slot ignored
            }
            journalRaf.seek(slotPos);
            journalRaf.readFully(slotBuf);

            JournalRecord rec = parseJournalSlot(s, slotBuf);
            if (rec == null) {
                continue;
            }
            if (rec.generation > lastJournalGeneration) {
                lastJournalGeneration = rec.generation;
            }
            if (rec.committed && !rec.retired) {
                ringSlotUnretiredCommitted[s] = true;
                activeUnretiredRecords[s] = rec;
                unretiredByChunkSlot.computeIfAbsent(rec.slotIndex, k -> new ArrayList<>()).add(rec);
            }
        }

        if (unretiredByChunkSlot.isEmpty()) {
            return fileLength;
        }

        // Recover each affected chunk slot using its highest valid committed generation first
        for (Map.Entry<Integer, List<JournalRecord>> entry : unretiredByChunkSlot.entrySet()) {
            int chunkSlot = entry.getKey();
            List<JournalRecord> records = entry.getValue();
            records.sort((a, b) -> Long.compare(b.generation, a.generation)); // descending generation

            boolean recovered = false;
            int winningOffset = 0;
            int winningLength = 0;
            boolean usedOldFallback = false;

            for (JournalRecord rec : records) {
                // 1. Validate new payload strictly (journaled writes are always V2 JMCR framed)
                if (isPayloadValidOnDisk(rec.newOffset, rec.newLength, fileLength, true)) {
                    winningOffset = rec.newOffset;
                    winningLength = rec.newLength;
                    usedOldFallback = false;
                    recovered = true;
                    break;
                }
                // 2. Fallback: validate old payload (allow legacy unframed payloads for old entries)
                if (rec.oldOffset >= HEADER_SECTORS && rec.oldLength > 0
                        && isPayloadValidOnDisk(rec.oldOffset, rec.oldLength, fileLength, false)) {
                    winningOffset = rec.oldOffset;
                    winningLength = rec.oldLength;
                    usedOldFallback = true;
                    recovered = true;
                    break;
                }
            }

            if (recovered) {
                // Checkpoint winning entry into both primary header sectors and force
                writePrimaryHeaderEntry(chunkSlot, winningOffset, winningLength);
                if (syncOnWrite) {
                    raf.getChannel().force(false);
                }
                sectorOffsets[chunkSlot] = winningOffset;
                chunkLengths[chunkSlot] = winningLength;
                if (usedOldFallback) {
                    restoredOldEntryCount++;
                    System.err.println("[RegionFile] Warning: journal recovery restored previous valid entry for slot="
                            + chunkSlot + " in " + file.getName() + " (new payload invalid).");
                } else {
                    recoveredEntryCount++;
                }
            } else {
                // Both new and old payloads are invalid: explicitly quarantine this slot
                writePrimaryHeaderEntry(chunkSlot, 0, 0);
                if (syncOnWrite) {
                    raf.getChannel().force(false);
                }
                sectorOffsets[chunkSlot] = 0;
                chunkLengths[chunkSlot] = 0;
                explicitlyQuarantinedSlots.add(chunkSlot);
                quarantinedEntryCount++;
                System.err.println("[RegionFile] Quarantining slot=" + chunkSlot + " in " + file.getName()
                        + " (both new and old payloads referenced by committed journal record(s) are invalid).");
            }

            // Retire all unretired records for this chunk slot only after primary header is durably updated
            for (JournalRecord rec : records) {
                retireJournalSlot(rec.ringSlot, rec);
            }
        }

        return raf.length();
    }

    private void rebuildSectorFreeListAndValidate(long fileLength, Set<Integer> explicitlyQuarantinedSlots) {
        sectorFreeList.clear();
        long totalSectorsLong = fileLength / SECTOR_SIZE;
        int numSectors = (int) Math.min(totalSectorsLong, Integer.MAX_VALUE);
        for (int i = 0; i < numSectors; i++) {
            sectorFreeList.add(true);
        }
        for (int h = 0; h < HEADER_SECTORS && h < sectorFreeList.size(); h++) {
            sectorFreeList.set(h, false);
        }

        // Validate every primary header entry and mark occupied sectors without allowing overlaps
        for (int i = 0; i < TOTAL_CHUNKS; i++) {
            if (explicitlyQuarantinedSlots.contains(i)) {
                sectorOffsets[i] = 0;
                chunkLengths[i] = 0;
                continue;
            }

            int offset = sectorOffsets[i];
            int len = chunkLengths[i];

            if (offset == 0 && len == 0) {
                continue; // Empty slot
            }

            if (!isValidEntryRange(offset, len, fileLength)) {
                System.err.println("[RegionFile] Quarantining invalid header entry slot=" + i
                        + " offset=" + offset + " len=" + len + " in " + file.getName());
                sectorOffsets[i] = 0;
                chunkLengths[i] = 0;
                quarantinedEntryCount++;
                continue;
            }

            int sectorsNeeded = sectorsForLength(len);
            boolean overlaps = false;
            for (int s = 0; s < sectorsNeeded; s++) {
                int sec = offset + s;
                if (sec >= sectorFreeList.size() || !sectorFreeList.get(sec)) {
                    overlaps = true;
                    break;
                }
            }

            if (overlaps) {
                System.err.println("[RegionFile] Quarantining overlapping header entry slot=" + i
                        + " offset=" + offset + " len=" + len + " in " + file.getName());
                sectorOffsets[i] = 0;
                chunkLengths[i] = 0;
                quarantinedEntryCount++;
                // Keep any in-bounds sectors of this entry occupied so new writes don't clobber them
                for (int s = 0; s < sectorsNeeded && (offset + s) < sectorFreeList.size(); s++) {
                    sectorFreeList.set(offset + s, false);
                }
                continue;
            }

            for (int s = 0; s < sectorsNeeded; s++) {
                sectorFreeList.set(offset + s, false);
            }
        }
    }

    private void ensureJournalOpen() throws IOException {
        if (journalRaf != null) {
            return;
        }
        boolean newlyCreated = !journalFile.exists() || journalFile.length() == 0;
        journalRaf = new RandomAccessFile(journalFile, "rw");
        if (newlyCreated || journalRaf.length() < JOURNAL_FILE_BYTES) {
            initializeJournalFile();
            if (syncOnWrite && newlyCreated) {
                journalParentDirSynced = tryForceParentDirectory(journalFile.getParentFile());
            }
        }
        journalHeaderState = JournalHeaderState.VALID;
    }

    private void initializeJournalFile() throws IOException {
        byte[] empty = new byte[JOURNAL_FILE_BYTES];
        ByteBuffer buf = ByteBuffer.wrap(empty);
        buf.putInt(JOURNAL_MAGIC);
        buf.putShort(JOURNAL_VERSION);
        buf.putShort(JOURNAL_SLOT_COUNT);
        buf.putInt(0); // reserved
        buf.putInt(computeCrc32(empty, 0, 12));

        journalRaf.seek(0);
        journalRaf.write(empty);
        journalRaf.setLength(JOURNAL_FILE_BYTES);
        if (syncOnWrite) {
            journalRaf.getChannel().force(true);
        }

        lastJournalGeneration = 0L;
        Arrays.fill(ringSlotUnretiredCommitted, false);
        Arrays.fill(activeUnretiredRecords, null);
    }

    /**
     * Best-effort parent directory fsync for first-time companion journal creation.
     * Note: Java cannot portably fsync directory entries on Windows, where opening a directory
     * channel typically throws IOException or UnsupportedOperationException.
     */
    private static boolean tryForceParentDirectory(File parentDir) {
        if (parentDir == null) return false;
        try (FileChannel dirChannel = FileChannel.open(parentDir.toPath(), StandardOpenOption.READ)) {
            dirChannel.force(true);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return false;
        }
    }

    private int selectWritableRingSlot(long generation) throws IOException {
        int start = (int) (Math.floorMod(generation, JOURNAL_SLOT_COUNT));
        for (int i = 0; i < JOURNAL_SLOT_COUNT; i++) {
            int candidate = (start + i) % JOURNAL_SLOT_COUNT;
            if (!ringSlotUnretiredCommitted[candidate]) {
                return candidate;
            }
        }
        throw new IOException("Region journal ring buffer is full for " + file.getName()
                + ": refusing to overwrite unretired committed records");
    }

    private static JournalRecord parseJournalSlot(int ringSlot, byte[] slotBuf) {
        if (slotBuf == null || slotBuf.length < JOURNAL_SLOT_BYTES) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(slotBuf);
        int magic = b.getInt();
        if (magic != JOURNAL_RECORD_MAGIC) {
            return null;
        }
        long generation = b.getLong();
        int slotIndex = b.getInt();
        int newOffset = b.getInt();
        int newLength = b.getInt();
        int oldOffset = b.getInt();
        int oldLength = b.getInt();
        int expectedBodyCrc = b.getInt();
        b.getInt(); // reserved

        int actualBodyCrc = computeCrc32(slotBuf, 0, 32);
        if (generation < 1 || slotIndex < 0 || slotIndex >= TOTAL_CHUNKS || actualBodyCrc != expectedBodyCrc) {
            return null;
        }

        int commitMagic = b.getInt();
        int expectedCommitCrc = b.getInt();
        boolean committed = (commitMagic == JOURNAL_COMMIT_MAGIC)
                && (expectedCommitCrc == computeCrc32(slotBuf, 0, JOURNAL_COMMIT_OFFSET + 4));

        int retireMagic = b.getInt();
        int expectedRetireCrc = b.getInt();
        boolean retired = committed
                && (retireMagic == JOURNAL_RETIRE_MAGIC)
                && (expectedRetireCrc == computeCrc32(slotBuf, 0, JOURNAL_RETIRE_OFFSET + 4));

        return new JournalRecord(ringSlot, generation, slotIndex,
                newOffset, newLength, oldOffset, oldLength, committed, retired);
    }

    private static byte[] encodeJournalBody(long generation, int slotIndex,
                                            int newOffset, int newLength,
                                            int oldOffset, int oldLength) {
        byte[] body = new byte[JOURNAL_RECORD_BODY_BYTES];
        ByteBuffer b = ByteBuffer.wrap(body);
        b.putInt(JOURNAL_RECORD_MAGIC);
        b.putLong(generation);
        b.putInt(slotIndex);
        b.putInt(newOffset);
        b.putInt(newLength);
        b.putInt(oldOffset);
        b.putInt(oldLength);
        int bodyCrc = computeCrc32(body, 0, 32);
        b.putInt(bodyCrc);
        b.putInt(0); // reserved
        return body;
    }

    private static byte[] buildCommitTrailer(byte[] bodyBytes) {
        byte[] full = new byte[JOURNAL_COMMIT_OFFSET + 4];
        System.arraycopy(bodyBytes, 0, full, 0, JOURNAL_RECORD_BODY_BYTES);
        ByteBuffer.wrap(full, JOURNAL_COMMIT_OFFSET, 4).putInt(JOURNAL_COMMIT_MAGIC);
        int commitCrc = computeCrc32(full, 0, JOURNAL_COMMIT_OFFSET + 4);

        byte[] trailer = new byte[JOURNAL_COMMIT_BYTES];
        ByteBuffer tb = ByteBuffer.wrap(trailer);
        tb.putInt(JOURNAL_COMMIT_MAGIC);
        tb.putInt(commitCrc);
        return trailer;
    }

    private void retireJournalSlot(int ringSlot, JournalRecord record) throws IOException {
        long slotPos = JOURNAL_HEADER_BYTES + (long) ringSlot * JOURNAL_SLOT_BYTES;
        byte[] prefix = new byte[JOURNAL_RETIRE_OFFSET + 4];
        journalRaf.seek(slotPos);
        journalRaf.readFully(prefix, 0, JOURNAL_RETIRE_OFFSET);
        ByteBuffer.wrap(prefix, JOURNAL_RETIRE_OFFSET, 4).putInt(JOURNAL_RETIRE_MAGIC);
        int retireCrc = computeCrc32(prefix, 0, JOURNAL_RETIRE_OFFSET + 4);

        if (crashHook != null) {
            // Simulate partial retire trailer write (magic written without CRC32)
            journalRaf.seek(slotPos + JOURNAL_RETIRE_OFFSET);
            journalRaf.writeInt(JOURNAL_RETIRE_MAGIC);
            triggerCrash(CrashPoint.MID_JOURNAL_RETIRE);
        }

        byte[] trailer = new byte[JOURNAL_RETIRE_BYTES];
        ByteBuffer tb = ByteBuffer.wrap(trailer);
        tb.putInt(JOURNAL_RETIRE_MAGIC);
        tb.putInt(retireCrc);

        journalRaf.seek(slotPos + JOURNAL_RETIRE_OFFSET);
        journalRaf.write(trailer);
        if (syncOnWrite) {
            journalRaf.getChannel().force(false);
        }
        ringSlotUnretiredCommitted[ringSlot] = false;
        activeUnretiredRecords[ringSlot] = null;
    }

    private void writePrimaryHeaderEntry(int slotIdx, int offset, int length) throws IOException {
        raf.seek((long) slotIdx * 4);
        raf.writeInt(offset);

        triggerCrash(CrashPoint.MID_HEADER_CHECKPOINT);

        raf.seek((long) (TOTAL_CHUNKS + slotIdx) * 4);
        raf.writeInt(length);
    }

    private boolean isPayloadValidOnDisk(int offset, int length, long fileLength, boolean requireV2Envelope) {
        if (!isValidEntryRange(offset, length, fileLength)) {
            return false;
        }
        try {
            long fileOffset = (long) offset * SECTOR_SIZE;
            raf.seek(fileOffset);
            byte[] raw = new byte[length];
            raf.readFully(raw);
            if (requireV2Envelope) {
                if (raw.length < CHUNK_ENVELOPE_HEADER_BYTES) {
                    return false;
                }
                int magic = ByteBuffer.wrap(raw, 0, 4).getInt();
                if (magic != CHUNK_ENVELOPE_MAGIC) {
                    return false;
                }
            }
            unwrapIfFramed(raw, -1, -1, file.getName());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private boolean isSectorReferencedByUnretiredRecord(int sector) {
        for (int s = 0; s < JOURNAL_SLOT_COUNT; s++) {
            JournalRecord rec = activeUnretiredRecords[s];
            if (rec == null || !ringSlotUnretiredCommitted[s]) continue;
            if (sectorInRange(sector, rec.newOffset, rec.newLength)
                    || sectorInRange(sector, rec.oldOffset, rec.oldLength)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sectorInRange(int sector, int startOffset, int byteLength) {
        if (startOffset < HEADER_SECTORS || byteLength <= 0) return false;
        int count = sectorsForLength(byteLength);
        return sector >= startOffset && sector < startOffset + count;
    }

    private static boolean isValidEntryRange(int offset, int length, long fileLength) {
        if (offset < HEADER_SECTORS || length <= 0 || length > MAX_CHUNK_PAYLOAD_BYTES) {
            return false;
        }
        long fileOffset = (long) offset * SECTOR_SIZE;
        if (fileOffset < 0 || fileOffset >= fileLength) {
            return false;
        }
        return length <= (fileLength - fileOffset);
    }

    private static int sectorsForLength(int byteLength) {
        return (int) (((long) byteLength + SECTOR_SIZE - 1) / SECTOR_SIZE);
    }

    private static int getIndex(int localCx, int localCz) {
        return (localCz & 31) * CHUNKS_PER_AXIS + (localCx & 31);
    }

    static int computeCrc32(byte[] data, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, offset, length);
        return (int) crc.getValue();
    }

    private static byte[] wrapV2Envelope(byte[] payload) {
        int crc = computeCrc32(payload, 0, payload.length);
        ByteBuffer buf = ByteBuffer.allocate(CHUNK_ENVELOPE_HEADER_BYTES + payload.length);
        buf.putInt(CHUNK_ENVELOPE_MAGIC);
        buf.put(CHUNK_ENVELOPE_VERSION_V2);
        buf.putInt(payload.length);
        buf.putInt(crc);
        buf.put(payload);
        return buf.array();
    }

    private static byte[] unwrapIfFramed(byte[] raw, int localCx, int localCz, String fileName) throws IOException {
        if (raw.length >= 4) {
            int magic = ByteBuffer.wrap(raw, 0, 4).getInt();
            if (magic == CHUNK_ENVELOPE_MAGIC) {
                if (raw.length < CHUNK_ENVELOPE_HEADER_BYTES) {
                    throw new IOException("Corrupted V2 chunk envelope (truncated header) for ("
                            + localCx + "," + localCz + ") in " + fileName);
                }
                ByteBuffer buf = ByteBuffer.wrap(raw);
                buf.getInt(); // magic
                byte version = buf.get();
                if (version != CHUNK_ENVELOPE_VERSION_V2) {
                    throw new IOException("Unsupported chunk envelope version " + version
                            + " for (" + localCx + "," + localCz + ") in " + fileName);
                }
                int payloadLength = buf.getInt();
                int expectedCrc = buf.getInt();
                if (payloadLength < 0 || payloadLength != raw.length - CHUNK_ENVELOPE_HEADER_BYTES) {
                    throw new IOException("Corrupted V2 chunk envelope (length mismatch: header="
                            + payloadLength + ", actual=" + (raw.length - CHUNK_ENVELOPE_HEADER_BYTES)
                            + ") for (" + localCx + "," + localCz + ") in " + fileName);
                }
                int actualCrc = computeCrc32(raw, CHUNK_ENVELOPE_HEADER_BYTES, payloadLength);
                if (actualCrc != expectedCrc) {
                    throw new IOException("CRC32 mismatch for chunk (" + localCx + "," + localCz
                            + ") in " + fileName + " (expected=0x" + Integer.toHexString(expectedCrc)
                            + ", actual=0x" + Integer.toHexString(actualCrc) + ")");
                }
                byte[] payload = new byte[payloadLength];
                System.arraycopy(raw, CHUNK_ENVELOPE_HEADER_BYTES, payload, 0, payloadLength);
                return payload;
            }
        }
        // Legacy V1 unframed chunk payload (backward compatibility)
        return raw;
    }

    public synchronized boolean hasChunk(int localCx, int localCz) {
        if (raf == null) return false;
        int idx = getIndex(localCx, localCz);
        int offset = sectorOffsets[idx];
        int length = chunkLengths[idx];
        if (offset < HEADER_SECTORS || length <= 0) {
            return false;
        }
        try {
            return isValidEntryRange(offset, length, raf.length());
        } catch (IOException e) {
            return false;
        }
    }

    public synchronized byte[] readChunkData(int localCx, int localCz) throws IOException {
        ensureOpen();
        int idx = getIndex(localCx, localCz);
        int offset = sectorOffsets[idx];
        int length = chunkLengths[idx];

        if (offset < HEADER_SECTORS || length <= 0) {
            return null;
        }

        if (!isValidEntryRange(offset, length, raf.length())) {
            return null; // File truncated / corrupted entry
        }

        long fileOffset = (long) offset * SECTOR_SIZE;
        raf.seek(fileOffset);
        byte[] raw = new byte[length];
        raf.readFully(raw);
        return unwrapIfFramed(raw, localCx, localCz, file.getName());
    }

    public synchronized void writeChunkData(int localCx, int localCz, byte[] data) throws IOException {
        ensureOpen();
        if (data == null || data.length == 0) return;
        if (data.length > MAX_CHUNK_PAYLOAD_BYTES - CHUNK_ENVELOPE_HEADER_BYTES) {
            throw new IOException("Chunk payload exceeds maximum allowed size: " + data.length);
        }

        ensureJournalOpen();

        // Reserve a journal ring slot that does NOT contain an unretired committed record
        long nextGen = lastJournalGeneration + 1;
        int ringSlot = selectWritableRingSlot(nextGen);

        byte[] framed = wrapV2Envelope(data);
        int idx = getIndex(localCx, localCz);
        int oldOffset = sectorOffsets[idx];
        int oldLength = chunkLengths[idx];

        int sectorsNeeded = sectorsForLength(framed.length);

        // 1. Copy-on-write allocation: DO NOT free old sectors yet so a crash mid-write
        //    cannot destroy the previously committed chunk data.
        int targetSector = findFreeSectors(sectorsNeeded);
        int prevFreeListSize = sectorFreeList.size();
        while (sectorFreeList.size() < targetSector + sectorsNeeded) {
            sectorFreeList.add(true);
        }
        for (int s = 0; s < sectorsNeeded; s++) {
            sectorFreeList.set(targetSector + s, false);
        }

        long previousFileLength = raf.length();
        long fileOffset = (long) targetSector * SECTOR_SIZE;
        long paddedEndOffset = fileOffset + (long) sectorsNeeded * SECTOR_SIZE;
        boolean fileExtended = paddedEndOffset > previousFileLength;

        try {
            // 2. Write framed payload + sector zero-padding to the newly allocated sectors
            raf.seek(fileOffset);
            if (crashHook != null) {
                int half = Math.max(1, framed.length / 2);
                raf.write(framed, 0, half);
                triggerCrash(CrashPoint.MID_PAYLOAD_WRITE);
                raf.write(framed, half, framed.length - half);
            } else {
                raf.write(framed);
            }

            int remainder = framed.length % SECTOR_SIZE;
            if (remainder != 0) {
                raf.write(new byte[SECTOR_SIZE - remainder]);
            }

            // Force payload bytes to storage before writing metadata journal record
            if (syncOnWrite) {
                raf.getChannel().force(fileExtended);
            }
        } catch (IOException e) {
            // Roll back sector reservation; leave old committed chunk and header untouched
            rollbackFreeList(targetSector, sectorsNeeded, prevFreeListSize);
            throw e;
        }

        // 3. Write and force immutable journal record body (with zeroed commit & retire trailers)
        long slotPos = JOURNAL_HEADER_BYTES + (long) ringSlot * JOURNAL_SLOT_BYTES;
        byte[] bodyBytes = encodeJournalBody(nextGen, idx, targetSector, framed.length, oldOffset, oldLength);
        try {
            journalRaf.seek(slotPos);
            if (crashHook != null) {
                int halfBody = JOURNAL_RECORD_BODY_BYTES / 2;
                journalRaf.write(bodyBytes, 0, halfBody);
                triggerCrash(CrashPoint.MID_JOURNAL_WRITE);
                journalRaf.write(bodyBytes, halfBody, JOURNAL_RECORD_BODY_BYTES - halfBody);
            } else {
                journalRaf.write(bodyBytes);
            }
            // Explicitly clear commit and retire trailers so stale markers from a prior generation cannot match
            journalRaf.write(new byte[JOURNAL_COMMIT_BYTES + JOURNAL_RETIRE_BYTES]);
            if (syncOnWrite) {
                journalRaf.getChannel().force(false);
            }
            lastJournalGeneration = nextGen;
        } catch (IOException e) {
            rollbackFreeList(targetSector, sectorsNeeded, prevFreeListSize);
            throw e;
        }

        triggerCrash(CrashPoint.AFTER_JOURNAL_PREPARE_BEFORE_COMMIT);

        // 4. Durably commit the journal record (SINGLE DURABILITY BOUNDARY)
        byte[] commitTrailer = buildCommitTrailer(bodyBytes);
        journalRaf.seek(slotPos + JOURNAL_COMMIT_OFFSET);
        journalRaf.write(commitTrailer);
        if (syncOnWrite) {
            journalRaf.getChannel().force(false);
        }

        JournalRecord committedRecord = new JournalRecord(
                ringSlot, nextGen, idx, targetSector, framed.length, oldOffset, oldLength, true, false);
        ringSlotUnretiredCommitted[ringSlot] = true;
        activeUnretiredRecords[ringSlot] = committedRecord;

        triggerCrash(CrashPoint.AFTER_JOURNAL_COMMIT_BEFORE_CHECKPOINT);

        // 5. Checkpoint primary metadata header (.jmc sector 0 = offset, sector 1 = framed length)
        writePrimaryHeaderEntry(idx, targetSector, framed.length);
        if (syncOnWrite) {
            raf.getChannel().force(false);
        }

        triggerCrash(CrashPoint.AFTER_HEADER_CHECKPOINT_BEFORE_RETIRE);

        // 6. Retire the journal record, publish in-memory entry, and only then release old sectors
        retireJournalSlot(ringSlot, committedRecord);

        sectorOffsets[idx] = targetSector;
        chunkLengths[idx] = framed.length;

        if (oldOffset >= HEADER_SECTORS && oldLength > 0) {
            int oldSectors = sectorsForLength(oldLength);
            for (int s = 0; s < oldSectors && (oldOffset + s) < sectorFreeList.size(); s++) {
                int sec = oldOffset + s;
                if (!isSectorReferencedByUnretiredRecord(sec)) {
                    sectorFreeList.set(sec, true);
                }
            }
        }
    }

    private void rollbackFreeList(int targetSector, int sectorsNeeded, int prevFreeListSize) {
        for (int s = 0; s < sectorsNeeded; s++) {
            int sec = targetSector + s;
            if (sec < prevFreeListSize) {
                sectorFreeList.set(sec, true);
            }
        }
        while (sectorFreeList.size() > prevFreeListSize) {
            sectorFreeList.remove(sectorFreeList.size() - 1);
        }
    }

    private void triggerCrash(CrashPoint point) throws IOException {
        CrashHook hook = this.crashHook;
        if (hook != null) {
            hook.onPoint(point);
        }
    }

    // Package-private test accessors (invoked via reflection from com.mcjournal.test)
    synchronized void setCrashHook(CrashHook hook) {
        this.crashHook = hook;
    }

    synchronized boolean hasUnretiredCommittedRecords() {
        for (boolean active : ringSlotUnretiredCommitted) {
            if (active) return true;
        }
        return false;
    }

    synchronized int getUnretiredCommittedRecordCount() {
        int count = 0;
        for (boolean active : ringSlotUnretiredCommitted) {
            if (active) count++;
        }
        return count;
    }

    synchronized long getLastJournalGeneration() {
        return lastJournalGeneration;
    }

    synchronized int getRecoveredEntryCount() {
        return recoveredEntryCount;
    }

    synchronized int getRestoredOldEntryCount() {
        return restoredOldEntryCount;
    }

    synchronized boolean hadCorruptOrTruncatedJournalHeader() {
        return hadCorruptOrTruncatedJournalHeader;
    }

    synchronized boolean isJournalParentDirSynced() {
        return journalParentDirSynced;
    }

    synchronized String getJournalHeaderStateName() {
        return journalHeaderState.name();
    }

    File getJournalFile() {
        return journalFile;
    }

    /**
     * Explicitly forces pending file data and metadata to disk.
     */
    public synchronized void sync() throws IOException {
        ensureOpen();
        raf.getChannel().force(true);
        if (journalRaf != null) {
            journalRaf.getChannel().force(true);
        }
    }

    public synchronized int getQuarantinedEntryCount() {
        return quarantinedEntryCount;
    }

    public synchronized boolean hadTruncatedHeader() {
        return hadTruncatedHeader;
    }

    public synchronized int getTotalSectorCount() {
        return sectorFreeList.size();
    }

    public synchronized int getAllocatedSectorCount() {
        int count = 0;
        for (int i = HEADER_SECTORS; i < sectorFreeList.size(); i++) {
            if (!sectorFreeList.get(i)) {
                count++;
            }
        }
        return count;
    }

    public synchronized int getFreeDataSectorCount() {
        int count = 0;
        for (int i = HEADER_SECTORS; i < sectorFreeList.size(); i++) {
            if (sectorFreeList.get(i)) {
                count++;
            }
        }
        return count;
    }

    public File getFile() {
        return file;
    }

    private void ensureOpen() throws IOException {
        if (raf == null) {
            throw new IOException("RegionFile is closed: " + file.getName());
        }
    }

    private int findFreeSectors(int needed) {
        int consecutive = 0;
        int startSector = -1;

        for (int i = HEADER_SECTORS; i < sectorFreeList.size(); i++) {
            if (sectorFreeList.get(i)) {
                if (consecutive == 0) startSector = i;
                consecutive++;
                if (consecutive >= needed) {
                    return startSector;
                }
            } else {
                consecutive = 0;
            }
        }

        // If no existing gap is large enough, allocate at the end of the file
        return sectorFreeList.size();
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {}
        }
    }

    @Override
    public synchronized void close() throws IOException {
        IOException firstError = null;
        if (journalRaf != null) {
            try {
                journalRaf.close();
            } catch (IOException e) {
                firstError = e;
            } finally {
                journalRaf = null;
            }
        }
        if (raf != null) {
            try {
                raf.close();
            } catch (IOException e) {
                if (firstError == null) firstError = e;
            } finally {
                raf = null;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }
}
