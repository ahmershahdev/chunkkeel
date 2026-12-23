package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import com.sun.net.httpserver.HttpServer;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RemoteNodeTest {
    @TempDir Path directory;

    @Test void equivalentOriginsCannotCountAsIndependentReplicas() throws Exception {
        assertEquals(URI.create("http://localhost:80"), RemoteReplicaNode.canonicalOrigin(URI.create("http://LOCALHOST/")));
        assertEquals(URI.create("https://localhost:443"), RemoteReplicaNode.canonicalOrigin(URI.create("https://localhost")));
        assertEquals(URI.create("http://[::1]:9090"), RemoteReplicaNode.canonicalOrigin(URI.create("http://[::1]:9090/")));
        assertThrows(IllegalArgumentException.class, () -> RemoteReplicaNode.canonicalOrigin(URI.create("http://localhost:0")));
        assertThrows(IllegalArgumentException.class, () -> RemoteReplicaNode.canonicalOrigin(URI.create("http://localhost:65536")));
        String token = UUID.randomUUID().toString().replace("-", "");
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(directory.resolve("duplicates"),
                List.of(URI.create("http://LOCALHOST/"), URI.create("http://localhost:80")), token));
    }

    @Test void stalledReplicaExceedsTransportDeadline() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/health", exchange -> {
            try (exchange) {
                entered.countDown();
                try { release.await(20, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                exchange.sendResponseHeaders(200, -1);
            }
        });
        fixture.start();
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var http = HttpClient.newHttpClient()) {
            var node = new RemoteReplicaNode(URI.create("http://127.0.0.1:" + fixture.getAddress().getPort()), token, http);
            assertTimeout(java.time.Duration.ofSeconds(16), () -> assertFalse(node.healthy()));
            assertEquals(0, entered.getCount());
        } finally {
            release.countDown();
            fixture.stop(0);
        }
    }

    @Test
    void replicaProtocolRejectsMalformedRequestsAndHandlesAllSupportedMethods() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        Path root = directory.resolve("node");
        try (var node = new NodeServer(new InetSocketAddress("127.0.0.1", 0), root, token);
             var http = HttpClient.newHttpClient()) {
            node.start();
            assertThrows(IllegalArgumentException.class, () -> NodeServer.validateToken(null));
            assertThrows(IllegalArgumentException.class, () -> NodeServer.validateToken("short"));
            assertThrows(RuntimeException.class, () -> new NodeServer(new InetSocketAddress("127.0.0.1", 0), root, token));
            URI origin = origin(node);
            byte[] data = {1, 2, 3};
            String id = Content.chunkId("alpha", data);
            String path = "/chunks/alpha/" + id;
            assertEquals(401, request(http, origin, "GET", "/health", null, "wrong").statusCode());
            assertEquals(404, request(http, origin, "GET", "/wrong", null, token).statusCode());
            assertEquals(404, request(http, origin, "GET", "/wrong/alpha", null, token).statusCode());
            assertEquals(404, request(http, origin, "GET", "/wrong/alpha/" + id, null, token).statusCode());
            assertEquals(404, request(http, origin, "GET", "/chunks/alpha/bad", null, token).statusCode());
            assertEquals(400, request(http, origin, "GET", "/inventory/INVALID", null, token).statusCode());
            assertEquals(404, request(http, origin, "GET", path, null, token).statusCode());
            assertEquals(422, request(http, origin, "PUT", path, new byte[Content.CHUNK_SIZE + 1], token).statusCode());
            assertEquals(422, request(http, origin, "PUT", path, new byte[0], token).statusCode());
            assertEquals(422, request(http, origin, "PUT", path, new byte[]{0}, token).statusCode());
            assertEquals(204, request(http, origin, "PUT", path, data, token).statusCode());
            assertArrayEquals(data, request(http, origin, "GET", path, null, token).body());
            assertEquals(405, request(http, origin, "POST", path, null, token).statusCode());
            var remote = new RemoteReplicaNode(origin, token, http);
            assertTrue(remote.healthy());
            assertEquals(3, remote.inventory("alpha").get(id));
            assertEquals(0, remote.quarantined("alpha"));
            assertTrue(remote.capacity().totalBytes() > 0);
            assertThrows(IOException.class, () -> remote.read("alpha", "bad"));
            assertTrue(remote.delete("alpha", id));
            assertFalse(remote.delete("alpha", id));
            assertNull(remote.read("alpha", id));
        }
    }

    @Test void unhealthyStoreReturnsServiceUnavailable() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var construction = org.mockito.Mockito.mockConstruction(ReplicaNode.Local.class,
                (mock, context) -> org.mockito.Mockito.when(mock.healthy()).thenReturn(false));
             var node = new NodeServer(new InetSocketAddress("127.0.0.1", 0), directory.resolve("failed"), token);
             var http = HttpClient.newHttpClient()) {
            node.start();
            assertEquals(503, request(http, origin(node), "GET", "/health", null, token).statusCode());
        }
    }

    @Test
    void remoteClientValidatesOriginsAndRejectsUntrustedResponseShapes() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var http = HttpClient.newHttpClient()) {
            for (String invalid : List.of("relative", "ftp://localhost/", "http://user@localhost/", "http://localhost/?q=1", "http://localhost/#fragment", "http://localhost/path")) {
                assertThrows(IllegalArgumentException.class, () -> new RemoteReplicaNode(URI.create(invalid), token, http), invalid);
            }
            assertNotNull(new RemoteReplicaNode(URI.create("https://localhost/"), token, http));
            var payload = new AtomicReference<>(new byte[0]);
            var status = new java.util.concurrent.atomic.AtomicInteger(200);
            var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            fixture.createContext("/", exchange -> {
                try (exchange) {
                    byte[] bytes = payload.get();
                    exchange.sendResponseHeaders(status.get(), bytes.length == 0 ? -1 : bytes.length);
                    if (bytes.length > 0) exchange.getResponseBody().write(bytes);
                }
            });
            fixture.start();
            try {
                var remote = new RemoteReplicaNode(URI.create("http://127.0.0.1:" + fixture.getAddress().getPort() + "/"), token, http);
                String id = Content.chunkId("alpha", new byte[]{1});
                for (String malformed : List.of("bad", "bad 1", id + " -1")) {
                    payload.set(malformed.getBytes(StandardCharsets.US_ASCII));
                    assertThrows(IOException.class, () -> remote.inventory("alpha"));
                }
                for (String malformed : List.of("1", "-1 0", "1 -1", "1 2")) {
                    payload.set(malformed.getBytes(StandardCharsets.US_ASCII));
                    assertThrows(IOException.class, remote::capacity);
                }
                payload.set("2 1".getBytes(StandardCharsets.US_ASCII));
                assertEquals(new ReplicaNode.Capacity(2, 1), remote.capacity());
                for (String malformed : List.of("-1", "65")) {
                    payload.set(malformed.getBytes(StandardCharsets.US_ASCII));
                    assertThrows(IOException.class, () -> remote.quarantined("alpha"));
                }
                status.set(422); payload.set(new byte[0]);
                assertNull(remote.read("alpha", id));
                status.set(503);
                assertFalse(remote.healthy());
                assertThrows(IOException.class, () -> remote.write("alpha", id, new byte[]{1}));
                status.set(200); payload.set(new byte[Content.CHUNK_SIZE + 1]);
                assertThrows(IOException.class, () -> remote.read("alpha", id));
            } finally { fixture.stop(0); }
        }
    }

    private static HttpResponse<byte[]> request(HttpClient client, URI origin, String method, String path, byte[] bytes, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(origin.resolve(path)).header("Authorization", "Bearer " + token)
                .method(method, bytes == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void networkNodesAuthenticateReplicateAndRecoverAfterOutage() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        var address = new InetSocketAddress("127.0.0.1", 0);
        try (var first = new NodeServer(address, directory.resolve("first"), token);
             var second = new NodeServer(address, directory.resolve("second"), token);
             var third = new NodeServer(address, directory.resolve("third"), token)) {
            first.start(); second.start(); third.start();
            List<URI> origins = List.of(origin(first), origin(second), origin(third));
            try (var http = HttpClient.newHttpClient()) {
                assertEquals(401, http.send(HttpRequest.newBuilder(origins.getFirst().resolve("/health")).GET().build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            byte[] payload = "remote replica content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (var engine = new StorageEngine(directory.resolve("coordinator"), origins, token)) {
                String namespace = "alpha";
                Manifest manifest = engine.put(namespace, "network.txt", new ByteArrayInputStream(payload), 0, UUID.randomUUID());
                assertEquals(2, engine.overview(namespace).nodes().stream().mapToInt(StorageEngine.NodeStatus::verifiedChunks).sum());
                assertArrayEquals(payload, engine.download(namespace, "network.txt", null).bytes());
                int failedIndex = new HashRing(List.of("keel-01", "keel-02", "keel-03"), 64)
                        .place(manifest.chunks().getFirst().id(), 2).getFirst().charAt(6) - '1';
                List<NodeServer> servers = List.of(first, second, third);
                NodeServer failed = servers.get(failedIndex);
                int failedPort = failed.port();
                failed.close();
                assertEquals(1, engine.overview(namespace).degradedChunks());
                assertArrayEquals(payload, engine.download(namespace, "network.txt", null).bytes());
                assertEquals(1, engine.repair(namespace).repairedReplicas());
                assertEquals(0, engine.overview(namespace).degradedChunks());
                Path failedDirectory = List.of(directory.resolve("first"), directory.resolve("second"), directory.resolve("third")).get(failedIndex);
                try (var restarted = new NodeServer(new InetSocketAddress("127.0.0.1", failedPort), failedDirectory, token)) {
                    restarted.start();
                    assertEquals(3, engine.overview(namespace).nodes().stream().filter(StorageEngine.NodeStatus::online).count());
                    assertArrayEquals(payload, engine.download(namespace, "network.txt", null).bytes());
                }
            }
        }
    }

    private static URI origin(NodeServer node) { return URI.create("http://127.0.0.1:" + node.port()); }
}
