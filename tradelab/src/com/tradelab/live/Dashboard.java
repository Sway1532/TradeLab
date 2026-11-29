package com.tradelab.live;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Web dashboard served by the runner itself. It listens only on this computer (127.0.0.1): it
 * has no login, and its kill-switch button closes positions, so it must not be exposed to a
 * network. To view it from another machine, use an SSH tunnel to the server.
 */
public final class Dashboard implements AutoCloseable {
    private final HttpServer server;

    public Dashboard(LiveTrader trader, int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", ex -> {
            if (!ex.getRequestURI().getPath().equals("/")) { send(ex, 404, "text/plain", "not found"); return; }
            send(ex, 200, "text/html; charset=utf-8", DashboardPage.HTML);
        });
        server.createContext("/api/status", ex -> send(ex, 200, "application/json", trader.snapshot()));
        control("/api/kill", () -> { if (!Files.exists(trader.killFile())) Files.createFile(trader.killFile()); });
        control("/api/resume", () -> Files.deleteIfExists(trader.killFile()));
        server.start();
    }

    public int port() { return server.getAddress().getPort(); }

    private interface Action { void run() throws IOException; }

    private void control(String path, Action action) {
        server.createContext(path, ex -> {
            // A page on another website cannot attach this header to a request, which blocks drive-by clicks.
            if (!ex.getRequestMethod().equals("POST") || ex.getRequestHeaders().getFirst("X-TradeLab") == null) {
                send(ex, 403, "text/plain", "forbidden");
                return;
            }
            action.run();
            send(ex, 200, "application/json", "{\"ok\":true}");
        });
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, out.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(out); }
    }

    @Override public void close() { server.stop(0); }
}
