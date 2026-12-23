package dev.ahmershah.chunkkeel.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static dev.ahmershah.chunkkeel.engine.EngineException.Kind.*;

public final class StorageEngine implements AutoCloseable {
    private static final int REPLICAS = 2;
    private static final long NAMESPACE_QUOTA = 1024L * 1024 * 1024;
    private static final String EMPTY_HASH = Content.hash(new byte[0]);
    private final Path root;
    private final FileChannel lockChannel;
    private final FileLock processLock;
    private final MetadataStore metadata;
    private final MembershipStore membershipStore;
    private BPlusTree<String, List<Manifest>> index;
    private final MetadataCache<String, List<Manifest>> cache;
    private final BloomFilter membership = new BloomFilter(32_768, 5);
    private final String cachePolicy;
    private final Chunker chunker;
    private final String chunkingMode;
    private final Map<String, Boolean> nodes = new LinkedHashMap<>();
    private final Map<String, ReplicaNode> replicas = new LinkedHashMap<>();
    private final HttpClient nodeClient;
    private final Map<String, ScrubProgress> scrubs = new HashMap<>();
    private String scrubNamespace = "";
    private long epoch = 1;

    public StorageEngine(Path directory) throws IOException {
        this(directory, List.of(), "");
    }

    public StorageEngine(Path directory, List<URI> remoteNodes, String token) throws IOException {
        this(directory, remoteNodes, token, "lru");
    }

    public StorageEngine(Path directory, List<URI> remoteNodes, String token, String cachePolicy) throws IOException {
        this(directory, remoteNodes, token, cachePolicy, "fixed");
    }

    public StorageEngine(Path directory, List<URI> remoteNodes, String token, String cachePolicy, String chunkingMode) throws IOException {
        this(directory, remoteNodes, token, cachePolicy, chunkingMode, 3);
    }

