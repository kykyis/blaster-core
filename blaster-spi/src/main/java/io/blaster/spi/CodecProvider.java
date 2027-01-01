package io.blaster.spi;

/** Offline service. Reject unsupported value classes during format selection. */
public interface CodecProvider {
    String id();

    <T> Codec.Format<T> format(Class<T> type);
}
