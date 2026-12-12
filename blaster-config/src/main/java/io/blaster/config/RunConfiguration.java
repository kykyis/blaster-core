package io.blaster.config;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.bootstrap.DataPlan;
import io.blaster.bootstrap.DataValidationException;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

/** Converts the YAML document into a resolved, validated Bootstrap launch. */
public final class RunConfiguration {
    private RunConfiguration() {
    }

    public static Bootstrap.PreparedRun prepare(Path file, ScenarioRegistry registry, Bootstrap bootstrap) {
        return prepare(file, registry, bootstrap, System::getenv);
    }

    public static Bootstrap.PreparedRun prepare(Path file, ScenarioRegistry registry, Bootstrap bootstrap,
            Function<String, String> environment) {
        return prepare(file, registry, bootstrap, environment, Map.of());
    }

    public static Bootstrap.PreparedRun prepare(Path file, ScenarioRegistry registry, Bootstrap bootstrap,
            Function<String, String> environment, Map<String, ModelSettings> overrides) {
        return prepare(file, registry, bootstrap, environment, overrides, List.of());
    }

    public static Bootstrap.PreparedRun prepare(Path file, ScenarioRegistry registry, Bootstrap bootstrap,
            Function<String, String> environment, Map<String, ModelSettings> overrides,
            List<PoolOverride> poolOverrides) {
        var config = RunYaml.read(file, environment, registry, overrides);

        var plan = registry.resolvePlan(config);
        var clients = new ArrayList<ClientSpec<?, ?>>();

        for (var entry : config.clients().entrySet()) {
            var name = entry.getKey();
            var client = entry.getValue();
            var path = "/clients/" + RunYaml.escape(name);
            if (!client.protocol().equals("http")) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/protocol", "Unsupported protocol");
            }

            HttpClientSettings settings;
            try {
                settings = new HttpClientSettings(URI.create(client.baseUrl()));
            } catch (IllegalArgumentException invalid) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/baseUrl",
                        "Invalid HTTP base URL" + environmentSource(client));
            }

            clients.add(new ClientSpec<>(name, client.protocol(), HttpClient.class, settings));
        }

        try {
            var pools = PoolOverride.apply(config, List.copyOf(poolOverrides));
            var sources = config.data().sources()
                    .stream().<io.blaster.bootstrap.DataSourceSpec<?>>map(source -> bootstrap
                            .decodeDataSource(source.name(), source.provider(), source.schema(), source.settings()))
                    .toList();
            var data = new DataPlan(sources, pools, registry.poolRequirements(config), registry.runPools());
            return bootstrap.preflight(plan, clients, data);
        } catch (DataValidationException invalid) {
            throw config.error(ConfigException.Kind.SEMANTIC, invalid.pointer(), invalid.detail());
        } catch (Bootstrap.ClientValidationException invalid) {
            var path = "/clients/" + RunYaml.escape(invalid.client());
            if (invalid.field() == Bootstrap.Field.PROVIDER) {
                path += "/protocol";
            }
            var client = config.clients().get(invalid.client());
            if (client.environmentVariable() != null && invalid.field() == Bootstrap.Field.SETTINGS) {
                path += "/baseUrl";
            }

            var cause = invalid.getCause();
            boolean rejected = cause instanceof IllegalArgumentException;
            var kind = rejected ? ConfigException.Kind.SEMANTIC : ConfigException.Kind.PREFLIGHT;
            boolean containsEnvironment = config.clients().values().stream()
                    .anyMatch(settings -> settings.environmentVariable() != null);
            var detail = rejected && !containsEnvironment
                    ? ": " + invalid.getMessage()
                    : " (" + cause.getClass().getName() + ")" + environmentSource(client);
            throw config.error(kind, path, "Client preflight failed" + detail);
        }
    }

    private static String environmentSource(ClosedConfig.Client client) {
        return client.environmentVariable() == null
                ? ""
                : " from environment variable '" + client.environmentVariable() + "'";
    }
}
