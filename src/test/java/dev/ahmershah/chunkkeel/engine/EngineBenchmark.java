package dev.ahmershah.chunkkeel.engine;

import org.openjdk.jmh.annotations.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(2)
@State(Scope.Thread)
public class EngineBenchmark {
    @Param({"1000", "10000"}) public int size;
    private BPlusTree<Integer, Integer> tree;
    private TreeMap<Integer, Integer> reference;
    private HashRing ring;
    private LruCache<Integer, Integer> cache;
    private LfuCache<Integer, Integer> lfu;
    private BloomFilter bloom;
    private MerkleTree merkle;
    private Chunker fixed;
    private Chunker rolling;
    private byte[] data;
    private List<String> hashes;
    private String[] placements;
    private int[] lookups;
    private int cursor;

    @Setup
    public void setup() {
        var random = new Random(8117);
        tree = new BPlusTree<>(32);
        reference = new TreeMap<>();
        cache = new LruCache<>(128);
        lfu = new LfuCache<>(128);
        bloom = new BloomFilter(Math.max(64, size * 10), 7);
        fixed = Chunker.forMode("fixed");
        rolling = Chunker.forMode("rolling");
        ring = new HashRing(List.of("keel-01", "keel-02", "keel-03"), 64);
        for (int i = 0; i < size; i++) {
            tree.put(i, i);
            reference.put(i, i);
            if (i < 128) { cache.put(i, i); lfu.put(i, i); }
        }
        lookups = new int[size];
        placements = new String[size];
        hashes = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            lookups[i] = random.nextInt(size);
            placements[i] = Content.hash(java.nio.ByteBuffer.allocate(4).putInt(i).array());
            hashes.add(placements[i]);
            bloom.add(placements[i]);
        }
        merkle = new MerkleTree(hashes);
        data = new byte[Content.CHUNK_SIZE];
        random.nextBytes(data);
    }

    @Benchmark public Integer bPlusTreeLookup() { return tree.get(next()); }
    @Benchmark public Integer referenceTreeLookup() { return reference.get(next()); }
    @Benchmark public List<String> replicaPlacement() { return ring.place(placements[next()], 2); }
    @Benchmark public Integer lruHit() { return cache.get(next() % 128); }
    @Benchmark public Integer lfuHit() { return lfu.get(next() % 128); }
    @Benchmark public boolean bloomHit() { return bloom.mightContain(placements[next()]); }
    @Benchmark public String chunkHash() { return Content.chunkId("benchmark", data); }
    @Benchmark public String merkleRoot() { return Content.merkleRoot(hashes); }
    @Benchmark public String merkleUpdate() { merkle.update(next(), placements[next()]); return merkle.root(); }
    @Benchmark public MerkleTree.Proof merkleProof() { return merkle.proof(next()); }
    @Benchmark public byte[] fixedChunk() throws java.io.IOException { return fixed.next(new java.io.ByteArrayInputStream(data)); }
    @Benchmark public byte[] rollingChunk() throws java.io.IOException { return rolling.next(new java.io.ByteArrayInputStream(data)); }
    @Benchmark public byte[] huffman() throws java.io.IOException { return HuffmanCodec.encode(data); }
    @Benchmark public byte[] deflate() throws java.io.IOException {
        var result = new java.io.ByteArrayOutputStream();
        try (var compressor = new java.util.zip.DeflaterOutputStream(result)) { compressor.write(data); }
        return result.toByteArray();
    }

    private int next() {
        int key = lookups[cursor];
        cursor = (cursor + 1) % lookups.length;
        return key;
    }
}
