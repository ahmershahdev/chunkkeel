package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class AlgorithmsTest {
    @Test
    void bPlusTreeMatchesOrderedReferenceAfterSplitsAndReplacements() {
        var index = new BPlusTree<Integer, String>(5);
        var oracle = new TreeMap<Integer, String>();
        var random = new Random(421);
        for (int i = 0; i < 2_000; i++) {
            int key = random.nextInt(600);
            String value = "value-" + i;
            oracle.put(key, value);
            index.put(key, value);
        }
        for (int key = -1; key <= 600; key++) assertEquals(oracle.get(key), index.get(key));
        for (int start = 0; start < 600; start += 11) {
            int end = start + 83;
            assertEquals(List.copyOf(oracle.subMap(start, true, end, false).entrySet()), index.range(start, end));
        }
        assertTrue(index.range(900, 950).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new BPlusTree<>(2));
    }

    @Test
    void hashRingIsDeterministicAndUsesDistinctNodes() {
        var ring = new HashRing(List.of("a", "b", "c"), 64);
        var reordered = new HashRing(List.of("c", "a", "b"), 64);
        var expanded = new HashRing(List.of("a", "b", "c", "d"), 64);
        int moved = 0;
        for (int i = 0; i < 1_000; i++) {
            String id = "object-" + i;
            assertEquals(ring.place(id, 2), reordered.place(id, 2));
            assertEquals(2, ring.place(id, 2).stream().distinct().count());
            var before = ring.place(id, 1);
            var after = expanded.place(id, 1);
            if (!before.equals(after)) {
                assertEquals(List.of("d"), after);
                moved++;
            }
        }
        assertTrue(moved > 100 && moved < 450);
        assertEquals(List.of("a"), new HashRing(List.of("a"), 4).place("x", 2));
        assertTrue(new HashRing(List.of(), 4).place("x", 2).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ring.place("x", 0));
        var single = new HashRing(List.of("a", "b", "c"), 1);
        var expected = new TreeMap<String, String>();
        for (String node : List.of("a", "b", "c")) expected.put(Content.hash((node + ":0").getBytes(StandardCharsets.UTF_8)), node);
        for (int i = 0; i < 200; i++) {
            String key = "entry-" + i;
            String position = Content.hash(key.getBytes(StandardCharsets.UTF_8));
            var next = expected.ceilingEntry(position);
            assertEquals(List.of(next == null ? expected.firstEntry().getValue() : next.getValue()), single.place(key, 1));
        }
    }

    @Test
    void lruEvictsOldestAndInvalidatesUpdatedEntries() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        assertEquals(1, cache.get("a"));
        cache.put("c", 3);
        assertNull(cache.get("b"));
        cache.put("a", 4);
        assertEquals(4, cache.get("a"));
        cache.remove("a");
        cache.remove("missing");
        assertNull(cache.get("a"));
        assertEquals(3, cache.get("c"));
        assertThrows(IllegalArgumentException.class, () -> new LruCache<>(0));
    }

    @Test
    void hashesAndMerkleRootsAreStableAndNamespaceScoped() {
        byte[] bytes = "abc".getBytes(StandardCharsets.UTF_8);
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Content.hash(bytes));
        String first = Content.chunkId("alpha", bytes);
        String second = Content.chunkId("beta", bytes);
        assertNotEquals(first, second);
        assertEquals(first, Content.merkleRoot(List.of(first)));
        assertNotEquals(Content.merkleRoot(List.of(first, second)), Content.merkleRoot(List.of(second, first)));
        assertEquals(Content.merkleRoot(List.of(first, second, first)), Content.merkleRoot(List.of(first, second, first, first)));
        assertEquals(Content.hash(new byte[0]), Content.merkleRoot(List.of()));
        assertFalse(Content.validId("../a"));
    }
}
