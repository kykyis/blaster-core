package io.blaster.bootstrap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.TestPool;
import io.blaster.core.run.plan.UserClient;
import io.blaster.spi.ClientAccess;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.SessionProvider;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;

public final class Bootstrap {
    private final Runner runner;
    private final ProviderCatalog catalog;
    private final DataProviderCatalog dataProviders;
    private final CodecCatalog codecs;

    public Bootstrap() {
        this(Thread.currentThread().getContextClassLoader());
    }

    private Bootstrap(ClassLoader loader) {
        this(new Runner(), ProviderCatalog.discover(loader), DataProviderCatalog.discover(loader),
                CodecCatalog.discover(loader));
    }

    public Bootstrap(Runner runner, ProviderCatalog catalog) {
        this(runner, catalog, DataProviderCatalog.discover(Thread.currentThread().getContextClassLoader()));
    }

    public Bootstrap(Runner runner, ProviderCatalog catalog, DataProviderCatalog dataProviders) {
        this(runner, catalog, dataProviders, CodecCatalog.discover(Thread.currentThread().getContextClassLoader()));
    }

    public Bootstrap(Runner runner, ProviderCatalog catalog, DataProviderCatalog dataProviders, CodecCatalog codecs) {
        this.codecs = Objects.requireNonNull(codecs, "codecs");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.dataProviders = Objects.requireNonNull(dataProviders, "dataProviders");
    }

    /** Resolves a file declaration through the same provider catalog used by preflight. */
    public DataSourceSpec<?> decodeDataSource(String name, String id, io.blaster.api.data.DataSchema schema,
            DataProvider.FileSettings settings) {
        DataProvider<?> provider;
        var path = "/data/sources/" + name.replace("~", "~0").replace("/", "~1");
        try {
            provider = dataProviders.require(id);
        } catch (IllegalArgumentException unknown) {
            throw new DataValidationException(path + "/provider", "Unknown data provider");
        }
        try {
            return decodeDataSource(name, schema, provider, settings);
        } catch (DataProvider.FileSettingException failure) {
            var field = failure.field();
            if (field != null && settings.fields().containsKey(field)) {
                throw new DataValidationException(path + "/settings/" + field.replace("~", "~0").replace("/", "~1"),
                        "Invalid data source setting");
            }
            throw new DataValidationException(path + "/settings", "Invalid data source settings");
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            throw new DataValidationException(path + "/settings", "Invalid data source settings");
        }
    }

    private static <S> DataSourceSpec<S> decodeDataSource(String name, io.blaster.api.data.DataSchema schema,
            DataProvider<S> provider, DataProvider.FileSettings settings) {
        return new DataSourceSpec<>(name, provider.id(), schema, provider.decodeFileSettings(settings));
    }

    public RunHandle start(RunPlan plan, List<? extends ClientSpec<?, ?>> clients) throws Exception {
        return preflight(plan, clients).start();
    }

    public RunHandle start(RunPlan plan, List<? extends ClientSpec<?, ?>> clients, DataPlan data) throws Exception {
        return preflight(plan, clients, data).start();
    }

    /** Resolves providers and validates settings without opening resources. */
    public PreparedRun preflight(RunPlan plan, List<? extends ClientSpec<?, ?>> clients) {
        return preflight(plan, clients, DataPlan.EMPTY);
    }

    public PreparedRun preflight(RunPlan plan, List<? extends ClientSpec<?, ?>> clients, DataPlan data) {
        Objects.requireNonNull(plan, "plan");
        var validated = validate(List.copyOf(clients));
        var pools = DataPreflight.resolve(plan, data, dataProviders);
        return new PreparedRun(plan, List.copyOf(validated.values()), pools);
    }

    public final class PreparedRun {
        private final RunPlan plan;
        private final List<Selection> selections;
        private final List<DataPreflight.Selection> pools;

        private PreparedRun(RunPlan plan, List<Selection> selections, List<DataPreflight.Selection> pools) {
            this.plan = plan;
            this.selections = selections;
            this.pools = pools;
        }

        public RunPlan plan() {
            return plan;
        }

        public List<ClientSpec<?, ?>> clients() {
            return selections.stream().map(Selection::spec).toList();
        }

        public List<PoolSpec> dataPools() {
            return pools.stream().map(DataPreflight.Selection::pool).toList();
        }

        public RunHandle start() throws Exception {
            return start(handle -> {
            });
        }

        public RunHandle start(Consumer<RunHandle> onHandoff) throws Exception {
            return openRun(plan, selections, pools.stream().map(DataPreflight.Selection::binding).toList(),
                    Objects.requireNonNull(onHandoff, "onHandoff"));
        }
    }

