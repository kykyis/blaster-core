# Testing

Use JDK 25 and the Gradle Wrapper. Follow [contribution rules](CONTRIBUTING.md) and [code style](CODE_STYLE.md).

## Test scope

Use focused unit tests for observable behavior, integration tests for component boundaries, acceptance tests for actual Java and CLI entry points, and architecture tests for module dependencies and public signatures. Add a regression test that fails for the original defect. Preserve meaningful assertions and existing fixtures; do not mock away the behavior under test.

## Runtime contracts

For concurrency, coordinate events with latches or barriers and bounded waits. Avoid arbitrary sleeps as synchronization. Use controlled clocks and explicit timer delivery for deadlines; test before, at and after boundaries, delayed delivery and cancellation. Cover admission limits, actual thread exit, first failure, cleanup ordering, repeated stop and partial outcomes where affected. Test resource release on normal completion, failure and cancellation. For transports cover timeout, connection reuse and shutdown; keep blocking work off event loops.

## Fixtures and performance

Keep scenario data visible, isolate mutable fixtures, close resources and use loopback services where practical. Do not rely on external services for standard checks. For hot-path changes evaluate allocation, contention and throughput; use reproducible measurements when making performance claims. Do not impose benchmarks on unrelated changes.

## Verification

Run affected module tests and spotlessCheck for Java changes, full check for product changes, and architecture-tests:test when changing boundaries. For distribution acceptance build from a clean checkout and run the unpacked CLI outside the source tree against a loopback fixture, including completion and shutdown. See [README](../README.md) for platform tasks.

Record exact commands, commit SHA, platform and PASS, FAIL, NOT RUN or BLOCKED. Distinguish advisory diagnostics from required checks. Never weaken a required assertion, test or verification rule without the [owner approval policy](CODE_STYLE.md#changes-to-mandatory-checks).
