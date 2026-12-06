package io.blaster.http.netty;

import java.time.Duration;
import java.util.Objects;

public record NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                               int maxConnectionsPerOrigin, int maxPendingPerOrigin, TlsTrustStore trustStore,
                               Duration tlsHandshakeTimeout, int maxResponseBodyBytes, int maxOrigins) {
    private static final int DEFAULT_MAX_ORIGINS = 64;
    static final int DEFAULT_BODY_LIMIT = 1024 * 1024;

    public NettyHttpSettings {
        if (maxOrigins < 1) {
            throw new IllegalArgumentException("Maximum HTTP origin count must be positive");
        }
        if (maxResponseBodyBytes < 1) {
            throw new IllegalArgumentException("Maximum response body size must be positive");
        }
        positive(connectTimeout, "Connect timeout");
        positive(exchangeTimeout, "Exchange timeout");
        positive(tlsHandshakeTimeout, "TLS handshake timeout");
        if (maxConnectionsPerOrigin < 1 || maxPendingPerOrigin < 0) {
            throw new IllegalArgumentException("Expected a positive connection limit and a non-negative queue limit");
        }
    }

    public NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                             int maxConnectionsPerOrigin, int maxPendingPerOrigin, TlsTrustStore trustStore,
                             Duration tlsHandshakeTimeout, int maxResponseBodyBytes) {
        this(connectTimeout, exchangeTimeout, maxConnectionsPerOrigin, maxPendingPerOrigin,
                trustStore, tlsHandshakeTimeout, maxResponseBodyBytes, DEFAULT_MAX_ORIGINS);
    }

    public NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                             int maxConnectionsPerOrigin, int maxPendingPerOrigin, TlsTrustStore trustStore,
                             Duration tlsHandshakeTimeout) {
        this(connectTimeout, exchangeTimeout, maxConnectionsPerOrigin, maxPendingPerOrigin,
                trustStore, tlsHandshakeTimeout, DEFAULT_BODY_LIMIT);
    }

    public NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                             int maxConnectionsPerOrigin, int maxPendingPerOrigin, TlsTrustStore trustStore) {
        this(connectTimeout, exchangeTimeout, maxConnectionsPerOrigin, maxPendingPerOrigin,
                trustStore, Duration.ofSeconds(3));
    }

    public NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                             int maxConnectionsPerOrigin, int maxPendingPerOrigin) {
        this(connectTimeout, exchangeTimeout, maxConnectionsPerOrigin, maxPendingPerOrigin, null);
    }

    public NettyHttpSettings() {
        this(Duration.ofSeconds(1), Duration.ofSeconds(5), 4, 64);
    }

    private static void positive(Duration duration, String name) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        duration.toNanos();
    }
}
