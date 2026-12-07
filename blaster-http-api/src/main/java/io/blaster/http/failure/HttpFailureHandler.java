package io.blaster.http.failure;

@FunctionalInterface
public interface HttpFailureHandler<T> {
    void handle(HttpFailure failure, HttpFailureDraft<T> draft) throws Exception;
}
