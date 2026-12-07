package io.blaster.http.response;

import java.net.http.HttpHeaders;
import java.util.Objects;

/** HTTP metadata and a typed representation of the body. */
public record Response<T>(int status, HttpHeaders headers, T body) {
    public Response {
        Objects.requireNonNull(headers, "headers");
    }

    public static <T> Response<T> of(int status, HttpHeaders headers, T body) {
        return new Response<>(status, headers, body);
    }
}
