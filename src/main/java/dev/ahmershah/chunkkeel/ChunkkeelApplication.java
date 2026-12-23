package dev.ahmershah.chunkkeel;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import dev.ahmershah.chunkkeel.engine.NodeServer;
import dev.ahmershah.chunkkeel.web.StorageCli;
import dev.ahmershah.chunkkeel.web.HealthProbe;
import jakarta.servlet.MultipartConfigElement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.nio.file.Path;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;

@SpringBootApplication
@EnableScheduling
public class ChunkkeelApplication {
    public static void main(String[] args) throws IOException {
        launch(args, System::exit);
    }

    static void launch(String[] args, IntConsumer exit) throws IOException {
        if (args.length == 1 && (args[0].equals("--health") || args[0].equals("--node-health"))) {
            exit.accept(HealthProbe.run(args[0].equals("--node-health")));
            return;
        }
        if (args.length == 1 && args[0].equals("--node")) {
            NodeServer.runFromEnvironment();
            return;
        }
        if (args.length > 0 && args[0].equals("--cli")) {
            exit.accept(StorageCli.run(Arrays.copyOfRange(args, 1, args.length)));
            return;
        }
        SpringApplication.run(ChunkkeelApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    StorageEngine storageEngine(@Value("${chunkkeel.data-directory}") String dataDirectory,
                                @Value("${chunkkeel.node-urls}") String nodeUrls,
                                @Value("${chunkkeel.node-token}") String token,
                                @Value("${chunkkeel.cache-policy}") String cachePolicy,
                                @Value("${chunkkeel.chunking}") String chunking,
                                @Value("${chunkkeel.local-node-count}") int localNodes) throws IOException {
        List<URI> nodes = nodeUrls.isBlank() ? List.of() : Arrays.stream(nodeUrls.split(",", -1)).map(String::trim).map(URI::create).toList();
        return new StorageEngine(Path.of(dataDirectory), nodes, token, cachePolicy, chunking, localNodes);
    }

    @Bean
    MultipartConfigElement multipartConfig() {
        // Allow form overhead beyond the object limit and spool multipart data to disk.
        return new MultipartConfigElement("", Content.MAX_OBJECT_BYTES,
                Content.MAX_OBJECT_BYTES + 1024L * 1024, 0);
    }
}
