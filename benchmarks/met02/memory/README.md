# MET-02 memory comparison

This probe adapts the MET-01 memory workload. Both implementations use the
same source, JVM flags, action order, names, durations and outcome sequence.
Supply the complete classpath for each separately built implementation.
The probe uses one recording thread and a heap sampler during freeze. It is
not a contention or end-to-end throughput benchmark.

## Run one case

Set `JAVA_HOME` to JDK 25. Set `CLASSPATH_A` and `CLASSPATH_B` to the respective
core and API class directories or JARs plus the same HdrHistogram 2.2.2 JAR.
Run each command with the desired arm and retain the output outside the
checkout. The script compiles into a temporary directory and removes it on exit.

```sh
benchmarks/met02/memory/run.sh "$CLASSPATH_A" 4 256 skew SUCCESS full > "$EVIDENCE/A-s4-skew-success.txt"
benchmarks/met02/memory/run.sh "$CLASSPATH_B" 4 256 skew SUCCESS full > "$EVIDENCE/B-s4-skew-success.txt"
```

Arguments after the classpath are scenario count, key count, distribution,
outcome and fill mode. Use `hot`, `uniform` or `skew`, and `SUCCESS`,
`ERROR`, `CANCELLED` or `MIXED`. Use `full` to populate every scenario/key
or `lazy` to populate only key zero. The warm workload always uses the
specified distribution and key count. Skew directs nine of ten actions per
scenario to key zero and cycles the remainder across keys. Mixed uses one
cancelled and one error action per ten, with the rest successful.

## Reading the output

Each invocation uses a fresh JVM with a fixed 1 GiB heap and the JVM default
collector. A 100,000-action warmup precedes the retained-heap baseline.
`first_bytes` covers the first fill, including first row and histogram
allocation. Divide by the number of filled scenario/key pairs for bytes per
first action. Cancellation receives an additional success fill before the
filled-heap reading to expose histogram retention. Mixed outcomes can leave
some rows without a histogram until the warm workload.

The no-observer and observer loops each run 500,000 actions. Subtract
`off_bytes_per_action` from `on_bytes_per_action` for the incremental
allocation estimate. The no-op path may be optimized away. Timing and byte
rates are diagnostic and depend on JIT and host state.

Heap values follow explicit GC requests and a 250 ms wait. Subtract
`baseline_heap` from filled or frozen heap for approximate retained size.
The freeze interval includes the run snapshot followed by all scenario
snapshots. `freeze_allocated_bytes` is the recording thread's allocation
during that interval. `freeze_ns` includes snapshot construction and merge.
The 1 ms sampler reports occupied heap, including garbage and JVM activity.
`sampled_freeze_heap_growth` is the peak above the starting occupancy and
can miss short peaks. It cannot isolate exact live merge-buffer bytes.
Heap measurements are noisy and explicit GC is a request.

The probe checks aggregate counts and latency sample totals against the
scenario snapshots after freeze. Full histogram and event-boundary correctness
requires the separate deterministic replay. Preserve every fork and its
exit status. Record classpath artifact hashes, JDK, host load, command order
and timestamps with the evidence. Use the same case and flags in both arms.
