package io.blaster.http.request;

import java.net.IDN;
import java.net.URI;
import java.util.Locale;
import java.util.Objects;

import io.blaster.http.internal.request.HttpUri;

/** Normalized HTTP origin used for connections and Host headers. */
public record Origin(String scheme, String host, int port) {
    public Origin {
        scheme = Objects.requireNonNull(scheme, "scheme").toLowerCase(Locale.ROOT);
        host = Objects.requireNonNull(host, "host").toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || host.isEmpty() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid HTTP origin");
        }
    }

    public static Origin from(URI uri) {
        URI target = HttpUri.absolute(uri);
        String scheme = target.getScheme().toLowerCase(Locale.ROOT);
        String host = target.getHost();
        if (host.startsWith("[")) {
            host = host.substring(1, host.length() - 1);
        } else {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
        }
        return new Origin(scheme, host, target.getPort() < 0 ? defaultPort(scheme) : target.getPort());
    }

    public String hostHeader() {
        String authority = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        return port == defaultPort(scheme) ? authority : authority + ":" + port;
    }

    private static int defaultPort(String scheme) {
        return scheme.equals("https") ? 443 : 80;
    }
}
