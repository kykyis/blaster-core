# Metrics scalability experiments

Use JDK 25 via `JAVA_HOME` and Python 3.9 or later. Set `OUT` to a new absolute results directory and create it before running these commands. Run the measurement series sequentially on an idle host. Store raw results outside the checkout. The matrix collects native host counters on macOS and Linux. The mass cancellation RSS probe uses macOS.

## Runner

```sh
./gradlew :blaster-core:metricsDiagnosticSmoke
python3 -B benchmarks/test_metrics_matrix.py
python3 -B benchmarks/metrics_matrix.py --output "$OUT/matrix" --keys 1 --scenarios 1
```

The smoke checks independent outcomes with success and error traffic and exercises a low rate with 1,024 VU. The full command calibrates 1, 8, 64, 256 and 1,024 VU in separate JVMs. It tests a common offered rate, sweeps rates at 64 VU and measures unlimited execution at every level. The driver records the selected rates, achieved counts, late and skipped work, per-fork commands, process samples, JFR configuration and recordings. Heap and GC information is available in the raw JVM summaries. Run the separate cardinality experiment for memory retention.

A runs the controlled body on virtual threads. B and C run a measured HTTP action with one synthetic attempt, standard Runner coordination, result counters and bounded history. C records global and per-scenario protocol rows. B uses the no-op protocol observer. The diagnostic source set compiles an overlay with the admission and latency probes. Its classes take precedence only on the diagnostic classpath. Review the checked patch when rebasing to a different runtime revision.

Action and admission percentiles come from per-thread bounded histograms. They have finite bucket width. A has no Runner admission. The execution window includes startup and cleanup in the fork-level throughput. The historical comparison has its own documented denominator. For a cost estimate, compare B and C in matching plain forks. In paced cases both can meet the target while consuming different CPU time per action. Compare matched profiled and plain forks to assess recording overhead.

## Other experiments

| Experiment | Measurements |
|---|---|
| [Historical observer comparison](historical/README.md) | Unpaced action throughput, allocation, CPU and count correctness on a stock checkout and an observer-only overlay |
| [Monitor body timing](hold/README.md) | Sampled elapsed time inside the monitor and independent JFR controls |
| [Memory and cardinality](memory/README.md) | First and warmed writes, populated row retention and snapshot costs |
| [Mass cancellation](cancel/README.md) | Reservation, delivery, publication, VU exit, late callbacks and cleanup |
| [Netty event loops](netty/README.md) | Loopback deadline and cancellation barriers, neighboring origins, timers and control tasks |
| [Concurrent HTTP p99](http/README.md) | Counterbalanced revision comparison and matched A/A control |

For the historical and cancellation probes, build the selected revision and obtain its **stock** runtime classpath. The HTTP comparison uses the classpaths of two independent revision builds. The Netty script resolves the current Core and Netty classpath. Run Netty measurements after the Runner series.

To prepare a fresh stock checkout for the historical and cancellation probes, run the following from the diagnostic repository. Choose a trusted revision and a new path for `BASE`. The commands use the selected checkout's own Wrapper and build files.

```sh
export PATH="$JAVA_HOME/bin:$PATH"
BASE="$OUT/stock"
mkdir "$BASE"
git archive 607873164b456361b64a664ac27e54ff87cba119 | tar -xf - -C "$BASE"
"$BASE/gradlew" -p "$BASE" -I "$PWD/benchmarks/met01/stock.gradle" -q \
  :blaster-core:met01StockClasspath > "$BASE/classpath.txt"
CORE_CP=$(cat "$BASE/classpath.txt")
benchmarks/met01/historical/run.sh "$BASE" "$OUT/historical"
bash benchmarks/met01/cancel/run.sh "$BASE" "$CORE_CP" "$OUT/cancel"
```

## Review and next experiment

The [evidence review](review/README.md) includes offline replay, source pins,
limitations and cancellation peaks. The [single-write experiment](review/single-write.md)
is a proposal awaiting a decision.
