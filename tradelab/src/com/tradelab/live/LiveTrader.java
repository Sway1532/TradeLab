package com.tradelab.live;

import com.tradelab.core.BacktestConfig;
import com.tradelab.core.Bar;
import com.tradelab.core.BracketEngine;
import com.tradelab.core.Instrument;
import com.tradelab.core.Series;
import com.tradelab.core.Session;
import com.tradelab.core.Sizing;
import com.tradelab.live.AlpacaClient.ApiException;
import com.tradelab.strategy.Bracket;
import com.tradelab.strategy.OrderStrategy;
import com.tradelab.strategy.Rule;
import com.tradelab.strategy.Strategy;
import com.tradelab.strategy.StrategyRegistry;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * The live trading loop: the same strategies as the backtest, driven by live bars and a real
 * (or paper) Alpaca account.
 *
 * Every few seconds it: checks the kill switch and the daily loss limit; fetches newly completed
 * bars; on a fresh bar asks the strategy what it wants; and works orders until the account
 * matches. All progress is saved to a state file, so after a crash or restart it carries on
 * from the broker's actual positions and orders.
 *
 * Target-position strategies (sma_cross, ...): when the strategy's target changes, the position
 * is moved to the new size with market orders. A reversal is done as a close, then an open.
 * Order strategies (pullback_h2l2, ...): each signal becomes a stop entry with an attached
 * stop-loss and target at the broker. If the broker refuses attached exits on a stop entry,
 * the entry is sent alone and the exits are placed the moment it fills.
 *
 * Differences from the backtest that cannot be avoided live: sizing uses a fixed budget per
 * symbol rather than compounding equity; with flat-at-close, positions are closed a few minutes
 * before the bell rather than at the final bar's close; and fills are whatever the market gives.
 */
public final class LiveTrader {
    private static final long INTRADAY_MAX = Sizing.INTRADAY_MAX_MS;

    static final class Sym {
        final String name;
        final Rule rule;
        final List<Bar> hist = new ArrayList<>();
        long lastBar, dueAt;
        // target strategies
        int target = Integer.MIN_VALUE;
        double wantQty = Double.NaN;
        int attempts;
        // order strategies
        String phase = "NONE", entryId, entryCid, setup = "";
        long placedBar;
        int validBars, side, held;
        double qty, stop = Double.NaN, tgt = Double.NaN;
        boolean managed;
        // shared
        double botQty, pos;
        long posAt, flatSince;
        boolean halted, expectFlat, flatAlerted;
        String flatDay = "", note = "";

        Sym(String name, Rule rule) { this.name = name; this.rule = rule; }
    }

    private final LiveConfig cfg;
    private final AlpacaClient client;
    private final Alerts alerts;
    private final Clock clock;
    private final Instrument ins;
    private final Session session;
    private final long interval;
    private final boolean intraday;
    private final double sleeve;
    private final BacktestConfig sizing;
    private final Path stateFile, killFile;
    private final List<Sym> syms = new ArrayList<>();
    private final List<String> decisions = new ArrayList<>();
    private final List<double[]> equityHistory = new ArrayList<>();

    private boolean nativeBrackets = true, killed, started;
    private String day = "", haltDay = "", lastError = "";
    private double equity = Double.NaN, dayStartEquity = Double.NaN;
    private long seq, lastEquityLog;
    private int failures;
    private volatile String snapshot = "{}";
    private volatile boolean stop;

    public LiveTrader(LiveConfig cfg, AlpacaClient client, Alerts alerts, Clock clock) {
        this.cfg = cfg;
        this.client = client;
        this.alerts = alerts;
        this.clock = clock;
        this.ins = cfg.instrument();
        this.session = ins.session();
        this.interval = cfg.intervalMs();
        this.intraday = interval < INTRADAY_MAX;
        this.sleeve = cfg.budget() / cfg.symbols().size();
        this.sizing = new BacktestConfig(sleeve, cfg.fraction(), cfg.allowShort(), 0, ins, cfg.flatAtClose(), cfg.risk(),
                cfg.maxHold(), true, cfg.entryOffsetTicks());
        this.stateFile = cfg.stateDir().resolve("state.properties");
        this.killFile = cfg.stateDir().resolve("KILL");
        StrategyRegistry.Entry e = StrategyRegistry.get(cfg.strategy());
        for (String s : cfg.symbols()) {
            Rule r = e.factory().apply(cfg.params());
            if (r instanceof OrderStrategy && AlpacaClient.isCrypto(s))
                throw new IllegalArgumentException(cfg.strategy() + " needs stop orders with attached exits, which Alpaca does not offer for crypto (" + s + ")");
            syms.add(new Sym(s, r));
        }
    }

