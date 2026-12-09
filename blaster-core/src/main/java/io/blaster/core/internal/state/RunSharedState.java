package io.blaster.core.internal.state;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import io.blaster.api.state.ScopedState;
import io.blaster.api.state.SharedState;
import io.blaster.api.state.StateScope;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.spi.state.SharedStorage;
import io.blaster.spi.state.StateAddress;

/** Binds the in-process backend to the existing run, scenario and user lifetimes. */
public final class RunSharedState {
    private final UUID runId;
    private final SharedStorage storage = new LocalSharedStorage();
    private final ScopedState run;
    private final Map<String, ScopedState> scenarios = new ConcurrentHashMap<>();

    public RunSharedState(UUID runId, ResourceScope resources) {
        this.runId = runId;
        run = new ScopedState(Map.of(
                StateScope.TEST, open(resources, StateScope.TEST, "test"),
                StateScope.WORKER, open(resources, StateScope.WORKER, "local"),
                StateScope.GLOBAL, open(resources, StateScope.GLOBAL, "global")));
    }

    public ScopedState run() {
        return run;
    }

    public ScopedState prepareScenario(String scenario, ResourceScope resources) {
        var state = add(run, StateScope.SCENARIO, open(resources, StateScope.SCENARIO, scenario));
        scenarios.put(scenario, state);
        resources.register(() -> scenarios.remove(scenario));
        return state;
    }

    public ScopedState prepareUser(String scenario, long user, ResourceScope resources) {
        var parent = scenarios.getOrDefault(scenario, run);
        return add(parent, StateScope.USER, open(resources, StateScope.USER, Long.toString(user)));
    }

    private SharedStorage.Namespace open(ResourceScope resources, StateScope scope, String owner) {
        return resources.register(storage.open(new StateAddress(runId, scope, owner)));
    }

    private static ScopedState add(ScopedState parent, StateScope scope, SharedState state) {
        var bindings = new EnumMap<StateScope, SharedState>(parent.scopes());
        bindings.put(scope, state);
        return new ScopedState(bindings);
    }
}
