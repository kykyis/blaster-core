package io.blaster.architecture.fixtures;

import java.util.List;

import io.blaster.architecture.fixtures.internal.InternalType;

public final class SignatureFixtures {
    public static class GenericLeak {
        public List<? extends InternalType[]> leak() {
            return List.of();
        }
    }

    public record ComponentLeak(InternalType value) {
    }

    public static class BodyAndConstructor {
        BodyAndConstructor(InternalType internal) {
        }

        public Object useInternalType() {
            return new InternalType();
        }
    }
}
