package io.blaster.codec.registry;

import java.nio.ByteBuffer;

import io.blaster.codec.registry.RegistryException.Reason;

final class ConfluentHeader {
    static final String FORMAT = "confluent-avro";
    static final byte MAGIC = 0;
    static final int SIZE = Byte.BYTES + Integer.BYTES;

    private ConfluentHeader() {
    }

    static int readId(byte[] bytes) {
        if (bytes.length < SIZE) {
            throw new RegistryException(Reason.SHORT_HEADER);
        }

        var header = ByteBuffer.wrap(bytes);
        if (header.get() != MAGIC) {
            throw new RegistryException(Reason.UNKNOWN_MAGIC);
        }

        int id = header.getInt();
        if (id <= 0) {
            throw new RegistryException(Reason.UNKNOWN_ID);
        }

        return id;
    }
}
