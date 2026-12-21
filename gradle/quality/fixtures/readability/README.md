# Local readability rule probes

Use JDK 25 and run the commands from the repository root.

```sh
./gradlew readabilityReport readabilityFixtureReport
python3 .github/scripts/probe-readability.py --pilot all

./gradlew readabilityReport readabilityFixtureReport -PreadabilityPilot=dense
python3 .github/scripts/probe-readability.py --pilot dense
```

The default profile applies Cognitive Complexity 20, method NCSS 40,
DenseStatementBlock and ComplexLambdaBody. The fixture checks that NCSS 39 passes, NCSS 40 reports, and a single
method can report both rules. The production XML and its completion metadata
are under `build/reports/readability/`. Use `readabilityCalibration` for the
separate test, standalone, starter and tooling reports. Tooling includes the
custom rules, Java fixtures and other Java files outside the first four scopes.
The selected rules apply to every scope.

The DenseStatementBlock rule reports one finding per block with
more than eight consecutive direct statements. A blank physical line between
statements resets the run. Comments, multiline invocations, and text blocks
keep their source boundaries. The CRLF case is materialized by the fixture
task. Linux CI runs both rules across all five scopes.

On the 195-file production scope, the pilot found 54 blocks across 28 files.
`DataPreflight.resolvePools` and `Runner.start` show places to examine phase
boundaries. `UserContext` initialization and compact `RunYaml` parsing show
why review context matters. On macOS ARM64 with Corretto 25.0.4, three paired
Gradle runs on the same warm daemon took 1.82/1.92 s, 1.79/1.95 s, and
1.78/1.88 s for the standard and dense profiles. These are local wall-clock
measurements covering Gradle and PMD.

Use the lambda pilot on its own or alongside the dense-block pilot.

```sh
./gradlew readabilityReport readabilityFixtureReport -PreadabilityPilot=lambda
python3 .github/scripts/probe-readability.py --pilot lambda

./gradlew readabilityReport readabilityFixtureReport -PreadabilityPilot=all
python3 .github/scripts/probe-readability.py --pilot all
```

ComplexLambdaBody examines one block-bodied lambda at a time. It reports
more than five direct statements or at least two local control constructs.
Nested lambdas and types contribute no controls to the enclosing lambda.
Fixtures cover the statement and control boundaries, a short mapper, a method
reference, and independent attribution of a complex child lambda.

On the same production sources, the candidate found 17 lambdas within 14
methods. Twelve of those methods had no NCSS or Cognitive Complexity finding.
`RunConfiguration.prepare` and `HttpRecovery.responseHandler` illustrate the
additional callback-level review signal. The `UserDrive.launch` callbacks and
`HttpExchange` listeners include structure required by their callback
contracts and need contextual review. Both pilots share one optional PMD
compilation and loading path. Three paired warm-daemon runs took 1.94/1.90 s,
1.89/1.88 s, and 1.86/1.88 s for the dense and combined profiles. The measured
difference stays within the observed variation of those local runs.
