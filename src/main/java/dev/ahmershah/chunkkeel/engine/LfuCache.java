package dev.ahmershah.chunkkeel.engine;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** Least-frequency eviction, with least-recently-used tie breaking. */
public final class LfuCache<K, V> implements MetadataCache<K, V> {
    private final int capacity;
    private final Map<K, Entry> entries = new HashMap<>();
    private Bucket first;
    private long hits;
    private long misses;

    public LfuCache(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Capacity must be positive");
        this.capacity = capacity;
    }

    @Override
    public synchronized V get(K key) {
        Entry entry = entries.get(key);
        if (entry == null) { misses++; return null; }
        hits++;
        Bucket previous = entry.bucket;
        long frequency = Math.incrementExact(previous.frequency);
        Bucket next = previous.next;
        if (next == null || next.frequency != frequency) {
            next = new Bucket(frequency);
            insertAfter(previous, next);
        }
        previous.keys.remove(key);
        next.keys.add(key);
        entry.bucket = next;
        if (previous.keys.isEmpty()) unlink(previous);
        return entry.value;
    }

    @Override
    public synchronized void put(K key, V value) {
        remove(key);
        if (entries.size() == capacity) remove(first.keys.iterator().next());
        if (first == null || first.frequency != 1) insertAfter(null, new Bucket(1));
        first.keys.add(key);
        entries.put(key, new Entry(value, first));
    }

    @Override
    public synchronized void remove(K key) {
        Entry entry = entries.remove(key);
        if (entry == null) return;
        entry.bucket.keys.remove(key);
        if (entry.bucket.keys.isEmpty()) unlink(entry.bucket);
    }

    @Override public synchronized long hits() { return hits; }
    @Override public synchronized long misses() { return misses; }

    private void insertAfter(Bucket previous, Bucket bucket) {
        bucket.previous = previous;
        bucket.next = previous == null ? first : previous.next;
        if (bucket.next != null) bucket.next.previous = bucket;
        if (previous == null) first = bucket;
        else previous.next = bucket;
    }

    private void unlink(Bucket bucket) {
        if (bucket.previous == null) first = bucket.next;
        else bucket.previous.next = bucket.next;
        if (bucket.next != null) bucket.next.previous = bucket.previous;
    }

    private final class Entry {
        final V value;
        Bucket bucket;

        Entry(V value, Bucket bucket) { this.value = value; this.bucket = bucket; }
    }

    private final class Bucket {
        final long frequency;
        final LinkedHashSet<K> keys = new LinkedHashSet<>();
        Bucket previous;
        Bucket next;

        Bucket(long frequency) { this.frequency = frequency; }
    }
}
