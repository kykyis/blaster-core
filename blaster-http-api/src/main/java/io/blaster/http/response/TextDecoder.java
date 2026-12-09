package io.blaster.http.response;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import static io.blaster.http.response.ResponseException.Phase.DECODE_TEXT;
import static io.blaster.http.response.ResponseException.Reason.INVALID_CHARSET;
import static io.blaster.http.response.ResponseException.Reason.INVALID_TEXT;

final class TextDecoder {
    private TextDecoder() {
    }

    static String decode(ByteBuffer body, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(body).toString();
        } catch (CharacterCodingException cause) {
            throw new ResponseException(INVALID_TEXT, DECODE_TEXT, "Invalid " + charset.name() + " response body",
                    cause);
        }
    }

    static Charset charset(String contentType) {
        int separator = contentType.indexOf(';');
        if (separator < 0) {
            return StandardCharsets.UTF_8;
        }
        Charset charset = null;
        while (separator < contentType.length()) {
            int end = parameterEnd(contentType, separator + 1);
            String parameter = contentType.substring(separator + 1, end).strip();
            int nameEnd = 0;
            while (nameEnd < parameter.length() && parameter.charAt(nameEnd) != '='
                    && !Character.isWhitespace(parameter.charAt(nameEnd))) {
                nameEnd++;
            }
            if (parameter.substring(0, nameEnd).equalsIgnoreCase("charset")) {
                if (charset != null) {
                    throw invalidCharset("Repeated charset parameter", null);
                }
                charset = parseCharset(parameter.substring(nameEnd).stripLeading());
            }
            separator = end;
        }
        return charset == null ? StandardCharsets.UTF_8 : charset;
    }

    private static int parameterEnd(String value, int start) {
        boolean quoted = false;
        for (int i = start; i < value.length(); i++) {
            char current = value.charAt(i);
            if (quoted && current == '\\') {
                i++;
            } else if (current == '"') {
                quoted = !quoted;
            } else if (!quoted && current == ';') {
                return i;
            }
        }
        return value.length();
    }

    private static Charset parseCharset(String assignment) {
        if (!assignment.startsWith("=")) {
            throw invalidCharset("Expected a value for the charset parameter", null);
        }
        String value = assignment.substring(1).strip();
        if (value.startsWith("\"")) {
            value = unquote(value);
        }
        try {
            return Charset.forName(value);
        } catch (IllegalArgumentException cause) {
            throw invalidCharset("Invalid or unsupported charset: " + value, cause);
        }
    }

    private static String unquote(String value) {
        var result = new StringBuilder();
        for (int i = 1; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '"' && i == value.length() - 1) {
                return result.toString();
            }
            if (current == '"' || current == '\\' && i == value.length() - 1) {
                break;
            }
            result.append(current == '\\' ? value.charAt(++i) : current);
        }
        throw invalidCharset("Malformed quoted charset parameter", null);
    }

    private static ResponseException invalidCharset(String message, Throwable cause) {
        return new ResponseException(INVALID_CHARSET, DECODE_TEXT, message, cause);
    }
}