    public Path killFile() { return killFile; }
    public String snapshot() { return snapshot; }
    public List<String> decisions() { return decisions; }
    public void requestStop() { stop = true; }

    /** Runs until stopped. Errors never end the loop: it backs off, alerts and tries again. */
    public void run() throws InterruptedException {
        while (!stop) {
            try {
                if (!started) start();
                cycle();
                if (failures >= 3) alerts.alert("recovered: connection to the broker is working again");
                failures = 0;
                lastError = "";
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                failures++;
                lastError = String.valueOf(e.getMessage());
                if (failures == 3) alerts.alert("3 failed cycles in a row, still retrying: " + lastError);
                else alerts.info("cycle failed (" + failures + "): " + lastError);
                publish();
            }
            clock.sleep(cfg.pollMs() * Math.min(1L << Math.min(failures, 4), 12));
        }
    }

    /** Connects, loads saved state and price history, and checks the account against what TradeLab expects. */
    public void start() throws IOException, InterruptedException {
        Files.createDirectories(cfg.stateDir().resolve("bars"));
        Map<String, Object> acct = client.account();
        if (Boolean.TRUE.equals(acct.get("trading_blocked")) || Boolean.TRUE.equals(acct.get("account_blocked")))
            throw new IllegalStateException("The broker reports this account is blocked from trading");
        equity = Json.num(acct, "equity", Double.NaN);
        alerts.info(String.format("connected, mode %s (%s), account equity %.2f; trading %s with %s on %s bars, budget %.2f",
                client.mode(), client.tradingUrl(), equity, cfg.symbols(), cfg.strategy(),
                cfg.timeframe(), cfg.budget()));
        Properties st = loadState();
        long now = clock.now();
        for (Sym s : syms) {
            long lookback = intraday ? cfg.historyBars() * interval * 6 + 5 * 86_400_000L : cfg.historyBars() * 86_400_000L * 2;
            for (Bar b : client.bars(s.name, cfg.timeframe(), now - lookback, now)) if (usable(b, now)) s.hist.add(b);
            while (s.hist.size() > cfg.historyBars()) s.hist.remove(0);
            if (s.hist.size() < s.rule.warmup() + 2)
                throw new IllegalStateException(s.name + ": only " + s.hist.size() + " bars of history, the strategy needs " + (s.rule.warmup() + 2)
                        + ". Check the symbol, the data feed, or raise --history-bars.");
            s.lastBar = s.hist.get(s.hist.size() - 1).epochMs();
            s.dueAt = nextDue(now);
            restore(s, st);
            s.pos = client.position(s.name);
            s.posAt = now;
            boolean expected = s.rule instanceof Strategy ? near(s.pos, s.botQty) : !(s.phase.equals("NONE") && s.pos != 0);
            if (!expected) {
                if (cfg.adopt()) {
                    alerts.info(s.name + ": adopting the account's existing position of " + fmtQty(s.pos));
                    s.botQty = s.pos;
                    if (s.rule instanceof Strategy) s.target = (int) Math.signum(s.pos);
                    else { s.phase = "POS"; s.side = (int) Math.signum(s.pos); s.qty = Math.abs(s.pos); }
                } else {
                    s.halted = true;
                    s.note = "halted: account holds " + fmtQty(s.pos) + " but TradeLab expected " + fmtQty(s.botQty);
                    alerts.alert(s.name + " " + s.note + ". Fix the position by hand, or restart with --adopt to accept it.");
                }
            }
            if (s.rule instanceof Strategy sg && s.target == Integer.MIN_VALUE) {
                int cur = currentTarget(s, sg);
                s.target = cfg.enterNow() ? 0 : cur;
                alerts.info(s.name + ": strategy currently wants " + word(cur) + (cfg.enterNow() || cur == 0 ? ""
                        : "; waiting for its next change before trading (use --enter-now to join immediately)"));
            }
        }
        started = true;
        save();
        publish();
    }

