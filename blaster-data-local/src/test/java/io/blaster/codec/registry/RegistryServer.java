package io.blaster.codec.registry;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

final class RegistryServer implements AutoCloseable {
    static final String ORDER = """
            {"type":"record","name":"Order","fields":[{"name":"id","type":"int"}]}
            """;
    static final String BODY = "{\"schema\":" + new JsonMapper().writeValueAsString(ORDER) + "}";

    final List<String> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private volatile HttpHandler handler;

    RegistryServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        reply(200, BODY);
        server.createContext("/", this::handle);
        server.start();
    }

    URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/registry");
    }

    void reply(int status, String body) {
        handler = exchange -> {
            exchange.sendResponseHeaders(status, 0);
            exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
        };
    }

    void respond(HttpHandler handler) {
        this.handler = handler;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            handler.handle(exchange);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
