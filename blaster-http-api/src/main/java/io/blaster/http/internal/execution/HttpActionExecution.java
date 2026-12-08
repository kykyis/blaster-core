package io.blaster.http.internal.execution;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionInvocation;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.failure.Failure;
import io.blaster.api.failure.FailureHandler;
import io.blaster.api.context.UserContext;
import io.blaster.http.failure.HttpFailure;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.response.RawResponse;
import io.blaster.http.response.ResponseException;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.HttpTransport;
import io.blaster.http.transport.TransportFailure;

public final class HttpActionExecution {
    private HttpActionExecution() {}

    public static <T> Action<T> action(HttpTransport transport, String name, HttpRequestSpec request,
                                       List<Action.NamedCheck<RawResponse>> checks, Function<RawResponse, T> read,
                                       Failure.Phase phase, FailureHandler<T> recovery) {
        Action<T> action = Action.measuredProtocolAction("http", name,
                (user, invocation) -> exchange(transport, request, user, checks, read, phase, invocation));
        return recovery == null ? action : action.onFailure(recovery);
    }

    private static <T> ActionOutcome<T> exchange(HttpTransport transport, HttpRequestSpec request, UserContext user,
                                                 List<Action.NamedCheck<RawResponse>> checks, Function<RawResponse, T> read,
                                                 Failure.Phase phase, ActionInvocation invocation)
            throws InterruptedException, ExecutionException {
        var context = new ExchangeContext(user.remainingBudget(), System::nanoTime, new AttemptCounter(invocation.attempt()));
        var exchange = transport.exchange(request, context);
        return switch (await(exchange)) {
            case ExchangeResult.Success success -> decode(success.response(), checks, read, phase, invocation);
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

    private static <T> ActionOutcome<T> decode(RawResponse raw, List<Action.NamedCheck<RawResponse>> checks,
                                               Function<RawResponse, T> read, Failure.Phase phase,
                                               ActionInvocation invocation) {
        invocation.failureDetail(new HttpFailure.ResponseDetail(raw));
        try {
            for (var named : checks) {
                var diagnostic = new Failure.CheckDiagnostic(named.name(), null);
                var cancelled = invocation.cancellation(Failure.Phase.CHECK, diagnostic, null);
                if (cancelled != null) {
                    return ActionOutcome.failed(cancelled);
                }
                try {
                    var result = named.check().evaluate(raw);
                    cancelled = invocation.cancellation(Failure.Phase.CHECK, diagnostic, null);
                    if (cancelled != null) {
                        return ActionOutcome.failed(cancelled);
                    }
                    if (result == null || !result.passed()) {
                        return checkFailure(raw, named.name(), result == null ? "INVALID_CHECK_RESULT" : "CHECK_FAILED",
                                result == null ? null : result.detail(), null);
                    }
                } catch (InterruptedException failure) {
                    return ActionOutcome.failed(invocation.cancellation(Failure.Phase.CHECK, diagnostic, failure));
                } catch (ResponseException failure) {
                    var cancellation = invocation.cancellation(Failure.Phase.CHECK, diagnostic, null);
                    if (cancellation != null) {
                        return ActionOutcome.failed(cancellation);
                    }
                    return responseFailure(raw, failure, diagnostic);
                } catch (Exception | AssertionError failure) {
                    String name = failure.getClass().getSimpleName();
                    return checkFailure(raw, named.name(), name.isEmpty() ? failure.getClass().getName() : name,
                            null, failure);
                }
            }
            var cancelled = invocation.cancellation(phase, null, null);
            return cancelled == null ? ActionOutcome.success(read.apply(raw)) : ActionOutcome.failed(cancelled);
        } catch (ResponseException failure) {
            return responseFailure(raw, failure, null);
        }
    }

    private static <T> ActionOutcome<T> responseFailure(RawResponse raw, ResponseException failure,
                                                       Failure.CheckDiagnostic check) {
        var phase = switch (failure.phase()) {
            case DECODE_TEXT -> Failure.Phase.DECODE_TEXT;
            case DECODE_JSON -> Failure.Phase.DECODE_JSON;
            case MAP_DTO -> Failure.Phase.MAP_DTO;
            case EXTRACT -> Failure.Phase.EXTRACT;
        };
        return ActionOutcome.failed(new Failure(failure.reason().name(), phase, failure)
                .withCheck(check).withDetail(new HttpFailure.ResponseDetail(raw)));
    }

    private static <T> ActionOutcome<T> checkFailure(RawResponse raw, String name, String reason, Object detail,
                                                     Throwable cause) {
        return ActionOutcome.failed(new Failure(reason, Failure.Phase.CHECK, cause)
                .withCheck(new Failure.CheckDiagnostic(name, detail)).withDetail(new HttpFailure.ResponseDetail(raw)));
    }
}
