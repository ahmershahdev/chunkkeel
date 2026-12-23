package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.AtomicFiles;
import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.Manifest;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static dev.ahmershah.chunkkeel.engine.EngineException.Kind.*;

@Service
public class UploadSessions {
    public static final int PART_BYTES = 4 * 1024 * 1024;
    private static final Duration EXPIRY = Duration.ofHours(1);
    private static final Pattern SESSION_FILE = Pattern.compile("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.(session|part)");
    private static final int MAGIC = 0x55504C31;
    private final StorageEngine engine;
    private final UploadScanner scanner;
    private final Path directory;
    private final Clock clock;
    private final Map<UUID, Session> sessions = new HashMap<>();

    public UploadSessions(StorageEngine engine, String dataDirectory) throws IOException { this(engine, dataDirectory, new UploadScanner("", 3310)); }

    @Autowired
    public UploadSessions(StorageEngine engine, @Value("${chunkkeel.data-directory}") String dataDirectory, UploadScanner scanner) throws IOException {
        this(engine, dataDirectory, scanner, Clock.systemUTC());
    }

    UploadSessions(StorageEngine engine, String dataDirectory, UploadScanner scanner, Clock clock) throws IOException {
        this.engine = engine;
        this.scanner = scanner;
        this.clock = clock;
        directory = Path.of(dataDirectory).toAbsolutePath().normalize().resolve("uploads");
        Files.createDirectories(directory);
        recover();
    }

    private void recover() throws IOException {
        try (var paths = Files.list(directory)) {
            for (Path path : paths.toList()) {
                var match = SESSION_FILE.matcher(path.getFileName().toString());
                if (!match.matches() || !match.group(2).equals("session")) continue;
                UUID id = UUID.fromString(match.group(1));
                try {
                    Session session = load(id);
                    if (session.touched.isBefore(clock.instant().minus(EXPIRY))) { deleteFiles(id); continue; }
                    if (session.committed == null) {
                        Path part = path(id);
                        if (!Files.isRegularFile(part, LinkOption.NOFOLLOW_LINKS) || Files.size(part) < session.offset) throw new IOException("Missing acknowledged upload bytes");
                        try (var channel = FileChannel.open(part, StandardOpenOption.WRITE)) {
                            channel.truncate(session.offset);
                            channel.force(true);
                        }
                    } else Files.deleteIfExists(path(id));
                    sessions.put(id, session);
                } catch (IOException | EngineException | IllegalArgumentException ex) {
                    deleteFiles(id);
                }
            }
        }
        try (var paths = Files.list(directory)) {
            for (Path path : paths.toList()) {
                var match = SESSION_FILE.matcher(path.getFileName().toString());
                if (match.matches() && match.group(2).equals("part") && !sessions.containsKey(UUID.fromString(match.group(1)))) Files.deleteIfExists(path);
            }
        }
    }

    public synchronized UploadStatus start(String namespace, String name, long expected, UUID operation, long size, String sha256) throws IOException {
        expire();
        StorageEngine.validateNamespace(namespace);
        StorageEngine.validateName(name);
        if (size > Content.MAX_OBJECT_BYTES) throw new EngineException(TOO_LARGE, "Files must be 64 MiB or smaller");
        if (operation == null || expected < 0 || expected > Manifest.MAX_VERSION || size < 0 || !Content.validId(sha256)) {
            throw new EngineException(INVALID, "Invalid upload metadata");
        }
        for (Session session : sessions.values()) {
            if (session.namespace.equals(namespace) && session.operation.equals(operation)) {
                if (!session.name.equals(name) || session.expected != expected || session.size != size || !session.sha256.equals(sha256)) throw new EngineException(CONFLICT, "Upload operation ID already used");
                session.touched = clock.instant();
                save(session);
                return session.status();
            }
        }
        long activeForNamespace = sessions.values().stream().filter(session -> session.namespace.equals(namespace) && session.committed == null).count();
        if (sessions.size() >= 128) {
            Session oldest = sessions.values().stream().filter(session -> session.committed != null)
                    .min(java.util.Comparator.comparing(session -> session.touched)).orElse(null);
            if (oldest != null) { deleteFiles(oldest.id); sessions.remove(oldest.id); }
        }
        if (activeForNamespace >= 4 || sessions.size() >= 128) throw new EngineException(UNAVAILABLE, "Too many upload sessions. Finish or cancel an existing upload");
        UUID id = UUID.randomUUID();
        Files.createFile(path(id));
        Session session = new Session(id, namespace, name, expected, operation, size, sha256, clock.instant());
        try { save(session); }
        catch (IOException ex) { Files.deleteIfExists(path(id)); throw ex; }
        sessions.put(id, session);
        return session.status();
    }

