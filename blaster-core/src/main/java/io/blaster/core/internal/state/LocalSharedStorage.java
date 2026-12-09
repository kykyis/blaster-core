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

    private record Definition(String kind, StateType<?> key, StateType<?> value, int capacity) {}

    private record Binding(Definition definition, Object value) {}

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
            return () -> {
                synchronized (this) {
                    return cell(name, type);
                }
            };
        }

        private <T> Versioned<T> cell(String name, StateType<T> type) {
            var cell = (Cell) lookup(name);
            return new Versioned<>(cell.version, type.type().cast(cell.value));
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
