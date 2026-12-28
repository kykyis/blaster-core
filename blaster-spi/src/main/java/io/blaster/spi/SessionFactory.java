package io.blaster.spi;

/**
 * Shared across users. Concurrent calls must return independent handles.
 * The factory cleans up partial acquisition. After return the calling user thread
 * owns the session, performs its ordinary operations and closes the handle.
 */
@FunctionalInterface
public interface SessionFactory<C> {
    ClientHandle<C> open(SessionContext context) throws Exception;
}
