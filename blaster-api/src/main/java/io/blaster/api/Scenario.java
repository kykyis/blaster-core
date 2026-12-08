package io.blaster.api;

import io.blaster.api.action.Iteration;
import io.blaster.api.context.UserContext;

@FunctionalInterface
public interface Scenario {
    Iteration iteration(UserContext user) throws Exception;
}
