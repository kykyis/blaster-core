package io.blaster.api.failure;

@FunctionalInterface
public interface FailureHandler<T> {
    void handle(Failure original, FailureDraft<T> draft) throws Exception;
}
