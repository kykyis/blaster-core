package io.blaster.spi;

public final class TestSessionProvider implements SessionProvider<Thread, Integer> {
    public String id() {
        return "session";
    }

    public Class<Thread> clientType() {
        return Thread.class;
    }

    public Class<Integer> settingsType() {
        return Integer.class;
    }

    public SessionTransport<Thread, Integer> openTransport() {
        return new SessionTransport<>() {
            public ClientHandle<SessionFactory<Thread>> openFactory(String name, Integer settings) {
                return new ClientHandle<>(context -> new ClientHandle<>(Thread.currentThread(), () -> {
                }), () -> {
                });
            }

            public void close() {
            }
        };
    }
}