    private RunHandle openRun(RunPlan plan, List<Selection> selections, List<TestPool> pools,
            Consumer<RunHandle> onHandoff) throws Exception {
        var resources = new ResourceScope();
        var bindings = new LinkedHashMap<String, Object>();
        var sessions = new ArrayList<UserClient<?>>();
        try {
            var opened = new LinkedHashMap<String, Opened>();
            for (var selection : selections) {
                var id = selection.spec().providerId();
                if (!opened.containsKey(id)) {
                    opened.put(id, open(selection.provider(), resources));
                }
            }
            for (var selection : selections) {
                var spec = selection.spec();
                opened.get(spec.providerId()).bind(spec, resources, bindings, sessions);
            }
        } catch (Exception | Error failure) {
            try {
                resources.close();
            } catch (Exception | Error cleanup) {
                if (cleanup != failure) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        return runner.start(plan, resources, bindings, pools, sessions, onHandoff);
    }

    private Map<String, Selection> validate(List<? extends ClientSpec<?, ?>> clients) {
        var selections = new LinkedHashMap<String, Selection>();
        for (var spec : clients) {
            if (selections.containsKey(spec.name())) {
                throw new IllegalArgumentException("Duplicate client name: " + spec.name());
            }
            ProtocolProvider<?, ?> provider;
            try {
                provider = catalog.require(spec.providerId());
                var expected = provider instanceof SessionProvider<?, ?>
                        ? ClientAccess.VU_OWNER_ONLY
                        : ClientAccess.SHARED_CONCURRENT;
                if (provider.access() != expected) {
                    throw new IllegalArgumentException("Inconsistent client access for provider " + spec.providerId());
                }
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                throw new ClientValidationException(spec.name(), Field.PROVIDER, failure);
            }
            try {
                selections.put(spec.name(), prepare(provider, spec));
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                throw new ClientValidationException(spec.name(), Field.SETTINGS, failure);
            }
        }
        return selections;
    }

    private <S> Selection prepare(ProtocolProvider<?, S> provider, ClientSpec<?, ?> spec) {
        Class<?> clientType = Objects.requireNonNull(provider.clientType(), "Provider client type");
        Class<S> settingsType = Objects.requireNonNull(provider.settingsType(), "Provider settings type");
        if (!spec.clientType().isAssignableFrom(clientType)) {
            throw new IllegalArgumentException(
                    "Client '" + spec.name() + "' requires type " + spec.clientType().getName()
                            + ", provider declares " + clientType.getName());
        }
        if (!settingsType.isInstance(spec.settings())) {
            throw new IllegalArgumentException(
                    "Client '" + spec.name() + "' requires settings " + settingsType.getName()
                            + ", got " + spec.settings().getClass().getName());
        }

        var settings = settingsType.cast(provider.prepare(settingsType.cast(spec.settings()), codecs));
        provider.validate(Objects.requireNonNull(settings, "Prepared settings"));

        var prepared = new ClientSpec<>(spec.name(), spec.providerId(), spec.clientType(), settings);
        return new Selection(prepared, provider);
    }

    private static <C, S> Opened open(ProtocolProvider<C, S> provider, ResourceScope resources) throws Exception {
        if (provider instanceof SessionProvider<C, S> sessionProvider) {
            var transport = resources.register(sessionProvider.openTransport());
            return (spec, scope, shared, sessions) -> {
                var settings = provider.settingsType().cast(spec.settings());
                var factory = scope.register(transport.openFactory(spec.name(), settings));
                sessions.add(new UserClient<>(spec.name(), provider.clientType(), factory.client()));
            };
        }

        var transport = resources.register(provider.openTransport());
        return (spec, scope, shared, sessions) -> {
            var settings = provider.settingsType().cast(spec.settings());
            var handle = scope.register(transport.openClient(spec.name(), settings));
            shared.put(spec.name(), provider.clientType().cast(handle.client()));
        };
    }

    public enum Field {
        PROVIDER, SETTINGS
    }

    public static final class ClientValidationException extends IllegalArgumentException {
        private final String client;
        private final Field field;

        private ClientValidationException(String client, Field field, Throwable cause) {
            super(cause.getMessage(), cause);
            this.client = client;
            this.field = field;
        }

        public String client() {
            return client;
        }

        public Field field() {
            return field;
        }
    }

    private record Selection(ClientSpec<?, ?> spec, ProtocolProvider<?, ?> provider) {
    }

    @FunctionalInterface
    private interface Opened {
        void bind(ClientSpec<?, ?> spec, ResourceScope scope, Map<String, Object> shared,
                List<UserClient<?>> sessions) throws Exception;
    }
}
