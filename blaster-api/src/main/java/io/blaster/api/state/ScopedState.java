package io.blaster.api.state;

import java.util.Map;

/** The shared namespaces accessible from this lifecycle context. */
public record ScopedState(Map<StateScope, SharedState> scopes) {
    public static final ScopedState EMPTY = new ScopedState(Map.of());

    public ScopedState {
        scopes = Map.copyOf(scopes);
    }

    public SharedState scope(StateScope scope) {
        var state = scopes.get(scope);
        if (state == null) {
            throw new IllegalArgumentException("State scope unavailable in this context: " + scope);
        }
        return state;
    }

    public SharedState instance() {
        return scope(StateScope.WORKER);
    }

    public SharedState global() {
        return scope(StateScope.GLOBAL);
    }
}
