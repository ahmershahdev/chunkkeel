package dev.ahmershah.chunkkeel.engine;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Private replica protocol. The coordinator is the sole trusted writer. */
public final class NodeServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor = new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy());
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ReplicaNode.Local store;
    private final byte[] authorization;
    private final FileChannel lockChannel;
    private final FileLock lock;

    public NodeServer(InetSocketAddress address, Path directory, String token) throws IOException {
        validateToken(token);
        authorization = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(directory);
        lockChannel = FileChannel.open(directory.resolve("node.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("Node directory already in use");
            store = new ReplicaNode.Local(directory);
            server = HttpServer.create(address, 32);
            server.createContext("/", this::handle);
            server.setExecutor(executor);
        } catch (IOException | RuntimeException ex) {
            lockChannel.close();
            executor.shutdownNow();
            throw ex;
        }
    }

    static void validateToken(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new IllegalArgumentException("Configure a random 32–128 character node token");
        }
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    public static void runFromEnvironment() throws IOException {
        String bind = System.getenv().getOrDefault("CHUNKKEEL_NODE_BIND", "127.0.0.1");
        int port = Integer.parseInt(System.getenv().getOrDefault("CHUNKKEEL_NODE_PORT", "9090"));
        Path directory = Path.of(System.getenv().getOrDefault("CHUNKKEEL_NODE_DATA", "./data/node"));
        var node = new NodeServer(new InetSocketAddress(bind, port), directory, System.getenv("CHUNKKEEL_NODE_TOKEN"));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { node.close(); } catch (IOException ignored) { }
        }));
        node.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            String supplied = exchange.getRequestHeaders().getFirst("Authorization");
            if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
                respond(exchange, 401, null);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String[] parts = path.split("/", -1);
            try {
                if (method.equals("GET") && path.equals("/health")) {
                    respond(exchange, store.healthy() ? 200 : 503, new byte[0]);
                } else if (method.equals("GET") && path.equals("/capacity")) {
                    var capacity = store.capacity();
                    respond(exchange, 200, (capacity.totalBytes() + " " + capacity.availableBytes()).getBytes(StandardCharsets.US_ASCII));
                } else if (method.equals("GET") && parts.length == 3 && parts[1].equals("quarantine")) {
                    respond(exchange, 200, Integer.toString(store.quarantined(parts[2])).getBytes(StandardCharsets.US_ASCII));
                } else if (method.equals("GET") && parts.length == 3 && parts[1].equals("inventory")) {
                    StorageEngine.validateNamespace(parts[2]);
                    var inventory = new StringBuilder();
                    store.inventory(parts[2]).forEach((id, size) -> inventory.append(id).append(' ').append(size).append('\n'));
                    respond(exchange, 200, inventory.toString().getBytes(StandardCharsets.US_ASCII));
                } else if (parts.length == 4 && parts[1].equals("chunks") && Content.validId(parts[3])) {
                    StorageEngine.validateNamespace(parts[2]);
                    chunk(exchange, method, parts[2], parts[3]);
                } else respond(exchange, 404, null);
            } catch (EngineException | IllegalArgumentException ex) {
                respond(exchange, 400, null);
            } catch (IOException ex) {
                respond(exchange, 503, null);
            }
        } finally { exchange.close(); }
    }

    private void chunk(HttpExchange exchange, String method, String namespace, String id) throws IOException {
        switch (method) {
            case "GET" -> {
                byte[] bytes = store.read(namespace, id);
                respond(exchange, bytes == null ? 404 : 200, bytes);
            }
            case "PUT" -> {
                byte[] bytes = exchange.getRequestBody().readNBytes(Content.CHUNK_SIZE + 1);
                if (bytes.length > Content.CHUNK_SIZE || bytes.length == 0 || !Content.chunkId(namespace, bytes).equals(id)) {
                    respond(exchange, 422, null);
                    return;
                }
                store.write(namespace, id, bytes);
                respond(exchange, 204, null);
            }
            case "DELETE" -> respond(exchange, store.delete(namespace, id) ? 204 : 404, null);
            default -> respond(exchange, 405, null);
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] payload) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(status, payload == null || payload.length == 0 ? -1 : payload.length);
        if (payload != null && payload.length > 0) exchange.getResponseBody().write(payload);
    }

    @Override
    public void close() throws IOException {
        if (!closed.compareAndSet(false, true)) return;
        server.stop(0);
        executor.shutdownNow();
        lock.release();
        lockChannel.close();
    }
}
