package io.blaster.http;

import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.Objects;

/** A snapshot of a complete HTTP response. */
public final class RawResponse {
    private final int status;
    private final HttpHeaders headers;
    private final byte[] body;

    private RawResponse(int status, HttpHeaders headers, byte[] body) {
        this.status = status;
        this.headers = Objects.requireNonNull(headers, "headers");
        this.body = body;
    }

    /** Copies the bytes between the buffer's position and limit. */
    public static RawResponse copyOf(int status, HttpHeaders headers, ByteBuffer body) {
        var remaining = Objects.requireNonNull(body, "body").duplicate();
        byte[] snapshot = new byte[remaining.remaining()];
        remaining.get(snapshot);
        return new RawResponse(status, headers, snapshot);
    }

    public int status() {
        return status;
    }

    public HttpHeaders headers() {
        return headers;
    }

    public byte[] bodyBytes() {
        return body.clone();
    }
}
