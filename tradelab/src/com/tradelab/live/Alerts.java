package com.tradelab.live;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Event log and alerts. Every event goes to the console, to events.log and to the dashboard.
 * Events marked as alerts are also posted to an optional webhook (Slack, Discord and most
 * chat tools accept the JSON sent here), so problems reach your phone.
 */
public final class Alerts {
    public record Event(long time, String level, String text) {}

    private final Path logFile;
    private final String webhook;
    private final Clock clock;
    private final Deque<Event> recent = new ArrayDeque<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    public Alerts(Path dir, String webhook, Clock clock) {
        this.logFile = dir == null ? null : dir.resolve("events.log");
        this.webhook = webhook;
        this.clock = clock;
    }

    public void info(String text) { add("info", text); }

    /** Something the owner should know about now: also sent to the webhook. */
    public void alert(String text) {
        add("ALERT", text);
        if (webhook == null || webhook.isBlank()) return;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("text", "TradeLab: " + text);       // Slack and compatible
            body.put("content", "TradeLab: " + text);    // Discord
            HttpRequest req = HttpRequest.newBuilder(URI.create(webhook)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build();
            http.sendAsync(req, HttpResponse.BodyHandlers.discarding());
        } catch (RuntimeException e) {
            add("info", "could not send alert to webhook: " + e.getMessage());
        }
    }

    private synchronized void add(String level, String text) {
        Event e = new Event(clock.now(), level, text);
        recent.addLast(e);
        while (recent.size() > 200) recent.removeFirst();
        String line = Instant.ofEpochMilli(e.time()) + "  " + String.format("%-5s", level) + " " + text;
        System.out.println(line);
        if (logFile != null) {
            try {
                Files.writeString(logFile, line + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // The console copy still exists; never let logging stop trading logic.
            }
        }
    }

    public synchronized List<Event> recent() { return new ArrayList<>(recent); }
}
