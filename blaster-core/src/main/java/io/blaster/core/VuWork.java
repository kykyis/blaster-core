package io.blaster.core;

import io.blaster.api.Scenario;
import io.blaster.api.UserContext;

final class VuWork {
    private final IterationExecutor executor;
    private final Scenario scenario;
    private final UserContext user;

    VuWork(IterationExecutor executor, Scenario scenario, UserContext user) {
        this.executor = executor;
        this.scenario = scenario;
        this.user = user;
    }

    VuResult run() {
        return VuResult.of(executor.execute(scenario, user));
    }
}
