package io.blaster.api.failure;

import java.util.Objects;

public record Failure(String reason, Phase phase, Throwable cause, Failure originalFailure, CheckDiagnostic check, Object detail) {
    public enum Phase {
        BODY, CHECK, BUILD_ITERATION, BUILD_NEXT_ACTION, ON_FAILURE, SETUP, START_VU, TEARDOWN, RESOURCE_CLOSE,
        ACQUIRE, DNS, CONNECT, TLS, WRITE, READ, DECODE_TEXT, DECODE_JSON, MAP_DTO, EXTRACT
    }

    public record CheckDiagnostic(String name, Object detail) {
        public CheckDiagnostic {
            Objects.requireNonNull(name, "name");
        }
    }

    public Failure {
        if (Objects.requireNonNull(reason, "reason").isBlank()) {
            throw new IllegalArgumentException("Failure reason must not be blank");
        }
        Objects.requireNonNull(phase, "phase");
    }

    public Failure(String reason, Phase phase, Throwable cause, Failure originalFailure, CheckDiagnostic check) {
        this(reason, phase, cause, originalFailure, check, null);
    }

    public Failure(String reason, Phase phase, Throwable cause, Failure originalFailure) {
        this(reason, phase, cause, originalFailure, null);
    }

    public Failure(String reason, Phase phase, Throwable cause) {
        this(reason, phase, cause, null);
    }

    public Failure withCheck(CheckDiagnostic diagnostic) {
        return new Failure(reason, phase, cause, originalFailure, diagnostic, detail);
    }

    public Failure withDetail(Object diagnostic) {
        return new Failure(reason, phase, cause, originalFailure, check, diagnostic);
    }

    public <D> D detail(Class<D> type) {
        return Objects.requireNonNull(type, "type").cast(detail);
    }
}
