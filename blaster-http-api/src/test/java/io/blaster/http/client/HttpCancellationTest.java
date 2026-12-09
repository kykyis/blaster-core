package io.blaster.http.client;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.blaster.api.context.UserContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpCancellationTest {
    @Test
    void waitsForTheAdapterToSettleAndRestoresTheVirtualThreadFlag() throws Exception {
        var waiting = new CountDownLatch(1);
        var cancelling = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        var outcome = new CompletableFuture<ExchangeResult>();
        var context = new UserContext(UUID.randomUUID(), "http", 1);
        var client = new HttpClient((request, exchange) -> {
            waiting.countDown();
            return new ExchangeHandle(outcome, cancelling::countDown);
        });
        var action = client.get(URI.create("http://localhost")).send().asText();
        var user = Thread.ofVirtual().start(() -> {
            try {
                action.evaluate(context);
            } catch (InterruptedException expected) {
                interrupted.set(Thread.currentThread().isInterrupted());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
        try {
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            user.interrupt();
            assertTrue(cancelling.await(5, TimeUnit.SECONDS));
            assertFalse(user.join(java.time.Duration.ZERO));
            assertFalse(outcome.isCancelled());
        } finally {
            outcome.complete(new ExchangeResult.Failed(new TransportFailure(TransportFailure.Reason.CANCELLED,
                    TransportFailure.Phase.READ, null)));
        }
        assertTrue(user.join(java.time.Duration.ofSeconds(5)));
        assertTrue(interrupted.get());
    }
}
