package io.blaster.architecture.fixtures.runtime;

import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.LongSupplier;

import io.blaster.architecture.fixtures.OutsideRuntime;

final class TimingCalls {
    boolean calendarDeadline(Instant deadline) {
        return !Instant.now().isBefore(deadline);
    }

    long calendarPacing(long previousMillis, ZoneId zone) {
        return Clock.system(zone).millis() - previousMillis;
    }

    InstantSource calendarSource() {
        return InstantSource.system();
    }

    Instant zonedDeadline(ZoneId zone) {
        return ZonedDateTime.now(zone).toInstant();
    }

    boolean elapsed(LongSupplier monotonicClock, long startedAt, long budgetNanos) {
        return monotonicClock.getAsLong() - startedAt >= budgetNanos;
    }

    LongSupplier systemElapsedSource() {
        return System::nanoTime;
    }

    Instant reportingTimestamp() {
        return OutsideRuntime.timestamp();
    }
}
