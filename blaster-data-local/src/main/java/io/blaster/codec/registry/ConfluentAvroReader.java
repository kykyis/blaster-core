package io.blaster.codec.registry;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;

import io.blaster.codec.AvroCodecProvider;
import io.blaster.codec.registry.RegistryException.Reason;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;

/** Concurrent decoder with an explicit local reader schema. The caller owns the registry. */
public final class ConfluentAvroReader {
    private final SchemaRegistry registry;
    private final Schema reader;
    private final String readerDefinition;
    private final boolean plainFields;
    private final int maxInputBytes;
    private volatile Binding last;

    public ConfluentAvroReader(SchemaRegistry registry, Schema reader, int maxInputBytes) {
        if (registry == null || reader == null || reader.getType() != Schema.Type.RECORD || maxInputBytes < 0) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        this.registry = registry;
        this.maxInputBytes = maxInputBytes;
        try {
            readerDefinition = reader.toString();
            this.reader = new Schema.Parser().parse(readerDefinition);
            plainFields = !this.reader.hasProps() && this.reader.getAliases().isEmpty()
                    && this.reader.getFields().stream().allMatch(ConfluentAvroReader::isPlainField);
        } catch (RuntimeException failure) {
            throw new RegistryException(Reason.CONFIGURATION);
        }
    }

    /**
     * Decode one non-null framed datum with its own mutable reader schema.
     * Check size and framing before any network access.
     */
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
        var record = isolate(decoder.decode(datum));
        budget.remaining();

        return record;
    }

    private GenericRecord isolate(GenericRecord record) {
        try {
            if (plainFields) {
                return copyPlainRecord(record);
            }

            // Nested records, enums and arrays can expose the cached schema graph too.
            var schema = new Schema.Parser().parse(readerDefinition);
            return GenericData.get().deepCopy(schema, record);
        } catch (RuntimeException | StackOverflowError failure) {
            throw new CodecException(ConfluentHeader.FORMAT, CodecException.Reason.DECODE);
        }
    }

    private static boolean isPlainField(Schema.Field field) {
        var schema = field.schema();
        if (schema.hasProps() || schema.getLogicalType() != null || field.hasProps()) {
            return false;
        }

        return switch (schema.getType()) {
            case NULL, BOOLEAN, INT, LONG, FLOAT, DOUBLE, STRING, BYTES -> true;
            default -> false;
        };
    }

    private GenericRecord copyPlainRecord(GenericRecord record) {
        // Scalar values already belong to this decode. Only the schema and fields need new owners.
        var fields = new ArrayList<Schema.Field>(reader.getFields().size());
        for (var field : reader.getFields()) {
            fields.add(new Schema.Field(field, Schema.create(field.schema().getType())));
        }

        var schema = Schema.createRecord(reader.getName(), reader.getDoc(), reader.getNamespace(), reader.isError(),
                fields);
        var copy = new GenericData.Record(schema);
        for (var field : fields) {
            copy.put(field.pos(), record.get(field.pos()));
        }

        return copy;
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
