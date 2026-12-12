package io.blaster.http.netty.internal.wire;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.response.RawResponse;
import io.blaster.http.transport.TransportFailure.BodyLimit;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpDecoderConfig;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;

import static io.blaster.http.transport.TransportFailure.Reason.INVALID_HTTP_RESPONSE;
import static io.blaster.http.transport.TransportFailure.Reason.RESPONSE_INCOMPLETE;
import static io.blaster.http.transport.TransportFailure.Reason.RESPONSE_TOO_LARGE;
import static io.blaster.http.transport.TransportFailure.Reason.UNSUPPORTED_PROTOCOL_SWITCH;

public final class ResponseReader extends SimpleChannelInboundHandler<HttpObject> {
    private final int bodyLimit;
    final CompletableFuture<RawResponse> result = new CompletableFuture<>();
    private final ResponseBytes body = new ResponseBytes();
    private HttpHeaders headers;
    private int status;
    private long declared = -1;
    private long observed;
    private boolean informational;
    private boolean bodyless;
    private boolean closeDelimited;
    private boolean keepAlive;

    ResponseReader() {
        this(new NettyHttpSettings().maxResponseBodyBytes());
    }

    public ResponseReader(int bodyLimit) {
        this.bodyLimit = bodyLimit;
    }

    private static final class ResponseBytes extends ByteArrayOutputStream {
        RawResponse snapshot(int status, HttpHeaders headers) {
            return RawResponse.copyOf(status, headers, ByteBuffer.wrap(buf, 0, count));
        }
    }

    public static HttpClientCodec codec() {
        var config = new HttpDecoderConfig().setMaxInitialLineLength(4096)
                .setMaxHeaderSize(8192).setMaxChunkSize(8192).setValidateHeaders(true);
        return new HttpClientCodec(config, false, false);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, HttpObject message) throws IOException {
        if (result.isDone()) {
            return;
        }
        if (message.decoderResult().isFailure()) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, message.decoderResult().cause()));
            return;
        }
        if (message instanceof HttpResponse response) {
            begin(context, response);
        }
        if (!result.isDone() && message instanceof HttpContent content) {
            receive(context, content);
        }
    }

    private void begin(ChannelHandlerContext context, HttpResponse response) {
        if (status != 0 || informational) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
            return;
        }
        int code = response.status().code();
        if (code == 101) {
            fail(context, new ReadFailure(UNSUPPORTED_PROTOCOL_SWITCH, null));
            return;
        }
        if (code < 200) {
            informational = true;
            return;
        }
        try {
            status = code;
            bodyless = code == 204 || code == 304;

            var encodings = response.headers().getAll(HttpHeaderNames.TRANSFER_ENCODING);
            if (!encodings.isEmpty() && (encodings.size() != 1
                    || !encodings.getFirst().trim().equalsIgnoreCase("chunked"))) {
                fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
                return;
            }

            declared = bodyless || !encodings.isEmpty() ? -1 : HttpUtil.getContentLength(response, -1);
            if (declared > bodyLimit) {
                fail(context, new ReadFailure(RESPONSE_TOO_LARGE, null, new BodyLimit(bodyLimit, declared, null)));
                return;
            }
            closeDelimited = !bodyless && encodings.isEmpty() && declared == -1;
            keepAlive = !closeDelimited && HttpUtil.isKeepAlive(response);

            var grouped = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
            for (var header : response.headers()) {
                grouped.computeIfAbsent(header.getKey(), key -> new ArrayList<>()).add(header.getValue());
            }
            headers = HttpHeaders.of(grouped, (name, value) -> true);
        } catch (IllegalArgumentException cause) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, cause));
        }
    }

    private void receive(ChannelHandlerContext context, HttpContent content) throws IOException {
        boolean last = content instanceof LastHttpContent;
        if (informational) {
            if (content.content().isReadable()) {
                fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
            } else if (last) {
                informational = false;
            }
            return;
        }
        if (status == 0) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
            return;
        }
        observed += content.content().readableBytes();
        if (observed > bodyLimit) {
            fail(context, new ReadFailure(RESPONSE_TOO_LARGE, null, new BodyLimit(bodyLimit, null, observed)));
        } else if (bodyless && observed != 0) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
        } else {
            var bytes = content.content();
            bytes.getBytes(bytes.readerIndex(), body, bytes.readableBytes());
            if (last) {
                if (declared != -1 && observed != declared) {
                    fail(context, new ReadFailure(RESPONSE_INCOMPLETE, null));
                } else {
                    result.complete(body.snapshot(status, headers));
                }
            }
        }
    }

    public void whenComplete(BiConsumer<? super RawResponse, ? super Throwable> callback) {
        result.whenComplete(callback);
    }

    public boolean keepAlive() {
        return keepAlive;
    }

    boolean closeDelimited() {
        return closeDelimited;
    }

    private void fail(ChannelHandlerContext context, ReadFailure failure) {
        if (result.completeExceptionally(failure)) {
            context.close();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext context) {
        result.completeExceptionally(new ReadFailure(RESPONSE_INCOMPLETE, null));
        context.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
        fail(context, new ReadFailure(cause instanceof DecoderException ? INVALID_HTTP_RESPONSE : RESPONSE_INCOMPLETE,
                cause));
    }
}
