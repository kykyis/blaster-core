package io.blaster.architecture.fixtures;

import io.blaster.http.netty.NettyHttpTransport;

import io.netty.bootstrap.Bootstrap;
import org.HdrHistogram.Histogram;
import tools.jackson.databind.JsonNode;

public final class DependencyFixtures {
    public static class AdapterReference {
        NettyHttpTransport transport;
    }

    public static class NettyCall {
        void configure(Bootstrap bootstrap) {
            bootstrap.validate();
        }
    }

    public static class JsonAccess {
        JsonNode node;
    }

    public static class HistogramAccess {
        Histogram histogram;
    }
}
