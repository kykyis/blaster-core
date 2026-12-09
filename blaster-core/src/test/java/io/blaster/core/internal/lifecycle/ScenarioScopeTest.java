package io.blaster.core.internal.lifecycle;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.context.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.runtime.VuWork;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioScopeTest {
    @Test
    void runsSharedHooksOnceOnTheCoordinatorAfterUserExit() throws Exception {
        var coordinator = Thread.currentThread();
        var runId = UUID.randomUUID();
        var order = new ArrayList<String>();
        var users = new ArrayList<Thread>();
        var plan = new ScenarioPlan("orders", context -> action("record", user -> {
            synchronized (users) {
                users.add(Thread.currentThread());
            }
            return null;
        }), new Lifecycle<>(context -> {
            assertSame(coordinator, Thread.currentThread());
            order.add("setup");
            context.registerResource(() -> order.add("close"));
        }, (context, result) -> {
            assertSame(coordinator, Thread.currentThread());
            assertEquals(2, users.size());
            assertFalse(users.stream().anyMatch(Thread::isAlive));
            assertTrue(result.succeeded());
            order.add("teardown");
        }), Lifecycle.none());
        var scope = new ScenarioScope(runId, plan);
        scope.prepare();
        var executor = new IterationExecutor(new ActionExecutor(new NanoClock(() -> 0), () -> null, result -> {
        }));
        var first = launch(runId, scope, executor, 1);
        var second = launch(runId, scope, executor, 2);
        assertTrue(first.join(Duration.ofSeconds(5)));
        assertTrue(second.join(Duration.ofSeconds(5)));
        var failures = new CleanupFailures();
        scope.close(new ScopeResult(null), failures, error -> fail(error));
        assertTrue(failures.all().isEmpty());
        assertEquals(List.of("setup", "teardown", "close"), order);
    }

    private VirtualUser<VuResult> launch(UUID runId, ScenarioScope scope, IterationExecutor executor, long id) {
        var context = new UserContext(runId, scope.plan().id(), id);
        var work = new VuWork(executor, scope.plan().scenario(), context, scope.plan().users());
        var user = new VirtualUser<>(context, work::run);
        user.start();
        return user;
    }
}
