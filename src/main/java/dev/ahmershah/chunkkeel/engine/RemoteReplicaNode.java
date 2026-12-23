package dev.ahmershah.chunkkeel.engine;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Flow;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionStage;

final class RemoteReplicaNode implements ReplicaNode {
    private final URI address;
    private final String token;
    private final HttpClient client;

    RemoteReplicaNode(URI address, String token, HttpClient client) {
        this.address = canonicalOrigin(address);
        NodeServer.validateToken(token);
        this.token = token;
        this.client = client;
    }

    static URI canonicalOrigin(URI address) {
        if (address.getHost() == null || !("http".equals(address.getScheme()) || "https".equals(address.getScheme()))
                || address.getUserInfo() != null || address.getQuery() != null || address.getFragment() != null
                || !(address.getPath().isEmpty() || address.getPath().equals("/"))
                || address.getPort() == 0 || address.getPort() > 65_535) {
            throw new IllegalArgumentException("Node addresses must be HTTP(S) origins");
        }
        int port = address.getPort();
        if (port == -1) port = address.getScheme().equals("https") ? 443 : 80;
        return URI.create(address.getScheme() + "://" + address.getHost().toLowerCase(Locale.ROOT) + ":" + port);
    }

    @Override
    public byte[] read(String namespace, String id) throws IOException {
        Response response = send(request(chunkPath(namespace, id)).GET(), Content.CHUNK_SIZE);
        if (response.status == 404 || response.status == 422) return null;
        check(response, 200);
        return response.body;
    }

    @Override
    public void write(String namespace, String id, byte[] bytes) throws IOException {
        Response response = send(request(chunkPath(namespace, id)).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)), 512);
        check(response, 204);
    }

    @Override
    public boolean delete(String namespace, String id) throws IOException {
        Response response = send(request(chunkPath(namespace, id)).DELETE(), 512);
        if (response.status == 404) return false;
        check(response, 204);
        return true;
    }

    @Override
    public Map<String, Long> inventory(String namespace) throws IOException {
        StorageEngine.validateNamespace(namespace);
        Response response = send(request("/inventory/" + namespace).GET(), 16 * 1024 * 1024);
        check(response, 200);
        var result = new TreeMap<String, Long>();
        for (String line : new String(response.body, StandardCharsets.US_ASCII).split("\n")) {
            if (line.isEmpty()) continue;
            String[] parts = line.split(" ");
            try {
                if (parts.length != 2 || !Content.validId(parts[0])) throw new IllegalArgumentException();
                long size = Long.parseLong(parts[1]);
                if (size < 0) throw new IllegalArgumentException();
                result.put(parts[0], size);
            } catch (IllegalArgumentException exception) { throw new IOException("Invalid node inventory"); }
        }
        return result;
    }

    @Override
    public boolean healthy() {
        try { return send(request("/health").GET(), 512).status == 200; }
        catch (IOException ex) { return false; }
    }

    @Override
    public Capacity capacity() throws IOException {
        Response response = send(request("/capacity").GET(), 128);
        check(response, 200);
        try {
            String[] parts = new String(response.body, StandardCharsets.US_ASCII).split(" ");
            if (parts.length != 2) throw new IllegalArgumentException();
            long total = Long.parseLong(parts[0]);
            long available = Long.parseLong(parts[1]);
            if (total < 0 || available < 0 || available > total) throw new IllegalArgumentException();
            return new Capacity(total, available);
        } catch (IllegalArgumentException ex) { throw new IOException("Invalid node capacity", ex); }
    }

    @Override
    public int quarantined(String namespace) throws IOException {
        StorageEngine.validateNamespace(namespace);
        Response response = send(request("/quarantine/" + namespace).GET(), 128);
        check(response, 200);
        try {
            int count = Integer.parseInt(new String(response.body, StandardCharsets.US_ASCII));
            if (count < 0 || count > 64) throw new IllegalArgumentException();
            return count;
        } catch (IllegalArgumentException ex) { throw new IOException("Invalid quarantine count", ex); }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(address.resolve(path)).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + token);
    }

    private Response send(HttpRequest.Builder request, int maximum) throws IOException {
        var pending = client.sendAsync(request.build(), ignored -> new BoundedBody(maximum));
        try {
            var response = pending.get(8, TimeUnit.SECONDS);
            return new Response(response.statusCode(), response.body());
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("Replica request interrupted", ex);
        } catch (TimeoutException ex) {
            pending.cancel(true);
            throw new IOException("Replica request timed out", ex);
        } catch (ExecutionException ex) {
            throw new IOException("Replica transport failed", ex.getCause());
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private final int maximum;
        private Flow.Subscription subscription;
        private long received;

        BoundedBody(int maximum) { this.maximum = maximum; }
        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) { this.subscription = subscription; delegate.onSubscribe(subscription); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            received += buffers.stream().mapToLong(ByteBuffer::remaining).sum();
            if (received > maximum) {
                subscription.cancel();
                delegate.onError(new IOException("Replica response exceeds limit"));
            } else delegate.onNext(buffers);
        }
        @Override public void onError(Throwable throwable) { delegate.onError(throwable); }
        @Override public void onComplete() { delegate.onComplete(); }
    }

    private static String chunkPath(String namespace, String id) throws IOException {
        StorageEngine.validateNamespace(namespace);
        if (!Content.validId(id)) throw new IOException("Invalid replica identity");
        return "/chunks/" + namespace + "/" + id;
    }

    private static void check(Response response, int expected) throws IOException {
        if (response.status != expected) throw new IOException("Replica transport failed: " + response.status);
    }

    private record Response(int status, byte[] body) {}
}
