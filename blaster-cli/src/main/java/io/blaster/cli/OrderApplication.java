package io.blaster.cli;

import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ScenarioRegistry;
import io.blaster.example.http.OrderScenario;

/** Standalone application with one explicitly registered order scenario. */
public final class OrderApplication {
    private OrderApplication() {
    }

    public static void main(String[] args) {
        var client = "orders";
        var scenarios = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                OrderScenario.plan("create-and-confirm", client), List.of(client), OrderScenario.class));
        System.exit(new Launcher(scenarios, new Bootstrap()).execute(args, System.out, System.err));
    }
}
