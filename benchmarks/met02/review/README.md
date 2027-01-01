# Single-write experiment results

**Keep the stock implementation.** On this host the candidate improved
unpaced throughput by an estimated 2.87% and reduced CPU per action by 2.18%.
Neither estimate reached the agreed 5% useful effect. Both intervals still
include a useful improvement, so the data cannot rule one out. The CPU
interval also includes a small increase. The candidate reduced retained
memory before freeze but moved substantial allocation and time into the
snapshot boundary. Product adoption remains inconclusive.

## Paired Runner comparison

The primary workload used 64 virtual users, four scenarios, one shared HTTP
operation and successful synthetic attempts. Each of 20 blocks used eight
fresh JVMs. The two ten-block sessions exclude all 32 pilot JVMs. Across
160 measured JVMs the harness verified 373,179,056 completed actions.

| Metric | Stock | Candidate | A/A drift | A/B change | Adjusted change | 95% block interval |
|---|---:|---:|---:|---:|---:|---:|
| Actions/s | 1,143,655 | 1,182,377 | +0.50% | +3.39% | +2.87% | +0.53 to +5.37% |
| CPU ns/action | 2,337.9 | 2,294.6 | +0.34% | −1.85% | −2.18% | −5.47 to +1.20% |
| B/action | 196.74 | 173.37 | −12.31 | −23.37 | −11.06 | −25.79 to +3.99 |
| Admission p99, µs | 163.8 | 147.6 | +55.5 | −16.2 | −71.8 | −433.7 to +293.0 |
| Snapshot construction, µs | 595.1 | 709.0 | −1.9 | +113.9 | +115.8 | +100.7 to +132.1 |

Stock and candidate columns describe A/B positions before adjustment. For
throughput and CPU, divide the geometric B/A ratio by the paired A/A ratio.
For other metrics subtract the A/A position difference. The admission metric
averages per-fork percentiles. It does not measure HTTP response latency.
The snapshot timer covers result construction before publication. Each
primary fork recorded one collection. Mean GC time in A/B was 1.00 ms for
stock and 0.925 ms for the candidate.

| Slice | Adjusted actions/s | Adjusted CPU/action |
|---|---:|---:|
| Session 1 | +1.53% | −0.20% |
| Session 2 | +4.24% | −4.12% |
| ABBA, both sessions | +2.25% | −2.36% |
| BAAB, both sessions | +3.50% | −2.00% |

In session 1 alone, throughput moved −1.50% in ABBA and +4.65% in BAAB,
while CPU moved +2.53% and −2.86%. Both pooled estimates have consistent
directions across orders, but the first session illustrates sensitivity to
order and time. The bootstrap resamples whole blocks within each order.
Two sessions on one macOS arm64 host cannot establish cross-host
repeatability. The one-minute load average at fork launch ranged from 3.30
to 5.26 on 11 logical CPUs. Host exclusivity was not independently verified.

## Secondary cases

Only two matched blocks per case were run. These estimates have one block
per order and are exploratory. Each case used a single operation key.

| VU | Scenarios | Workload | Adjusted actions/s | Adjusted CPU/action |
|---:|---:|---|---:|---:|
| 64 | 1 | Unpaced | +1.48% | +1.14% |
| 256 | 1 | Unpaced | −1.37% | +5.11% |
| 256 | 4 | Unpaced | +1.51% | −0.63% |
| 64 | 1 | 50k/s | +0.02% | +1.86% |
| 64 | 4 | 50k/s | <0.01% magnitude | +7.89% |
| 256 | 1 | 50k/s | −0.03% | −1.53% |
| 256 | 4 | 50k/s | +0.01% | +5.77% |
| 64 | 4 | Unpaced mixed outcomes | −4.82% | +2.51% |

All 6,400,000 paced actions completed. None were skipped and 12,587 were
late. At a fixed rate the throughput values mainly reflect the offered load.
Both four-scenario paced cases used more CPU in both orders. The mixed
case had +6.48% A/A throughput drift and reversed direction across orders.
These signals warrant caution. No isolated loopback follow-up was run
because the candidate did not meet the advancement criterion. No inference
about the earlier MET-01 HTTP p99 signal follows from these measurements.

## Memory and publication

The [memory cases](memory.csv) used four scenarios, 256 populated keys,
500,000 warmed actions, uniform and skewed traffic and two reversed pairs
per distribution. Ranges cover all four JVMs per arm.