    /** One pass of the loop. Public so tests can drive it with a simulated clock. */
    public void cycle() throws IOException, InterruptedException {
        long now = clock.now();
        equity = Json.num(client.account(), "equity", equity);
        String today = dayOf(now);
        if (!today.equals(day)) {
            if (Double.isNaN(dayStartEquity) || !day.isEmpty()) dayStartEquity = equity;
            day = today;
        }
        if (now - lastEquityLog >= 60_000) {
            lastEquityLog = now;
            equityHistory.add(new double[]{now, equity});
            if (equityHistory.size() > 5000) equityHistory.subList(0, 1000).clear();
            Files.writeString(cfg.stateDir().resolve("equity.csv"), Instant.ofEpochMilli(now) + "," + equity + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }

        boolean kill = Files.exists(killFile);
        if (kill && !killed) {
            killed = true;
            alerts.alert("KILL SWITCH on: cancelling orders and closing every TradeLab position");
            for (Sym s : syms) flatten(s, "kill switch");
        } else if (!kill && killed) {
            killed = false;
            alerts.alert("kill switch removed: trading resumes on the next signal");
        }
        if (cfg.maxDailyLoss() > 0 && !haltDay.equals(day) && dayStartEquity - equity >= cfg.maxDailyLoss()) {
            haltDay = day;
            alerts.alert(String.format("DAILY LOSS LIMIT hit: equity %.2f is %.2f below the day's start. Closing everything; no more trading today.",
                    equity, dayStartEquity - equity));
            for (Sym s : syms) flatten(s, "daily loss limit");
        }
        boolean paused = killed || haltDay.equals(day);

        Exception firstError = null;
        for (Sym s : syms) {
            try {
                if (now >= s.dueAt) pollBars(s, now, paused);
                if (s.expectFlat) verifyFlat(s, now);
                else if (!paused && !s.halted) manage(s, now);
                if (now - s.posAt > 30_000) { s.pos = client.position(s.name); s.posAt = now; }
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                s.note = "error: " + e.getMessage();
                if (firstError == null) firstError = e;
            }
        }
        save();
        publish();
        if (firstError instanceof IOException io) throw io;
        if (firstError != null) throw new IOException(firstError.getMessage(), firstError);
    }

    // ---- bars ----

    private void pollBars(Sym s, long now, boolean paused) throws IOException, InterruptedException {
        List<Bar> fresh = new ArrayList<>();
        for (Bar b : client.bars(s.name, cfg.timeframe(), s.lastBar + 1, now))
            if (b.epochMs() > s.lastBar && usable(b, now)) fresh.add(b);
        if (fresh.isEmpty()) {
            if (now > s.dueAt + 30_000) s.dueAt = nextDue(now);
            return;
        }
        for (Bar b : fresh) {
            s.hist.add(b);
            s.lastBar = b.epochMs();
            record(s, b);
        }
        while (s.hist.size() > cfg.historyBars() * 2) s.hist.remove(0);
        s.dueAt = nextDue(now);
        Bar last = fresh.get(fresh.size() - 1);
        // Act only on a bar that has just closed. Bars caught up after downtime update history but
        // are not traded one by one; the newest bar then decides.
        boolean current = now - completeAt(last) < (intraday ? interval : 12 * 3_600_000L);
        if (current && !paused && !s.halted && !s.expectFlat) onFreshBar(s, now);
    }

    /** A completed bar inside trading hours. */
    private boolean usable(Bar b, long now) {
        if (completeAt(b) > now) return false;
        return !(intraday && session.hasHours()) || session.contains(b.epochMs());
    }

    private long completeAt(Bar b) {
        if (intraday) return b.epochMs() + interval;
        return session.hasHours() ? session.closeOf(b.epochMs() + 12 * 3_600_000L) + 600_000 : b.epochMs() + 86_400_000L;
    }

    /** A few seconds after the next bar boundary. */
    private long nextDue(long now) {
        long step = Math.min(interval, 300_000);
        return (Math.floorDiv(now, step) + 1) * step + 3_000;
    }

    private void record(Sym s, Bar b) throws IOException {
        Path f = cfg.stateDir().resolve("bars").resolve(s.name.replace("/", "") + "_" + cfg.timeframe() + ".csv");
        if (!Files.exists(f)) Files.writeString(f, "time,open,high,low,close,volume" + System.lineSeparator());
        Files.writeString(f, b.time() + "," + b.open() + "," + b.high() + "," + b.low() + "," + b.close() + "," + b.volume()
                + System.lineSeparator(), StandardOpenOption.APPEND);
    }

    // ---- decisions ----

    private int currentTarget(Sym s, Strategy sg) {
        sg.init(new Series(s.hist));
        int t = sg.target(s.hist.size() - 1);
        return t < 0 && !shortOk(s) ? 0 : t;
    }

    private boolean shortOk(Sym s) {
        return cfg.allowShort() && ins.allowShort() && !AlpacaClient.isCrypto(s.name);
    }

    /** With flat-at-close: true when the bar now forming is the session's last (or outside hours), so nothing new opens. */
    private boolean blockEntries(Sym s) {
        return cfg.flatAtClose() && Sizing.mustBeFlat(session, s.lastBar + interval, interval);
    }

    private void onFreshBar(Sym s, long now) throws IOException, InterruptedException {
        double close = s.hist.get(s.hist.size() - 1).close();
        if (s.rule instanceof Strategy sg) {
            int t = blockEntries(s) ? 0 : currentTarget(s, sg);
            if (t == s.target) return;
            s.target = t;
            s.wantQty = Sizing.target(t, cfg.fraction(), sleeve, close, ins);
            s.attempts = 0;
            decisions.add(s.name + " " + s.lastBar + " target " + t);
            if (t != 0 && s.wantQty == 0) s.note = "signal skipped: one lot costs more than this symbol's budget";
            alerts.info(String.format("%s: bar %s closed at %.2f, strategy now wants %s (%s units)", s.name,
                    Instant.ofEpochMilli(s.lastBar), close, word(t), fmtQty(s.wantQty)));
        } else if (s.rule instanceof OrderStrategy os) {
            if (s.phase.equals("POS")) s.held++;
            if (!s.phase.equals("NONE") || blockEntries(s)) return;
            os.init(new Series(s.hist));
            Bracket br = os.signal(s.hist.size() - 1);
            if (br != null) placeEntry(s, br, close);
        }
    }

    // ---- order management ----

    private void manage(Sym s, long now) throws IOException, InterruptedException {
        if (cfg.flatAtClose() && intraday && session.hasHours() && session.contains(now)
                && now >= session.closeOf(now) - cfg.flattenMs() && !s.flatDay.equals(dayOf(now))) {
            s.flatDay = dayOf(now);
            if (s.rule instanceof Strategy && s.target != 0) decisions.add(s.name + " " + s.lastBar + " target 0 (session close)");
            flatten(s, "session close");
            return;
        }
        if (s.rule instanceof Strategy) reconcile(s, now);
        else manageBracket(s, now);
    }

    /** Moves the position toward the size the strategy asked for, one order at a time. */
    private void reconcile(Sym s, long now) throws IOException, InterruptedException {
        if (Double.isNaN(s.wantQty)) return;
        if (!client.openOrders(s.name).isEmpty()) return;      // an earlier order is still working
        double pos = client.position(s.name);
        s.pos = pos;
        s.posAt = now;
        if (near(pos, s.wantQty)) {
            s.botQty = pos;
            s.wantQty = Double.NaN;
            s.note = "";
            alerts.info(s.name + ": position is now " + fmtQty(pos));
            return;
        }
        if (s.attempts >= 4) {
            s.halted = true;
            s.note = "halted: could not reach " + fmtQty(s.wantQty) + " after 4 orders (position " + fmtQty(pos) + ")";
            alerts.alert(s.name + " " + s.note);
            return;
        }
        s.attempts++;
        boolean mustCloseFirst = pos != 0 && (s.wantQty == 0 || Math.signum(pos) != Math.signum(s.wantQty));
        if (mustCloseFirst) {
            alerts.info(s.name + ": closing position of " + fmtQty(pos));
            client.closePosition(s.name);
            return;
        }
        double delta = s.wantQty - pos;
        double last = s.hist.get(s.hist.size() - 1).close();
        boolean adds = Math.abs(s.wantQty) > Math.abs(pos);
        if (adds && cfg.maxOrderValue() > 0 && Math.abs(delta) * last > cfg.maxOrderValue()) {
            s.wantQty = Double.NaN;
            s.note = String.format("order refused: %.2f is above --max-order-value %.2f", Math.abs(delta) * last, cfg.maxOrderValue());
            alerts.alert(s.name + " " + s.note);
            return;
        }
        Map<String, Object> o = baseOrder(s, delta);
        o.put("type", "market");
        try {
            client.submit(o);
            alerts.info(s.name + ": sent market order " + (delta > 0 ? "buy " : "sell ") + fmtQty(Math.abs(delta)));
        } catch (ApiException e) {
            alerts.alert(s.name + ": broker rejected the order (" + e.getMessage() + ")");
        }
    }

    private void placeEntry(Sym s, Bracket br, double close) throws IOException, InterruptedException {
        BracketEngine.Plan p = BracketEngine.plan(br, sizing, sleeve, close);
        if (p == null) return;
        if (!(p.qty() > 0)) {
            s.note = "signal skipped: one lot at this risk costs more than the symbol's budget allows";
            return;
        }
        double ref = Double.isNaN(p.entry()) ? close : p.entry();
        if (cfg.maxOrderValue() > 0 && p.qty() * ref > cfg.maxOrderValue()) {
            s.note = String.format("order refused: %.2f is above --max-order-value %.2f", p.qty() * ref, cfg.maxOrderValue());
            alerts.alert(s.name + " " + s.note);
            return;
        }
        s.side = p.side();
        s.qty = p.qty();
        s.stop = p.stop();
        s.tgt = p.target();
        s.setup = br.setup();
        s.placedBar = s.lastBar;
        s.validBars = Math.max(1, br.validBars());
        s.held = 0;
        decisions.add(String.format("%s %d %s entry %s stop %s target %s qty %s", s.name, s.lastBar, p.side() > 0 ? "buy" : "sell",
                px(p.entry()), px(p.stop()), px(p.target()), fmtQty(p.qty())));
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, Object> o = baseOrder(s, p.side() * p.qty());
            if (Double.isNaN(p.entry())) o.put("type", "market");
            else { o.put("type", "stop"); o.put("stop_price", px(p.entry())); }
            s.managed = !nativeBrackets;
            if (nativeBrackets) {
                o.put("order_class", Double.isNaN(p.target()) ? "oto" : "bracket");
                if (!Double.isNaN(p.target())) o.put("take_profit", Map.of("limit_price", px(p.target())));
                o.put("stop_loss", Map.of("stop_price", px(p.stop())));
            }
            // Save the intent before sending, so a crash right after the send cannot lose track of the order.
            s.phase = "ENTRY";
            s.entryId = null;
            s.entryCid = String.valueOf(o.get("client_order_id"));
            save();
            try {
                s.entryId = Json.str(client.submit(o), "id");
                s.note = "";
                alerts.info(String.format("%s: %s signal, %s stop entry %s x %s, stop-loss %s, target %s%s", s.name, s.setup,
                        p.side() > 0 ? "buy" : "sell", fmtQty(p.qty()), px(p.entry()), px(p.stop()), px(p.target()),
                        s.managed ? " (exits placed on fill)" : ""));
                return;
            } catch (ApiException e) {
                s.phase = "NONE";
                s.entryCid = null;
                if (nativeBrackets && (e.status == 422 || e.status == 400)) {
                    nativeBrackets = false;
                    alerts.alert("broker refused a stop entry with attached exits (" + e.getMessage()
                            + "). Switching to placing the stop-loss and target as soon as each entry fills.");
                    continue;
                }
                alerts.alert(s.name + ": broker rejected the entry order (" + e.getMessage() + ")");
                return;
            }
        }
    }

