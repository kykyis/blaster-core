package io.blaster.data.jdbc;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLType;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.SourceDiagnostic;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.SourceReadException;

/** A forward-only parameterized query over an application-supplied JDBC data source. */
public final class JdbcDataProvider implements DataProvider<JdbcDataProvider.Settings> {
    /** Use a typed parameter when a driver requires its SQL type, including typed nulls. */
    public record Parameter(Object value, SQLType type) {
        public Parameter {
            Objects.requireNonNull(type, "type");
        }
    }

    public record Settings(DataSource dataSource, String query, List<?> parameters,
            int fetchSize, int queryTimeoutSeconds, boolean finite) {
        public Settings {
            Objects.requireNonNull(dataSource, "dataSource");
            if (Objects.requireNonNull(query, "query").isBlank() || fetchSize < 0 || queryTimeoutSeconds < 0) {
                throw new IllegalArgumentException("Expected a query and non-negative JDBC limits");
            }
            parameters = Collections.unmodifiableList(new ArrayList<>(parameters));
        }

        public Settings(DataSource dataSource, String query, List<?> parameters) {
            this(dataSource, query, parameters, 100, 30, false);
        }

        @Override
        public String toString() {
            return "JdbcDataProvider.Settings";
        }
    }

    @Override
    public String id() {
        return "jdbc";
    }
    @Override
    public Class<Settings> settingsType() {
        return Settings.class;
    }
    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.CURSOR);
    }

    @Override
    public Set<Capability> capabilities(Settings settings) {
        return settings.finite() ? Set.of(Capability.CURSOR, Capability.FINITE) : capabilities();
    }

    @Override
    public void validate(Settings settings, DataSchema schema) {
        if (schema.columns().isEmpty()) {
            throw new IllegalArgumentException("JDBC requires at least one column");
        }
        var names = new java.util.HashSet<String>();
        for (var column : schema.columns()) {
            if (!names.add(normalize(column.name()))) {
                throw new IllegalArgumentException("JDBC schema column names must be distinct ignoring case");
            }
        }
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) throws Exception {
        validate(settings, schema);
        Connection connection = null;
        PreparedStatement statement = null;
        try {
            connection = settings.dataSource().getConnection();
            connection.setReadOnly(true);
            statement = connection.prepareStatement(settings.query(), ResultSet.TYPE_FORWARD_ONLY,
                    ResultSet.CONCUR_READ_ONLY);
            statement.setFetchSize(settings.fetchSize());
            statement.setQueryTimeout(settings.queryTimeoutSeconds());
            for (int i = 0; i < settings.parameters().size(); i++) {
                var value = settings.parameters().get(i);
                if (value instanceof Parameter parameter) {
                    statement.setObject(i + 1, parameter.value(), parameter.type());
                } else {
                    statement.setObject(i + 1, value);
                }
            }
            return new Cursor(connection, statement, schema);
        } catch (SQLException | RuntimeException failure) {
            throw closeAll(problem(null, null, "Could not prepare JDBC source"), null, statement, connection);
        } catch (Error failure) {
            var cleanup = closeAll(null, null, statement, connection);
            if (cleanup != null) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static final class Cursor implements DataCursor {
        private final Object cancelLock = new Object();
        private final Connection connection;
        private final PreparedStatement statement;
        private final DataSchema schema;
        private ResultSet results;
        private int[] columnIndices;
        private volatile boolean cancelled;
        private boolean resourcesClosed;
        private boolean closed;
        private boolean eof;
        private long record;

        private Cursor(Connection connection, PreparedStatement statement, DataSchema schema) {
            this.connection = connection;
            this.statement = statement;
            this.schema = schema;
        }

        @Override
        public synchronized Optional<DataRow> read() throws Exception {
            if (closed) {
                throw new IllegalStateException("Data cursor is closed");
            }
            if (eof) {
                return Optional.empty();
            }
            try {
                checkCancelled();
                if (results == null) {
                    results = statement.executeQuery();
                    columnIndices = resolveColumns();
                }
                checkCancelled();
                if (!results.next()) {
                    checkCancelled();
                    release(null);
                    eof = true;
                    return Optional.empty();
                }
                record++;
                var row = row();
                checkCancelled();
                return Optional.of(row);
            } catch (InterruptedException stopped) {
                closeAfterFailure(stopped);
                throw stopped;
            } catch (SourceReadException failure) {
                closeAfterFailure(failure);
                throw failure;
            } catch (SQLException | RuntimeException failure) {
                Exception safe = cancelled
                        ? new InterruptedException("JDBC reading cancelled")
                        : problem(record == 0 ? null : record, null, "Could not read JDBC source");
                closeAfterFailure(safe);
                throw safe;
            } catch (Error failure) {
                closeAfterFailure(failure);
                throw failure;
            }
        }

        private int[] resolveColumns() throws SQLException, SourceReadException {
            var metadata = results.getMetaData();
            int width = metadata.getColumnCount();
            if (width != schema.columns().size()) {
                throw problem(null, null, "Result width differs from the declared schema");
            }
            var indices = new HashMap<String, Integer>();
            for (int i = 1; i <= width; i++) {
                if (indices.putIfAbsent(normalize(metadata.getColumnLabel(i)), i) != null) {
                    throw problem(null, null, "Duplicate JDBC result label");
                }
            }
            var aligned = new int[width];
            for (int i = 0; i < width; i++) {
                var column = schema.columns().get(i);
                var index = indices.get(normalize(column.name()));
                if (index == null) {
                    throw problem(null, column.name(), "Missing JDBC result label");
                }
                aligned[i] = index;
            }
            return aligned;
        }

        private DataRow row() throws SourceReadException {
            var values = new ArrayList<>(columnIndices.length);
            for (int i = 0; i < columnIndices.length; i++) {
                var column = schema.columns().get(i);
                try {
                    var value = cell(column.type(), columnIndices[i]);
                    if (value == null && !column.nullable()) {
                        throw new IllegalArgumentException();
                    }
                    values.add(value);
                } catch (SQLException | RuntimeException invalid) {
                    throw problem(record, column.name(), "Expected " + column.type());
                }
            }
            return new DataRow(schema, values);
        }

        private Object cell(DataType type, int index) throws SQLException {
            if (type == DataType.INSTANT) {
                var value = results.getObject(index, OffsetDateTime.class);
                return value == null ? null : value.toInstant();
            }
            var value = results.getObject(index);
            if (value == null) {
                return null;
            }
            return switch (type) {
                case STRING -> String.class.cast(value);
                case BOOLEAN -> Boolean.class.cast(value);
                case LONG -> decimal(value).longValueExact();
                case DECIMAL -> decimal(value);
                case UUID -> value instanceof UUID uuid ? uuid : uuid(String.class.cast(value));
                case INSTANT -> Instant.class.cast(value);
            };
        }

        private void checkCancelled() throws InterruptedException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("JDBC reading cancelled");
            }
        }

        @Override
        public void requestCancel() throws SourceReadException {
            synchronized (cancelLock) {
                if (cancelled || resourcesClosed) {
                    return;
                }
                cancelled = true;
                try {
                    statement.cancel();
                } catch (SQLFeatureNotSupportedException unsupported) {
                    // The run can still wait for the pending read to exit.
                } catch (SQLException | RuntimeException failure) {
                    throw problem(null, null, "Could not cancel JDBC read");
                }
            }
        }

        private void closeAfterFailure(Throwable failure) {
            closed = true;
            try {
                release(null);
            } catch (SourceReadException cleanup) {
                failure.addSuppressed(cleanup);
            }
        }

        private void release(SourceReadException prior) throws SourceReadException {
            synchronized (cancelLock) {
                if (!resourcesClosed) {
                    resourcesClosed = true;
                    var failure = closeAll(prior, results, statement, connection);
                    results = null;
                    if (failure != null) {
                        throw failure;
                    }
                }
            }
        }

        @Override
        public synchronized void close() throws SourceReadException {
            closed = true;
            release(null);
        }
    }

    private static BigDecimal decimal(Object value) {
        return switch (value) {
            case BigDecimal decimal -> decimal;
            case BigInteger integer -> new BigDecimal(integer);
            case Byte number -> BigDecimal.valueOf(number.longValue());
            case Short number -> BigDecimal.valueOf(number.longValue());
            case Integer number -> BigDecimal.valueOf(number.longValue());
            case Long number -> BigDecimal.valueOf(number);
            default -> throw new IllegalArgumentException();
        };
    }

    private static UUID uuid(String text) {
        var value = UUID.fromString(text);
        if (!value.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static String normalize(String label) {
        return label.toLowerCase(Locale.ROOT);
    }

    private static SourceReadException closeAll(SourceReadException prior, ResultSet results,
            PreparedStatement statement, Connection connection) {
        for (var resource : new AutoCloseable[]{results, statement, connection}) {
            if (resource != null) {
                try {
                    resource.close();
                } catch (Exception | Error failure) {
                    var safe = problem(null, null, "Could not close JDBC resource");
                    if (prior == null) {
                        prior = safe;
                    } else {
                        prior.addSuppressed(safe);
                    }
                }
            }
        }
        return prior;
    }

    private static SourceReadException problem(Long record, String column, String detail) {
        return new SourceReadException(new SourceDiagnostic("jdbc", record, null, column, detail));
    }
}