| Metric | Stock | Candidate |
|---|---:|---:|
| First fill allocation, bytes | 179,274,248 | 143,418,072 |
| Retained after fill, MiB above baseline | 171.04–171.11 | 136.81–136.84 |
| Warm recording, B/action | 6.99–10.21 | 4.46–6.43 |
| Freeze allocation, bytes | 2,932,272 | 38,863,704 |
| Sampled heap growth during freeze, MiB | 3.0–3.5 | 40.0 |
| Freeze time, ms | 65.8–71.6 | 86.3–89.5 |

The initial saving of 35,856,176 allocated bytes is nearly offset by
35,931,432 extra bytes allocated at freeze. These two measures exclude
the warmed recording phase. Each scenario retains its histogram while
the candidate constructs combined rows. The 1 ms heap sampler can miss
short peaks and includes garbage. It cannot establish exact live buffer size
or a lower maximum heap requirement. Both arms returned to approximately
2.45 MB of occupied heap after freeze and collection.

All eight [1,024-user stop trials](stop.csv) recorded 1,024 callbacks,
signal completions and user exits. Immediate cancellation completed with
a full snapshot. Holding callbacks until publication produced a partial
snapshot that retained its identity and contents through cleanup.

| Interval, ms | Stock | Candidate |
|---|---:|---:|
| Immediate publication | 75.1–89.8 | 66.1–67.5 |
| Immediate cleanup | 92.7–108.7 | 84.6–85.1 |
| Partial publication | 216.3–216.9 | 215.5–221.7 |
| Late cleanup | 263.2–265.0 | 266.7–274.9 |

There were only two observations per mode and arm. The [stock](stock-locks.json)
and [candidate](candidate-locks.json) JFR profiles are separate instrumented
runs. Run admission had four observed monitor waits totaling 0.816 ms on
stock and two totaling 0.402 ms on the candidate. No HTTP-specific monitor
wait was identified above 100 µs. Sampled start, attempt and finish body
p99 values were 542, 375 and 375 ns on stock and 500, 250 and 333 ns on the
candidate. Warmup is included, nested durations overlap and the hot path
was sampled at 1 in 1,024 entries. This does not establish a contention gain.

## Reproduce the evidence

Use Python 3.9+ from the repository root. The JSONL files contain the
per-JVM inputs needed for analysis, stripped of host paths and timestamps.

```sh
python3 -B benchmarks/met02/published.py
python3 -B benchmarks/met02/analyze.py benchmarks/met02/review/pilot.jsonl --minimum-effect 0.05
python3 -B benchmarks/met02/analyze.py benchmarks/met02/review/primary.jsonl
python3 -B benchmarks/met02/analyze.py benchmarks/met02/review/secondary.jsonl
```

The first command checks all five measurement tables against the committed
JSONL and CSV files. The original archive predates per-fork JMH origin
checks. Its JMH results cannot establish the loaded class independently.
The corrected freeze and partial publication ranges use the original CSV
values. Raw measurements and the original archive are unchanged.

The [protocol](../README.md) defines the seed, intervals, case selection
and correctness checks. Pilot sizing gave 14 blocks for throughput and
20 for CPU per action. Primary sessions used seeds 62001 and 62002, the
secondary session 62003. All 320 Runner outputs matched the launch commands
and schedules. The analysis above reproduces the archived JSON reports.
With the local evidence directory set as OUT, run
`python3 -B benchmarks/met02/verify.py "$OUT"` to check the original outputs.

| Input | Revision or SHA-256 |
|---|---|
| Product baseline, both arms | `5c2e80051d5419d30bc78d34a9c12e6e85fdfda9` |
| Product tree | `dd76cb626791e1f4e71ce102f4850f8fc24b0c47` |
| Build and pilot harness | `93af74ed8ca5145f5bb7df9e5eeba4864792d016` |
| Evaluation scripts | `64b76a66ec7edc4e2b3b56596d9bce7892ec45ac` |
| Stock HttpMeasurements.java | `bf9a3655bceb7c707edfbe556d41058104ecfd6bfa6b4e13a507b0f076d07168` |
| Candidate patch | `2f975864350d60ef42545a05a2e5cde63415a8d1cd4100caea6001cd30fc72be` |
| Patched HttpMeasurements.java | `46dad0d34789f6255b7ec42e566928a40dd1050968c8f228d6d42591c04397f5` |

Both arms used Corretto 25.0.4, G1 and a fixed 1 GiB heap for Runner.
The treatment is confined to the diagnostic measurement class. The later
evaluation commit added orchestration and preserved measured code. Raw
commands, logs, class hashes, JFRs and JMH reports are retained locally under
`../blaster-results/MET02-single-write-5c2e800`. The unscoped JMH control
and CI evidence are reported separately in the pull request.
