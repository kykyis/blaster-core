package io.blaster.http.client;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

import io.blaster.http.internal.request.HttpUri;

public record HttpClientSettings(URI baseUrl, Duration requestTimeout, Duration connectTimeout,
                                 Duration tlsHandshakeTimeout, int maxConnectionsPerOrigin,
                                 int maxPendingAcquiresPerOrigin, int maxResponseBodyBytes,
                                 int maxOrigins, TrustStore trustStore) {
    public HttpClientSettings {
        baseUrl = HttpUri.base(baseUrl);
        positive(requestTimeout, "Request timeout");
        positive(connectTimeout, "Connect timeout");
        positive(tlsHandshakeTimeout, "TLS handshake timeout");
        if (maxConnectionsPerOrigin < 1 || maxPendingAcquiresPerOrigin < 0
                || maxResponseBodyBytes < 1 || maxOrigins < 1) {
            throw new IllegalArgumentException("HTTP capacity limits must be positive and queue capacity non-negative");
        }
    }

    public HttpClientSettings(URI baseUrl) {
        this(baseUrl, Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(3),
                4, 64, 1024 * 1024, 64, null);
    }

    private static void positive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        try {
            if (duration.toNanos() < 1) {
                throw new IllegalArgumentException(name + " must be positive");
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(name + " is too large", e);
        }
    }

    /** File contents are read when opening the client. */
    public record TrustStore(Path path, char[] password) {
        public TrustStore {
            Objects.requireNonNull(path, "path");
            password = Objects.requireNonNull(password, "password").clone();
        }

        @Override
        public char[] password() {
            return password.clone();
        }
    }
}
