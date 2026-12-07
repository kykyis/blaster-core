package io.blaster.http;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import io.blaster.api.Action;
import io.blaster.api.Check;
import io.blaster.api.CheckResult;
import io.blaster.api.Failure;
import io.blaster.api.FailureHandler;
import io.blaster.http.internal.execution.HttpActionExecution;
import io.blaster.http.internal.request.HttpUri;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.response.JsonExtraction;
import io.blaster.http.response.JsonPointer;
import io.blaster.http.response.RawResponse;
import io.blaster.http.response.Response;
import io.blaster.http.transport.HttpTransport;
import tools.jackson.databind.JsonNode;

public final class HttpClient {
    private final HttpTransport transport;
    private final URI baseUrl;

    public HttpClient(HttpTransport transport) {
        this(transport, null);
    }

    private HttpClient(HttpTransport transport, URI baseUrl) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.baseUrl = baseUrl;
    }

    public HttpClient withBaseUrl(URI baseUrl) {
        return new HttpClient(transport, HttpUri.base(baseUrl));
    }

    public RequestBuilder get(URI uri) {
        return new RequestBuilder(HttpRequestSpec.get(HttpUri.resolve(baseUrl, uri)));
    }

    public RequestBuilder get(String reference) {
        return get(URI.create(reference));
    }

    public RequestBuilder post(String reference) {
        return post(URI.create(reference));
    }

    public RequestBuilder post(URI uri) {
        return new RequestBuilder(HttpRequestSpec.post(HttpUri.resolve(baseUrl, uri)));
    }

    public final class RequestBuilder {
        private final HttpRequestSpec.Builder request;
        private String actionName;

        private RequestBuilder(HttpRequestSpec.Builder request) {
            this.request = request;
        }

        public RequestBuilder named(String name) {
            if (Objects.requireNonNull(name, "name").isBlank()) {
                throw new IllegalArgumentException("HTTP action name must not be blank");
            }
            this.actionName = name;
            return this;
        }

        public RequestBuilder header(String name, String value) {
            request.header(name, value);
            return this;
        }

        public RequestBuilder query(String name, String value) {
            request.query(name, value);
            return this;
        }

        public RequestBuilder body(byte[] bytes) {
            request.body(bytes);
            return this;
        }

        public SentRequest send() {
            return new SentRequest(request.build(), actionName);
        }
    }

    public final class SentRequest {
        private final HttpRequestSpec request;
        private final String actionName;
        private final List<Action.NamedCheck<RawResponse>> checks;

        private SentRequest(HttpRequestSpec request, String name) {
            this(request, name == null ? request.method().name() : name, List.of());
        }

        private SentRequest(HttpRequestSpec request, String name, List<Action.NamedCheck<RawResponse>> checks) {
            this.request = request;
            this.actionName = name;
            this.checks = checks;
        }

        public SentRequest check(String name, Check<? super RawResponse> check) {
            var named = new Action.NamedCheck<RawResponse>(name, check);
            if (checks.stream().anyMatch(existing -> existing.name().equals(name))) {
                throw new IllegalArgumentException("Duplicate HTTP check name: " + name);
            }
            var updated = new ArrayList<>(checks);
            updated.add(named);
            return new SentRequest(request, actionName, List.copyOf(updated));
        }

        public SentRequest checkStatus(String name, int expected) {
            return check(name, raw -> raw.status() == expected
                    ? CheckResult.pass() : CheckResult.fail(new StatusMismatch(expected, raw.status())));
        }

        public Action<Response<String>> asText() {
            return action(RawResponse::asText, Failure.Phase.DECODE_TEXT);
        }

        public Action<Response<String>> asText(HttpFailureHandler<Response<String>> handler) {
            return responseAction(String.class, RawResponse::asText, Failure.Phase.DECODE_TEXT, handler);
        }

        public Action<Response<JsonNode>> asJson() {
            return action(RawResponse::asJson, Failure.Phase.DECODE_JSON);
        }

        public Action<Response<JsonNode>> asJson(HttpFailureHandler<Response<JsonNode>> handler) {
            return responseAction(JsonNode.class, RawResponse::asJson, Failure.Phase.DECODE_JSON, handler);
        }

        public <T> Action<Response<T>> as(Class<T> type) {
            Objects.requireNonNull(type, "type");
            return action(raw -> raw.as(type), Failure.Phase.DECODE_JSON);
        }

        public <T> Action<Response<T>> as(Class<T> type, HttpFailureHandler<Response<T>> handler) {
            Objects.requireNonNull(type, "type");
            return responseAction(type, raw -> raw.as(type), Failure.Phase.DECODE_JSON, handler);
        }

        private <T> Action<Response<T>> responseAction(Class<T> type, Function<RawResponse, Response<T>> read,
                                                       Failure.Phase phase, HttpFailureHandler<Response<T>> handler) {
            Objects.requireNonNull(handler, "handler");
            return action(read, phase, (failure, draft) -> {
                var response = new HttpFailureDraft<>(draft);
                handler.handle(new HttpFailure(failure), response);
                try {
                    if (response.raw() != null) {
                        draft.recover(read.apply(response.raw()));
                    } else if (response.typed() != null) {
                        draft.recover(typedReplacement(type, response.typed()));
                    } else if (draft.outcome().hasValue()) {
                        draft.recover(typedReplacement(type, draft.outcome().value()));
                    }
                } catch (RuntimeException cause) {
                    draft.fail(invalidReplacement(failure, cause));
                }
            });
        }

        public Extract extract() {
            return new Extract();
        }

        public final class Extract {
            public <T> Extraction<T> jsonPointer(String expression, Class<T> type) {
                return new Extraction<>(JsonPointer.jsonPointer(expression).extract(type));
            }
        }

        public final class Extraction<T> {
            private final JsonExtraction<T> extraction;

            private Extraction(JsonExtraction<T> extraction) {
                this.extraction = extraction;
            }

            public Extraction<T> orElse(T value) {
                return new Extraction<>(extraction.orElse(value));
            }

            public Action<T> action() {
                return SentRequest.this.action(extraction::read, Failure.Phase.EXTRACT);
            }

            public Action<T> onFailure(HttpFailureHandler<T> handler) {
                Objects.requireNonNull(handler, "handler");
                return SentRequest.this.action(extraction::read, Failure.Phase.EXTRACT, (failure, draft) -> {
                    var response = new HttpFailureDraft<>(draft);
                    handler.handle(new HttpFailure(failure), response);
                    try {
                        if (response.raw() != null) {
                            response.raw().validateJson();
                        } else if (response.typed() != null) {
                            requireBody(JsonNode.class, response.typed());
                        } else {
                            return;
                        }
                        if (!draft.outcome().hasValue()) {
                            draft.recover();
                        }
                    } catch (RuntimeException cause) {
                        draft.fail(invalidReplacement(failure, cause));
                    }
                });
            }
        }

        private <T> Action<T> action(Function<RawResponse, T> read, Failure.Phase phase) {
            return action(read, phase, null);
        }

        private <T> Action<T> action(Function<RawResponse, T> read, Failure.Phase phase, FailureHandler<T> recovery) {
            return HttpActionExecution.action(transport, actionName, request, checks, read, phase, recovery);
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

    public record StatusMismatch(int expected, int actual) {}
}
