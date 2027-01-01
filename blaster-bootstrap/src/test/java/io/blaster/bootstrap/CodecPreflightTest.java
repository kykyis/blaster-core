package io.blaster.bootstrap;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecProvider;
import io.blaster.spi.CodecResolver;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class CodecPreflightTest {
    private final RunPlan plan = new RunPlan(List.of(new ScenarioPlan("demo", user -> action("read", context -> {
        assertEquals("hello", context.client("client", String.class));
        return true;
    }))),
            new RunSettings("demo", 1));

    @Test
    void discoversThePackagedCodecAndPassesItToTheProtocolAtOpen() throws Exception {
        try (var loader = fixtureLoader()) {
            var protocol = new RecordingProtocol();
            var bootstrap = bootstrapWithContextLoader(protocol, loader);
            var prepared = bootstrap.preflight(plan, List.of(spec("test-utf8", false)));

            assertEquals(0, protocol.opens);
            var handle = prepared.start();
            assertEquals(RunOutcome.Status.COMPLETED,
                    handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS).status());
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertEquals(1, protocol.opens);
            assertEquals("hello", protocol.roundTrip);
        }
    }

    @Test
    void rejectsUnknownIdsAndMismatchedTypesBeforeOpening() throws Exception {
        try (var loader = fixtureLoader()) {
            var protocol = new RecordingProtocol();
            var bootstrap = bootstrap(protocol, CodecCatalog.discover(loader));

            assertThrows(IllegalArgumentException.class,
                    () -> bootstrap.preflight(plan, List.of(spec("missing", false))));
            assertThrows(IllegalArgumentException.class,
                    () -> bootstrap.preflight(plan, List.of(spec("test-utf8", true))));
            assertEquals(0, protocol.opens);
        }
    }

    @Test
    void rejectsDuplicateCodecIds() throws Exception {
        try (var loader = fixtureLoader()) {
            var provider = ServiceLoader.load(CodecProvider.class, loader).findFirst().orElseThrow();

            assertSame(loader, provider.getClass().getClassLoader());
            var failure = assertThrows(IllegalArgumentException.class, () -> CodecCatalog.of(provider, provider));
            assertTrue(failure.getMessage().contains("Duplicate"));
        }
    }

    private static URLClassLoader fixtureLoader() throws Exception {
        var jar = Path.of(System.getProperty("blaster.protocol.provider.jar")).toUri().toURL();
        return new URLClassLoader(new URL[]{jar}, CodecProvider.class.getClassLoader());
    }

    private static Bootstrap bootstrap(RecordingProtocol protocol, CodecCatalog codecs) {
        return new Bootstrap(new Runner(), ProviderCatalog.of(protocol),
                io.blaster.spi.data.DataProviderCatalog.of(), codecs);
    }

    private static Bootstrap bootstrapWithContextLoader(RecordingProtocol protocol, ClassLoader loader) {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(loader);
            return new Bootstrap(new Runner(), ProviderCatalog.of(protocol));
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static ClientSpec<String, Settings> spec(String id, boolean wrongType) {
        return new ClientSpec<>("client", "recording", String.class, new Settings(id, wrongType, null));
    }

    private record Settings(String id, boolean wrongType, Codec<String> codec) {
    }

    private static final class RecordingProtocol implements ProtocolProvider<String, Settings> {
        private int opens;
        private String roundTrip;

        @Override
        public String id() {
            return "recording";
        }

        @Override
        public Class<String> clientType() {
            return String.class;
        }

        @Override
        public Class<Settings> settingsType() {
            return Settings.class;
        }

        @Override
        public Settings prepare(Settings settings, CodecResolver codecs) {
            if (settings.wrongType()) {
                codecs.require(settings.id(), Integer.class, 1024, 1024);
            }

            var codec = codecs.require(settings.id(), String.class, 1024, 1024);
            return new Settings(settings.id(), false, codec);
        }

        @Override
        public TransportScope<String, Settings> openTransport() {
            opens++;
            return new TransportScope<>() {
                @Override
                public ClientHandle<String> openClient(String name, Settings settings) throws Exception {
                    roundTrip = settings.codec().decode(settings.codec().encode("hello"));
                    return new ClientHandle<>(roundTrip, () -> {
                    });
                }

                @Override
                public void close() {
                }
            };
        }
    }
}
