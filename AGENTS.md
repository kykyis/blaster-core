# Working on Blaster Core

## Language

Use English for all project content, including code comments, Javadoc, documentation, descriptions, user-facing messages, and commit messages.

## Module boundaries

- `blaster-api` defines the public contracts for scenarios, actions, chains, checks, user contexts, and their outcomes. Keep it independent of the runtime and protocol implementations.
- `blaster-core` executes scenarios and owns virtual user admission, lifecycle hooks, deadlines, cancellation, and cleanup.
- Add the SPI, bootstrap, and HTTP modules when their first consumers need them. Keep provider discovery in bootstrap and Netty types inside the HTTP transport adapter.

## Java package layout

- Group public types and implementation types by their responsibilities. Give callers predictable packages for concerns such as run plans, results, lifecycle, HTTP requests, and HTTP responses. Keep module root packages small and give each `internal` subpackage a clear owner.
- Keep collaborators that share package-private state or a lifecycle invariant together. Use a narrow entry point across package boundaries and give each type the smallest visibility its callers need. Keep imports of `internal` packages within their owning module, including when a type is `public` for cross-package access.
- Preserve the fully qualified names of existing public API and SPI types during internal moves. Treat an intentional public move as an API change. Keep service descriptors and their provider classes consistent.
- Mirror implementation packages in focused tests. Make each package move a separate buildable change and run the affected module checks. Verify discovery from the built JAR when moving a service provider.

## Runtime invariants

- Keep action definitions reusable. Store intermediate action results per iteration and user variables per virtual user.
- Use monotonic time for durations and absolute deadlines. Order admission, cancellation, and final outcome selection under the run state lock. Execute user callbacks, deliver interrupts, wait for thread exit, and publish futures outside that lock.
- Hold a virtual user's slot until its thread has exited. Close shared resources after the last dependent user exits, including when a partial outcome has already been published.
- Preserve the first failure and report later cleanup failures in order. Run teardown only for scopes whose setup completed, and close registered resources in reverse order.

## Build and verification

- Use JDK 25 through `JAVA_HOME` and the checked-in Gradle 9.6.1 wrapper. Run `./gradlew check` from the repository root or `.\gradlew.bat check` on Windows. The standard checks must run without Docker.
- Run `./gradlew :blaster-api:test :blaster-core:test` for focused JUnit Jupiter checks.
- Use controlled clocks and explicit timer delivery in deadline tests. Use latches or barriers with bounded waits to order concurrent events.
- Keep each `CORE-NNN` task in its own buildable commit. Follow task dependencies and run the relevant checks before committing. Keep documentation-only cleanup in a separate commit.