    public synchronized UploadStatus status(String namespace, UUID id) throws IOException {
        return require(namespace, id).status();
    }

    public synchronized UploadStatus append(String namespace, UUID id, long offset, byte[] bytes) throws IOException {
        Session session = require(namespace, id);
        if (session.committed != null) return session.status();
        if (bytes.length == 0 || bytes.length > PART_BYTES || offset < 0 || offset > session.offset
                || offset > session.size - bytes.length) throw new EngineException(INVALID, "Invalid upload part or offset");
        if (offset < session.offset) {
            if (offset + bytes.length > session.offset) throw new EngineException(CONFLICT, "Upload offset has changed. Refresh upload status");
            try (FileChannel channel = FileChannel.open(path(id), StandardOpenOption.READ)) {
                var existing = ByteBuffer.allocate(bytes.length);
                channel.position(offset);
                while (existing.hasRemaining() && channel.read(existing) >= 0) { }
                if (existing.hasRemaining() || !Arrays.equals(bytes, existing.array())) throw new EngineException(CONFLICT, "Upload part differs from stored bytes");
            }
            return session.status();
        }
        try (FileChannel channel = FileChannel.open(path(id), StandardOpenOption.WRITE)) {
            try {
                channel.position(offset);
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            } catch (IOException exception) {
                channel.truncate(offset);
                throw exception;
            }
        }
        session.offset += bytes.length;
        try { save(session); }
        catch (IOException ex) {
            session.offset = offset;
            try (var channel = FileChannel.open(path(id), StandardOpenOption.WRITE)) {
                channel.truncate(offset);
                channel.force(true);
            } catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            throw ex;
        }
        return session.status();
    }