    private void manageBracket(Sym s, long now) throws IOException, InterruptedException {
        if (s.phase.equals("ENTRY")) {
            Map<String, Object> o = s.entryId != null ? client.order(s.entryId) : client.orderByClientId(s.entryCid);
            if (o == null) {            // never reached the broker
                s.phase = "NONE";
                return;
            }
            s.entryId = Json.str(o, "id");
            String status = String.valueOf(Json.str(o, "status"));
            double filled = Json.num(o, "filled_qty", 0);
            boolean done = List.of("canceled", "expired", "rejected", "done_for_day", "replaced", "stopped", "suspended").contains(status);
            if (status.equals("filled") || (done && filled > 0)) {
                s.phase = "POS";
                s.qty = filled;
                s.held = 0;
                alerts.info(String.format("%s: entered %s %s at %.2f", s.name, s.side > 0 ? "long" : "short", fmtQty(filled),
                        Json.num(o, "filled_avg_price", Double.NaN)));
                if (s.managed) placeExits(s, filled);
            } else if (done) {
                s.phase = "NONE";
            } else if (s.lastBar >= s.placedBar + s.validBars * interval || blockEntries(s)) {
                client.cancel(s.entryId);      // not triggered in time; the next cycle sees the final status
            }
            return;
        }
        if (!s.phase.equals("POS")) return;
        double pos = client.position(s.name);
        s.pos = pos;
        s.posAt = now;
        if (pos == 0) {
            client.cancelAll(s.name);
            s.phase = "NONE";
            alerts.info(s.name + ": trade closed (stop-loss or target filled)");
            return;
        }
        if (cfg.maxHold() > 0 && s.held >= cfg.maxHold()) {
            flatten(s, "time exit after " + s.held + " bars");
            return;
        }
        if (client.openOrders(s.name).isEmpty()) {
            alerts.alert(s.name + ": position of " + fmtQty(pos) + " had no stop-loss at the broker; placing one now");
            s.side = (int) Math.signum(pos);
            placeExits(s, Math.abs(pos));
        }
    }

