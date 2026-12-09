package io.blaster.http.netty.internal.connection;

import java.io.IOException;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.net.ssl.TrustManagerFactory;

import io.blaster.http.netty.TlsTrustStore;

import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslProvider;

public final class TlsContexts {
    private TlsContexts() {
    }

    public static SslContext create(TlsTrustStore trust) {
        var builder = SslContextBuilder.forClient().sslProvider(SslProvider.JDK)
                .endpointIdentificationAlgorithm("HTTPS");
        try {
            if (trust != null) {
                builder.trustManager(load(trust));
            }
            return builder.build();
        } catch (IOException | GeneralSecurityException cause) {
            throw new IllegalArgumentException("Cannot initialize HTTP client TLS trust", cause);
        }
    }

    private static TrustManagerFactory load(TlsTrustStore trust) throws GeneralSecurityException, IOException {
        var store = KeyStore.getInstance("PKCS12");
        char[] password = trust.password();
        try (var input = Files.newInputStream(trust.path())) {
            store.load(input, password);
        } finally {
            Arrays.fill(password, '\0');
        }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return factory;
    }
}
