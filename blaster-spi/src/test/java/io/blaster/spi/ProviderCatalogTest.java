package io.blaster.spi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProviderCatalogTest {
    @Test
    void discoversTheServiceWithoutOpeningResourcesAndReportsAnUnknownId() {
        var catalog = ProviderCatalog.discover(getClass().getClassLoader());
        assertInstanceOf(TestProvider.class, catalog.require("test"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> catalog.require("missing"))
                .getMessage().contains("missing"));
    }

    @Test
    void duplicateIdsIdentifyBothImplementations() {
        var duplicate = new TestProvider() {
        };
        var error = assertThrows(IllegalArgumentException.class,
                () -> ProviderCatalog.of(new TestProvider(), duplicate));
        assertTrue(error.getMessage().contains(TestProvider.class.getName()));
        assertTrue(error.getMessage().contains(duplicate.getClass().getName()));
    }
}
