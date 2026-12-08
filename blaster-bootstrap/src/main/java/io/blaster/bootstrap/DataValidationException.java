package io.blaster.bootstrap;

/** A data plan error located within the effective declarations. */
public final class DataValidationException extends IllegalArgumentException {
    private final String pointer;

    DataValidationException(String pointer, String message) {
        super(pointer + ": " + message);
        this.pointer = pointer;
    }

    public String pointer() {
        return pointer;
    }
}