    public synchronized Manifest complete(String namespace, UUID id) throws IOException {
        Session session = require(namespace, id);
        if (session.committed != null) return session.committed;
        if (session.offset != session.size) throw new EngineException(CONFLICT, "Upload is incomplete. Send remaining parts");
        var digest = Content.digest();
        try (var input = new java.security.DigestInputStream(Files.newInputStream(path(id)), digest)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        if (!Content.hex(digest.digest()).equals(session.sha256)) throw new EngineException(CONFLICT, "Uploaded parts failed the expected checksum");
        if (scanner.enabled()) try (var input = Files.newInputStream(path(id))) { scanner.scan(input); }
        try (var input = Files.newInputStream(path(id))) {
            session.committed = engine.put(namespace, session.name, input, session.expected, session.operation);
        }
        try { save(session); }
        catch (IOException ex) { session.committed = null; throw ex; }
        Files.deleteIfExists(path(id));
        return session.committed;
    }

    public synchronized void cancel(String namespace, UUID id) throws IOException {
        Session session = require(namespace, id);
        if (session.committed != null) return;
        deleteFiles(id);
        sessions.remove(id);
    }

    private Session require(String namespace, UUID id) throws IOException {
        expire();
        Session session = sessions.get(id);
        if (session == null || !session.namespace.equals(namespace)) throw new EngineException(NOT_FOUND, "Upload session not found or expired");
        session.touched = clock.instant();
        return session;
    }

    private void expire() throws IOException {
        Instant threshold = clock.instant().minus(EXPIRY);
        var iterator = sessions.values().iterator();
        while (iterator.hasNext()) {
            Session session = iterator.next();
            if (session.touched.isBefore(threshold)) {
                deleteFiles(session.id);
                iterator.remove();
            }
        }
    }

    @Scheduled(initialDelay = 300_000, fixedDelay = 300_000)
    public synchronized void expireStale() {
        try { expire(); }
        catch (IOException ex) { org.slf4j.LoggerFactory.getLogger(UploadSessions.class).warn("upload_session_expiry_failed type={}", ex.getClass().getSimpleName()); }
    }

    private void save(Session session) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC);
            output.writeUTF(session.namespace);
            output.writeUTF(session.name);
            output.writeLong(session.expected);
            output.writeLong(session.operation.getMostSignificantBits());
            output.writeLong(session.operation.getLeastSignificantBits());
            output.writeLong(session.size);
            output.writeUTF(session.sha256);
            output.writeLong(session.offset);
            output.writeLong(session.touched.toEpochMilli());
            output.writeLong(session.committed == null ? 0 : session.committed.version());
        }
        bytes.write(Content.digest().digest(bytes.toByteArray()));
        AtomicFiles.write(sessionPath(session.id), bytes.toByteArray());
    }

    private Session load(UUID id) throws IOException {
        Path sidecar = sessionPath(id);
        if (!Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS) || Files.size(sidecar) > 1024) throw new IOException("Invalid staging session");
        byte[] data = Files.readAllBytes(sidecar);
        if (data.length < 32) throw new IOException("Truncated staging session");
        byte[] payload = Arrays.copyOf(data, data.length - 32);
        if (!Arrays.equals(Content.digest().digest(payload), Arrays.copyOfRange(data, payload.length, data.length))) throw new IOException("Staging checksum mismatch");
        try (var input = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (input.readInt() != MAGIC) throw new IOException("Unknown staging format");
            String namespace = input.readUTF();
            String name = input.readUTF();
            StorageEngine.validateNamespace(namespace);
            StorageEngine.validateName(name);
            long expected = input.readLong();
            UUID operation = new UUID(input.readLong(), input.readLong());
            long size = input.readLong();
            String sha = input.readUTF();
            long offset = input.readLong();
            Instant touched = Instant.ofEpochMilli(input.readLong());
            long committed = input.readLong();
            if (size < 0 || size > Content.MAX_OBJECT_BYTES || expected < 0 || expected > Manifest.MAX_VERSION || offset < 0 || offset > size
                    || !Content.validId(sha) || committed < 0 || input.read() != -1) throw new IOException("Invalid staging state");
            Session session = new Session(id, namespace, name, expected, operation, size, sha, touched);
            session.offset = offset;
            if (committed != 0) session.committed = engine.versions(namespace, name).stream()
                    .filter(manifest -> manifest.version() == committed && manifest.operation().equals(operation)).findFirst()
                    .orElseThrow(() -> new IOException("Committed upload version no longer retained"));
            return session;
        }
    }

    private void deleteFiles(UUID id) throws IOException {
        Files.deleteIfExists(sessionPath(id));
        Files.deleteIfExists(path(id));
    }

    private Path path(UUID id) { return directory.resolve(id + ".part"); }
    private Path sessionPath(UUID id) { return directory.resolve(id + ".session"); }

    private static final class Session {
        final UUID id;
        final String namespace;
        final String name;
        final long expected;
        final UUID operation;
        final long size;
        final String sha256;
        long offset;
        Instant touched;
        Manifest committed;

        Session(UUID id, String namespace, String name, long expected, UUID operation, long size, String sha256, Instant touched) {
            this.id = id;
            this.namespace = namespace;
            this.name = name;
            this.expected = expected;
            this.operation = operation;
            this.size = size;
            this.sha256 = sha256;
            this.touched = touched;
        }

        UploadStatus status() { return new UploadStatus(id, offset, size, PART_BYTES, committed != null); }
    }

    public record UploadStatus(UUID id, long offset, long size, int partBytes, boolean committed) {}
}
