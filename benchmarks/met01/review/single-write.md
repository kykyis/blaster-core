# Proposed experiment on global and scenario recording

**Decision pending.** Determine whether removing the second protocol update
saves enough CPU and allocation to justify work at snapshot time. No runtime
change or experiment is included here.

## Compare one change

Pin a clean target commit and tree, diagnostic harness and patch digests,
JDK 25 build, dependencies, heap and GC. Build both arms from this target.
A uses the stock global plus scenario update. B records each observation
once in its owning scenario, with a separate bucket for unscoped work.
At a common snapshot boundary, combine counters and compatible histogram
bins by protocol and operation before computing global quantiles. Preserve
scenario rows and merge the unscoped bucket once. Keep admission, locking,
sampling, clocks, history, cleanup and HTTP publication identical. Exclude
sharding, new exporters and changes to the public API.

## Correctness before timing

1. Replay a deterministic event log through both arms and a separate oracle.
   Compare exact attempts, successes, errors, cancellations, unfinished work,
   missing latency samples, histogram counts, bins and published percentiles.
   Include empty scopes, overlapping names, skew and unscoped observations.
2. Hold a writer across the snapshot boundary with a latch. Exercise events
   before, at and after stop, including delayed delivery, late completion and
   cleanup. Compare full and partial snapshots with the same event-time cut.
   Repeat reads must preserve identity and contents without double counting.
3. Reject mismatches, deadlock, lost samples, invalid exits or unequal inputs.
   Keep the failing artifacts. Fix the issue and repeat the affected pair.

## Measurement and decision

- Pilot on an isolated host with A/A controls. Use the pilot variance and an
  owner-agreed minimum useful effect to fix an independent block count before
  evaluation. Reserve separate sessions for replication. Save the random seed,
  actual order and host load. Randomize balanced ABBA and BAAB blocks and the
  order of matched A/A and A/B blocks. Use equal fresh JVM counts, warmup,
  duration, pacing and cooldown. Keep every fork and separate profiling runs.
- Start at 64 and 256 VU, one hot key, one and four scenarios. Compare
  unpaced capacity and a shared sustainable offered rate. Add the 256-key
  skewed and uniform memory cases, mixed outcomes and a 1,024-VU stop probe.
  Expand only to investigate a specific interaction.
- Primary measures are CPU per completed action and throughput. Record first
  write and warmed B/action, GC, retained heap, live merge buffers, lock wait
  and hold, admission p99, freeze time, publication and cleanup. Separate
  recording savings from merge costs. Check the end-to-end loopback tails
  with the same host isolation and randomized controls if advancing the idea.
- Report paired changes per case, both orders, A/A drift and 95% intervals
  by resampling independent blocks within order, keeping matched controls
  together. Avoid treating requests as independent replicates. Preserve raw
  data, hashes and commands outside the checkout. Hold for order reversals,
  insufficient precision, or failure of any agreed memory or latency budget.
  Advance only after correctness, replicated benefit and owner review of
  snapshot costs. The earlier HTTP signal has no established causal link.
