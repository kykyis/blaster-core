package io.blaster.spi;

/** Owns shared protocol resources. The run closes clients before this scope. */
public interface TransportScope<C, S> extends AutoCloseable {
    /**
     * Opens a named client. The factory closes partial resources if opening fails.
     * On successful return, the run owns the handle and closes it before this scope.
     */
    ClientHandle<C> openClient(String name, S settings) throws Exception;

    @Override
    void close() throws Exception;
}
