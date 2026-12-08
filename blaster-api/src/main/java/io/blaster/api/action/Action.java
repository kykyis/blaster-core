package io.blaster.api.action;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.blaster.api.check.Check;
import io.blaster.api.failure.FailureHandler;
import io.blaster.api.context.UserContext;

public final class Action<T> implements Iteration {
    public record NamedCheck<T>(String name, Check<? super T> check) {
        public NamedCheck {
            if (Objects.requireNonNull(name, "name").isBlank()) {
                throw new IllegalArgumentException("Check name must not be blank");
            }
            Objects.requireNonNull(check, "check");
        }
    }

    @FunctionalInterface
    public interface InvocationBody<T> {
        ActionOutcome<T> run(UserContext user, ActionInvocation invocation) throws Exception;
    }

    private final String name;
    private final String measurementKind;
    private final ActionBody<T> body;
    private final InvocationBody<T> protocolBody;
    private final FailureHandler<T> failureHandler;
    private final List<NamedCheck<T>> checks;

    private Action(String name, String measurementKind, ActionBody<T> body, InvocationBody<T> protocolBody,
                   FailureHandler<T> failureHandler, List<NamedCheck<T>> checks) {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Action name must not be blank");
        }
        this.name = name;
        this.measurementKind = measurementKind;
        this.body = body;
        this.protocolBody = protocolBody;
        this.failureHandler = failureHandler;
        this.checks = checks;
    }

    public static <T> Action<T> action(String name, ActionBody<T> body) {
        return new Action<>(name, null, Objects.requireNonNull(body, "body"), null, null, List.of());
    }

    public static <T> Action<T> protocolAction(String name, ProtocolActionBody<T> body) {
        Objects.requireNonNull(body, "body");
        return protocolAction(name, (user, invocation) -> body.run(user));
    }

    public static <T> Action<T> protocolAction(String name, InvocationBody<T> body) {
        return new Action<>(name, null, null, Objects.requireNonNull(body, "body"), null, List.of());
    }

    /** Builds a protocol action that the runner measures under the supplied operation kind. */
    public static <T> Action<T> measuredProtocolAction(String kind, String name, InvocationBody<T> body) {
        if (Objects.requireNonNull(kind, "kind").isBlank()) {
            throw new IllegalArgumentException("Measurement kind must not be blank");
        }
        return new Action<>(name, kind, null, Objects.requireNonNull(body, "body"), null, List.of());
    }

    public String measurementKind() {
        return measurementKind;
    }

    public ActionOutcome<T> evaluate(UserContext user) throws Exception {
        return evaluate(user, ActionInvocation.standalone());
    }

    public ActionOutcome<T> evaluate(UserContext user, ActionInvocation invocation) throws Exception {
        return protocolBody == null ? ActionOutcome.success(body.run(user))
                : Objects.requireNonNull(protocolBody.run(user, invocation), "Protocol action outcome");
    }

    public Action<T> onFailure(FailureHandler<T> handler) {
        return new Action<>(name, measurementKind, body, protocolBody, Objects.requireNonNull(handler, "handler"), checks);
    }

    public Action<T> check(String name, Check<? super T> check) {
        var named = new NamedCheck<T>(name, check);
        if (checks.stream().anyMatch(existing -> existing.name().equals(name))) {
            throw new IllegalArgumentException("Duplicate check name: " + name);
        }
        var updated = new ArrayList<>(checks);
        updated.add(named);
        return new Action<>(this.name, measurementKind, body, protocolBody, failureHandler, List.copyOf(updated));
    }

    public String name() {
        return name;
    }

    public ActionBody<T> body() {
        if (body == null) {
            throw new IllegalStateException("Use evaluate() for a protocol action");
        }
        return body;
    }

    public FailureHandler<T> failureHandler() {
        return failureHandler;
    }

    public List<NamedCheck<T>> checks() {
        return checks;
    }
}
