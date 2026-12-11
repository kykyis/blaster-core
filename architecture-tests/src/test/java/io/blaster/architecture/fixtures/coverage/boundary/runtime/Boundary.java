package io.blaster.architecture.fixtures.coverage.boundary.runtime;

import java.time.Instant;
import java.util.function.Supplier;

import io.blaster.architecture.fixtures.OutsideRuntime;

final class Boundary {
    Supplier<Instant> timestamp() {
        return OutsideRuntime::timestamp;
    }
}
