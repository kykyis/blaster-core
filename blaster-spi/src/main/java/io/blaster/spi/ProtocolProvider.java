package io.blaster.spi;

/**
 * Declares a protocol and opens one transport scope per run.
 * Service construction, metadata access, and validation are resource-free.
 * The provider owns any partial transport until opening returns successfully.
 */
public interface ProtocolProvider<C, S> {
    String id();

    Class<C> clientType();

    Class<S> settingsType();

    default void validate(S settings) {
    }

    TransportScope<C, S> openTransport() throws Exception;
}
