package io.blaster.core.run.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** One period of smooth weighted round robin, with indexed positions for each member. */
final class WeightedOrder {
    private static final int MAX_PERIOD = 4096;
    private final List<String> members;
    private final int[][] positions;
    private final int period;

    WeightedOrder(Map<String, Integer> weights) {
        members = List.copyOf(weights.keySet());
        var normalized = weights.values().stream().mapToInt(Integer::intValue).toArray();
        int divisor = 0;
        for (int weight : normalized) {
            if (weight < 0) {
                throw new IllegalArgumentException("Weights must be non-negative");
            }
            divisor = gcd(divisor, weight);
        }
        if (divisor == 0) {
            throw new IllegalArgumentException("At least one weight must be positive");
        }

        long size = 0;
        for (int member = 0; member < normalized.length; member++) {
            normalized[member] /= divisor;
            size += normalized[member];
        }
        if (size > MAX_PERIOD) {
            throw new IllegalArgumentException("The normalized weight period exceeds " + MAX_PERIOD);
        }

        period = (int) size;
        var offsets = new ArrayList<List<Integer>>(members.size());
        for (int weight : normalized) {
            offsets.add(new ArrayList<>(weight));
        }

        var current = new int[normalized.length];
        for (int index = 0; index < period; index++) {
            int best = -1;
            for (int member = 0; member < normalized.length; member++) {
                if (normalized[member] == 0) {
                    continue;
                }
                current[member] += normalized[member];
                if (best < 0 || current[member] > current[best]) {
                    best = member;
                }
            }
            current[best] -= period;
            offsets.get(best).add(index);
        }

        positions = offsets.stream().map(indices -> indices.stream().mapToInt(Integer::intValue).toArray())
                .toArray(int[][]::new);
    }

    List<String> members() {
        return members;
    }

    long count(int member, long prefix) {
        var indices = positions[member];
        int boundary = Arrays.binarySearch(indices, (int) (prefix % period));
        int remainder = boundary < 0 ? -boundary - 1 : boundary;
        return prefix / period * indices.length + remainder;
    }

    long slot(int member, long index) {
        var indices = positions[member];
        return index / indices.length * period + indices[(int) (index % indices.length)];
    }

    private static int gcd(int first, int second) {
        while (second != 0) {
            int remainder = first % second;
            first = second;
            second = remainder;
        }
        return first;
    }
}
