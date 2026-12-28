package io.blaster.bootstrap;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.spi.ClientAccess;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.SessionProvider;
import io.blaster.spi.SessionTransport;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SessionDiscoveryTest {
    private final RunPlan plan = new RunPlan(List.of(new ScenarioPlan("demo", user -> fail())),
            new RunSettings("demo", 1));
    private final ClientSpec<Thread, Integer> spec = new ClientSpec<>("owner", "session", Thread.class, 1);

    @Test
    void discoversBothAccessModesFromPackagedServices() throws Exception {
        var jar = Path.of(System.getProperty("blaster.protocol.provider.jar")).toUri().toURL();

        try (var loader = new URLClassLoader(new URL[]{jar}, getClass().getClassLoader())) {
            var catalog = ProviderCatalog.discover(loader);
            var provider = catalog.require("session");
            assertSame(loader, provider.getClass().getClassLoader());
            assertEquals(ClientAccess.VU_OWNER_ONLY, provider.access());
            assertEquals(ClientAccess.SHARED_CONCURRENT, catalog.require("test").access());

            new Bootstrap(new Runner(), catalog).preflight(plan, List.of(spec));
        }
    }

    @Test
    void rejectsSharedAccessOnSessionProviderBeforeOpening() {
        var invalid = new SessionProvider<Thread, Integer>() {
            public String id() {
                return "session";
            }

            public Class<Thread> clientType() {
                return Thread.class;
            }

            public Class<Integer> settingsType() {
                return Integer.class;
            }

            public ClientAccess access() {
                return ClientAccess.SHARED_CONCURRENT;
            }

            public SessionTransport<Thread, Integer> openTransport() {
                return fail("Preflight opened a transport");
            }
        };

        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(invalid));
        var error = assertThrows(Bootstrap.ClientValidationException.class,
                () -> bootstrap.preflight(plan, List.of(spec)));
        assertEquals(Bootstrap.Field.PROVIDER, error.field());
    }
}
