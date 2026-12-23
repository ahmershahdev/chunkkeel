package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UploadSessionsTest {
    @TempDir Path root;

    @Test
    void expiresStagingInMemoryAndDuringRestartAndRemovesOrphans() throws Exception {
        var clock = new MutableClock();
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString(), new UploadScanner("", 3310), clock);
            UUID stale = sessions.start("operator", "stale", 0, UUID.randomUUID(), 0, Content.hash(new byte[0])).id();
            clock.now = clock.now.plusSeconds(3601);
            sessions.expireStale();
            assertThrows(EngineException.class, () -> sessions.status("operator", stale));
            UUID beforeRestart = sessions.start("operator", "restart", 0, UUID.randomUUID(), 0, Content.hash(new byte[0])).id();
            clock.now = clock.now.plusSeconds(3601);
            Path orphan = root.resolve("uploads").resolve(UUID.randomUUID() + ".part");
            Files.write(orphan, new byte[]{1});
            Path unrelated = root.resolve("uploads/unrelated.txt");
            Files.writeString(unrelated, "keep");
            var recovered = new UploadSessions(engine, root.toString(), new UploadScanner("", 3310), clock);
            assertThrows(EngineException.class, () -> recovered.status("operator", beforeRestart));
            assertFalse(Files.exists(orphan));
            assertTrue(Files.exists(unrelated));
        }
    }

    @Test
    void enforcesGlobalSessionLimitAndEvictsPreviouslyCommittedEntry() throws Exception {
        var clock = new MutableClock();
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString(), new UploadScanner("", 3310), clock);
            String empty = Content.hash(new byte[0]);
            UUID first = sessions.start("account-0", "file", 0, UUID.randomUUID(), 0, empty).id();
            for (int i = 1; i < 128; i++) sessions.start("account-" + i, "file", 0, UUID.randomUUID(), 0, empty);
            assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> sessions.start("overflow", "file", 0, UUID.randomUUID(), 0, empty)).kind());
            sessions.complete("account-0", first);
            sessions.start("overflow", "file", 0, UUID.randomUUID(), 0, empty);
            assertThrows(EngineException.class, () -> sessions.status("account-0", first));
            assertEquals(0, engine.download("account-0", "file", null).bytes().length);
        }
    }

    @Test
    void rejectsMalformedDurableSessionsAndMissingAcknowledgedData() throws Exception {
        var clock = new MutableClock();
        try (var engine = new StorageEngine(root)) {
            Path uploads = Files.createDirectories(root.resolve("uploads"));
            String checksum = Content.hash(new byte[]{1});
            UUID operation = UUID.randomUUID();
            for (long[] fields : List.of(new long[]{-1, 0, 0, 0}, new long[]{0, Content.MAX_OBJECT_BYTES + 1, 0, 0},
                    new long[]{0, -1, 0, 0}, new long[]{Long.MAX_VALUE, 1, 0, 0}, new long[]{0, 1, -1, 0},
                    new long[]{0, 1, 2, 0}, new long[]{0, 1, 0, -1})) {
                UUID id = UUID.randomUUID();
                writeSidecar(uploads, id, 0x55504C31, "operator", "file", operation, fields, checksum, clock.now, false);
            }
            writeSidecar(uploads, UUID.randomUUID(), 0, "operator", "file", operation, new long[]{0, 1, 0, 0}, checksum, clock.now, false);
            writeSidecar(uploads, UUID.randomUUID(), 0x55504C31, "operator", "file", operation, new long[]{0, 1, 0, 0}, "bad", clock.now, false);
            writeSidecar(uploads, UUID.randomUUID(), 0x55504C31, "operator", "file", operation, new long[]{0, 1, 0, 0}, checksum, clock.now, true);
            UUID missing = UUID.randomUUID();
            writeSidecar(uploads, missing, 0x55504C31, "operator", "file", operation, new long[]{0, 1, 1, 0}, checksum, clock.now, false);
            UUID shortPart = UUID.randomUUID();
            writeSidecar(uploads, shortPart, 0x55504C31, "operator", "file", operation, new long[]{0, 1, 1, 0}, checksum, clock.now, false);
            Files.write(uploads.resolve(shortPart + ".part"), new byte[0]);
            Files.write(uploads.resolve(UUID.randomUUID() + ".session"), new byte[1025]);
            Files.write(uploads.resolve(UUID.randomUUID() + ".session"), new byte[31]);
            Files.createDirectory(uploads.resolve(UUID.randomUUID() + ".session"));
            engine.put("operator", "file", new java.io.ByteArrayInputStream(new byte[]{1}), 0, operation);
            engine.put("operator", "file", new java.io.ByteArrayInputStream(new byte[]{2}), 1, UUID.randomUUID());
            writeSidecar(uploads, UUID.randomUUID(), 0x55504C31, "operator", "file", UUID.randomUUID(), new long[]{0, 1, 1, 1}, checksum, clock.now, false);
            new UploadSessions(engine, root.toString(), new UploadScanner("", 3310), clock);
            try (var paths = Files.list(uploads)) { assertEquals(0, paths.count()); }
        }
    }

    @Test
    void failedJournalWriteRollsBackAcknowledgedOffsetAndDetectsTruncatedReplay() throws Exception {
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            byte[] data = {1, 2};
            UUID id = sessions.start("operator", "file", 0, UUID.randomUUID(), 2, Content.hash(data)).id();
            Path sidecar = root.resolve("uploads").resolve(id + ".session");
            Path part = root.resolve("uploads").resolve(id + ".part");
            try (var atomic = org.mockito.Mockito.mockStatic(dev.ahmershah.chunkkeel.engine.AtomicFiles.class)) {
                atomic.when(() -> dev.ahmershah.chunkkeel.engine.AtomicFiles.write(org.mockito.ArgumentMatchers.eq(sidecar), org.mockito.ArgumentMatchers.any(byte[].class)))
                        .thenThrow(new IOException("simulated journal error"));
                assertThrows(IOException.class, () -> sessions.append("operator", id, 0, data));
            }
            assertEquals(0, sessions.status("operator", id).offset());
            assertEquals(0, Files.size(part));
            sessions.append("operator", id, 0, data);
            Files.write(part, new byte[]{1});
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 0, data));
        }
    }

    private void writeSidecar(Path uploads, UUID id, int magic, String namespace, String name, UUID operation, long[] fields, String hash, Instant touched, boolean trailing) throws IOException {
        var payload = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(payload)) {
            out.writeInt(magic); out.writeUTF(namespace); out.writeUTF(name);
            out.writeLong(fields[0]); out.writeLong(operation.getMostSignificantBits()); out.writeLong(operation.getLeastSignificantBits());
            out.writeLong(fields[1]); out.writeUTF(hash); out.writeLong(fields[2]); out.writeLong(touched.toEpochMilli()); out.writeLong(fields[3]);
            if (trailing) out.writeByte(1);
        }
        payload.write(Content.digest().digest(payload.toByteArray()));
        Files.write(uploads.resolve(id + ".session"), payload.toByteArray());
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }

    @Test
    void validatesSessionLimitsOffsetsAndCorruptedJournals() throws Exception {
        byte[] bytes = {1, 2, 3, 4};
        String checksum = Content.hash(bytes);
        UUID operation = UUID.randomUUID();
        UUID id;
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            assertEquals(EngineException.Kind.TOO_LARGE, assertThrows(EngineException.class,
                    () -> sessions.start("operator", "big.bin", 0, operation, Content.MAX_OBJECT_BYTES + 1, checksum)).kind());
            for (long invalid : new long[]{-1, Long.MAX_VALUE}) {
                assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", invalid, operation, 4, checksum));
            }
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 0, null, 4, checksum));
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 0, operation, -1, checksum));
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 0, operation, 4, "invalid"));
            id = sessions.start("operator", "x.bin", 0, operation, 4, checksum).id();
            assertThrows(EngineException.class, () -> sessions.start("operator", "other.bin", 0, operation, 4, checksum));
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 1, operation, 4, checksum));
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 0, operation, 3, checksum));
            assertThrows(EngineException.class, () -> sessions.start("operator", "x.bin", 0, operation, 4, Content.hash(new byte[]{0})));
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 0, new byte[0]));
            assertThrows(EngineException.class, () -> sessions.append("operator", id, -1, bytes));
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 1, bytes));
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 0, new byte[UploadSessions.PART_BYTES + 1]));
            sessions.append("operator", id, 0, new byte[]{1, 2});
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 1, new byte[]{2, 3}));
            assertThrows(EngineException.class, () -> sessions.append("operator", id, 2, new byte[]{3, 4, 5}));
            for (int index = 0; index < 3; index++) sessions.start("operator", "other-" + index, 0, UUID.randomUUID(), 0, Content.hash(new byte[0]));
            assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class,
                    () -> sessions.start("operator", "overflow", 0, UUID.randomUUID(), 0, Content.hash(new byte[0]))).kind());
            sessions.start("client", "independent.bin", 0, UUID.randomUUID(), 0, Content.hash(new byte[0]));
        }
        Path sidecar = root.resolve("uploads").resolve(id + ".session");
        byte[] damaged = Files.readAllBytes(sidecar);
        damaged[0] ^= 1;
        Files.write(sidecar, damaged);
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            assertThrows(EngineException.class, () -> sessions.status("operator", id));
            assertFalse(Files.exists(sidecar));
            assertFalse(Files.exists(root.resolve("uploads").resolve(id + ".part")));
        }
    }

    @Test
    void restartsRecoverAcknowledgedPartsAndCommittedSession() throws Exception {
        byte[] whole = {1, 2, 3, 4};
        UUID operation = UUID.randomUUID();
        UUID id;
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            id = sessions.start("operator", "resume.bin", 0, operation, whole.length, Content.hash(whole)).id();
            sessions.append("operator", id, 0, new byte[]{1, 2});
            Files.write(root.resolve("uploads").resolve(id + ".part"), new byte[]{99}, StandardOpenOption.APPEND);
        }
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            assertEquals(2, sessions.status("operator", id).offset());
            assertEquals(2, Files.size(root.resolve("uploads").resolve(id + ".part")));
            sessions.append("operator", id, 2, new byte[]{3, 4});
            assertEquals(1, sessions.complete("operator", id).version());
        }
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            assertTrue(sessions.status("operator", id).committed());
            assertEquals(1, sessions.complete("operator", id).version());
            assertTrue(sessions.append("operator", id, 0, whole).committed());
            sessions.cancel("operator", id);
            assertTrue(sessions.status("operator", id).committed());
            assertArrayEquals(whole, engine.download("operator", "resume.bin", null).bytes());
        }
    }

    @Test
    void resumablePartsAreScopedVerifiedAndIdempotent() throws Exception {
        try (var engine = new StorageEngine(root)) {
            var sessions = new UploadSessions(engine, root.toString());
            byte[] whole = "abcdef".getBytes(StandardCharsets.UTF_8);
            byte[] first = "abc".getBytes(StandardCharsets.UTF_8);
            UUID operation = UUID.randomUUID();
            var session = sessions.start("operator", "resume.txt", 0, operation, whole.length, Content.hash(whole));
            assertEquals(session, sessions.start("operator", "resume.txt", 0, operation, whole.length, Content.hash(whole)));
            assertEquals(EngineException.Kind.NOT_FOUND, assertThrows(EngineException.class,
                    () -> sessions.status("client", session.id())).kind());
            assertEquals(3, sessions.append("operator", session.id(), 0, first).offset());
            assertEquals(3, sessions.append("operator", session.id(), 0, first).offset());
            assertThrows(EngineException.class, () -> sessions.append("operator", session.id(), 0, new byte[]{1, 2, 3}));
            assertThrows(EngineException.class, () -> sessions.complete("operator", session.id()));
            assertEquals(6, sessions.append("operator", session.id(), 3, "def".getBytes(StandardCharsets.UTF_8)).offset());
            var manifest = sessions.complete("operator", session.id());
            assertEquals(manifest, sessions.complete("operator", session.id()));
            assertArrayEquals(whole, engine.download("operator", "resume.txt", null).bytes());
            var invalid = sessions.start("operator", "invalid.txt", 0, UUID.randomUUID(), 3, Content.hash(new byte[]{0}));
            sessions.append("operator", invalid.id(), 0, first);
            assertThrows(EngineException.class, () -> sessions.complete("operator", invalid.id()));
            sessions.cancel("operator", invalid.id());
            assertThrows(EngineException.class, () -> sessions.status("operator", invalid.id()));
            assertTrue(engine.list("operator", "invalid", true).isEmpty());
        }
    }
}
