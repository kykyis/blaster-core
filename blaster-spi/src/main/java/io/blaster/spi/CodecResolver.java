package io.blaster.spi;

/** Resolves a format without opening resources during protocol preparation. */
public interface CodecResolver {
    <T> Codec<T> require(String id, Class<T> type, int maxInputBytes, int maxOutputBytes);
}
