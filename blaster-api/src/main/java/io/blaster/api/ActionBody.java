package io.blaster.api;

@FunctionalInterface
public interface ActionBody<T> {
    T run(UserContext user) throws Exception;
}
