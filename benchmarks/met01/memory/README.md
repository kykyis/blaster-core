# MET-01 memory probe

The standalone probe exercises the production `HttpMeasurements` path with a shared lock, one run aggregate and one or four scenario aggregates. It uses prebuilt names, HTTP attempts, and success, error or cancellation outcomes. It does not create per-user histograms.

Build the classes with JDK 25 and the checked-in wrapper, then run the probes in sequence. The output directories should be outside the checkout.

```sh
./gradlew :blaster-core:classes :blaster-api:classes
benchmarks/met01/memory/run.sh /private/tmp/blaster-met01-evidence/memory
benchmarks/met01/memory/run.sh /private/tmp/blaster-met01-evidence/memory/controls controls
python3 -B benchmarks/met01/memory/summarize.py \
  /private/tmp/blaster-met01-evidence/memory \
  /private/tmp/blaster-met01-evidence/memory/controls \
  --output /private/tmp/blaster-met01-evidence/memory/summary.json
```

The script uses HdrHistogram 2.2.2 from the Gradle cache. Each case is a separate JVM with a 1 GiB fixed heap. The main matrix fills every scenario and run key first, including the hot cases. The controls include one scenario and a lazy fill with 256 available names and only one used name. Uniform cycles through keys per scenario. Skew directs nine of every ten actions per scenario to key zero and cycles the remainder through the keys.

The first allocation measurement covers one action per scenario and filled key. The warm measurement covers 500,000 actions after fill, with a no-op observer control followed by the production observer. The current thread allocation counter reports bytes allocated, and elapsed time gives bytes per second. The no-op path can be optimized away. These single-thread probes do not establish end-to-end throughput or a stable performance delta.

Heap readings follow explicit GC requests and a 250 ms wait. The baseline includes the empty measurement objects and names. The filled reading includes live maps, rows and histograms. Cancellation initially creates no latency histograms, so a separate success fill populates them before the filled reading. Freeze clears the mutable rows and retains the snapshots in the measurement objects. The frozen reading includes those snapshots. The released reading drops the measurement objects and snapshots. GC and JVM housekeeping introduce noise in these differences. A 1 ms sampler estimates peak occupied heap during freeze, including garbage and unrelated JVM allocations. It can miss short peaks. The production implementation freezes once; it has no periodic rotation or publication queue. The freeze allocation counter includes snapshot construction and temporary histogram aggregation.

On the local JDK 25 run, the histogram footprint estimate was 139,776 bytes. Four scenarios with 256 populated keys retained about 171 MiB above baseline after fill, versus about 0.67 MiB for one key. One scenario with 256 keys retained about 68.5 MiB. The four-scenario lazy 256-name hot control retained about 0.67 MiB. These observations agree with one histogram per active scenario/key plus one per active run/key. Frozen four-scenario 256-key snapshots retained about 0.45–0.52 MiB above baseline. After release the residual was around 0.1 MiB or less. Consult the raw files for per-case allocation and occupancy values.

## Diagnostic source revision

The retained controls match the pre-refactor source. The main matrix class
differs from that source. Its exact revision remains unresolved. See the
[review and six targeted repeats](../review/README.md) for the comparison.
