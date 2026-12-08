package io.blaster.example.http;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

import static io.blaster.api.action.Chain.chain;

final class OrderScenario {
    static final String NAME = "orders";
    private static final String CLIENT = "order-service";

    private OrderScenario() {}

    static RunHandle start(Bootstrap bootstrap, URI baseUrl, Duration requestTimeout, Duration userTimeout,
                           Consumer<String> onConfirm) throws Exception {
        var settings = new RunSettings(NAME, 1, 1, IterationPolicy.ONCE, userTimeout);
        return bootstrap.start(new RunPlan(List.of(plan(onConfirm)), settings), List.of(client(baseUrl, requestTimeout)));
    }

    static ClientSpec<HttpClient, HttpClientSettings> client(URI baseUrl, Duration requestTimeout) {
        var defaults = new HttpClientSettings(baseUrl);
        var settings = new HttpClientSettings(baseUrl, requestTimeout, defaults.connectTimeout(),
                defaults.tlsHandshakeTimeout(), defaults.maxConnectionsPerOrigin(),
                defaults.maxPendingAcquiresPerOrigin(), defaults.maxResponseBodyBytes(),
                defaults.maxOrigins(), defaults.trustStore());
        return new ClientSpec<>(CLIENT, "http", HttpClient.class, settings);
    }

    static ScenarioPlan plan(Consumer<String> onConfirm) {
        return new ScenarioPlan(NAME, user -> {
            var http = user.client(CLIENT, HttpClient.class);
            var create = http.post("/orders").named("createOrder").send().checkStatus("created", 201)
                    .extract().jsonPointer("/orderId", String.class).onFailure((failure, draft) -> {
                        if (failure.reason().equals("TIMEOUT")) {
                            draft.setValue(OrderServer.FALLBACK_ORDER);
                        }
                    });
            return chain(create).thenWithResult(id -> {
                onConfirm.accept(id);
                return http.post(OrderServer.confirmationPath(id)).named("confirmOrder").send()
                        .checkStatus("confirmed", 204).asText();
            });
        });
    }
}
