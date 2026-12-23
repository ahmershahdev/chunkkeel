package dev.ahmershah.chunkkeel.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class MembershipStore {
    private final Path file;

    MembershipStore(Path root) { file = root.resolve("membership.ck"); }

    State load(List<String> configured) throws IOException {
        var nodes = new LinkedHashMap<String, Boolean>();
        long epoch = 1;
        if (Files.exists(file)) {
            if (Files.size(file) > 1024) throw new IOException("Invalid membership size");
            List<String> lines = Files.readAllLines(file, StandardCharsets.US_ASCII);
            if (lines.size() < 2) throw new IOException("Invalid membership record");
            String payload = String.join("\n", lines.subList(0, lines.size() - 1));
            if (!Content.hash(payload.getBytes(StandardCharsets.US_ASCII)).equals(lines.getLast())) throw new IOException("Membership checksum mismatch");
            try {
                epoch = Long.parseLong(lines.getFirst());
                if (epoch < 1) throw new IllegalArgumentException();
                for (String line : lines.subList(1, lines.size() - 1)) {
                    String[] pair = line.split(" ");
                    if (pair.length != 2 || !pair[0].matches("keel-0[1-8]") || !(pair[1].equals("true") || pair[1].equals("false"))
                            || nodes.put(pair[0], Boolean.parseBoolean(pair[1])) != null) throw new IllegalArgumentException();
                }
                if (!List.copyOf(nodes.keySet()).equals(configured)) {
                    epoch = Math.incrementExact(epoch);
                    nodes.keySet().retainAll(configured);
                }
            } catch (IllegalArgumentException | ArithmeticException ex) { throw new IOException("Invalid membership record", ex); }
        }
        for (String node : configured) nodes.putIfAbsent(node, true);
        return new State(epoch, nodes);
    }

    void save(long epoch, Map<String, Boolean> nodes) throws IOException {
        var payload = new StringBuilder(Long.toString(epoch));
        nodes.forEach((name, online) -> payload.append('\n').append(name).append(' ').append(online));
        String hash = Content.hash(payload.toString().getBytes(StandardCharsets.US_ASCII));
        AtomicFiles.write(file, (payload + "\n" + hash + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    record State(long epoch, Map<String, Boolean> nodes) {}
}
