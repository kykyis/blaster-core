package io.blaster.api.action;

import io.blaster.api.context.UserContext;

@FunctionalInterface
public interface ActionBody<T> {
    T run(UserContext user) throws Exception;
}
