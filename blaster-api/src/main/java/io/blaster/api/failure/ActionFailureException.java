package io.blaster.api.failure;

import java.util.Objects;

/** Signals an expected action failure with a reason supplied by the scenario. */
public final class ActionFailureException extends Exception {
    private final String reason;

    public ActionFailureException(String reason, String message) {
        super(message);
        if (Objects.requireNonNull(reason, "reason").isBlank()) {
            throw new IllegalArgumentException("Failure reason must not be blank");
        }
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
