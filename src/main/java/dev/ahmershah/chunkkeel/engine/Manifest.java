package dev.ahmershah.chunkkeel.engine;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Manifest(long version, UUID operation, Instant created, long size, String sha256,
                       String merkleRoot, List<Chunk> chunks, boolean deleted, Long restoredFrom) {
    public static final long MAX_VERSION = 1_000_000_000L;

    public Manifest {
        chunks = List.copyOf(chunks);
        if (version < 1 || version > MAX_VERSION || operation == null || created == null || size < 0 || size > Content.MAX_OBJECT_BYTES
                || !Content.validId(sha256) || !Content.validId(merkleRoot)
                || chunks.stream().mapToLong(Chunk::size).sum() != size
                || !Content.merkleRoot(chunks.stream().map(Chunk::id).toList()).equals(merkleRoot)
                || (size == 0 && !sha256.equals(Content.hash(new byte[0])))
                || (deleted && (size != 0 || restoredFrom != null))
                || (restoredFrom != null && (restoredFrom < 1 || restoredFrom >= version))) {
            throw new IllegalArgumentException("Invalid manifest");
        }
    }

    public record Chunk(String id, int size) {
        public Chunk {
            if (!Content.validId(id) || size < 1 || size > Content.CHUNK_SIZE) {
                throw new IllegalArgumentException("Invalid chunk reference");
            }
        }
    }
}
