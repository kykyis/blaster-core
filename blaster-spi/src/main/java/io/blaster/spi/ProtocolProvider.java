package io.blaster.spi;

/** Discovers a protocol and opens one transport scope for each run that uses it. */
public interface ProtocolProvider<C, S> {
    String id();

    Class<C> clientType();

    Class<S> settingsType();

    default void validate(S settings) {
    }

    TransportScope<C, S> openTransport() throws Exception;
}
