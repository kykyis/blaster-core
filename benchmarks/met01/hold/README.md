# Time inside the run state monitor

Use a stock checkout and its matching Core runtime classpath. Build the diagnostic overlay in a new directory. Put it first on the classpath for one independent recording. Run the same workload in two other JVMs, once with stock classes and JFR, and once with stock classes and recording disabled. Retain all three throughput series.

```sh
python3 -B benchmarks/met01/hold/profile.py . "$CORE_CP" "$OUT/overlay"
"$JAVA_HOME/bin/java" -Xms1g -Xmx1g -XX:+UseG1GC \
  "-XX:StartFlightRecording=filename=$OUT/hold.jfr,settings=profile" \
  -cp "$OUT/overlay:$PROBE_CP:$CORE_CP" "$PROBE_MAIN" "$@"
python3 -B benchmarks/met01/hold/summarize.py "$OUT/hold.jfr" > "$OUT/hold.csv"
```

Set `PROBE_CP` and `PROBE_MAIN` to a compiled workload and its main class. Pass its usual arguments. On Windows use the JVM classpath separator `;`. The archive contains the exact historical probe, build script, commands and its 2 s warmup / 3 s measurement results.

The overlay samples approximately one in 1,024 entries to each hot phase and all entries to freeze, report and stop. A JFR duration starts after entry inside the synchronized body and ends immediately before committing the event, still under the monitor. The duration excludes lock acquisition, the sampling decision, event allocation and commit overhead. It includes descheduling while inside the measured section. These are elapsed body times from an instrumented JVM. Recording and sampling can themselves change contention. The `actionRecord` duration includes nested `finish` and `report` includes `freeze`. Do not add these inclusive times. The CSV pools warmup and measurement across VU levels. Inspect the JFR time axis for individual events.
