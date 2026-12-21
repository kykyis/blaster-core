import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import io.blaster.api.context.UserContext;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult;
import io.blaster.api.state.SharedState;
import io.blaster.api.state.StateType;
import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.PoolRequirement;
import io.blaster.cli.Launcher;
import io.blaster.config.ScenarioRegistry;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.ScenarioPlan;

import static io.blaster.api.action.Action.action;

public final class SharedStateApplication {
    private static final DataSchema ORDERS = new DataSchema(List.of(
            new DataSchema.Column("id", DataType.LONG), new DataSchema.Column("sku", DataType.STRING)));
    private static final StateType<DataRow> ROW = StateType.of(DataRow.class);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(4);

    public static void main(String[] args) {
        System.exit(new Launcher(registry(System.out), new Bootstrap()).execute(args, System.out, System.err));
    }

    private static ScenarioRegistry registry(PrintStream out) {
        var producer = new ScenarioPlan("produce", context -> action("enqueueOrder", user -> enqueueOrder(user, out)),
                new Lifecycle<>(scope -> {
                }, (scope, result) -> out.println("PRODUCER_TEARDOWN")), Lifecycle.none());

        var consumer = new ScenarioPlan("consume", context -> action("processOrder", user -> {
            Thread.sleep(POLL_INTERVAL);

            var item = user.vars().instance().queue("orders", ROW, 2).poll();
            if (item.present()) {
                out.println("CONSUMED " + item.value().getLong("id"));
            }
            return null;
        }), new Lifecycle<>(scope -> {
        }, (scope, result) -> out.println("CONSUMER_TEARDOWN")), Lifecycle.none());

        return ScenarioRegistry.registered(Map.of("produce", List.of(new PoolRequirement("orders", ORDERS))), List.of(),
                new ScenarioRegistry.Registration(producer, List.of()),
                new ScenarioRegistry.Registration(consumer, List.of()));
    }

    private static Void enqueueOrder(UserContext user, PrintStream out) throws Exception {
        Thread.sleep(POLL_INTERVAL);

        var local = user.vars().local();
        if (local.get("exhausted", Boolean.class).present()) {
            return null;
        }

        var queue = user.vars().instance().queue("orders", ROW, 2);
        var item = local.get("pending", DataRow.class).value();
        if (item == null) {
            var result = user.pool("orders").next();
            if (result instanceof PoolResult.Unavailable failure
                    && (failure.reason() == PoolResult.Reason.EXHAUSTED
                            || failure.reason() == PoolResult.Reason.EMPTY)) {
                local.put("exhausted", Boolean.class, true);
                out.println("SOURCE_EXHAUSTED");
                return null;
            }
            item = result.orThrow();
        }

        if (queue.offer(item) == SharedState.Offer.ACCEPTED) {
            local.remove("pending");
            out.println("PRODUCED " + item.getLong("id"));
        } else {
            local.put("pending", DataRow.class, item);
        }
        return null;
    }
}
