package io.blaster.data.jdbc;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import javax.sql.DataSource;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataProviderCatalog;
import io.blaster.spi.data.SourceReadException;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JdbcDataProviderTest {
    private static final DataSchema ID = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void streamsParameterizedRowsFromAnEmbeddedDatabase() throws Exception {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:orders");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            prepareOrders(statement);

            var settings = new JdbcDataProvider.Settings(dataSource,
                    "SELECT note, id, price, placed, customer, active FROM orders WHERE id >= ? ORDER BY id",
                    List.of(3L), 2, 10, true);
            var schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG),
                    new DataSchema.Column("price", DataType.DECIMAL), new DataSchema.Column("placed", DataType.INSTANT),
                    new DataSchema.Column("customer", DataType.UUID), new DataSchema.Column("active", DataType.BOOLEAN),
                    new DataSchema.Column("note", DataType.STRING, true)));
            assertInstanceOf(JdbcDataProvider.class,
                    DataProviderCatalog.discover(getClass().getClassLoader()).require("jdbc"));
            try (var cursor = new JdbcDataProvider().open(settings, schema)) {
                var first = cursor.read().orElseThrow();
                assertEquals(3L, first.getLong("id"));
                assertEquals(new BigDecimal("5.120"), first.get("price"));
                assertEquals(Instant.parse("2026-03-29T01:00:00Z"), first.get("placed"));
                assertEquals(UUID.fromString("12345678-0000-4000-8000-000000000001"), first.get("customer"));
                assertTrue(first.getBoolean("active"));
                assertNull(first.get("note"));
                assertEquals(4L, cursor.read().orElseThrow().getLong("id"));
                assertTrue(cursor.read().isEmpty());
                assertTrue(cursor.read().isEmpty());
            }
            var invalid = new JdbcDataProvider.Settings(dataSource, "SELECT 'sensitive' AS id", List.of());
            try (var cursor = new JdbcDataProvider().open(invalid, ID)) {
                var failure = assertThrows(SourceReadException.class, cursor::read);
                assertEquals("id", failure.diagnostic().field());
                assertFalse(failure.toString().contains("sensitive"));
            }
            assertFalse(invalid.toString().contains("sensitive"));
        }
    }

    private static void prepareOrders(Statement statement) throws SQLException {
        statement.execute("CREATE TABLE orders (id BIGINT, price DECIMAL(8,3), placed TIMESTAMP WITH TIME ZONE,"
                + " customer UUID, active BOOLEAN, note VARCHAR)");
        statement.execute(
                "INSERT INTO orders VALUES (3, 5.120, TIMESTAMP WITH TIME ZONE '2026-03-29 03:00:00+02:00',"
                        + " UUID '12345678-0000-4000-8000-000000000001', TRUE, NULL)");
        statement.execute(
                "INSERT INTO orders VALUES (4, 8.200, TIMESTAMP WITH TIME ZONE '2026-03-29 09:00:00+00:00',"
                        + " UUID '12345678-0000-4000-8000-000000000002', FALSE, 'ready')");
    }

    @Test
    void statementCancelsWhileReadIsBlockedAndResourcesCloseInReverseOrder() throws Exception {
        var entered = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var order = new CopyOnWriteArrayList<String>();
        var source = blockingSource(entered, unblock, order);
        var settings = new JdbcDataProvider.Settings(source, "SELECT id FROM orders", List.of());

        try (var cursor = new JdbcDataProvider().open(settings, ID)) {
            var outcome = new CompletableFuture<Exception>();
            Thread.startVirtualThread(() -> {
                try {
                    cursor.read();
                    outcome.complete(null);
                } catch (Exception failure) {
                    outcome.complete(failure);
                }
            });

            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                cursor.requestCancel();
                cursor.requestCancel();
                assertEquals(List.of("cancel"), order);
            } finally {
                unblock.countDown();
            }

            assertInstanceOf(InterruptedException.class, outcome.get(5, TimeUnit.SECONDS));
        }

        assertEquals(List.of("cancel", "result", "statement", "connection"), order);
    }

    private static DataSource blockingSource(CountDownLatch entered, CountDownLatch unblock, List<String> order) {
        var metadata = proxy(ResultSetMetaData.class, (method, args) -> switch (method) {
            case "getColumnCount" -> 1;
            case "getColumnLabel" -> "id";
            default -> fail(method);
        });

        var rows = proxy(ResultSet.class, (method, args) -> switch (method) {
            case "getMetaData" -> metadata;
            case "next" -> {
                entered.countDown();
                try {
                    assertTrue(unblock.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException unexpected) {
                    throw new AssertionError(unexpected);
                }
                yield false;
            }
            case "close" -> {
                order.add("result");
                yield null;
            }
            default -> fail(method);
        });

        var statement = proxy(PreparedStatement.class, (method, args) -> switch (method) {
            case "setFetchSize", "setQueryTimeout" -> null;
            case "executeQuery" -> rows;
            case "cancel" -> {
                order.add("cancel");
                yield null;
            }
            case "close" -> {
                order.add("statement");
                yield null;
            }
            default -> fail(method);
        });

        var connection = proxy(Connection.class, (method, args) -> switch (method) {
            case "setReadOnly" -> {
                assertEquals(true, args[0]);
                yield null;
            }
            case "prepareStatement" -> statement;
            case "close" -> {
                order.add("connection");
                yield null;
            }
            default -> fail(method);
        });

        return proxy(DataSource.class,
                (method, args) -> method.equals("getConnection") ? connection : fail(method));
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> dispatch) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> dispatch.apply(method.getName(), args)));
    }
}
