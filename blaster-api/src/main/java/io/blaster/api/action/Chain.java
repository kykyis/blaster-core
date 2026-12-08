package io.blaster.api.action;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class Chain<T> implements Iteration {
    private final Chain<?> previous;
    private final Step step;
    private final boolean continuesOnFailure;

    private Chain(Chain<?> previous, Step step, boolean continuesOnFailure) {
        this.previous = previous;
        this.step = step;
        this.continuesOnFailure = continuesOnFailure;
    }

    public static <T> Chain<T> chain(Action<T> first) {
        return new Chain<>(null, new FixedStep(first, false), false);
    }

    public <R> Chain<R> then(Action<R> next) {
        return new Chain<>(this, new FixedStep(next, false), continuesOnFailure);
    }

    public <R> Chain<R> thenWithResult(NextAction<? super T, R> factory) {
        return new Chain<>(this, new DependentStep<T>(factory, false), continuesOnFailure);
    }

    /** Continues independent steps after a failure while retaining the first required failure. */
    public Chain<T> continueOnFailure() {
        return new Chain<>(previous, step, true);
    }

    public boolean continuesOnFailure() {
        return continuesOnFailure;
    }

    /** Marks the last step in this chain as optional for the iteration outcome. */
    public Chain<T> optional() {
        var optionalStep = switch (step) {
            case FixedStep fixed -> new FixedStep(fixed.action(), true);
            case DependentStep<?> dependent -> new DependentStep<>(dependent.factory(), true);
        };
        return new Chain<>(previous, optionalStep, continuesOnFailure);
    }

    public List<Step> steps() {
        List<Step> steps = new ArrayList<>();
        for (Chain<?> link = this; link != null; link = link.previous) {
            steps.add(link.step);
        }
        Collections.reverse(steps);
        return List.copyOf(steps);
    }

    @FunctionalInterface
    public interface NextAction<T, R> {
        Action<R> build(T value) throws Exception;
    }

    public sealed interface Step permits FixedStep, DependentStep {
        boolean requiresInput();

        boolean optional();

        Action<?> build(ActionOutcome<?> previous) throws Exception;
    }

    private record FixedStep(Action<?> action, boolean optional) implements Step {
        private FixedStep {
            Objects.requireNonNull(action, "action");
        }

        @Override
        public boolean requiresInput() {
            return false;
        }

        @Override
        public Action<?> build(ActionOutcome<?> previous) {
            return action;
        }
    }

    private record DependentStep<T>(NextAction<? super T, ?> factory, boolean optional) implements Step {
        private DependentStep {
            Objects.requireNonNull(factory, "factory");
        }

        @Override
        public boolean requiresInput() {
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Action<?> build(ActionOutcome<?> previous) throws Exception {
            // thenWithResult binds T to the immediately preceding action's output type.
            return factory.build((T) previous.value());
        }
    }
}
