package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ReplicaValidationTest {
    @TempDir Path directory;

    @Test void validatesWritesInventoryAndReadCorruption() throws Exception {
        var local = new ReplicaNode.Local(directory);
        byte[] data = {1, 2, 3};
        String id = Content.chunkId("alpha", data);
        assertThrows(IOException.class, () -> local.read("alpha", "bad"));
        assertThrows(IOException.class, () -> local.write("alpha", id, new byte[0]));
        assertThrows(IOException.class, () -> local.write("alpha", id, new byte[Content.CHUNK_SIZE + 1]));
        assertThrows(IOException.class, () -> local.write("alpha", id, new byte[]{0}));
        local.write("alpha", id, data);
        local.write("alpha", id, data);
        assertArrayEquals(data, local.read("alpha", id));
        Path scope = directory.resolve("alpha");
        Files.writeString(scope.resolve("not-a-chunk"), "unrelated");
        Files.createDirectory(scope.resolve(Content.hash(new byte[]{7})));
        assertEquals(1, local.inventory("alpha").size());
        Path chunk = scope.resolve(id);
        Files.write(chunk, new byte[0]);
        assertNull(local.read("alpha", id));
        assertEquals(1, local.quarantined("alpha"));
        Files.write(chunk, new byte[Content.CHUNK_SIZE + 1]);
        assertNull(local.read("alpha", id));
        Files.write(chunk, new byte[Content.CHUNK_SIZE + 1]);
        try (var files = Mockito.mockStatic(Files.class, Mockito.CALLS_REAL_METHODS)) {
            files.when(() -> Files.size(chunk)).thenReturn((long)Content.CHUNK_SIZE);
            assertNull(local.read("alpha", id));
        }
        assertEquals(3, local.quarantined("alpha"));
    }

    @Test void quarantineEnforcesCountAndByteBounds() throws Exception {
        var local = new ReplicaNode.Local(directory);
        byte[] data = {1};
        String id = Content.chunkId("alpha", data);
        Path scope = directory.resolve("alpha");
        Path quarantine = directory.resolve(".quarantine/alpha");
        Files.createDirectories(scope);
        Files.createDirectories(quarantine);
        Files.writeString(quarantine.resolve("unrecognized"), "unrelated");
        Files.createDirectory(quarantine.resolve("1-" + id + "-" + UUID.randomUUID() + ".bad"));
        for (int i = 0; i < 65; i++) Files.write(quarantine.resolve(i + "-" + id + "-" + UUID.randomUUID() + ".bad"), new byte[]{0});
        Files.write(scope.resolve(id), new byte[]{2});
        assertNull(local.read("alpha", id));
        assertEquals(64, local.quarantined("alpha"));
        Path overflow = scope.resolve(id);
        try (var channel = java.nio.channels.FileChannel.open(overflow, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(16L * 1024 * 1024);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));
        }
        assertNull(local.read("alpha", id));
        assertTrue(local.quarantined("alpha") < 64);
        assertTrue(Files.exists(quarantine.resolve("unrecognized")));
    }

    @Test void rejectsSymlinkedNamespaceAndQuarantinePaths() throws Exception {
        var local = new ReplicaNode.Local(directory);
        Path scope = directory.resolve("alpha");
        Path quarantine = directory.resolve(".quarantine");
        Path quarantineScope = quarantine.resolve("alpha");
        String id = Content.hash(new byte[]{1});
        try (var files = Mockito.mockStatic(Files.class, Mockito.CALLS_REAL_METHODS)) {
            files.when(() -> Files.isSymbolicLink(scope)).thenReturn(true);
            assertThrows(IOException.class, () -> local.read("alpha", id));
            files.when(() -> Files.isSymbolicLink(quarantine)).thenReturn(true);
            assertThrows(IOException.class, () -> local.quarantined("alpha"));
            files.when(() -> Files.isSymbolicLink(quarantine)).thenReturn(false);
            files.when(() -> Files.isSymbolicLink(quarantineScope)).thenReturn(true);
            assertThrows(IOException.class, () -> local.quarantined("alpha"));
        }
    }

    @Test void refusesHashCollisionWithoutReplacingOriginalBytes() throws Exception {
        var local = new ReplicaNode.Local(directory);
        byte[] original = {1}; byte[] collision = {2};
        String id = Content.chunkId("alpha", original);
        local.write("alpha", id, original);
        try (var content = Mockito.mockStatic(Content.class, Mockito.CALLS_REAL_METHODS)) {
            content.when(() -> Content.chunkId("alpha", collision)).thenReturn(id);
            assertThrows(IOException.class, () -> local.write("alpha", id, collision));
            assertArrayEquals(original, local.read("alpha", id));
        }
    }
}
