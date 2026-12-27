package com.mcjournal;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manages pending chunk mesh GPU uploads and unloads with explicit budgeting
 * (max uploads per frame and max bytes per frame) to prevent framerate hitching.
 *
 * <p>Coalescing and lifecycle guarantees (E2):
 * <ul>
 *   <li>Upload entries are deduplicated per {@link ChunkPos} in O(1); re-queuing updates the
 *       recorded byte size in-place while preserving the entry's FIFO queue slot.</li>
 *   <li>Each queued upload carries a monotonic generation token so superseded ghost queue entries
 *       left behind by {@link #queueUnload(ChunkPos)} can never prematurely pop or reorder a
 *       reloaded chunk's upload.</li>
 *   <li>Unload entries are deduplicated per {@link ChunkPos} in O(1).</li>
 *   <li>{@link #queueUnload(ChunkPos)} immediately cancels any superseded pending upload for
 *       that position so unloaded chunks never incur unnecessary GPU uploads.</li>
 * </ul>
 */
public class ChunkUploadQueue {
    public static final int DEFAULT_MAX_UPLOADS_PER_FRAME = 8;
    public static final int DEFAULT_MAX_BYTES_PER_FRAME = 4 * 1024 * 1024; // 4 MB per frame

    private final int maxUploadsPerFrame;
    private final int maxBytesPerFrame;

    private record QueuedUpload(ChunkPos pos, long token) {}
    private record StoredUpload(UploadTask task, long token) {}

    private final AtomicLong nextUploadToken = new AtomicLong(0L);
    private final ConcurrentLinkedQueue<QueuedUpload> pendingUploadOrder = new ConcurrentLinkedQueue<>();
    private final ConcurrentMap<ChunkPos, StoredUpload> pendingUploadsByPos = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<ChunkPos> pendingMeshUnloads = new ConcurrentLinkedQueue<>();
    private final Set<ChunkPos> pendingUnloadPositions = ConcurrentHashMap.newKeySet();

    public record UploadTask(ChunkPos pos, int byteSize) {}

    public ChunkUploadQueue() {
        this(DEFAULT_MAX_UPLOADS_PER_FRAME, DEFAULT_MAX_BYTES_PER_FRAME);
    }

    public ChunkUploadQueue(int maxUploadsPerFrame, int maxBytesPerFrame) {
        this.maxUploadsPerFrame = maxUploadsPerFrame;
        this.maxBytesPerFrame = maxBytesPerFrame;
    }

    public void queueUpload(ChunkPos pos) {
        queueUpload(pos, 0);
    }

    public void queueUpload(ChunkPos pos, int byteSize) {
        if (pos == null) return;
        final UploadTask newTask = new UploadTask(pos, Math.max(0, byteSize));
        final boolean[] needEnqueue = {false};
        final long[] newToken = {0L};
        pendingUploadsByPos.compute(pos, (p, existing) -> {
            if (existing != null) {
                needEnqueue[0] = false;
                return new StoredUpload(newTask, existing.token());
            }
            long tok = nextUploadToken.incrementAndGet();
            needEnqueue[0] = true;
            newToken[0] = tok;
            return new StoredUpload(newTask, tok);
        });
        if (needEnqueue[0]) {
            pendingUploadOrder.offer(new QueuedUpload(pos, newToken[0]));
        }
    }

    public void queueUnload(ChunkPos pos) {
        if (pos == null) return;
        // Cancel any superseded pending upload immediately (O(1); old token skipped cleanly on poll).
        pendingUploadsByPos.remove(pos);
        if (pendingUnloadPositions.add(pos)) {
            pendingMeshUnloads.offer(pos);
        }
    }

    public UploadTask pollUploadTask() {
        while (true) {
            QueuedUpload queued = pendingUploadOrder.poll();
            if (queued == null) {
                return null;
            }
            final UploadTask[] taken = {null};
            pendingUploadsByPos.computeIfPresent(queued.pos(), (p, stored) -> {
                if (stored.token() != queued.token()) {
                    return stored; // Old cancelled ghost token — keep newer reloaded upload intact
                }
                taken[0] = stored.task();
                return null;
            });
            if (taken[0] != null) {
                return taken[0];
            }
        }
    }

    public ChunkPos pollUpload() {
        UploadTask task = pollUploadTask();
        return task != null ? task.pos() : null;
    }

    public ChunkPos pollUnload() {
        ChunkPos pos = pendingMeshUnloads.poll();
        if (pos != null) {
            pendingUnloadPositions.remove(pos);
        }
        return pos;
    }

    public int getMaxUploadsPerFrame() {
        return maxUploadsPerFrame;
    }

    public int getMaxBytesPerFrame() {
        return maxBytesPerFrame;
    }

    public boolean hasPendingUploads() {
        return !pendingUploadsByPos.isEmpty();
    }

    public boolean hasPendingUnloads() {
        return !pendingUnloadPositions.isEmpty();
    }

    public int getPendingUploadCount() {
        return pendingUploadsByPos.size();
    }

    public int getPendingUnloadCount() {
        return pendingUnloadPositions.size();
    }

    public void clear() {
        pendingUploadsByPos.clear();
        pendingUploadOrder.clear();
        pendingUnloadPositions.clear();
        pendingMeshUnloads.clear();
    }
}
