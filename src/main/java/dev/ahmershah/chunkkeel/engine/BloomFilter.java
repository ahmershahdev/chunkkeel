package dev.ahmershah.chunkkeel.engine;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;

/** Add-only membership hint. A positive result must still be checked against the full index. */
public final class BloomFilter {
    private final int bitCount;
    private final int probes;
    private final BitSet bits;

    public BloomFilter(int bitCount, int probes) {
        if (bitCount < 64 || probes < 1 || probes > 16) throw new IllegalArgumentException("Invalid Bloom filter dimensions");
        this.bitCount = bitCount;
        this.probes = probes;
        this.bits = new BitSet(bitCount);
    }

    public void add(String key) {
        var hash = hash(key);
        long first = hash.getLong();
        long stride = hash.getLong() | 1L;
        for (int i = 0; i < probes; i++) bits.set(position(first + i * stride));
    }

    public boolean mightContain(String key) {
        var hash = hash(key);
        long first = hash.getLong();
        long stride = hash.getLong() | 1L;
        for (int i = 0; i < probes; i++) if (!bits.get(position(first + i * stride))) return false;
        return true;
    }

    private ByteBuffer hash(String key) { return ByteBuffer.wrap(Content.digest().digest(key.getBytes(StandardCharsets.UTF_8))); }
    private int position(long hash) { return (int) Long.remainderUnsigned(hash, bitCount); }
}
