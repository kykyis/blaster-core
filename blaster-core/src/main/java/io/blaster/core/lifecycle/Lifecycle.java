package io.blaster.core.lifecycle;

import java.util.Objects;

public record Lifecycle<C, R>(Setup<C> setup, Teardown<C, R> teardown) {
    public Lifecycle {
        Objects.requireNonNull(setup, "setup");
        Objects.requireNonNull(teardown, "teardown");
    }

    public static <C, R> Lifecycle<C, R> none() {
        return new Lifecycle<>(context -> {
        }, (context, result) -> {
        });
    }

    @FunctionalInterface
    public interface Setup<C> {
        void run(C context) throws Exception;
    }

    @FunctionalInterface
    public interface Teardown<C, R> {
        void run(C context, R result) throws Exception;
    }
}
