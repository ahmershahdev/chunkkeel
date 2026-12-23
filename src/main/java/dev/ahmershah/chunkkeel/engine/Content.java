package dev.ahmershah.chunkkeel.engine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

public final class Content {
    public static final int CHUNK_SIZE = 256 * 1024;
    public static final long MAX_OBJECT_BYTES = 64L * 1024 * 1024;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    private Content() {}

    public static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    public static String hash(byte[] bytes) {
        return hex(digest().digest(bytes));
    }

    public static String chunkId(String namespace, byte[] bytes) {
        MessageDigest digest = digest();
        digest.update(namespace.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        return hex(digest.digest(bytes));
    }

    public static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static String merkleRoot(List<String> leaves) {
        return new MerkleTree(leaves).root();
    }
}
