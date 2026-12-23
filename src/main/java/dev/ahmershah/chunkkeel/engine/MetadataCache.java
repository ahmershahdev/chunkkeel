package dev.ahmershah.chunkkeel.engine;

interface MetadataCache<K, V> {
    V get(K key);
    void put(K key, V value);
    void remove(K key);
    long hits();
    long misses();
}
