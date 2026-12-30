package com.mcjournal.world.terrain;

import java.util.Arrays;

/**
 * Package-private primitive open-addressing collections with SplitMix64 hashing and
 * {@code int[]} epoch-stamped occupancy tracking (zero sentinel ambiguity: supports
 * {@code 0L}, {@code Long.MIN_VALUE}, {@code Long.MAX_VALUE}, negative coordinates, and
 * {@code Integer.MIN_VALUE} values without collisions on diagonal {@code wx ^ wz}).
 *
 * <p>Strictly construction-local inside {@link HydrologyPass4Builder}; never retained on
 * {@link WorldHydrologyField}. Callers MUST NOT depend on hash iteration order.</p>
 */
final class LongPrimCollections {

    private LongPrimCollections() {}

    static int mixSlot(long k, int mask) {
        long h = k;
        h ^= h >>> 30;
        h *= 0xbf58476d1ce4e5b9L;
        h ^= h >>> 27;
        h *= 0x94d049bb133111ebL;
        h ^= h >>> 31;
        return ((int) h) & mask;
    }

    static double dist(double dx, double dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static int tableCap(int expectedSize) {
        int minCap = Math.max(16, (int) Math.ceil(expectedSize / 0.65) + 1);
        int cap = Integer.highestOneBit(minCap - 1) << 1;
        return Math.max(16, cap);
    }

    static final class LongList {
        private long[] data;
        private int size;

        LongList() { this(16); }
        LongList(int initialCap) { this.data = new long[Math.max(4, initialCap)]; }

        void add(long v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length << 1);
            }
            data[size++] = v;
        }

