# Java code style

Blaster Core uses JDK 25 and the checked-in Gradle Wrapper. Spotless applies the
[Eclipse JDT profile](../gradle/quality/eclipse-jdt.properties). The
[root build](../build.gradle) defines the Java sources, import ordering, and encoding.

## Formatting and checks

Apply the profile to the Java files in your change and review the resulting diff.
Use absolute paths and a comma-separated list when formatting selected files.

```sh
./gradlew spotlessApply "-PspotlessIdeHook=$PWD/blaster-api/src/main/java/io/blaster/api/Scenario.java"
./gradlew spotlessCheck
./gradlew check
```

Use `gradlew.bat` on Windows. Spotless checks the full Java scope, including the
standalone examples and CLI starter sources. Run checks without the IDE hook.
Inspect changes to comments, text blocks, and imports alongside the formatter
output.

The root `check` runs Spotless, PMD, SpotBugs, Forbidden APIs and ArchUnit, along with the product tests and
verification of required test cases. ArchUnit checks project dependencies,
ownership of internal packages, and supported Java signatures. Use
`:architecture-tests:test` to run the architecture tests on their own. Run
the affected module checks before committing, including any tests needed for
the contract you changed.

## Review conventions

**Required readability.** These rules apply to production Java, unit, integration and acceptance tests, examples, and the CLI starter sources.

- Related statements MUST be grouped into logical blocks. Distinct blocks MUST be separated by one blank line. When a method contains several independent phases, give each phase its own block. Validation, preparation, execution, state changes, result handling, and publication commonly form distinct phases.
- Separate a control statement from neighboring work when the statement forms its own phase. Keep a compact sequence of related guards together. Keep the arms of `if/else` and the parts of `try/catch/finally` together. Keep a local temporary beside its immediate use when both implement one operation.
- Use blank lines at meaningful boundaries. Keep a cohesive operation together when its order matters. Extract a helper when it clarifies a responsibility or contract. Keep a multiline invocation or builder together as a single operation.
- Use lambdas and streams for compact mappings, filters, and selections. Keep error handling, state changes, and ordering-sensitive operations visible. Prefer a named operation or explicit control flow for a substantial business decision, deeply nested lambdas, or a pipeline whose phases are hard to read.

Use the [control-flow review examples](java-control-flow-review.md) to calibrate the manual audit.

### Logical blocks

**Unacceptable**

```java
public void execute(Request request) {
    var config = loadConfig(request);
    var client = createClient(config);
    var context = createContext(client);
    if (!context.isReady()) {
        return;
    }
    var result = client.execute(request);
    var outcome = mapResult(result);
    metrics.record(outcome);
    publisher.publish(outcome);
}
```

**Required**

```java
public void execute(Request request) {
    var config = loadConfig(request);
    var client = createClient(config);
    var context = createContext(client);

    if (!context.isReady()) {
        return;
    }

    var result = client.execute(request);
    var outcome = mapResult(result);

    metrics.record(outcome);
    publisher.publish(outcome);
}
```

Preparation, readiness validation, execution and result mapping, and publication effects form distinct logical blocks.

### Lambdas and streams

**Acceptable compact transformation**

```java
var ids = sources.stream()
        .filter(Source::enabled)
        .map(Source::id)
        .toList();
```

**Unacceptable when the lambda owns independent business phases**

```java
requests.forEach(request -> {
    var result = service.execute(request);
    if (result.failed()) {
        failures.record(request.id(), result.error());
    } else {
        var outcome = mapResult(result);
        state.put(request.id(), outcome);
        publisher.publish(outcome);
    }
});
```

**Required structure for the same ordered work**

```java
for (var request : requests) {
    var result = service.execute(request);

    if (result.failed()) {
        failures.record(request.id(), result.error());
        continue;
    }

    var outcome = mapResult(result);
    state.put(request.id(), outcome);

    publisher.publish(outcome);
}
```

This example assumes a List with a defined traversal order and preserves the order of effects for each request. When a library requires a callback, a named operation is acceptable if it preserves the calling thread, first failure, and lock boundaries.

### Existing contract-sensitive conventions

