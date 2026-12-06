package io.blaster.http.netty;

import java.time.Duration;
import java.util.Objects;

public record NettyHttpSettings(Duration connectTimeout, Duration exchangeTimeout,
                               int maxConnectionsPerOrigin, int maxPendingPerOrigin, TlsTrustStore trustStore) {
    public NettyHttpSettings {
        positive(connectTimeout, "Connect timeout");
        positive(exchangeTimeout, "Exchange timeout");
        if (maxConnectionsPerOrigin < 1 || maxPendingPerOrigin < 0) {
            throw new IllegalArgumentException("Expected a positive connection limit and a non-negative queue limit");
        }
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
