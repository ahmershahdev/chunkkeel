package dev.ahmershah.chunkkeel.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.Set;

/** B+ tree with linked leaves, fixed fanout and serializable structural pages. */
public final class BPlusTree<K extends Comparable<K>, V> {
    private final int fanout;
    private Node root = new Node(true);
    private int size;

    public BPlusTree(int fanout) {
        if (fanout < 3) throw new IllegalArgumentException("Fanout must be at least three");
        this.fanout = fanout;
    }

    public V get(K key) {
        Node leaf = leaf(key);
        int index = Collections.binarySearch(leaf.keys, key);
        return index >= 0 ? leaf.values.get(index) : null;
    }

    public void put(K key, V value) {
        java.util.Objects.requireNonNull(key);
        java.util.Objects.requireNonNull(value);
        Split split = insert(root, key, value);
        if (split != null) {
            Node parent = new Node(false);
            parent.keys.add(split.separator);
            parent.children.add(root);
            parent.children.add(split.right);
            root = parent;
        }
    }

    public int size() { return size; }

    public boolean remove(K key) {
        if (!delete(root, key)) return false;
        size--;
        if (!root.leaf && root.children.size() == 1) root = root.children.getFirst();
        return true;
    }

    private boolean delete(Node node, K key) {
        if (node.leaf) {
            int position = Collections.binarySearch(node.keys, key);
            if (position < 0) return false;
            node.keys.remove(position);
            node.values.remove(position);
            return true;
        }
        int position = childIndex(node, key);
        Node child = node.children.get(position);
        if (!delete(child, key)) return false;
        if (occupancy(child) < minimum(child)) rebalance(node, position);
        separators(node);
        return true;
    }

    private void rebalance(Node parent, int position) {
        Node child = parent.children.get(position);
        Node left = position > 0 ? parent.children.get(position - 1) : null;
        Node right = position + 1 < parent.children.size() ? parent.children.get(position + 1) : null;
        if (left != null && occupancy(left) > minimum(left)) {
            if (child.leaf) {
                child.keys.addFirst(left.keys.removeLast());
                child.values.addFirst(left.values.removeLast());
            } else {
                child.children.addFirst(left.children.removeLast());
                separators(left);
                separators(child);
            }
        } else if (right != null && occupancy(right) > minimum(right)) {
            if (child.leaf) {
                child.keys.add(right.keys.removeFirst());
                child.values.add(right.values.removeFirst());
            } else {
                child.children.add(right.children.removeFirst());
                separators(right);
                separators(child);
            }
        } else if (left != null) {
            merge(left, child);
            parent.children.remove(position);
        } else {
            merge(child, right);
            parent.children.remove(position + 1);
        }
    }

    private void merge(Node left, Node right) {
        if (left.leaf) {
            left.keys.addAll(right.keys);
            left.values.addAll(right.values);
            left.next = right.next;
        } else {
            left.children.addAll(right.children);
            separators(left);
        }
    }

    private int occupancy(Node node) { return node.leaf ? node.keys.size() : node.children.size(); }
    private int minimum(Node node) { return node.leaf ? fanout / 2 : (fanout + 1) / 2; }

    private K minimumKey(Node node) {
        while (!node.leaf) node = node.children.getFirst();
        return node.keys.getFirst();
    }

    private void separators(Node node) {
        node.keys.clear();
        for (int i = 1; i < node.children.size(); i++) node.keys.add(minimumKey(node.children.get(i)));
    }

    List<Page<K, V>> pages() {
        var nodes = new ArrayList<Node>();
        var identities = new IdentityHashMap<Node, Integer>();
        nodes.add(root);
        identities.put(root, 0);
        for (int i = 0; i < nodes.size(); i++) {
            for (Node child : nodes.get(i).children) {
                identities.put(child, nodes.size());
                nodes.add(child);
            }
        }
        var pages = new ArrayList<Page<K, V>>();
        for (Node node : nodes) pages.add(new Page<>(node.leaf, List.copyOf(node.keys), List.copyOf(node.values),
                node.children.stream().map(identities::get).toList(), node.next == null ? -1 : identities.get(node.next)));
        return List.copyOf(pages);
    }

    static <K extends Comparable<K>, V> BPlusTree<K, V> restore(int fanout, List<Page<K, V>> pages) {
        var tree = new BPlusTree<K, V>(fanout);
        if (pages.isEmpty()) throw new IllegalArgumentException("Missing root page");
        var nodes = tree.initializePages(pages);
        tree.root = nodes.getFirst();
        var visited = new HashSet<BPlusTree<K, V>.Node>();
        var leaves = new ArrayList<BPlusTree<K, V>.Node>();
        tree.validatePage(tree.root, true, visited, leaves);
        if (visited.size() != nodes.size()) throw new IllegalArgumentException("Unreachable index page");
        for (int i = 0; i < leaves.size(); i++) {
            var leaf = leaves.get(i);
            if (leaf.next != (i + 1 < leaves.size() ? leaves.get(i + 1) : null)) throw new IllegalArgumentException("Invalid leaf links");
            if (i > 0 && leaves.get(i - 1).keys.getLast().compareTo(leaf.keys.getFirst()) >= 0) throw new IllegalArgumentException("Overlapping leaf keys");
            tree.size += leaf.keys.size();
        }
        return tree;
    }

