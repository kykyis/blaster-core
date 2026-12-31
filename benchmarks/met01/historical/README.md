# Historical observer ablation

This experiment compares the stock historical runner (C) with a diagnostic overlay
that returns `ActionObserver.NONE` from `RunControl.actionObserver(String)` (B).
It leaves action and iteration bookkeeping and the rest of the runner intact.
The synthetic HTTP action invokes the attempt callback without network I/O.
Each virtual thread owns a counter; the probe sums these after cleanup and
checks the action and iteration totals against that independent count. Stock
HTTP totals must match the count; the overlay must report zero HTTP events.

Use JDK 25 and a built historical checkout with `classpath.txt` containing the
absolute runtime classpath. The baseline evidence directory used for this run
contains that file and the matching sources and compiled classes. Run:

```sh
benchmarks/met01/historical/run.sh /path/to/baseline /path/to/fresh/output
```

The script compiles the overlay and probe outside the checkout. It runs four
fresh JVMs in C/B/B/C order with 2 seconds of warmup and 3 seconds of measurement
per level, rotating 1, 64 and 256 users. JVM options are 1 GiB fixed heap and G1.
Each CSV row contains phase, VUs, independently counted actions, elapsed wall
nanoseconds, actions per wall second, HTTP p50/p95/p99 in microseconds, process
CPU nanoseconds, allocated bytes, GC count and GC milliseconds. HTTP percentiles
are zero in the overlay because HTTP measurements are disabled. Wall time covers
runner start through outcome; CPU and allocation also include cleanup.
