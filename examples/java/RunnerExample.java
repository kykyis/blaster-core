import java.util.List;

import io.blaster.api.check.CheckResult;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;

class RunnerExample {
    void main() {
        var scenario = new ScenarioPlan("greeting", user ->
                chain(action("get-user-id", context -> context.vuId()))
                        .thenWithResult(id -> action("greet", context -> "Hello, user " + id)
                                .check("greeting", value -> value.equals("Hello, user " + id)
                                        ? CheckResult.pass()
                                        : CheckResult.fail(value))));

        var plan = new RunPlan(List.of(scenario), new RunSettings("greeting", 2));
        var run = new Runner().start(plan);
        var result = run.outcome().toCompletableFuture().join();
        run.cleanup().toCompletableFuture().join();

        System.out.println("Run status: " + result.status());
        var counts = result.iterationCounts();
        System.out.printf("Iterations: %d succeeded, %d failed, %d cancelled%n",
                counts.succeeded(), counts.failed(), counts.cancelled());
        if (result.status() != RunOutcome.Status.COMPLETED
                || counts.succeeded() != 2 || counts.total() != 2) {
            throw new IllegalStateException("Expected two successful greeting iterations");
        }
    }
}
