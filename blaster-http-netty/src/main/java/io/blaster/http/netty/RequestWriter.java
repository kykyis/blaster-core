package io.blaster.http.netty;

import io.blaster.http.HttpRequestSpec;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;

final class RequestWriter {
    private RequestWriter() {
    }

    static FullHttpRequest encode(HttpRequestSpec request) {
        var outgoing = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, request.requestTarget());
        String host = request.uri().getHost();
        int port = request.uri().getPort();
        outgoing.headers().set(HttpHeaderNames.HOST, port < 0 || port == 80 ? host : host + ":" + port);
        outgoing.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        return outgoing;
    }
}
