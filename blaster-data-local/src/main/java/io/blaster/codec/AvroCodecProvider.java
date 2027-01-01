package io.blaster.codec;

import java.io.IOException;
import java.io.OutputStream;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecProvider;

import org.apache.avro.Schema;
import org.apache.avro.SchemaCompatibility;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;

/** One local schema pair for unframed binary Avro records. Register explicitly in the codec catalog. */
public final class AvroCodecProvider implements CodecProvider {
    private static final String ID = "avro";
    private final Schema writer;
    private final Schema reader;

    public AvroCodecProvider(Schema writer) {
        this(writer, writer);
    }

    public AvroCodecProvider(Schema writer, Schema reader) {
        try {
            this.writer = copyRecordSchema(writer);
            this.reader = reader == writer ? this.writer : copyRecordSchema(reader);

            var compatibility = SchemaCompatibility.checkReaderWriterCompatibility(this.reader, this.writer);
            if (compatibility.getType() != SchemaCompatibility.SchemaCompatibilityType.COMPATIBLE) {
                throw new IllegalArgumentException("Incompatible Avro schemas");
            }
        } catch (RuntimeException failure) {
            throw new CodecException(ID, CodecException.Reason.CONFIGURATION);
        }
    }

    private static Schema copyRecordSchema(Schema schema) {
        if (schema == null || schema.getType() != Schema.Type.RECORD) {
            throw new IllegalArgumentException("Expected an Avro record schema");
        }

        return new Schema.Parser().parse(schema.toString());
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (type != GenericRecord.class) {
            throw new IllegalArgumentException("Expected GenericRecord");
        }

        return new Codec.Format<>(type, (value, output) -> write(GenericRecord.class.cast(value), output),
                bytes -> type.cast(read(bytes)));
    }

    private void write(GenericRecord record, OutputStream output) throws IOException {
        if (!writer.equals(record.getSchema()) || !GenericData.get().validate(writer, record)) {
            throw new IllegalArgumentException("Datum does not match the writer schema");
        }

        var encoder = EncoderFactory.get().directBinaryEncoder(output, null);
        new GenericDatumWriter<GenericRecord>(writer).write(record, encoder);
        encoder.flush();
    }

    private GenericRecord read(byte[] bytes) throws IOException {
        AvroInput.validate(writer, bytes);

        var decoder = DecoderFactory.get().binaryDecoder(bytes, null);
        var record = new GenericDatumReader<GenericRecord>(writer, reader).read(null, decoder);

        if (!decoder.isEnd()) {
            throw new IOException("Trailing Avro data");
        }

        return record;
    }
}
