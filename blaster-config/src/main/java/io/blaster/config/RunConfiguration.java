package io.blaster.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.function.Function;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.bootstrap.DataPlan;
import io.blaster.bootstrap.DataValidationException;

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
        var clients = clients(config);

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
            if (invalid.field() == Bootstrap.Field.SETTINGS) {
                if (client.baseUrl() == null) {
                    path += "/settings";
                } else if (client.environmentVariable() != null) {
                    path += "/baseUrl";
                }
            }

            var cause = invalid.getCause();
            boolean rejected = cause instanceof IllegalArgumentException;
            var kind = rejected ? ConfigException.Kind.SEMANTIC : ConfigException.Kind.PREFLIGHT;
            // Provider messages may echo settings regardless of where their values came from.
            var detail = " (" + cause.getClass().getName() + ")" + environmentSource(client);
            throw config.error(kind, path, "Client preflight failed" + detail);
        }
    }

    private static List<ClientSpec<?, ?>> clients(ClosedConfig config) {
        if (config.clients().isEmpty()) {
            return List.of();
        }

        ClientSettingsMappers mappings;
        try {
            mappings = new ClientSettingsMappers();
        } catch (ServiceConfigurationError | RuntimeException | LinkageError | AssertionError failure) {
            throw config.error(ConfigException.Kind.PREFLIGHT, "/clients", "Cannot load client settings mappers");
        }

        var clients = new ArrayList<ClientSpec<?, ?>>();
        for (var entry : config.clients().entrySet()) {
            var name = entry.getKey();
            var client = entry.getValue();
            var path = "/clients/" + RunYaml.escape(name);
            var mapper = mappings.find(client.protocol());
            if (mapper == null) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/protocol", "Unsupported protocol");
            }

            try {
                var spec = mapper.decode(name, client.settings(), client.environmentVariables().keySet());
                if (!name.equals(spec.name()) || !client.protocol().equals(spec.providerId())) {
                    throw new IllegalStateException("Client settings mapper returned a different client");
                }

                clients.add(spec);
            } catch (ClientSettingsMapper.InvalidSetting invalid) {
                throw invalidSetting(config, client, path, invalid);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                throw config.error(ConfigException.Kind.SEMANTIC, path + "/settings", "Invalid client settings");
            }
        }

        return List.copyOf(clients);
    }

    private static String environmentSource(ClosedConfig.Client client) {
        return client.environmentVariable() == null
                ? ""
                : " from environment variable '" + client.environmentVariable() + "'";
    }

    private static ConfigException invalidSetting(ClosedConfig config, ClosedConfig.Client client, String path,
            ClientSettingsMapper.InvalidSetting invalid) {
        var field = invalid.field();
        // Only a built-in schema can supply a diagnostic key absent from the source.
        var requiredHttpField = "http".equals(client.protocol()) && "baseUrl".equals(field);
        var knownField = requiredHttpField || field != null && client.settings().containsKey(field);
        var fieldPath = client.baseUrl() != null
                ? path + "/baseUrl"
                : path + "/settings" + (knownField ? "/" + RunYaml.escape(field) : "");
        var variable = knownField ? client.environmentVariables().get(field) : null;
        var detail = variable == null ? "" : " from environment variable '" + variable + "'";
        return config.error(ConfigException.Kind.SEMANTIC, fieldPath, "Invalid client setting" + detail);
    }
}
