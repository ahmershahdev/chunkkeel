package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PersistentAlgorithmsTest {
    @TempDir Path root;

    @Test
    void pageTreeMatchesOrderedOracleAcrossInsertDeleteMergeAndReload() {
        for (int fanout : List.of(3, 4, 5, 8, 32)) {
            var tree = new BPlusTree<Integer, Integer>(fanout);
            var reference = new TreeMap<Integer, Integer>();
            var random = new Random(721 + fanout);
            for (int i = 0; i < 4_000; i++) {
                int key = random.nextInt(500);
                if (random.nextBoolean()) {
                    tree.put(key, i);
                    reference.put(key, i);
                } else assertEquals(reference.remove(key) != null, tree.remove(key));
                assertEquals(reference.size(), tree.size());
                if (i % 31 == 0) {
                    tree = BPlusTree.restore(fanout, tree.pages());
                    assertEquals(reference.size(), tree.size());
                    assertEquals(List.copyOf(reference.entrySet()), tree.range(0, 500));
                    assertEquals(reference.get(key), tree.get(key));
                }
            }
            for (int key : List.copyOf(reference.keySet())) assertTrue(tree.remove(key));
            assertEquals(0, tree.size());
            assertEquals(1, tree.pages().size());
            assertFalse(tree.remove(10));
        }
    }

    @Test
    void malformedPageGraphsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.<Integer, String>restore(4, List.of()));
        var leaf = new BPlusTree.Page<>(true, List.of(1, 2), List.of("a", "b"), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(leaf, leaf)));
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(new BPlusTree.Page<>(true, List.of(2, 1), List.of("b", "a"), List.of(), -1))));
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(new BPlusTree.Page<>(true, List.of(1), List.of("a"), List.of(), 9))));
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(new BPlusTree.Page<>(true, List.of(1), List.of("a"), List.of(), 0))));
        var parent = new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(1, 2), -1);
        var left = new BPlusTree.Page<>(true, List.of(1, 2), List.of("a", "b"), List.of(), 2);
        var right = new BPlusTree.Page<>(true, List.of(3, 4), List.of("c", "d"), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(parent, left, right)));
        var tooFull = new BPlusTree.Page<>(true, List.of(1, 2, 3, 4), List.of("a", "b", "c", "d"), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(tooFull)));
        var duplicate = new BPlusTree.Page<>(true, List.of(1, 1), List.of("a", "a"), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(duplicate)));
        var overlap = new BPlusTree.Page<>(true, List.of(2, 3), List.of("b", "c"), List.of(), -1);
        var overlapParent = new BPlusTree.Page<Integer, String>(false, List.of(2), List.of(), List.of(1, 2), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(overlapParent, left, overlap)));
        var invalidChild = new BPlusTree.Page<Integer, String>(false, List.of(2), List.of(), List.of(-1, 2), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(invalidChild, left, overlap)));
        var pastLast = new BPlusTree.Page<Integer, String>(false, List.of(2), List.of(), List.of(1, 3), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(pastLast, left, overlap)));
        var cyclic = new BPlusTree.Page<Integer, String>(false, List.of(2), List.of(), List.of(0, 1), -1);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(cyclic, overlap))).getMessage().contains("topology"));
        var shallow = new BPlusTree.Page<>(true, List.of(0, 1), List.of("z", "a"), List.of(), 3);
        var deepParent = new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(3, 4), -1);
        var deepLeft = new BPlusTree.Page<>(true, List.of(2, 3), List.of("b", "c"), List.of(), 4);
        var deepRight = new BPlusTree.Page<>(true, List.of(4, 5), List.of("d", "e"), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(overlapParent, shallow, deepParent, deepLeft, deepRight)));
        var reverseUneven = new BPlusTree.Page<Integer, String>(false, List.of(6), List.of(), List.of(1, 2), -1);
        var nested = new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(3, 4), -1);
        var tail = new BPlusTree.Page<>(true, List.of(6, 7), List.of("f", "g"), List.of(), -1);
        var linkedRight = new BPlusTree.Page<>(true, List.of(4, 5), List.of("d", "e"), List.of(), 2);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(reverseUneven, nested, tail, deepLeft, linkedRight)));
        var emptyChild = new BPlusTree.Page<Integer, String>(true, List.of(), List.of(), List.of(), 2);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(parent, emptyChild, right)));
        var repeatedChild = new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(1, 1), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(repeatedChild, new BPlusTree.Page<>(true, List.of(1, 2), List.of("a", "b"), List.of(), -1))));
        var leafWithChild = new BPlusTree.Page<>(true, List.of(1), List.of("a"), List.of(1), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(leafWithChild, right)));
        var leafWithoutValue = new BPlusTree.Page<Integer, String>(true, List.of(1), List.of(), List.of(), -1);
        assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(leafWithoutValue)));
        for (var malformed : List.of(
                new BPlusTree.Page<>(false, List.of(4), List.of("unexpected"), List.of(1, 2), -1),
                new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(1, 2), 1),
                new BPlusTree.Page<Integer, String>(false, List.of(4), List.of(), List.of(1), -1),
                new BPlusTree.Page<Integer, String>(false, List.of(), List.of(), List.of(1), -1))) {
            assertThrows(IllegalArgumentException.class, () -> BPlusTree.restore(4, List.of(malformed, left, right)));
        }
    }

    @Test
    void cacheUpdatesInvalidationAndSingleEntryCapacityPreserveOrdering() {
        for (MetadataCache<String, Integer> cache : List.of(new LruCache<String, Integer>(1), new LfuCache<String, Integer>(1))) {
            cache.put("a", 1);
            assertEquals(1, cache.get("a"));
            cache.put("a", 2);
            assertEquals(2, cache.get("a"));
            cache.put("b", 3);
            assertNull(cache.get("a"));
            cache.remove("b");
            cache.remove("unknown");
            assertNull(cache.get("b"));
            cache.put("c", 4);
            assertEquals(4, cache.get("c"));
            assertEquals(3, cache.hits());
            assertEquals(2, cache.misses());
        }
        var lru = new LruCache<String, Integer>(2);
        lru.put("a", 1);
        lru.put("b", 2);
        lru.get("a");
        lru.put("a", 3);
        lru.put("c", 4);
        assertNull(lru.get("b"));
        assertEquals(3, lru.get("a"));
        assertEquals(4, lru.get("c"));
        var lfu = new LfuCache<String, Integer>(2);
        lfu.put("hot", 1);
        lfu.get("hot"); lfu.get("hot");
        lfu.put("cold", 2);
        assertEquals(2, lfu.get("cold"));
        lfu.put("new", 3);
        assertNull(lfu.get("cold"));
        assertEquals(1, lfu.get("hot"));
        assertThrows(IllegalArgumentException.class, () -> new HashRing(List.of("node"), 0));
    }

    @Test
    void legacySnapshotsMigrateToFixedPagesAndKeepHistoriesAcrossRestart() throws Exception {
        byte[] payload = ByteBuffer.allocate(8).putInt(0x434B3031).putInt(0).array();
        var legacy = new ByteArrayOutputStream();
        legacy.write(payload);
        legacy.write(Content.digest().digest(payload));
        Files.write(root.resolve("manifests.ck"), legacy.toByteArray());
        UUID operation = UUID.randomUUID();
        byte[] data = new byte[]{1, 2, 3};
        try (var engine = new StorageEngine(root)) {
            for (int i = 0; i < 40; i++) engine.put("alpha", "key-" + i, new ByteArrayInputStream(data), 0, UUID.randomUUID());
            engine.put("alpha", "persistent", new ByteArrayInputStream(data), 0, operation);
            assertEquals(0x434B3032, ByteBuffer.wrap(Files.readAllBytes(root.resolve("manifests.ck"))).getInt());
        }
        try (var engine = new StorageEngine(root, List.of(), "", "lfu", "rolling")) {
            assertEquals(41, engine.list("alpha", "", false).size());
            assertEquals(operation, engine.put("alpha", "persistent", new ByteArrayInputStream(data), 0, operation).operation());
            assertArrayEquals(data, engine.download("alpha", "persistent", null).bytes());
            engine.versions("alpha", "persistent");
            assertTrue(engine.cacheStatus().hits() > 0);
            assertEquals("lfu", engine.cacheStatus().policy());
        }
    }

    @Test
    void lfuEvictsLeastFrequentlyUsedWithRecencyTiesAndSupportsInvalidation() {
        var cache = new LfuCache<String, Integer>(3);
        cache.put("a", 1); cache.put("b", 2); cache.put("c", 3);
        assertEquals(1, cache.get("a"));
        assertEquals(2, cache.get("b"));
        cache.get("a");
        cache.put("d", 4);
        assertNull(cache.get("c"));
        cache.get("d");
        cache.put("e", 5);
        assertNull(cache.get("b"));
        cache.remove("e");
        cache.remove("a");
        assertEquals(4, cache.get("d"));
        cache.put("d", 40);
        assertEquals(40, cache.get("d"));
        assertEquals(6, cache.hits());
        assertEquals(2, cache.misses());
        assertThrows(IllegalArgumentException.class, () -> new LfuCache<>(0));
    }

    @Test
    void bloomFilterHasNoFalseNegativesAndMeasuredFalsePositiveBound() {
        var filter = new BloomFilter(32768, 5);
        for (int i = 0; i < 2000; i++) filter.add("present-" + i);
        for (int i = 0; i < 2000; i++) assertTrue(filter.mightContain("present-" + i));
        int positives = 0;
        for (int i = 0; i < 20_000; i++) if (filter.mightContain("absent-" + i)) positives++;
        assertTrue(positives < 200, "Observed Bloom false positives: " + positives);
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(32, 5));
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(32768, 0));
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(32768, 17));
        for (var boundary : List.of(new BloomFilter(64, 1), new BloomFilter(64, 16))) {
            boundary.add("key");
            assertTrue(boundary.mightContain("key"));
        }
        var exact = new BloomFilter(64, 3);
        var expectedBits = new java.util.BitSet(64);
        for (int i = 0; i < 5; i++) {
            String key = "small-" + i;
            exact.add(key);
            ByteBuffer digest = ByteBuffer.wrap(Content.digest().digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            long first = digest.getLong(), stride = digest.getLong() | 1L;
            for (int probe = 0; probe < 3; probe++) expectedBits.set((int)Long.remainderUnsigned(first + probe * stride, 64));
        }
        for (int i = 0; i < 2000; i++) {
            String key = "probe-" + i;
            ByteBuffer digest = ByteBuffer.wrap(Content.digest().digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            long first = digest.getLong(), stride = digest.getLong() | 1L;
            boolean expected = java.util.stream.IntStream.range(0, 3).allMatch(probe -> expectedBits.get((int)Long.remainderUnsigned(first + probe * stride, 64)));
            assertEquals(expected, exact.mightContain(key));
        }
    }

    @Test
    void merkleProofsAndIncrementalUpdatesMatchRebuiltRoots() {
        for (int count = 1; count <= 35; count++) {
            var hashes = new ArrayList<String>();
            for (int i = 0; i < count; i++) hashes.add(Content.hash(new byte[]{(byte) i}));
            var tree = new MerkleTree(hashes);
            for (int i = 0; i < count; i++) assertTrue(MerkleTree.verify(hashes.get(i), tree.root(), tree.proof(i)));
            String previous = tree.root();
            hashes.set(count / 2, Content.hash(new byte[]{63}));
            tree.update(count / 2, hashes.get(count / 2));
            assertEquals(Content.merkleRoot(hashes), tree.root());
            assertFalse(MerkleTree.verify(hashes.get(count / 2), previous, tree.proof(count / 2)));
        }
        assertThrows(IllegalArgumentException.class, () -> new MerkleTree(List.of("invalid")));
        assertThrows(IllegalArgumentException.class, () -> new MerkleTree(List.of()).proof(0));
        String hash = Content.hash(new byte[]{1});
        assertFalse(MerkleTree.verify(hash, hash, new MerkleTree.Proof(1, 1, List.of())));
        assertFalse(MerkleTree.verify(hash, hash, new MerkleTree.Proof(0, 2, List.of())));
        assertFalse(MerkleTree.verify(hash, hash, new MerkleTree.Proof(0, 1, List.of(hash))));
        assertFalse(MerkleTree.verify(hash, hash, new MerkleTree.Proof(0, 2, List.of("bad"))));
        assertFalse(MerkleTree.verify("bad", hash, new MerkleTree.Proof(0, 1, List.of())));
        assertFalse(MerkleTree.verify(hash, "bad", new MerkleTree.Proof(0, 1, List.of())));
        assertFalse(MerkleTree.verify(hash, hash, new MerkleTree.Proof(-1, 1, List.of())));
        String other = Content.hash(new byte[]{2});
        var triple = new MerkleTree(List.of(hash, other, hash));
        assertThrows(IllegalArgumentException.class, () -> triple.update(-1, hash));
        assertThrows(IllegalArgumentException.class, () -> triple.update(3, hash));
        assertThrows(IllegalArgumentException.class, () -> triple.update(0, "bad"));
        var proof = triple.proof(2);
        assertFalse(MerkleTree.verify(hash, triple.root(), new MerkleTree.Proof(2, 3, List.of(other, proof.siblings().getLast()))));
        var singleton = new MerkleTree(List.of(hash));
        assertThrows(IllegalArgumentException.class, () -> singleton.update(0, "bad"));
        assertEquals(hash, singleton.root());
        String duplicatedRoot = new MerkleTree(List.of(hash, hash)).root();
        assertFalse(MerkleTree.verify(hash, duplicatedRoot, new MerkleTree.Proof(0, 1, List.of(hash))));
        String forgedRoot = new MerkleTree(List.of(hash, other, hash, other)).root();
        assertFalse(MerkleTree.verify(hash, forgedRoot, new MerkleTree.Proof(2, 3, List.of(other, proof.siblings().getLast()))));
    }

    @Test
    void rollingChunkerResynchronizesAfterInsertionAndReconstructsExactly() throws Exception {
        byte[] content = new byte[4 * 1024 * 1024];
        new Random(551).nextBytes(content);
        byte[] changed = new byte[content.length + 19];
        System.arraycopy(content, 0, changed, 19, content.length);
        List<String> original = chunkHashes(content);
        List<String> shifted = chunkHashes(changed);
        assertTrue(original.stream().filter(shifted::contains).count() > original.size() / 2);
        try (var engine = new StorageEngine(root, List.of(), "", "lru", "rolling")) {
            Manifest manifest = engine.put("alpha", "rolling.bin", new ByteArrayInputStream(changed), 0, UUID.randomUUID());
            assertEquals(shifted.size(), manifest.chunks().size());
            assertArrayEquals(changed, engine.download("alpha", "rolling.bin", null).bytes());
        }
        try (var engine = new StorageEngine(root)) { assertArrayEquals(changed, engine.download("alpha", "rolling.bin", null).bytes()); }
        assertThrows(IllegalArgumentException.class, () -> Chunker.forMode("unknown"));
    }

    @Test
    void huffmanRoundTripsEmptyRepeatedAndRandomDataAndRejectsCorruption() throws Exception {
        byte[] random = new byte[Content.CHUNK_SIZE];
        new Random(61).nextBytes(random);
        byte[] repeated = new byte[Content.CHUNK_SIZE];
        Arrays.fill(repeated, (byte) 0xff);
        for (byte[] bytes : List.of(new byte[0], repeated, random, "content identity".getBytes())) {
            byte[] encoded = HuffmanCodec.encode(bytes);
            assertArrayEquals(bytes, HuffmanCodec.decode(encoded));
            assertArrayEquals(encoded, HuffmanCodec.encode(bytes));
            assertThrows(IOException.class, () -> HuffmanCodec.decode(Arrays.copyOf(encoded, encoded.length + 1)));
        }
        assertTrue(HuffmanCodec.encode(repeated).length < 32);
        assertThrows(IllegalArgumentException.class, () -> HuffmanCodec.encode(new byte[Content.CHUNK_SIZE + 1]));
        byte[] malformed = HuffmanCodec.encode(random);
        malformed[0] ^= 1;
        assertThrows(IOException.class, () -> HuffmanCodec.decode(malformed));
        assertThrows(IOException.class, () -> HuffmanCodec.decode(new byte[4]));
        byte[] partial = HuffmanCodec.encode(new byte[]{1, 2, 1});
        assertArrayEquals(new byte[]{1, 2, 1}, HuffmanCodec.decode(partial));
        partial[partial.length - 1] |= 1;
        assertThrows(IOException.class, () -> HuffmanCodec.decode(partial));
        byte[] duplicate = HuffmanCodec.encode(new byte[]{1, 2});
        duplicate[15] = duplicate[10];
        assertThrows(IOException.class, () -> HuffmanCodec.decode(duplicate));
        byte[] wrongLength = HuffmanCodec.encode(new byte[]{1, 2});
        ByteBuffer.wrap(wrongLength).putInt(11, 3);
        assertThrows(IOException.class, () -> HuffmanCodec.decode(wrongLength));
        byte[] dimensions = HuffmanCodec.encode(new byte[]{1, 2});
        for (int size : new int[]{-1, Content.CHUNK_SIZE + 1, 1}) {
            byte[] invalid = dimensions.clone(); ByteBuffer.wrap(invalid).putInt(4, size);
            assertThrows(IOException.class, () -> HuffmanCodec.decode(invalid));
        }
        byte[] tooManySymbols = dimensions.clone(); ByteBuffer.wrap(tooManySymbols).putShort(8, (short)257);
        assertThrows(IOException.class, () -> HuffmanCodec.decode(tooManySymbols));
        byte[] invalidFrequency = dimensions.clone(); ByteBuffer.wrap(invalidFrequency).putInt(11, 0);
        assertThrows(IOException.class, () -> HuffmanCodec.decode(invalidFrequency));
        byte[] inconsistentTotal = dimensions.clone(); ByteBuffer.wrap(inconsistentTotal).putInt(4, 3);
        assertThrows(IOException.class, () -> HuffmanCodec.decode(inconsistentTotal));
        byte[] wrongDistribution = HuffmanCodec.encode(new byte[]{1, 2, 1, 2});
        wrongDistribution[wrongDistribution.length - 1] = 0;
        assertThrows(IOException.class, () -> HuffmanCodec.decode(wrongDistribution));
        byte[] zeroFrequency = HuffmanCodec.encode(new byte[]{1, 1, 2});
        ByteBuffer.wrap(zeroFrequency).putInt(11, 3).putInt(16, 0);
        assertTrue(assertThrows(IOException.class, () -> HuffmanCodec.decode(Arrays.copyOf(zeroFrequency, 20))).getMessage().contains("frequencies"));
        byte[] excessFrequency = HuffmanCodec.encode(new byte[]{1, 2, 2});
        ByteBuffer.wrap(excessFrequency).putInt(16, 3);
        assertTrue(assertThrows(IOException.class, () -> HuffmanCodec.decode(excessFrequency)).getMessage().contains("frequencies"));
        byte[] distribution = "aaaaabbbbccde".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] encoded = HuffmanCodec.encode(distribution);
        assertEquals(10 + 5 * 5 + 4, encoded.length, "Optimal code lengths require 27 bits plus five padding bits");
        assertArrayEquals(new byte[]{0x05, 0x56, (byte)0xdd, (byte)0xe0}, Arrays.copyOfRange(encoded, 35, 39));
    }

    @Test
    void cacheEvictionMatchesReferenceAcrossUpdatesAndRemovals() {
        for (boolean useLfu : List.of(false, true)) {
            var random = new Random(994);
            MetadataCache<Integer, Integer> cache = useLfu ? new LfuCache<>(5) : new LruCache<>(5);
            record Value(int value, int frequency, int sequence) {}
            var reference = new java.util.HashMap<Integer, Value>();
            for (int step = 0; step < 1500; step++) {
                int key = random.nextInt(12);
                int value = random.nextInt();
                int now = step;
                switch (random.nextInt(3)) {
                    case 0 -> {
                        reference.remove(key);
                        if (reference.size() == 5) {
                            var compare = java.util.Comparator.<java.util.Map.Entry<Integer, Value>>comparingInt(entry -> useLfu ? entry.getValue().frequency() : 0).thenComparingInt(entry -> entry.getValue().sequence());
                            reference.remove(reference.entrySet().stream().min(compare).orElseThrow().getKey());
                        }
                        reference.put(key, new Value(value, 1, now)); cache.put(key, value);
                    }
                    case 1 -> {
                        Value found = reference.get(key);
                        assertEquals(found == null ? null : found.value(), cache.get(key));
                        if (found != null) reference.put(key, new Value(found.value(), found.frequency() + 1, now));
                    }
                    case 2 -> { reference.remove(key); cache.remove(key); }
                    default -> throw new AssertionError();
                }
            }
        }
    }

    @Test
    void rollingBoundariesMatchReferenceAndIncludeExactMinimum() throws Exception {
        long[] gear = new java.util.SplittableRandom(0x434B45454CL).longs(256).toArray();
        long mask = (1L << 17) - 1;
        byte[] data = new byte[Content.CHUNK_SIZE * 3];
        new Random(384).nextBytes(data);
        long prefix = 0;
        for (int i = 0; i < Chunker.MIN_ROLLING_CHUNK - 3; i++) prefix = (prefix << 1) + gear[Byte.toUnsignedInt(data[i])];
        boolean found = false;
        outer: for (int a = 0; a < 256; a++) for (int b = 0; b < 256; b++) for (int c = 0; c < 256; c++) {
            long first = (prefix << 1) + gear[a];
            long second = (first << 1) + gear[b];
            long third = (second << 1) + gear[c];
            if ((third & mask) == 0) {
                int end = Chunker.MIN_ROLLING_CHUNK;
                data[end - 3] = (byte)a; data[end - 2] = (byte)b; data[end - 1] = (byte)c;
                found = true; break outer;
            }
        }
        assertTrue(found);
        var stream = new ByteArrayInputStream(data);
        var chunker = Chunker.forMode("rolling");
        int offset = 0;
        while (offset < data.length) {
            long rolling = 0; int end = offset;
            do {
                rolling = 2 * rolling + gear[Byte.toUnsignedInt(data[end++])];
                if (end - offset >= Chunker.MIN_ROLLING_CHUNK && (rolling & mask) == 0) break;
            } while (end < data.length && end - offset < Content.CHUNK_SIZE);
            byte[] actual = chunker.next(stream);
            if (offset == 0) assertEquals(Chunker.MIN_ROLLING_CHUNK, actual.length);
            assertArrayEquals(Arrays.copyOfRange(data, offset, end), actual);
            offset = end;
        }
        assertEquals(0, chunker.next(stream).length);
    }

    private List<String> chunkHashes(byte[] content) throws IOException {
        var chunker = Chunker.forMode("rolling");
        var input = new ByteArrayInputStream(content);
        var hashes = new ArrayList<String>();
        var output = new ByteArrayOutputStream();
        byte[] part;
        while ((part = chunker.next(input)).length > 0) {
            if (input.available() > 0) assertTrue(part.length >= Chunker.MIN_ROLLING_CHUNK);
            assertTrue(part.length <= Content.CHUNK_SIZE);
            hashes.add(Content.hash(part));
            output.write(part);
        }
        assertArrayEquals(content, output.toByteArray());
        return hashes;
    }
}
