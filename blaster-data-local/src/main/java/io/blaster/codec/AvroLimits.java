package io.blaster.codec;

/** Per-datum traversal budget shared by the wire and Java value checks. */
final class AvroLimits {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_VALUES = 1_000_000;

    private int remainingValues = MAX_VALUES;

    void visit(int depth) {
        if (depth > MAX_DEPTH || remainingValues == 0) {
            throw new IllegalArgumentException("Avro structure limit exceeded");
        }

        remainingValues--;
    }

    void checkBlock(long count) {
        if (count > remainingValues) {
            throw new IllegalArgumentException("Avro collection limit exceeded");
        }
    }
}
