package io.blaster.core.internal.state;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import io.blaster.api.state.StateType;
import io.blaster.spi.state.SharedStorage;
import io.blaster.spi.state.StateAddress;

/** In-process storage with one lifetime per open address. */
public final class LocalSharedStorage implements SharedStorage {
    private final Map<StateAddress, View> views = new ConcurrentHashMap<>();

    @Override
    public Namespace open(StateAddress address) {
        Objects.requireNonNull(address, "address");
        var namespace = new View(address);
        if (views.putIfAbsent(address, namespace) != null) {
            throw new IllegalArgumentException("State namespace is already open");
        }
        return namespace;
    }

    private record Definition(String kind, StateType<?> key, StateType<?> value, int capacity) {
    }

    private record Binding(Definition definition, Object value) {
    }

    private final class View implements Namespace {
        private final StateAddress address;
        private final Map<String, Binding> bindings = new HashMap<>();
        private boolean closed;

        private View(StateAddress address) {
            this.address = address;
        }

        @Override
        public synchronized <T> Variable<T> variable(String name, StateType<T> type) {
            Objects.requireNonNull(type, "type");
            var definition = new Definition("variable", null, type, 0);
            bind(name, definition, () -> new Cell());
            return new Variable<>() {
                @Override
                public Versioned<T> get() {
                    synchronized (View.this) {
                        var cell = (Cell) lookup(name);
                        return new Versioned<>(cell.version, type.type().cast(cell.value));
                    }
                }

                @Override
                public Versioned<T> put(T value) {
                    synchronized (View.this) {
                        var cell = (Cell) lookup(name);
                        write(cell, type.checked(value));
                        return new Versioned<>(cell.version, value);
                    }
                }

                @Override
                public boolean compareAndSet(long expectedVersion, T value) {
                    type.checked(value);
                    synchronized (View.this) {
                        var cell = (Cell) lookup(name);
                        if (cell.version != expectedVersion) {
                            return false;
                        }
                        write(cell, value);
                        return true;
                    }
                }
            };
        }

        private void write(Cell cell, Object value) {
            cell.version = Math.incrementExact(cell.version);
            cell.value = value;
        }

        @Override
        public synchronized Counter counter(String name) {
            bind(name, new Definition("counter", null, null, 0), java.util.concurrent.atomic.AtomicLong::new);
            return new Counter() {
                @Override
                public long get() {
                    synchronized (View.this) {
                        return ((java.util.concurrent.atomic.AtomicLong) lookup(name)).get();
                    }
                }

                @Override
                public long increment(long delta) {
                    synchronized (View.this) {
                        var counter = (java.util.concurrent.atomic.AtomicLong) lookup(name);
                        return counter.updateAndGet(current -> Math.addExact(current, delta));
                    }
                }
            };
        }

        @Override
        public synchronized <K, V> StateMap<K, V> map(String name, StateType<K> keys, StateType<V> values) {
            Objects.requireNonNull(keys, "keys");
            Objects.requireNonNull(values, "values");
            bind(name, new Definition("map", keys, values, 0), HashMap::new);
            return new StateMap<>() {
                @Override
                public Value<V> get(K key) {
                    return entry(key, null, false, false);
                }

                @Override
                public Value<V> put(K key, V value) {
                    return entry(key, values.checked(value), true, false);
                }

                @Override
                public Value<V> putIfAbsent(K key, V value) {
                    return entry(key, values.checked(value), true, true);
                }

                @SuppressWarnings("unchecked")
                private Value<V> entry(K key, V value, boolean put, boolean onlyAbsent) {
                    keys.checked(key);
                    synchronized (View.this) {
                        var map = (Map<K, V>) lookup(name);
                        boolean present = map.containsKey(key);
                        var previous = map.get(key);
                        if (put && (!present || !onlyAbsent)) {
                            map.put(key, value);
                        }
                        return new Value<>(present, previous);
                    }
                }
            };
        }

        @Override
        public synchronized <T> Queue<T> queue(String name, StateType<T> type, int capacity) {
            Objects.requireNonNull(type, "type");
            if (capacity < 1) {
                throw new IllegalArgumentException("Queue capacity must be positive");
            }
            bind(name, new Definition("queue", null, type, capacity), java.util.ArrayDeque::new);
            return new Queue<>() {
                @Override
                public Offer offer(T value) {
                    var item = new Value<>(true, type.checked(value));
                    synchronized (View.this) {
                        var queue = entries();
                        if (queue.size() == capacity) {
                            return Offer.FULL;
                        }
                        queue.addLast(item);
                        return Offer.ACCEPTED;
                    }
                }

                @Override
                public Value<T> poll() {
                    synchronized (View.this) {
                        var value = entries().pollFirst();
                        return value == null ? new Value<>(false, null) : value;
                    }
                }

                @SuppressWarnings("unchecked")
                private java.util.ArrayDeque<Value<T>> entries() {
                    return (java.util.ArrayDeque<Value<T>>) lookup(name);
                }
            };
        }

        @Override
        public synchronized <T> StateSet<T> set(String name, StateType<T> type) {
            Objects.requireNonNull(type, "type");
            bind(name, new Definition("set", null, type, 0), java.util.HashSet::new);
            return new StateSet<>() {
                @Override
                public boolean add(T value) {
                    synchronized (View.this) {
                        return entries().add(type.checked(value));
                    }
                }

                @Override
                public boolean contains(T value) {
                    synchronized (View.this) {
                        return entries().contains(type.checked(value));
                    }
                }

                @Override
                public boolean remove(T value) {
                    synchronized (View.this) {
                        return entries().remove(type.checked(value));
                    }
                }

                @SuppressWarnings("unchecked")
                private java.util.Set<T> entries() {
                    return (java.util.Set<T>) lookup(name);
                }
            };
        }

        private void bind(String name, Definition definition, java.util.function.Supplier<?> value) {
            ensureOpen();
            if (Objects.requireNonNull(name, "name").isBlank()) {
                throw new IllegalArgumentException("State name must not be blank");
            }
            var bound = bindings.get(name);
            if (bound == null) {
                bindings.put(name, new Binding(definition, value.get()));
            } else if (!bound.definition().equals(definition)) {
                throw new IllegalArgumentException("Incompatible state declaration: " + name);
            }
        }

        private Object lookup(String name) {
            ensureOpen();
            return bindings.get(name).value();
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("State namespace is closed");
            }
        }

        @Override
        public synchronized void close() {
            closed = true;
            bindings.clear();
            views.remove(address, this);
        }
    }

    private static final class Cell {
        private long version;
        private Object value;
    }
}
