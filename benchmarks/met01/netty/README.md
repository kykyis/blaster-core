# MET01 Netty probes

Use JDK 25 and the checked-in Gradle Wrapper from the repository root.

```sh
benchmarks/met01/netty/run.sh /private/tmp/blaster-netty-run
```

Choose a fresh output directory for each run. The script resolves the runtime
classpath through Gradle, compiles the probes, runs the boundary checks and
records the event-loop experiment with JFR's profile settings. Set
`BLASTER_NETTY_CLASSPATH` to an explicitly prepared classpath to test a
controlled revision or overlay. The classpath is saved with the results.
The optional second argument `smoke` runs one trial per cell instead of five.
Use `cancel` or `cancel-smoke` as the second argument to run the separate
cancellation experiment, with five or one trial per cell respectively.
Cancellation results are written to `cancel-event-loop.csv` and
`cancel-event-loop.jfr`.

The boundary probe blocks the admitted-write callback, then advances the
controlled clock to one nanosecond before, exactly at, or one nanosecond after
the deadline, or requests cancellation. It verifies that the server received
one request and that the exchange reports success, timeout, or cancellation
as appropriate. This exercises the boundary after admission.

The event-loop probe uses four loopback origins with one or four Netty event
loops. It alternates observer OFF and ON order between trials. Forced trials
hold the run-control monitor while the first write calls the observer, then
release the monitor after approximately 30 ms. Natural trials run four
concurrent observer workers without an imposed monitor hold. OFF workers use
the no-op observer. Each trial reports callback elapsed time, event-loop
control-task delay, scheduled timer lateness, mean neighboring exchange
latency, and the number of neighbors sharing the first loop. Times are in
nanoseconds. Each request must complete successfully and the first request
must have exactly one admitted attempt.

The cancellation experiment waits for the first admitted-write callback,
starts three neighboring exchanges, and requests cancellation. The first
server withholds its response. Forced trials hold the observer's monitor
during the real admitted-write callback.
The probe checks for a CANCELLED result, one admitted attempt on the first
exchange, and four requests received across the origins. Cancellation time runs from the
cancel command to result publication. The remaining timing columns have the
same meaning as in the success experiment.

These are isolated diagnostic workloads. Forced contention demonstrates the
possible propagation mechanism. Natural contention depends on host scheduling
and the synthetic observer workload. Neither establishes production traffic
latency or a general throughput budget. JFR's profile thresholds can omit
short monitor waits. Keep the CSV, JFR, boundary output, stderr, classpath and
Gradle log together when interpreting a run.

Use `python3 -B benchmarks/met01/netty/report.py OUTPUT_DIRECTORY` to print
per-cell medians and ranges and extract long monitor events with their stacks
to `monitor-events.json`. The JDK's `jfr` executable must be on PATH.
