package io.blaster.http;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.Set;

/** Immutable outgoing HTTP request. */
public final class HttpRequestSpec {
    private static final Set<String> MANAGED_HEADERS = Set.of("host", "content-length", "transfer-encoding", "expect");
    public enum Method {
        GET, POST
    }

    public record Header(String name, String value) {
        public Header {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            if (name.isEmpty() || !name.chars().allMatch(Header::tokenCharacter)) {
                throw new IllegalArgumentException("Invalid HTTP header name");
            }
            if (value.chars().anyMatch(c -> c != '\t' && (c < 32 || c == 127 || c > 255))) {
                throw new IllegalArgumentException("Invalid HTTP header value for " + name);
            }
        }

        private static boolean tokenCharacter(int c) {
            return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
        }
    }

    private final Method method;
    private final URI uri;
    private final List<Header> headers;
    private final byte[] body;

    private HttpRequestSpec(Builder builder) {
        this.method = builder.method;
        this.uri = builder.uri;
        this.headers = List.copyOf(builder.headers);
        this.body = builder.body;
    }

    public static Builder get(URI uri) {
        return new Builder(Method.GET, uri);
    }

    public static Builder post(URI uri) {
        return new Builder(Method.POST, uri);
    }

    public Method method() {
        return method;
    }

    public URI uri() {
        return uri;
    }

    public List<Header> headers() {
        return headers;
    }

    public byte[] bodyBytes() {
        return body.clone();
    }

    public String requestTarget() {
        String path = uri.getRawPath();
        String query = uri.getRawQuery();
        return (path.isEmpty() ? "/" : path) + (query == null ? "" : "?" + query);
    }

    public static final class Builder {
        private final Method method;
        private final URI uri;
        private final ArrayList<Header> headers = new ArrayList<>();
        private byte[] body = new byte[0];

        private Builder(Method method, URI uri) {
            Objects.requireNonNull(uri, "uri");
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) {
                throw new IllegalArgumentException("Expected an absolute HTTP URI with a valid host");
            }
            this.method = method;
            this.uri = URI.create(uri.toASCIIString());
        }

        public Builder header(String name, String value) {
            var header = new Header(name, value);
            if (MANAGED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("The HTTP transport manages the " + name + " header");
            }
            headers.add(header);
            return this;
        }

        public Builder body(byte[] bytes) {
            body = Objects.requireNonNull(bytes, "bytes").clone();
            return this;
        }

        public HttpRequestSpec build() {
            if (method == Method.GET && body.length != 0) {
                throw new IllegalArgumentException("A byte body is only supported for POST");
            }
            return new HttpRequestSpec(this);
        }
    }
}
