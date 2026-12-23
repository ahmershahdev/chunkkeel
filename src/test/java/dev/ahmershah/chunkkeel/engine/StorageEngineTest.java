package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class StorageEngineTest {
    @TempDir Path root;

    private static final String NAMESPACE = "alpha";

    @Test
    void offlineBackupRestoresEveryRetainedVersionIntoAnIndependentDirectory() throws Exception {
        Path source = root.resolve("source");
        Path backup = root.resolve("restored");
        byte[] original = {1, 2, 3};
        byte[] replacement = {4, 5, 6};
        try (var engine = new StorageEngine(source, List.of(), "", "lfu", "rolling")) {
            engine.put(NAMESPACE, "backup.bin", input(original), 0, UUID.randomUUID());
            engine.put(NAMESPACE, "backup.bin", input(replacement), 1, UUID.randomUUID());
        }
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path destination = backup.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(destination);
                else Files.copy(path, destination);
            }
        }
        try (var restored = new StorageEngine(backup, List.of(), "", "lfu", "rolling")) {
            assertArrayEquals(original, restored.download(NAMESPACE, "backup.bin", 1L).bytes());
            assertArrayEquals(replacement, restored.download(NAMESPACE, "backup.bin", 2L).bytes());
            assertEquals(0, restored.overview(NAMESPACE).degradedChunks());
            assertEquals(2, restored.versionSummaries(NAMESPACE, "backup.bin").size());
        }
    }

    @Test
    void uploadsDeduplicateAndReopenWithExactVersionHistory() throws Exception {
        byte[] bytes = new byte[Content.CHUNK_SIZE * 2 + 11];
        new Random(19).nextBytes(bytes);
        UUID operation = UUID.randomUUID();
        String original;
        try (var engine = new StorageEngine(root)) {
            Manifest first = engine.put(NAMESPACE, "file.bin", input(bytes), 0, operation);
            original = first.sha256();
            assertEquals(3, first.chunks().size());
            assertEquals(first, engine.put(NAMESPACE, "file.bin", input(bytes), 0, operation));
            assertEquals(EngineException.Kind.CONFLICT, assertThrows(EngineException.class,
                    () -> engine.put(NAMESPACE, "file.bin", input(new byte[1]), 0, operation)).kind());
            assertArrayEquals(bytes, engine.download(NAMESPACE, "file.bin", null).bytes());
            engine.put(NAMESPACE, "copy.bin", input(bytes), 0, UUID.randomUUID());
            assertEquals(bytes.length * 2L, engine.overview(NAMESPACE).logicalBytes());
            assertEquals(bytes.length, engine.overview(NAMESPACE).uniqueBytes());
            assertEquals(bytes.length * 2L, engine.overview(NAMESPACE).physicalBytes());
            assertEquals(0, engine.overview("beta").objects());
            assertThrows(EngineException.class, () -> engine.download("beta", "file.bin", null));
            Manifest newer = engine.put(NAMESPACE, "file.bin", input(new byte[]{1, 2, 3}), 1, UUID.randomUUID());
            assertEquals(2, newer.version());
            assertArrayEquals(bytes, engine.download(NAMESPACE, "file.bin", 1L).bytes());
            UUID deletion = UUID.randomUUID();
            Manifest deleted = engine.delete(NAMESPACE, "file.bin", 2, deletion);
            assertEquals(deleted, engine.delete(NAMESPACE, "file.bin", 2, deletion));
            assertEquals(1, engine.list(NAMESPACE, "", false).size());
            assertEquals(2, engine.list(NAMESPACE, "", true).size());
            assertThrows(EngineException.class, () -> engine.download(NAMESPACE, "file.bin", null));
            UUID restore = UUID.randomUUID();
            Manifest restored = engine.restore(NAMESPACE, "file.bin", 1, 3, restore);
            assertEquals(restored, engine.restore(NAMESPACE, "file.bin", 1, 3, restore));
            assertEquals(4, restored.version());
            assertArrayEquals(bytes, engine.download(NAMESPACE, "file.bin", null).bytes());
            assertEquals(0, engine.collectGarbage(NAMESPACE));
            assertThrows(RuntimeException.class, () -> new StorageEngine(root));
        }
        try (var engine = new StorageEngine(root)) {
            assertArrayEquals(bytes, engine.download(NAMESPACE, "file.bin", null).bytes());
            assertEquals(original, engine.versions(NAMESPACE, "file.bin").getFirst().sha256());
            assertEquals(4, engine.versions(NAMESPACE, "file.bin").size());
            assertEquals(2, engine.list(NAMESPACE, ".BIN", false).size());
        }
    }

    @Test
    void corruptionAndOutagesRepairOnlyFromVerifiedReplicas() throws Exception {
        try (var engine = new StorageEngine(root)) {
            byte[] content = "verifiable data".getBytes(StandardCharsets.UTF_8);
            var version = engine.put(NAMESPACE, "object", input(content), 0, UUID.randomUUID());
            String id = version.chunks().getFirst().id();
            List<Path> replicas = replicas(id);
            assertEquals(2, replicas.size());
            Files.write(replicas.getFirst(), new byte[content.length]);
            assertArrayEquals(content, engine.download(NAMESPACE, "object", null).bytes());
            assertEquals(1, engine.overview(NAMESPACE).degradedChunks());
            assertEquals(1, engine.repair(NAMESPACE).repairedReplicas());
            assertArrayEquals(content, Files.readAllBytes(replicas.getFirst()));
            String offline = replicas.getFirst().getParent().getParent().getFileName().toString();
            engine.setNodeOnline(offline, false);
            assertEquals(1, engine.overview(NAMESPACE).degradedChunks());
            assertEquals(1, engine.repair(NAMESPACE).repairedReplicas());
            assertEquals(0, engine.overview(NAMESPACE).degradedChunks());
            engine.setNodeOnline(replicas.getLast().getParent().getParent().getFileName().toString(), false);
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "new", input(content), 0, UUID.randomUUID()));
            assertArrayEquals(content, engine.download(NAMESPACE, "object", null).bytes());
            for (String node : List.of("keel-01", "keel-02", "keel-03")) engine.setNodeOnline(node, true);
            for (Path replica : replicas(id)) Files.write(replica, new byte[]{0});
            assertEquals(1, engine.repair(NAMESPACE).unavailableChunks());
            assertThrows(EngineException.class, () -> engine.download(NAMESPACE, "object", null));
        }
    }

    @Test
    void tenRacingConditionalWritersProduceOneCommit() throws Exception {
        try (var engine = new StorageEngine(root); var executor = Executors.newFixedThreadPool(10)) {
            engine.put(NAMESPACE, "shared", input(new byte[]{0}), 0, UUID.randomUUID());
            var ready = new CountDownLatch(10);
            var start = new CountDownLatch(1);
            var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 10; i++) {
                byte value = (byte) (i + 1);
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        engine.put(NAMESPACE, "shared", input(new byte[]{value}), 1, UUID.randomUUID());
                        return true;
                    } catch (EngineException ex) {
                        assertEquals(EngineException.Kind.CONFLICT, ex.kind());
                        return false;
                    }
                }));
            }
            ready.await();
            start.countDown();
            int committed = 0;
            for (var future : futures) if (future.get()) committed++;
            assertEquals(1, committed);
            assertEquals(2, engine.versions(NAMESPACE, "shared").size());
            assertEquals(2, engine.list(NAMESPACE, "", false).getFirst().version());
            assertEquals(1, engine.download(NAMESPACE, "shared", null).bytes().length);
        }
    }

    @Test
    void emptyFilesFailedStreamsAndOrphanCollection() throws Exception {
        try (var engine = new StorageEngine(root)) {
            engine.put(NAMESPACE, "empty", input(new byte[0]), 0, UUID.randomUUID());
            assertArrayEquals(new byte[0], engine.download(NAMESPACE, "empty", null).bytes());
            var broken = new InputStream() {
                private int remaining = Content.CHUNK_SIZE;
                @Override public int read() throws IOException {
                    if (remaining-- > 0) return 12;
                    throw new IOException("simulated interrupted upload");
                }
            };
            assertThrows(IOException.class, () -> engine.put(NAMESPACE, "broken", broken, 0, UUID.randomUUID()));
            assertTrue(engine.list(NAMESPACE, "broken", true).isEmpty());
            String orphan = Content.chunkId(NAMESPACE, new byte[]{7});
            Path path = root.resolve("keel-01").resolve(NAMESPACE).resolve(orphan);
            Files.createDirectories(path.getParent());
            Files.write(path, new byte[]{7});
            assertEquals(1, engine.collectGarbage(NAMESPACE));
            assertFalse(Files.exists(path));
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "../bad", input(new byte[1]), 0, UUID.randomUUID()));
            assertThrows(EngineException.class, () -> engine.list("../bad", "", true));
        }
        Path snapshot = root.resolve("manifests.ck");
        byte[] bytes = Files.readAllBytes(snapshot);
        bytes[9] ^= 1;
        Files.write(snapshot, bytes);
        assertThrows(IOException.class, () -> new StorageEngine(root));
    }

    @Test
    void rejectsInvalidConfigurationNamesAndConditionalLifecycleReplays() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(root, List.of(), "", "bad", "fixed"));
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(root, List.of(), "", "lru", "fixed", 1));
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(root, List.of(), "", "lru", "fixed", 9));
        var origin = java.net.URI.create("http://localhost:1");
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(root, List.of(origin, origin), ""));
        try (var engine = new StorageEngine(root)) {
            assertThrows(EngineException.class, () -> StorageEngine.validateNamespace(null));
            for (String name : new String[]{null, "a".repeat(129), "trailing ", "trailing."}) assertThrows(EngineException.class, () -> StorageEngine.validateName(name));
            UUID put = UUID.randomUUID(), delete = UUID.randomUUID(), restore = UUID.randomUUID();
            assertThrows(EngineException.class, () -> engine.delete(NAMESPACE, "absent", 0, delete));
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[]{1}), -1, put));
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[]{1}), 0, null));
            engine.put(NAMESPACE, "object", input(new byte[]{1}), 0, put);
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[]{1}), 1, put));
            assertThrows(EngineException.class, () -> engine.delete(NAMESPACE, "object", 0, put));
            engine.delete(NAMESPACE, "object", 1, delete);
            assertThrows(EngineException.class, () -> engine.delete(NAMESPACE, "object", 2, delete));
            assertThrows(EngineException.class, () -> engine.delete(NAMESPACE, "object", 2, UUID.randomUUID()));
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[0]), 1, delete));
            assertThrows(EngineException.class, () -> engine.restore(NAMESPACE, "object", 2, 2, restore));
            engine.restore(NAMESPACE, "object", 1, 2, restore);
            assertThrows(EngineException.class, () -> engine.restore(NAMESPACE, "object", 2, 2, restore));
            assertThrows(EngineException.class, () -> engine.restore(NAMESPACE, "object", 1, 3, restore));
            assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[]{1}), 2, restore));
            assertThrows(EngineException.class, () -> engine.proof(NAMESPACE, "object", 3, -1));
            assertThrows(EngineException.class, () -> engine.prune(NAMESPACE, "object", 2, 1));
            assertThrows(EngineException.class, () -> engine.prune(NAMESPACE, "object", 3, 0));
            assertThrows(EngineException.class, () -> engine.prune(NAMESPACE, "object", 3, 101));
            assertEquals(1, engine.list(NAMESPACE, null, true).size());
            assertThrows(EngineException.class, () -> engine.list(NAMESPACE, "x".repeat(129), false));
            assertThrows(EngineException.class, () -> engine.setNodeOnline("unknown", false));
            assertThrows(EngineException.class, () -> engine.scrub(NAMESPACE, 129));
            byte[] incomingDigest = Content.digest().digest(new byte[]{1, 2});
            String originalHash = Content.hash(new byte[]{1});
            try (var content = org.mockito.Mockito.mockStatic(Content.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
                content.when(() -> Content.hex(incomingDigest)).thenReturn(originalHash);
                assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "object", input(new byte[]{1, 2}), 0, put));
            }
        }
    }

    @Test
    void enforcesVersionObjectAndNamespaceLimitsFromDurableMetadata() throws Exception {
        String empty = Content.hash(new byte[0]);
        var metadata = new MetadataStore(root);
        var tree = new BPlusTree<String, List<Manifest>>(MetadataStore.FANOUT);
        var history = new ArrayList<Manifest>();
        for (int i = 1; i <= 100; i++) history.add(new Manifest(i, UUID.randomUUID(), java.time.Instant.EPOCH, 0, empty, empty, List.of(), false, null));
        tree.put(NAMESPACE + "/history", history);
        tree.put(NAMESPACE + "/maximum", List.of(new Manifest(Manifest.MAX_VERSION, UUID.randomUUID(), java.time.Instant.EPOCH, 0, empty, empty, List.of(), false, null)));
        byte[] chunk = new byte[Content.CHUNK_SIZE];
        String id = Content.chunkId(NAMESPACE, chunk);
        var refs = java.util.Collections.nCopies((int)(Content.MAX_OBJECT_BYTES / chunk.length), new Manifest.Chunk(id, chunk.length));
        var digest = Content.digest();
        for (int i = 0; i < refs.size(); i++) digest.update(chunk);
        String whole = Content.hex(digest.digest()); String merkle = Content.merkleRoot(refs.stream().map(Manifest.Chunk::id).toList());
        var largeHistory = new ArrayList<Manifest>();
        for (int i = 1; i <= 16; i++) largeHistory.add(new Manifest(i, UUID.randomUUID(), java.time.Instant.EPOCH, Content.MAX_OBJECT_BYTES, whole, merkle, refs, false, null));
        tree.put(NAMESPACE + "/quota", largeHistory);
        var emptyManifest = new Manifest(1, UUID.randomUUID(), java.time.Instant.EPOCH, 0, empty, empty, List.of(), false, null);
        for (int i = 0; i < MetadataStore.MAX_OBJECTS - 3; i++) tree.put("beta/key-" + i, List.of(emptyManifest));
        metadata.save(tree);
        var ring = new HashRing(List.of("keel-01", "keel-02", "keel-03"), 64);
        for (String node : ring.place(id, 2)) new ReplicaNode.Local(root.resolve(node)).write(NAMESPACE, id, chunk);
        try (var engine = new StorageEngine(root)) {
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "history", input(new byte[0]), 100, UUID.randomUUID())).kind());
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "maximum", input(new byte[0]), Manifest.MAX_VERSION, UUID.randomUUID())).kind());
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.put("beta", "new", input(new byte[0]), 0, UUID.randomUUID())).kind());
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "quota", input(new byte[]{1}), 16, UUID.randomUUID())).kind());
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.restore(NAMESPACE, "quota", 1, 16, UUID.randomUUID())).kind());
            assertEquals(16, engine.versions(NAMESPACE, "quota").size());
            var bloom = new BloomFilter(32768, 5);
            tree.range("", "\uffff").forEach(entry -> bloom.add(entry.getKey()));
            String falsePositive = java.util.stream.IntStream.range(0, 100_000).mapToObj(i -> "missing-" + i).filter(name -> bloom.mightContain("beta/" + name)).findFirst().orElseThrow();
            assertThrows(EngineException.class, () -> engine.versions("beta", falsePositive));
            assertEquals(1, engine.prune(NAMESPACE, "quota", 16, 15));
        }
    }

    @Test
    void rejectsOversizedTransferAndCollisionAndRecoversScrubRoundRobin() throws Exception {
        try (var engine = new StorageEngine(root)) {
            engine.scrubNext(1);
            engine.put(NAMESPACE, "original", input(new byte[]{1}), 0, UUID.randomUUID());
            engine.put("beta", "other", input(new byte[]{3}), 0, UUID.randomUUID());
            engine.scrubNext(1); engine.scrubNext(1); engine.scrubNext(1);
            assertNotNull(engine.scrubStatus(NAMESPACE).lastRun());
            assertNotNull(engine.scrubStatus("beta").lastRun());
            String id = Content.chunkId(NAMESPACE, new byte[]{1});
            try (var content = org.mockito.Mockito.mockStatic(Content.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
                content.when(() -> Content.chunkId(NAMESPACE, new byte[]{2})).thenReturn(id);
                assertEquals(EngineException.Kind.CONFLICT, assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "collision", input(new byte[]{2}), 0, UUID.randomUUID())).kind());
            }
            assertArrayEquals(new byte[]{1}, engine.download(NAMESPACE, "original", null).bytes());
            String incorrect = Content.hash(new byte[]{0});
            try (var content = org.mockito.Mockito.mockStatic(Content.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
                content.when(() -> Content.hash(new byte[]{1})).thenReturn(incorrect);
                assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> engine.download(NAMESPACE, "original", null)).kind());
            }
            InputStream tooLarge = new InputStream() {
                long remaining = Content.MAX_OBJECT_BYTES + 1;
                @Override public int read() { return remaining-- > 0 ? 0 : -1; }
                @Override public int read(byte[] bytes, int offset, int length) {
                    if (remaining <= 0) return -1;
                    int count = (int)Math.min(length, remaining); Arrays.fill(bytes, offset, offset + count, (byte)0); remaining -= count; return count;
                }
            };
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> engine.put(NAMESPACE, "large", tooLarge, 0, UUID.randomUUID())).kind());
            assertTrue(engine.list(NAMESPACE, "large", true).isEmpty());
        }
    }

    @Test
    void verifiesReadBytesAfterTransportAndPreservesExtraCopiesWhenRepairCannotBeConfirmed() throws Exception {
        var replicas = new java.util.HashMap<String, java.util.Map<String, byte[]>>();
        var unavailable = new java.util.HashSet<String>();
        var dropWrites = new java.util.HashSet<String>();
        String orphan = Content.chunkId(NAMESPACE, new byte[]{99});
        try (var construction = org.mockito.Mockito.mockConstruction(ReplicaNode.Local.class, (mock, context) -> {
            String node = ((Path)context.arguments().getFirst()).getFileName().toString();
            var contents = new java.util.HashMap<String, byte[]>();
            replicas.put(node, contents);
            org.mockito.Mockito.when(mock.healthy()).thenAnswer(invocation -> !unavailable.contains(node));
            org.mockito.Mockito.when(mock.read(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation -> contents.get(invocation.getArgument(1, String.class)));
            org.mockito.Mockito.doAnswer(invocation -> {
                if (!dropWrites.contains(node)) contents.put(invocation.getArgument(1, String.class), invocation.getArgument(2, byte[].class).clone());
                return null;
            }).when(mock).write(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(byte[].class));
            org.mockito.Mockito.when(mock.delete(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation -> contents.remove(invocation.getArgument(1, String.class)) != null);
            org.mockito.Mockito.when(mock.inventory(NAMESPACE)).thenAnswer(invocation -> {
                var listing = new java.util.HashMap<String, Long>();
                contents.forEach((id, bytes) -> listing.put(id, (long)bytes.length));
                listing.put(orphan, 1L);
                return listing;
            });
        }); var engine = new StorageEngine(root)) {
            byte[] data = {1, 2, 3};
            var first = engine.put(NAMESPACE, "data", input(data), 0, UUID.randomUUID());
            String id = first.chunks().getFirst().id();
            var targets = new HashRing(List.of("keel-01", "keel-02", "keel-03"), 64).place(id, 2).stream().sorted().toList();
            String damaged = targets.getFirst();
            replicas.get(damaged).put(id, new byte[]{1});
            assertArrayEquals(data, engine.download(NAMESPACE, "data", null).bytes());
            replicas.get(damaged).put(id, new byte[]{7, 8, 9});
            assertArrayEquals(data, engine.download(NAMESPACE, "data", null).bytes());
            dropWrites.add(damaged);
            String extra = replicas.keySet().stream().filter(node -> !targets.contains(node)).findFirst().orElseThrow();
            replicas.get(extra).put(id, data);
            var repair = engine.repair(NAMESPACE);
            assertEquals(1, repair.unavailableChunks());
            assertArrayEquals(data, replicas.get(extra).get(id));
            unavailable.add(extra);
            assertEquals(0, engine.collectGarbage(NAMESPACE));
        }
    }

    @Test
    void pruningPreservesVersionNumbersAndCollectsOnlyUnreferencedChunks() throws Exception {
        UUID secondOperation = UUID.randomUUID();
        try (var engine = new StorageEngine(root)) {
            engine.put(NAMESPACE, "retained", input(new byte[]{1}), 0, UUID.randomUUID());
            engine.put(NAMESPACE, "retained", input(new byte[]{2}), 1, secondOperation);
            engine.put(NAMESPACE, "another", input(new byte[]{2}), 0, UUID.randomUUID());
            assertEquals(1, engine.prune(NAMESPACE, "retained", 2, 1));
            assertEquals(0, engine.prune(NAMESPACE, "retained", 2, 1));
            assertEquals(2, engine.collectGarbage(NAMESPACE));
            assertThrows(EngineException.class, () -> engine.download(NAMESPACE, "retained", 1L));
            assertArrayEquals(new byte[]{2}, engine.download(NAMESPACE, "another", null).bytes());
            assertEquals(2, engine.put(NAMESPACE, "retained", input(new byte[]{2}), 1, secondOperation).version());
            assertEquals(3, engine.put(NAMESPACE, "retained", input(new byte[]{3}), 2, UUID.randomUUID()).version());
        }
        try (var engine = new StorageEngine(root)) {
            assertEquals(List.of(3L, 2L), engine.versions(NAMESPACE, "retained").stream().map(Manifest::version).toList());
            assertArrayEquals(new byte[]{3}, engine.download(NAMESPACE, "retained", null).bytes());
        }
    }

    @Test
    void boundedScrubsQuarantineCorruptionAndPersistMembershipAcrossReopen() throws Exception {
        byte[] payload = new byte[Content.CHUNK_SIZE * 2 + 5];
        new Random(93).nextBytes(payload);
        long epoch;
        String disabled = "keel-03";
        try (var engine = new StorageEngine(root)) {
            Manifest manifest = engine.put(NAMESPACE, "scrub.bin", input(payload), 0, UUID.randomUUID());
            Path damaged = replicas(manifest.chunks().getFirst().id()).getFirst();
            Files.write(damaged, new byte[]{0, 1, 2});
            var before = engine.overview(NAMESPACE);
            assertEquals(1, before.degradedChunks());
            assertEquals(1, before.nodes().stream().mapToInt(StorageEngine.NodeStatus::quarantinedChunks).sum());
            assertTrue(before.nodes().stream().anyMatch(node -> !node.expectedRoot().equals(node.verifiedRoot())));
            var status = engine.scrub(NAMESPACE, 1);
            assertEquals(1, status.checkedChunks());
            assertTrue(status.inProgress());
            engine.scrub(NAMESPACE, 1);
            status = engine.scrub(NAMESPACE, 1);
            assertFalse(status.inProgress());
            assertEquals(3, status.checkedChunks());
            assertEquals(1, status.repairedReplicas());
            assertNotNull(status.lastCompleted());
            assertEquals(0, engine.overview(NAMESPACE).degradedChunks());
            assertArrayEquals(payload, engine.download(NAMESPACE, "scrub.bin", null).bytes());
            assertTrue(engine.proof(NAMESPACE, "scrub.bin", 1, 2).verified());
            assertThrows(EngineException.class, () -> engine.proof(NAMESPACE, "scrub.bin", 1, 3));
            assertTrue(engine.capacities().stream().allMatch(StorageEngine.NodeCapacity::available));
            assertThrows(EngineException.class, () -> engine.scrub(NAMESPACE, 0));
            epoch = engine.overview(NAMESPACE).membershipEpoch();
            assertThrows(EngineException.class, () -> engine.setNodeOnline(disabled, false, epoch - 1));
            engine.setNodeOnline(disabled, false, epoch);
            engine.scrub(NAMESPACE, 128);
            assertEquals(epoch + 1, engine.overview(NAMESPACE).membershipEpoch());
        }
        try (var engine = new StorageEngine(root)) {
            assertEquals(epoch + 1, engine.overview(NAMESPACE).membershipEpoch());
            assertFalse(engine.overview(NAMESPACE).nodes().stream().filter(node -> node.id().equals(disabled)).findFirst().orElseThrow().online());
            engine.setNodeOnline(disabled, true, epoch + 1);
            engine.repair(NAMESPACE);
            assertArrayEquals(payload, engine.download(NAMESPACE, "scrub.bin", null).bytes());
        }
        try (var engine = new StorageEngine(root, List.of(), "", "lru", "fixed", 4)) {
            assertEquals(4, engine.overview(NAMESPACE).nodes().size());
            assertEquals(epoch + 3, engine.overview(NAMESPACE).membershipEpoch());
            engine.scrubNext(16);
            assertArrayEquals(payload, engine.download(NAMESPACE, "scrub.bin", null).bytes());
        }
    }

    private List<Path> replicas(String id) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(path -> path.getFileName().toString().equals(id)).toList();
        }
    }

    private static InputStream input(byte[] bytes) { return new ByteArrayInputStream(bytes); }
}
