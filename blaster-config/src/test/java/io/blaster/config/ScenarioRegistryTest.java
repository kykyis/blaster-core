package io.blaster.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScheduledRun;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioRegistryTest {
    @Test
    void selectsAnExplicitRegistrationAndMatchesTheJavaRequest(@TempDir Path temp) throws Exception {
        var orders = new ScenarioPlan("create-and-confirm", user -> action("orders", context -> true));
        var other = new ScenarioPlan("other", user -> action("other", context -> false));
        var registry = new ScenarioRegistry(List.of(other, orders));
        var path = Files.writeString(temp.resolve("run.yaml"), RunYamlTest.VALID);
        var fromYaml = registry.resolve(RunYaml.read(path));
        var instance = new ScenarioPlan("orders", orders.scenario(), orders.lifecycle(), orders.users());
        assertEquals(new ScheduledRun(instance, 2, 4, Duration.ofSeconds(30)), fromYaml);

        var bad = Files.writeString(path, RunYamlTest.VALID.replace("create-and-confirm", "java.lang.String"));
        var failure = assertThrows(ConfigException.class, () -> registry.resolve(RunYaml.read(bad)));
        assertEquals("/scenarios/0/scenario", failure.pointer());
        assertThrows(IllegalArgumentException.class, () -> new ScenarioRegistry(List.of(orders, orders)));
    }
}
