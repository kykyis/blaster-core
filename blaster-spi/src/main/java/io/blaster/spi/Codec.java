package io.blaster.spi;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;

import io.blaster.spi.CodecException.Reason;

/** A reusable codec for non-null values. Limits are inclusive wire byte counts. */
public final class Codec<T> {
    @FunctionalInterface
    public interface Writer<T> {
        void write(T value, OutputStream output) throws Exception;
    }

    @FunctionalInterface
    public interface Reader<T> {
        T read(byte[] bytes) throws Exception;
    }

    /** Callbacks must support concurrent calls and must not retain caller values or streams. */
    public record Format<T>(Class<T> type, Writer<T> writer, Reader<T> reader) {
        public Format {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(writer, "writer");
            Objects.requireNonNull(reader, "reader");
        }
    }

    private final String id;
    private final Format<T> format;
    private final int maxInputBytes;
    private final int maxOutputBytes;

    public Codec(String id, Format<T> format, int maxInputBytes, int maxOutputBytes) {
        if (id == null || id.isBlank() || format == null || format.type().isPrimitive()
                || maxInputBytes < 0 || maxOutputBytes < 0) {
            throw new CodecException(id, Reason.CONFIGURATION);
        }

        this.id = id;
        this.format = format;
        this.maxInputBytes = maxInputBytes;
        this.maxOutputBytes = maxOutputBytes;
    }

    public String id() {
        return id;
    }

    public Class<T> type() {
        return format.type();
    }

    public int maxInputBytes() {
        return maxInputBytes;
    }

    public int maxOutputBytes() {
        return maxOutputBytes;
    }

    public byte[] encode(T value) {
        if (!type().isInstance(value)) {
            throw new CodecException(id, Reason.TYPE);
        }

        var output = new LimitedOutput(maxOutputBytes);
        try {
            format.writer().write(value, output);
        } catch (Exception | LinkageError | AssertionError failure) {
            throw sanitized(failure, output.exceeded ? Reason.OUTPUT_LIMIT : Reason.ENCODE);
        }

        // A serializer may catch or wrap the stream failure.
        if (output.exceeded) {
            throw new CodecException(id, Reason.OUTPUT_LIMIT);
        }

        return output.buffer.toByteArray();
    }

    public T decode(byte[] bytes) {
        if (bytes == null) {
            throw new CodecException(id, Reason.TYPE);
        }
        if (bytes.length > maxInputBytes) {
            throw new CodecException(id, Reason.INPUT_LIMIT);
        }

        Object value;
        try {
            value = format.reader().read(bytes.clone());
        } catch (Exception | LinkageError | AssertionError failure) {
            throw sanitized(failure, Reason.DECODE);
        }

        if (value == null) {
            throw new CodecException(id, Reason.DECODE);
        }
        if (!type().isInstance(value)) {
            throw new CodecException(id, Reason.TYPE);
        }

        return type().cast(value);
    }

    private CodecException sanitized(Throwable failure, Reason reason) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }

        return new CodecException(id, reason);
    }

    private static final class LimitedOutput extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final int limit;
        private boolean exceeded;

        private LimitedOutput(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            checkCapacity(1);
            buffer.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            checkCapacity(length);
            buffer.write(bytes, offset, length);
        }

        private void checkCapacity(int length) throws IOException {
            if (exceeded || length > limit - buffer.size()) {
                exceeded = true;
                throw new IOException("Codec output limit exceeded");
            }
        }
    }
}
