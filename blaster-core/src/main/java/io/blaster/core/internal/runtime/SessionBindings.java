package io.blaster.core.internal.runtime;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.blaster.api.context.NamedClients;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.UserClient;

public final class SessionBindings {
    private final Map<String, ?> shared;
    private final List<UserClient<?>> sessions;

    public SessionBindings(Map<String, ?> shared, List<UserClient<?>> sessions) {
        this.shared = Map.copyOf(shared);
        this.sessions = List.copyOf(sessions);

        var names = new HashSet<>(this.shared.keySet());
        for (var session : this.sessions) {
            if (!names.add(session.name())) {
                throw new IllegalArgumentException("Duplicate client name: " + session.name());
            }
        }
    }

    NamedClients prepare(VuControl control, ResourceScope resources) throws Exception {
        var clients = new LinkedHashMap<String, Object>(shared);

        for (var session : sessions) {
            checkActive(control);
            var handle = resources.register(session.factory().open(control));
            clients.put(session.name(), session.type().cast(handle.client()));
        }

        checkActive(control);
        return new NamedClients(clients);
    }

    private static void checkActive(VuControl control) throws InterruptedException {
        var reason = control.currentCancellation();
        if (reason != null) {
            throw new InterruptedException(reason);
        }
    }
}
