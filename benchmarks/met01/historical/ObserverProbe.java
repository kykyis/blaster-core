import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.LatencySummary;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

public class ObserverProbe {
    private static final com.sun.management.ThreadMXBean MEMORY =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final com.sun.management.OperatingSystemMXBean OS =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private static final List<java.lang.management.GarbageCollectorMXBean> COLLECTORS =
            ManagementFactory.getGarbageCollectorMXBeans();

    private static long gc(boolean time) {
        long count = 0;
        for (var collector : COLLECTORS) {
            count += time ? collector.getCollectionTime() : collector.getCollectionCount();
        }
        return count;
    }

    private static long micros(LatencySummary.Percentile percentile) {
        return ((LatencySummary.Value) percentile).micros();
    }

    private static void run(int vu, int millis, String phase, boolean enabled) throws Exception {
        // Each virtual user owns its counter. The queue is touched only at initialization.
        var counters = new ConcurrentLinkedQueue<long[]>();
        var local = ThreadLocal.withInitial(() -> {
            var counter = new long[1];
            counters.add(counter);
            return counter;
        });
        var action = Action.measuredProtocolAction("http", "get", (user, invocation) -> {
            local.get()[0]++;
            invocation.attempt().run();
            return ActionOutcome.success(true);
        });
        var scenario = new ScenarioPlan("orders", user -> action);
        var profile = new ClosedProfile(vu, vu, Duration.ofMillis(millis));
        var plan = RunPlan.scheduled(List.of(scenario), List.of(ScenarioSchedule.closed("orders", profile)), vu);
        var runner = new Runner();

        long count = gc(false), pause = gc(true), allocated = MEMORY.getTotalThreadAllocatedBytes();
        long cpu = OS.getProcessCpuTime(), start = System.nanoTime();
        var handle = runner.start(plan);
        var result = handle.outcome().toCompletableFuture().get(30, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - start;
        handle.cleanup().toCompletableFuture().get(10, TimeUnit.SECONDS);
        long used = OS.getProcessCpuTime() - cpu, bytes = MEMORY.getTotalThreadAllocatedBytes() - allocated;
        long collections = gc(false) - count, gcMillis = gc(true) - pause;

        long independent = counters.stream().mapToLong(counter -> counter[0]).sum();
        var total = result.httpMetrics().total();
        var scenarioTotal = result.scenarioMetrics().get("orders").http().total();
        if (result.status() != io.blaster.core.run.result.RunOutcome.Status.COMPLETED
                || result.failure() != null || !result.cleanupFailures().isEmpty()
                || independent <= 0 || result.actionCounts().succeeded() != independent
                || result.actionCounts().total() != independent || result.iterationCounts().succeeded() != independent
                || result.iterationCounts().total() != independent || !total.equals(scenarioTotal)
                || total.successes() != (enabled ? independent : 0)
                || total.started() != total.successes() || total.attempts() != total.successes()
                || total.errors() + total.cancelled() != 0 || total.latency().count() != total.successes()
                || total.latency().overflow() != 0 || used <= 0 || bytes <= 0) {
            throw new AssertionError(result.status() + " independent=" + independent + " " + total
                    + " actions=" + result.actionCounts() + " iterations=" + result.iterationCounts());
        }

        var latency = total.latency();
        System.out.println(phase + "," + vu + "," + independent + "," + elapsed + ","
                + independent * 1e9 / elapsed + "," + (enabled ? micros(latency.p50()) : 0) + ","
                + (enabled ? micros(latency.p95()) : 0) + "," + (enabled ? micros(latency.p99()) : 0)
                + "," + used + "," + bytes + "," + collections + "," + gcMillis);
    }

    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.parseBoolean(args[0]);
        for (int i = 1; i < args.length; i++) {
            int vu = Integer.parseInt(args[i]);
            run(vu, 2000, "warm", enabled);
            run(vu, 3000, "sample", enabled);
        }
    }
}