        long get(int i) { return data[i]; }
        int size() { return size; }
        boolean isEmpty() { return size == 0; }
        void truncate(int newSize) { if (newSize < size) size = newSize; }
        void clear() { size = 0; }
    }

    static final class IntList {
        private int[] data;
        private int size;

        IntList() { this(16); }
        IntList(int initialCap) { this.data = new int[Math.max(4, initialCap)]; }

        void add(int v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length << 1);
            }
            data[size++] = v;
        }

        int get(int i) { return data[i]; }
        int size() { return size; }
        void clear() { size = 0; }
    }

    static final class LongSet {
        long[] keys;
        int[] stamp;
        int epoch = 1;
        int mask;
        int size;
        int threshold;

        LongSet() { this(32); }

        LongSet(int expected) {
            int cap = tableCap(expected);
            this.keys = new long[cap];
            this.stamp = new int[cap];
            this.mask = cap - 1;
            this.threshold = (int) (cap * 0.65);
        }

        void clear() {
            size = 0;
            if (epoch == Integer.MAX_VALUE) {
                Arrays.fill(stamp, 0);
                epoch = 1;
            } else {
                epoch++;
            }
        }

        int size() { return size; }
        boolean isEmpty() { return size == 0; }

        boolean contains(long k) {
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return true;
                slot = (slot + 1) & mask;
            }
            return false;
        }

        boolean add(long k) {
            if (size >= threshold) rehash(keys.length << 1);
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return false;
                slot = (slot + 1) & mask;
            }
            keys[slot] = k;
            stamp[slot] = ep;
            size++;
            return true;
        }

        private void rehash(int newCap) {
            long[] oldKeys = keys;
            int[] oldStamp = stamp;
            int oldEp = epoch;
            keys = new long[newCap];
            stamp = new int[newCap];
            mask = newCap - 1;
            threshold = (int) (newCap * 0.65);
            epoch = 1;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStamp[i] != oldEp) continue;
                long k = oldKeys[i];
                int slot = mixSlot(k, mask);
                while (stamp[slot] == 1) slot = (slot + 1) & mask;
                keys[slot] = k;
                stamp[slot] = 1;
            }
        }
    }

    static final class LongIntMap {
        long[] keys;
        int[] vals;
        int[] stamp;
        int epoch = 1;
        int mask;
        int size;
        int threshold;

        LongIntMap() { this(32); }

        LongIntMap(int expected) {
            int cap = tableCap(expected);
            this.keys = new long[cap];
            this.vals = new int[cap];
            this.stamp = new int[cap];
            this.mask = cap - 1;
            this.threshold = (int) (cap * 0.65);
        }

        void clear() {
            size = 0;
            if (epoch == Integer.MAX_VALUE) {
                Arrays.fill(stamp, 0);
                epoch = 1;
            } else {
                epoch++;
            }
        }

        int size() { return size; }
        boolean isEmpty() { return size == 0; }

        boolean containsKey(long k) {
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return true;
                slot = (slot + 1) & mask;
            }
            return false;
        }

        int getOrDefault(long k, int missing) {
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return vals[slot];
                slot = (slot + 1) & mask;
            }
            return missing;
        }

        void put(long k, int v) {
            if (size >= threshold) rehash(keys.length << 1);
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) {
                    vals[slot] = v;
                    return;
                }
                slot = (slot + 1) & mask;
            }
            keys[slot] = k;
            vals[slot] = v;
            stamp[slot] = ep;
            size++;
        }

        void retainOnly(LongSet keep) {
            if (size == 0) return;
            long[] oldKeys = keys;
            int[] oldVals = vals;
            int[] oldStamp = stamp;
            int oldEp = epoch;
            int cap = oldKeys.length;
            keys = new long[cap];
            vals = new int[cap];
            stamp = new int[cap];
            epoch = 1;
            size = 0;
            for (int i = 0; i < cap; i++) {
                if (oldStamp[i] != oldEp) continue;
                long k = oldKeys[i];
                if (!keep.contains(k)) continue;
                int slot = mixSlot(k, mask);
                while (stamp[slot] == 1) slot = (slot + 1) & mask;
                keys[slot] = k;
                vals[slot] = oldVals[i];
                stamp[slot] = 1;
                size++;
            }
        }

        private void rehash(int newCap) {
            long[] oldKeys = keys;
            int[] oldVals = vals;
            int[] oldStamp = stamp;
            int oldEp = epoch;
            keys = new long[newCap];
            vals = new int[newCap];
            stamp = new int[newCap];
            mask = newCap - 1;
            threshold = (int) (newCap * 0.65);
            epoch = 1;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStamp[i] != oldEp) continue;
                long k = oldKeys[i];
                int slot = mixSlot(k, mask);
                while (stamp[slot] == 1) slot = (slot + 1) & mask;
                keys[slot] = k;
                vals[slot] = oldVals[i];
                stamp[slot] = 1;
            }
        }
    }

    static final class LongObjMap<V> {
        long[] keys;
        Object[] vals;
        int[] stamp;
        int epoch = 1;
        int mask;
        int size;
        int threshold;

        LongObjMap() { this(32); }

        LongObjMap(int expected) {
            int cap = tableCap(expected);
            this.keys = new long[cap];
            this.vals = new Object[cap];
            this.stamp = new int[cap];
            this.mask = cap - 1;
            this.threshold = (int) (cap * 0.65);
        }

        void clear() {
            size = 0;
            if (epoch == Integer.MAX_VALUE) {
                Arrays.fill(stamp, 0);
                Arrays.fill(vals, null);
                epoch = 1;
            } else {
                epoch++;
            }
        }

        int size() { return size; }
        boolean isEmpty() { return size == 0; }

        boolean containsKey(long k) {
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return true;
                slot = (slot + 1) & mask;
            }
            return false;
        }

        @SuppressWarnings("unchecked")
        V get(long k) {
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) return (V) vals[slot];
                slot = (slot + 1) & mask;
            }
            return null;
        }

        void put(long k, V v) {
            if (size >= threshold) rehash(keys.length << 1);
            int slot = mixSlot(k, mask);
            int ep = epoch;
            while (stamp[slot] == ep) {
                if (keys[slot] == k) {
                    vals[slot] = v;
                    return;
                }
                slot = (slot + 1) & mask;
            }
            keys[slot] = k;
            vals[slot] = v;
            stamp[slot] = ep;
            size++;
        }

        @SuppressWarnings("unchecked")
        void putAll(LongObjMap<V> src) {
            int sep = src.epoch;
            for (int i = 0; i < src.keys.length; i++) {
                if (src.stamp[i] == sep) {
                    put(src.keys[i], (V) src.vals[i]);
                }
            }
        }

        private void rehash(int newCap) {
            long[] oldKeys = keys;
            Object[] oldVals = vals;
            int[] oldStamp = stamp;
            int oldEp = epoch;
            keys = new long[newCap];
            vals = new Object[newCap];
            stamp = new int[newCap];
            mask = newCap - 1;
            threshold = (int) (newCap * 0.65);
            epoch = 1;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStamp[i] != oldEp) continue;
                long k = oldKeys[i];
                int slot = mixSlot(k, mask);
                while (stamp[slot] == 1) slot = (slot + 1) & mask;
                keys[slot] = k;
                vals[slot] = oldVals[i];
                stamp[slot] = 1;
            }
        }
    }
}
