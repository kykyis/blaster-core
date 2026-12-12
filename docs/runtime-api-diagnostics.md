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

## Resource creation

The resource diagnostic scans every Core production class. It reports direct
thread and executor creation and shows the documented prefetch producer and
deadline scheduler alongside the sites awaiting ownership review. See the
[ownership inventory](core-resource-ownership.md) for cancellation and cleanup
responsibilities at each site.

A candidate for future delayed Core work is the existing per-run timer. The
operation that schedules the work would retain the ticket and cancel it when
its scope ends. The coordinator would close the timer during run cleanup.
A lifecycle test would cancel a pending callback before its deadline, deliver
the timer after cancellation, and verify that shutdown drains or drops pending
work before closing dependent resources. This ownership contract needs a
project owner decision before a diagnostic depends on it.

## Coverage

Expected classes come from the Gradle production project inventory and the
packages and entry points assigned to each role. A new helper in a package
assigned to the rule is selected automatically. Each report lists the expected
classes and the actual class files staged for Forbidden APIs. The scan totals
are checked against the number of staged files.

An outgoing method or constructor call or reference to a Core class outside
the role marks coverage incomplete and identifies both classes. This
conservative check includes value and result types. It uses bytecode targets
within Core. Dispatch to an implementation outside Core, reflection, and a
complete interprocedural call graph are beyond this check. A coverage exception
requires an approved boundary, owner, reason and review date.

| Report status | Meaning |
| --- | --- |
| `CLEAN` | Coverage is complete and the selected signatures have zero findings. |
| `FINDINGS` | Coverage is complete and the report lists matching calls. |
| `INCOMPLETE` | The report identifies missing coverage or a boundary that requires review. |
| `ERROR` | An inventory or scan failure prevented a verified result. |

`forbiddenApisProbe` checks a call before and after a move to a helper in another
covered package. It also checks a nested class, a lambda, a method reference
across a scope boundary, a missing class, an empty area, and a scanner error.
Run `forbiddenApisReport` to inspect the production scans.
