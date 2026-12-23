package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

public final class StorageCli {
    private final URI origin;
    private final String authorization;
    private final HttpClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    private StorageCli(Map<String, String> environment) {
        origin = URI.create(environment.getOrDefault("CHUNKKEEL_URL", "http://127.0.0.1:8080"));
        String host = origin.getHost();
        if (host == null || origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null
                || !(origin.getPath().isEmpty() || origin.getPath().equals("/"))
                || !("https".equals(origin.getScheme()) || ("http".equals(origin.getScheme())
                && (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("[::1]"))))) {
            throw new IllegalArgumentException("CHUNKKEEL_URL must be an HTTPS origin or a loopback HTTP origin");
        }
        String user = environment.getOrDefault("CHUNKKEEL_USER", "operator");
        StorageEngine.validateNamespace(user);
        String password = environment.get("CHUNKKEEL_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalArgumentException("Set CHUNKKEEL_PASSWORD in the environment");
        authorization = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    public static int run(String[] args) {
        return run(args, System.getenv());
    }

    static int run(String[] args, Map<String, String> environment) {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            usage();
            return 0;
        }
        try {
            StorageCli cli = new StorageCli(environment);
            try (cli.client) { cli.execute(args); }
            return 0;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            System.err.println("Request interrupted");
            return 1;
        } catch (IOException | IllegalArgumentException | dev.ahmershah.chunkkeel.engine.EngineException ex) {
            System.err.println(ex.getMessage());
            return 1;
        }
    }

    private void execute(String[] args) throws IOException, InterruptedException {
        switch (args[0]) {
            case "overview" -> { require(args, 1, 1); print(get("overview")); }
            case "list" -> {
                require(args, 1, 3);
                String query = args.length > 1 ? args[1] : "";
                int page = args.length > 2 ? Integer.parseInt(args[2]) : 0;
                print(get("objects?includeDeleted=true&query=" + encode(query) + "&page=" + page));
            }
            case "versions" -> { require(args, 2, 2); print(get("versions?name=" + encode(args[1]))); }
            case "upload" -> upload(args);
            case "download" -> download(args);
            case "delete" -> {
                require(args, 3, 4);
                print(post("objects/delete?name=" + encode(args[1]) + "&expected=" + Long.parseLong(args[2]) + "&operation=" + operation(args, 3)));
            }
            case "restore" -> {
                require(args, 4, 5);
                print(post("objects/restore?name=" + encode(args[1]) + "&version=" + Long.parseLong(args[2])
                        + "&expected=" + Long.parseLong(args[3]) + "&operation=" + operation(args, 4)));
            }
            case "prune" -> {
                require(args, 4, 4);
                print(post("objects/prune?name=" + encode(args[1]) + "&expected=" + Long.parseLong(args[2]) + "&keep=" + Integer.parseInt(args[3])));
            }
            case "repair" -> { require(args, 1, 1); print(post("repair")); }
            case "collect" -> { require(args, 1, 1); print(post("garbage-collection")); }
            case "scrub" -> { require(args, 1, 2); print(post("scrub?batch=" + (args.length == 2 ? Integer.parseInt(args[1]) : 16))); }
            case "capacity" -> { require(args, 1, 1); print(get("nodes/capacity")); }
            case "cache" -> { require(args, 1, 1); print(get("nodes/cache")); }
            case "proof" -> {
                require(args, 4, 4);
                print(get("objects/proof?name=" + encode(args[1]) + "&version=" + Long.parseLong(args[2]) + "&chunk=" + Integer.parseInt(args[3])));
            }
            case "node" -> {
                require(args, 3, 3);
                if (!args[1].matches("keel-0[1-8]") || !(args[2].equals("online") || args[2].equals("offline"))) {
                    throw new IllegalArgumentException("Node command expects keel-01 through keel-08 and online or offline");
                }
                print(post("nodes/" + args[1] + "?online=" + args[2].equals("online")));
            }
            default -> throw new IllegalArgumentException("Unknown command. Use --cli help.");
        }
    }

    private void upload(String[] args) throws IOException, InterruptedException {
        require(args, 2, 5);
        Path file = Path.of(args[1]);
        String name = args.length > 2 ? args[2] : file.getFileName().toString();
        StorageEngine.validateName(name);
        long expected = args.length > 3 ? Long.parseLong(args[3]) : 0;
        if (!Files.isRegularFile(file) || Files.size(file) > Content.MAX_OBJECT_BYTES) throw new IllegalArgumentException("Choose a file of 64 MiB or less");
        String boundary = "chunkkeel-" + UUID.randomUUID();
        String head = field(boundary, "name", name) + field(boundary, "expected", Long.toString(expected))
                + field(boundary, "operation", operation(args, 4).toString()) + "--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"object.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        var body = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head), HttpRequest.BodyPublishers.ofFile(file),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        print(send(request("objects").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-CSRF-TOKEN", csrf()).POST(body)));
    }

    private void download(String[] args) throws IOException, InterruptedException {
        require(args, 3, 4);
        Path target = Path.of(args[2]).toAbsolutePath().normalize();
        if (Files.exists(target)) throw new IllegalArgumentException("Output file already exists");
        String path = "download?name=" + encode(args[1]) + (args.length > 3 ? "&version=" + Long.parseLong(args[3]) : "");
        var response = client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var input = response.body()) {
            if (response.statusCode() != 200) throw new IOException("Download failed (HTTP " + response.statusCode() + ")");
            String etag = response.headers().firstValue("ETag").orElse("");
            byte[] bytes = input.readNBytes((int) Content.MAX_OBJECT_BYTES + 1);
            if (bytes.length > Content.MAX_OBJECT_BYTES || !etag.equals('"' + Content.hash(bytes) + '"')) {
                throw new IOException("Downloaded object failed checksum verification");
            }
            Path temporary = Files.createTempFile(target.getParent(), ".chunkkeel-", ".tmp");
            try {
                Files.write(temporary, bytes);
                Files.move(temporary, target);
            } finally { Files.deleteIfExists(temporary); }
            System.out.println("Downloaded " + bytes.length + " verified bytes to " + target);
        }
    }

    private String get(String path) throws IOException, InterruptedException { return send(request(path).GET()); }

    private String post(String path) throws IOException, InterruptedException {
        return send(request(path).header("X-CSRF-TOKEN", csrf()).POST(HttpRequest.BodyPublishers.noBody()));
    }

    private String csrf() throws IOException, InterruptedException { return mapper.readTree(get("csrf")).get("token").asText(); }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(origin.resolve("/api/" + path)).header("Authorization", authorization)
                .header("Accept", "application/json").timeout(Duration.ofMinutes(2));
    }

