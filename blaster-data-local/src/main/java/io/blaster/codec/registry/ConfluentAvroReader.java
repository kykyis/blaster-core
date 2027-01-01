package io.blaster.codec.registry;

import java.time.Duration;
import java.util.Arrays;

import io.blaster.codec.AvroCodecProvider;
import io.blaster.codec.registry.RegistryException.Reason;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;

/** Concurrent decoder with an explicit local reader schema. The caller owns the registry. */
public final class ConfluentAvroReader {
    private final SchemaRegistry registry;
    private final Schema reader;
    private final int maxInputBytes;
    private volatile Binding last;

    public ConfluentAvroReader(SchemaRegistry registry, Schema reader, int maxInputBytes) {
        if (registry == null || reader == null || reader.getType() != Schema.Type.RECORD || maxInputBytes < 0) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        this.registry = registry;
        this.maxInputBytes = maxInputBytes;
        try {
            this.reader = new Schema.Parser().parse(reader.toString());
        } catch (RuntimeException failure) {
            throw new RegistryException(Reason.CONFIGURATION);
        }
    }

    /** Decode one non-null framed datum. Check size and framing before any network access. */
    public GenericRecord decode(byte[] bytes, Duration remaining) {
        var budget = new LookupBudget(remaining);
        if (bytes == null) {
            throw new CodecException(ConfluentHeader.FORMAT, CodecException.Reason.TYPE);
        }
        if (bytes.length > maxInputBytes) {
            throw new CodecException(ConfluentHeader.FORMAT, CodecException.Reason.INPUT_LIMIT);
        }

        int id = ConfluentHeader.readId(bytes);
        var decoder = decoder(resolve(id, budget));
        budget.remaining();

        var datum = Arrays.copyOfRange(bytes, ConfluentHeader.SIZE, bytes.length);
        var record = decoder.decode(datum);
        budget.remaining();

        return record;
    }

    private Schema resolve(int id, LookupBudget budget) {
        try {
            return registry.resolve(id, budget);
        } catch (RegistryException failure) {
            if (failure.reason() == Reason.NOT_FOUND) {
                throw new RegistryException(Reason.UNKNOWN_ID);
            }

            throw failure;
        }
    }

    private Codec<GenericRecord> decoder(Schema writer) {
        // Always resolve first. Eviction replaces the schema identity and invalidates the binding.
        var binding = last;
        if (binding != null && binding.writer() == writer) {
            return binding.codec();
        }

        try {
            var format = new AvroCodecProvider(writer, reader).format(GenericRecord.class);
            var codec = new Codec<>(ConfluentHeader.FORMAT, format, maxInputBytes - ConfluentHeader.SIZE, 0);
            last = new Binding(writer, codec);
            return codec;
        } catch (CodecException | StackOverflowError failure) {
            throw new RegistryException(Reason.INCOMPATIBLE_SCHEMA);
        }
    }

    private record Binding(Schema writer, Codec<GenericRecord> codec) {
    }
}
