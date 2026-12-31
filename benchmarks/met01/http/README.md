# HTTP tail latency comparison

This local experiment compares stock Runner and Netty HTTP transport on two
revisions. Eight virtual users each run a successful request followed by a
cancelled request. A loopback server acknowledges each cancellation before
the client starts timing cancel-to-result. Success timing covers exchange
submission to result. The server closes successful connections and verifies
that cancellation closes the peer. The expected cancellation is a successful
probe action. The server maintains independent per-user request counts.

Each JVM warms 38 pairs per user and measures 625 pairs per user. Each of eight
groups contains an A/A block and an A/B block. A/A uses the before revision
throughout. A/B uses the after revision for B positions. Positions alternate
ABBA and BAAB, and block order is balanced. The driver waits 31 seconds between
JVMs. No measured sample is discarded. The report uses the nearest-rank p99
per JVM, averages the two JVM p99 values per position, and normalizes each
A/B ratio by its group's A/A ratio. It reports geometric means, median,
order-specific results and the range after omitting each group in turn.
Groups and samples are correlated, so these results do not establish equivalence.

## Run

Use JDK 25 via JAVA_HOME, Python 3, Git and the Gradle dependency cache.
Run from the repository root on an otherwise idle machine. Use unique output
directories outside the checkout. The build helper archives each trusted
revision and builds it offline with its own wrapper. It records commit and
tree IDs, build logs and runtime classpaths.

```sh
EVIDENCE=/private/tmp/blaster-met01-evidence/http
bash benchmarks/met01/http/build-revision.sh 52ea542 "$EVIDENCE/v9-before"
bash benchmarks/met01/http/build-revision.sh 2d89637 "$EVIDENCE/v9-after"
python3 -B benchmarks/met01/http/series.py \
  --before "$EVIDENCE/v9-before" --after "$EVIDENCE/v9-after" \
  --output "$EVIDENCE/v9-series"
python3 -B benchmarks/met01/http/series.py --verify --output "$EVIDENCE/v9-series"
```

Build and run only after other performance experiments finish. The full
series takes at least 33 minutes of cooling plus execution time. Keep the
output directory through review. It contains raw CSVs, server journals,
commands, logs, GC logs, classpath hashes, revision information and checksums.
The verifier checks all samples, server counts and checksums and recalculates
the report. Raw evidence contains local paths and should remain local.

The tree of 2d89637 matches 6078731. If the adjusted signal remains adverse
in both orders and after every single-group omission, isolate the change
using the same procedure with e17d3c6 and 48019e4 in separate new directories.
Investigate and report any adverse or inconclusive result under the
performance verification policy. Do not treat this experiment as a test
of the fallback publication path.

## Interpretation

The legacy JSON key `stable_adverse` records a follow-up heuristic only.
Eight correlated groups provide limited information about changes over time.
Positive estimates after omitting one group cannot exclude order or host effects.
The flag supplies neither a confidence interval nor a significance or causality
test. It makes no merge decision under the [performance policy](../../../docs/PERFORMANCE_VERIFICATION.md).
The verifier accepts the original paired report and signal format and prints
the same warning for old and new results. Use the exact probe source recorded
by the series. See the [replay and findings](../review/README.md).