    /** Stop-loss and target as a one-cancels-other pair (or a lone stop when there is no target). */
    private void placeExits(Sym s, double qty) throws IOException, InterruptedException {
        if (Double.isNaN(s.stop)) {
            alerts.alert(s.name + ": no stop level is known for this position, so no stop-loss could be placed. Manage it by hand.");
            s.halted = true;
            s.note = "halted: position without a known stop level";
            return;
        }
        Map<String, Object> o = baseOrder(s, -s.side * qty);
        if (Double.isNaN(s.tgt)) {
            o.put("type", "stop");
            o.put("stop_price", px(s.stop));
        } else {
            o.put("type", "limit");
            o.put("limit_price", px(s.tgt));
            o.put("order_class", "oco");
            o.put("take_profit", Map.of("limit_price", px(s.tgt)));
            o.put("stop_loss", Map.of("stop_price", px(s.stop)));
        }
        try {
            client.submit(o);
        } catch (ApiException e) {
            alerts.alert(s.name + ": broker rejected the stop-loss order (" + e.getMessage() + "). The position is unprotected.");
        }
    }

    /** Cancels this symbol's orders and closes its position. */
    private void flatten(Sym s, String why) throws IOException, InterruptedException {
        client.cancelAll(s.name);
        for (int k = 0; k < 10 && !client.openOrders(s.name).isEmpty(); k++) clock.sleep(1000);
        double pos = client.position(s.name);
        if (pos != 0) {
            alerts.info(s.name + ": closing " + fmtQty(pos) + " (" + why + ")");
            client.closePosition(s.name);
            s.expectFlat = true;
            s.flatSince = clock.now();
            s.flatAlerted = false;
        }
        s.phase = "NONE";
        s.entryId = null;
        s.entryCid = null;
        s.wantQty = Double.NaN;
        if (s.rule instanceof Strategy) s.target = 0;
        s.botQty = 0;
    }

