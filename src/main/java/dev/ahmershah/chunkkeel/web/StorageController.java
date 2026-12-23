package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Manifest;
import dev.ahmershah.chunkkeel.engine.EngineException;
import dev.ahmershah.chunkkeel.engine.StorageEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/api")
public class StorageController {
    private static final Logger LOG = LoggerFactory.getLogger(StorageController.class);
    private final StorageEngine engine;
    private final UploadSessions uploads;
    private final UploadScanner scanner;
    private final SignedDownloads signedDownloads;
    private final Semaphore downloads = new Semaphore(4);

    public StorageController(StorageEngine engine, UploadSessions uploads, UploadScanner scanner, SignedDownloads signedDownloads) {
        this.engine = engine;
        this.uploads = uploads;
        this.scanner = scanner;
        this.signedDownloads = signedDownloads;
    }

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token) { return Map.of("token", token.getToken(), "header", token.getHeaderName()); }

    @GetMapping("/overview")
    StorageEngine.Overview overview(Principal principal) throws IOException { return engine.overview(principal.getName()); }

    @GetMapping("/objects")
    Map<String, Object> list(Principal principal, @RequestParam(defaultValue = "") String query,
                             @RequestParam(defaultValue = "false") boolean includeDeleted,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int limit) {
        if (page < 0 || page > 2_000 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid pagination");
        var objects = engine.list(principal.getName(), query, includeDeleted);
        int start = Math.min(page * limit, objects.size());
        return Map.of("items", objects.subList(start, Math.min(start + limit, objects.size())), "total", objects.size(), "page", page, "limit", limit);
    }

    @PostMapping(value = "/objects", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Manifest upload(Principal principal, @RequestParam String name, @RequestParam long expected,
                    @RequestParam UUID operation, @RequestParam MultipartFile file) throws IOException {
        if (scanner.enabled()) try (var stream = file.getInputStream()) { scanner.scan(stream); }
        try (var stream = file.getInputStream()) {
            Manifest manifest = engine.put(principal.getName(), name, stream, expected, operation);
            audit(principal, "upload", manifest.operation());
            return manifest;
        }
    }

    @PostMapping("/uploads")
    UploadSessions.UploadStatus startUpload(Principal principal, @RequestParam String name, @RequestParam long expected,
                                            @RequestParam UUID operation, @RequestParam long size, @RequestParam String sha256) throws IOException {
        return uploads.start(principal.getName(), name, expected, operation, size, sha256);
    }

    @GetMapping("/uploads/{id}")
    UploadSessions.UploadStatus uploadStatus(Principal principal, @PathVariable UUID id) throws IOException {
        return uploads.status(principal.getName(), id);
    }

    @PutMapping(value = "/uploads/{id}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    UploadSessions.UploadStatus uploadPart(Principal principal, @PathVariable UUID id, @RequestParam long offset,
                                          HttpServletRequest request) throws IOException {
        try (var input = request.getInputStream()) {
            return uploads.append(principal.getName(), id, offset, input.readNBytes(UploadSessions.PART_BYTES + 1));
        }
    }

    @PostMapping("/uploads/{id}/complete")
    Manifest completeUpload(Principal principal, @PathVariable UUID id) throws IOException {
        Manifest manifest = uploads.complete(principal.getName(), id);
        audit(principal, "upload_complete", manifest.operation());
        return manifest;
    }

    @DeleteMapping("/uploads/{id}")
    ResponseEntity<Void> cancelUpload(Principal principal, @PathVariable UUID id) throws IOException {
        uploads.cancel(principal.getName(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/versions")
    List<?> versions(Principal principal, @RequestParam String name, @RequestParam(defaultValue = "false") boolean summary) {
        return summary ? engine.versionSummaries(principal.getName(), name) : engine.versions(principal.getName(), name);
    }

    @GetMapping("/objects/proof")
    StorageEngine.ChunkProof proof(Principal principal, @RequestParam String name, @RequestParam long version, @RequestParam int chunk) {
        return engine.proof(principal.getName(), name, version, chunk);
    }

    @PostMapping("/objects/delete")
    Manifest delete(Principal principal, @RequestParam String name, @RequestParam long expected, @RequestParam UUID operation) throws IOException {
        Manifest manifest = engine.delete(principal.getName(), name, expected, operation);
        audit(principal, "delete", operation);
        return manifest;
    }

    @PostMapping("/objects/restore")
    Manifest restore(Principal principal, @RequestParam String name, @RequestParam long version,
                     @RequestParam long expected, @RequestParam UUID operation) throws IOException {
        Manifest manifest = engine.restore(principal.getName(), name, version, expected, operation);
        audit(principal, "restore", operation);
        return manifest;
    }

    @PostMapping("/objects/prune")
    Map<String, Integer> prune(Principal principal, @RequestParam String name, @RequestParam long expected,
                              @RequestParam int keep) throws IOException {
        int removed = engine.prune(principal.getName(), name, expected, keep);
        LOG.info("storage_audit actor={} action=prune removed_versions={}", principal.getName(), removed);
        return Map.of("removedVersions", removed);
    }

    @GetMapping("/download")
    void download(Principal principal, @RequestParam String name, @RequestParam(required = false) Long version,
                                    @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                                    @RequestHeader(value = HttpHeaders.IF_RANGE, required = false) String ifRange,
                                    HttpServletResponse response) throws IOException {
        serveDownload(principal.getName(), name, version, range, ifRange, response);
    }

    @PostMapping("/download-link")
    SignedDownloads.Link downloadLink(Principal principal, @RequestParam String name, @RequestParam long version) {
        boolean exists = engine.versions(principal.getName(), name).stream().anyMatch(manifest -> manifest.version() == version && !manifest.deleted());
        if (!exists) throw new EngineException(EngineException.Kind.NOT_FOUND, "Version not found");
        LOG.info("storage_audit actor={} action=download_link version={}", principal.getName(), version);
        return signedDownloads.issue(principal.getName(), name, version);
    }

    @GetMapping("/download/signed")
    void signedDownload(@RequestParam String token, @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                        @RequestHeader(value = HttpHeaders.IF_RANGE, required = false) String ifRange, HttpServletResponse response) throws IOException {
        response.setHeader("Referrer-Policy", "no-referrer");
        var scope = signedDownloads.verify(token);
        serveDownload(scope.namespace(), scope.name(), scope.version(), range, ifRange, response);
    }

    private void serveDownload(String namespace, String name, Long version, String range, String ifRange, HttpServletResponse response) throws IOException {
        try {
            if (!downloads.tryAcquire(2, TimeUnit.SECONDS)) throw new EngineException(EngineException.Kind.UNAVAILABLE, "Download capacity is busy. Retry shortly");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EngineException(EngineException.Kind.UNAVAILABLE, "Download interrupted. Retry shortly");
        }
        try {
            var object = engine.download(namespace, name, version);
            byte[] bytes = object.bytes();
            String etag = '"' + object.manifest().sha256() + '"';
            int start = 0;
            int length = bytes.length;
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString());
            response.setHeader(HttpHeaders.ETAG, etag);
            response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
            if (range != null && (ifRange == null || ifRange.equals(etag))) {
                try {
                    List<org.springframework.http.HttpRange> ranges = org.springframework.http.HttpRange.parseRanges(range);
                    if (ranges.size() != 1 || bytes.length == 0) throw new IllegalArgumentException();
                    long first = ranges.getFirst().getRangeStart(bytes.length);
                    long last = ranges.getFirst().getRangeEnd(bytes.length);
                    // HttpRange validates ordering and nonnegative endpoints when parsing.
                    if (first >= bytes.length) throw new IllegalArgumentException();
                    start = (int) first;
                    length = (int) (last - first + 1);
                    response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + first + "-" + last + "/" + bytes.length);
                    response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
                } catch (IllegalArgumentException ex) {
                    response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + bytes.length);
                    response.setStatus(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value());
                    response.setContentLength(0);
                    return;
                }
            }
            response.setContentLength(length);
            response.getOutputStream().write(bytes, start, length);
        } finally { downloads.release(); }
    }

    @PostMapping("/nodes/{node}")
    StorageEngine.Overview node(Principal principal, @PathVariable String node, @RequestParam boolean online,
                                @RequestParam(required = false) Long epoch) throws IOException {
        engine.setNodeOnline(node, online, epoch);
        LOG.info("storage_audit actor={} action=node_state node={} online={}", principal.getName(), node, online);
        return engine.overview(principal.getName());
    }

    @GetMapping("/nodes/capacity")
    List<StorageEngine.NodeCapacity> capacities() { return engine.capacities(); }

    @GetMapping("/nodes/cache")
    StorageEngine.CacheStatus cache() { return engine.cacheStatus(); }

    @PostMapping("/scrub")
    StorageEngine.ScrubStatus scrub(Principal principal, @RequestParam(defaultValue = "16") int batch) {
        return engine.scrub(principal.getName(), batch);
    }

    @GetMapping("/scrub")
    StorageEngine.ScrubStatus scrubStatus(Principal principal) { return engine.scrubStatus(principal.getName()); }

    @PostMapping("/repair")
    StorageEngine.RepairResult repair(Principal principal) throws IOException {
        var result = engine.repair(principal.getName());
        LOG.info("storage_audit actor={} action=repair repaired={} unavailable={} relocated={}", principal.getName(),
                result.repairedReplicas(), result.unavailableChunks(), result.relocatedReplicas());
        return result;
    }

    @PostMapping("/garbage-collection")
    Map<String, Integer> collect(Principal principal) throws IOException {
        int removed = engine.collectGarbage(principal.getName());
        LOG.info("storage_audit actor={} action=collect removed={}", principal.getName(), removed);
        return Map.of("removedReplicas", removed);
    }

    private static void audit(Principal principal, String action, UUID operation) {
        LOG.info("storage_audit actor={} action={} operation={}", principal.getName(), action, operation);
    }
}
