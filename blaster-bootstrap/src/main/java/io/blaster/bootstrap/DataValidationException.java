package io.blaster.bootstrap;

/** A data plan error located within the effective declarations. */
public final class DataValidationException extends IllegalArgumentException {
    private final String pointer;
    private final String detail;

    DataValidationException(String pointer, String message) {
        super(pointer + ": " + message);
        this.pointer = pointer;
        this.detail = message;
    }

    public String detail() {
        return detail;
    }

    public String pointer() {
        return pointer;
    }
}
