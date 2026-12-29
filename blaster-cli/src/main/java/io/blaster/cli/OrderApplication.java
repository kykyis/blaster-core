package io.blaster.cli;

import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ScenarioRegistry;
import io.blaster.example.http.OrderScenario;
import io.blaster.example.http.SecondaryOrderScenario;

/** Standalone application with explicitly registered example scenarios. */
public final class OrderApplication {
    private OrderApplication() {
    }

    public static void main(String[] args) {
        var scenarios = scenarios();
        System.exit(new Launcher(scenarios, new Bootstrap()).execute(args, System.out, System.err));
    }

    static ScenarioRegistry scenarios() {
        var client = "orders";
        return ScenarioRegistry.registered(
                new ScenarioRegistry.Registration(OrderScenario.plan("create-and-confirm", client),
                        List.of(client), OrderScenario.class),
                new ScenarioRegistry.Registration(SecondaryOrderScenario.plan(), List.of("secondary"),
                        SecondaryOrderScenario.class));
    }
}
