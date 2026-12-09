package io.blaster.http.netty.internal.client;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.response.RawResponse;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpActionNamingTest {
    @Test
    void groupsDifferentRequestTargetsByTheExplicitActionAndScenarioNames() throws Exception {
        var client = new HttpClient((request, context) -> {
            var raw = RawResponse.copyOf(200, HttpHeaders.of(Map.of(), (name, value) -> true), ByteBuffer.allocate(0));
            return new ExchangeHandle(CompletableFuture.completedFuture(new ExchangeResult.Success(raw)), () -> {
            });
        });
        var scenario = new ScenarioPlan("checkout", user -> client.post("http://localhost/orders/" + user.vuId())
                .query("secret", "variant" + user.vuId()).named("confirmOrder").send().asText()
                .check("status", response -> io.blaster.api.check.CheckResult.pass())
                .onFailure((failure, draft) -> fail()));
        var plan = new RunPlan(List.of(scenario), new RunSettings("checkout", 2));
        var result = new Runner().start(plan).outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var groups = result.actions().stream().collect(Collectors.groupingBy(
                sample -> List.of(sample.scenarioId(), sample.name()), Collectors.counting()));
        assertEquals(Map.of(List.of("checkout", "confirmOrder"), 2L), groups);
        assertEquals("GET", client.get(URI.create("http://localhost/path?secret=hidden")).send().asText().name());
        assertThrows(IllegalArgumentException.class, () -> client.get("http://localhost").named(" "));
    }
}
