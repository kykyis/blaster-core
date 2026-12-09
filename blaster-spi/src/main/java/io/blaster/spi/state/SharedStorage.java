package io.blaster.spi.state;

import io.blaster.api.state.SharedState;

/** Opens a namespace for use until its owning lifecycle closes it. */
public interface SharedStorage {
    Namespace open(StateAddress address);

    interface Namespace extends SharedState, AutoCloseable {
        @Override
        void close();
    }
}