    public StorageEngine(Path directory, List<URI> remoteNodes, String token, String cachePolicy, String chunkingMode, int localNodes) throws IOException {
        this.cachePolicy = cachePolicy;
        this.chunkingMode = chunkingMode;
        chunker = Chunker.forMode(chunkingMode);
        cache = switch (cachePolicy) {
            case "lru" -> new LruCache<>(128);
            case "lfu" -> new LfuCache<>(128);
            default -> throw new IllegalArgumentException("Cache policy must be lru or lfu");
        };
        List<URI> origins = remoteNodes.stream().map(RemoteReplicaNode::canonicalOrigin).toList();
        int nodeCount = origins.isEmpty() ? localNodes : origins.size();
        if (nodeCount < REPLICAS || nodeCount > 8 || origins.stream().distinct().count() != origins.size()) {
            throw new IllegalArgumentException("Configure two to eight distinct storage nodes");
        }
        root = directory.toAbsolutePath().normalize();
        Files.createDirectories(root);
        lockChannel = FileChannel.open(root.resolve("engine.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        nodeClient = remoteNodes.isEmpty() ? null : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            processLock = lockChannel.tryLock();
            if (processLock == null) throw new IOException("Storage directory already in use");
            metadata = new MetadataStore(root);
            membershipStore = new MembershipStore(root);
            index = metadata.load();
            index.range("", "\uffff").forEach(entry -> membership.add(entry.getKey()));
            List<String> ids = java.util.stream.IntStream.rangeClosed(1, nodeCount).mapToObj(number -> "keel-0" + number).toList();
            var membershipState = membershipStore.load(ids);
            epoch = membershipState.epoch();
            nodes.putAll(membershipState.nodes());
            for (int i = 0; i < ids.size(); i++) {
                String node = ids.get(i);
                ReplicaNode replica = remoteNodes.isEmpty() ? new ReplicaNode.Local(root.resolve(node))
                        : new RemoteReplicaNode(origins.get(i), token, nodeClient);
                replicas.put(node, replica);
            }
            membershipStore.save(epoch, nodes);
        } catch (IOException | RuntimeException ex) {
            lockChannel.close();
            if (nodeClient != null) nodeClient.close();
            throw ex;
        }
    }

    public static void validateNamespace(String namespace) {
        if (namespace == null || !namespace.matches("[a-z][a-z0-9-]{0,31}")) {
            throw new EngineException(INVALID, "Namespace must contain 1–32 lowercase letters, digits or hyphens");
        }
    }

    public static void validateName(String name) {
        if (name == null || name.length() > 128 || !name.matches("[A-Za-z0-9][A-Za-z0-9 ._()-]*")
                || name.endsWith(" ") || name.endsWith(".")) {
            throw new EngineException(INVALID, "Object name must be 1–128 safe filename characters");
        }
    }

    public synchronized Manifest put(String namespace, String name, InputStream input, long expected, UUID operation) throws IOException {
        String key = key(namespace, name);
        List<Manifest> history = history(key);
        Manifest replay = replay(history, operation);
        HashRing ring = null;
        if (replay == null) {
            checkCommit(history, expected, key);
            ring = writableRing();
        }
        long available = NAMESPACE_QUOTA - logicalBytes(namespace);
        var digest = Content.digest();
        var chunks = new ArrayList<Manifest.Chunk>();
        long size = 0;
        Set<String> referenced = replay == null ? references(namespace).keySet() : Set.of();
        var created = new ArrayList<ReplicaLocation>();
        InputStream buffered = new BufferedInputStream(input, 64 * 1024);
        try {
            for (byte[] bytes = chunker.next(buffered); bytes.length > 0; bytes = chunker.next(buffered)) {
                size += bytes.length;
                if (size > Content.MAX_OBJECT_BYTES || (replay == null && size > available)) {
                    throw new EngineException(TOO_LARGE, "Object or namespace storage limit exceeded");
                }
                digest.update(bytes);
                String id = Content.chunkId(namespace, bytes);
                if (replay == null) {
                    for (String node : ring.place(id, REPLICAS)) {
                        if (!referenced.contains(id)) created.add(new ReplicaLocation(node, id));
                        writeReplica(node, namespace, id, bytes);
                    }
                }
                chunks.add(new Manifest.Chunk(id, bytes.length));
            }
            String sha256 = Content.hex(digest.digest());
            if (replay != null) {
                if (replay.deleted() || replay.restoredFrom() != null || !replay.sha256().equals(sha256) || replay.size() != size
                        || replay.version() != expected + 1) throw new EngineException(CONFLICT, "Operation ID already used for a different request");
                return replay;
            }
            Manifest manifest = new Manifest(expected + 1, operation, timestamp(), size, sha256,
                    Content.merkleRoot(chunks.stream().map(Manifest.Chunk::id).toList()), chunks, false, null);
            commit(key, history, manifest);
            return manifest;
        } catch (IOException | RuntimeException ex) {
            for (ReplicaLocation replica : created) {
                try { replicas.get(replica.node()).delete(namespace, replica.id()); }
                catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            }
            throw ex;
        }
    }

    public synchronized Manifest delete(String namespace, String name, long expected, UUID operation) throws IOException {
        String key = key(namespace, name);
        List<Manifest> history = history(key);
        Manifest replay = replay(history, operation);
        if (replay != null) {
            if (!replay.deleted() || replay.version() != expected + 1) throw new EngineException(CONFLICT, "Operation ID already used");
            return replay;
        }
        checkCommit(history, expected, key);
        if (history.isEmpty() || history.getLast().deleted()) throw new EngineException(NOT_FOUND, "Object not found");
        Manifest manifest = new Manifest(expected + 1, operation, timestamp(), 0, EMPTY_HASH, EMPTY_HASH, List.of(), true, null);
        commit(key, history, manifest);
        return manifest;
    }

    public synchronized Manifest restore(String namespace, String name, long version, long expected, UUID operation) throws IOException {
        String key = key(namespace, name);
        List<Manifest> history = history(key);
        Manifest replay = replay(history, operation);
        if (replay != null) {
            if (!Long.valueOf(version).equals(replay.restoredFrom()) || replay.version() != expected + 1) {
                throw new EngineException(CONFLICT, "Operation ID already used");
            }
            return replay;
        }
        checkCommit(history, expected, key);
        Manifest source = find(history, version);
        if (source.deleted()) throw new EngineException(NOT_FOUND, "Deleted version cannot be restored");
        if (logicalBytes(namespace) + source.size() > NAMESPACE_QUOTA) throw new EngineException(TOO_LARGE, "Namespace storage limit exceeded");
        HashRing ring = writableRing();
        for (var chunk : source.chunks()) {
            byte[] bytes = readAny(namespace, chunk);
            for (String node : ring.place(chunk.id(), REPLICAS)) writeReplica(node, namespace, chunk.id(), bytes);
        }
        Manifest manifest = new Manifest(expected + 1, operation, timestamp(), source.size(), source.sha256(),
                source.merkleRoot(), source.chunks(), false, version);
        commit(key, history, manifest);
        return manifest;
    }

    public synchronized Download download(String namespace, String name, Long version) throws IOException {
        List<Manifest> history = history(key(namespace, name));
        Manifest manifest = version == null ? latest(history) : find(history, version);
        if (manifest.deleted()) throw new EngineException(NOT_FOUND, "Object version is deleted");
        byte[] bytes = new byte[(int) manifest.size()];
        int offset = 0;
        for (var chunk : manifest.chunks()) {
            byte[] data = readAny(namespace, chunk);
            System.arraycopy(data, 0, bytes, offset, data.length);
            offset += data.length;
        }
        if (!Content.hash(bytes).equals(manifest.sha256())) throw new EngineException(UNAVAILABLE, "Object integrity verification failed");
        return new Download(manifest, bytes);
    }

    public synchronized List<Manifest> versions(String namespace, String name) {
        List<Manifest> history = history(key(namespace, name));
        if (history.isEmpty()) throw new EngineException(NOT_FOUND, "Object not found");
        return history.reversed();
    }

    public synchronized List<VersionSummary> versionSummaries(String namespace, String name) {
        return versions(namespace, name).stream().map(manifest -> new VersionSummary(manifest.version(), manifest.created(),
                manifest.size(), manifest.sha256(), manifest.merkleRoot(), manifest.chunks().size(), manifest.deleted(), manifest.restoredFrom())).toList();
    }

    public synchronized ChunkProof proof(String namespace, String name, long version, int chunkIndex) {
        Manifest manifest = find(history(key(namespace, name)), version);
        if (chunkIndex < 0 || chunkIndex >= manifest.chunks().size()) throw new EngineException(INVALID, "Chunk index is outside the manifest");
        var tree = new MerkleTree(manifest.chunks().stream().map(Manifest.Chunk::id).toList());
        var proof = tree.proof(chunkIndex);
        String id = manifest.chunks().get(chunkIndex).id();
        return new ChunkProof(id, manifest.merkleRoot(), proof, MerkleTree.verify(id, manifest.merkleRoot(), proof));
    }

    public synchronized int prune(String namespace, String name, long expected, int keep) throws IOException {
        String key = key(namespace, name);
        List<Manifest> history = history(key);
        if (latest(history).version() != expected) throw new EngineException(CONFLICT, "Object changed. Refresh and retry with its current version");
        if (keep < 1 || keep > MetadataStore.MAX_VERSIONS) throw new EngineException(INVALID, "Keep between 1 and 100 versions");
        int removed = Math.max(0, history.size() - keep);
        if (removed > 0) persistHistory(key, List.copyOf(history.subList(removed, history.size())));
        return removed;
    }

    public synchronized List<ObjectSummary> list(String namespace, String query, boolean includeDeleted) {
        validateNamespace(namespace);
        String search = query == null ? "" : query.toLowerCase(java.util.Locale.ROOT);
        if (search.length() > 128) throw new EngineException(INVALID, "Search is too long");
        var result = new ArrayList<ObjectSummary>();
        for (var entry : index.range(namespace + "/", namespace + "0")) {
            String name = entry.getKey().substring(namespace.length() + 1);
            Manifest manifest = entry.getValue().getLast();
            if ((includeDeleted || !manifest.deleted()) && name.toLowerCase(java.util.Locale.ROOT).contains(search)) {
                result.add(new ObjectSummary(name, manifest.version(), manifest.size(), manifest.created(), manifest.sha256(),
                        manifest.chunks().size(), manifest.deleted()));
            }
        }
        return List.copyOf(result);
    }

    public synchronized Overview overview(String namespace) throws IOException {
        validateNamespace(namespace);
        var live = list(namespace, "", false);
        Map<String, Manifest.Chunk> chunks = references(namespace);
        long logical = logicalBytes(namespace);
        long unique = chunks.values().stream().mapToLong(Manifest.Chunk::size).sum();
        var nodeStats = new ArrayList<NodeStatus>();
        long physical = 0;
        int degraded = 0;
        Map<String, Integer> valid = new HashMap<>();
        Map<String, List<String>> observed = new LinkedHashMap<>();
        Map<String, Long> storedByNode = new HashMap<>();
        Map<String, Integer> quarantined = new HashMap<>();
        var onlineNodes = new ArrayList<String>();
        for (String node : nodes.keySet()) {
            long stored = 0;
            var verified = new ArrayList<String>();
            boolean online = nodes.get(node);
            try {
                Map<String, Long> inventory = replicas.get(node).inventory(namespace);
                for (var chunk : chunks.values()) {
                    stored += inventory.getOrDefault(chunk.id(), 0L);
                    if (online && inventory.containsKey(chunk.id()) && readVerified(node, namespace, chunk) != null) {
                        verified.add(chunk.id());
                    }
                }
                quarantined.put(node, replicas.get(node).quarantined(namespace));
            } catch (IOException ex) {
                online = false;
            }
            if (online) {
                onlineNodes.add(node);
                verified.forEach(id -> valid.merge(id, 1, Integer::sum));
            } else verified.clear();
            physical += stored;
            observed.put(node, verified);
            storedByNode.put(node, stored);
        }
        for (String id : chunks.keySet()) if (valid.getOrDefault(id, 0) < REPLICAS) degraded++;
        var desired = new HashMap<String, List<String>>();
        nodes.keySet().forEach(node -> desired.put(node, new ArrayList<>()));
        HashRing ring = new HashRing(onlineNodes, 64);
        for (String chunk : chunks.keySet()) for (String node : ring.place(chunk, REPLICAS)) desired.get(node).add(chunk);
        for (String node : nodes.keySet()) {
            List<String> actual = observed.get(node);
            List<String> expected = desired.get(node);
            Set<String> actualSet = Set.copyOf(actual);
            Set<String> expectedSet = Set.copyOf(expected);
            int missing = (int) expected.stream().filter(id -> !actualSet.contains(id)).count();
            int excess = (int) actual.stream().filter(id -> !expectedSet.contains(id)).count();
            nodeStats.add(new NodeStatus(node, onlineNodes.contains(node), actual.size(), storedByNode.get(node), expected.size(),
                    missing, excess, Content.merkleRoot(expected), Content.merkleRoot(actual), quarantined.getOrDefault(node, 0)));
        }
        return new Overview(live.size(), logical, unique, physical, chunks.size(), degraded, epoch, List.copyOf(nodeStats), nodeClient != null,
                NAMESPACE_QUOTA, chunkingMode, scrubStatus(namespace));
    }

    public synchronized void setNodeOnline(String node, boolean online) throws IOException { setNodeOnline(node, online, null); }

    public synchronized void setNodeOnline(String node, boolean online, Long expectedEpoch) throws IOException {
        if (!nodes.containsKey(node)) throw new EngineException(NOT_FOUND, "Node not found");
        if (expectedEpoch != null && expectedEpoch != epoch) throw new EngineException(CONFLICT, "Membership changed. Refresh node health and retry");
        if (nodes.get(node) != online) {
            var updated = new LinkedHashMap<>(nodes);
            updated.put(node, online);
            long nextEpoch = Math.incrementExact(epoch);
            membershipStore.save(nextEpoch, updated);
            nodes.put(node, online);
            epoch = nextEpoch;
        }
    }

    public synchronized RepairResult repair(String namespace) throws IOException {
        validateNamespace(namespace);
        int repaired = 0;
        int unavailable = 0;
        int relocated = 0;
        HashRing ring = writableRing();
        for (var chunk : references(namespace).values()) {
            RepairResult result = repairChunk(namespace, chunk, ring);
            repaired += result.repairedReplicas();
            unavailable += result.unavailableChunks();
            relocated += result.relocatedReplicas();
        }
        return new RepairResult(repaired, unavailable, relocated);
    }

    private RepairResult repairChunk(String namespace, Manifest.Chunk chunk, HashRing ring) throws IOException {
        byte[] valid;
        try { valid = readAny(namespace, chunk); }
        catch (EngineException ex) { return new RepairResult(0, 1, 0); }
        int repaired = 0;
        int relocated = 0;
        List<String> targets = ring.place(chunk.id(), REPLICAS);
        for (String node : targets) {
            if (readVerified(node, namespace, chunk) == null) {
                writeReplica(node, namespace, chunk.id(), valid);
                repaired++;
            }
        }
        // Remove an extra copy only after independently verifying both current targets.
        for (String node : targets) if (readVerified(node, namespace, chunk) == null) return new RepairResult(repaired, 1, 0);
        for (String node : nodes.keySet()) {
            if (nodes.get(node) && !targets.contains(node) && replicas.get(node).healthy()
                    && replicas.get(node).delete(namespace, chunk.id())) relocated++;
        }
        return new RepairResult(repaired, 0, relocated);
    }

    public synchronized ScrubStatus scrub(String namespace, int batchSize) {
        validateNamespace(namespace);
        if (batchSize < 1 || batchSize > 128) throw new EngineException(INVALID, "Scrub batch must contain 1–128 chunks");
        ScrubProgress progress = scrubs.computeIfAbsent(namespace, ignored -> new ScrubProgress());
        if (progress.cursor == null) progress.reset();
        progress.lastRun = timestamp();
        HashRing ring;
        try { ring = writableRing(); }
        catch (EngineException ex) { progress.deferred = true; return progress.status(); }
        progress.deferred = false;
        var remaining = references(namespace).entrySet().stream()
                .filter(entry -> progress.cursor == null || entry.getKey().compareTo(progress.cursor) > 0)
                .limit((long) batchSize + 1).toList();
        for (var entry : remaining.stream().limit(batchSize).toList()) {
            try {
                RepairResult result = repairChunk(namespace, entry.getValue(), ring);
                progress.repaired += result.repairedReplicas();
                progress.unavailable += result.unavailableChunks();
                progress.relocated += result.relocatedReplicas();
            } catch (IOException ex) { progress.unavailable++; }
            progress.cursor = entry.getKey();
            progress.checked++;
        }
        if (remaining.size() <= batchSize) {
            progress.cursor = null;
            progress.completed = timestamp();
        }
        return progress.status();
    }

    public synchronized void scrubNext(int batchSize) {
        List<String> namespaces = index.range("", "\uffff").stream()
                .map(entry -> entry.getKey().substring(0, entry.getKey().indexOf('/'))).distinct().toList();
        if (namespaces.isEmpty()) return;
        String namespace = namespaces.stream().filter(name -> name.compareTo(scrubNamespace) > 0).findFirst().orElse(namespaces.getFirst());
        scrub(namespace, batchSize);
        scrubNamespace = namespace;
    }

    public synchronized ScrubStatus scrubStatus(String namespace) {
        validateNamespace(namespace);
        ScrubProgress progress = scrubs.get(namespace);
        return progress == null ? new ScrubProgress().status() : progress.status();
    }

    public synchronized List<NodeCapacity> capacities() {
        var result = new ArrayList<NodeCapacity>();
        for (var entry : replicas.entrySet()) {
            try {
                ReplicaNode.Capacity capacity = entry.getValue().capacity();
                result.add(new NodeCapacity(entry.getKey(), capacity.totalBytes(), capacity.availableBytes(), true));
            } catch (IOException ex) { result.add(new NodeCapacity(entry.getKey(), 0, 0, false)); }
        }
        return List.copyOf(result);
    }

    public synchronized int collectGarbage(String namespace) throws IOException {
        validateNamespace(namespace);
        Set<String> referenced = references(namespace).keySet();
        int removed = 0;
        for (String node : nodes.keySet()) {
            if (!nodes.get(node)) continue;
            ReplicaNode replica = replicas.get(node);
            if (!replica.healthy()) continue;
            for (String id : replica.inventory(namespace).keySet()) {
                if (!referenced.contains(id) && replica.delete(namespace, id)) removed++;
            }
        }
        return removed;
    }

    private Map<String, Manifest.Chunk> references(String namespace) {
        var chunks = new TreeMap<String, Manifest.Chunk>();
        for (var entry : index.range(namespace + "/", namespace + "0")) {
            for (Manifest version : entry.getValue()) {
                for (var chunk : version.chunks()) chunks.put(chunk.id(), chunk);
            }
        }
        return chunks;
    }

    private long logicalBytes(String namespace) {
        return index.range(namespace + "/", namespace + "0").stream().flatMap(entry -> entry.getValue().stream())
                .mapToLong(Manifest::size).sum();
    }

    private void checkCommit(List<Manifest> history, long expected, String key) {
        long current = history.isEmpty() ? 0 : history.getLast().version();
        if (expected < 0 || expected != current) throw new EngineException(CONFLICT, "Object changed. Refresh and retry with its current version");
        if (current >= Manifest.MAX_VERSION) throw new EngineException(TOO_LARGE, "Object version limit reached");
        if (history.size() >= MetadataStore.MAX_VERSIONS || (history.isEmpty() && index.size() >= MetadataStore.MAX_OBJECTS)) {
            throw new EngineException(TOO_LARGE, "Object history or metadata limit reached");
        }
    }

    private void commit(String key, List<Manifest> history, Manifest manifest) throws IOException {
        var updated = new ArrayList<>(history);
        updated.add(manifest);
        persistHistory(key, List.copyOf(updated));
    }

    private void persistHistory(String key, List<Manifest> immutable) throws IOException {
        var snapshot = BPlusTree.restore(MetadataStore.FANOUT, index.pages());
        snapshot.put(key, immutable);
        metadata.save(snapshot);
        index = snapshot;
        membership.add(key);
        cache.remove(key);
    }

    private List<Manifest> history(String key) {
        List<Manifest> result = cache.get(key);
        if (result == null) {
            if (!membership.mightContain(key)) return List.of();
            result = index.get(key);
            if (result == null) return List.of();
            cache.put(key, result);
        }
        return result;
    }

    private static Manifest replay(List<Manifest> history, UUID operation) {
        if (operation == null) throw new EngineException(INVALID, "Operation ID is required");
        return history.stream().filter(version -> version.operation().equals(operation)).findFirst().orElse(null);
    }

    private static Manifest latest(List<Manifest> history) {
        if (history.isEmpty()) throw new EngineException(NOT_FOUND, "Object not found");
        return history.getLast();
    }

    private static Instant timestamp() { return Instant.ofEpochMilli(System.currentTimeMillis()); }

    private static Manifest find(List<Manifest> history, long version) {
        return history.stream().filter(manifest -> manifest.version() == version).findFirst()
                .orElseThrow(() -> new EngineException(NOT_FOUND, "Version not found"));
    }

    private static String key(String namespace, String name) {
        validateNamespace(namespace);
        validateName(name);
        return namespace + "/" + name;
    }

    private HashRing writableRing() {
        List<String> available = nodes.keySet().stream().filter(node -> nodes.get(node) && replicas.get(node).healthy()).toList();
        if (available.size() < REPLICAS) {
            throw new EngineException(UNAVAILABLE, "At least two nodes must be online to commit replicas");
        }
        return new HashRing(available, 64);
    }

    private byte[] readVerified(String node, String namespace, Manifest.Chunk chunk) throws IOException {
        byte[] bytes = replicas.get(node).read(namespace, chunk.id());
        return bytes != null && bytes.length == chunk.size() && Content.chunkId(namespace, bytes).equals(chunk.id()) ? bytes : null;
    }

    private byte[] readAny(String namespace, Manifest.Chunk chunk) throws IOException {
        for (String node : nodes.keySet()) {
            if (!nodes.get(node)) continue;
            try {
                byte[] bytes = readVerified(node, namespace, chunk);
                if (bytes != null) return bytes;
            } catch (IOException ignored) {
                // An unreadable replica does not prevent trying another node.
            }
        }
        throw new EngineException(UNAVAILABLE, "No verified online replica for a required chunk");
    }

    private void writeReplica(String node, String namespace, String id, byte[] bytes) throws IOException {
        var chunk = new Manifest.Chunk(id, bytes.length);
        byte[] existing = readVerified(node, namespace, chunk);
        if (existing != null) {
            if (!Arrays.equals(existing, bytes)) throw new EngineException(CONFLICT, "Content identity collision");
            return;
        }
        replicas.get(node).write(namespace, id, bytes);
    }

    @Override
    public synchronized void close() throws IOException {
        processLock.release();
        lockChannel.close();
        if (nodeClient != null) nodeClient.close();
    }

    private record ReplicaLocation(String node, String id) {}
    public record Download(Manifest manifest, byte[] bytes) {}
    public record ObjectSummary(String name, long version, long size, Instant created, String sha256, int chunks, boolean deleted) {}
    public record VersionSummary(long version, Instant created, long size, String sha256, String merkleRoot,
                                 int chunkCount, boolean deleted, Long restoredFrom) {}
    public record NodeStatus(String id, boolean online, int verifiedChunks, long storedBytes, int expectedChunks,
                             int missingChunks, int excessChunks, String expectedRoot, String verifiedRoot, int quarantinedChunks) {}
    public record Overview(int objects, long logicalBytes, long uniqueBytes, long physicalBytes, int uniqueChunks,
                           int degradedChunks, long membershipEpoch, List<NodeStatus> nodes, boolean networked,
                           long quotaBytes, String chunkingMode, ScrubStatus scrub) {}
    public record RepairResult(int repairedReplicas, int unavailableChunks, int relocatedReplicas) {}
    public record ChunkProof(String chunkId, String root, MerkleTree.Proof proof, boolean verified) {}
    public synchronized CacheStatus cacheStatus() { return new CacheStatus(cachePolicy, cache.hits(), cache.misses(), 128); }
    public record CacheStatus(String policy, long hits, long misses, int capacity) {}
    public record NodeCapacity(String id, long totalBytes, long availableBytes, boolean available) {}
    public record ScrubStatus(Instant lastRun, Instant lastCompleted, int checkedChunks, int repairedReplicas,
                              int unavailableChunks, int relocatedReplicas, boolean inProgress, boolean deferred) {}

    private static final class ScrubProgress {
        String cursor;
        Instant lastRun;
        Instant completed;
        int checked;
        int repaired;
        int unavailable;
        int relocated;
        boolean deferred;

        void reset() { checked = 0; repaired = 0; unavailable = 0; relocated = 0; }
        ScrubStatus status() { return new ScrubStatus(lastRun, completed, checked, repaired, unavailable, relocated, cursor != null, deferred); }
    }
}
