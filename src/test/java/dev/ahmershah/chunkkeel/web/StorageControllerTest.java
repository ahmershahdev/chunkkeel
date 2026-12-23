package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageControllerTest {
    @TempDir Path directory;
    private final Principal operator = () -> "operator";

    @Test void validatesPaginationVersionScopesAndRangeSemantics() throws Exception {
        try (var engine = new StorageEngine(directory)) {
            var scanner = mock(UploadScanner.class);
            when(scanner.enabled()).thenReturn(true);
            var controller = new StorageController(engine, new UploadSessions(engine, directory.toString()), scanner, new SignedDownloads());
            byte[] payload = {1, 2, 3};
            var first = controller.upload(operator, "file", 0, UUID.randomUUID(), new MockMultipartFile("file", payload));
            verify(scanner).scan(any());
            for (int[] pair : new int[][]{{-1, 1}, {2001, 1}, {0, 0}, {0, 101}}) assertThrows(IllegalArgumentException.class, () -> controller.list(operator, "", false, pair[0], pair[1]));
            assertEquals(1, controller.list(operator, "", false, 0, 1).get("total"));
            assertEquals(1, controller.versions(operator, "file", true).size());
            assertEquals(206, download(controller, "file", "bytes=0-1", '"' + first.sha256() + '"').getStatus());
            assertArrayEquals(payload, download(controller, "file", "bytes=0-1", "stale").getContentAsByteArray());
            assertEquals(416, download(controller, "file", "bytes=0-0,2-2", null).getStatus());
            assertEquals(416, download(controller, "file", "bytes=3-4", null).getStatus());
            assertEquals(416, download(controller, "file", "bytes=-0", null).getStatus());
            assertEquals(416, download(controller, "file", "bytes=2-1", null).getStatus());
            assertArrayEquals(new byte[]{2, 3}, download(controller, "file", "bytes=-2", null).getContentAsByteArray());
            engine.put("operator", "empty", new ByteArrayInputStream(new byte[0]), 0, UUID.randomUUID());
            assertEquals(416, download(controller, "empty", "bytes=0-1", null).getStatus());
            engine.delete("operator", "file", 1, UUID.randomUUID());
            assertThrows(EngineException.class, () -> controller.downloadLink(operator, "file", 2));
            assertThrows(EngineException.class, () -> controller.downloadLink(operator, "file", 9));
            assertNotNull(controller.downloadLink(operator, "file", 1));
        }
    }

    @Test void concurrentDownloadLimitReturnsBackpressureAndReleasesSlots() throws Exception {
        try (var engine = new StorageEngine(directory); var executor = Executors.newFixedThreadPool(4)) {
            var controller = new StorageController(engine, new UploadSessions(engine, directory.toString()), new UploadScanner("", 3310), new SignedDownloads());
            engine.put("operator", "file", new ByteArrayInputStream(new byte[]{7}), 0, UUID.randomUUID());
            var entered = new CountDownLatch(4);
            var release = new CountDownLatch(1);
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            try {
                for (int i = 0; i < 4; i++) tasks.add(executor.submit(() -> {
                    var response = mock(jakarta.servlet.http.HttpServletResponse.class);
                    when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener listener) {}
                        @Override public void write(int value) throws IOException {
                            entered.countDown();
                            try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("test latch timeout"); }
                            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException(ex); }
                        }
                    });
                    controller.download(operator, "file", null, null, null, response);
                    return null;
                }));
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertEquals(EngineException.Kind.UNAVAILABLE, assertThrows(EngineException.class, () -> download(controller, "file", null, null)).kind());
            } finally { release.countDown(); }
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
            assertEquals(200, download(controller, "file", null, null).getStatus());
            Thread.currentThread().interrupt();
            try { assertThrows(EngineException.class, () -> download(controller, "file", null, null)); }
            finally { Thread.interrupted(); }
        }
    }

    @Test void mapsEngineErrorsAndMaintenanceConfiguration() throws Exception {
        var errors = new ApiErrors();
        var statuses = List.of(400, 404, 409, 413, 503);
        var kinds = List.of(EngineException.Kind.INVALID, EngineException.Kind.NOT_FOUND, EngineException.Kind.CONFLICT, EngineException.Kind.TOO_LARGE, EngineException.Kind.UNAVAILABLE);
        for (int i = 0; i < statuses.size(); i++) assertEquals(statuses.get(i), errors.engine(new EngineException(kinds.get(i), "fixture")).getStatusCode().value());
        assertEquals(413, errors.tooLarge().getStatusCode().value());
        assertEquals(503, errors.io(new IOException()).getStatusCode().value());
        try (var engine = new StorageEngine(directory)) {
            assertThrows(IllegalArgumentException.class, () -> new IntegrityMaintenance(engine, 0, true));
            assertThrows(IllegalArgumentException.class, () -> new IntegrityMaintenance(engine, 129, true));
            new IntegrityMaintenance(engine, 1, false).run();
            engine.put("operator", "file", new ByteArrayInputStream(new byte[]{7}), 0, UUID.randomUUID());
            new IntegrityMaintenance(engine, 1, true).run();
            assertNotNull(engine.scrubStatus("operator").lastRun());
        }
    }

    private MockHttpServletResponse download(StorageController controller, String name, String range, String ifRange) throws IOException {
        var response = new MockHttpServletResponse();
        controller.download(operator, name, null, range, ifRange, response);
        return response;
    }
}
