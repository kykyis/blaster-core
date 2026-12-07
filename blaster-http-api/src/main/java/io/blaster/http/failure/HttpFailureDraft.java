package io.blaster.http.failure;

import java.util.Objects;
import java.util.function.Function;

import io.blaster.api.Failure;
import io.blaster.api.FailureDraft;
import io.blaster.api.FailureHandler;
import io.blaster.http.response.RawResponse;
import io.blaster.http.response.Response;

import tools.jackson.databind.JsonNode;

public final class HttpFailureDraft<T> {
    private final FailureDraft<T> draft;
    private RawResponse raw;
    private Response<?> typed;

    private HttpFailureDraft(FailureDraft<T> draft) {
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

    public static <T> FailureHandler<Response<T>> responseHandler(Class<T> type,
                                                                  Function<RawResponse, Response<T>> read,
                                                                  HttpFailureHandler<Response<T>> handler) {
        Objects.requireNonNull(handler, "handler");
        return (failure, draft) -> {
            var response = new HttpFailureDraft<>(draft);
            handler.handle(new HttpFailure(failure), response);
            try {
                if (response.raw != null) {
                    draft.recover(read.apply(response.raw));
                } else if (response.typed != null) {
                    draft.recover(typedReplacement(type, response.typed));
                } else if (draft.outcome().hasValue()) {
                    draft.recover(typedReplacement(type, draft.outcome().value()));
                }
            } catch (RuntimeException cause) {
                draft.fail(invalidReplacement(failure, cause));
            }
        };
    }

    public static <T> FailureHandler<T> extractionHandler(HttpFailureHandler<T> handler) {
        Objects.requireNonNull(handler, "handler");
        return (failure, draft) -> {
            var response = new HttpFailureDraft<>(draft);
            handler.handle(new HttpFailure(failure), response);
            try {
                if (response.raw != null) {
                    response.raw.validateJson();
                } else if (response.typed != null) {
                    requireBody(JsonNode.class, response.typed);
                } else {
                    return;
                }
                if (!draft.outcome().hasValue()) {
                    draft.recover();
                }
            } catch (RuntimeException cause) {
                draft.fail(invalidReplacement(failure, cause));
            }
        };
    }

    private static <T> T requireBody(Class<T> type, Response<?> response) {
        return type.cast(Objects.requireNonNull(response.body(), "Replacement response body"));
    }

    private static <T> Response<T> typedReplacement(Class<T> type, Response<?> response) {
        T body = requireBody(type, response);
        if (body instanceof JsonNode tree) {
            body = type.cast(tree.deepCopy());
        }
        return Response.of(response.status(), response.headers(), body);
    }

    private static Failure invalidReplacement(Failure original, RuntimeException cause) {
        return new Failure("INVALID_FALLBACK_RESPONSE", Failure.Phase.ON_FAILURE, cause, original);
    }

}
