package io.blaster.http.failure;

import io.blaster.http.response.RawResponse;
import io.blaster.http.response.Response;

/** The changes a scenario can apply when recovering an HTTP action. */
public abstract class HttpFailureDraft<T> {
    protected HttpFailureDraft() {
    }

    public abstract void setResponse(RawResponse replacement);

    public abstract void setResponse(Response<?> replacement);

    public abstract void setValue(T value);

    public abstract void recover();
}
