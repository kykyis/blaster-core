# Blaster Core

Blaster Core is a local load-testing engine for Java 25. A scenario runs as a chain of Java actions. The runner gives each virtual user a dedicated virtual thread and keeps that user's state across iterations.

Use Blaster from Java or from the [standalone CLI](#run-a-workload-from-yaml). The runner supports fixed-user
debug runs, scheduled closed workloads, and open arrival profiles. Independent scenarios and weighted groups
can share one virtual-user cap. The CLI accepts YAML and external JSON profiles, creates offline Java starter
projects, and stops a registered local run by UUID.

The Netty HTTP/1.1 transport supports GET and byte-array POST, connection reuse, HTTPS with JDK TLS, and configurable exchange deadlines and response size limits. Use `HttpClient` with a `NettyHttpTransport` to build deferred actions such as `client.get(uri).send().asText()`. Keep the transport open until the run's cleanup stage completes.

Name HTTP actions with a stable business label such as `client.post(uri).named("confirmOrder").send().asText()`.
The default label is the HTTP method. Action samples carry the scenario ID and action name, so consumers can group them
by that pair. Request URLs, headers, and bodies are separate from these labels.

The runner keeps aggregate counts and samples the first 32 action results and 16 iteration results per virtual user by
default. These samples keep status, timing, and failure labels. Use `RunSettings.withHistory(HistorySettings.debug(...))`
for an explicitly bounded sample with full payloads.

## Build

Set `JAVA_HOME` to a JDK 25 installation. Put Python 3 on PATH for the root
`check` task (`python3` on Unix, `python` on Windows). Run the Gradle wrapper
from the repository root.

```sh
./gradlew check assemble :blaster-cli:installDist
```

On Windows, run `.\gradlew.bat check assemble :blaster-cli:installDist`. The checks run without Docker.
The installed CLI is under `blaster-cli/build/install/blaster/`. Build a ZIP with
`./gradlew :blaster-cli:distZip` and find it under `blaster-cli/build/distributions/`.

Run `./gradlew spotlessCheck` for formatting or `./gradlew :blaster-core:test` for focused Core tests.
On Windows, use the same tasks with `gradlew.bat`.

See the [Java code style guide](docs/CODE_STYLE.md) for formatting and review conventions.

The root `check` and Linux verification require `checkPmd` across production,
tests, standalone examples, the CLI starter and tooling. Methods and constructors
fail at cognitive complexity ≥20 or NCSS ≥40. A block fails when more than
eight consecutive direct statements have no intervening blank line. A block
lambda fails with more than five direct statements or at least two local
control constructs. The count excludes controls inside nested lambdas and types.
Run `./gradlew checkPmd` to reproduce the decision. Use the default rule profile
and thresholds. Inspect XML and completion metadata in `build/reports/readability/`
and the scope results in the Linux Job Summary. With dependencies cached, run
`python3 .github/scripts/test-required-pmd.py` on macOS or Linux to exercise
the thresholds in a temporary checkout.

The root `check` and Linux verification also require both bytecode checks.
Run them together with `./gradlew checkSpotBugs checkForbiddenApis`.

| Task | Required result | Reports under `build/reports/` |
| --- | --- | --- |
| `checkSpotBugs` | No findings for the [nine rules](gradle/quality/spotbugs-include.xml) in production Core, HTTP Netty and JDBC classes | `spotbugs/*.xml` |
| `checkForbiddenApis` | No Clock or Executor findings in Core and exactly the 11 [documented Resource sites](docs/runtime-api-diagnostics.md) | `forbidden-apis/forbidden*Scan.txt` |

Both checks reject missing classes, incomplete scans, tool errors and changes
to approved configurations. Linux verifies each compiler, inventory, scan and
decision task and lists their outcomes in the Job Summary. The standard job
scans each scope once. Run `bash .github/scripts/test-required-spotbugs.sh`
and `python3 .github/scripts/probe-forbidden.py` with cached dependencies to
exercise failure cases in disposable copies.

Run `./gradlew diagnostics` with Python 3 on PATH to compare the
working tree with the [historical baseline](gradle/quality/diagnostic-baseline.json)
and the [Forbidden APIs snapshot](gradle/quality/forbidden-baseline.json).
Rerun the command after edits, including new files. No commit or clean build is needed.
This command runs all four PMD rules, SpotBugs and
[Forbidden APIs](docs/runtime-api-diagnostics.md).

[PMD approvals](gradle/quality/pmd-approvals.json) are separate from historical
counts. Each approved site must occur exactly once in its scope, module, file,
class and symbol. A missing or duplicate match, changed fixture or changed rule
requires review. The analyzer continues to report approved sites. Run
`bash .github/scripts/test-diagnostics.sh` with dependencies cached to exercise
inventory changes and failure handling in a temporary checkout.

Use `./gradlew reviewDiagnostics` to check all five Java scopes and the
compiled class inventories against the approved sites. Every invocation
rebuilds the Java inventory and evaluates approvals. A scan can reuse
local reports only when Gradle marks it up to date and SHA-256 digests of
its input files and reports match the local record. Missing or changed
records trigger a new scan. Run
`./gradlew -PfreshDiagnosticReview=true reviewDiagnostics` to force all scans.

The mandatory bytecode checks and both diagnostic commands use [separate compilation tasks](gradle/quality/diagnostic-compilation.gradle).
Each module's `compileDiagnosticJava` writes to `build/diagnostics/classes`.
A change to source bytes triggers a full diagnostic compile of the affected
source set, even if file sizes and timestamps stay unchanged. Standard
`compileJava` and `compileTestJava` retain Gradle's incremental behavior.
A cold `check` compiles standard and diagnostic classes separately.
Running `check reviewDiagnostics` shares the scan tasks in one Gradle invocation.

Review verifies source and class digests and rejects excluded diagnostic
compilers. To rebuild inconsistent diagnostic classes, run
`./gradlew --rerun-tasks reviewDiagnostics`.
The review fails on skipped scans, inputs or reports changed between scan
and review, unexpected findings and stale approvals. Run
`bash .github/scripts/test-diagnostic-review.sh` for controlled failures.
Review each changed site and rule before editing an approval by hand.
An optional `expiresAt` date expires at the start of that UTC day.

The review is separate from `check`. On macOS or Linux, run
`bash .github/scripts/measure-diagnostics.sh compare` to measure production
diagnostics, all scopes, then three sequential fresh/warm review pairs on the
same runner and checkout. Each fresh review forces analyzer scans. Each following
warm review can reuse eligible local reports. Use `production`, `all`,
`review-fresh` or `review` in place of `compare` to measure one mode.
The table reports elapsed seconds, sampled peak process-tree RSS, summary size,
and observed Gradle cache and network log counts. Shared memory may be counted
more than once, and the log counts do not measure transferred bytes. A push with
`[diagnostic-cost]` in the head commit message requests the same advisory
measurement in the Linux verification job.

Historical comparisons are advisory. Incomplete coverage or a missing or incompatible baseline
prevents comparison for the affected scope or rule. Tooling has no baseline yet.
A technical error fails the command before publication. For individual reports, run `readabilityReport`,
`readabilityCalibration`, `spotBugsReport` or `forbiddenApisReport` directly.

The [Core verification workflow](.github/workflows/core.yml) runs the full `check` on Linux x64 and
`gradlew.bat platformCheck assemble :blaster-cli:installDist` on Windows x64. Hosted macOS ARM64
verification is temporarily paused due to runner availability and must resume before final release
verification. On macOS, run `./gradlew platformCheck assemble :blaster-cli:installDist` locally.
The platform profile includes the product tests and acceptance tests for the unpacked CLI on loopback.
Spotless and ArchUnit run in the full profile.

Run `./gradlew check -Pcoverage coverageReport` to produce the Linux profile's JaCoCo reports locally.
The aggregate XML is `build/reports/jacoco/aggregate/coverage.xml`. Each product module writes
`build/reports/jacoco/coverage/coverage.xml`. Coverage includes instrumented Gradle test JVMs.
CLI processes started as separate JVMs are outside the coverage scope.

Run `bash .github/scripts/lint-workflows.sh` on Linux x64 or macOS to validate GitHub Actions
workflows with the pinned actionlint release. CI requires lint when workflow or lint files change.

Core verification and Sonar restore public Gradle dependency files from the default branch.
Only successful Core pushes to `kykyis/blaster-core` on `main` save a new entry. A missing cache
falls back to normal downloads. These workflows leave the Wrapper distribution, compiled scripts
and task outputs out of the cache. Dependency submission and CodeQL manage their own caches.

The workflow records the verified commit, required tasks, and diagnostic findings in Job Summary.
JUnit XML, the distribution ZIP, and CLI logs stay in the checkout used for the build. Local CLI logs
are under `blaster-cli/build/reports/cli-acceptance/`.

Every push verifies its own commit on Linux and Windows, including pushes without a pull request.
Opening, synchronizing, reopening or editing a pull request runs both profiles independently on
GitHub's test merge commit. Edits include base changes and metadata edits. A simultaneous push
and pull request therefore run four platform jobs. Even when the trees match, the push diff can
omit earlier workflow changes included in the pull request. Linux checks the full diff from the PR base.
Both internal and fork pull requests use read-only repository permissions without persisted checkout
credentials. A fork may need approval before jobs start.

Look for **Core required** on the pull request. Compare the head, base and merge SHAs in Job Summary
with the current PR. The decision requires successful Linux and Windows jobs with matching profiles,
merge SHA, run ID and attempt. Re-run all jobs together after a failure. A partial retry cannot
reuse confirmations from a previous attempt. If the base advances, update the branch and verify the
new merge commit. A push result alone cannot establish that the merged tree passed.

The final job always evaluates both platforms, including after a skipped or failed job.
Pushes report **Core push result** separately. Reserve **Core required** for the PR decision
in this workflow. The branch rule expects that check from GitHub Actions, an up-to-date branch
and a pull request. It allows solo development without a required reviewer and blocks force
pushes and deletion. It has no bypass list.

This protects against ordinary build failures and missing results. GitHub can accept a skipped
final job and identifies the Actions app across workflows. A deliberate workflow change or a
different workflow using the same check name can defeat this control. Administrators can edit
the rule. Review CI changes with those limits in mind.

The [Dependency Review workflow](.github/workflows/dependency-review.yml) runs for pull requests
targeting `main`, including fork pull requests, with a read-only token. Pushes to `main` also run the
same review after the dependency submission attempt, comparing the previous and new branch heads.
This covers merge and fast-forward updates as well as explicitly authorized direct updates to `main`;
the review still runs if dependency submission fails, and explicitly reports incomplete dependency evidence.
A successful review job indicates that the diagnostic completed, not necessarily that dependency evidence is complete.
Job Summary records the
compared commits, dependency changes returned by GitHub, and known vulnerabilities of severity
`low` or higher across all dependency scopes. Findings are diagnostic and merging does not depend
on this check. The workflow bounds the size of Job Summary and uploads zero Actions artifacts.

The summary separates the main submission result, tracked Gradle inputs and GitHub's returned
dependency changes. A documentation-only or workflow-only change can have an empty Maven diff.
An empty diff cannot establish that two resolved graphs are identical. Pull requests do not
submit a head snapshot. Successful submission on main does not guarantee a complete comparison.

Review marks missing evidence as **INCOMPLETE**, including API failures, snapshot warnings,
truncated patches and unsupported Gradle expressions. Literal changes are matched by manifest,
direction, coordinate and version. GitHub may aggregate modules under `settings.gradle`, leaving
individual declarations unverified. Advisory counts apply only to returned entries. Review
licenses of added or updated dependencies manually, including missing or ambiguous information.

The [Sonar diagnostic workflow](.github/workflows/sonar.yml) uses the aggregate JaCoCo report.
Maintainers can run it manually on `main` before releasing. Manual analysis uses the nearest reachable
release tag as the project version. Pushing a stable release tag (`v0.4.0`, for example)
automatically analyzes the tagged commit, which must belong to `main` history. The workflow also recognizes
legacy unprefixed numeric tags; use the v-prefixed convention for new releases. Analyze and review
accumulated changes before pushing the next release tag; the release analysis establishes the next
Sonar Previous version period. Check the server Quality Gate and analysis SHA separately from the
workflow result. The local `check` and Core verification matrix run independently.

## Measure action execution locally

Set `JAVA_HOME` to JDK 25 and run from a clean checkout on an idle machine with a stable power source.
These manual tasks use JMH 1.37. The standard build and CI do not run them.

For a [local comparison](docs/PERFORMANCE_VERIFICATION.md#compare-two-local-revisions) of two
trusted, committed revisions, run `python3 -B benchmarks/compare.py main HEAD ../blaster-results`.
Use the same revision twice for A/A. The command saves raw data and a report. To run a single
series in the current checkout, use the underlying Gradle tasks below.

```sh
./gradlew :benchmarks:jmhSmoke
./gradlew :benchmarks:jmh
```

The smoke test checks discovery and execution with `observer=none`, one thread, one fork,
one second of warmup and one second of measurement. Look for one positive finite average in
`benchmarks/build/reports/jmh/smoke.json` with JDK 25 and `ActionExecutionBenchmark.execute`.

The second command creates a new UTC-stamped directory with a unique suffix under
`benchmarks/build/reports/jmh/`. Each pass runs both observers on one thread with three fresh
forks per observer. Each fork warms up for five one-second iterations and measures five more.
All passes use fail-on-error. Allow a little over three minutes per series.

| File | JMH options | Read from JSON |
| --- | --- | --- |
| throughput.json | `-bm thrpt -tu s` | ops/s |
| latency.json | `-bm avgt -tu ns` | ns/op |
| allocation.json | `-bm thrpt -tu s -prof gc` | `gc.alloc.rate` in MB/sec and `gc.alloc.rate.norm` in B/op |

One invocation executes a successful measured HTTP action, marks one attempt, checks an alternating
200 or 204 status and returns the last result. There is no network traffic. Each iteration starts
with fresh thread-local state and one untimed priming call. Teardown checks result counts and success.
With `http`, it also freezes the HTTP metrics and checks starts, attempts and successes including
the priming call. With `none`, the executor uses the no-op observer.

JMH times the whole invocation, including result publication and bookkeeping after the internal
action timer stops. The difference includes observer work and JVM optimization effects. The GC
profiler can include fixture and JVM allocations. These averages cannot establish p99, network
latency or whole-engine capacity.

Before cleaning, preserve the three JSON files including raw fork samples, console log, revision,
working tree status, machine and JVM settings, power and load conditions, and SHA-256 checksums.
Verify both rows and all 15 samples per metric and observer. If GC metrics are missing, record them
as unavailable, check profiler support and rerun the series. Compare only matching profiles and conditions.

## Java package imports

Use these packages when writing a Java scenario or embedding the runner.

| Types | Package |
| --- | --- |
| `Scenario` | `io.blaster.api` |
| `Action`, `Chain`, `Iteration`, action bodies and outcomes | `io.blaster.api.action` |
| `FailureHandler`, `FailureDraft` | `io.blaster.api.action` |
| `Check`, `CheckResult` | `io.blaster.api.check` |
| `UserContext`, named clients and user variables | `io.blaster.api.context` |
| `Failure`, `ActionFailureException` | `io.blaster.api.failure` |
| `Runner`, `RunHandle` | `io.blaster.core.run` |
| `RunPlan`, `ScenarioPlan`, `ScenarioSchedule`, profiles and policies | `io.blaster.core.run.plan` |
| `RunOutcome`, iteration and action results, counts | `io.blaster.core.run.result` |
| Lifecycle hooks, scope contexts, resources | `io.blaster.core.lifecycle` |
| `HttpClient`, `HttpClientSettings` | `io.blaster.http.client` |
| `HttpRequestSpec`, `Origin` | `io.blaster.http.request` |
| Response snapshots, representations, JSON checks and extraction | `io.blaster.http.response` |
| HTTP failures, handlers and recovery drafts | `io.blaster.http.failure` |

## Run a Java scenario

The [Java example](examples/java/RunnerExample.java) runs one greeting iteration for each of two virtual users.
The first Action passes its result to a dependent Action. Run the example through Gradle so the classpath
includes all runtime dependencies.

```sh
./gradlew :blaster-core:javaExample
```

On Windows, run `.\gradlew.bat :blaster-core:javaExample`. The example produces this output.

```text
Run status: COMPLETED
Iterations: 2 succeeded, 0 failed, 0 cancelled
```

`COMPLETED` describes the run lifecycle. If both greeting checks fail, the run still reports `COMPLETED` and the
iteration line reports zero successes and two failures. Use `iterationCounts()` or `actionCounts()` to evaluate business
results, and define a separate acceptance criterion for CI when appropriate. Action durations measure the body and
checks up to the preliminary outcome. Time spent in `onFailure` belongs to iteration time.

Use `Action.measuredProtocolAction(kind, name, body)` with static, non-sensitive labels. The runner
publishes immutable `operations()` maps on the run and scheduled scenario results, keyed by
`OperationKey(kind, name)`. Each row counts starts, successes, errors, cancellations and unfinished
work. Latency includes successes and errors. A partial result excludes late completions.
HTTP attempts remain available through `httpMetrics()`. HTTP-only reports retain their existing
layout. Mixed reports label HTTP rows explicitly and print other operations in kind and name order.
Use `PREPARATION_FAILED`, `ACQUIRE_FAILED`, `ACQUIRE_TIMEOUT`, `TIMEOUT`, `TRANSPORT_FAILED`,
`PROTOCOL_FAILED`, `CODEC_FAILED` or `CHECK_FAILED` for adapter errors. The console groups unknown
reason codes under `OTHER`. Keep payloads, addresses and query parameters out of labels.

Use `chain(first).continueOnFailure().then(next)` to run independent steps after a required failure. The first
required failure remains the iteration result. Use `chain(first).then(next).optional()` to mark only the
`next` occurrence as optional. Its failure still appears in Action results. A dependent factory is skipped
when its predecessor has no value, and virtual-user cancellation ends the chain under either policy.

`RunHandle.stop()` closes admission and returns the same completion stage as `outcome()`. If work outlives the stop deadline, the runner can publish a partial result while resources remain open. Wait on `cleanup()` to observe resource closure.

In a fixed-user Java run, the runner prepares the supplied scenario definitions in declaration order, and
`RunSettings.scenarioId()` selects the one that receives users. With `RunPlan.scheduled(catalog, schedules, cap)`,
the schedules select the scenario instances and determine their preparation order. When passing an external
`ResourceScope` to `Runner.start`, finish registering resources beforehand. The run takes ownership of that
scope and closes it after teardown.

For a scope you own, `close()` closes resources in reverse registration order and throws the first failure
with later distinct failures suppressed. Use `closeWith((resource, failure) -> ...)` to handle each result
yourself. It calls the observer synchronously after each close, outside the scope lock, with a null failure
on success. The observer handles resource failures and interrupt status. If it throws, the remaining
resources still close and the first observer exception or error is rethrown. After an explicit
`transferToRun()`, only the returned `Ownership` can initiate closure. It provides both methods.
Repeated closure does not replay results.

The coordinator confirms user exits in completion-notification order before releasing their slots. For ordinary user
failures, the first failure observed in that order becomes the primary run failure. Fatal errors and earlier
preparation failures retain their separate lifecycle semantics.

## Run with a named HTTP client

Include `blaster-bootstrap` and `blaster-http-api` as dependencies, and add `blaster-http-netty` at runtime.
Pass a `ClientSpec` with provider ID `http` and `HttpClientSettings` to `Bootstrap.start`. Scenarios retrieve it through
`user.client(name, HttpClient.class)`. Run and scenario setup and teardown use the same lookup on `ScopeContext`.
Bootstrap discovers the provider before opening resources, shares its I/O
resources across clients in the run, and closes them after the users and teardown hooks finish.

Select `asText()`, `asJson()`, `as(Dto.class)`, or `extract().jsonPointer(path, type).action()` on a prepared request.
Use `checkStatus` and `check` before materialization. A failure handler can inspect the complete response, when
available, and propose a replacement response or an explicit extracted value.

For an order chain, check the status before extracting the ID. This scenario uses an explicit fallback ID only
when the create request times out. A complete response without `orderId` fails extraction and stops the chain.

```java
import io.blaster.api.Scenario;
import io.blaster.http.client.HttpClient;

import static io.blaster.api.action.Chain.chain;

class OrderScenario {
    static Scenario orders() {
        return user -> {
            var client = user.client("orders", HttpClient.class);
            var create = client.post("orders").named("createOrder").send()
                    .checkStatus("created", 201)
                    .extract().jsonPointer("/orderId", String.class)
                    .onFailure((failure, draft) -> {
                        if (failure.reason().equals("TIMEOUT") && failure.rawResponse() == null) {
                            draft.setValue("fallback-order");
                        }
                    });

            return chain(create).thenWithResult(id ->
                    client.post("orders/" + id + "/confirm").named("confirmOrder").send()
                            .checkStatus("confirmed", 204).asText());
        };
    }
}
```

This example assumes order IDs are URL-safe path segments. A check on `send()` receives the raw snapshot.
A check on the Action returned by `asJson(handler)` receives the decoded `Response<JsonNode>`.
For either check, the HTTP failure handler can read the original complete response through `failure.rawResponse()`.
If the exchange fails before the response is complete, `failure.rawResponse()` is null and
`failure.transportFailure()` carries the transport diagnostic.

The [HTTP starter](examples/http/src/main/java/io/blaster/example/http/HttpStarter.java) demonstrates this wiring.
Run `./gradlew :blaster-http-netty:jar :blaster-bootstrap:test :examples:http:test` to verify provider discovery
from the packaged adapter, Bootstrap validation, and a loopback request through the starter.

## Run the local order demo

```sh
./gradlew :examples:http:run --args=success
./gradlew :examples:http:run --args=missing-field
./gradlew :examples:http:run --args=timeout-recovery
```

All modes run one virtual user against a local server. The success mode creates and confirms an order. The
missing-field mode reports one extraction error and sends only the create request. In timeout recovery, the
server holds the first response until the one-second exchange deadline expires. The scenario then confirms
`fallback-order` within the five-second virtual-user budget. Each mode prints the run report and received
request paths. The launcher exits with 0 for an expected result, 1 for an unexpected result or startup failure,
and 2 for invalid arguments.

## Run a workload from YAML

Build the standalone launcher with `./gradlew :blaster-cli:installDist`. Use the installed launcher from
any working directory with JDK 25. For the archive, run `./gradlew :blaster-cli:distZip` and unpack it first.

```sh
blaster-cli/build/install/blaster/bin/blaster validate orders.yaml
blaster-cli/build/install/blaster/bin/blaster run orders.yaml
```

On Windows use `bin\blaster.bat`. The installed launcher needs JDK 25 and uses the packaged runtime JARs.
The built-in application registers `create-and-confirm` and looks up the client named `orders`. Point the URL
at an order test service that implements the create and confirm endpoints.

`validate` resolves the same scenario and client configuration as `run` and performs provider preflight
before any transport opens or lifecycle hook runs.

```yaml
schemaVersion: 1
maxActiveUsers: 4
scenarios:
  - name: orders
    scenario: create-and-confirm
    model: {type: closed, vus: 2, duration: 30s}
clients:
  orders: {protocol: http, baseUrl: 'http://127.0.0.1:8080/'}
```

The closed target counts concurrent virtual users. The window stops admitting new iterations and lets
admitted iterations finish. Press Ctrl+C to request a graceful stop and print the available result.

For an IDE run, launch `io.blaster.cli.OrderApplication` with `run /path/to/orders.yaml` on the
`blaster-cli` runtime classpath. On macOS, add the JVM option `--enable-native-access=ALL-UNNAMED`
when using `--state-dir` outside the installed launcher. For a Java debug run, build a `ScheduledRun` with one user and a short
window, or pass `new RunSettings("orders", 1)` to `RunPlan` for exactly one iteration. Applications
with their own Java scenario registry can pass it to the same `Launcher`.

A closed profile can also use `startVus` with `hold`, `ramp`, and `step` segments. An open profile
schedules new users per second and admits at most one iteration per user. Replace the model in the
example with this open schedule to ramp from 0 to 4 arrivals per second, hold, and repeat twice.

```yaml
model:
  type: open
  startUsersPerSecond: 0
  segments:
    - {kind: ramp, toUsersPerSecond: 4, duration: 2s}
    - {kind: hold, duration: 3s}
  repeat: {count: 2}
```

For a constant open rate use `model: {type: open, usersPerSecond: 2.5, duration: 30s}`. Both models
can repeat a timed block to a fixed horizon using `repeat: {duration: 30s}`. Closed segments use whole
`toVus` targets and open segments use decimal `toUsersPerSecond` targets. A step takes effect at the
next timed segment boundary. Open scheduling drops stale arrivals and arrivals that find all VU
slots occupied. Java callers can use `RunPlan.open(scenario, cap, profile, new ArrivalWait(depth, maxAge))`
for bounded FIFO waiting, and `withStartDelayThreshold(Duration)` for the recent delay signal.

The open report separates due and started slots, drops by reason, launch delay, and
`scheduled_to_iteration_end` for completed iterations with timing. The recent pressure summary
covers up to sixteen one-second buckets. HTTP latency still measures the actual exchanges. Dropped
arrivals have no latency sample, and the report uses no synthetic coordinated-omission correction.

## Create a standalone project

Run `blaster init starter` with the installed launcher to create a new project with one Java
scenario, its registry, a sample YAML file, and a copy of the local runtime JARs. The target must
be a new directory with an existing parent.

Build and run the generated project from its directory with JDK 25.

```sh
cd starter
sh build.sh validate run.yaml
sh build.sh run run.yaml
```

On Windows use `build.bat validate run.yaml` and `build.bat run run.yaml`. Running the script
without arguments compiles the Java sources. The generated build uses the installed JDK and
the copied JARs.

## Stop a local run from another terminal

Start the run with an explicit state directory on a local filesystem.

```sh
blaster run orders.yaml --state-dir /path/to/private-blaster-state
```

Blaster can create the state directory under an existing parent. An existing directory must be owned
by the current user and grant access only to that user. On macOS the check includes both POSIX mode
`0700` and the ACL, including inherited entries. Blaster rejects directories whose privacy it cannot
verify. After registration the run prints `Run ID: <uuid>`. In the second terminal, pass that UUID
and the same state directory.

```sh
blaster stop <run-id> --state-dir /path/to/private-blaster-state
```

`stop` acknowledges recording the request, including a repeated request while the run is still
registered. The run process prints the final report. Ctrl+C requests the same graceful stop, and
the shell status after an external signal depends on the platform.

| Exit code | Meaning |
| --- | --- |
| `0` | Command succeeded or the run reached `COMPLETED`. |
| `2` | Invalid arguments or configuration, a conflicting `init` target, or an unknown or stale run ID. |
| `3` | Operational failure such as state I/O, unexpected preflight failure, or a `FAILED` or `ABORTED` run. |
| `5` | `STOPPED`. |
| `6` | `STOP_INCOMPLETE`. The report describes pending work or deferred cleanup. |

## Share the VU cap across scenarios

A configuration can select several instances of one or more registered scenarios. Each instance has its
own name, profile, lifecycle, and report row. All selected instances share `maxActiveUsers`. Give each
instance its own `model` for independent scheduling, or put instances without a model in a weighted group.

```yaml
schemaVersion: 1
maxActiveUsers: 4
scenarios:
  - {name: orders-primary, scenario: create-and-confirm}
  - {name: orders-secondary, scenario: create-and-confirm}
groups:
  - name: orders
    model: {type: open, usersPerSecond: 6, duration: 30s}
    members: {orders-primary: 2, orders-secondary: 1}
clients:
  orders: {protocol: http, baseUrl: '${ORDERS_URL}'}
```

Set `ORDERS_URL` to the order test service URL before running `validate` or `run`. A group splits a
closed target or assigns open slots across members using the same weighted order. An open slot that
cannot start stays attributed to its assigned instance. Environment references are supported for the
entire client `baseUrl` value, and preflight diagnostics keep the supplied value private.

## Run an external JSON profile

In the YAML file above, replace `scenarios` and `groups` with `profile: profiles/orders.json`. The
path is relative to the YAML file. For a profile bundled with an application, use an explicit
`classpath:profiles/orders.json` reference.

```json
{
  "schemaVersion": 1,
  "scenarios": [
    {"name": "orders-primary", "path": "io.blaster.example.http.OrderScenario", "tph": 83},
    {"name": "orders-secondary", "path": "io.blaster.example.http.OrderScenario", "tph": 34}
  ],
  "model": {
    "type": "open",
    "startPercent": 100,
    "segments": [
      {"kind": "ramp", "toPercent": 250, "duration": "30s"},
      {"kind": "hold", "duration": "2m"}
    ]
  }
}
```

Each percentage is an absolute target relative to the instance's `tph`, measured in arrivals per hour.
The JSON `path` must match a class explicitly registered by the application. An instance can override
fields of the common `model`. A replacement segment list replaces the entire list. An explicitly
registered class annotated with `@Disabled` is excluded when compiling the run.

From Java, use `ScenarioSchedule.custom` with a `CustomProfile` to compile a curve from the same
segments used by file profiles. A running independent closed profile accepts a future absolute target
via `RunHandle.reviseClosed`. The command supplies the expected revision and activation offset.
The report records the requested and applied offsets for the last activated change.

## Read a named CSV pool from Java

Run `./gradlew :blaster-data-local:javaPoolExample` to execute the
[Java data example](examples/java/DataPoolExample.java). It reads two rows from a local CSV fixture
through `context.pool("orders").next()`. The example declares the schema, source, pool, and scenario
requirement in Java. Bootstrap resolves them before opening any cursor.

A TEST pool shares its delivery state across the run. Each pool opens a fresh cursor, including pools
that reference the same source. The CSV provider reads UTF-8 records on demand and validates the ordered
header. A request returns a row or a structured outcome such as `EMPTY`, `EXHAUSTED`, or `SOURCE_FAILURE`.

### Choose a Java data source and policy

- `blaster-data-local` provides `memory`, `csv`, `json`, and `generator` providers. JSON streams a UTF-8
  array of flat objects. `GeneratorDataProvider` settings cover integers, fixed-scale decimals, Unicode
  text and templates, sequences, UUIDs, and instants. Set `DataPlan.seed` to reproduce a generated series
  for the same pool and call order. Concurrent users can receive the series in different assignments.
- Add `blaster-data-jdbc` to use the `jdbc` provider. Pass a configured `DataSource`, parameterized
  query, and parameters in `JdbcDataProvider.Settings`. Supply the JDBC driver on the application
  classpath. Use `ORDER BY` when row order matters.
- `PoolSpec` supports sequential streaming with optional bounded prefetch. Random, shuffle, cyclic,
  unique, exclusive, and sequential reuse use a bounded snapshot of a finite source. Seed and snapshot
  budgets are configured per pool.
- Call `user.acquire("orders")` for an exclusive pool. The returned handle can be closed explicitly
  and is released during virtual-user cleanup. Configure bounded FIFO waits and local lease duration
  on the pool. Check `active()` to determine whether the handle still owns its position in Blaster.

A graceful stop lets active work finish. At the forced deadline Blaster interrupts pool waits and
signals pending reads. If a reader is still active at the result deadline, `STOP_INCOMPLETE` preserves
the published outcome and `cleanup()` confirms actual resource closure.

## Share orders between two Java scenarios

The CLI ZIP includes [a producer, consumer, and YAML sample](examples/shared-state). From the
unpacked distribution, compile the example with the bundled JARs and run it using the same Launcher
as the CLI.

```sh
mkdir -p example-classes
javac --release 25 -cp "lib/*" -d example-classes examples/shared-state/SharedStateApplication.java
java -cp "example-classes:lib/*" SharedStateApplication validate examples/shared-state/run.yaml
java -cp "example-classes:lib/*" SharedStateApplication run examples/shared-state/run.yaml
```

On Windows use `mkdir example-classes` and `;` between the classpath entries. The producer
reads four IDs from a CSV relative to the YAML file and offers each row to a bounded WORKER queue.
The consumer polls that queue in its own scenario. Both output the IDs in order.

Run hooks can use TEST, WORKER, and GLOBAL state. Scenario hooks also see their SCENARIO namespace,
and a virtual user can access its USER namespace. `vars().instance()` addresses WORKER and
`vars().global()` addresses GLOBAL. `vars().local()` still holds ordinary Java objects owned by the
virtual user. Shared namespaces accept the immutable types declared by `StateType` and support
versioned variables, counters, maps, queues, and sets.

Declare a CSV source under `data.sources` and reference it by name from `data.pools`. Java registers
required pool names and schemas through `ScenarioRegistry`. YAML supports `sequential` and `unique`
with `fail` at exhaustion. `PoolOverride` updates settings of an existing declaration through the same
preflight for `validate` and `run`.

## Profile the local order scenario

```sh
./gradlew :examples:http:profile
```

The profile uses four virtual users, four server threads, and up to four HTTP/1.1 connections.
A separate five-second warmup uses the same loopback server and a fresh run and transport.
JFR records the 15-second measured run through the end of its admitted iterations and runtime cleanup.

The task prints the measured run's artifact directory under `examples/http/build/reports/jfr/<run-id>/`.

- `profile.jfr` is the recording. Run `jfr summary <path-to-profile.jfr>` to inspect it.
- `console.txt` is the console report for the measured run.
- `run.properties` records the source commit, JDK, Netty, host, JVM, JFR settings, and workload parameters.

To verify the profiling path, run `./gradlew check assemble`, the three demo commands above, and the
profile command from a clean checkout. The standard checks include the provider JAR smoke test,
stop and deferred cleanup, TLS and keep-alive, the order demo, and a short JFR check.

<a id="http-run-report"></a>

## Read the run report

Pass the run outcome to `io.blaster.core.run.result.ConsoleReport.format(outcome)` to render the console report.
Scheduled runs show the overall result and a row for each scenario. Closed rows show the target and observed VU
occupancy. Open rows distinguish planned slots, starts, drops, cancellations, pending slots, and iteration outcomes.

HTTP rows show action completions and network attempts, throughput, latency percentiles, and outcome reasons.
The throughput window includes the scheduled admission period and the end of admitted work, with teardown excluded.
Java consumers can read the immutable `outcome.httpMetrics()`, `outcome.scenarioMetrics()`, and
`outcome.scheduling()` snapshots. When the result shows pending users or deferred cleanup, wait on
`run.cleanup()` to observe resource closure.

## HTTP client capacity

A client defaults to 64 distinct origins, four connections per origin, and 64 queued exchanges per origin. Size these
limits in `NettyHttpSettings` for the expected hosts and concurrency of the scenario. An origin is the scheme, host,
and effective port. Connection limits include in-progress opens, active exchanges, and idle keep-alive sockets.
The origin cap bounds the total number of connections per client by the product of the origin and connection limits.
Pools remain available for reuse until the client closes. A workload that rotates hosts counts every origin seen
since the client opened, even after its connections close. Empty pools would be the first eviction candidates for
such a workload. Eviction would need to coordinate with the pool event loop so a newly queued or in-flight exchange
can keep its pool when another thread starts an exchange for the same origin.

A new origin beyond the cap yields `ORIGIN_LIMIT_REACHED`. A full per-origin queue yields `POOL_QUEUE_FULL`.
Queue time counts toward the exchange deadline, so an exchange can also fail with `TIMEOUT` in phase `ACQUIRE`.
These are transport outcomes with zero network attempts and no server response.

POST accepts bytes, including bytes read ahead of time from a small file. Responses default to a 1 MiB body limit.
`RESPONSE_TOO_LARGE` reports the configured limit and either the declared or observed size. Text decoding supports
identity-encoded bodies, and requests advertise `Accept-Encoding: identity` by default.

## License

[Apache License 2.0](LICENSE).

## Contributing

All contributions follow the [contribution workflow](docs/CONTRIBUTING.md), including Conventional Commits, feature branches and pull requests. Direct updates to `main` require explicit owner authorization.

See the [Java code style](docs/CODE_STYLE.md), [testing guide](docs/TESTING.md), [architecture guide](docs/ARCHITECTURE.md) and [development rules](AGENTS.md).
