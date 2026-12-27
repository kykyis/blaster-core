# Performance Verification Policy

## When evidence is mandatory

Before merging a performance-sensitive change, compare Before and After on the same machine. The author records the decision in the existing PR verification table or, for an authorized direct update, in the change record. The reviewer checks scope and evidence. A refactoring can change costs even when all functional tests pass.

Require comparison for changes that can affect work per action, request, event, virtual user or sample. This includes scheduling, queues, deadlines and cancellation, shared state and synchronization, execution and result publication, metrics, protocol clients, pooling, encoding, buffers, data lookup, allocation and logging on these paths. Include runtime dependencies, JVM options and generated code when they can affect those costs. Consider startup and shutdown when the change affects a stated lifecycle budget.

Documentation, isolated test changes, formatting and build-only maintenance with no runtime effect can be recorded as **out of scope** with a reason. A path filter alone cannot decide this. If uncertain, measure or obtain an explicit scope decision before merge. Changing the benchmark itself requires a control comparison on unchanged product code.

## Choose a representative measurement

Name the affected operation, expected direction, workload and primary metric before measuring. Identify secondary costs that could move in the opposite direction. Use the existing [action execution profile](../README.md#measure-action-execution-locally) when the changed code runs in that workload. Run both observers and retain all three passes.

```sh
./gradlew :benchmarks:jmhSmoke
./gradlew :benchmarks:jmh
```

Run these commands in **each** clean checkout. Smoke validates discovery only. The measured action uses one thread without network traffic. It cannot establish transport performance, tail latency, saturation or contention under load. For those changes, agree on a focused benchmark or controlled loopback scenario that actually exercises the change. Record concurrency, payload, load model, duration, failures and relevant percentiles. Keep an uncovered path **inconclusive** until representative evidence exists.

## Compare two local revisions

From the repository root, use Python 3.9 or later, Git, and JDK 25 via `JAVA_HOME`.
Choose two **trusted** local commits. Each checkout executes its own Wrapper and build scripts
with your account permissions. Commit your changes first. Uncommitted edits are not measured.

```sh
python3 -B benchmarks/compare.py main HEAD ../blaster-results
```

For A/A, supply the same revision twice. For an order check, append `--reverse` to run After
first while preserving the original labels and delta signs.

```sh
python3 -B benchmarks/compare.py HEAD HEAD ../blaster-results
python3 -B benchmarks/compare.py main HEAD ../blaster-results --reverse
```

The command creates a unique results directory outside the checkout. It resolves commit and
tree IDs, compares the benchmark source and Gradle profile files, then runs the existing smoke
and full tasks sequentially in two detached worktrees. It rejects different harnesses, root
build scripts, Gradle settings, properties, Wrapper or `gradle/` contents. For an intentional
change to these inputs, follow the manual procedure below and document the differences.
The tool cannot detect changes in background activity or all machine settings. Record power,
load and any relevant local differences alongside the report.

Allow about seven minutes per pair on a typical development machine. Keep the printed directory.
It contains `run.json`, commands and logs, smoke and three measured JSON files for each side,
`checksums.json`, `comparison.json` with fork means, and `comparison.md`. A failed run preserves
available evidence and records the error in `failure.json`. If archiving fails, the command prints
the worktree to recover before cleanup. Treat logs and host paths as local data.

To verify checksums and recalculate the Markdown without another build, pass the printed directory.
Run the offline fixtures separately.

```sh
python3 -B benchmarks/jmh_report.py "$RESULTS_DIRECTORY"
python3 -B benchmarks/test_compare.py
```

Positive time and throughput percentages both mean slower execution. Memory metrics show absolute
differences, including for a zero baseline. A valid measurement exits successfully regardless of
the delta. One A/A pair illustrates run-to-run variation and cannot establish a stable noise floor.
JMH remains independent of CI and ordinary Gradle verification.

## Reproduce the comparison

1. Use the current target revision as Before and the proposed change on that revision as After. Record both full commit IDs and tree IDs. Use clean worktrees, the same harness, inputs, observer settings, fork counts, warmup and measurement settings. If a harness must be backported, record its patch hash and apply it identically. Remeasure after relevant code, dependency or base changes. For an evidence-only revision document why measured inputs are identical.
2. Keep the host, OS, CPU architecture, power mode, background load, JDK vendor and build, heap, GC, JVM flags and Gradle environment stable. Record intentional differences under test. Avoid concurrent builds, thermal throttling and shared hosted runners for decisions.
3. Run Before then After. Repeat in reverse order when results look worse, disagree across metrics, fall near a decision boundary or support a performance claim. Preserve all series including outliers. Compare matching cases only. Investigate order effects before drawing conclusions.
4. Verify successful exits, expected cases, sample counts, units, finite scores and functional results. A timeout, missing observer, invalid data or failed correctness check prevents a pass. Diagnose and repeat the affected pair. Never substitute old baseline results or a smoke run.

## Interpret results

Report each case separately. Express a slowdown as `100 × (after / before − 1)` for time and `100 × (1 − after / before)` for throughput. For allocations report `after − before` in B/op, with percent only for a meaningful nonzero baseline. Use absolute differences for zero or near-zero baselines. MB/s depends on throughput. Compare B/op before attributing allocation changes to code.

Show scores, units, JMH errors and variation across independent forks and runs. Iterations in one fork are correlated. Overlap of score intervals alone proves neither equivalence nor regression. Use any agreed workload budget and the measured noise on that host. There is no universal hard percentage or hosted-runner gate. Without a calibrated budget, require a reasoned human assessment of materiality and repeatability. Escalate unresolved or repeatable adverse changes.

| Outcome | Merge decision |
| --- | --- |
| Out of scope | Reviewer confirms why runtime behavior and costs are unaffected. |
| Verified | Complete, comparable evidence supports the agreed budget or the reviewer documents why no material degradation was found. |
| Inconclusive | Hold for missing evidence, unstable measurements or an unsuitable workload. |
| Regression | Hold for a fix and repeat, or explicit owner acceptance of the measured cost. |
| Accepted degradation | Keep the adverse result visible. Record owner, date, exact revisions, rationale, benefit, alternatives, affected budget, follow-up owner and review trigger. |

An accepted degradation applies only to the reviewed change. It does not change the baseline or approve future regressions. Missing evidence cannot be waived as a pass.

## Evidence to retain

Use a unique directory outside disposable build outputs. Keep the raw JSON with fork samples, complete logs, commands, environment, workload definition, UTC timestamps and checksums for both sides. Retain the evidence through review and make it accessible to the reviewer. Do not upload Actions artifacts or commit machine-local logs. Remove credentials and sensitive host details from shared summaries.

| Before SHA | After SHA | Case / observer | Metric and unit | Before ± error | After ± error | Delta | Repeat / noise | Budget | Decision | Evidence reference |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| … | … | … | … | … | … | … | … | … | … | … |

Link the summary and any owner decision in the change record. This is a manual review requirement. Ordinary builds and CI do not run the full benchmark or enforce a numerical threshold.
