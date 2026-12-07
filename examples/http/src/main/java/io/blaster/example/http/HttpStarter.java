package io.blaster.example.http;

import java.net.URI;
import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

public final class HttpStarter {
    private HttpStarter() {
    }

    public static RunHandle start(URI baseUrl) throws Exception {
        var scenario = new ScenarioPlan("health", user -> user.client("server", HttpClient.class)
                .get("health").named("getHealth").send().checkStatus("healthy", 200).asText());
        var plan = new RunPlan(List.of(scenario), new RunSettings("health", 1));
        var settings = new HttpClientSettings(baseUrl);
        return new Bootstrap().start(plan, List.of(new ClientSpec<>("server", "http", HttpClient.class, settings)));
    }
}
