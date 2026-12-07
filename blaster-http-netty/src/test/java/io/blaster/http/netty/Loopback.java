package io.blaster.http.netty;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class Loopback {
    private Loopback() {
    }

    public static ServerSocket listen() throws IOException {
        return new ServerSocket(0, 32, InetAddress.getLoopbackAddress());
    }

    public static URI uri(ServerSocket server, String path) {
        String host = server.getInetAddress().getHostAddress();
        if (host.contains(":")) {
            host = "[" + host + "]";
        }
        return URI.create("http://" + host + ":" + server.getLocalPort() + path);
    }

    public static void send(Socket socket, String wire) throws IOException {
        socket.getOutputStream().write(wire.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
    }

    public static List<String> request(Socket socket) throws IOException {
        InputStream input = socket.getInputStream();
        var lines = new ArrayList<String>();
        while (true) {
            String line = readLine(input);
            if (line.isEmpty()) {
                return lines;
            }
            lines.add(line);
        }
    }

    private static String readLine(InputStream input) throws IOException {
        var line = new StringBuilder();
        int next;
        while ((next = input.read()) != -1) {
            if (next == '\n') {
                return line.toString();
            }
            if (next != '\r') {
                line.append((char) next);
            }
        }
        throw new EOFException("Incomplete request");
    }
}
