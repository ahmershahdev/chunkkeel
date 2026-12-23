package dev.ahmershah.chunkkeel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ProcessLockTest {
    @TempDir Path directory;

    @Test void rejectsEngineAndNodeWhenAnotherProcessOwnsDirectoryLock() throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        try (var engine = new LockHolderProcess(directory.resolve("engine.lock"))) {
            assertThrows(IOException.class, () -> new StorageEngine(directory));
        }
        try (var node = new LockHolderProcess(directory.resolve("node.lock"))) {
            assertThrows(IOException.class, () -> new NodeServer(new InetSocketAddress("127.0.0.1", 0), directory, token));
        }
        try (var engine = new StorageEngine(directory)) { assertEquals(0, engine.list("alpha", "", true).size()); }
        assertThrows(IllegalArgumentException.class, () -> new StorageEngine(directory,
                List.of(java.net.URI.create("http://localhost:1"), java.net.URI.create("http://localhost:2")), "invalid"));
    }

    private static final class LockHolderProcess implements AutoCloseable {
        final Process process;
        LockHolderProcess(Path lock) throws Exception {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            process = new ProcessBuilder(java, "-cp", classpath, LockHolder.class.getName(), lock.toString()).redirectErrorStream(true).start();
            var output = new BufferedReader(new InputStreamReader(process.getInputStream()));
            assertEquals("locked", output.readLine());
        }
        @Override public void close() throws Exception {
            process.getOutputStream().close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
        }
    }

    public static class LockHolder {
        public static void main(String[] args) throws IOException {
            try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                System.out.println("locked");
                System.in.read();
            }
        }
    }
}
