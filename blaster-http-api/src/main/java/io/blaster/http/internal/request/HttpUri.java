package io.blaster.http.internal.request;

import java.net.IDN;
import java.net.URI;
import java.util.Objects;

public final class HttpUri {
    private HttpUri() {
    }

    public static URI absolute(URI uri) {
        Objects.requireNonNull(uri, "uri");
        String scheme = uri.getScheme();
        String authority = uri.getRawAuthority();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)
                || authority == null || uri.getRawUserInfo() != null || authority.indexOf('@') >= 0
                || authority.endsWith(":") || uri.getRawFragment() != null) {
            throw invalid();
        }
        if (uri.getHost() == null) {
            uri = internationalHost(uri, authority);
        }
        if (uri.getHost() == null || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw invalid();
        }
        return URI.create(uri.toASCIIString());
    }

    private static URI internationalHost(URI uri, String authority) {
        if (authority.chars().allMatch(c -> c < 128) || authority.indexOf('%') >= 0) {
            throw invalid();
        }
        int separator = authority.lastIndexOf(':');
        String host = separator < 0 ? authority : authority.substring(0, separator);
        String port = separator < 0 ? "" : authority.substring(separator);
        String query = uri.getRawQuery();
        return URI.create(uri.getScheme() + "://" + IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
                + port + uri.getRawPath() + (query == null ? "" : "?" + query));
    }

    public static URI base(URI uri) {
        URI base = absolute(uri);
        if (base.getRawQuery() != null) {
            throw new IllegalArgumentException("An HTTP base URL must not contain a query");
        }
        return base.getRawPath().endsWith("/") ? base : URI.create(base + "/");
    }

    public static URI resolve(URI base, URI reference) {
        Objects.requireNonNull(reference, "reference");
        if (reference.isAbsolute()) {
            return absolute(reference);
        }
        if (base == null || reference.getRawAuthority() != null || reference.toString().startsWith("//")
                || reference.getRawFragment() != null) {
            throw invalid();
        }
        return absolute(base.resolve(reference));
    }

    public static String queryPair(String name, String value) {
        return QueryEncoding.encode(name) + "=" + QueryEncoding.encode(value);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Expected an HTTP(S) URI with a valid host, port, and request path");
    }
}
