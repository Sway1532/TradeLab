package com.tradelab.live;

import com.tradelab.core.Bar;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Alpaca's REST API: account, positions, orders and price bars, for stocks/ETFs and crypto.
 * Reads are retried with a growing pause when the network or the server fails. Orders are never
 * blindly resent: every order carries a client order id, and after a failed send the client asks
 * the broker whether that id arrived before trying again, so a dropped connection cannot double an order.
 */
public final class AlpacaClient {
    public static final String PAPER_URL = "https://paper-api.alpaca.markets";
    public static final String REAL_URL = "https://api.alpaca.markets";
    public static final String DATA_URL = "https://data.alpaca.markets";

    /** The broker answered with an error status. */
    public static final class ApiException extends RuntimeException {
        public final int status;
        public final String body;

        ApiException(int status, String method, String url, String body) {
            super("Alpaca " + method + " " + url.replaceFirst("\\?.*", "") + " -> HTTP " + status + ": " + shorten(body));
            this.status = status;
            this.body = body;
        }

        boolean temporary() { return status >= 500 || status == 429 || status == 408; }
    }

    private final String tradingUrl, dataUrl, key, secret, feed;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public AlpacaClient(String tradingUrl, String dataUrl, String key, String secret, String feed, Clock clock) {
        this.tradingUrl = strip(tradingUrl);
        this.dataUrl = strip(dataUrl);
        this.key = key;
        this.secret = secret;
        this.feed = feed;
        this.clock = clock;
    }

    public boolean realMoney() { return tradingUrl.equals(REAL_URL); }

    /** How this connection is labeled in logs and on the dashboard. */
    public String mode() { return realMoney() ? "REAL MONEY" : tradingUrl.equals(PAPER_URL) ? "Paper" : "Demo (simulated)"; }
    public String tradingUrl() { return tradingUrl; }

    // ---- account and positions ----

    public Map<String, Object> account() throws IOException, InterruptedException {
        return Json.obj(Json.parse(send("GET", tradingUrl + "/v2/account", null, true)));
    }

    /** Signed position in a symbol: positive long, negative short, 0 if none. */
    public double position(String symbol) throws IOException, InterruptedException {
        try {
            Map<String, Object> p = Json.obj(Json.parse(send("GET", tradingUrl + "/v2/positions/" + pathSymbol(symbol), null, true)));
            double q = Math.abs(Json.num(p, "qty", 0));
            return "short".equals(Json.str(p, "side")) ? -q : q;
        } catch (ApiException e) {
            if (e.status == 404) return 0;
            throw e;
        }
    }

    /** Closes the whole position at market. Does nothing if there is none. */
    public void closePosition(String symbol) throws IOException, InterruptedException {
        try {
            send("DELETE", tradingUrl + "/v2/positions/" + pathSymbol(symbol), null, true);
        } catch (ApiException e) {
            if (e.status != 404) throw e;
        }
    }

    // ---- orders ----

