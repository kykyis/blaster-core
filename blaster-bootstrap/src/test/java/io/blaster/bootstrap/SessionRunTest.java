package io.blaster.bootstrap;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.context.UserContext;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.SessionContext;
import io.blaster.spi.SessionFactory;
import io.blaster.spi.SessionProvider;
import io.blaster.spi.SessionTransport;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class SessionRunTest {
    private final Sessions provider = new Sessions();
    private final Bootstrap bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
    private final ClientSpec<Session, Integer> first = new ClientSpec<>("one", "session", Session.class, 1);

    @Test
    void bindsBeforeSetupAndReusesOnlyWithinTheOwner() throws Exception {
        var users = new ConcurrentHashMap<Long, Session>();
        var hooks = new Lifecycle<UserContext, VuResult>(
                user -> users.put(user.vuId(), user.client("one", Session.class)),
                (user, result) -> user.client("one", Session.class).use());
        var scenario = new ScenarioPlan("pair", user -> action("use", context -> {
            var session = context.client("one", Session.class);
            assertSame(users.get(user.vuId()), session);
            session.use();
            return true;
        }), Lifecycle.none(), hooks);

        var settings = new RunSettings("pair", 2, 2, new IterationPolicy(2, null));
        var handle = bootstrap.start(new RunPlan(List.of(scenario), settings), List.of(first));
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(4, result.actionCounts().succeeded());
        assertEquals(2, users.size());
        assertEquals(2, users.values().stream().map(Session::owner).distinct().count());
        assertTrue(users.values().stream().allMatch(session -> !session.owner().isAlive()));
        assertEquals(List.of("session one", "session one", "factory one", "transport"), provider.closed);
        assertTrue(result.cleanupFailures().isEmpty());
    }

    @Test
    void failedSecondSessionClosesFirstOnOwnerWithoutStartingHooksOrIterations() throws Exception {
        var calls = new AtomicInteger();
        var hooks = new Lifecycle<UserContext, VuResult>(user -> calls.incrementAndGet(),
                (user, result) -> calls.incrementAndGet());
        var scenario = new ScenarioPlan("single", user -> fail(), Lifecycle.none(), hooks);
        var broken = new ClientSpec<>("two", "session", Session.class, -1);

        var plan = new RunPlan(List.of(scenario), new RunSettings("single", 1));
        var handle = bootstrap.start(plan, List.of(first, broken));
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(0, calls.get());
        assertEquals(0, result.iterationCounts().total());
        var user = result.users().values().iterator().next();
        assertSame(provider.problem, user.failure().cause());
        assertTrue(user.cleanupFailures().isEmpty());
        assertEquals(List.of("session one", "factory two", "factory one", "transport"), provider.closed);
    }

    @Test
    void failedSessionOpeningRemainsPrimaryWhenEarlierSessionCloseFails() throws Exception {
        provider.failSessionClose = true;
        var hooks = new Lifecycle<UserContext, VuResult>(user -> fail(), (user, result) -> fail());
        var scenario = new ScenarioPlan("single", user -> fail(), Lifecycle.none(), hooks);
        var broken = new ClientSpec<>("two", "session", Session.class, -1);

        var plan = new RunPlan(List.of(scenario), new RunSettings("single", 1));
        var handle = bootstrap.start(plan, List.of(first, broken));
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        var cleanup = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertSame(provider.closeProblem, cleanup.getCause().getCause());

        var user = result.users().values().iterator().next();
        assertSame(provider.problem, user.failure().cause());
        assertEquals(1, user.cleanupFailures().size());
        assertSame(provider.closeProblem, user.cleanupFailures().getFirst().cause());
        assertEquals(0, result.iterationCounts().total());
        assertEquals(List.of("session one", "factory two", "factory one", "transport"), provider.closed);
    }

    @Test
    void stopWakesOnlyTheActiveWaitAndDefersSharedCleanupUntilOwnerExit() throws Exception {
        var entered = new CountDownLatch(1);
        var wakeup = new CompletableFuture<SessionContext.Cancellation>();
        var release = new CompletableFuture<Boolean>();
        var signals = new CopyOnWriteArrayList<SessionContext.Cancellation>();
        var shared = new ControlledProtocol(ControlledProtocol.Fault.NONE, provider.closed);
        var mixed = new Bootstrap(new Runner(), ProviderCatalog.of(shared, provider));
        var probe = new ClientSpec<>("probe", shared.id(), shared.clientType(), 1);
        var scenario = new ScenarioPlan("held", user -> action("wait", context -> {
            var session = context.client("one", Session.class);
            context.client("probe", shared.clientType()).start(10);
            try (var wait = session.context().begin(reason -> {
                signals.add(reason);
                wakeup.complete(reason);
            })) {
                entered.countDown();
                release.orTimeout(10, TimeUnit.SECONDS).join();
                return wait.finish();
            }
        }));

        var settings = new RunSettings("held", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ZERO);
        var handle = mixed.start(new RunPlan(List.of(scenario), settings), List.of(probe, first));

        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var partial = handle.stop().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, partial.status());
            assertEquals(SessionContext.Cancellation.RUN_STOP, wakeup.get(5, TimeUnit.SECONDS));
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
            assertEquals(List.of("open transport", "open probe", "io probe"), shared.events);
            assertEquals(0, shared.released);
            handle.stop();
        } finally {
            release.complete(true);
        }

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of(SessionContext.Cancellation.RUN_STOP), signals);
        assertEquals(List.of("open transport", "open probe", "io probe", "session one", "factory one",
                "close probe", "transport", "close transport"), shared.events);
    }

    private record Session(Thread owner, SessionContext context) {
        void use() {
            assertSame(owner, Thread.currentThread());
        }
    }

    private static final class Sessions implements SessionProvider<Session, Integer> {
        private final List<String> closed = new CopyOnWriteArrayList<>();
        private final IOException problem = new IOException("Session opening failed");
        private final IOException closeProblem = new IOException("Session closing failed");
        private boolean failSessionClose;

        public String id() {
            return "session";
        }

        public Class<Session> clientType() {
            return Session.class;
        }

        public Class<Integer> settingsType() {
            return Integer.class;
        }

        public SessionTransport<Session, Integer> openTransport() {
            return new SessionTransport<>() {
                public ClientHandle<SessionFactory<Session>> openFactory(String name, Integer settings) {
                    SessionFactory<Session> factory = context -> open(name, settings, context);
                    return new ClientHandle<>(factory, () -> closed.add("factory " + name));
                }

                public void close() {
                    closed.add("transport");
                }
            };
        }

        private ClientHandle<Session> open(String name, int settings, SessionContext context) throws IOException {
            if (settings < 0) {
                throw problem;
            }

            var session = new Session(Thread.currentThread(), context);
            return new ClientHandle<>(session, () -> {
                session.use();
                closed.add("session " + name);
                if (failSessionClose) {
                    throw closeProblem;
                }
            });
        }
    }
}
