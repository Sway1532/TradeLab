package com.tradelab.live;

import com.tradelab.Args;
import com.tradelab.Main;
import com.tradelab.core.Bar;
import com.tradelab.core.Instrument;
import com.tradelab.core.Series;
import com.tradelab.core.Session;
import com.tradelab.core.Times;
import com.tradelab.strategy.StrategyRegistry;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The `live` and `download` commands. */
public final class LiveCli {
    private LiveCli() {}

    public static void run(String cmd, Args a) throws Exception {
        if (cmd.equals("download")) download(a);
        else live(a);
    }

    // ---- live ----

    private static void live(Args a) throws Exception {
        boolean demo = a.has("demo"), real = a.has("real-money");
        if (demo && real) throw new IllegalArgumentException("--demo and --real-money cannot be combined");
        List<String> symbols = symbols(a, demo ? "DEMO1,DEMO2" : null);
        Instrument ins = Main.instrument(a, symbols.stream().allMatch(AlpacaClient::isCrypto) ? "crypto" : "us-stock");
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        Map<String, Double> params = new TreeMap<>(e.defaults());
        for (String kv : a.all("param")) {
            String[] p = kv.split("=", 2);
            if (p.length != 2 || !params.containsKey(p[0])) throw new IllegalArgumentException("Bad --param '" + kv + "'. " + e.name() + " takes " + params.keySet());
            params.put(p[0], Double.parseDouble(p[1]));
        }
        String tf = a.get("timeframe", "5Min");
        double budget = a.getDouble("budget", 10_000), fraction = a.getDouble("fraction", 1.0);
        double sleeve = budget / symbols.size();
        if (real) {
            for (String need : List.of("budget", "max-daily-loss", "max-order-value"))
                if (!a.has(need)) throw new IllegalArgumentException("--real-money needs --" + need + " set explicitly, so the limits are your own choice and not a default");
        }
        Path dir = Path.of(a.get("state-dir", demo ? "live-demo" : real ? "live-real" : "live-paper"));
        LiveConfig cfg = new LiveConfig(symbols, e.name(), params, ins, tf, budget, fraction, a.getDouble("risk", 0.01),
                a.getInt("max-hold", 0), a.has("flat-at-close"), (long) (a.getDouble("flatten-min", 5) * 60_000), !a.has("long-only"),
                a.has("enter-now"), a.has("adopt"), a.getDouble("max-daily-loss", 0.02 * budget),
                a.getDouble("max-order-value", sleeve * Math.max(1, fraction) * 1.05), dir, a.getInt("history-bars", 600),
                (long) (a.getDouble("poll-sec", 5) * 1000), a.getInt("entry-offset-ticks", 1));
        cfg.intervalMs();
        Files.createDirectories(dir);

        Clock clock = Clock.SYSTEM;
        AlpacaClient client;
        DemoBroker broker = null;
        if (demo) {
            if (cfg.intervalMs() != 300_000) throw new IllegalArgumentException("--demo runs on 5Min bars only");
            for (String f : List.of("state.properties", "equity.csv", "KILL")) Files.deleteIfExists(dir.resolve(f));
            long end = java.time.Instant.parse("2026-03-13T21:00:00Z").toEpochMilli();
            Map<String, Series> data = new LinkedHashMap<>();
            long seed = a.getLong("data-seed", 7);
            for (String s : symbols) data.put(s, DemoBroker.syntheticSession(end, 45, 300_000, seed++, 80 + 40 * data.size()));
            Series first = data.values().iterator().next();
            DemoClock dc = new DemoClock(first.epoch[first.size() - 78 * 15] + 600_000, a.getDouble("speed", 60), ins.session());
            clock = dc;
            broker = new DemoBroker(data, 300_000, clock, 100_000);
            client = new AlpacaClient(broker.url(), broker.url(), "demo", "demo", "iex", clock);
            System.out.println("DEMO: simulated broker, made-up prices, time running " + (int) dc.speed + "x faster than real. No account is involved.");
        } else {
            String key = System.getenv("APCA_API_KEY_ID"), secret = System.getenv("APCA_API_SECRET_KEY");
            if (key == null || key.isBlank() || secret == null || secret.isBlank())
                throw new IllegalArgumentException("Set your Alpaca keys in the environment first: APCA_API_KEY_ID and APCA_API_SECRET_KEY"
                        + " (paper keys for a paper run; they are different from real-account keys). Or try `live --demo`, which needs no account.");
            client = new AlpacaClient(real ? AlpacaClient.REAL_URL : AlpacaClient.PAPER_URL, AlpacaClient.DATA_URL, key, secret, a.get("feed", "iex"), clock);
            if (real) System.out.println("""
                    ************************************************************
                    REAL MONEY: orders from this run go to your real account.
                    Stop it with Ctrl+C, the dashboard's kill switch, or a file
                    named KILL in the state folder.
                    ************************************************************""");
        }
        String hook = a.get("alert-webhook", System.getenv("TRADELAB_ALERT_WEBHOOK"));
        Alerts alerts = new Alerts(dir, hook, clock);
        LiveTrader trader = new LiveTrader(cfg, client, alerts, clock);
        Dashboard dash = null;
        if (!a.has("no-dashboard")) {
            dash = new Dashboard(trader, a.getInt("port", 8787));
            System.out.println("Dashboard: http://127.0.0.1:" + dash.port() + "  (this computer only)");
        }
        System.out.println("Market " + ins.describe());
        System.out.printf("Limits: budget %.2f (%.2f per symbol), daily loss limit %.2f, largest order %.2f. State folder: %s%n", budget, sleeve,
                cfg.maxDailyLoss(), cfg.maxOrderValue(), dir.toAbsolutePath());
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            trader.requestStop();
            main.interrupt();
            System.out.println("Stopping. Open positions and their stop orders stay at the broker; restart to resume managing them.");
        }));
        try {
            trader.run();
        } catch (InterruptedException stopped) {
            // normal shutdown
        } finally {
            if (dash != null) dash.close();
            if (broker != null) broker.close();
        }
    }

    /** Runs faster than real time and skips the hours when the market is closed, so a demo shows trading straight away. */
    static final class DemoClock implements Clock {
        final double speed;
        private final Session session;
        private final long wall0 = System.currentTimeMillis();
        private long base;

        DemoClock(long start, double speed, Session session) {
            this.base = start;
            this.speed = Math.max(1, speed);
            this.session = session;
        }

        @Override public synchronized long now() { return base + (long) ((System.currentTimeMillis() - wall0) * speed); }

        @Override public void sleep(long ms) throws InterruptedException {
            Thread.sleep(Math.max(1, (long) (ms / speed)));
            synchronized (this) {
                long t = base + (long) ((System.currentTimeMillis() - wall0) * speed), probe = t;
                if (session.hasHours() && !session.contains(t - 20 * 60_000)) {
                    while (!session.contains(probe + 10 * 60_000) && probe - t < 5 * 86_400_000L) probe += 60_000;
                    base += probe - t;
                }
            }
        }
    }

    // ---- download ----

    private static void download(Args a) throws Exception {
        String key = System.getenv("APCA_API_KEY_ID"), secret = System.getenv("APCA_API_SECRET_KEY");
        if (key == null || key.isBlank() || secret == null || secret.isBlank())
            throw new IllegalArgumentException("Set your Alpaca keys in the environment first: APCA_API_KEY_ID and APCA_API_SECRET_KEY (paper-account keys work for data)");
        List<String> symbols = symbols(a, null);
        String tf = a.get("timeframe", "1Day");
        LiveConfig.intervalMs(tf);
        long now = System.currentTimeMillis();
        long from = a.has("start") ? Times.parse(a.get("start", null), ZoneOffset.UTC) : now - 2 * 365L * 86_400_000L;
        // Without a paid data plan Alpaca does not serve the most recent 15 minutes of full-market data.
        long to = Math.min(a.has("end") ? Times.parse(a.get("end", null), ZoneOffset.UTC) : now, now - 16 * 60_000);
        Path out = Path.of(a.get("out", "data"));
        Files.createDirectories(out);
        AlpacaClient client = new AlpacaClient(AlpacaClient.PAPER_URL, AlpacaClient.DATA_URL, key, secret, a.get("feed", "sip"), Clock.SYSTEM);
        for (String s : symbols) {
            List<Bar> bars = new ArrayList<>();
            long chunk = 60L * 86_400_000L;
            for (long t = from; t < to; t += chunk) bars.addAll(client.bars(s, tf, t, Math.min(to, t + chunk - 1)));
            Path f = out.resolve(s.replace("/", "") + ".csv");
            try (PrintWriter w = new PrintWriter(f.toFile())) {
                w.println("time,open,high,low,close,volume");
                for (Bar b : bars) w.println(b.time() + "," + b.open() + "," + b.high() + "," + b.low() + "," + b.close() + "," + b.volume());
            }
            System.out.printf("%s: %d %s bars%s -> %s%n", s, bars.size(), tf,
                    bars.isEmpty() ? "" : " (" + bars.get(0).time() + " to " + bars.get(bars.size() - 1).time() + ")", f);
            if (bars.isEmpty()) System.out.println("  no data returned: check the symbol and the date range");
        }
        System.out.println("Times are UTC. Stock prices are split-adjusted. Intraday stock files include pre-market and after-hours bars:"
                + " add --session-only when backtesting them.");
    }

    // ---- helpers ----

    private static List<String> symbols(Args a, String def) {
        String raw = a.get("symbols", def);
        if (raw == null) throw new IllegalArgumentException("Give --symbols, for example --symbols SPY,AAPL or --symbols BTC/USD");
        List<String> out = new ArrayList<>();
        for (String s : raw.split(",")) if (!s.isBlank()) out.add(s.trim().toUpperCase());
        if (out.isEmpty()) throw new IllegalArgumentException("--symbols is empty");
        return out;
    }

}
