import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.cli.Launcher;
import io.blaster.config.ScenarioRegistry;

public final class StarterApplication {
    private StarterApplication() {
    }

    public static void main(String[] args) {
        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                StarterScenario.plan(), List.of(), StarterScenario.class));
        System.exit(new Launcher(registry, new Bootstrap()).execute(args, System.out, System.err));
    }
}
