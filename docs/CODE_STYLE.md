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

The root `check` runs Spotless and ArchUnit, along with the product tests and
verification of required test cases. ArchUnit checks project dependencies,
ownership of internal packages, and supported Java signatures. Use
`:architecture-tests:test` to run the architecture tests on their own. Run
the affected module checks before committing, including any tests needed for
the contract you changed.

## Review conventions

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

Use `readabilityReport` to identify methods worth reviewing. PMD reports
cognitive complexity at the configured threshold. Review each finding in
context, including lifecycle ordering, concurrency, diagnostics, and hot-path
cost. Prefer a change that clarifies ownership or a phase of work. Record the
behavioral test that protects the change.

Treat `spotBugsReport` and `forbiddenApisReport` as diagnostic inputs.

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
