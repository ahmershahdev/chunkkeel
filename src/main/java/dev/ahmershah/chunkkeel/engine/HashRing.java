package dev.ahmershah.chunkkeel.engine;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

public final class HashRing {
    private final NavigableMap<String, String> points = new TreeMap<>();

    public HashRing(Collection<String> nodes, int virtualNodes) {
        if (virtualNodes < 1) throw new IllegalArgumentException("Virtual node count must be positive");
        for (String node : nodes) {
            for (int i = 0; i < virtualNodes; i++) {
                String key = Content.hash((node + ":" + i).getBytes(StandardCharsets.UTF_8));
                points.put(key, node);
            }
        }
    }

    public List<String> place(String id, int count) {
        if (count < 1) throw new IllegalArgumentException("Replica count must be positive");
        String position = Content.hash(id.getBytes(StandardCharsets.UTF_8));
        var result = new LinkedHashSet<String>();
        for (var segment : List.of(points.tailMap(position, true), points.headMap(position, false))) {
            for (String node : segment.values()) {
                result.add(node);
                if (result.size() == count) return List.copyOf(result);
            }
        }
        return List.copyOf(result);
    }
}
