package io.blaster.http.netty.internal.wire;

import io.blaster.http.request.HttpRequestSpec;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;

public final class RequestWriter {
    private RequestWriter() {
    }

    public static FullHttpRequest encode(HttpRequestSpec request) {
        byte[] body = request.bodyBytes();
        var outgoing = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.valueOf(request.method().name()),
                request.requestTarget(), Unpooled.wrappedBuffer(body));
        try {
            outgoing.headers().set(HttpHeaderNames.HOST, request.origin().hostHeader());
            for (var header : request.headers()) {
                outgoing.headers().add(header.name(), header.value());
            }
            if (!outgoing.headers().contains(HttpHeaderNames.ACCEPT_ENCODING)) {
                outgoing.headers().set(HttpHeaderNames.ACCEPT_ENCODING, HttpHeaderValues.IDENTITY);
            }
            if (request.method() == HttpRequestSpec.Method.POST) {
                outgoing.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, body.length);
            }
            return outgoing;
        } catch (RuntimeException | Error cause) {
            outgoing.release();
            throw cause;
        }
    }
}
