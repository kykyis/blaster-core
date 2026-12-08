package io.blaster.api.check;

public record CheckResult(boolean passed, Object detail) {
    public static CheckResult pass() {
        return new CheckResult(true, null);
    }

    public static CheckResult fail() {
        return fail(null);
    }

    public static CheckResult fail(Object detail) {
        return new CheckResult(false, detail);
    }
}
