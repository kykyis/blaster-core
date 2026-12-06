package io.blaster.http.netty;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;

final class OriginPool {
    private final EventLoop loop;
    private final Set<Channel> channels = new HashSet<>();
    private Channel idle;
    private boolean closed;

    OriginPool(EventLoop loop) {
        this.loop = loop;
    }

    EventLoop loop() {
        return loop;
    }

    void acquire(HttpExchange operation) {
        if (closed) {
            operation.shutdown();
            return;
        }
        var channel = idle;
        idle = null;
        if (channel != null && channel.isActive()) {
            operation.borrow(channel);
        } else {
            if (channel != null) {
                channel.close();
            }
            operation.openConnection();
        }
    }

    void opened(HttpExchange operation, Channel channel) {
        channels.add(channel);
        channel.closeFuture().addListener(ignored -> {
            channels.remove(channel);
            if (idle == channel) {
                idle = null;
            }
        });
    }

    void release(HttpExchange operation, Channel channel, boolean reusable) {
        if (channel == null) {
            return;
        }
        if (!closed && idle == null && reusable && channel.isActive()) {
            idle = channel;
        } else {
            channel.close();
        }
    }

    void close() {
        loop.execute(() -> {
            closed = true;
            idle = null;
            List.copyOf(channels).forEach(Channel::close);
        });
    }
}
