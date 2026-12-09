package io.blaster.http.response;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.Objects;

import tools.jackson.databind.JsonNode;

import static io.blaster.http.response.ResponseException.Phase.DECODE_TEXT;
import static io.blaster.http.response.ResponseException.Reason.UNSUPPORTED_CONTENT_ENCODING;

/** A snapshot of a complete HTTP response. */
public final class RawResponse {
    private final int status;
    private final HttpHeaders headers;
    private final byte[] body;
    private final JsonBody json = new JsonBody();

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

    public Response<String> asText() {
        requireIdentityEncoding(DECODE_TEXT);
        return text(TextDecoder.charset(headers.firstValue("Content-Type").orElse("")));
    }

    public Response<String> asText(Charset charset) {
        Objects.requireNonNull(charset, "charset");
        requireIdentityEncoding(DECODE_TEXT);
        return text(charset);
    }

    public Response<JsonNode> asJson() {
        return Response.of(status, headers, jsonTree().deepCopy());
    }

    public <T> Response<T> as(Class<T> type) {
        Objects.requireNonNull(type, "type");
        return Response.of(status, headers, JsonDecoder.map(jsonTree(), type));
    }

    /** Parses and validates this response as JSON without exposing its cached tree. */
    public void validateJson() {
        jsonTree();
    }

    JsonNode jsonTree() {
        return json.get(() -> JsonDecoder.decode(this));
    }

    private Response<String> text(Charset charset) {
        return Response.of(status, headers, TextDecoder.decode(ByteBuffer.wrap(body), charset));
    }

    void requireIdentityEncoding(ResponseException.Phase phase) {
        if (body.length == 0) {
            return;
        }
        for (String line : headers.allValues("Content-Encoding")) {
            for (String token : line.split(",", -1)) {
                if (!token.strip().equalsIgnoreCase("identity")) {
                    throw new ResponseException(UNSUPPORTED_CONTENT_ENCODING, phase,
                            "Unsupported Content-Encoding: " + token.strip(), null);
                }
            }
        }
    }

    InputStream openJsonBody() {
        int offset = body.length >= 3 && body[0] == (byte) 0xef && body[1] == (byte) 0xbb && body[2] == (byte) 0xbf
                ? 3
                : 0;
        return new ByteArrayInputStream(body, offset, body.length - offset);
    }
}
