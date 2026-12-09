package io.blaster.spi.data;

import java.util.Objects;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/** Stable random scope independent of the run UUID and thread scheduling. */
public record DataSeed(long root, String pool, String owner) {
    public DataSeed {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(owner, "owner");
    }

    public RandomGenerator generator(String operation, Long override) {
        long seed = mix(override == null ? root : override, operation);
        seed = mix(seed, pool);
        seed = mix(seed, owner);
        return RandomGeneratorFactory.of("L64X128MixRandom").create(seed);
    }

    private static long mix(long seed, String value) {
        long result = (seed ^ value.length()) * 0x100000001b3L;
        for (int i = 0; i < value.length(); i++) {
            result = (result ^ value.charAt(i)) * 0x100000001b3L;
        }
        return result;
    }
}
