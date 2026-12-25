package io.blaster.core.internal.execution;

import java.util.Optional;
import java.util.UUID;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.check.CheckResult;
import io.blaster.api.context.UserContext;
import io.blaster.core.internal.measurement.HttpMeasurements;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

@State(Scope.Thread)
public class ActionExecutionBenchmark {
    private static final String NAME = "lookup";

    @Param({"none", "http"})
    public String observer;

    private HttpMeasurements measurements;
    private ActionExecutor executor;
    private UserContext user;
    private Action<Integer> action;
    private Integer[] statuses;
    private int index;
    private ActionResult<?> last;
    private long calls;
    private long results;
    private long failures;

    @Setup(Level.Iteration)
    public void prepare() {
        calls = 0;
        results = 0;
        failures = 0;
        last = null;

        user = new UserContext(new UUID(0, 1), "orders", 1);
        statuses = new Integer[]{200, 204};
        index = 0;
        action = Action.measuredProtocolAction("http", NAME, (context, invocation) -> {
            invocation.attempt().run();
            index ^= 1;
            return ActionOutcome.success(statuses[index]);
        }).check("status", status -> status == 200 || status == 204 ? CheckResult.pass() : CheckResult.fail());

        var lock = new Object();
        measurements = switch (observer) {
            case "none" -> null;
            case "http" -> new HttpMeasurements(lock);
            default -> throw new IllegalArgumentException("Unknown observer " + observer);
        };
        executor = new ActionExecutor(NanoClock.system(), lock, () -> null, this::record,
                measurements == null ? ActionObserver.NONE : measurements);

        // Prime the action and its metrics row before timing. Include this call in all counts.
        execute();
    }

    private void record(ActionResult<?> result) {
        last = result;
        results++;

        if (results != calls || !result.outcome().hasValue() || result.cancelled()) {
            failures++;
        }
    }

    @Benchmark
    public ActionResult<?> execute() {
        calls++;
        executor.execute(action, user);
        return last;
    }

    @TearDown(Level.Iteration)
    public void verify() {
        if (results != calls || failures != 0) {
            throw new IllegalStateException("Calls=" + calls + ", results=" + results + ", failures=" + failures);
        }

        if (measurements != null) {
            var row = measurements.freeze(Optional.empty()).actions().get(NAME);

            if (row == null || row.started() != calls || row.attempts() != calls || row.successes() != calls) {
                throw new IllegalStateException("Expected one HTTP start, attempt and success per call. Calls="
                        + calls + ", row=" + row);
            }
        }
    }
}
