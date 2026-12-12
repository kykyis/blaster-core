package io.blaster.data.local;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.SourceDiagnostic;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.SourceReadException;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;

/** Streams a UTF-8 array of flat JSON objects. */
public final class JsonDataProvider implements DataProvider<JsonDataProvider.Settings> {
    public record Settings(Path path, long maxInputBytes, int maxRowCharacters) {
        public Settings {
            Objects.requireNonNull(path, "path");
            if (maxInputBytes < 1 || maxRowCharacters < 1) {
                throw new IllegalArgumentException("JSON limits must be positive");
            }
        }

        public Settings(Path path) {
            this(path, 16L * 1024 * 1024, 64 * 1024);
        }
    }

    @Override
    public String id() {
        return "json";
    }
    @Override
    public Class<Settings> settingsType() {
        return Settings.class;
    }
    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.CURSOR, Capability.FINITE);
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) throws IOException {
        return open(settings, schema, Files.newInputStream(settings.path()));
    }

    static DataCursor open(Settings settings, DataSchema schema, InputStream input) {
        var reader = new InputStreamReader(new LimitedInput(input, settings.maxInputBytes()),
                StandardCharsets.UTF_8.newDecoder());
        try {
            var constraints = StreamReadConstraints.builder().maxNestingDepth(2)
                    .maxStringLength(settings.maxRowCharacters()).maxNameLength(settings.maxRowCharacters()).build();
            var factory = JsonFactory.builder().streamReadConstraints(constraints).build();
            return new Cursor(settings, schema, factory.createParser(ObjectReadContext.empty(), reader));
        } catch (RuntimeException | Error failure) {
            try {
                reader.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static final class Cursor implements DataCursor {
        private final Settings settings;
        private final DataSchema schema;
        private final JsonParser parser;
        private long record;
        private String field;
        private boolean started;
        private boolean eof;
        private boolean closed;

        private Cursor(Settings settings, DataSchema schema, JsonParser parser) {
            this.settings = settings;
            this.schema = schema;
            this.parser = parser;
        }

        @Override
        public Optional<DataRow> read() throws IOException {
            if (closed) {
                throw new IllegalStateException("Data cursor is closed");
            }
            if (eof) {
                return Optional.empty();
            }
            field = null;
            try {
                if (!started) {
                    if (parser.nextToken() != JsonToken.START_ARRAY) {
                        throw problem("Expected a JSON array");
                    }
                    started = true;
                }
                record++;
                var token = parser.nextToken();
                if (token == JsonToken.END_ARRAY) {
                    if (parser.nextToken() != null) {
                        throw problem("Unexpected content after JSON array");
                    }
                    eof = true;
                    return Optional.empty();
                }
                if (token != JsonToken.START_OBJECT) {
                    throw problem("Expected a JSON object");
                }
                return Optional.of(row());
            } catch (JacksonException invalid) {
                var location = invalid.getLocation();
                long line = location == null ? parser.currentLocation().getLineNr() : location.getLineNr();
                var detail = invalid.getCause() instanceof LimitedInput.LimitExceeded
                        ? "Input exceeds the byte limit"
                        : "Invalid JSON data, encoding or input limit";
                throw diagnostic(line, detail);
            }
        }

        private DataRow row() throws IOException {
            var columns = schema.columns();
            var values = new Object[columns.size()];
            var present = new boolean[columns.size()];
            long start = parser.currentTokenLocation().getCharOffset();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                field = null;
                if (parser.currentToken() != JsonToken.PROPERTY_NAME) {
                    throw problem("Expected a JSON field");
                }

                var name = parser.currentName();
                DataSchema.Column column;
                try {
                    column = schema.column(name);
                } catch (IllegalArgumentException unknown) {
                    throw problem("Unknown JSON field");
                }

                field = column.name();
                int index = columns.indexOf(column);
                if (present[index]) {
                    throw problem("Duplicate JSON field");
                }
                present[index] = true;

                var token = parser.nextToken();
                values[index] = value(column, token);
                checkLength(start);
            }
            for (int i = 0; i < columns.size(); i++) {
                if (!present[i] && !columns.get(i).nullable()) {
                    field = columns.get(i).name();
                    throw problem("Missing JSON field");
                }
            }
            checkLength(start);
            return new DataRow(schema, Arrays.asList(values));
        }

        private Object value(DataSchema.Column column, JsonToken token) throws IOException {
            if (token == JsonToken.VALUE_NULL && column.nullable()) {
                return null;
            }
            if (token != null) {
                try {
                    switch (column.type()) {
                        case STRING, UUID, INSTANT -> {
                            if (token == JsonToken.VALUE_STRING) {
                                return CsvDataProvider.decodeValue(column.type(), parser.getString());
                            }
                        }
                        case LONG -> {
                            if (token == JsonToken.VALUE_NUMBER_INT) {
                                return parser.getLongValue();
                            }
                        }
                        case DECIMAL -> {
                            if (token.isNumeric()) {
                                return parser.getDecimalValue();
                            }
                        }
                        case BOOLEAN -> {
                            if (token.isBoolean()) {
                                return token == JsonToken.VALUE_TRUE;
                            }
                        }
                    }
                } catch (IllegalArgumentException | java.time.format.DateTimeParseException invalid) {
                    throw problem("Expected " + column.type());
                }
            }
            throw problem("Expected " + column.type());
        }

        private void checkLength(long start) throws IOException {
            if (parser.currentLocation().getCharOffset() - start > settings.maxRowCharacters()) {
                throw problem("Record exceeds the character limit");
            }
        }

        private SourceReadException problem(String detail) {
            return diagnostic(parser.currentTokenLocation().getLineNr(), detail);
        }

        private SourceReadException diagnostic(long line, String detail) {
            return new SourceReadException(new SourceDiagnostic(settings.path().toString(),
                    record == 0 ? null : record, line < 1 ? null : line, field, detail));
        }

        @Override
        public void close() {
            closed = true;
            parser.close();
        }
    }
}
