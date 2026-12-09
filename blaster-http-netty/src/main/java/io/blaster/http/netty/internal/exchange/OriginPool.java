package io.blaster.http.netty.internal.exchange;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

import io.blaster.http.netty.internal.shutdown.CloseFailures;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.TransportFailure.Reason;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;

public final class OriginPool {
    private final EventLoop loop;
    private final int maxConnections;
    private final int maxPending;
    private final Set<Channel> channels = new HashSet<>();
    private final Set<HttpExchange> opening = new HashSet<>();
    private final Deque<Channel> idle = new ArrayDeque<>();
    private final Deque<HttpExchange> waiting = new ArrayDeque<>();
    private volatile boolean closing;
    private boolean drainScheduled;

    public OriginPool(EventLoop loop, int maxConnections, int maxPending) {
        this.loop = loop;
        this.maxConnections = maxConnections;
        this.maxPending = maxPending;
    }

    EventLoop loop() {
        return loop;
    }

    void acquire(HttpExchange operation) {
        if (closing) {
            operation.shutdown();
            return;
        }
        if (waiting.isEmpty() && tryAdmit(operation)) {
            return;
        }
        if (waiting.size() == maxPending) {
            operation.queueFull();
            return;
        }
        waiting.addLast(operation);
        scheduleDrain();
    }

    private boolean tryAdmit(HttpExchange operation) {
        if (!operation.mayProceed()) {
            return true;
        }
        while (!idle.isEmpty()) {
            var channel = idle.removeFirst();
            if (channel.isActive()) {
                operation.borrow(channel);
                return true;
            }
            channel.close();
        }
        if (channels.size() + opening.size() >= maxConnections) {
            return false;
        }
        opening.add(operation);
        operation.openConnection();
        return true;
    }

    void opened(HttpExchange operation, Channel channel) {
        opening.remove(operation);
        channels.add(channel);
        channel.closeFuture().addListener(ignored -> {
            channels.remove(channel);
            idle.remove(channel);
            scheduleDrain();
        });
    }

    void release(HttpExchange operation, Channel channel, boolean reusable) {
        waiting.remove(operation);
        opening.remove(operation);
        if (channel != null) {
            if (!closing && reusable && channel.isActive()) {
                idle.addLast(channel);
            } else {
                channel.close();
            }
        }
        scheduleDrain();
    }

    private void scheduleDrain() {
        if (!closing && !drainScheduled && !waiting.isEmpty()) {
            drainScheduled = true;
            loop.execute(this::drain);
        }
    }

    private void drain() {
        drainScheduled = false;
        while (!closing && !waiting.isEmpty()) {
            var next = waiting.removeFirst();
            if (!tryAdmit(next)) {
                waiting.addFirst(next);
                return;
            }
        }
    }

    boolean isClosing() {
        return closing;
    }

    public synchronized void stopAdmission() {
        closing = true;
    }

    synchronized Reason admitWrite(long deadline, LongSupplier clock, AttemptCounter attempts) {
        if (clock.getAsLong() - deadline >= 0) {
            return Reason.TIMEOUT;
        }
        if (closing) {
            return Reason.TRANSPORT_CLOSED;
        }
        attempts.record();
        return null;
    }

    public CompletableFuture<Void> close() {
        stopAdmission();
        var outcome = new CompletableFuture<Void>();
        try {
            loop.execute(() -> {
                idle.clear();
                waiting.clear();
                var closingChannels = new ArrayList<CompletableFuture<Void>>();
                for (Channel channel : List.copyOf(channels)) {
                    var closed = new CompletableFuture<Void>();
                    closingChannels.add(closed);
                    try {
                        channel.close().addListener(future -> {
                            if (future.isSuccess()) {
                                closed.complete(null);
                            } else {
                                closed.completeExceptionally(future.cause());
                            }
                        });
                    } catch (RuntimeException | Error cause) {
                        closed.completeExceptionally(cause);
                    }
                }
                CompletableFuture.allOf(closingChannels.toArray(CompletableFuture<?>[]::new))
                        .whenComplete((done, error) -> {
                            var failures = new CloseFailures();
                            closingChannels.forEach(stage -> failures.run(stage::join));
                            failures.complete(outcome);
                        });
            });
        } catch (RuntimeException cause) {
            outcome.completeExceptionally(cause);
        }
        return outcome;
    }
}
