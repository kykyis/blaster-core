package io.blaster.http.netty;

import java.nio.file.Path;
import java.util.Objects;

/** An optional PKCS#12 trust store for one HTTP client. */
public record TlsTrustStore(Path path, char[] password) {
    public TlsTrustStore {
        Objects.requireNonNull(path, "path");
        password = Objects.requireNonNull(password, "password").clone();
    }

    @Override
    public char[] password() {
        return password.clone();
    }
}
