package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MetadataValidationTest {
    @TempDir Path root;
    private final String empty = Content.hash(new byte[0]);
    private final String identity = Content.hash(new byte[]{1});
    private final UUID operation = UUID.randomUUID();
    private final Instant created = Instant.EPOCH;

    @Test void validatesManifestDimensionsIntegrityAndLifecycle() {
        var chunk = new Manifest.Chunk(identity, 1);
        var chunks = List.of(chunk);
        assertThrows(IllegalArgumentException.class, () -> new Manifest(0, operation, created, 1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(Manifest.MAX_VERSION + 1, operation, created, 1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, null, created, 1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, null, 1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, -1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, Content.MAX_OBJECT_BYTES + 1, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 1, "bad", identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 1, identity, "bad", chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 2, identity, identity, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 1, identity, empty, chunks, false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 0, identity, empty, List.of(), false, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, operation, created, 1, identity, identity, chunks, true, null));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(2, operation, created, 0, empty, empty, List.of(), true, 1L));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(2, operation, created, 1, identity, identity, chunks, false, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Manifest(2, operation, created, 1, identity, identity, chunks, false, 2L));
        assertThrows(IllegalArgumentException.class, () -> new Manifest.Chunk(null, 1));
        assertThrows(IllegalArgumentException.class, () -> new Manifest.Chunk(identity, 0));
        assertThrows(IllegalArgumentException.class, () -> new Manifest.Chunk(identity, Content.CHUNK_SIZE + 1));
        assertEquals(1, new Manifest(2, operation, created, 1, identity, identity, chunks, false, 1L).size());
        assertFalse(Content.validId(null));
    }

    @Test void rejectsMalformedMembershipRecordsEvenWhenChecksumsMatch() throws Exception {
        var store = new MembershipStore(root);
        var file = root.resolve("membership.ck");
        Files.write(file, new byte[1025]);
        assertThrows(IOException.class, () -> store.load(List.of("keel-01")));
        Files.writeString(file, "1\n");
        assertThrows(IOException.class, () -> store.load(List.of("keel-01")));
        Files.writeString(file, "1\ninvalid\n");
        assertThrows(IOException.class, () -> store.load(List.of("keel-01")));
        for (String payload : List.of("0\nkeel-01 true", "1\nkeel-01", "1\nkeel-99 true", "1\nkeel-01 yes", "1\nkeel-01 true\nkeel-01 false")) {
            Files.writeString(file, payload + "\n" + Content.hash(payload.getBytes(StandardCharsets.US_ASCII)) + "\n");
            assertThrows(IOException.class, () -> store.load(List.of("keel-01")), payload);
        }
    }

    @Test void legacyReaderPreservesHistoryAndRejectsInvalidRecords() throws Exception {
        var store = new MetadataStore(root);
        Path file = root.resolve("manifests.ck");
        Files.write(file, new byte[39]);
        assertThrows(IOException.class, store::load);
        try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(64L * 1024 * 1024);
            channel.write(ByteBuffer.wrap(new byte[]{0}));
        }
        assertThrows(IOException.class, store::load);
        snapshot(ByteBuffer.allocate(8).putInt(0x12345678).putInt(0).array());
        assertThrows(IOException.class, store::load);
        snapshot(legacy(1, "alpha/item", 1, false, false));
        assertEquals(1, store.load().get("alpha/item").getFirst().version());
        for (byte[] invalid : List.of(
                legacy(-1, "alpha/item", 1, false, false), legacy(2001, "alpha/item", 1, false, false),
                legacy(2, "alpha/item", 1, false, false), legacy(1, "no-slash", 1, false, false),
                legacy(1, "alpha/item", 0, false, false), legacy(1, "alpha/item", 2, true, false),
                legacy(1, "alpha/item", 1, false, true))) {
            snapshot(invalid);
            assertThrows(IOException.class, store::load);
        }
    }

    @Test void pageReaderRejectsInvalidHeaderAndManifestRanges() throws Exception {
        var store = new MetadataStore(root);
        var tree = new BPlusTree<String, List<Manifest>>(MetadataStore.FANOUT);
        tree.put("alpha/item", List.of(new Manifest(1, operation, created, 0, empty, empty, List.of(), false, null)));
        store.save(tree);
        byte[] saved = Files.readAllBytes(root.resolve("manifests.ck"));
        byte[] payload = Arrays.copyOf(saved, saved.length - 32);
        int offsetPosition = 20 + 9 + 2 + "alpha/item".length();
        for (int[] change : new int[][]{{4, 31}, {8, 4096}, {12, 0}, {16, 0}, {offsetPosition, 1}, {offsetPosition + 4, 0}, {offsetPosition + 4, Integer.MAX_VALUE}}) {
            byte[] broken = payload.clone();
            ByteBuffer.wrap(broken).putInt(change[0], change[1]);
            snapshot(broken);
            assertThrows(IOException.class, store::load, Arrays.toString(change));
        }
        byte[] malformedType = payload.clone(); malformedType[20] = 2;
        snapshot(malformedType);
        assertThrows(IOException.class, store::load);
        byte[] extraValue = Arrays.copyOf(payload, payload.length + 1);
        ByteBuffer.wrap(extraValue).putInt(16, ByteBuffer.wrap(payload).getInt(16) + 1);
        snapshot(extraValue);
        assertThrows(IOException.class, store::load);
        ByteBuffer.wrap(extraValue).putInt(offsetPosition + 4, ByteBuffer.wrap(payload).getInt(offsetPosition + 4) + 1);
        snapshot(extraValue);
        assertThrows(IOException.class, store::load);
    }

    @Test void enforcesSnapshotAndIndexCapacityLimits() throws Exception {
        var store = new MetadataStore(root);
        var oversizedKey = new BPlusTree<String, List<Manifest>>(MetadataStore.FANOUT);
        var manifest = new Manifest(1, operation, created, 0, empty, empty, List.of(), false, null);
        oversizedKey.put("a".repeat(MetadataStore.PAGE_SIZE), List.of(manifest));
        assertThrows(IOException.class, () -> store.save(oversizedKey));
        var manyKeys = new BPlusTree<String, List<Manifest>>(MetadataStore.FANOUT);
        for (int i = 0; i <= MetadataStore.MAX_OBJECTS; i++) manyKeys.put("alpha/item-" + i, List.of(manifest));
        store.save(manyKeys);
        assertThrows(IOException.class, store::load);
        List<Manifest.Chunk> chunkReferences = java.util.Collections.nCopies(1024, new Manifest.Chunk(identity, 65536));
        String merkle = Content.merkleRoot(chunkReferences.stream().map(Manifest.Chunk::id).toList());
        var versions = new ArrayList<Manifest>();
        for (int i = 1; i <= 100; i++) versions.add(new Manifest(i, UUID.randomUUID(), created, Content.MAX_OBJECT_BYTES, identity, merkle, chunkReferences, false, null));
        var large = new BPlusTree<String, List<Manifest>>(MetadataStore.FANOUT);
        for (int i = 0; i < 12; i++) large.put("alpha/large-" + i, versions);
        assertThrows(IOException.class, () -> store.save(large));
    }

    private void snapshot(byte[] payload) throws IOException {
        var output = new ByteArrayOutputStream();
        output.write(payload);
        output.write(Content.digest().digest(payload));
        Files.write(root.resolve("manifests.ck"), output.toByteArray());
    }

    private byte[] legacy(int count, String key, int versions, boolean duplicateVersion, boolean trailing) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(0x434B3031); out.writeInt(count);
            for (int i = 0; i < Math.min(count, 2); i++) {
                out.writeUTF(key); out.writeInt(versions);
                for (int j = 0; j < versions; j++) {
                    out.writeLong(duplicateVersion ? 1 : j + 1);
                    out.writeLong(operation.getMostSignificantBits()); out.writeLong(operation.getLeastSignificantBits());
                    out.writeLong(0); out.writeLong(0); out.writeUTF(empty); out.writeUTF(empty);
                    out.writeBoolean(false); out.writeLong(0); out.writeInt(0);
                }
            }
            if (trailing) out.writeByte(1);
        }
        return bytes.toByteArray();
    }
}