    private List<Node> initializePages(List<Page<K, V>> pages) {
        var nodes = new ArrayList<Node>();
        for (var page : pages) {
            Node node = new Node(page.leaf());
            node.keys.addAll(page.keys());
            node.values.addAll(page.values());
            nodes.add(node);
        }
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            Node node = nodes.get(i);
            for (int child : page.children()) node.children.add(pageAt(nodes, child));
            if (page.next() != -1) node.next = pageAt(nodes, page.next());
        }
        return nodes;
    }

    private Node pageAt(List<Node> nodes, int index) {
        if (index < 0 || index >= nodes.size()) throw new IllegalArgumentException("Invalid page reference");
        return nodes.get(index);
    }

    private int validatePage(Node node, boolean rootPage, Set<Node> visited, List<Node> leaves) {
        if (!visited.add(node) || node.keys.size() >= fanout || (!rootPage && occupancy(node) < minimum(node))) {
            throw new IllegalArgumentException("Invalid index page occupancy or topology");
        }
        for (int i = 1; i < node.keys.size(); i++) {
            if (node.keys.get(i - 1).compareTo(node.keys.get(i)) >= 0) throw new IllegalArgumentException("Unordered page keys");
        }
        if (node.leaf) {
            if (!node.children.isEmpty() || node.values.size() != node.keys.size()) throw new IllegalArgumentException("Invalid leaf page");
            leaves.add(node);
            return 0;
        }
        if (!node.values.isEmpty() || node.next != null || node.children.size() != node.keys.size() + 1 || node.children.size() < 2) {
            throw new IllegalArgumentException("Invalid internal page");
        }
        int level = -1;
        for (int i = 0; i < node.children.size(); i++) {
            Node child = node.children.get(i);
            int height = validatePage(child, false, visited, leaves);
            if (level != -1 && height != level) throw new IllegalArgumentException("Uneven leaf depth");
            if (i > 0 && !node.keys.get(i - 1).equals(minimumKey(child))) throw new IllegalArgumentException("Invalid separator key");
            level = height;
        }
        return level + 1;
    }

    record Page<K, V>(boolean leaf, List<K> keys, List<V> values, List<Integer> children, int next) {}

    public List<Map.Entry<K, V>> range(K from, K until) {
        var entries = new ArrayList<Map.Entry<K, V>>();
        Node node = leaf(from);
        while (node != null) {
            for (int i = 0; i < node.keys.size(); i++) {
                K key = node.keys.get(i);
                if (key.compareTo(until) >= 0) return entries;
                if (key.compareTo(from) >= 0) entries.add(Map.entry(key, node.values.get(i)));
            }
            node = node.next;
        }
        return entries;
    }

    private Node leaf(K key) {
        Node node = root;
        while (!node.leaf) node = node.children.get(childIndex(node, key));
        return node;
    }

    private int childIndex(Node node, K key) {
        int index = Collections.binarySearch(node.keys, key);
        return index >= 0 ? index + 1 : -index - 1;
    }

    private Split insert(Node node, K key, V value) {
        if (node.leaf) {
            int index = Collections.binarySearch(node.keys, key);
            if (index >= 0) {
                node.values.set(index, value);
                return null;
            }
            index = -index - 1;
            node.keys.add(index, key);
            node.values.add(index, value);
            size++;
        } else {
            int index = childIndex(node, key);
            Split split = insert(node.children.get(index), key, value);
            if (split == null) return null;
            node.keys.add(index, split.separator);
            node.children.add(index + 1, split.right);
        }
        if (node.keys.size() < fanout) return null;
        int midpoint = node.keys.size() / 2;
        K separator = node.keys.get(midpoint);
        Node right = new Node(node.leaf);
        int start = node.leaf ? midpoint : midpoint + 1;
        right.keys.addAll(node.keys.subList(start, node.keys.size()));
        node.keys.subList(midpoint, node.keys.size()).clear();
        if (node.leaf) {
            right.values.addAll(node.values.subList(midpoint, node.values.size()));
            node.values.subList(midpoint, node.values.size()).clear();
            right.next = node.next;
            node.next = right;
        } else {
            right.children.addAll(node.children.subList(midpoint + 1, node.children.size()));
            node.children.subList(midpoint + 1, node.children.size()).clear();
        }
        return new Split(separator, right);
    }

    private final class Node {
        final boolean leaf;
        final List<K> keys = new ArrayList<>();
        final List<V> values = new ArrayList<>();
        final List<Node> children = new ArrayList<>();
        Node next;

        Node(boolean leaf) { this.leaf = leaf; }
    }

    private final class Split {
        final K separator;
        final Node right;

        Split(K separator, Node right) {
            this.separator = separator;
            this.right = right;
        }
    }
}
