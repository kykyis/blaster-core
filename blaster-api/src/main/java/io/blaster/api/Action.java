package io.blaster.api;

import java.util.Objects;

public final class Action<T> implements Iteration {
    private final String name;
    private final ActionBody<T> body;
    private final FailureHandler<T> failureHandler;

    private Action(String name, ActionBody<T> body, FailureHandler<T> failureHandler) {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Action name must not be blank");
        }
        this.name = name;
        this.body = Objects.requireNonNull(body, "body");
        this.failureHandler = failureHandler;
    }

    public static <T> Action<T> action(String name, ActionBody<T> body) {
        return new Action<>(name, body, null);
    }

    public Action<T> onFailure(FailureHandler<T> handler) {
        return new Action<>(name, body, Objects.requireNonNull(handler, "handler"));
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
}