    private String send(HttpRequest.Builder request) throws IOException, InterruptedException {
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            String message = "Request failed (HTTP " + response.statusCode() + ")";
            try {
                var node = mapper.readTree(response.body()).get("message");
                if (node != null && node.isString()) message += ": " + node.asText();
            } catch (RuntimeException ignored) { }
            throw new IOException(message);
        }
        return response.body();
    }

    private void print(String json) { System.out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(mapper.readTree(json))); }

    private static String field(String boundary, String key, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + key + "\"\r\n\r\n" + value + "\r\n";
    }

    private static UUID operation(String[] args, int index) {
        UUID id = args.length > index ? UUID.fromString(args[index]) : UUID.randomUUID();
        System.err.println("Operation ID: " + id);
        return id;
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private static void require(String[] args, int minimum, int maximum) {
        if (args.length < minimum || args.length > maximum) throw new IllegalArgumentException("Invalid command arguments. Use --cli help.");
    }

    private static void usage() {
        System.out.println("""
                Chunkkeel CLI (set CHUNKKEEL_URL, CHUNKKEEL_USER and CHUNKKEEL_PASSWORD)
                  overview
                  list [query] [page]
                  versions <name>
                  upload <file> [name] [expected-version] [operation-uuid]
                  download <name> <output-file> [version]
                  delete <name> <expected-version> [operation-uuid]
                  restore <name> <version> <expected-version> [operation-uuid]
                  prune <name> <expected-version> <versions-to-keep>
                  repair
                  collect
                  scrub [batch]
                  capacity
                  cache
                  proof <name> <version> <zero-based-chunk>
                  node <keel-01 through keel-08> <online|offline>
                """);
    }
}
