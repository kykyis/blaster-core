package io.blaster.data.local;

import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataSeed;

/** Built-in synthetic single-column sources. Each cursor owns its generator state. */
public final class GeneratorDataProvider implements DataProvider<GeneratorDataProvider.Settings> {
    public sealed interface Settings permits Integers {
        DataType type();
        Long seed();
        Supplier<?> values(RandomGenerator random);
    }

    public record Integers(long min, long max, Long seed) implements Settings {
        public Integers {
            if (min >= max) {
                throw new IllegalArgumentException("Expected an increasing integer range");
            }
        }

        @Override public DataType type() { return DataType.LONG; }
        @Override public Supplier<Long> values(RandomGenerator random) {
            return () -> random.nextLong(min, max);
        }
    }

    @Override public String id() { return "generator"; }
    @Override public Class<Settings> settingsType() { return Settings.class; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.CURSOR); }

    @Override
    public void validate(Settings settings, DataSchema schema) {
        if (schema.columns().size() != 1 || schema.columns().getFirst().type() != settings.type()) {
            throw new IllegalArgumentException("Expected a single " + settings.type() + " generator column");
        }
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) {
        return open(settings, schema, new DataSeed(0, "", ""));
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema, DataSeed seed) {
        validate(settings, schema);
        var values = settings.values(seed.generator("generator", settings.seed()));
        return new DataCursor() {
            private boolean closed;
            private boolean eof;

            @Override
            public Optional<DataRow> read() {
                if (closed) {
                    throw new IllegalStateException("Data cursor is closed");
                }
                if (!eof) {
                    var value = values.get();
                    if (value != null) {
                        return Optional.of(DataRow.of(schema, value));
                    }
                    eof = true;
                }
                return Optional.empty();
            }

            @Override public void close() { closed = true; }
        };
    }
}
