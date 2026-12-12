package io.blaster.data.local;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Enforces an exact byte budget on a streaming file read. */
final class LimitedInput extends FilterInputStream {
    private long remaining;

    LimitedInput(InputStream input, long limit) {
        super(input);
        remaining = limit;
    }

    @Override
    public int read() throws IOException {
        int value = in.read();
        if (value >= 0) {
            if (remaining == 0) {
                throw new LimitExceeded();
            }
            remaining--;
        }
        return value;
    }

    @Override
    public int available() throws IOException {
        return (int) Math.min(in.available(), remaining);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, buffer.length);
        if (length == 0) {
            return 0;
        }
        if (remaining == 0) {
            return read();
        }
        int count = in.read(buffer, offset, (int) Math.min(length, remaining));
        if (count > 0) {
            remaining -= count;
        }
        return count;
    }

    static final class LimitExceeded extends IOException {
    }
}
