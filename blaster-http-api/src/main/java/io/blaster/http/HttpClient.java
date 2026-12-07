package io.blaster.http;

import java.net.URI;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

import io.blaster.api.Action;
import io.blaster.api.ActionOutcome;
import io.blaster.api.Failure;
import io.blaster.api.UserContext;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.HttpTransport;
import io.blaster.http.transport.TransportFailure;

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

        private SentRequest(HttpRequestSpec request, String name) {
            this.request = request;
            this.actionName = name == null ? request.method().name() : name;
        }

        public Action<Response<String>> asText() {
            return Action.protocolAction(actionName,
                    user -> readText(request, user));
        }
    }

    private ActionOutcome<Response<String>> readText(HttpRequestSpec request, UserContext user)
            throws InterruptedException, ExecutionException {
        var exchange = transport.exchange(request, new ExchangeContext(user.remainingBudget(), System::nanoTime, new AttemptCounter()));
        return switch (await(exchange)) {
            case ExchangeResult.Success success -> decodeText(success.response());
            case ExchangeResult.Failed failed -> {
                var failure = failed.failure();
                yield ActionOutcome.failed(new Failure(failure.reason().name(), failurePhase(failure.phase()),
                        failure.cause()).withDetail(failure));
            }
        };
    }

    private static Failure.Phase failurePhase(TransportFailure.Phase phase) {
        return switch (phase) {
            case ACQUIRE -> Failure.Phase.ACQUIRE;
            case DNS -> Failure.Phase.DNS;
            case CONNECT -> Failure.Phase.CONNECT;
            case TLS -> Failure.Phase.TLS;
            case WRITE -> Failure.Phase.WRITE;
            case READ -> Failure.Phase.READ;
        };
    }

    private static ExchangeResult await(ExchangeHandle exchange) throws InterruptedException, ExecutionException {
        var result = exchange.result().toCompletableFuture();
        try {
            return result.get();
        } catch (InterruptedException interrupted) {
            try {
                exchange.cancel();
                result.join();
            } catch (RuntimeException failure) {
                interrupted.addSuppressed(failure);
            } finally {
                Thread.currentThread().interrupt();
            }
            throw interrupted;
        }
    }

    private static ActionOutcome<Response<String>> decodeText(RawResponse raw) {
        try {
            return ActionOutcome.success(raw.asText());
        } catch (ResponseException failure) {
            return ActionOutcome.failed(new Failure(failure.reason().name(), Failure.Phase.DECODE_TEXT, failure)
                    .withDetail(raw));
        }
    }
}
