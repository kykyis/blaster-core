package io.blaster.http.transport;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

public record ExchangeContext(Optional<Duration> remainingBudget, LongSupplier nanoTime, Runnable onAttempt) {
    public ExchangeContext {
        Objects.requireNonNull(remainingBudget, "remainingBudget");
        Objects.requireNonNull(nanoTime, "nanoTime");
        Objects.requireNonNull(onAttempt, "onAttempt");
        remainingBudget.ifPresent(budget -> {
            if (budget.isNegative()) {
                throw new IllegalArgumentException("Remaining budget must be non-negative");
            }
        });
    }

    public static ExchangeContext unbounded() {
        return new ExchangeContext(Optional.empty(), System::nanoTime, () -> {});
    }
}
