package io.blaster.spi;

/** Owns shared protocol resources. The run closes clients before this scope. */
public interface TransportScope<C, S> extends AutoCloseable {
    ClientHandle<C> openClient(String name, S settings) throws Exception;

    @Override
    void close() throws Exception;
}
