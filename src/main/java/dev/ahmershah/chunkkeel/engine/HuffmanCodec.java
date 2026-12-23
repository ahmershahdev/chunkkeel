package dev.ahmershah.chunkkeel.engine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Bounded educational chunk codec. Replica files retain their original format. */
public final class HuffmanCodec {
    private static final int MAGIC = 0x48464331;

    private HuffmanCodec() {}

    public static byte[] encode(byte[] input) throws IOException {
        if (input.length > Content.CHUNK_SIZE) throw new IllegalArgumentException("Chunk exceeds encoding limit");
        int[] frequencies = new int[256];
        for (byte value : input) frequencies[Byte.toUnsignedInt(value)]++;
        Node tree = build(frequencies);
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC);
            output.writeInt(input.length);
            output.writeShort((int) Arrays.stream(frequencies).filter(frequency -> frequency > 0).count());
            for (int symbol = 0; symbol < frequencies.length; symbol++) {
                if (frequencies[symbol] > 0) {
                    output.writeByte(symbol);
                    output.writeInt(frequencies[symbol]);
                }
            }
            if (tree != null && !tree.leaf()) {
                boolean[][] codes = new boolean[256][];
                code(tree, new boolean[256], 0, codes);
                var writer = new BitWriter(output);
                for (byte value : input) for (boolean bit : codes[Byte.toUnsignedInt(value)]) writer.write(bit);
                writer.finish();
            }
        }
        return bytes.toByteArray();
    }

    public static byte[] decode(byte[] encoded) throws IOException {
        try (var input = new DataInputStream(new ByteArrayInputStream(encoded))) {
            if (input.readInt() != MAGIC) throw new IOException("Invalid Huffman header");
            int size = input.readInt();
            int symbols = input.readUnsignedShort();
            if (size < 0 || size > Content.CHUNK_SIZE || symbols > 256 || symbols > size) throw new IOException("Invalid Huffman dimensions");
            int[] frequencies = new int[256];
            int total = 0;
            for (int i = 0; i < symbols; i++) {
                int symbol = input.readUnsignedByte();
                int count = input.readInt();
                if (count <= 0 || count > size - total || frequencies[symbol] != 0) throw new IOException("Invalid Huffman frequencies");
                frequencies[symbol] = count;
                total += count;
            }
            if (total != size) throw new IOException("Huffman length mismatch");
            byte[] data = new byte[size];
            Node tree = build(frequencies);
            if (tree != null) {
                if (tree.leaf()) Arrays.fill(data, (byte) tree.symbol());
                else {
                    var reader = new BitReader(input);
                    int[] observed = new int[256];
                    for (int i = 0; i < size; i++) {
                        Node node = tree;
                        while (!node.leaf()) node = reader.read() ? node.right : node.left;
                        data[i] = (byte) node.symbol();
                        observed[node.symbol()]++;
                    }
                    if (!Arrays.equals(observed, frequencies) || !reader.zeroPadding()) throw new IOException("Invalid Huffman payload");
                }
            }
            if (input.read() != -1) throw new IOException("Trailing Huffman data");
            return data;
        }
    }

    private static Node build(int[] frequencies) {
        var queue = new PriorityQueue<Node>(Comparator.comparingInt(Node::weight).thenComparingInt(Node::minimumSymbol));
        for (int i = 0; i < frequencies.length; i++) if (frequencies[i] > 0) queue.add(new Node(frequencies[i], i, i, null, null));
        while (queue.size() > 1) {
            Node left = queue.remove();
            Node right = queue.remove();
            queue.add(new Node(left.weight + right.weight, Math.min(left.minimumSymbol, right.minimumSymbol), -1, left, right));
        }
        return queue.poll();
    }

    private static void code(Node node, boolean[] prefix, int depth, boolean[][] result) {
        if (node.leaf()) {
            result[node.symbol] = Arrays.copyOf(prefix, depth);
            return;
        }
        prefix[depth] = false;
        code(node.left, prefix, depth + 1, result);
        prefix[depth] = true;
        code(node.right, prefix, depth + 1, result);
    }

    private record Node(int weight, int minimumSymbol, int symbol, Node left, Node right) {
        boolean leaf() { return symbol >= 0; }
    }

    private static final class BitWriter {
        final DataOutputStream output;
        int count;
        int pending;

        BitWriter(DataOutputStream output) { this.output = output; }

        void write(boolean bit) throws IOException {
            pending = (pending << 1) | (bit ? 1 : 0);
            if (++count == 8) {
                output.writeByte(pending);
                count = 0;
                pending = 0;
            }
        }

        void finish() throws IOException { if (count > 0) output.writeByte(pending << (8 - count)); }
    }

    private static final class BitReader {
        final DataInputStream input;
        int pending;
        int remaining;

        BitReader(DataInputStream input) { this.input = input; }

        boolean read() throws IOException {
            if (remaining == 0) {
                pending = input.readUnsignedByte();
                remaining = 8;
            }
            return ((pending >> --remaining) & 1) != 0;
        }

        boolean zeroPadding() { return (pending & ((1 << remaining) - 1)) == 0; }
    }
}
