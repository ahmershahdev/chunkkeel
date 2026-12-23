package dev.ahmershah.chunkkeel.engine;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Balanced levels with duplication of an unpaired final node. */
public final class MerkleTree {
    private final List<List<String>> levels = new ArrayList<>();

    public MerkleTree(List<String> leaves) {
        for (String leaf : leaves) validateHash(leaf);
        levels.add(new ArrayList<>(leaves));
        List<String> level = levels.getFirst();
        while (level.size() > 1) {
            var parents = new ArrayList<String>((level.size() + 1) / 2);
            for (int i = 0; i < level.size(); i += 2) parents.add(parent(level, i));
            levels.add(parents);
            level = parents;
        }
    }

    public String root() {
        return levels.getFirst().isEmpty() ? Content.hash(new byte[0]) : levels.getLast().getFirst();
    }

    public int size() { return levels.getFirst().size(); }

    public void update(int index, String hash) {
        validateIndex(index);
        validateHash(hash);
        levels.getFirst().set(index, hash);
        for (int level = 0; level < levels.size() - 1; level++) {
            int left = index & ~1;
            index /= 2;
            levels.get(level + 1).set(index, parent(levels.get(level), left));
        }
    }

    public Proof proof(int index) {
        validateIndex(index);
        int original = index;
        var siblings = new ArrayList<String>();
        for (int level = 0; level < levels.size() - 1; level++) {
            List<String> hashes = levels.get(level);
            siblings.add(hashes.get(Math.min(index ^ 1, hashes.size() - 1)));
            index /= 2;
        }
        return new Proof(original, size(), List.copyOf(siblings));
    }

    public static boolean verify(String leaf, String root, Proof proof) {
        if (!Content.validId(leaf) || !Content.validId(root) || proof.index() < 0 || proof.index() >= proof.leafCount()) return false;
        String result = leaf;
        int index = proof.index();
        int width = proof.leafCount();
        for (String sibling : proof.siblings()) {
            if (width <= 1 || !Content.validId(sibling)) return false;
            if ((index ^ 1) >= width && !sibling.equals(result)) return false;
            result = (index & 1) == 0 ? hashPair(result, sibling) : hashPair(sibling, result);
            index /= 2;
            width = (width >>> 1) + (width & 1);
        }
        return width == 1 && result.equals(root);
    }

    private static String parent(List<String> hashes, int left) {
        return hashPair(hashes.get(left), hashes.get(Math.min(left + 1, hashes.size() - 1)));
    }

    private static String hashPair(String left, String right) { return Content.hash(HexFormat.of().parseHex(left + right)); }
    private static void validateHash(String hash) { if (!Content.validId(hash)) throw new IllegalArgumentException("Invalid Merkle hash"); }
    private void validateIndex(int index) { if (index < 0 || index >= size()) throw new IllegalArgumentException("Invalid leaf index"); }

    public record Proof(int index, int leafCount, List<String> siblings) {
        public Proof { siblings = List.copyOf(siblings); }
    }
}
