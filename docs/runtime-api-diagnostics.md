# Core runtime API diagnostics

Run `./gradlew checkForbiddenApis` with JDK 25 to reproduce the mandatory
Core check. Clock and Executor require zero findings. Resource requires
exactly the 11 documented sites. Moving, duplicating or removing a site
fails verification. Incomplete coverage and scanner errors also fail.
Use `./gradlew forbiddenApisReport` to generate only the reports.
Run `./gradlew forbiddenApisProbe` to verify the diagnostic against compiled
fixtures. The reports are under `build/reports/forbidden-apis`.

## Async execution

The executor diagnostic reports exact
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

The clock diagnostic reports direct system calendar sources listed in
[forbidden-clock.txt](../gradle/quality/forbidden-clock.txt). The fixtures exercise
a calendar deadline, calendar-based pacing, an injected monotonic source and
an absolute timestamp in a separate reporting fixture. A matching timestamp
source anywhere in Core production code appears in the report.
Calendar timestamps are suitable for logs and reporting. An injected calendar
`Clock` still represents timestamps and elapsed-time correctness depends on
the source contract.

## Resource creation

The resource diagnostic scans every Core production class. It reports direct
thread and executor creation. All eleven current matches have documented
owners. The [ownership inventory](core-resource-ownership.md) describes the
completion boundary and failure paths for each operation.

## Coverage

All three production scans use the isolated compilation of the Core main source
set in `blaster-core/build/diagnostics/classes`. This includes nested classes, helpers in new packages and classes that
have no incoming calls. Fixture selectors apply only to the fixture tasks.

The architecture inventory records production classes and distinct Core
caller/target pairs. The reader checks row counts, uniqueness and endpoints.
Each report lists the expected classes and the actual files staged for the
scanner. The scanner must account for the staged file count, and the parsed
violations must agree with the exit code and error count.

These checks cover compiled calls and method references. They cannot establish
the behavior of reflective calls, external implementations or callbacks
supplied by users. For example, the run handle returns cached stages and
delegates stop to run control. A caller can attach its own asynchronous
operation to a returned stage outside Core.

| Report status | Meaning |
| --- | --- |
| `CLEAN` | Coverage is complete and the selected signatures have zero findings. |
| `FINDINGS` | Coverage is complete and the report lists matching calls. |
| `INCOMPLETE` | The report identifies missing coverage or a boundary that requires review. |
| `ERROR` | An inventory or scan failure prevented a verified result. |

`forbiddenApisProbe` checks a call before and after a move to a helper in another
covered package. It also checks a nested class, a lambda, a method reference
across a scope boundary, a missing class and an empty area.
Run `./gradlew forbiddenCoverageScannerError` separately to exercise an invalid
signature. The task must fail and identify `methodMissingFromJdk25()`.
The signature matrices exercise both static stage types, constructor
overloads and method references. After caching the build dependencies, run
`python3 .github/scripts/probe-forbidden.py` from the repository root to
exercise the production tasks in a disposable copy. It adds and removes
isolated classes, corrupts inventory rows and changes resource creation
sites. The probe expects complete production coverage and the current
documented resource inventory.
