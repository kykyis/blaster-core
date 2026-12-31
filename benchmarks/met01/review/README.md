# MET-01 evidence review

## HTTP p99 remains unexplained

**+6.87% is an observed, order-sensitive signal.** The A/A control moved
+4.28%. The adjusted success estimate was +1.12% in ABBA and +12.94% in
BAAB. A positive result after dropping any one group cannot rule out time,
order or shared host load. Other probes ran in some early cooling windows.
Eight correlated groups provide no reliable causal attribution or proof of
regression. The screening heuristic only selected a follow-up. The cause
remains open, including the contribution of PSP-04d.

| Series and metric | A/A | A/B | Adjusted | ABBA | BAAB | Omit one group |
|---|---:|---:|---:|---:|---:|---:|
| v9 success | +4.28% | +11.44% | +6.87% | +1.12% | +12.94% | +4.14 to +9.03% |
| v9 cancellation | +7.92% | +10.50% | +2.39% | −0.01% | +4.86% | −3.24 to +5.39% |
| PSP success | −4.85% | +12.84% | +18.59% | +56.33% | −10.04% | +10.45 to +27.32% |
| PSP cancellation | −6.99% | +17.88% | +26.74% | +79.32% | −10.42% | +14.58 to +41.22% |

For attribution, repeat on an isolated host in independent sessions with
more randomized, counterbalanced blocks, matched A/A controls and uncertainty
intervals at the block level. Preserve both orders and time trends. The
[proposed single-write study](single-write.md) addresses a separate question.

## Offline review

Run from the repository root with Python 3.9+ and full Git history.

```sh
python3 -B benchmarks/met01/review/replay.py
python3 -B benchmarks/met01/review/verify.py
python3 -B benchmarks/met01/http/test_series.py
```

The two HTTP CSVs contain the 4,950th sorted timing from each 5,000-pair
fork for each metric in nanoseconds. Replay checks fork order and computes
the geometric mean of within-group ratios of A/B to A/A, using arithmetic
position means within each block. It uses no driver code. The Runner CSV
covers 115 JVMs including five pilots. For the unpaced, unprofiled 64-VU
case, the two observer losses are 24.97% and 26.49%. Historical pairs at
64–256 VU give 10.61–18.10% and about 32 extra B/action. The harnesses
have different overheads. One Runner host sample failed.

The local archive is `../blaster-results/04_Protocols-MET01-607873164b456361b64a664ac27e54ff87cba119`.
Set ARCHIVE to this directory. The original 1,434-file manifest has SHA-256
`03e6adb3b985b11c06ca6fb62bdbf338803563a02452ba96d9152427e2fa7c26`.
Raw paths, logs and recordings stay local. Reviewers without that archive
can reproduce the summary arithmetic only. Independent raw-data review
remains pending until the reviewer has access.

```sh
python3 -B benchmarks/met01/review/verify.py --archive "$ARCHIVE"
python3 -B benchmarks/met01/http/series.py --verify --output "$ARCHIVE/http/v9-series"
python3 -B benchmarks/met01/http/series.py --verify --output "$ARCHIVE/http/psp-series"
python3 -B "$ARCHIVE/review/provenance/verify.py" --repo . --archive "$ARCHIVE"
```

## Source correspondence

[Source pins](sources.json) identify Git blobs and archived inputs by SHA-256.
A candidate source hash alone cannot identify code loaded by a past JVM.

- The six recorded matrix harness hashes match `33b03c5549dd4c12cae8a1ac377a2f4c19dc85d9`.
  The recorded checkout had edits. Reapplying the normalized overlay to
  `607873164b456361b64a664ac27e54ff87cba119` reproduced all four generated files.
- v9 compared `52ea542d00d13c7eec119c3b5ba426aa4ea54a5f` with
  `2d89637b243cd46af5b85c88e10465b4eb8edec3` (same tree as the base).
  PSP compared `e17d3c6dfcd371076846a456c89292c8e69b29f4` with
  `48019e49b21d21bdc11ec5bc91740303328009b8`. All 128 commands, journals
  and 640,000 measured pairs were checked. Four rebuilds of HttpProbe
  matched archived class bytes. All recorded classpath hashes matched,
  including 15 relocated JARs per v9 arm. The driver pin identifies the
  archived format. No launch-time driver digest was recorded.
- Retained historical and cancellation probe classes match their pre-refactor
  sources. Reported Netty success and cancellation use the verified and cancel
  directories matching `b74ed9f`. Exclude the overwritten full run and an
  unrelated top-level Netty class with unresolved source identity.
- The memory controls match `af8365b`. The original main memory class has a
  different fill signature and its exact source remains unknown. Treat the
  old 36-case series as historical. Six targeted fresh JVMs at
  `55f2e410fde5069151fb2c809f5fea0f63b5859e` with four scenarios, 256 names,
  hot traffic and 1 GiB heap yielded the following post-GC deltas. The probe
  SHA-256 is `d97d69369d66f98abdd648e79844cd5daaa24de517b5687e1a020d90715f2459`.
  Commands and evidence are under `review/memory` in the archive.

| Fill | Success MiB | Error MiB | Cancellation MiB | Median MiB |
|---|---:|---:|---:|---:|
| All keys | 171.068 | 171.236 | 171.213 | 171.213 |
| One active key | 0.668 | 0.696 | 0.696 | 0.696 |

## Cancellation replay

[Replay instructions](../cancel/README.md) cover the standalone regression
tests and ten original JFRs. Each cell gives immediate / late callback peaks.
The helper and unnamed-thread peaks coincided in these recordings. The old
and corrected analyzers agreed on every peak, count and phase timestamp.
The synthetic crossing-boundary test exercises a case these recordings miss.

| VU | Signal helpers | All unnamed | Interrupt calls |
|---:|---:|---:|---:|
| 1 | 1 / 1 | 1 / 1 | 1 / 1 |
| 8 | 4 / 6 | 4 / 6 | 2 / 5 |
| 64 | 6 / 9 | 6 / 9 | 5 / 8 |
| 256 | 10 / 8 | 10 / 8 | 6 / 6 |
| 1024 | 10 / 11 | 10 / 11 | 7 / 7 |
