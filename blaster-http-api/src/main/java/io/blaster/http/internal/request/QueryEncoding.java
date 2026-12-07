package io.blaster.http.internal.request;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Objects;

final class QueryEncoding {
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    private QueryEncoding() {
    }

    static String encode(String component) {
        try {
            var bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(Objects.requireNonNull(component)));
            var target = new StringBuilder();
            while (bytes.hasRemaining()) {
                byte next = bytes.get();
                if (unreserved(next)) {
                    target.append((char) next);
                } else {
                    target.append('%').append(HEX.toHexDigits(next));
                }
            }
            return target.toString();
        } catch (CharacterCodingException cause) {
            throw new IllegalArgumentException("Invalid Unicode in an HTTP query component", cause);
        }
    }

    private static boolean unreserved(byte value) {
        return value >= 'a' && value <= 'z' || value >= 'A' && value <= 'Z' || value >= '0' && value <= '9'
                || value == '-' || value == '.' || value == '_' || value == '~';
    }
}
