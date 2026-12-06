package io.blaster.api;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

public final class Chain<T> implements Iteration {
    private final Chain<?> previous;
    private final Action<T> action;

    private Chain(Chain<?> previous, Action<T> action) {
        this.previous = previous;
        this.action = Objects.requireNonNull(action, "action");
    }

    public static <T> Chain<T> chain(Action<T> first) {
        return new Chain<>(null, first);
    }

    public <R> Chain<R> then(Action<R> next) {
        return new Chain<>(this, next);
    }

    public Deque<Action<?>> steps() {
        Deque<Action<?>> steps = new ArrayDeque<>();
        for (Chain<?> step = this; step != null; step = step.previous) {
            steps.addFirst(step.action);
        }
        return steps;
    }
}
