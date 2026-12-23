package dev.ahmershah.chunkkeel.engine;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.SplittableRandom;

interface Chunker {
    int MIN_ROLLING_CHUNK = 64 * 1024;

    byte[] next(InputStream input) throws IOException;

    static Chunker forMode(String mode) {
        return switch (mode) {
            case "fixed" -> new Fixed();
            case "rolling" -> new Rolling();
            default -> throw new IllegalArgumentException("Chunking mode must be fixed or rolling");
        };
    }

    final class Fixed implements Chunker {
        @Override public byte[] next(InputStream input) throws IOException { return input.readNBytes(Content.CHUNK_SIZE); }
    }

    final class Rolling implements Chunker {
        private static final long[] GEAR = new SplittableRandom(0x434B45454CL).longs(256).toArray();
        private static final long MASK = (1L << 17) - 1;

        @Override
        public byte[] next(InputStream input) throws IOException {
            byte[] buffer = new byte[Content.CHUNK_SIZE];
            long hash = 0;
            int size = 0;
            while (size < buffer.length) {
                int value = input.read();
                if (value < 0) break;
                buffer[size++] = (byte) value;
                hash = (hash << 1) + GEAR[value];
                if (size >= MIN_ROLLING_CHUNK && (hash & MASK) == 0) break;
            }
            return size == buffer.length ? buffer : Arrays.copyOf(buffer, size);
        }
    }
}
