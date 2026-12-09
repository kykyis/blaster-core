package io.blaster.example.http;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PackagedProviderTest {
    @Test
    void discoversThePackagedAdapterAndRunsTheStarterAgainstLoopback() throws Exception {
        var provider = ProviderCatalog.discover(getClass().getClassLoader()).require("http");
        assertTrue(provider.getClass().getProtectionDomain().getCodeSource().getLocation().getPath()
                .endsWith("blaster-http-netty.jar"));
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            var handle = HttpStarter.start(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/api"));
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                var input = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                assertEquals("GET /api/health HTTP/1.1", input.readLine());
                String header;
                while ((header = input.readLine()) != null && !header.isEmpty()) {
                    // Drain the headers before sending the response.
                }
                socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                                .getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();
            }
            var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertEquals(1, outcome.actionCounts().succeeded());
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void rejectsDuplicateAndBrokenServiceRegistrations(@TempDir Path temp) throws Exception {
        var descriptor = temp.resolve("META-INF/services/" + ProtocolProvider.class.getName());
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, Duplicate.class.getName());
        try (var loader = new URLClassLoader(new URL[]{temp.toUri().toURL()}, getClass().getClassLoader())) {
            var failure = assertThrows(IllegalArgumentException.class, () -> ProviderCatalog.discover(loader));
            assertTrue(failure.getMessage().contains("NettyHttpProvider"));
            assertTrue(failure.getMessage().contains(Duplicate.class.getName()));
        }
        Files.writeString(descriptor, "missing.InvalidProvider");
        try (var loader = new URLClassLoader(new URL[]{temp.toUri().toURL()}, getClass().getClassLoader())) {
            assertTrue(assertThrows(IllegalStateException.class, () -> ProviderCatalog.discover(loader))
                    .getMessage().contains("missing.InvalidProvider"));
        }
    }

    public static final class Duplicate implements ProtocolProvider<HttpClient, HttpClientSettings> {
        public String id() {
            return "http";
        }
        public Class<HttpClient> clientType() {
            return HttpClient.class;
        }
        public Class<HttpClientSettings> settingsType() {
            return HttpClientSettings.class;
        }
        public TransportScope<HttpClient, HttpClientSettings> openTransport() {
            throw new AssertionError("Discovery must not open a transport");
        }
    }
}
