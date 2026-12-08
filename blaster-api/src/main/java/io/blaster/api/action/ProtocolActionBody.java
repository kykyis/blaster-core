package io.blaster.api.action;

import io.blaster.api.context.UserContext;

@FunctionalInterface
public interface ProtocolActionBody<T> {
    ActionOutcome<T> run(UserContext user) throws Exception;
}
