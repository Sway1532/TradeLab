package com.tradelab.live;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tradelab.core.Bar;
import com.tradelab.core.Series;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A stand-in for Alpaca that runs inside TradeLab: a small local web server that answers the
 * same requests (account, positions, orders, bars) from made-up price bars and fills orders
 * against them. `live --demo` trades against it so you can see the runner and dashboard work
 * with no account, and the tests use it to check the runner. It imitates the parts of Alpaca's
 * behaviour TradeLab relies on, as understood from Alpaca's documentation; it is not Alpaca.
 *
 * Fill rules: market orders fill at the open of the bar in progress; stop orders trigger when a
 * bar trades through them and fill at the stop or the open, whichever is worse; a bracket's
 * stop-loss and target become active on the bar after the entry; if one bar reaches both, the
 * stop-loss wins.
 */
public final class DemoBroker implements AutoCloseable {
    static {
        // Without this the JDK's built-in web server waits about 40 ms before sending each small reply.
        if (System.getProperty("sun.net.httpserver.nodelay") == null) System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    private final Map<String, Series> data;
    private final long interval;
    private final Clock clock;
    private final HttpServer server;
    private final Map<String, Double> pos = new HashMap<>();
    private final Map<String, Integer> done = new HashMap<>();
    private final List<Map<String, Object>> orders = new ArrayList<>();
    private double cash;
    private int requests, nextId = 1;
    private long barEnd;

    /** Test hooks: every Nth request fails with HTTP 500; refuse stop entries with attached exits. */
    public int failEvery;
    public boolean rejectStopBrackets;
    public int ordersAccepted, lostReplies;

    public DemoBroker(Map<String, Series> data, long intervalMs, Clock clock, double cash) throws IOException {
        this.data = data;
        this.interval = intervalMs;
        this.clock = clock;
        this.cash = cash;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    public synchronized double position(String symbol) { advance(); return pos.getOrDefault(symbol, 0.0); }
    public synchronized void addCash(double delta) { cash += delta; }
    @Override public void close() { server.stop(0); }

    /** Open orders that would protect or close a position (anything resting on the opposite side). */
    public synchronized int openOrderCount(String symbol) {
        advance();
        int n = 0;
        for (Map<String, Object> o : orders) if (o.get("symbol").equals(symbol) && isOpen(o)) n++;
        return n;
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod(), path = ex.getRequestURI().getPath();
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests++;
        boolean fail = failEvery > 0 && requests % failEvery == 0;
        // Some failures happen after the order was accepted, like a reply lost on the way back.
        boolean failAfter = fail && method.equals("POST") && (requests / failEvery) % 2 == 0;
        if (fail && !failAfter) { reply(ex, 500, "{\"message\":\"simulated outage\"}"); return; }
        try {
            advance();
            Object out = route(method, path, q, body);
            if (failAfter) { lostReplies++; reply(ex, 500, "{\"message\":\"simulated lost reply\"}"); }
            else reply(ex, 200, Json.write(out));
        } catch (Reject r) {
            reply(ex, r.status, "{\"message\":" + Json.write(r.getMessage()) + "}");
        } catch (RuntimeException e) {
            reply(ex, 500, "{\"message\":" + Json.write(String.valueOf(e)) + "}");
        }
    }

    private static final class Reject extends RuntimeException {
        final int status;
        Reject(int status, String msg) { super(msg); this.status = status; }
    }

    private Object route(String method, String path, Map<String, String> q, String body) {
        if (path.equals("/v2/account")) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("status", "ACTIVE");
            a.put("trading_blocked", false);
            a.put("account_blocked", false);
            a.put("cash", String.valueOf(cash));
            a.put("equity", String.valueOf(equity()));
            return a;
        }
        if (path.startsWith("/v2/positions/")) {
            String sym = symbolOf(path.substring("/v2/positions/".length()));
            double p = pos.getOrDefault(sym, 0.0);
            if (p == 0) throw new Reject(404, "position does not exist");
            if (method.equals("DELETE")) {
                Map<String, Object> o = newOrder(sym, Math.abs(p), p > 0 ? "sell" : "buy", "market", "close-" + nextId);
                orders.add(o);
                tryMarket(o);
                return o;
            }
            return Map.of("symbol", sym, "qty", String.valueOf(Math.abs(p)), "side", p > 0 ? "long" : "short");
        }
        if (path.equals("/v2/orders:by_client_order_id")) {
            for (Map<String, Object> o : orders) if (o.get("client_order_id").equals(q.get("client_order_id"))) return view(o);
            throw new Reject(404, "order not found");
        }
        if (path.equals("/v2/orders") && method.equals("GET")) {
            List<Object> out = new ArrayList<>();
            for (Map<String, Object> o : orders)
                if (isOpen(o) && (q.get("symbols") == null || q.get("symbols").equals(o.get("symbol")))) out.add(view(o));
            return out;
        }
        if (path.equals("/v2/orders") && method.equals("POST")) return create(Json.obj(Json.parse(body)));
        if (path.startsWith("/v2/orders/")) {
            String id = path.substring("/v2/orders/".length());
            for (Map<String, Object> o : orders) {
                if (!o.get("id").equals(id)) continue;
                if (method.equals("DELETE")) {
                    if (!isOpen(o)) throw new Reject(422, "order is not cancelable");
                    cancel(o);
                }
                return view(o);
            }
            throw new Reject(404, "order not found");
        }
        if (path.startsWith("/v2/stocks/") && path.endsWith("/bars")) {
            String sym = symbolOf(path.substring("/v2/stocks/".length(), path.length() - "/bars".length()));
            Series s = series(sym);
            long from = Instant.parse(q.get("start")).toEpochMilli(), to = Math.min(Instant.parse(q.get("end")).toEpochMilli(), clock.now());
            List<Object> bars = new ArrayList<>();
            for (int i = 0; i < s.size(); i++) {
                if (s.epoch[i] < from || s.epoch[i] > to) continue;
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("t", Instant.ofEpochMilli(s.epoch[i]).toString());
                b.put("o", s.open[i]); b.put("h", s.high[i]); b.put("l", s.low[i]); b.put("c", s.close[i]); b.put("v", s.volume[i]);
                bars.add(b);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("bars", bars);
            out.put("symbol", sym);
            out.put("next_page_token", null);
            return out;
        }
        throw new Reject(404, "unknown endpoint " + method + " " + path);
    }

    private Object create(Map<String, Object> req) {
        String sym = String.valueOf(req.get("symbol")), cid = String.valueOf(req.get("client_order_id"));
        series(sym);
        for (Map<String, Object> o : orders) if (o.get("client_order_id").equals(cid)) throw new Reject(422, "client_order_id must be unique");
        String type = String.valueOf(req.get("type")), cls = req.get("order_class") == null ? "simple" : String.valueOf(req.get("order_class"));
        double qty = Json.num(req, "qty", 0);
        if (!(qty > 0)) throw new Reject(422, "qty must be > 0");
        if (rejectStopBrackets && type.equals("stop") && (cls.equals("bracket") || cls.equals("oto")))
            throw new Reject(422, "bracket orders must be entry orders of type market or limit");
        String side = String.valueOf(req.get("side")), exitSide = side.equals("buy") ? "sell" : "buy";
        Map<String, Object> o = newOrder(sym, qty, side, type, cid);
        o.put("order_class", cls);
        o.put("stop_price", req.get("stop_price"));
        o.put("limit_price", req.get("limit_price"));
        List<Map<String, Object>> legs = new ArrayList<>();
        if (cls.equals("bracket") || cls.equals("oto") || cls.equals("oco")) {
            boolean active = cls.equals("oco");
            if (req.get("take_profit") != null && !cls.equals("oco")) {
                Map<String, Object> tp = newOrder(sym, qty, exitSide, "limit", cid + "-tp");
                tp.put("limit_price", Json.obj(req.get("take_profit")).get("limit_price"));
                tp.put("status", "held");
                legs.add(tp);
            }
            Map<String, Object> sl = newOrder(sym, qty, cls.equals("oco") ? side : exitSide, "stop", cid + "-sl");
            sl.put("stop_price", Json.obj(req.get("stop_loss")).get("stop_price"));
            sl.put("status", active ? "new" : "held");
            legs.add(sl);
            for (Map<String, Object> l : legs) l.put("parent", o.get("id"));
        }
        o.put("legs", legs);
        orders.add(o);
        orders.addAll(legs);
        ordersAccepted++;
        if (type.equals("market")) tryMarket(o);
        return view(o);
    }

    private Map<String, Object> newOrder(String sym, double qty, String side, String type, String cid) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", "demo-" + (nextId++));
        o.put("client_order_id", cid);
        o.put("symbol", sym);
        o.put("qty", String.valueOf(qty));
        o.put("side", side);
        o.put("type", type);
        o.put("status", "new");
        o.put("filled_qty", "0");
        o.put("filled_avg_price", null);
        o.put("submitted", (double) clock.now());
        return o;
    }

    private Map<String, Object> view(Map<String, Object> o) {
        Map<String, Object> v = new LinkedHashMap<>(o);
        v.remove("submitted");
        v.remove("parent");
        return v;
    }

    private static boolean isOpen(Map<String, Object> o) {
        return List.of("new", "held", "accepted").contains(String.valueOf(o.get("status")));
    }

    private void cancel(Map<String, Object> o) {
        o.put("status", "canceled");
        for (Map<String, Object> x : orders) if (o.get("id").equals(x.get("parent")) && isOpen(x)) x.put("status", "canceled");
    }

    // ---- fills ----

    /** A market order fills at the open of the bar in progress; with the market closed it waits for the next bar. */
    private void tryMarket(Map<String, Object> o) {
        Series s = series(String.valueOf(o.get("symbol")));
        long now = clock.now();
        for (int i = s.size() - 1; i >= 0; i--) {
            if (s.epoch[i] > now) continue;
            if (now < s.epoch[i] + interval) fill(o, s.open[i]);
            return;
        }
    }

    private void advance() {
        long now = clock.now();
        for (Map.Entry<String, Series> e : data.entrySet()) {
            Series s = e.getValue();
            int i = done.getOrDefault(e.getKey(), -1) + 1;
            for (; i < s.size() && s.epoch[i] + interval <= now; i++) processBar(e.getKey(), s, i);
            done.put(e.getKey(), i - 1);
            // Market orders left waiting while the market was closed fill at the first bar after their submission.
            for (Map<String, Object> o : new ArrayList<>(orders)) {
                if (!o.get("symbol").equals(e.getKey()) || !o.get("type").equals("market") || !o.get("status").equals("new")) continue;
                for (int k = 0; k < s.size(); k++)
                    if (s.epoch[k] >= (Double) o.get("submitted") && s.epoch[k] <= now) { fill(o, s.open[k]); break; }
            }
        }
    }

    private void processBar(String sym, Series s, int i) {
        barEnd = s.epoch[i] + interval;
        try { processBarOrders(sym, s, i); } finally { barEnd = 0; }
    }

    private void processBarOrders(String sym, Series s, int i) {
        for (Map<String, Object> o : new ArrayList<>(orders)) {
            if (!o.get("symbol").equals(sym) || !o.get("status").equals("new")) continue;
            if (s.epoch[i] + interval <= (Double) o.get("submitted")) continue;       // bar ended before the order existed
            boolean buy = o.get("side").equals("buy");
            String type = String.valueOf(o.get("type"));
            if (type.equals("stop")) {
                double stop = Json.num(o, "stop_price", Double.NaN);
                if (buy ? s.high[i] >= stop : s.low[i] <= stop) fill(o, buy ? Math.max(s.open[i], stop) : Math.min(s.open[i], stop));
            }
        }
        // Targets after stops, so a bar that reaches both counts as stopped out.
        for (Map<String, Object> o : new ArrayList<>(orders)) {
            if (!o.get("symbol").equals(sym) || !o.get("status").equals("new") || !o.get("type").equals("limit")) continue;
            if (s.epoch[i] + interval <= (Double) o.get("submitted")) continue;
            boolean buy = o.get("side").equals("buy");
            double lim = Json.num(o, "limit_price", Double.NaN);
            if (buy ? s.low[i] <= lim : s.high[i] >= lim) fill(o, lim);
        }
    }

    private void fill(Map<String, Object> o, double px) {
        double qty = Json.num(o, "qty", 0), signed = o.get("side").equals("buy") ? qty : -qty;
        String sym = String.valueOf(o.get("symbol"));
        pos.merge(sym, signed, Double::sum);
        if (Math.abs(pos.get(sym)) < 1e-9) pos.put(sym, 0.0);
        cash -= signed * px;
        o.put("status", "filled");
        o.put("filled_qty", String.valueOf(qty));
        o.put("filled_avg_price", String.valueOf(px));
        for (Map<String, Object> x : orders) {
            if (x == o) continue;
            if (o.get("id").equals(x.get("parent"))) {
                if (x.get("status").equals("held")) {
                    x.put("status", "new");                   // the entry filled: its exits go live from the next bar
                    x.put("submitted", (double) (barEnd > 0 ? barEnd : clock.now()));
                } else if (isOpen(x)) x.put("status", "canceled");   // one side of a one-cancels-other pair filled
                continue;
            }
            boolean sibling = o.get("parent") != null && (o.get("parent").equals(x.get("parent")) || o.get("parent").equals(x.get("id")));
            if (sibling && isOpen(x)) x.put("status", "canceled");
        }
    }

    private double equity() {
        double e = cash;
        long now = clock.now();
        for (Map.Entry<String, Series> d : data.entrySet()) {
            double p = pos.getOrDefault(d.getKey(), 0.0);
            if (p == 0) continue;
            Series s = d.getValue();
            double last = s.close[0];
            for (int i = 0; i < s.size() && s.epoch[i] <= now; i++) last = s.epoch[i] + interval <= now ? s.close[i] : s.open[i];
            e += p * last;
        }
        return e;
    }

    private Series series(String sym) {
        Series s = data.get(sym);
        if (s == null) throw new Reject(422, "unknown symbol " + sym + " (the demo broker has " + data.keySet() + ")");
        return s;
    }

    private String symbolOf(String raw) {
        String s = URLDecoder.decode(raw, StandardCharsets.UTF_8);
        return s;
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String kv : raw.split("&")) {
            String[] p = kv.split("=", 2);
            m.put(URLDecoder.decode(p[0], StandardCharsets.UTF_8), p.length > 1 ? URLDecoder.decode(p[1], StandardCharsets.UTF_8) : "");
        }
        return m;
    }

