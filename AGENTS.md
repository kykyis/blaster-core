# Working on Blaster Core

## Language

Use English for all project content, including code comments, Javadoc, documentation, descriptions, user-facing messages, and commit messages.

## Module boundaries

- `blaster-api` defines the public contracts for scenarios, actions, chains, checks, user contexts, and their outcomes. Keep it independent of the runtime and protocol implementations.
- `blaster-core` executes scenarios and owns virtual user admission, lifecycle hooks, deadlines, cancellation, and cleanup.
- Keep provider contracts in SPI, discovery and resource ownership in Bootstrap, and transport-specific types in their adapters.
- Keep file parsing and configuration resolution in `blaster-config`. Keep command dispatch, process exit codes, and local process coordination in `blaster-cli`. Send resolved plans through the same Core entry point as Java callers.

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

## Planning and changes

**MANDATORY CODE STYLE:** All agents modifying Java code MUST read and strictly comply with [docs/CODE_STYLE.md](docs/CODE_STYLE.md). Its requirements apply to newly written and modified code, including production sources, tests, examples, and CLI starter sources. Passing automated formatting and verification checks does not exempt agents from mandatory readability requirements that are not yet enforced automatically.

- Apply the current global delegation policy in `~/.codex/AGENTS.md` for information-intensive work and subagent coordination.
- Read the current specification, acceptance criteria, and open review notes before changing behavior. Treat reports about an earlier commit as evidence and verify the current implementation.
- Keep each planned task in its own buildable commit. Use the Conventional Commits format defined in [CONTRIBUTING.md](docs/CONTRIBUTING.md#commits), including for tracked tasks and independent review fixes. Keep independent review fixes in separate commits. Keep documentation-only changes separate.
- Follow the contribution workflow. For agents, authorization to implement and submit a PR includes pushing its working branch; otherwise keep commits local until authorized. Direct main updates and release tags require explicit authorization.
- Preserve existing callers and lifecycle behavior while adding new entry points. Confirm behavior at the entry point users actually invoke.
- Keep public documentation self-contained. Describe available behavior, commands, and verified results. Keep references to private planning material out of public project files.

## Scheduling and reporting

- Define boundaries in terms of event time. Test before, at, and after the boundary, including delayed timer delivery and stop. A terminal failure in an independent scope closes admission for that scope and preserves its first failure.
- Keep plan, admission, actual starts, completions, drops, cancellations, and pending work distinct. Attribute results to the scope that owns the work. Preserve exact aggregate counts with bounded diagnostic history.
- Keep workload timing separate from protocol timing. Include the admission horizon and the end of admitted work in throughput measurements. Exclude teardown and preserve the original boundary of a published snapshot.

## Configuration and platform boundaries

- Use the same preparation path for validation and execution. Finish configuration and provider checks before opening transports or invoking hooks. Validate the effective result after applying defaults, inheritance, and overrides.
- Keep configuration errors actionable with the source, field path, and failure category. Treat environment values as sensitive throughout error handling, including failures from dependencies.
- For generated files and process state, use exclusive creation, validate actual platform permissions, and treat unverifiable access as an error. Roll back only entries owned by the current operation.

## Build and verification

- Use JDK 25 through `JAVA_HOME` and the checked-in Gradle Wrapper. Run `./gradlew check` from the repository root or `.\gradlew.bat check` on Windows. The standard checks must run without Docker.
- Before committing, run the focused tests for the changed modules and `./gradlew spotlessCheck` for Java changes. Run `./gradlew check` when the full verification contract is in scope. Use `./gradlew :blaster-api:test :blaster-core:test` for focused API and Core checks.
- Use controlled clocks and explicit timer delivery in deadline tests. Use latches or barriers with bounded waits to order concurrent events. Reproduce a reported bug through the affected entry point and keep the regression check when existing tests missed it.
- Run the relevant checks before committing. For distribution acceptance, build from a clean checkout and run the unpacked launcher outside the source tree against a loopback fixture. Cover both ordinary completion and shutdown, and preserve logs that explain a failure.
- Verify CI against the full commit SHA. Start with the completed check statuses and Job Summary. For failures, inspect the reported step or test and record the affected platform. A configured matrix, queued workflow, and completed matrix are distinct results.
- For every pull request, verify Core required and both platform jobs on the current test merge SHA. Match head, base, run and attempt in Job Summary. Verify push checks separately on the pushed SHA.
- Track diagnostic service runs separately from the required checks. Record the verified SHA, accepted evidence, and outstanding authorization or verification in the stage report when handing work to another session.
- Follow the [mandatory check approval policy](docs/CODE_STYLE.md#changes-to-mandatory-checks) when changing a verification rule, its scope, or its exceptions.

### Performance Verification

All changes affecting performance-sensitive components
MUST comply with [Performance Verification Policy](docs/PERFORMANCE_VERIFICATION.md).

Required performance verification MUST NOT be skipped
or marked as passed without supporting evidence.

## Contribution workflow and reporting

Read [CONTRIBUTING.md](docs/CONTRIBUTING.md), [TESTING.md](docs/TESTING.md) and [ARCHITECTURE.md](docs/ARCHITECTURE.md) before implementation. The contribution guide is the source of truth for branch naming, commit naming, PR workflow and release conventions.

- Follow the branch and PR workflow in CONTRIBUTING.md. Do not merge, publish releases, force push or perform destructive Git operations without authorization.
- Keep agreed scope and acceptance criteria. Obtain approval before changing public contracts, architecture boundaries, mandatory checks or diagnostic baselines. Justify new dependencies. Do not remove unrelated user changes.
- Report verification as PASS (executed successfully), FAIL (executed unsuccessfully), NOT RUN (not executed) or BLOCKED (external prerequisite unavailable). Never infer a passing result from a queued run or an inspection.
- At each completed iteration report changes, decisions, exact verification evidence, limitations and remaining work. Preserve outstanding findings in handoff notes.
