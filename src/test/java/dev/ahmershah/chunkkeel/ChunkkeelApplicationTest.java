package dev.ahmershah.chunkkeel;

import dev.ahmershah.chunkkeel.engine.NodeServer;
import dev.ahmershah.chunkkeel.web.HealthProbe;
import dev.ahmershah.chunkkeel.web.StorageCli;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.boot.SpringApplication;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChunkkeelApplicationTest {
    @TempDir Path directory;

    @Test void dispatchesHealthNodeCliAndSpringEntryPoints() throws Exception {
        var exits = new ArrayList<Integer>();
        try (var health = Mockito.mockStatic(HealthProbe.class);
             var nodes = Mockito.mockStatic(NodeServer.class);
             var cli = Mockito.mockStatic(StorageCli.class);
             var spring = Mockito.mockStatic(SpringApplication.class)) {
            health.when(() -> HealthProbe.run(false)).thenReturn(0);
            health.when(() -> HealthProbe.run(true)).thenReturn(1);
            cli.when(() -> StorageCli.run(new String[]{"help"})).thenReturn(2);
            ChunkkeelApplication.launch(new String[]{"--health"}, exits::add);
            ChunkkeelApplication.launch(new String[]{"--node-health"}, exits::add);
            ChunkkeelApplication.launch(new String[]{"--node"}, exits::add);
            ChunkkeelApplication.launch(new String[]{"--cli", "help"}, exits::add);
            ChunkkeelApplication.launch(new String[]{"--spring.profiles.active=test"}, exits::add);
            ChunkkeelApplication.launch(new String[0], exits::add);
            assertEquals(List.of(0, 1, 2), exits);
            nodes.verify(NodeServer::runFromEnvironment);
            cli.verify(() -> StorageCli.run(new String[]{"help"}));
            spring.verify(() -> SpringApplication.run(ChunkkeelApplication.class, new String[]{"--spring.profiles.active=test"}));
            spring.verify(() -> SpringApplication.run(ChunkkeelApplication.class, new String[0]));
        }
    }

    @Test void configuresDistinctRemoteOriginsFromConfiguration() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var engine = new ChunkkeelApplication().storageEngine(directory.toString(), "http://127.0.0.1:1, http://127.0.0.1:2", token, "lru", "fixed", 3)) {
            assertEquals(2, engine.overview("alpha").nodes().size());
        }
    }
}
