package io.blaster.codec.registry;

import java.nio.ByteBuffer;

import io.blaster.codec.AvroCodecProvider;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;

/** Immutable binding of a registry ID to the record schema selected during preparation. */
public final class RegisteredWriter {
    private final int id;
    private final Schema schema;
    private final Codec.Format<GenericRecord> format;

    RegisteredWriter(int id, Schema schema) {
        this.id = id;
        this.schema = schema;
        format = new AvroCodecProvider(schema).format(GenericRecord.class);
    }

    public int id() {
        return id;
    }

    public Schema schema() {
        return new Schema.Parser().parse(schema.toString());
    }

    /** Encode one Confluent v0 record without contacting the registry. The limit includes the header. */
    public byte[] encode(GenericRecord record, int maxOutputBytes) {
        if (maxOutputBytes < 0) {
            throw new CodecException(ConfluentHeader.FORMAT, CodecException.Reason.CONFIGURATION);
        }
        if (maxOutputBytes < ConfluentHeader.SIZE) {
            throw new CodecException(ConfluentHeader.FORMAT, CodecException.Reason.OUTPUT_LIMIT);
        }

        int available = maxOutputBytes - ConfluentHeader.SIZE;
        var codec = new Codec<>(ConfluentHeader.FORMAT, format, 0, available);
        byte[] datum = codec.encode(record);

        return ByteBuffer.allocate(ConfluentHeader.SIZE + datum.length)
                .put(ConfluentHeader.MAGIC).putInt(id).put(datum).array();
    }
}
