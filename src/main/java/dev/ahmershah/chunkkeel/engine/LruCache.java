package dev.ahmershah.chunkkeel.engine;

import java.util.HashMap;
import java.util.Map;

public final class LruCache<K, V> implements MetadataCache<K, V> {
    private final int capacity;
    private final Map<K, Entry> index = new HashMap<>();
    private Entry newest;
    private Entry oldest;
    private long hits;
    private long misses;

    public LruCache(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Capacity must be positive");
        this.capacity = capacity;
    }

    @Override public synchronized V get(K key) {
        Entry entry = index.get(key);
        if (entry == null) { misses++; return null; }
        hits++;
        unlink(entry);
        prepend(entry);
        return entry.value;
    }

    @Override public synchronized void put(K key, V value) {
        remove(key);
        Entry entry = new Entry(key, value);
        index.put(key, entry);
        prepend(entry);
        if (index.size() > capacity) remove(oldest.key);
    }

    @Override public synchronized void remove(K key) {
        Entry entry = index.remove(key);
        if (entry != null) unlink(entry);
    }

    @Override public synchronized long hits() { return hits; }
    @Override public synchronized long misses() { return misses; }

    private void prepend(Entry entry) {
        entry.previous = null;
        entry.next = newest;
        if (newest != null) newest.previous = entry;
        newest = entry;
        if (oldest == null) oldest = entry;
    }

    private void unlink(Entry entry) {
        if (entry.previous == null) newest = entry.next;
        else entry.previous.next = entry.next;
        if (entry.next == null) oldest = entry.previous;
        else entry.next.previous = entry.previous;
    }

    private final class Entry {
        final K key;
        final V value;
        Entry previous;
        Entry next;

        Entry(K key, V value) { this.key = key; this.value = value; }
    }
}
