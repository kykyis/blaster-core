package io.blaster.bootstrap;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Set;

import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PackagedDataProviderTest {
    @Test
    void discoversTheSeparateJarAndCombinesItWithExplicitProvidersWithoutOpening() throws Exception {
        var explicit = provider("explicit");
        var jar = Path.of(System.getProperty("blaster.data.provider.jar")).toUri().toURL();
        try (var loader = new URLClassLoader(new URL[]{jar}, DataProvider.class.getClassLoader())) {
            var catalog = DataProviderCatalog.discover(loader, explicit);
            assertSame(explicit, catalog.require("explicit"));
            assertSame(loader, catalog.require("memory").getClass().getClassLoader());
            var unknown = assertThrows(IllegalArgumentException.class, () -> catalog.require("absent"));
            assertTrue(unknown.getMessage().contains("Unknown"));
            var duplicate = assertThrows(IllegalArgumentException.class,
                    () -> DataProviderCatalog.discover(loader, provider("memory")));
            assertTrue(duplicate.getMessage().contains("Duplicate"));
        }
    }

    private static DataProvider<String> provider(String id) {
        return new DataProvider<>() {
            public String id() {
                return id;
            }
            public Class<String> settingsType() {
                return String.class;
            }
            public Set<Capability> capabilities() {
                return Set.of(Capability.CURSOR);
            }
            public DataCursor open(String settings, DataSchema schema) {
                return fail("Discovery must not open a cursor");
            }
        };
    }
}
