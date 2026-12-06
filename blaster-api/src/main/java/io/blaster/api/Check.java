package io.blaster.api;

@FunctionalInterface
public interface Check<T> {
    CheckResult evaluate(T value) throws Exception;
}
