package io.blaster.spi;

/** Run-owned transport for user sessions. Each factory is closed before the transport. */
public interface SessionTransport<C, S> extends TransportScope<C, S> {
    ClientHandle<SessionFactory<C>> openFactory(String name, S settings) throws Exception;

    @Override
    default ClientHandle<C> openClient(String name, S settings) {
        throw new UnsupportedOperationException("Session providers require a user scope");
    }
}
