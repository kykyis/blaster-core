package io.blaster.data.local;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.SourceDiagnostic;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.SourceReadException;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;

/** A UTF-8 CSV source with a required header and streaming record delivery. */
public final class CsvDataProvider implements DataProvider<CsvDataProvider.Settings> {
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    public record Settings(Path path, char delimiter, long maxInputBytes, int maxRowCharacters, String sourceLabel) {
        public Settings {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(sourceLabel, "sourceLabel");
        }

        public Settings(Path path, char delimiter, long maxInputBytes, int maxRowCharacters) {
            this(path, delimiter, maxInputBytes, maxRowCharacters, path.toString());
        }

        @Override
        public String toString() {
            return "CSV settings for " + sourceLabel;
        }

        public Settings(Path path) {
            this(path, ',', 16L * 1024 * 1024, 64 * 1024);
        }
    }

    @Override
    public String id() {
        return "csv";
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
    public Settings decodeFileSettings(FileSettings input) {
        var fields = input.fields();
        Path path;
        try {
            path = input.baseDirectory().resolve((String) fields.get("path")).normalize();
        } catch (InvalidPathException invalid) {
            throw new FileSettingException("path");
        }

        var delimiter = (String) fields.getOrDefault("delimiter", ",");
        if (delimiter.length() != 1 || !validDelimiter(delimiter.charAt(0))) {
            throw new FileSettingException("delimiter");
        }

        long bytes = ((Number) fields.getOrDefault("maxInputBytes", 16 * 1024 * 1024)).longValue();
        int characters = ((Number) fields.getOrDefault("maxRowCharacters", 64 * 1024)).intValue();
        var label = input.sensitiveFields().contains("path") ? "CSV source from environment" : path.toString();
        return new Settings(path, delimiter.charAt(0), bytes, characters, label);
    }

    @Override
    public void validate(Settings settings, DataSchema schema) {
        if (settings.maxInputBytes() <= 0 || settings.maxRowCharacters() <= 0) {
            throw new IllegalArgumentException("CSV limits must be positive");
        }
        if (!validDelimiter(settings.delimiter())) {
            throw new IllegalArgumentException("Invalid CSV delimiter");
        }
        if (schema.columns().isEmpty()) {
            throw new IllegalArgumentException("CSV requires a schema with at least one column");
        }
    }

    private static boolean validDelimiter(char delimiter) {
        return delimiter != '"' && delimiter != '\r' && delimiter != '\n'
                && delimiter != '\0' && !Character.isSurrogate(delimiter);
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) throws IOException {
        validate(settings, schema);
        var format = CSVFormat.RFC4180.builder().setDelimiter(settings.delimiter())
                .setHeader().setSkipHeaderRecord(true).setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get();
        PushbackInputStream input;
        try {
            input = new PushbackInputStream(
                    new LimitedInput(Files.newInputStream(settings.path()), settings.maxInputBytes()), UTF8_BOM.length);
        } catch (IOException | SecurityException failure) {
            throw problem(settings, null, null, null, "Could not open CSV source");
        }
        CSVParser parser = null;
        try {
            var prefix = input.readNBytes(UTF8_BOM.length);
            if (!Arrays.equals(prefix, UTF8_BOM)) {
                input.unread(prefix);
            }
            parser = format.parse(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
            var expected = schema.columns().stream().map(DataSchema.Column::name).toList();
            var header = parser.getHeaderNames();
            if (!expected.equals(header)) {
                int index = 0;
                while (index < expected.size() && index < header.size()
                        && expected.get(index).equals(header.get(index))) {
                    index++;
                }
                var field = index < expected.size() ? expected.get(index) : Integer.toString(index + 1);
                throw problem(settings, null, null, field, "Header does not match the declared schema order");
            }
            return new Cursor(settings, schema, parser);
        } catch (SourceReadException failure) {
            closeAfterFailure(parser == null ? input : parser, failure);
            throw failure;
        } catch (IOException | IllegalArgumentException | UncheckedIOException invalid) {
            var failure = problem(settings, null, null, null, inputFailure(invalid, "Invalid CSV header or encoding"));
            closeAfterFailure(parser == null ? input : parser, failure);
            throw failure;
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(parser == null ? input : parser, failure);
            throw failure;
        }
    }

    private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
        try {
            resource.close();
        } catch (Exception | Error cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    private static final class Cursor implements DataCursor {
        private final Settings settings;
        private final DataSchema schema;
        private final CSVParser parser;
        private final Iterator<CSVRecord> records;

        private Cursor(Settings settings, DataSchema schema, CSVParser parser) {
            this.settings = settings;
            this.schema = schema;
            this.parser = parser;
            records = parser.iterator();
        }

        @Override
        public Optional<DataRow> read() throws IOException {
            if (parser.isClosed()) {
                throw new IllegalStateException("Data cursor is closed");
            }
            CSVRecord record;
            try {
                if (!records.hasNext()) {
                    return Optional.empty();
                }
                record = records.next();
            } catch (UncheckedIOException failure) {
                throw problem(settings, null, parser.getCurrentLineNumber(), null,
                        inputFailure(failure, "Invalid CSV data or encoding"));
            }
            return Optional.of(decode(record));
        }

        private DataRow decode(CSVRecord record) throws IOException {
            var columns = schema.columns();
            long number = record.getRecordNumber();
            if (record.size() != columns.size()) {
                var field = record.size() < columns.size()
                        ? columns.get(record.size()).name()
                        : Integer.toString(columns.size() + 1);
                throw problem(settings, number, null, field, "Record width differs from the declared schema");
            }
            var values = new ArrayList<Object>(columns.size());
            long characters = 0;
            for (int i = 0; i < columns.size(); i++) {
                var column = columns.get(i);
                var value = record.get(i);
                characters += value.length();
                var field = column.name();
                if (characters > settings.maxRowCharacters()) {
                    throw problem(settings, number, null, field, "Record exceeds the character limit");
                }
                try {
                    values.add(decodeValue(column.type(), value));
                } catch (IllegalArgumentException | java.time.format.DateTimeParseException invalid) {
                    throw problem(settings, number, null, field, "Expected " + column.type());
                }
            }
            return new DataRow(schema, values);
        }

        @Override
        public void close() throws IOException {
            parser.close();
        }
    }

    static Object decodeValue(DataType type, String value) {
        return switch (type) {
            case STRING -> value;
            case LONG -> Long.valueOf(value);
            case DECIMAL -> new BigDecimal(value);
            case BOOLEAN -> switch (value) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException();
            };
            case UUID -> {
                var uuid = UUID.fromString(value);
                if (!uuid.toString().equalsIgnoreCase(value)) {
                    throw new IllegalArgumentException();
                }
                yield uuid;
            }
            case INSTANT -> Instant.parse(value);
        };
    }

    private static String inputFailure(Throwable failure, String fallback) {
        var cause = failure instanceof UncheckedIOException wrapped ? wrapped.getCause() : failure;
        return cause instanceof LimitedInput.LimitExceeded ? "Input exceeds the byte limit" : fallback;
    }

    private static SourceReadException problem(Settings settings, Long record, Long line, String field, String detail) {
        return new SourceReadException(new SourceDiagnostic(settings.sourceLabel(), record, line, field, detail));
    }
}
