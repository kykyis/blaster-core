package io.blaster.http;

import java.util.Objects;

import io.blaster.api.FailureDraft;
import io.blaster.http.response.RawResponse;
import io.blaster.http.response.Response;

public final class HttpFailureDraft<T> {
    private final FailureDraft<T> draft;
    private RawResponse raw;
    private Response<?> typed;

    HttpFailureDraft(FailureDraft<T> draft) {
        this.draft = draft;
    }

    public void setResponse(RawResponse replacement) {
        raw = Objects.requireNonNull(replacement, "replacement");
        typed = null;
    }

    public void setResponse(Response<?> replacement) {
        typed = Objects.requireNonNull(replacement, "replacement");
        raw = null;
    }

    public void setValue(T value) {
        draft.recover(value);
    }

    public void recover() {
        draft.recover();
    }

    RawResponse raw() {
        return raw;
    }

    Response<?> typed() {
        return typed;
    }
}
