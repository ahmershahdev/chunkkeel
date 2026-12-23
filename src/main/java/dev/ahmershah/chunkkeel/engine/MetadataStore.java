package dev.ahmershah.chunkkeel.engine;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

final class MetadataStore {
    static final int MAX_OBJECTS = 2_000;
    static final int MAX_VERSIONS = 100;
    private static final int MAX_SNAPSHOT = 64 * 1024 * 1024;
    private static final int LEGACY_MAGIC = 0x434B3031;
    private static final int PAGE_MAGIC = 0x434B3032;
    static final int FANOUT = 32;
    static final int PAGE_SIZE = 8192;
    private final Path file;

    MetadataStore(Path root) { file = root.resolve("manifests.ck"); }

    BPlusTree<String, List<Manifest>> load() throws IOException {
        if (!Files.exists(file)) return new BPlusTree<>(FANOUT);
        if (Files.size(file) > MAX_SNAPSHOT || Files.size(file) < 40) throw new IOException("Invalid metadata size");
        byte[] snapshot = Files.readAllBytes(file);
        byte[] payload = Arrays.copyOf(snapshot, snapshot.length - 32);
        if (!Arrays.equals(Content.digest().digest(payload), Arrays.copyOfRange(snapshot, payload.length, snapshot.length))) {
            throw new IOException("Metadata checksum mismatch");
        }
        try (var input = new DataInputStream(new BufferedInputStream(new ByteArrayInputStream(payload)))) {
            return switch (input.readInt()) {
                case LEGACY_MAGIC -> readLegacy(input);
                case PAGE_MAGIC -> readPages(input);
                default -> throw new IOException("Unsupported metadata format");
            };
        } catch (IllegalArgumentException | EngineException ex) {
            throw new IOException("Invalid metadata record", ex);
        }
    }

    private BPlusTree<String, List<Manifest>> readLegacy(DataInputStream input) throws IOException {
        var tree = new BPlusTree<String, List<Manifest>>(FANOUT);
        int count = bounded(input.readInt(), MAX_OBJECTS);
        for (int i = 0; i < count; i++) {
            String key = readKey(input);
            if (tree.get(key) != null) throw new IOException("Duplicate metadata key");
            tree.put(key, readHistory(input));
        }
        if (input.read() != -1) throw new IOException("Trailing metadata");
        return tree;
    }

    private BPlusTree<String, List<Manifest>> readPages(DataInputStream input) throws IOException {
        if (input.readInt() != FANOUT || input.readInt() != PAGE_SIZE) throw new IOException("Invalid index page format");
        int count = bounded(input.readInt(), MAX_OBJECTS * 2 + 1);
        int blobSize = bounded(input.readInt(), MAX_SNAPSHOT);
        if (count == 0 || (long) count * PAGE_SIZE + blobSize != input.available()) throw new IOException("Invalid index page section size");
        byte[] pageData = input.readNBytes(count * PAGE_SIZE);
        byte[] values = input.readNBytes(blobSize);
        int nextOffset = 0;
        var pages = new ArrayList<BPlusTree.Page<String, List<Manifest>>>();
        for (int i = 0; i < count; i++) {
            try (var page = new DataInputStream(new ByteArrayInputStream(pageData, i * PAGE_SIZE, PAGE_SIZE))) {
                int type = page.readUnsignedByte();
                if (type > 1) throw new IOException("Invalid index page type");
                boolean leaf = type == 1;
                int keysCount = bounded(page.readInt(), FANOUT - 1);
                int next = page.readInt();
                var keys = new ArrayList<String>();
                var histories = new ArrayList<List<Manifest>>();
                var children = new ArrayList<Integer>();
                for (int j = 0; j < keysCount; j++) {
                    keys.add(readKey(page));
                    if (leaf) {
                        int offset = page.readInt();
                        int length = page.readInt();
                        if (offset != nextOffset || length <= 0 || length > blobSize - offset) throw new IOException("Invalid manifest value range");
                        try (var value = new DataInputStream(new ByteArrayInputStream(values, offset, length))) {
                            histories.add(readHistory(value));
                            if (value.read() != -1) throw new IOException("Trailing manifest value");
                        }
                        nextOffset += length;
                    }
                }
                if (!leaf) for (int j = 0; j <= keysCount; j++) children.add(page.readInt());
                pages.add(new BPlusTree.Page<>(leaf, keys, histories, children, next));
            }
        }
        if (nextOffset != blobSize) throw new IOException("Unreferenced manifest values");
        var tree = BPlusTree.restore(FANOUT, pages);
        if (tree.size() > MAX_OBJECTS) throw new IOException("Metadata object limit exceeded");
        return tree;
    }

