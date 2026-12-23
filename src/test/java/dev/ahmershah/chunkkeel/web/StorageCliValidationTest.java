package dev.ahmershah.chunkkeel.web;

import com.sun.net.httpserver.HttpServer;
import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.NodeServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class StorageCliValidationTest {
    @TempDir Path directory;
    private final String password = UUID.randomUUID().toString();

    @Test void validatesCliOriginsArgumentsAndLocalFiles() throws Exception {
        for (String origin : List.of("relative", "http://user@localhost/", "http://localhost/?q=1", "http://localhost/#fragment", "http://localhost/path", "ftp://localhost/", "http://example.com/")) {
            assertEquals(1, StorageCli.run(new String[]{"overview"}, environment(origin)), origin);
        }
        for (String origin : List.of("https://localhost/", "http://localhost/", "http://[::1]/", "http://127.0.0.1")) {
            assertEquals(1, StorageCli.run(new String[]{"overview", "extra"}, environment(origin)));
        }
        assertEquals(0, StorageCli.run(new String[]{"help"}));
        assertEquals(0, StorageCli.run(new String[]{"--help"}));
        assertEquals(1, StorageCli.run(new String[]{"overview"}, Map.of("CHUNKKEEL_PASSWORD", " ")));
        var env = environment("http://127.0.0.1:1");
        assertEquals(1, StorageCli.run(new String[]{"node", "keel-01", "invalid"}, env));
        assertEquals(1, StorageCli.run(new String[]{"upload", directory.resolve("missing").toString()}, env));
        Path large = directory.resolve("large.bin");
        try (FileChannel channel = FileChannel.open(large, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(Content.MAX_OBJECT_BYTES);
            channel.write(ByteBuffer.wrap(new byte[]{0}));
        }
        assertEquals(1, StorageCli.run(new String[]{"upload", large.toString()}, env));
    }

    @Test void rejectsUnexpectedServerResponsesAndOversizedOrCorruptDownloads() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var status = new AtomicInteger(200);
        var body = new AtomicReference<>("{}".getBytes(StandardCharsets.UTF_8));
        var largeDownload = new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] bytes = body.get();
                if (largeDownload.get()) {
                    exchange.sendResponseHeaders(200, Content.MAX_OBJECT_BYTES + 1);
                    byte[] block = new byte[65536]; long remaining = Content.MAX_OBJECT_BYTES + 1;
                    while (remaining > 0) { int count = (int)Math.min(block.length, remaining); exchange.getResponseBody().write(block, 0, count); remaining -= count; }
                } else {
                    if (exchange.getRequestURI().getPath().equals("/api/csrf")) bytes = "{\"token\":\"fixture\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status.get(), bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
        server.start();
        try {
            var env = environment("http://127.0.0.1:" + server.getAddress().getPort());
            assertEquals(0, StorageCli.run(new String[]{"list"}, env));
            assertEquals(0, StorageCli.run(new String[]{"scrub"}, env));
            Path source = directory.resolve("default.txt"); Files.writeString(source, "payload");
            assertEquals(0, StorageCli.run(new String[]{"upload", source.toString()}, env));
            status.set(409);
            for (String response : List.of("{}", "{\"message\":12}", "{\"message\":\"conflict\"}", "invalid")) {
                body.set(response.getBytes(StandardCharsets.UTF_8));
                assertEquals(1, StorageCli.run(new String[]{"overview"}, env));
            }
            status.set(200);
            Path target = directory.resolve("download");
            assertEquals(1, StorageCli.run(new String[]{"download", "file", target.toString()}, env));
            assertFalse(Files.exists(target));
            largeDownload.set(true);
            assertEquals(1, StorageCli.run(new String[]{"download", "file", target.toString()}, env));
            assertFalse(Files.exists(target));
        } finally { server.stop(0); }
    }

    @Test void healthProbeAuthenticatesNodeEndpoint() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var node = new NodeServer(new InetSocketAddress("127.0.0.1", 0), directory, token)) {
            node.start();
            assertEquals(0, HealthProbe.run(true, Map.of("CHUNKKEEL_NODE_PORT", Integer.toString(node.port()), "CHUNKKEEL_NODE_TOKEN", token)));
            assertEquals(1, HealthProbe.run(true, Map.of("CHUNKKEEL_NODE_PORT", Integer.toString(node.port()), "CHUNKKEEL_NODE_TOKEN", "wrong")));
            assertEquals(1, HealthProbe.run(true, Map.of("CHUNKKEEL_NODE_PORT", "invalid")));
        }
    }

    private Map<String, String> environment(String origin) { return Map.of("CHUNKKEEL_URL", origin, "CHUNKKEEL_PASSWORD", password); }
}
