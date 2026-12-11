# Core runtime API diagnostics

Run `./gradlew forbiddenApisReport` with JDK 25 to scan production bytecode.
Run `./gradlew forbiddenApisProbe` to verify the diagnostic against compiled
fixtures. The reports are under `build/reports/forbidden-apis`.

## Async execution

The executor diagnostic covers the runtime, scheduling, time and data components,
including subpackages, and the runner and its nested classes. It reports exact
JDK signatures in [forbidden-executor.txt](../gradle/quality/forbidden-executor.txt).
Pass the executor explicitly when composing asynchronous stages or creating a
delayed executor. The runner and pool cancellation paths pass explicit executors.

The fixtures cover invocations compiled against both `CompletableFuture` and
`CompletionStage`, a method reference, and calls whose bytecode owners are a
subclass of `CompletableFuture` and `ArrayList`. Their inherited calls are reported
under the declaring JDK signatures. `Stream.parallel()` resolves to the
`BaseStream` signature. The primitive stream interfaces declare covariant
`parallel()` methods and have separate signatures. The diagnostic matches calls
in bytecode. The executor selected at runtime by an arbitrary implementation
requires its own contract.

## Elapsed time and timestamps

Measure durations, pacing, pool waits and deadlines with the injected
`NanoClock`. Its production source is `System.nanoTime()`. A test can supply
elapsed time and deliver scheduled callbacks independently.

The clock diagnostic covers runtime, scheduling, time, data pool and action
execution packages, their subpackages, and the runner and its nested classes.
It reports direct system calendar sources listed in
[forbidden-clock.txt](../gradle/quality/forbidden-clock.txt). The fixtures exercise
a calendar deadline, calendar-based pacing, an injected monotonic source and
an absolute timestamp in a reporting helper outside the elapsed-time scope.
Calendar timestamps are suitable for logs and reporting. An injected calendar
`Clock` still represents timestamps and elapsed-time correctness depends on
the source contract.
