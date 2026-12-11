# Local readability rule probes

Use JDK 25 and run the commands from the repository root.

```sh
./gradlew readabilityReport readabilityFixtureReport
python3 .github/scripts/probe-readability.py

./gradlew readabilityReport readabilityFixtureReport -PreadabilityPilot=dense
python3 .github/scripts/probe-readability.py --pilot dense
```

The default production report applies Cognitive Complexity 20 and method NCSS
40. The fixture checks that NCSS 39 passes, NCSS 40 reports, and a single
method can report both rules. The production XML and its completion metadata
are under `build/reports/readability/`. Use `readabilityCalibration` for the
separate test, standalone, and starter reports.

The optional DenseStatementBlock profile reports one finding per block with
more than eight consecutive direct statements. A blank physical line between
statements resets the run. Comments, multiline invocations, and text blocks
keep their source boundaries. The CRLF case is materialized by the fixture
task. The default CI invocation uses the standard production rules.

On the 195-file production scope, the pilot found 54 blocks across 28 files.
`DataPreflight.resolvePools` and `Runner.start` show places to examine phase
boundaries. `UserContext` initialization and compact `RunYaml` parsing show
why review context matters. On macOS ARM64 with Corretto 25.0.4, three paired
Gradle runs on the same warm daemon took 1.82/1.92 s, 1.79/1.95 s, and
1.78/1.88 s for the standard and dense profiles. These are local wall-clock
measurements covering Gradle and PMD.