    void save(BPlusTree<String, List<Manifest>> tree) throws IOException {
        var pages = tree.pages();
        var pageData = new ByteArrayOutputStream();
        var values = new ByteArrayOutputStream();
        for (var page : pages) {
            var bytes = new ByteArrayOutputStream(PAGE_SIZE);
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(page.leaf() ? 1 : 0);
                out.writeInt(page.keys().size());
                out.writeInt(page.next());
                for (int i = 0; i < page.keys().size(); i++) {
                    out.writeUTF(page.keys().get(i));
                    if (page.leaf()) {
                        int offset = values.size();
                        var value = new DataOutputStream(values);
                        List<Manifest> history = page.values().get(i);
                        value.writeInt(history.size());
                        for (Manifest manifest : history) writeManifest(value, manifest);
                        out.writeInt(offset);
                        out.writeInt(values.size() - offset);
                    }
                }
                for (int child : page.children()) out.writeInt(child);
            }
            if (bytes.size() > PAGE_SIZE) throw new IOException("Metadata page capacity exceeded");
            bytes.writeTo(pageData);
            pageData.write(new byte[PAGE_SIZE - bytes.size()]);
            if ((long) pageData.size() + values.size() + 52 > MAX_SNAPSHOT) throw new IOException("Metadata capacity exceeded");
        }
        var snapshot = new ByteArrayOutputStream(pageData.size() + values.size() + 52);
        try (var out = new DataOutputStream(snapshot)) {
            out.writeInt(PAGE_MAGIC);
            out.writeInt(FANOUT);
            out.writeInt(PAGE_SIZE);
            out.writeInt(pages.size());
            out.writeInt(values.size());
            pageData.writeTo(out);
            values.writeTo(out);
        }
        snapshot.write(Content.digest().digest(snapshot.toByteArray()));
        AtomicFiles.write(file, snapshot.toByteArray());
    }

    private static String readKey(DataInputStream input) throws IOException {
        String key = input.readUTF();
        String[] parts = key.split("/", 2);
        if (parts.length != 2) throw new IOException("Invalid metadata key");
        StorageEngine.validateNamespace(parts[0]);
        StorageEngine.validateName(parts[1]);
        return key;
    }

    private static List<Manifest> readHistory(DataInputStream input) throws IOException {
        int versions = bounded(input.readInt(), MAX_VERSIONS);
        if (versions == 0) throw new IOException("Empty history");
        var history = new ArrayList<Manifest>();
        for (int j = 0; j < versions; j++) {
            Manifest manifest = readManifest(input);
            if (!history.isEmpty() && manifest.version() <= history.getLast().version()) throw new IOException("Invalid version sequence");
            history.add(manifest);
        }
        return List.copyOf(history);
    }

    private static Manifest readManifest(DataInputStream in) throws IOException {
        long version = in.readLong();
        UUID operation = new UUID(in.readLong(), in.readLong());
        Instant created = Instant.ofEpochMilli(in.readLong());
        long size = in.readLong();
        String sha256 = in.readUTF();
        String merkle = in.readUTF();
        boolean deleted = in.readBoolean();
        long restoredFrom = in.readLong();
        int count = bounded(in.readInt(), (int) (Content.MAX_OBJECT_BYTES / Chunker.MIN_ROLLING_CHUNK));
        var chunks = new ArrayList<Manifest.Chunk>();
        for (int i = 0; i < count; i++) chunks.add(new Manifest.Chunk(in.readUTF(), in.readInt()));
        return new Manifest(version, operation, created, size, sha256, merkle, chunks, deleted, restoredFrom == 0 ? null : restoredFrom);
    }

    private static void writeManifest(DataOutputStream out, Manifest manifest) throws IOException {
        out.writeLong(manifest.version());
        out.writeLong(manifest.operation().getMostSignificantBits());
        out.writeLong(manifest.operation().getLeastSignificantBits());
        out.writeLong(manifest.created().toEpochMilli());
        out.writeLong(manifest.size());
        out.writeUTF(manifest.sha256());
        out.writeUTF(manifest.merkleRoot());
        out.writeBoolean(manifest.deleted());
        out.writeLong(manifest.restoredFrom() == null ? 0 : manifest.restoredFrom());
        out.writeInt(manifest.chunks().size());
        for (var chunk : manifest.chunks()) {
            out.writeUTF(chunk.id());
            out.writeInt(chunk.size());
        }
    }

    private static int bounded(int count, int max) throws IOException {
        if (count < 0 || count > max) throw new IOException("Invalid metadata count");
        return count;
    }

}
