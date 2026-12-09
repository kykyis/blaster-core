package io.blaster.api.state;

/** Named operations within one logical namespace. */
public interface SharedState {
    <T> Variable<T> variable(String name, StateType<T> type);

    Counter counter(String name);

    <K, V> StateMap<K, V> map(String name, StateType<K> keys, StateType<V> values);

    <T> Queue<T> queue(String name, StateType<T> type, int capacity);

    <T> StateSet<T> set(String name, StateType<T> type);

    interface StateSet<T> {
        boolean add(T value);
        boolean contains(T value);
        boolean remove(T value);
    }

    enum Offer {
        ACCEPTED, FULL
    }

    interface Queue<T> {
        Offer offer(T value);
        Value<T> poll();
    }

    record Value<T>(boolean present, T value) {
    }

    interface StateMap<K, V> {
        Value<V> get(K key);
        Value<V> put(K key, V value);
        Value<V> putIfAbsent(K key, V value);
    }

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
