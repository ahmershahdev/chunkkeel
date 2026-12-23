package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import jakarta.servlet.MultipartConfigElement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HttpIntegrationTest {
    @LocalServerPort int port;
    @Autowired MultipartConfigElement multipartConfig;
    @TempDir static Path data;
    static final String OPERATOR_PASSWORD = UUID.randomUUID().toString();
    static final String CLIENT_PASSWORD = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add("chunkkeel.data-directory", () -> data.toString());
        registry.add("chunkkeel.admin-password", () -> OPERATOR_PASSWORD);
        registry.add("chunkkeel.client-password", () -> CLIENT_PASSWORD);
    }

    @Test
    void publicDiscoveryPrivateConsoleAndScopedStorageLifecycle() throws Exception {
        assertEquals(Content.MAX_OBJECT_BYTES, multipartConfig.getMaxFileSize());
        assertEquals(Content.MAX_OBJECT_BYTES + 1024L * 1024, multipartConfig.getMaxRequestSize());
        assertEquals(0, multipartConfig.getFileSizeThreshold());
        try (var anonymous = client(); var operator = client(); var storageClient = client()) {
            var home = send(anonymous, request("/", null).GET());
            assertEquals(200, home.statusCode());
            assertTrue(home.body().contains("https://chunkkeel.ahmershah.dev/"));
            String policy = home.headers().firstValue("Content-Security-Policy").orElseThrow();
            String nonce = capture(policy, "nonce-([^']+)");
            assertTrue(home.body().contains("nonce=\"" + nonce + "\""));
            var docs = send(anonymous, request("/docs", null).GET());
            assertEquals(200, docs.statusCode());
            assertEquals(404, send(anonymous, request("/missing-page", null).GET()).statusCode());
            assertTrue(docs.body().contains("BreadcrumbList"));
            assertNotEquals(policy, docs.headers().firstValue("Content-Security-Policy").orElseThrow());
            assertTrue(send(anonymous, request("/robots.txt", null).GET()).body().contains("Disallow: /api/"));
            assertTrue(send(anonymous, request("/sitemap.xml", null).GET()).body().contains("https://chunkkeel.ahmershah.dev/docs"));
            var style = send(anonymous, request("/assets/site.css", null).GET());
            assertEquals(200, style.statusCode());
            String etag = style.headers().firstValue("ETag").orElseThrow();
            assertEquals(304, send(anonymous, request("/assets/site.css", null).header("If-None-Match", etag).GET()).statusCode());
            assertEquals(200, send(anonymous, request("/llms.txt", null).GET()).statusCode());
            assertEquals(200, send(anonymous, request("/llms-full.txt", null).GET()).statusCode());
            assertTrue(send(anonymous, request("/console", null).GET()).statusCode() >= 300);
            assertEquals(401, send(anonymous, request("/api/objects", null).GET()).statusCode());

            String auth = basic("operator", OPERATOR_PASSWORD);
            String clientAuth = basic("client", CLIENT_PASSWORD);
            String csrf = token(operator, auth);
            String clientCsrf = token(storageClient, clientAuth);
            String operation = UUID.randomUUID().toString();
            var rejected = send(operator, upload(auth, null, "example.txt", 0, operation, "hello world"));
            assertEquals(403, rejected.statusCode());
            assertTrue(rejected.headers().firstValue("Content-Security-Policy").isPresent());
            var uploaded = send(operator, upload(auth, csrf, "example.txt", 0, operation, "hello world"));
            assertEquals(200, uploaded.statusCode(), uploaded.body());
            assertTrue(uploaded.body().contains("\"version\":1"));
            assertEquals(200, send(operator, upload(auth, csrf, "example.txt", 0, operation, "hello world")).statusCode());
            assertEquals(409, send(operator, upload(auth, csrf, "example.txt", 0, UUID.randomUUID().toString(), "different")).statusCode());
            var listing = send(operator, request("/api/objects", auth).GET());
            assertTrue(listing.body().contains("example.txt"));
            assertEquals("no-store", listing.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(listing.headers().firstValue("X-Robots-Tag").orElseThrow().contains("noindex"));
            assertFalse(send(storageClient, request("/api/objects", clientAuth).GET()).body().contains("example.txt"));
            assertEquals(404, send(storageClient, request("/api/download?name=example.txt", clientAuth).GET()).statusCode());
            assertEquals(403, send(storageClient, post("/api/nodes/keel-01?online=false", clientAuth, clientCsrf)).statusCode());
            assertEquals(400, send(operator, upload(auth, csrf, "../bad", 0, UUID.randomUUID().toString(), "bad")).statusCode());
            var range = send(operator, request("/api/download?name=example.txt", auth).header("Range", "bytes=0-4").GET());
            assertEquals(206, range.statusCode());
            assertEquals("hello", range.body());
            assertTrue(range.headers().firstValue("Content-Disposition").orElseThrow().contains("attachment"));
            assertEquals(416, send(operator, request("/api/download?name=example.txt", auth).header("Range", "bytes=99-100").GET()).statusCode());
            var linkResponse = send(operator, post("/api/download-link?name=example.txt&version=1", auth, csrf));
            assertEquals(200, linkResponse.statusCode());
            String signedUrl = capture(linkResponse.body(), "\"url\"\\s*:\\s*\"([^\"]+)\"");
            assertEquals("hello world", send(anonymous, request(signedUrl, null).GET()).body());
            assertEquals(404, send(anonymous, request(signedUrl + "xyz", null).GET()).statusCode());
            assertEquals(404, send(storageClient, post("/api/download-link?name=example.txt&version=1", clientAuth, clientCsrf)).statusCode());
            assertEquals(200, send(operator, post("/api/objects/delete?name=example.txt&expected=1&operation=" + UUID.randomUUID(), auth, csrf)).statusCode());
            assertEquals(404, send(operator, request("/api/download?name=example.txt", auth).GET()).statusCode());
            assertEquals(200, send(operator, post("/api/objects/restore?name=example.txt&version=1&expected=2&operation=" + UUID.randomUUID(), auth, csrf)).statusCode());
            assertEquals("hello world", send(operator, request("/api/download?name=example.txt", auth).GET()).body());
            assertEquals(200, send(operator, post("/api/objects/prune?name=example.txt&expected=3&keep=1", auth, csrf)).statusCode());
            assertEquals(404, send(operator, request("/api/download?name=example.txt&version=1", auth).GET()).statusCode());
            assertEquals(404, send(anonymous, request(signedUrl, null).GET()).statusCode());
            assertEquals(200, send(operator, post("/api/nodes/keel-01?online=false", auth, csrf)).statusCode());
            assertEquals(200, send(operator, post("/api/repair", auth, csrf)).statusCode());
            assertEquals(200, send(operator, post("/api/garbage-collection", auth, csrf)).statusCode());
            assertEquals(200, send(operator, post("/api/nodes/keel-01?online=true", auth, csrf)).statusCode());
            byte[] resumed = "resumable".getBytes(StandardCharsets.UTF_8);
            String uploadId = capture(send(operator, post("/api/uploads?name=resumable.txt&expected=0&operation=" + UUID.randomUUID()
                    + "&size=" + resumed.length + "&sha256=" + dev.ahmershah.chunkkeel.engine.Content.hash(resumed), auth, csrf)).body(),
                    "\"id\"\s*:\s*\"([^\"]+)\"");
            assertEquals(404, send(storageClient, request("/api/uploads/" + uploadId, clientAuth).GET()).statusCode());
            var part = request("/api/uploads/" + uploadId + "?offset=0", auth).header("X-CSRF-TOKEN", csrf)
                    .header("Content-Type", "application/octet-stream").PUT(HttpRequest.BodyPublishers.ofByteArray(resumed));
            assertEquals(200, send(operator, part).statusCode());
            assertEquals(200, send(operator, post("/api/uploads/" + uploadId + "/complete", auth, csrf)).statusCode());
            assertEquals("resumable", send(operator, request("/api/download?name=resumable.txt", auth).GET()).body());
        }
    }

    @Test
    void formLoginAndLogoutRotateSecuritySession() throws Exception {
        try (var browser = client()) {
            assertEquals(403, send(browser, request("/login", null).POST(HttpRequest.BodyPublishers.noBody())).statusCode());
            assertEquals(403, send(browser, request("/logout", null).POST(HttpRequest.BodyPublishers.noBody())).statusCode());
            assertTrue(send(browser, request("/login?error", null).GET()).body().contains("Sign-in failed"));
            assertTrue(send(browser, request("/login?logout", null).GET()).body().contains("You have been signed out"));
            var login = send(browser, request("/login", null).GET());
            assertEquals(200, login.statusCode());
            String token = capture(login.body(), "name=\"_csrf\" value=\"([^\"]+)\"");
            String credentials = "username=operator&password=" + encode(OPERATOR_PASSWORD) + "&_csrf=" + encode(token);
            var signedIn = send(browser, request("/login", null).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(credentials)));
            assertEquals(302, signedIn.statusCode(), signedIn.body());
            var console = send(browser, request("/console", null).GET());
            assertEquals(200, console.statusCode());
            assertEquals(404, send(browser, request("/unknown-private-route", null).GET()).statusCode());
            assertTrue(console.body().contains("Storage overview"));
            String newToken = capture(console.body(), "name=\"csrf-token\" content=\"([^\"]+)\"");
            assertNotEquals(token, newToken);
            assertEquals(302, send(browser, post("/logout", null, newToken)).statusCode());
            assertEquals(401, send(browser, request("/api/overview", null).GET()).statusCode());
        }
        try (var client = client()) {
            assertTrue(send(client, request("/console", basic("client", CLIENT_PASSWORD)).GET()).body().contains("Storage client"));
        }
    }

    @Test
    void rejectsWeakOrOversizedConfiguredPasswords() {
        var config = new SecurityConfig();
        var encoder = config.passwordEncoder();
        assertThrows(IllegalStateException.class, () -> config.users(encoder, "short", ""));
        assertThrows(IllegalStateException.class, () -> config.users(encoder, "é".repeat(37), ""));
    }

    private String token(HttpClient client, String auth) throws Exception {
        var response = send(client, request("/api/csrf", auth).GET());
        assertEquals(200, response.statusCode(), response.body());
        return capture(response.body(), "\"token\"\s*:\s*\"([^\"]+)\"");
    }

    private HttpRequest.Builder request(String path, String auth) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(30));
        if (auth != null) builder.header("Authorization", auth);
        return builder;
    }

    private HttpRequest.Builder post(String path, String auth, String csrf) {
        return request(path, auth).header("X-CSRF-TOKEN", csrf).POST(HttpRequest.BodyPublishers.noBody());
    }

    private HttpRequest.Builder upload(String auth, String csrf, String name, long expected, String operation, String data) {
        String boundary = "chunkkeel-" + UUID.randomUUID();
        String body = field(boundary, "name", name) + field(boundary, "expected", Long.toString(expected))
                + field(boundary, "operation", operation) + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"test.txt\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n" + data + "\r\n--" + boundary + "--\r\n";
        var builder = request("/api/objects", auth).header("Content-Type", "multipart/form-data; boundary=" + boundary);
        if (csrf != null) builder.header("X-CSRF-TOKEN", csrf);
        return builder.POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static String capture(String source, String expression) {
        var matcher = Pattern.compile(expression).matcher(source);
        assertTrue(matcher.find(), "Expected value missing");
        return matcher.group(1);
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
