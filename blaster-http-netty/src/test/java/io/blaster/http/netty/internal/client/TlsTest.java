package io.blaster.http.netty.internal.client;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.TlsTrustStore;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TlsTest {
    private static final String PASSWORD = "test-pass";
    private static SSLContext serverContext;
    private static TlsTrustStore trustStore;

    @BeforeAll
    static void generateCertificates(@TempDir Path temp) throws Exception {
        Path keyStore = temp.resolve("server.p12");
        Path certificate = temp.resolve("server.cert");
        Path trust = temp.resolve("client.p12");
        keytool(temp, "-genkeypair", "-alias", "server", "-dname", "CN=api.blaster.test",
                "-ext", "SAN=DNS:api.blaster.test", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", keyStore.toString(), "-storepass", PASSWORD);
        keytool(temp, "-exportcert", "-alias", "server", "-keystore", keyStore.toString(),
                "-storepass", PASSWORD, "-file", certificate.toString());
        keytool(temp, "-importcert", "-noprompt", "-alias", "server", "-storetype", "PKCS12",
                "-keystore", trust.toString(), "-storepass", PASSWORD, "-file", certificate.toString());
        trustStore = new TlsTrustStore(trust, PASSWORD.toCharArray());

        configureServerContext(keyStore);
    }

    private static void configureServerContext(Path keyStore) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStore)) {
            store.load(input, PASSWORD.toCharArray());
        }
        var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(store, PASSWORD.toCharArray());
        serverContext = SSLContext.getInstance("TLS");
        serverContext.init(factory.getKeyManagers(), null, null);
    }

    @Test
    void acceptsTheConfiguredTrustStoreAndMatchesTheOriginalDnsName() throws Exception {
        try (var transport = client(trustStore); var server = listen()) {
            var attempts = new AttemptCounter();
            var exchange = transport.exchange(target(server, "api.blaster.test"), context(attempts));
            try (var socket = (SSLSocket) server.accept()) {
                socket.setSoTimeout(5000);
                assertTrue(Loopback.request(socket).stream()
                        .anyMatch(line -> line.equalsIgnoreCase("Host: api.blaster.test:" + server.getLocalPort())));
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok");
                var response = assertInstanceOf(ExchangeResult.Success.class,
                        exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals("ok", response.response().asText().body());
                assertEquals(1, attempts.count());
            }
        }
    }

    @Test
    void rejectsWrongHostAndUntrustedCertificatesBeforeWritingHttp() throws Exception {
        reject("wrong.blaster.test", trustStore);
        reject("api.blaster.test", null);
    }

    @Test
    void validatesTrustStoreAtClientOpening(@TempDir Path temp) {
        var invalid = new TlsTrustStore(temp.resolve("missing.p12"), PASSWORD.toCharArray());
        assertThrows(IllegalArgumentException.class, () -> client(invalid));
    }

    private static void reject(String name, TlsTrustStore trust) throws Exception {
        try (var transport = client(trust); var server = listen()) {
            var attempts = new AttemptCounter();
            var exchange = transport.exchange(target(server, name), context(attempts));
            try (var socket = (SSLSocket) server.accept()) {
                socket.setSoTimeout(5000);
                assertThrows(IOException.class, socket::startHandshake);
                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.TLS_HANDSHAKE_FAILED, failure.reason());
                assertEquals(TransportFailure.Phase.TLS, failure.phase());
                assertEquals(0, attempts.count());
            }
        }
    }

    private static TransportClient client(TlsTrustStore trust) {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 4, 64, trust);
        return new TransportClient(new NioResources(1), (loop, origin) -> loop.newSucceededFuture(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), origin.port())), null, settings);
    }

    private static SSLServerSocket listen() throws IOException {
        var socket = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 16, InetAddress.getLoopbackAddress());
        socket.setSoTimeout(5000);
        return socket;
    }

    private static HttpRequestSpec target(SSLServerSocket server, String name) {
        return HttpRequestSpec.get(URI.create("https://" + name + ":" + server.getLocalPort() + "/")).build();
    }

    private static ExchangeContext context(AttemptCounter attempts) {
        return new ExchangeContext(Optional.empty(), System::nanoTime, attempts);
    }

    private static void keytool(Path temp, String... arguments) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path executable = Files.exists(bin.resolve("keytool")) ? bin.resolve("keytool") : bin.resolve("keytool.exe");
        var command = new ArrayList<String>();
        command.add(executable.toString());
        command.addAll(List.of(arguments));
        Path log = temp.resolve("keytool.log");
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("keytool timed out");
        }
        assertEquals(0, process.exitValue(), () -> {
            try {
                return Files.readString(log);
            } catch (IOException error) {
                return error.toString();
            }
        });
    }
}
