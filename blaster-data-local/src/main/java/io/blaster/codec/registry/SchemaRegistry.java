package io.blaster.codec.registry;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.blaster.codec.registry.RegistryException.Reason;
import io.blaster.codec.registry.RegistryResponse.Lookup;

import org.apache.avro.Schema;

/** Concurrent read-only Confluent client. Close after all dependent operations finish. */
public final class SchemaRegistry implements AutoCloseable {
    private static final int DEFAULT_CAPACITY = 128;
    private final LinkedHashMap<Integer, Schema> schemas = new LinkedHashMap<>(16, 0.75f, true);
    private final int capacity;
    private final String base;
    private final int maxResponseBytes;
    private final HttpClient client;

    public SchemaRegistry(URI endpoint, int maxResponseBytes) {
        this(endpoint, maxResponseBytes, DEFAULT_CAPACITY);
    }

    public SchemaRegistry(URI endpoint, int maxResponseBytes, int capacity) {
        if (capacity <= 0) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null || maxResponseBytes <= 0
                || !("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        String address = endpoint.toASCIIString();
        base = address.endsWith("/") ? address : address + "/";
        this.capacity = capacity;
        this.maxResponseBytes = maxResponseBytes;
        client = HttpClient.newHttpClient();
    }

    /** The caller supplies the remaining operation budget and can interrupt the waiting thread. */
    public Schema writerSchema(int id, Duration remaining) {
        var budget = new LookupBudget(remaining);
        var schema = resolve(id, budget);

        // Avro schemas expose mutable properties and aliases. Never lend out a cached instance.
        var copy = new Schema.Parser().parse(schema.toString());
        budget.remaining();

        return copy;
    }

    Schema resolve(int id, LookupBudget budget) {
        if (id <= 0) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        synchronized (schemas) {
            budget.remaining();
            var hit = schemas.get(id);
            if (hit != null) {
                return hit;
            }
        }

        // Independent misses may overlap. No caller waits on another caller's network budget.
        var schema = RegistryResponse.parse(get(Lookup.ID, "schemas/ids/" + id, budget));

        synchronized (schemas) {
            budget.remaining();
            schemas.put(id, schema);
            if (schemas.size() > capacity) {
                schemas.pollFirstEntry();
            }
        }

        return schema;
    }

    /** Resolve a concrete subject version once, before producing any messages. */
    public RegisteredWriter prepare(String subject, int version, Duration remaining) {
        var budget = new LookupBudget(remaining);
        if (subject == null || subject.isBlank() || subject.equals(".") || subject.equals("..")
                || !StandardCharsets.UTF_8.newEncoder().canEncode(subject) || version <= 0) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        String segment = URLEncoder.encode(subject, StandardCharsets.UTF_8).replace("+", "%20");
        byte[] response = get(Lookup.SUBJECT_VERSION, "subjects/" + segment + "/versions/" + version, budget);
        var selected = RegistryResponse.select(response, subject, version);
        budget.remaining();

        return selected;
    }

    private byte[] get(Lookup lookup, String path, LookupBudget budget) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base + path))
                    .header("Accept", "application/vnd.schemaregistry.v1+json")
                    .timeout(Duration.ofNanos(budget.remaining()))
                    .GET().build();

            var response = exchange(request, budget);
            budget.remaining();

            return switch (response.statusCode()) {
                case 200 -> response.body();
                case 404 -> throw new RegistryException(RegistryResponse.classifyNotFound(response.body(), lookup));
                default -> throw new RegistryException(Reason.HTTP_STATUS);
            };
        } catch (RegistryException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RegistryException(Reason.TRANSPORT);
        }
    }

    private HttpResponse<byte[]> exchange(HttpRequest request, LookupBudget budget) {
        var pending = client.sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), maxResponseBytes));
        try {
            // Cover the complete body even when the server stalls after sending headers.
            return pending.get(budget.remaining(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RegistryException(Reason.CANCELLED);
        } catch (TimeoutException timeout) {
            throw new RegistryException(Reason.TIMEOUT);
        } catch (ExecutionException failure) {
            throw new RegistryException(failure.getCause() instanceof HttpTimeoutException
                    ? Reason.TIMEOUT
                    : Reason.TRANSPORT);
        } finally {
            if (!pending.isDone()) {
                pending.cancel(true);
            }
        }
    }

    @Override
    public void close() {
        client.close();

        synchronized (schemas) {
            schemas.clear();
        }
    }
}
