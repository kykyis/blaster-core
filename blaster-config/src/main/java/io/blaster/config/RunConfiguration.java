package io.blaster.config;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

/** Converts the YAML document into a resolved, validated Bootstrap launch. */
public final class RunConfiguration {
    private RunConfiguration() {}

    public static Bootstrap.PreparedRun prepare(Path file, ScenarioRegistry registry, Bootstrap bootstrap) {
        var config = RunYaml.read(file);
        var plan = registry.resolve(config).plan();
        var clients = new ArrayList<ClientSpec<?, ?>>();
        config.clients().forEach((name, client) -> {
            var path = "/clients/" + RunYaml.escape(name);
            if (!client.protocol().equals("http")) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/protocol", "Unsupported protocol");
            }
            HttpClientSettings settings;
            try {
                settings = new HttpClientSettings(URI.create(client.baseUrl()));
            } catch (IllegalArgumentException invalid) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/baseUrl", "Invalid HTTP base URL");
            }
            clients.add(new ClientSpec<>(name, client.protocol(), HttpClient.class, settings));
        });
        try {
            return bootstrap.preflight(plan, clients);
        } catch (Bootstrap.ClientValidationException invalid) {
            var path = "/clients/" + RunYaml.escape(invalid.client());
            if (invalid.field() == Bootstrap.Field.PROVIDER) {
                path += "/protocol";
            }
            throw config.error(ConfigException.Kind.SEMANTIC, path, "Client preflight failed: " + invalid.getMessage());
        }
    }
}
