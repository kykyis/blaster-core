package io.blaster.spi.data;

import java.io.IOException;

import io.blaster.api.data.SourceDiagnostic;

/** An adapter's explicit opt-in to publishing source metadata safe for scenario diagnostics. */
public final class SourceReadException extends IOException {
    private final SourceDiagnostic diagnostic;

    public SourceReadException(SourceDiagnostic diagnostic) {
        super(diagnostic.message());
        this.diagnostic = diagnostic;
    }

    public SourceDiagnostic diagnostic() {
        return diagnostic;
    }
}
