package io.blaster.codec.registry;

import io.blaster.codec.AvroCodecProvider;
import io.blaster.spi.Codec;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;

/** Immutable binding of a registry ID to the record schema selected during preparation. */
public final class RegisteredWriter {
    private final int id;
    private final Schema schema;
    private final Codec.Writer<GenericRecord> writer;

    RegisteredWriter(int id, Schema schema) {
        this.id = id;
        this.schema = schema;
        writer = new AvroCodecProvider(schema).format(GenericRecord.class).writer();
    }

    public int id() {
        return id;
    }

    public Schema schema() {
        return new Schema.Parser().parse(schema.toString());
    }

    Codec.Writer<GenericRecord> writer() {
        return writer;
    }
}
