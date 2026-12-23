package dev.ahmershah.chunkkeel.web;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

public final class HealthProbe {
    private HealthProbe() {}

    public static int run(boolean node) {
        return run(node, System.getenv());
    }

    static int run(boolean node, Map<String, String> environment) {
        String port = environment.getOrDefault(node ? "CHUNKKEEL_NODE_PORT" : "CHUNKKEEL_PORT", node ? "9090" : "8080");
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + Integer.parseInt(port) + "/health"))
                    .timeout(Duration.ofSeconds(4));
            if (node) request.header("Authorization", "Bearer " + environment.get("CHUNKKEEL_NODE_TOKEN"));
            return client.send(request.GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 200 ? 0 : 1;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (Exception ex) { return 1; }
    }
}
