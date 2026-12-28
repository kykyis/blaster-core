package io.blaster.spi;

/** A provider whose named factories create a separate client for each user. */
public interface SessionProvider<C, S> extends ProtocolProvider<C, S> {
    @Override
    default ClientAccess access() {
        return ClientAccess.VU_OWNER_ONLY;
    }

    @Override
    SessionTransport<C, S> openTransport() throws Exception;
}
