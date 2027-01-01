# Single-write measurement experiment

This study tests whether writing once per protocol observation reduces CPU
per completed action and raises unpaced throughput enough to offset extra
work during snapshot publication. The minimum useful change is a 5% CPU
reduction or 5% throughput gain, reported separately. Both metrics determine
sample size. Neither threshold alone authorizes a product change.

The [candidate patch](candidate.patch) changes a diagnostic copy of
`HttpMeasurements` only. Both variants use the same RunControl, admission,
history, monitor, clocks and cancellation. The stock path updates two rows
for scoped actions. The candidate tracks the owning scenario on first use
and writes one row there. Unscoped work stays on the root. A common freeze
merges per-operation counters, reasons, missing samples, overflow and
compatible HdrHistogram bins before computing quantiles. The candidate holds
scenario rows until both consumers are done. It assumes each scenario belongs
to exactly one run, all rows share the run lock and no writer can enter
between the global and scenario cuts. The ordinary build excludes the patch.

## Reproduce

Use a clean checkout, JDK 25 via JAVA_HOME, Python 3.9+, Bash and an offline
Gradle cache. The existing cancellation RSS probe requires macOS. Set OUT
to a new absolute directory outside the checkout. Avoid other load on the
measurement host. Keep build files and classpaths unchanged across sessions.

```sh
mkdir "$OUT"
python3 -B -m unittest discover -s benchmarks/met02
bash benchmarks/met02/prepare.sh "$OUT/build"
python3 -B benchmarks/met02/test_origin.py "$OUT/build"
python3 -B benchmarks/met02/series.py "$OUT/build" "$OUT/pilot" \
  --case 64,4,0,success --blocks 4 --session pilot --seed 92026
python3 -B benchmarks/met02/analyze.py "$OUT/pilot/forks.jsonl" \
  --minimum-effect 0.05 > "$OUT/pilot.json"
bash benchmarks/met02/evaluate.sh "$OUT"
```

Preparation requires the full Git history back to product baseline
`5c2e80051d5419d30bc78d34a9c12e6e85fdfda9`. It rejects uncommitted changes
and committed differences outside `benchmarks/met02`. The output directory
must be outside the repository. Each compiled HttpMeasurements class gets
a SHA-256 file next to its class directory. In each JMH fork an internal
profiler checks the actual class origin and digest before warmup and logs
the PID, digest and path. The smoke regression checks both variants and
rejects a fallback to product classes and a mismatched digest. Evaluation
requires 19 origin records per variant including smoke.

Before starting a main session, evaluation verifies the pilot commands,
raw outputs and seeded schedule. It recomputes pilot.json and the balanced
session size, then checks the two main schedules and every saved analysis.
The published tables are independently checked against the committed
evidence. Fresh runs are not expected to reproduce historical timings.

Preparation checks deterministic outcomes, scope totals, bins and percentiles
against an independent ledger, including skew, shared names, unscoped work,
cancellations and missing samples. A latch holds a writer across freeze. A
manual timer delays delivery past the deadline. The Runner checks complete
and partial outcomes, cleanup, repeated reads and late work. The original Core
tests also run with candidate classes first on a separate test classpath.
Preparation writes a completion marker only after passing these checks.

## Interpretation

The primary case is one hot HTTP operation with four scenarios and 64 VU.
Each matched block includes a stock-only A/A control and A/B comparison.
Position labels follow ABBA or BAAB. The seeded schedule balances position
order and which arm runs first. Each fork uses 1 GiB G1, 1.5 s warmup, 2 s
measurement and a 0.5 s gap between processes. Each timing includes Runner
startup and completion. Profiling uses separate JVMs. The driver archives
the schedule, raw output, command, host load, timestamps and input hashes.

For each primary metric take the standard deviation of pilot block log
contrasts. Plan the larger sample size using a two-sided normal approximation
at 5% with 80% power, rounding up to a multiple of four for two balanced
sessions. The common log(1.05) magnitude is conservative for a 5% CPU drop.
Pilot blocks stay outside the evaluation. The sessions use separate seeds
and a 30 s pause on one machine. Inspect both sessions and both orders.
The 95% percentile bootstrap samples entire matched blocks within order
10,000 times. It cannot remove host drift or prove independent sessions.

The secondary sweep compares 64 and 256 VU, one and four scenarios, unpaced
and at a common 50,000 actions/s, plus mixed outcomes. Two blocks per
secondary case show order sensitivity only. Check offered, skipped and late
counts before interpreting paced results. A positive change means a higher
value. Throughput and CPU use log ratios adjusted for A/A. Allocation, GC,
admission p99 and freeze use differences adjusted for the same control.

Separate [memory probes](memory/README.md) measure allocation, sampled peak
and retention. Stop trials use 1,024 VU with immediate and late callbacks.
Both use opposite arm orders. JFR separates monitor waits of at least 100 µs
from sampled inclusive hold durations. A long nested freeze also contributes
to its caller. The standard three-pass action profile covers unscoped and
disabled observers only. It cannot measure contention between scenarios.

Hold on inconsistent direction, insufficient precision, or unacceptable
freeze or memory cost. A favorable result still requires isolated HTTP tail
measurements and owner review before adoption. The prior MET-01 tail signal
remains unexplained.

See the [measured results and offline replay](review/README.md).
