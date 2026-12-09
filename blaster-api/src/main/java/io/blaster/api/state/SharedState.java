package io.blaster.api.state;

/** Named operations within one logical namespace. */
public interface SharedState {
    <T> Variable<T> variable(String name, StateType<T> type);

    Counter counter(String name);

    interface Counter {
        long get();
        long increment(long delta);
    }

    /** Version zero represents absence. A present value may be null if its type allows it. */
    record Versioned<T>(long version, T value) {
        public boolean present() {
            return version != 0;
        }
    }

    interface Variable<T> {
        Versioned<T> get();

        Versioned<T> put(T value);

        /** Compares the expected version and writes a new version on success. */
        boolean compareAndSet(long expectedVersion, T value);
    }
}