    /** Sends an order. The map must contain client_order_id. Returns the broker's order object. */
    public Map<String, Object> submit(Map<String, Object> order) throws IOException, InterruptedException {
        String cid = String.valueOf(order.get("client_order_id"));
        String body = Json.write(order);
        IOException last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                return Json.obj(Json.parse(send("POST", tradingUrl + "/v2/orders", body, false)));
            } catch (ApiException e) {
                if (!e.temporary()) throw e;
                last = new IOException(e.getMessage());
            } catch (IOException e) {
                last = e;
            }
            // The order may or may not have arrived. Ask before sending it again.
            clock.sleep(1000L << attempt);
            Map<String, Object> existing = orderByClientId(cid);
            if (existing != null) return existing;
        }
        throw last;
    }

    public Map<String, Object> order(String id) throws IOException, InterruptedException {
        return Json.obj(Json.parse(send("GET", tradingUrl + "/v2/orders/" + id + "?nested=true", null, true)));
    }

    /** The order with this client id, or null if the broker has none. */
    public Map<String, Object> orderByClientId(String cid) throws IOException, InterruptedException {
        try {
            return Json.obj(Json.parse(send("GET", tradingUrl + "/v2/orders:by_client_order_id?client_order_id=" + enc(cid), null, true)));
        } catch (ApiException e) {
            if (e.status == 404) return null;
            throw e;
        }
    }

    /** Open orders for a symbol, including the resting legs of bracket and OCO orders. */
    public List<Map<String, Object>> openOrders(String symbol) throws IOException, InterruptedException {
        String url = tradingUrl + "/v2/orders?status=open&limit=500&symbols=" + enc(symbol);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : Json.arr(Json.parse(send("GET", url, null, true)))) out.add(Json.obj(o));
        return out;
    }

    /** Cancels an order. An order that is already finished is not an error. */
    public void cancel(String id) throws IOException, InterruptedException {
        try {
            send("DELETE", tradingUrl + "/v2/orders/" + id, null, true);
        } catch (ApiException e) {
            if (e.status != 404 && e.status != 422) throw e;
        }
    }

    public void cancelAll(String symbol) throws IOException, InterruptedException {
        for (Map<String, Object> o : openOrders(symbol)) cancel(Json.str(o, "id"));
    }

    // ---- price bars ----

    /**
     * Bars with start time in [fromMs, toMs], oldest first, following pagination to the end.
     * timeframe is Alpaca's notation: 1Min, 5Min, 15Min, 30Min, 1Hour, 1Day. Stock bars are
     * split-adjusted so old history lines up with current prices.
     */
    public List<Bar> bars(String symbol, String timeframe, long fromMs, long toMs) throws IOException, InterruptedException {
        boolean crypto = isCrypto(symbol);
        List<Bar> out = new ArrayList<>();
        String token = null;
        do {
            StringBuilder u = new StringBuilder(dataUrl);
            if (crypto) u.append("/v1beta3/crypto/us/bars?symbols=").append(enc(symbol));
            else u.append("/v2/stocks/").append(enc(symbol)).append("/bars?adjustment=split&feed=").append(enc(feed));
            u.append(crypto ? "&" : "&").append("timeframe=").append(enc(timeframe))
                    .append("&start=").append(enc(Instant.ofEpochMilli(fromMs).toString()))
                    .append("&end=").append(enc(Instant.ofEpochMilli(toMs).toString()))
                    .append("&limit=10000&sort=asc");
            if (token != null) u.append("&page_token=").append(enc(token));
            Map<String, Object> page = Json.obj(Json.parse(send("GET", u.toString(), null, true)));
            Object raw = page.get("bars");
            if (crypto && raw instanceof Map) raw = Json.obj(raw).get(symbol);
            for (Object o : Json.arr(raw)) {
                Map<String, Object> b = Json.obj(o);
                String t = Json.str(b, "t");
                double c = Json.num(b, "c", Double.NaN);
                if (t == null || !(c > 0)) continue;
                out.add(new Bar(t, Instant.parse(t).toEpochMilli(), Json.num(b, "o", c), Json.num(b, "h", c),
                        Json.num(b, "l", c), c, Json.num(b, "v", 0)));
            }
            token = Json.str(page, "next_page_token");
        } while (token != null && !token.isEmpty());
        return out;
    }

    public static boolean isCrypto(String symbol) { return symbol.contains("/"); }

    // ---- plumbing ----

    private String send(String method, String url, String body, boolean retry) throws IOException, InterruptedException {
        IOException last = null;
        int tries = retry ? 5 : 1;
        for (int attempt = 0; attempt < tries; attempt++) {
            if (attempt > 0) clock.sleep(1000L << (attempt - 1));
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                        .header("APCA-API-KEY-ID", key).header("APCA-API-SECRET-KEY", secret).header("Accept", "application/json");
                if (body != null) b.header("Content-Type", "application/json");
                b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
                HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() / 100 == 2) return r.body() == null || r.body().isBlank() ? "{}" : r.body();
                ApiException e = new ApiException(r.statusCode(), method, url, r.body());
                if (!e.temporary() || !retry) throw e;
                last = new IOException(e.getMessage());
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    private static String pathSymbol(String symbol) { return enc(symbol.replace("/", "")); }
    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    private static String strip(String u) { return u.endsWith("/") ? u.substring(0, u.length() - 1) : u; }
    private static String shorten(String s) { return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s; }
}
