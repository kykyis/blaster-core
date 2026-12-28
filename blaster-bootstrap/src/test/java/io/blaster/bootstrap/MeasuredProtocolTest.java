package io.blaster.bootstrap;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.failure.Failure;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.OperationKey;
import io.blaster.spi.ProviderCatalog;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class MeasuredProtocolTest {
    @Test
    void keepsEqualNamesSeparateAcrossProtocols() throws Exception {
        var provider = new ControlledProtocol(ControlledProtocol.Fault.NONE);
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var client = new ClientSpec<>("probe", provider.id(), provider.clientType(), 1);
        var http = Action.measuredProtocolAction("http", "lookup", (user, invocation) -> {
            invocation.attempt().run();
            return ActionOutcome.success("ok");
        });
        var lookup = Action.measuredProtocolAction(provider.id(), "lookup", (user, invocation) -> {
            var operation = user.client("probe", provider.clientType()).start(0);
            assertEquals(ControlledProtocol.Outcome.TIMED_OUT, operation.outcome);
            return ActionOutcome.failed(new Failure("TIMEOUT", Failure.Phase.READ, null));
        });
        var scenario = new ScenarioPlan("orders", context -> chain(http).then(lookup));

        var plan = new RunPlan(List.of(scenario), new RunSettings("orders", 1));
        var handle = bootstrap.start(plan, List.of(client));
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(2, outcome.operations().size());
        var row = outcome.operations().get(new OperationKey(provider.id(), "lookup"));
        assertEquals(1, row.errors());
        assertEquals(1, row.completed());
        assertEquals(1, row.latency().count());
        assertEquals(Map.of("TIMEOUT", 1L), row.reasons());

        var web = outcome.operations().get(new OperationKey("http", "lookup"));
        assertEquals(1, web.successes());
        assertEquals(1, outcome.httpMetrics().total().attempts());
        assertEquals(1, outcome.httpMetrics().total().completed());
        assertSame(outcome.httpMetrics().actions().get("lookup").latency(), web.latency());
    }
}
