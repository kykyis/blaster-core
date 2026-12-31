# MET-01 cancellation experiment

Run with JDK 25 on macOS. The probe uses macOS `getrusage` for the process
high-water RSS. It requires a built baseline checkout and its runtime classpath.

```sh
bash benchmarks/met01/cancel/run.sh "$BASELINE" "$(cat "$CLASSPATH_FILE")" "$OUTPUT"
```

The script compiles an offline copy of two baseline runtime classes with JFR
markers and places those classes first on the classpath. The source checkout
remains unchanged. The source hashes and host details are saved in
`environment.txt`. The output contains one JFR recording and text summary per
point and mode. Each point runs in a fresh JVM with a 1 GiB maximum heap.

The controlled action waits for interruption. In the immediate mode it
propagates the interruption. In the late mode it remains blocked until the
partial outcome has been published and the probe releases it. The probe checks
that all callbacks ran, that the partial contains one unfinished operation per
user, and that the published outcome retains its identity and contents after
cleanup.

## Measurements

- `stopCallNs` measures the synchronous public stop call.
- `reserveBegin` and `reserveEnd` bracket signal reservation while holding
  the run lock. Lock acquisition time is outside this interval.
- `submitBegin` and `submitEnd` bracket the helper submission loop.
- `signalBegin` and `signalEnd` bracket the target's interrupt call on each
  helper. The summary records the first beginning and last ending. The callback
  timestamp is taken when the action catches interruption, so the two can
  occur in either order.
- `helperVirtualThreadPeak` is reconstructed from JFR virtual-thread start
  and end events for the thread IDs that executed a signal. `auxiliaryPeak`
  includes all unnamed virtual threads. Both count overlaps of complete
  lifetimes with the half-open interval from stop through, but excluding,
  cleanup. A helper already alive at stop counts. An end at the same instant
  as another start adds no overlap. Missing or duplicate lifetime events
  invalidate the analysis. A thread missing both events is invisible to JFR.
  `signalCallPeak` counts overlapping interrupt calls.
- `lastVuEndNs` uses the last JFR VU thread-end event. Publication, release
  and cleanup are observed by the calling thread. JFR phase times are relative
  to the stop marker, while the probe's nanosecond durations use
  `System.nanoTime` around the respective calls.
- Heap peak is sampled every 2 ms and can miss short spikes. RSS is the
  process high-water mark through the observation point, including JFR.
  Instrumentation adds work inside the lock and per signal. These measurements
  characterize the instrumented run and do not establish an uninstrumented
  latency bound.

## Diagnostic source revision

The ten recordings predate the readability refactor. The full-lifetime
analyzer preserved all ten sets of peaks and phase times. To exercise
boundary cases and replay the original recordings, set ARCHIVE to the
evidence directory and run from the project root.

```sh
classes=$(mktemp -d)
"$JAVA_HOME/bin/javac" -d "$classes" benchmarks/met01/cancel/CancelAnalyze*.java
"$JAVA_HOME/bin/java" -cp "$classes" CancelAnalyzeTest
for recording in "$ARCHIVE"/cancel-overlay/*.jfr; do
  echo "$recording"
  "$JAVA_HOME/bin/java" -cp "$classes" CancelAnalyze "$recording" || exit 1
done
```

See the [review table](../review/README.md) for the comparison.