    private void verifyFlat(Sym s, long now) throws IOException, InterruptedException {
        double pos = client.position(s.name);
        s.pos = pos;
        s.posAt = now;
        if (pos == 0) {
            s.expectFlat = false;
            alerts.info(s.name + ": flat");
        } else if (now - s.flatSince > 120_000 && !s.flatAlerted) {
            s.flatAlerted = true;
            alerts.alert(s.name + ": still holds " + fmtQty(pos) + " two minutes after a close was requested. Check the account.");
            client.closePosition(s.name);
        }
    }

    private Map<String, Object> baseOrder(Sym s, double signedQty) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("symbol", s.name);
        o.put("qty", fmtQty(Math.abs(signedQty)));
        o.put("side", signedQty > 0 ? "buy" : "sell");
        o.put("time_in_force", "gtc");
        o.put("client_order_id", "tl-" + s.name.replace("/", "") + "-" + clock.now() + "-" + (++seq));
        return o;
    }

    // ---- state ----

    private Properties loadState() throws IOException {
        Properties p = new Properties();
        if (Files.exists(stateFile)) {
            try (Reader r = Files.newBufferedReader(stateFile)) { p.load(r); }
            seq = Long.parseLong(p.getProperty("seq", "0"));
            day = p.getProperty("day", "");
            haltDay = p.getProperty("haltDay", "");
            dayStartEquity = Double.parseDouble(p.getProperty("dayStartEquity", "NaN"));
            nativeBrackets = Boolean.parseBoolean(p.getProperty("nativeBrackets", "true"));
            alerts.info("loaded saved state from " + stateFile);
        }
        Path eq = cfg.stateDir().resolve("equity.csv");
        if (Files.exists(eq)) {
            List<String> lines = Files.readAllLines(eq);
            for (String l : lines.subList(Math.max(0, lines.size() - 3000), lines.size())) {
                String[] f = l.split(",");
                try { equityHistory.add(new double[]{Instant.parse(f[0]).toEpochMilli(), Double.parseDouble(f[1])}); }
                catch (RuntimeException ignored) { /* skip a damaged line */ }
            }
        }
        return p;
    }

    private void restore(Sym s, Properties p) {
        String k = s.name + ".";
        if (p.getProperty(k + "phase") == null) return;
        s.target = Integer.parseInt(p.getProperty(k + "target", String.valueOf(Integer.MIN_VALUE)));
        s.wantQty = Double.parseDouble(p.getProperty(k + "wantQty", "NaN"));
        s.attempts = Integer.parseInt(p.getProperty(k + "attempts", "0"));
        s.botQty = Double.parseDouble(p.getProperty(k + "botQty", "0"));
        s.phase = p.getProperty(k + "phase", "NONE");
        s.entryId = blankToNull(p.getProperty(k + "entryId"));
        s.entryCid = blankToNull(p.getProperty(k + "entryCid"));
        s.placedBar = Long.parseLong(p.getProperty(k + "placedBar", "0"));
        s.validBars = Integer.parseInt(p.getProperty(k + "validBars", "1"));
        s.side = Integer.parseInt(p.getProperty(k + "side", "0"));
        s.held = Integer.parseInt(p.getProperty(k + "held", "0"));
        s.qty = Double.parseDouble(p.getProperty(k + "qty", "0"));
        s.stop = Double.parseDouble(p.getProperty(k + "stop", "NaN"));
        s.tgt = Double.parseDouble(p.getProperty(k + "tgt", "NaN"));
        s.managed = Boolean.parseBoolean(p.getProperty(k + "managed", "false"));
        s.expectFlat = Boolean.parseBoolean(p.getProperty(k + "expectFlat", "false"));
        s.flatDay = p.getProperty(k + "flatDay", "");
        s.setup = p.getProperty(k + "setup", "");
        s.flatSince = clock.now();
    }

    private void save() throws IOException {
        Properties p = new Properties();
        p.setProperty("seq", String.valueOf(seq));
        p.setProperty("day", day);
        p.setProperty("haltDay", haltDay);
        p.setProperty("dayStartEquity", String.valueOf(dayStartEquity));
        p.setProperty("nativeBrackets", String.valueOf(nativeBrackets));
        for (Sym s : syms) {
            String k = s.name + ".";
            p.setProperty(k + "target", String.valueOf(s.target));
            p.setProperty(k + "wantQty", String.valueOf(s.wantQty));
            p.setProperty(k + "attempts", String.valueOf(s.attempts));
            p.setProperty(k + "botQty", String.valueOf(s.botQty));
            p.setProperty(k + "phase", s.phase);
            p.setProperty(k + "entryId", s.entryId == null ? "" : s.entryId);
            p.setProperty(k + "entryCid", s.entryCid == null ? "" : s.entryCid);
            p.setProperty(k + "placedBar", String.valueOf(s.placedBar));
            p.setProperty(k + "validBars", String.valueOf(s.validBars));
            p.setProperty(k + "side", String.valueOf(s.side));
            p.setProperty(k + "held", String.valueOf(s.held));
            p.setProperty(k + "qty", String.valueOf(s.qty));
            p.setProperty(k + "stop", String.valueOf(s.stop));
            p.setProperty(k + "tgt", String.valueOf(s.tgt));
            p.setProperty(k + "managed", String.valueOf(s.managed));
            p.setProperty(k + "expectFlat", String.valueOf(s.expectFlat));
            p.setProperty(k + "flatDay", s.flatDay);
            p.setProperty(k + "setup", s.setup);
        }
        Path tmp = stateFile.resolveSibling("state.properties.tmp");
        try (Writer w = Files.newBufferedWriter(tmp)) { p.store(w, "TradeLab live state. Do not edit while the runner is up."); }
        Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
    }

    // ---- dashboard snapshot ----

    private void publish() {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean halted = haltDay.equals(day) && !day.isEmpty();
        m.put("mode", client.mode());
        m.put("status", killed ? "Kill switch on" : halted ? "Stopped for the day (loss limit)" : failures >= 3 ? "Connection problems" : "Running");
        m.put("ok", !killed && !halted && failures < 3);
        m.put("killed", killed);
        m.put("strategy", cfg.strategy() + " " + cfg.params());
        m.put("timeframe", cfg.timeframe());
        m.put("time", (double) clock.now());
        m.put("equity", equity);
        m.put("dayStartEquity", dayStartEquity);
        m.put("maxDailyLoss", cfg.maxDailyLoss());
        m.put("maxOrderValue", cfg.maxOrderValue());
        m.put("budget", cfg.budget());
        m.put("lastError", lastError);
        List<Object> rows = new ArrayList<>();
        for (Sym s : syms) {
            Map<String, Object> r = new LinkedHashMap<>();
            Bar last = s.hist.isEmpty() ? null : s.hist.get(s.hist.size() - 1);
            r.put("symbol", s.name);
            r.put("lastBar", last == null ? null : (double) last.epochMs());
            r.put("close", last == null ? null : last.close());
            r.put("position", s.pos);
            r.put("state", stateText(s));
            r.put("note", s.note);
            r.put("halted", s.halted);
            rows.add(r);
        }
        m.put("symbols", rows);
        List<Object> ev = new ArrayList<>();
        List<Alerts.Event> recent = alerts.recent();
        for (int i = recent.size() - 1; i >= Math.max(0, recent.size() - 60); i--) {
            Alerts.Event e = recent.get(i);
            ev.add(Map.of("time", (double) e.time(), "level", e.level(), "text", e.text()));
        }
        m.put("events", ev);
        List<Object> eq = new ArrayList<>();
        int step = Math.max(1, equityHistory.size() / 400);
        for (int i = 0; i < equityHistory.size(); i += step) eq.add(List.of(equityHistory.get(i)[0], equityHistory.get(i)[1]));
        m.put("equityHistory", eq);
        snapshot = Json.write(m);
    }

    private String stateText(Sym s) {
        if (s.halted) return "Halted";
        if (s.expectFlat) return "Closing position";
        if (s.rule instanceof Strategy) {
            String t = s.target == Integer.MIN_VALUE ? "starting" : "wants " + word(s.target);
            return Double.isNaN(s.wantQty) ? t : t + ", moving to " + fmtQty(s.wantQty);
        }
        return switch (s.phase) {
            case "ENTRY" -> String.format("%s: %s stop entry working, stop-loss %s, target %s", s.setup, s.side > 0 ? "buy" : "sell", px(s.stop), px(s.tgt));
            case "POS" -> String.format("%s: in trade, stop-loss %s, target %s, bar %d", s.setup, px(s.stop), px(s.tgt), s.held);
            default -> "Waiting for a setup";
        };
    }

    // ---- small helpers ----

    private String dayOf(long ms) { return Instant.ofEpochMilli(ms).atZone(session.zone()).toLocalDate().toString(); }

    private boolean near(double a, double b) {
        double tol = ins.lotSize() > 0 ? ins.lotSize() / 2 : Math.max(1e-9, 0.01 * Math.max(Math.abs(a), Math.abs(b)));
        return Math.abs(a - b) <= tol;
    }

    private String fmtQty(double q) {
        if (Double.isNaN(q)) return "-";
        return BigDecimal.valueOf(q).setScale(ins.lotSize() >= 1 ? 0 : 9, RoundingMode.DOWN).stripTrailingZeros().toPlainString();
    }

    private String px(double p) {
        if (Double.isNaN(p)) return "none";
        int scale = ins.tickSize() > 0 ? Math.max(0, BigDecimal.valueOf(ins.tickSize()).stripTrailingZeros().scale()) : 4;
        return BigDecimal.valueOf(p).setScale(scale, RoundingMode.HALF_UP).toPlainString();
    }

    private static String word(int t) { return t > 0 ? "LONG" : t < 0 ? "SHORT" : "FLAT"; }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s; }
}
