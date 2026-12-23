package dev.ahmershah.chunkkeel.engine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;

public final class MilestoneExperiment {
    private static final String NAMESPACE = "benchmark";
    private static final int SAMPLE_COUNT = 6;

    private MilestoneExperiment() {}

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of(args[0]), "workload-");
        var allocation = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!allocation.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("The benchmark requires thread allocation counters");
        }
        allocation.setThreadAllocatedMemoryEnabled(true);
        for (int nodes : List.of(2, 3, 4)) {
            for (int size : List.of(16 * 1024, 256 * 1024, 1024 * 1024)) {
                workload(root.resolve("nodes-" + nodes + "-bytes-" + size), nodes, size, allocation);
            }
        }
        placementAndBloom();
        compression();
    }

    private static void workload(Path directory, int count, int size,
                                 com.sun.management.ThreadMXBean allocation) throws Exception {
        byte[] first = new byte[size];
        byte[] second = new byte[size];
        var random = new Random(452L + size);
        random.nextBytes(first);
        random.nextBytes(second);
        Map<String, byte[]> objects = new LinkedHashMap<>();
        for (int i = 0; i < SAMPLE_COUNT; i++) objects.put("object-" + i, i % 3 == 0 ? second : first);
        var uploads = new ArrayList<Long>();
        var downloads = new ArrayList<Long>();
        long peakHeap = usedHeap();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation.getThreadAllocatedBytes(threadId);
        try (var engine = new StorageEngine(directory, List.of(), "", "lru", "fixed", count)) {
            for (var object : objects.entrySet()) {
                long start = System.nanoTime();
                engine.put(NAMESPACE, object.getKey(), new ByteArrayInputStream(object.getValue()), 0, UUID.randomUUID());
                uploads.add(System.nanoTime() - start);
                peakHeap = Math.max(peakHeap, usedHeap());
            }
            for (var object : objects.entrySet()) {
                long start = System.nanoTime();
                var downloaded = engine.download(NAMESPACE, object.getKey(), null);
                downloads.add(System.nanoTime() - start);
                require(Arrays.equals(object.getValue(), downloaded.bytes()), "Download checksum mismatch");
                peakHeap = Math.max(peakHeap, usedHeap());
            }
            long allocated = allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
            var overview = engine.overview(NAMESPACE);
            require(overview.logicalBytes() == (long) SAMPLE_COUNT * size, "Unexpected logical byte count");
            require(overview.uniqueBytes() == 2L * size, "Unexpected unique byte count");
            require(overview.physicalBytes() == 2 * overview.uniqueBytes(), "Unexpected replication byte count");
            var offline = overview.nodes().stream().filter(node -> node.verifiedChunks() > 0).findFirst().orElseThrow();
            engine.setNodeOnline(offline.id(), false);
            require(engine.overview(NAMESPACE).degradedChunks() > 0, "Node outage did not degrade replicas");
            for (var object : objects.entrySet()) {
                require(Arrays.equals(object.getValue(), engine.download(NAMESPACE, object.getKey(), null).bytes()),
                        "Verified copy unavailable during outage");
            }
            if (count == 2) {
                try {
                    engine.put(NAMESPACE, "unsafe-commit", new ByteArrayInputStream(first), 0, UUID.randomUUID());
                    throw new IllegalStateException("Single-node commit was accepted");
                } catch (EngineException expected) {
                    require(expected.kind() == EngineException.Kind.UNAVAILABLE, "Unexpected single-node rejection");
                }
                require(engine.list(NAMESPACE, "unsafe-commit", true).isEmpty(), "Rejected write became visible");
                var stored = engine.versions(NAMESPACE, "object-0").getFirst().chunks().getFirst().id();
                Files.delete(directory.resolve(offline.id()).resolve(NAMESPACE).resolve(stored));
                engine.setNodeOnline(offline.id(), true);
            }
            long repairStart = System.nanoTime();
            var report = engine.repair(NAMESPACE);
            long repairTime = System.nanoTime() - repairStart;
            require(report.repairedReplicas() > 0 && report.unavailableChunks() == 0, "Replica repair failed");
            engine.setNodeOnline(offline.id(), true);
            engine.repair(NAMESPACE);
            require(engine.overview(NAMESPACE).degradedChunks() == 0, "Repair left degraded replicas");
            for (var object : objects.entrySet()) {
                require(Arrays.equals(object.getValue(), engine.download(NAMESPACE, object.getKey(), null).bytes()),
                        "Reconstructed bytes differ after repair");
            }
            System.out.printf(Locale.ROOT,
                    "{\"kind\":\"workload\",\"nodes\":%d,\"objectBytes\":%d,\"samplesPerOperation\":%d,\"uploadP50Ms\":%.3f,\"uploadP95Ms\":%.3f,\"uploadMiBps\":%.3f,\"downloadP50Ms\":%.3f,\"downloadP95Ms\":%.3f,\"downloadMiBps\":%.3f,\"allocatedBytes\":%d,\"sampledPeakHeapBytes\":%d,\"logicalBytes\":%d,\"uniqueBytes\":%d,\"physicalBytes\":%d,\"dedupRatio\":%.2f,\"repairMs\":%.3f,\"repairedReplicas\":%d,\"degradedAfterRepair\":0}%n",
                    count, size, SAMPLE_COUNT, percentile(uploads, .5), percentile(uploads, .95), throughput(uploads, size),
                    percentile(downloads, .5), percentile(downloads, .95), throughput(downloads, size), allocated, peakHeap,
                    overview.logicalBytes(), overview.uniqueBytes(), overview.physicalBytes(),
                    (double) overview.logicalBytes() / overview.uniqueBytes(), repairTime / 1_000_000d, report.repairedReplicas());
        }
    }

    private static void placementAndBloom() {
        var ring = new HashRing(List.of("a", "b", "c"), 64);
        var added = new HashRing(List.of("a", "b", "c", "d"), 64);
        var removed = new HashRing(List.of("a", "b"), 64);
        Map<String, Integer> distribution = new LinkedHashMap<>();
        int joined = 0, left = 0;
        for (int i = 0; i < 10_000; i++) {
            String key = "fixture-" + i;
            String original = ring.place(key, 1).getFirst();
            distribution.merge(original, 1, Integer::sum);
            String afterJoin = added.place(key, 1).getFirst();
            String afterLeave = removed.place(key, 1).getFirst();
            if (!original.equals(afterJoin)) { require(afterJoin.equals("d"), "Join moved an unrelated key"); joined++; }
            if (!original.equals(afterLeave)) { require(original.equals("c"), "Leave moved an unrelated key"); left++; }
            require(ring.place(key, 2).stream().distinct().count() == 2, "Duplicate replica domain");
        }
        var bloom = new BloomFilter(32_768, 5);
        for (int i = 0; i < 2_000; i++) bloom.add("existing-" + i);
        for (int i = 0; i < 2_000; i++) require(bloom.mightContain("existing-" + i), "Bloom false negative");
        int positives = 0;
        for (int i = 0; i < 20_000; i++) if (bloom.mightContain("missing-" + i)) positives++;
        System.out.printf(Locale.ROOT,
                "{\"kind\":\"placement\",\"keys\":10000,\"nodeA\":%d,\"nodeB\":%d,\"nodeC\":%d,\"movedOnJoin\":%d,\"movedOnLeave\":%d}%n",
                distribution.get("a"), distribution.get("b"), distribution.get("c"), joined, left);
        System.out.printf(Locale.ROOT, "{\"kind\":\"bloom\",\"inserted\":2000,\"negativeProbes\":20000,\"falsePositives\":%d,\"falsePositivePercent\":%.4f,\"falseNegatives\":0}%n",
                positives, positives / 200d);
    }

    private static void compression() throws Exception {
        byte[] repeated = new byte[Content.CHUNK_SIZE], random = new byte[Content.CHUNK_SIZE];
        Arrays.fill(repeated, (byte) 'a');
        new Random(421).nextBytes(random);
        for (var input : Map.of("repeated", repeated, "random", random).entrySet()) {
            byte[] encoded = HuffmanCodec.encode(input.getValue());
            require(Arrays.equals(input.getValue(), HuffmanCodec.decode(encoded)), "Huffman verification failed");
            var buffer = new ByteArrayOutputStream();
            try (var deflate = new DeflaterOutputStream(buffer)) { deflate.write(input.getValue()); }
            System.out.printf(Locale.ROOT, "{\"kind\":\"compression\",\"dataset\":\"%s\",\"rawBytes\":%d,\"huffmanBytes\":%d,\"deflateBytes\":%d}%n",
                    input.getKey(), input.getValue().length, encoded.length, buffer.size());
        }
    }

    private static long usedHeap() { return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(); }

    private static double percentile(List<Long> samples, double proportion) {
        var sorted = samples.stream().sorted().toList();
        return sorted.get((int) Math.ceil(proportion * sorted.size()) - 1) / 1_000_000d;
    }

    private static double throughput(List<Long> durations, int size) {
        return (long) durations.size() * size / 1048576d / (durations.stream().mapToLong(Long::longValue).sum() / 1_000_000_000d);
    }

    private static void require(boolean condition, String explanation) {
        if (!condition) throw new IllegalStateException(explanation);
    }
}
