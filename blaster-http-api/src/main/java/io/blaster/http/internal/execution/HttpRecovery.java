package io.blaster.http.internal.execution;

import java.util.Objects;
import java.util.function.Function;

import io.blaster.api.action.FailureDraft;
import io.blaster.api.action.FailureHandler;
import io.blaster.api.failure.Failure;
import io.blaster.http.failure.HttpFailure;
import io.blaster.http.failure.HttpFailureDraft;
import io.blaster.http.failure.HttpFailureHandler;
import io.blaster.http.response.RawResponse;
import io.blaster.http.response.Response;

import tools.jackson.databind.JsonNode;

public final class HttpRecovery {
    private HttpRecovery() {
    }

    public static <T> FailureHandler<Response<T>> responseHandler(Class<T> type,
            Function<RawResponse, Response<T>> read,
            HttpFailureHandler<Response<T>> handler) {
        Objects.requireNonNull(handler, "handler");
        return (failure, draft) -> recoverResponse(failure, draft, type, read, handler);
    }

    private static <T> void recoverResponse(Failure failure, FailureDraft<Response<T>> draft, Class<T> type,
            Function<RawResponse, Response<T>> read, HttpFailureHandler<Response<T>> handler) throws Exception {
        var response = new Draft<>(draft);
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
    }

    public static <T> FailureHandler<T> extractionHandler(HttpFailureHandler<T> handler) {
        Objects.requireNonNull(handler, "handler");
        return (failure, draft) -> recoverExtraction(failure, draft, handler);
    }

    private static <T> void recoverExtraction(Failure failure, FailureDraft<T> draft, HttpFailureHandler<T> handler)
            throws Exception {
        var response = new Draft<>(draft);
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

    private static final class Draft<T> extends HttpFailureDraft<T> {
        private final FailureDraft<T> draft;
        private RawResponse raw;
        private Response<?> typed;

        private Draft(FailureDraft<T> draft) {
            this.draft = draft;
        }

        @Override
        public void setResponse(RawResponse replacement) {
            raw = Objects.requireNonNull(replacement, "replacement");
            typed = null;
        }

        @Override
        public void setResponse(Response<?> replacement) {
            typed = Objects.requireNonNull(replacement, "replacement");
            raw = null;
        }

        @Override
        public void setValue(T value) {
            draft.recover(value);
        }

        @Override
        public void recover() {
            draft.recover();
        }
    }
}
