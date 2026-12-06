package io.blaster.http.netty;

import java.util.concurrent.CompletableFuture;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;

import static io.blaster.http.transport.TransportFailure.Reason.INVALID_HTTP_RESPONSE;
import static io.blaster.http.transport.TransportFailure.Reason.RESPONSE_INCOMPLETE;

final class ResponseReader extends SimpleChannelInboundHandler<HttpObject> {
    final CompletableFuture<Integer> result = new CompletableFuture<>();
    private int status;
    private long declared = -1;
    private long observed;

    static HttpClientCodec codec() {
        return new HttpClientCodec();
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, HttpObject message) {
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
        try {
            status = response.status().code();
            declared = HttpUtil.getContentLength(response, -1);
        } catch (IllegalArgumentException cause) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, cause));
        }
    }

    private void receive(ChannelHandlerContext context, HttpContent content) {
        if (status == 0) {
            fail(context, new ReadFailure(INVALID_HTTP_RESPONSE, null));
            return;
        }
        observed += content.content().readableBytes();
        if (content instanceof LastHttpContent) {
            if (declared != -1 && observed != declared) {
                fail(context, new ReadFailure(RESPONSE_INCOMPLETE, null));
            } else {
                result.complete(status);
            }
        }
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
