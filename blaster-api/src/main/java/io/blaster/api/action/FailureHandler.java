package io.blaster.api.action;

import io.blaster.api.failure.Failure;

@FunctionalInterface
public interface FailureHandler<T> {
    void handle(Failure original, FailureDraft<T> draft) throws Exception;
}
