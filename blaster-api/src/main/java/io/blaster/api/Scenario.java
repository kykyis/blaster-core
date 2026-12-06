package io.blaster.api;

@FunctionalInterface
public interface Scenario {
    Iteration iteration(UserContext user) throws Exception;
}
