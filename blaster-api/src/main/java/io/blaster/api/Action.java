package io.blaster.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class Action<T> implements Iteration {
    public record NamedCheck<T>(String name, Check<? super T> check) {
        public NamedCheck {
            if (Objects.requireNonNull(name, "name").isBlank()) {
                throw new IllegalArgumentException("Check name must not be blank");
            }
            Objects.requireNonNull(check, "check");
        }
    }

    private final String name;
    private final ActionBody<T> body;
    private final FailureHandler<T> failureHandler;
    private final List<NamedCheck<T>> checks;

    private Action(String name, ActionBody<T> body, FailureHandler<T> failureHandler, List<NamedCheck<T>> checks) {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Action name must not be blank");
        }
        this.name = name;
        this.body = Objects.requireNonNull(body, "body");
        this.failureHandler = failureHandler;
        this.checks = checks;
    }

    public static <T> Action<T> action(String name, ActionBody<T> body) {
        return new Action<>(name, body, null, List.of());
    }

    public Action<T> onFailure(FailureHandler<T> handler) {
        return new Action<>(name, body, Objects.requireNonNull(handler, "handler"), checks);
    }

    public Action<T> check(String name, Check<? super T> check) {
        var named = new NamedCheck<T>(name, check);
        if (checks.stream().anyMatch(existing -> existing.name().equals(name))) {
            throw new IllegalArgumentException("Duplicate check name: " + name);
        }
        var updated = new ArrayList<>(checks);
        updated.add(named);
        return new Action<>(this.name, body, failureHandler, List.copyOf(updated));
    }

    public String name() {
        return name;
    }

    public ActionBody<T> body() {
        return body;
    }

    public FailureHandler<T> failureHandler() {
        return failureHandler;
    }

    public List<NamedCheck<T>> checks() {
        return checks;
    }
}
