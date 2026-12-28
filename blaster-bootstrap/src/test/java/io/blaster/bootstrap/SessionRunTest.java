package io.blaster.bootstrap;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.context.UserContext;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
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

    private record Session(Thread owner, SessionContext context) {
        void use() {
            assertSame(owner, Thread.currentThread());
        }
    }

    private static final class Sessions implements SessionProvider<Session, Integer> {
        private final List<String> closed = new CopyOnWriteArrayList<>();
        private final IOException problem = new IOException("Session opening failed");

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
            });
        }
    }
}
