package io.blaster.api;

import java.util.Objects;

public final class Action<T> implements Iteration {
    private final String name;
    private final ActionBody<T> body;

    private Action(String name, ActionBody<T> body) {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Action name must not be blank");
        }
        this.name = name;
        this.body = Objects.requireNonNull(body, "body");
    }

    public static <T> Action<T> action(String name, ActionBody<T> body) {
        return new Action<>(name, body);
    }

    public String name() {
        return name;
    }

    public ActionBody<T> body() {
        return body;
    }
}
