package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import dev.ahmershah.chunkkeel.engine.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.net.ServerSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class UploadScannerTest {
    @Test
    void rejectsOversizedTruncatedAndUnavailableScannerResponses() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new UploadScanner("", 0));
        assertThrows(IllegalArgumentException.class, () -> new UploadScanner("", 65536));
        new UploadScanner("", 3310).scan(new ByteArrayInputStream(new byte[]{1}));
        try (var listener = new ServerSocket(0, 3, InetAddress.getLoopbackAddress());
             var executor = Executors.newSingleThreadExecutor()) {
            listener.setSoTimeout(5000);
            var server = executor.submit(() -> {
                for (byte[] response : List.of("stream: OK\n".getBytes(StandardCharsets.US_ASCII), "stream: OK".getBytes(StandardCharsets.US_ASCII), new byte[1025])) {
                    try (var socket = listener.accept(); var stream = new DataInputStream(socket.getInputStream())) {
                        stream.readNBytes(10);
                        while (true) { int size = stream.readInt(); if (size == 0) break; stream.readNBytes(size); }
                        byte[] verdict = response.clone();
                        if (verdict.length == 1025) java.util.Arrays.fill(verdict, (byte)'x');
                        socket.getOutputStream().write(verdict);
                    }
                }
                try (var socket = listener.accept(); var stream = new DataInputStream(socket.getInputStream())) {
                    stream.readNBytes(10);
                    long received = 0;
                    try {
                        while (received < Content.MAX_OBJECT_BYTES) {
                            int size = stream.readInt(); received += stream.readNBytes(size).length;
                        }
                    } catch (java.io.EOFException ignored) { }
                    assertEquals(Content.MAX_OBJECT_BYTES, received);
                }
                return null;
            });
            var scanner = new UploadScanner(listener.getInetAddress().getHostAddress(), listener.getLocalPort());
            scanner.scan(new ByteArrayInputStream(new byte[]{1}));
            assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> scanner.scan(new ByteArrayInputStream(new byte[]{1}))).kind());
            assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> scanner.scan(new ByteArrayInputStream(new byte[]{1}))).kind());
            var input = new java.io.InputStream() {
                long left = Content.MAX_OBJECT_BYTES + 1;
                @Override public int read() { return left-- > 0 ? 0 : -1; }
                @Override public int read(byte[] buffer, int offset, int length) {
                    if (left <= 0) return -1;
                    int count = (int)Math.min(left, length);
                    java.util.Arrays.fill(buffer, offset, offset + count, (byte)0);
                    left -= count; return count;
                }
            };
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class, () -> scanner.scan(input)).kind());
            server.get();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHUNKKEEL_TEST_SCANNER_PORT", matches = "[0-9]+")
    void actualClamAvAcceptsCleanStagingAndRejectsEicar(@TempDir Path root) throws Exception {
        int port = Integer.parseInt(System.getenv("CHUNKKEEL_TEST_SCANNER_PORT"));
        var scanner = new UploadScanner("127.0.0.1", port);
        byte[] clean = "ordinary document content".getBytes(StandardCharsets.US_ASCII);
        byte[] eicar = ("X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-" + "STANDARD-ANTIVIRUS-TEST-FILE!$H+H*").getBytes(StandardCharsets.US_ASCII);
        try (var engine = new StorageEngine(root)) {
            var uploads = new UploadSessions(engine, root.toString(), scanner);
            UUID cleanId = uploads.start("operator", "clean.txt", 0, UUID.randomUUID(), clean.length, Content.hash(clean)).id();
            uploads.append("operator", cleanId, 0, clean);
            assertEquals(1, uploads.complete("operator", cleanId).version());
            assertArrayEquals(clean, engine.download("operator", "clean.txt", null).bytes());
            assertEquals(EngineException.Kind.INVALID, assertThrows(EngineException.class,
                    () -> scanner.scan(new ByteArrayInputStream(eicar))).kind());
        }
    }

    @Test
    void acceptsCleanBytesAndRejectsMalwareAndMalformedVerdicts(@TempDir Path root) throws Exception {
        byte[] payload = "test payload".getBytes(StandardCharsets.UTF_8);
        try (var listener = new ServerSocket(0, 3, InetAddress.getLoopbackAddress());
             var executor = Executors.newSingleThreadExecutor()) {
            listener.setSoTimeout(5000);
            var server = executor.submit(() -> {
                for (String verdict : new String[]{"stream: OK", "stream: Eicar-Test-Signature FOUND", "unexpected"}) {
                    try (var socket = listener.accept(); var input = new DataInputStream(socket.getInputStream())) {
                        assertArrayEquals("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII), input.readNBytes(10));
                        assertEquals(payload.length, input.readInt());
                        assertArrayEquals(payload, input.readNBytes(payload.length));
                        assertEquals(0, input.readInt());
                        socket.getOutputStream().write((verdict + "\0").getBytes(StandardCharsets.US_ASCII));
                    }
                }
                return null;
            });
            var scanner = new UploadScanner(listener.getInetAddress().getHostAddress(), listener.getLocalPort());
            scanner.scan(new ByteArrayInputStream(payload));
            try (var engine = new StorageEngine(root)) {
                var uploads = new UploadSessions(engine, root.toString(), scanner);
                UUID rejected = uploads.start("operator", "scanner-test.txt", 0, UUID.randomUUID(), payload.length, Content.hash(payload)).id();
                uploads.append("operator", rejected, 0, payload);
                assertEquals(EngineException.Kind.INVALID, assertThrows(EngineException.class, () -> uploads.complete("operator", rejected)).kind());
                assertTrue(engine.list("operator", "scanner-test", true).isEmpty());
                uploads.cancel("operator", rejected);
            }
            assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> scanner.scan(new ByteArrayInputStream(payload))).kind());
            server.get();
        }
        assertFalse(new UploadScanner("", 3310).enabled());
        assertThrows(IllegalArgumentException.class, () -> new UploadScanner("invalid/host", 3310));
    }
}
