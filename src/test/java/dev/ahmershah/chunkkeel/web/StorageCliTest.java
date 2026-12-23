package dev.ahmershah.chunkkeel.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "chunkkeel.scrub-enabled=false")
class StorageCliTest {
    @LocalServerPort int port;
    @TempDir static Path data;
    @TempDir Path files;
    static final String PASSWORD = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add("chunkkeel.data-directory", () -> data.toString());
        registry.add("chunkkeel.admin-password", () -> PASSWORD);
        registry.add("chunkkeel.local-node-count", () -> 4);
    }

    @Test
    void cliLifecycleUsesRealCoordinatorAndVerifiesDownload() throws Exception {
        Map<String, String> environment = Map.of("CHUNKKEEL_URL", "http://127.0.0.1:" + port, "CHUNKKEEL_PASSWORD", PASSWORD);
        Path source = files.resolve("source.txt");
        Path result = files.resolve("download.txt");
        Files.writeString(source, "cli verified content");
        String name = "CLI fixture.txt";
        assertEquals(0, StorageCli.run(new String[0], environment));
        assertEquals(0, StorageCli.run(new String[]{"upload", source.toString(), name, "0", UUID.randomUUID().toString()}, environment));
        assertEquals(0, StorageCli.run(new String[]{"versions", name}, environment));
        assertEquals(0, StorageCli.run(new String[]{"proof", name, "1", "0"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"list", "CLI", "0"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"overview"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"capacity"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"cache"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"download", name, result.toString(), "1"}, environment));
        assertEquals(Files.readString(source), Files.readString(result));
        assertEquals(1, StorageCli.run(new String[]{"download", name, result.toString()}, environment));
        assertEquals(0, StorageCli.run(new String[]{"delete", name, "1"}, environment));
        assertEquals(1, StorageCli.run(new String[]{"download", name, files.resolve("missing.txt").toString()}, environment));
        assertEquals(0, StorageCli.run(new String[]{"restore", name, "1", "2"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"prune", name, "3", "1"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"node", "keel-04", "offline"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"repair"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"scrub", "4"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"collect"}, environment));
        assertEquals(0, StorageCli.run(new String[]{"node", "keel-04", "online"}, environment));
        assertEquals(1, StorageCli.run(new String[]{"node", "keel-99", "online"}, environment));
        assertEquals(1, StorageCli.run(new String[]{"unknown"}, environment));
        assertEquals(1, StorageCli.run(new String[]{"versions"}, environment));
        assertEquals(1, StorageCli.run(new String[]{"overview"}, Map.of()));
        assertEquals(1, StorageCli.run(new String[]{"overview"}, Map.of("CHUNKKEEL_URL", "http://example.com", "CHUNKKEEL_PASSWORD", PASSWORD)));
        assertEquals(0, HealthProbe.run(false, Map.of("CHUNKKEEL_PORT", Integer.toString(port))));
        assertEquals(1, HealthProbe.run(false, Map.of("CHUNKKEEL_PORT", "invalid")));
    }
}
