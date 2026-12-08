package io.blaster.api.check;

@FunctionalInterface
public interface Check<T> {
    CheckResult evaluate(T value) throws Exception;
}
