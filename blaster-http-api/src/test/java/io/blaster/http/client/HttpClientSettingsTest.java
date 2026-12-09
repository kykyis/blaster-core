package io.blaster.http.client;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpClientSettingsTest {
    @Test
    void validatesSettingsWithoutReadingTrustStoresOrOpeningTransport() throws Exception {
        var defaults = new HttpClientSettings(URI.create("http://localhost/api"));
        assertEquals(URI.create("http://localhost/api/"), defaults.baseUrl());
        assertEquals(Duration.ofSeconds(5), defaults.requestTimeout());
        assertEquals(Duration.ofSeconds(1), defaults.connectTimeout());
        assertEquals(Duration.ofSeconds(3), defaults.tlsHandshakeTimeout());
        assertEquals(4, defaults.maxConnectionsPerOrigin());
        assertEquals(64, defaults.maxPendingAcquiresPerOrigin());
        assertEquals(1048576, defaults.maxResponseBodyBytes());

        assertThrows(IllegalArgumentException.class, () -> new HttpClientSettings(URI.create("http://localhost?x")));
        assertThrows(IllegalArgumentException.class, () -> settings(Duration.ZERO, 4, 0, 100, null));
        assertThrows(IllegalArgumentException.class, () -> settings(Duration.ofSeconds(1), 0, 0, 100, null));
        assertThrows(IllegalArgumentException.class, () -> settings(Duration.ofSeconds(1), 4, -1, 100, null));
        assertThrows(IllegalArgumentException.class, () -> settings(Duration.ofSeconds(1), 4, 0, 0, null));
        assertThrows(NullPointerException.class, () -> new HttpClientSettings.TrustStore(Path.of("test.p12"), null));

        var unloaded = settings(Duration.ofSeconds(1), 4, 0, 100,
                new HttpClientSettings.TrustStore(Path.of("not-opened.p12"), new char[0]));
        var provider = new Stub();
        provider.validate(unloaded);
        try (var scope = provider.openTransport(); var client = scope.openClient("orders", unloaded)) {
            assertInstanceOf(HttpClient.class, client.client());
        }
    }

    private static HttpClientSettings settings(Duration timeout, int connections, int pending, int bytes,
            HttpClientSettings.TrustStore trust) {
        return new HttpClientSettings(URI.create("https://localhost"), timeout, Duration.ofSeconds(1),
                Duration.ofSeconds(3), connections, pending, bytes, 2, trust);
    }

    private static final class Stub implements ProtocolProvider<HttpClient, HttpClientSettings> {
        public String id() {
            return "test";
        }
        public Class<HttpClient> clientType() {
            return HttpClient.class;
        }
        public Class<HttpClientSettings> settingsType() {
            return HttpClientSettings.class;
        }
        public TransportScope<HttpClient, HttpClientSettings> openTransport() {
            return new TransportScope<>() {
                public ClientHandle<HttpClient> openClient(String name, HttpClientSettings settings) {
                    return new ClientHandle<>(new HttpClient((request, context) -> fail())
                            .withBaseUrl(settings.baseUrl()), () -> {
                            });
                }
                public void close() {
                }
            };
        }
    }
}
