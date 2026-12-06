package io.blaster.api;

@FunctionalInterface
public interface ProtocolActionBody<T> {
    ActionOutcome<T> run(UserContext user) throws Exception;
}
