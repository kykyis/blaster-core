package io.blaster.api.state;

/** Named operations within one logical namespace. */
public interface SharedState {
    <T> Variable<T> variable(String name, StateType<T> type);

    /** Version zero represents absence. A present value may be null if its type allows it. */
    record Versioned<T>(long version, T value) {
        public boolean present() {
            return version != 0;
        }
    }

    interface Variable<T> {
        Versioned<T> get();
    }
}
