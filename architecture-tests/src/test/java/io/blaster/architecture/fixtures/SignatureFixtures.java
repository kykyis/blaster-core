package io.blaster.architecture.fixtures;

import io.blaster.architecture.fixtures.internal.InternalType;

import java.util.List;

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
