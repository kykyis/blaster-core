# Testing

Use JDK 25 and the Gradle Wrapper. Follow [contribution rules](CONTRIBUTING.md) and [code style](CODE_STYLE.md).

## Test scope

Use focused unit tests for observable behavior, integration tests for component boundaries, acceptance tests for actual Java and CLI entry points, and architecture tests for module dependencies and public signatures. Add a regression test that fails for the original defect. Preserve meaningful assertions and existing fixtures; do not mock away the behavior under test.

## Runtime contracts

For concurrency, coordinate events with latches or barriers and bounded waits. Avoid arbitrary sleeps as synchronization. Use controlled clocks and explicit timer delivery for deadlines; test before, at and after boundaries, delayed delivery and cancellation. Cover admission limits, actual thread exit, first failure, cleanup ordering, repeated stop and partial outcomes where affected. Test resource release on normal completion, failure and cancellation. For transports cover timeout, connection reuse and shutdown; keep blocking work off event loops.

## Fixtures and performance

Keep scenario data visible, isolate mutable fixtures, close resources and use loopback services where practical. Do not rely on external services for standard checks. Follow the [Performance Verification Policy](PERFORMANCE_VERIFICATION.md) to decide when to measure and how to report a comparison.

## Verification

Run affected module tests and spotlessCheck for Java changes, full check for product changes, and architecture-tests:test when changing boundaries. For distribution acceptance build from a clean checkout and run the unpacked CLI outside the source tree against a loopback fixture, including completion and shutdown. See [README](../README.md) for platform tasks.

Record exact commands, commit SHA, platform and PASS, FAIL, NOT RUN or BLOCKED. Distinguish advisory diagnostics from required checks. Never weaken a required assertion, test or verification rule without the [owner approval policy](CODE_STYLE.md#changes-to-mandatory-checks).

## Shared protocol baseline

| Provider | Ownership and access | Settings | Budget | Failure evidence |
| --- | --- | --- | --- | --- |
| HTTP via Netty | One transport per run, concurrent named client | HttpClientSettings with base URL, timeouts and pool limits | Request and remaining VU budgets | SharedClientsTest interrupts an in-flight loopback exchange and checks a peer response. ControlledOrderTimeoutTest advances the exchange clock. |
| Control | Run-owned concurrent probe, visible to both users | Integer | VU budget only, no transport timer | SharedClientsTest checks lifetime across user exit. BootstrapTest uses a fault-injecting provider to verify zero opens on type errors, partial rollback, original cause and reverse cleanup. |

### Required protocol groups

The bootstrap test source set runs the same five inherited tests against the control
provider and Netty loopback. Each group must use its fixture. For another adapter,
implement the fixture in a concrete test subclass of `ProtocolContract` and register
its five XML case IDs in `requiredAcceptanceCases` in the root build. Run
`./gradlew :blaster-bootstrap:check` to verify discovery, execution and XML results.
Keep adapters on the test classpath. The HTTP deadline case uses the public
Netty transport with an exchange clock advanced after loopback receipt.
