package com.mcjournal;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * High-performance 32x32 Chunk Region File Manager (.jmc).
 * Stores up to 1024 compressed chunks in a single random-access region file with 4 KB sector allocation.
 *
 * Durability & format guarantees:
 * - Preserves the legacy 2-sector (8 KB) offset/length header table for backward compatibility.
 * - New chunk writes are wrapped in a versioned V2 envelope ("JMCR", version=2, length, CRC32, payload).
 *   Legacy unframed payloads (no "JMCR" magic) remain readable without migration.
 * - Copy-on-write sector allocation: old sectors are NOT freed until the new payload is written,
 *   forced to storage, and the header entries are updated, preventing mid-write loss of prior data.
 * - Opening an existing file validates header bounds, rejects implausible lengths, and quarantines
 *   overlapping sector claims in memory so subsequent writes cannot clobber valid chunks.
 *
 * Limitation: sectorOffsets (sector 0) and chunkLengths (sector 1) reside in separate 4 KB sectors,
 * so a power loss between those two writes can leave a mismatched pair. The V2 envelope length check
 * and CRC32 detect that mismatch on read rather than silently returning corrupted chunk data.
 * CRC32 detects corruption; write ordering and copy-on-write allocation reduce crash-loss windows.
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

    private final File file;
    private RandomAccessFile raf;
    private final int[] sectorOffsets = new int[TOTAL_CHUNKS];
    private final int[] chunkLengths = new int[TOTAL_CHUNKS];
    private final List<Boolean> sectorFreeList = new ArrayList<>();
    private final boolean syncOnWrite;

    private int quarantinedEntryCount = 0;
    private boolean hadTruncatedHeader = false;

    public RegionFile(File file) throws IOException {
        this(file, true);
    }

    public RegionFile(File file, boolean syncOnWrite) throws IOException {
        this.file = file;
        this.syncOnWrite = syncOnWrite;
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();

        this.raf = new RandomAccessFile(file, "rw");
        long fileLength = raf.length();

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
            sectorFreeList.add(false); // Header sector 0
            sectorFreeList.add(false); // Header sector 1
        } else {
            // Read existing header
            raf.seek(0);
            for (int i = 0; i < TOTAL_CHUNKS; i++) {
                sectorOffsets[i] = raf.readInt();
            }
            for (int i = 0; i < TOTAL_CHUNKS; i++) {
                chunkLengths[i] = raf.readInt();
            }

            // Build sector free list based on complete sectors in file
            long totalSectorsLong = fileLength / SECTOR_SIZE;
            int numSectors = (int) Math.min(totalSectorsLong, Integer.MAX_VALUE);
            for (int i = 0; i < numSectors; i++) {
                sectorFreeList.add(true);
            }
            if (sectorFreeList.size() >= HEADER_SECTORS) {
                sectorFreeList.set(0, false);
                sectorFreeList.set(1, false);
            }

            // Validate every header entry and mark occupied sectors without allowing overlaps
            for (int i = 0; i < TOTAL_CHUNKS; i++) {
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
                    // Still mark any in-bounds sectors of this entry as occupied so new writes don't clobber them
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

    private static int computeCrc32(byte[] data, int offset, int length) {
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
            raf.write(framed);

            int remainder = framed.length % SECTOR_SIZE;
            if (remainder != 0) {
                raf.write(new byte[SECTOR_SIZE - remainder]);
            }

            // Ensure payload bytes reach storage before updating header pointers
            if (syncOnWrite) {
                raf.getChannel().force(fileExtended);
            }
        } catch (IOException e) {
            // Roll back sector reservation; leave old committed chunk and header untouched
            for (int s = 0; s < sectorsNeeded; s++) {
                int sec = targetSector + s;
                if (sec < prevFreeListSize) {
                    sectorFreeList.set(sec, true);
                }
            }
            while (sectorFreeList.size() > prevFreeListSize) {
                sectorFreeList.remove(sectorFreeList.size() - 1);
            }
            throw e;
        }

        // 3. Commit header entries (sector 0 = offset, sector 1 = framed length)
        try {
            raf.seek((long) idx * 4);
            raf.writeInt(targetSector);

            raf.seek((long) (TOTAL_CHUNKS + idx) * 4);
            raf.writeInt(framed.length);

            if (syncOnWrite) {
                raf.getChannel().force(false);
            }
        } catch (IOException e) {
            // Header commit may be partial; keep old/new sectors marked occupied so neither is overwritten
            throw e;
        }

        // 4. Only after header commit succeeds: publish in-memory entry and release old sectors for reuse
        sectorOffsets[idx] = targetSector;
        chunkLengths[idx] = framed.length;

        if (oldOffset >= HEADER_SECTORS && oldLength > 0) {
            int oldSectors = sectorsForLength(oldLength);
            for (int s = 0; s < oldSectors && (oldOffset + s) < sectorFreeList.size(); s++) {
                sectorFreeList.set(oldOffset + s, true);
            }
        }
    }

    /**
     * Explicitly forces pending file data and metadata to disk.
     */
    public synchronized void sync() throws IOException {
        ensureOpen();
        raf.getChannel().force(true);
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

    @Override
    public synchronized void close() throws IOException {
        if (raf != null) {
            try {
                raf.close();
            } finally {
                raf = null;
            }
        }
    }
}