    private static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(code, out.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(out); }
    }

    /** Made-up 5-minute bars for US market hours: `days` trading days ending around `endMs`. */
    public static Series syntheticSession(long endMs, int days, long intervalMs, long seed, double startPrice) {
        java.util.Random r = new java.util.Random(seed);
        java.time.ZoneId ny = java.time.ZoneId.of("America/New_York");
        java.time.LocalDate d = Instant.ofEpochMilli(endMs).atZone(ny).toLocalDate().minusDays((long) (days * 1.5) + 3);
        List<Bar> out = new ArrayList<>();
        double p = startPrice, drift = 0;
        int n = 0;
        while (n < days) {
            d = d.plusDays(1);
            if (d.getDayOfWeek().getValue() > 5) continue;
            n++;
            p *= Math.exp(r.nextGaussian() * 0.006);
            long t = d.atTime(9, 30).atZone(ny).toInstant().toEpochMilli(), end = d.atTime(16, 0).atZone(ny).toInstant().toEpochMilli();
            for (; t < end; t += intervalMs) {
                if (r.nextInt(40) == 0) drift = r.nextGaussian() * 0.0006;
                double o = p, c = o * Math.exp(drift + r.nextGaussian() * 0.0016);
                double h = Math.max(o, c) * (1 + Math.abs(r.nextGaussian()) * 0.0006), l = Math.min(o, c) * (1 - Math.abs(r.nextGaussian()) * 0.0006);
                out.add(new Bar(Instant.ofEpochMilli(t).toString(), t, c2(o), c2(h), c2(l), c2(c), 1000 + r.nextInt(5000)));
                p = c2(c);
            }
        }
        return new Series(out);
    }

    private static double c2(double x) { return Math.round(x * 100) / 100.0; }
}
