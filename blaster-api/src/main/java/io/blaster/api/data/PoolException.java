package io.blaster.api.data;

/** A failed request made explicit by the scenario's call to PoolResult.orThrow(). */
public final class PoolException extends IllegalStateException {
    private final PoolResult.Unavailable failure;

    public PoolException(PoolResult.Unavailable failure) {
        super(failure.reason() + " in data pool '" + failure.pool() + "'"
                + failure.diagnostic().map(diagnostic -> ": " + diagnostic.message()).orElse(""));
        this.failure = failure;
    }

    public PoolResult.Unavailable failure() {
        return failure;
    }
}
