package dev.ahmershah.chunkkeel.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.nio.file.StandardCopyOption;

interface ReplicaNode {
    byte[] read(String namespace, String id) throws IOException;
    void write(String namespace, String id, byte[] bytes) throws IOException;
    boolean delete(String namespace, String id) throws IOException;
    Map<String, Long> inventory(String namespace) throws IOException;
    Capacity capacity() throws IOException;
    int quarantined(String namespace) throws IOException;
    boolean healthy();

    record Capacity(long totalBytes, long availableBytes) {}

    final class Local implements ReplicaNode {
        private final Path directory;

        Local(Path directory) throws IOException {
            this.directory = directory;
            Files.createDirectories(directory);
        }

        @Override
        public synchronized byte[] read(String namespace, String id) throws IOException {
            Path path = path(namespace, id);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
            if (Files.size(path) > Content.CHUNK_SIZE) {
                quarantine(namespace, id, path);
                return null;
            }
            byte[] bytes;
            try (var stream = Files.newInputStream(path)) { bytes = stream.readNBytes(Content.CHUNK_SIZE + 1); }
            if (bytes.length > 0 && bytes.length <= Content.CHUNK_SIZE && Content.chunkId(namespace, bytes).equals(id)) return bytes;
            quarantine(namespace, id, path);
            return null;
        }

        @Override
        public synchronized void write(String namespace, String id, byte[] bytes) throws IOException {
            if (bytes.length == 0 || bytes.length > Content.CHUNK_SIZE || !Content.chunkId(namespace, bytes).equals(id)) {
                throw new IOException("Replica identity mismatch");
            }
            byte[] existing = read(namespace, id);
            if (existing != null) {
                if (!Arrays.equals(existing, bytes)) throw new IOException("Replica identity collision");
                return;
            }
            AtomicFiles.write(path(namespace, id), bytes);
        }

        @Override
        public synchronized boolean delete(String namespace, String id) throws IOException { return Files.deleteIfExists(path(namespace, id)); }

        @Override
        public synchronized Map<String, Long> inventory(String namespace) throws IOException {
            StorageEngine.validateNamespace(namespace);
            Path path = directory.resolve(namespace);
            var result = new TreeMap<String, Long>();
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return result;
            try (var entries = Files.list(path)) {
                for (Path entry : entries.toList()) {
                    String id = entry.getFileName().toString();
                    if (Content.validId(id) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) result.put(id, Files.size(entry));
                }
            }
            return result;
        }

        @Override public Capacity capacity() throws IOException {
            var store = Files.getFileStore(directory);
            return new Capacity(store.getTotalSpace(), store.getUsableSpace());
        }

        @Override public synchronized int quarantined(String namespace) throws IOException {
            Path path = quarantineDirectory(namespace);
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return 0;
            try (var files = Files.list(path)) { return (int) files.filter(Local::quarantineFile).count(); }
        }

        private void quarantine(String namespace, String id, Path source) throws IOException {
            Path destination = quarantineDirectory(namespace);
            Files.createDirectories(destination);
            Path file = destination.resolve(System.currentTimeMillis() + "-" + id + "-" + UUID.randomUUID() + ".bad");
            Files.move(source, file, StandardCopyOption.ATOMIC_MOVE);
            try (var entries = Files.list(destination)) {
                var files = entries.filter(Local::quarantineFile).sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
                long bytes = 0;
                for (Path entry : files) bytes += Files.size(entry);
                int removed = 0;
                while (files.size() - removed > 64 || bytes > 16L * 1024 * 1024) {
                    Path oldest = files.get(removed++);
                    bytes -= Files.size(oldest);
                    Files.deleteIfExists(oldest);
                }
            }
        }

        private Path quarantineDirectory(String namespace) throws IOException {
            StorageEngine.validateNamespace(namespace);
            Path quarantine = directory.resolve(".quarantine");
            Path scoped = quarantine.resolve(namespace);
            if (Files.isSymbolicLink(quarantine) || Files.isSymbolicLink(scoped)) throw new IOException("Invalid quarantine directory");
            return scoped;
        }

        private static boolean quarantineFile(Path file) {
            return file.getFileName().toString().matches("[0-9]+-[0-9a-f]{64}-[0-9a-f-]{36}\\.bad")
                    && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public boolean healthy() { return Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS); }

        private Path path(String namespace, String id) throws IOException {
            StorageEngine.validateNamespace(namespace);
            if (!Content.validId(id)) throw new IOException("Invalid replica identity");
            Path parent = directory.resolve(namespace);
            if (Files.isSymbolicLink(parent)) throw new IOException("Invalid namespace directory");
            return parent.resolve(id);
        }
    }
}
