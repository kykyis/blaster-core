package io.blaster.config;

import java.nio.file.Path;

/** A configuration error located by a JSON Pointer and a source position. */
public final class ConfigException extends IllegalArgumentException {
    public enum Kind {
        STRUCTURE, SEMANTIC, PREFLIGHT
    }

    private final Kind kind;
    private final Path source;
    private final String pointer;
    private final int line;
    private final int column;

    ConfigException(Kind kind, Path source, String pointer, int line, int column, String detail) {
        super(source + ":" + line + ":" + column + " " + (pointer.isEmpty() ? "<root>" : pointer) + ": " + detail);
        this.kind = kind;
        this.source = source;
        this.pointer = pointer;
        this.line = line;
        this.column = column;
    }

    public Kind kind() {
        return kind;
    }

    public Path source() {
        return source;
    }

    public String pointer() {
        return pointer;
    }

    public int line() {
        return line;
    }

    public int column() {
        return column;
    }
}
