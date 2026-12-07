package io.blaster.http;

@FunctionalInterface
public interface HttpFailureHandler<T> {
    void handle(HttpFailure failure, HttpFailureDraft<T> draft) throws Exception;
}