- Group related statements into logical blocks. Name intermediate results when
  their meaning matters across several statements. Preserve the order of
  validation and the first reported error. In `RunYaml.entries`, keep selection
  of the effective model distinct from checks on the resolved scenario.
  [RunYaml.java](../blaster-config/src/main/java/io/blaster/config/RunYaml.java)
- Use a stream for a short transformation or selection. Keep operations that
  mutate state, report errors, or depend on ordering visible in the control flow.
  The final filter in `DataPreflight.resolve` selects needed pools in their
  original order. [DataPreflight.java](../blaster-bootstrap/src/main/java/io/blaster/bootstrap/DataPreflight.java)
- Keep a longer method together when its steps implement one operation and the
  order is part of the contract. `TransportClient.close` prevents event-loop
  callers from blocking and coordinates shutdown of accepted exchanges and
  shared resources. Changes there need the transport shutdown tests.
  [TransportClient.java](../blaster-http-netty/src/main/java/io/blaster/http/netty/internal/client/TransportClient.java)
- Make lock and callback boundaries explicit in lifecycle code. In
  `RunControl.publish`, the run state lock protects selection of the outcome.
  Observer notification happens after leaving the lock. Preserve that boundary
  when changing publication or extracting a helper.
  [RunControl.java](../blaster-core/src/main/java/io/blaster/core/internal/runtime/RunControl.java)

## Diagnostic findings

Run `./gradlew checkPmd` to enforce the [readability thresholds](../README.md#build)
across all five Java scopes. Use `readabilityReport` for the production XML report. Review each finding in
context, including lifecycle ordering, concurrency, diagnostics, and hot-path
cost. Prefer a change that clarifies ownership or a phase of work. Record the
behavioral test that protects the change.

Run `./gradlew checkSpotBugs checkForbiddenApis` for the required bytecode
decisions. Use `spotBugsReport` and `forbiddenApisReport` to generate the
underlying reports separately.

## Changes to mandatory checks

Review the full set of inputs that enforce a check before changing it:

- The [Gradle build](../build.gradle), subproject build files, [settings](../settings.gradle),
  [wrapper](../gradle/wrapper/gradle-wrapper.properties), and plugin versions.
- The [CI workflow](../.github/workflows/core.yml), its verification scripts, and
  the [quality configuration](../gradle/quality), including target selection,
  rules, thresholds, exclusions, and suppressions.
- The JUnit XML verifier, [architecture tests](../architecture-tests/src/test),
  and required contract tests, including their assertions and fixtures.

Get explicit owner approval before weakening a check, changing a threshold,
narrowing coverage, adding an exclusion or suppression, or disabling or
weakening a required test. This applies to the protections themselves.
Changes such as ignoring failures, excluding a whole directory, and weakening
the assertion in a test require the same approval.

Record each approved change in a separate commit. Include the reason, the
previous and new scope, the verification performed, and a reference to the
owner's approval. An approved exception belongs in the check configuration.
Give it a rule, a specific scope, an owner, and an expiry or removal condition.
Keep Spotless inline disable markers inactive. Verify an analyzer's inline and
configuration-based suppression paths before making it mandatory.

## Design and naming

Use names that express intent, cohesive methods and classes, explicit dependencies and meaningful constants for thresholds and protocol values. Prefer early returns when they clarify control flow without changing failure order. Extract shared behavior only when its semantics match; avoid speculative abstractions and catch-all utility classes. Do not split cohesive operations mechanically to satisfy length or complexity metrics.

Prefer immutable values where practical and make ownership of mutable state explicit. Validate nullability at contract boundaries; distinguish absent values from explicit null where the contract requires it. Preserve exception causes and first-failure ordering; do not silently swallow errors or expose secrets. Comments and Javadoc explain constraints, public contracts and non-obvious invariants rather than restating code.

### Example: meaningful names and constants

**Unacceptable**

```java
boolean ok(int n) {
    return n <= 32;
}
```

**Acceptable when 32 is the intended sample limit**

```java
private static final int MAX_SAMPLES = 32;

boolean isWithinSampleLimit(int sampleCount) {
    return sampleCount <= MAX_SAMPLES;
}
```

## Test readability

Use descriptive scenario names and visible arrange, act and assert phases. Extract fixtures without hiding important scenario data. Test observable behavior and invariants, not incidental implementation details. Follow [TESTING.md](TESTING.md) for test scope and runtime verification.
