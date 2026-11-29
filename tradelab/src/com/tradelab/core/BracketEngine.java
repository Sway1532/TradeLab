package com.tradelab.core;

import com.tradelab.strategy.Bracket;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Order engine for {@link com.tradelab.strategy.OrderStrategy}: one working entry order or one
 * open position at a time, with a protective stop and an optional profit target.
 *
 * Fills inside a bar. A bar gives only open, high, low and close, not the order in which prices
 * traded, so the engine walks a path through them:
 *   - path mode: open, low, high, close for an up bar; open, high, low, close for a down bar.
 *   - worst-case mode (default): tries both paths and keeps whichever leaves less money. This
 *     settles every "stop and target in the same bar" and "entered, then stopped in the same
 *     bar" case against you.
 * Rules along the path:
 *   - Stop orders (entries and protective stops) fill at their level, or at the open if the bar
 *     gaps through it, then take the market's slippage and tick rounding.
 *   - Profit targets are limit orders: they fill at their level, with no slippage, and only if
 *     price trades at least one tick through it, so a touch is not counted as a fill. A bar that
 *     opens at least one tick through the target fills at the open.
 *   - Entry, stop and target levels are put on the market's tick grid when the order is placed.
 *   - With flat-at-close, working entry orders are cancelled before a session's last bar.
 *   - After a position closes, nothing re-enters in the same bar.
 * Sizing: the quantity loses risk x equity if the stop is hit (entry to stop distance, before
 * slippage), capped at fraction x equity of notional, rounded down to whole lots.
 *
 * The backtester and the paper runner both drive this class bar by bar, so they agree exactly.
 */
public final class BracketEngine {
    private record Fill(double delta, double level, boolean stopType, String why) {}

    /** Working order and position, copied so two intrabar paths can be compared. */
    private static final class State {
        int side; double qty, stop, target = Double.NaN, trig = Double.NaN;
        boolean pending; int pSide; double pEntry = Double.NaN, pStop, pTarget = Double.NaN, pTrig = Double.NaN, pQty;
        final List<Fill> fills = new ArrayList<>();

        State copy() {
            State s = new State();
            s.side = side; s.qty = qty; s.stop = stop; s.target = target; s.trig = trig;
            s.pending = pending; s.pSide = pSide; s.pEntry = pEntry; s.pStop = pStop; s.pTarget = pTarget; s.pTrig = pTrig; s.pQty = pQty;
            return s;
        }
    }

    private final BacktestConfig cfg;
    private final Instrument ins;
    private final Account acct;
    private final long intervalMs;
    private final Consumer<String> log;
    private final double offset, through;

    private State st = new State();
    private int barsLeft, held, tooSmall;
    private String tag = "", pTag = "";
    private double lastClose = Double.NaN;
    private long lastEpoch = Long.MIN_VALUE;
    private String lastTime;
    private boolean sessionEnd;

    public BracketEngine(BacktestConfig cfg, long intervalMs, Consumer<String> log) {
        this.cfg = cfg;
        this.ins = cfg.instrument();
        this.acct = new Account(cfg.initialCash(), ins);
        this.intervalMs = intervalMs;
        this.log = log;
        this.offset = cfg.entryOffsetTicks() * ins.tickSize();
        this.through = ins.tickSize();
    }

    public Account account() { return acct; }
    public int tooSmall() { return tooSmall; }
    public double equity() { return Double.isNaN(lastClose) ? acct.cash() : acct.equity(lastClose); }

    /** True when a new entry may be placed: flat, and the bar just closed did not end a session. */
    public boolean wantsSignal() {
        return st.side == 0 && !sessionEnd;
    }

    /** Processes one completed bar: fills during it, then end-of-bar exits. */
    public void onBar(Bar b) {
        if (lastEpoch != Long.MIN_VALUE) acct.accrueBorrow(lastClose, (b.epochMs() - lastEpoch) / Times.YEAR_MS);
        // A bar that must end flat (the session's last bar, or one outside trading hours) opens no
        // new position: an entry there would be closed again at this bar's close, paying costs for nothing.
        boolean mustFlat = cfg.flatAtClose() && Sizing.mustBeFlat(ins.session(), b.epochMs(), intervalMs);
        if (mustFlat) st.pending = false;
        boolean hadPending = st.pending;

        double[] up = {b.low(), b.high(), b.close()}, down = {b.high(), b.low(), b.close()};
        State chosen;
        if (cfg.worstCase()) {
            State a = walk(b.open(), up), c = walk(b.open(), down);
            double va = value(a, b.close()), vc = value(c, b.close());
            boolean upBar = b.close() >= b.open();
            chosen = va < vc - 1e-9 ? a : vc < va - 1e-9 ? c : (upBar ? a : c);
        } else chosen = walk(b.open(), b.close() >= b.open() ? up : down);

        for (Fill f : chosen.fills) {
            boolean entry = f.why().equals("entry");
            double px = f.stopType() ? acct.fill(f.delta(), f.level(), b.time()) : acct.fillAt(f.delta(), f.level(), b.time());
            if (entry) { tag = pTag; held = 0; }
            log.accept(String.format("%s  %-20s %s %.4f @ %.2f", b.time(), entry ? "enter " + tag : f.why(),
                    f.delta() > 0 ? "buy " : "sell", Math.abs(f.delta()), px));
        }
        st = chosen;
        st.fills.clear();

        if (st.pending && hadPending && --barsLeft <= 0) st.pending = false;
        if (st.side != 0) held++;
        lastClose = b.close();
        lastEpoch = b.epochMs();
        lastTime = b.time();
        sessionEnd = mustFlat;
        if (sessionEnd) {
            st.pending = false;
            if (st.side != 0) exitAtClose("session close");
        } else if (st.side != 0 && cfg.maxHoldBars() > 0 && held >= cfg.maxHoldBars()) exitAtClose("time exit");
    }

    /** Places an entry order after the bar just processed. Ignored unless flat. */
    public void place(Bracket br) {
        if (br == null || !wantsSignal()) return;
        Plan p = plan(br, cfg, equity(), lastClose);
        if (p == null) return;
        if (!(p.qty() > 0)) {
            tooSmall++;
            return;
        }
        st.pending = true;
        st.pSide = p.side();
        st.pEntry = p.entry();
        st.pStop = p.stop();
        st.pTarget = p.target();
        st.pTrig = Double.isNaN(p.target()) ? Double.NaN : snap(p.target() + p.side() * through);
        st.pQty = p.qty();
        barsLeft = Math.max(1, br.validBars());
        pTag = br.setup();
    }

    /** Order levels on the tick grid and the quantity for a bracket. qty is 0 when one lot is too big. */
    public record Plan(int side, double entry, double stop, double target, double qty) {}

    /**
     * Turns a strategy's raw bracket into the order to send: entry and stop moved one tick offset
     * beyond the signal levels, target from the risk multiple, quantity from risk and the notional
     * cap. Shared by the backtest engine and the live runner so both size and place identically.
     * Returns null when the bracket cannot be traded at all (shorting not allowed, no risk distance).
     */
    public static Plan plan(Bracket br, BacktestConfig cfg, double equity, double lastClose) {
        Instrument ins = cfg.instrument();
        double offset = cfg.entryOffsetTicks() * ins.tickSize();
        int sd = br.side();
        if (sd != 1 && sd != -1) throw new IllegalArgumentException("Bracket side must be +1 or -1");
        if (sd < 0 && !cfg.shortingAllowed()) return null;
        double entry = Double.isNaN(br.entry()) ? Double.NaN : snap(ins, br.entry() + sd * offset);
        double stop = snap(ins, br.stop() - sd * offset);
        double ref = Double.isNaN(entry) ? lastClose : entry;
        double riskPerUnit = (ref - stop) * sd;
        if (!(riskPerUnit > 0)) return null;
        double target = !Double.isNaN(br.target()) ? br.target()
                : br.targetR() > 0 ? ref + sd * br.targetR() * riskPerUnit : Double.NaN;
        if (!Double.isNaN(target)) target = snap(ins, target);
        if (!Double.isNaN(target) && (target - ref) * sd <= 0) target = Double.NaN;
        double m = ins.multiplier();
        double qty = equity <= 0 ? 0
                : Math.min(ins.roundQty(cfg.risk() * equity / (riskPerUnit * m)), ins.roundQty(cfg.fraction() * equity / (ref * m)));
        return new Plan(sd, entry, stop, target, Math.max(0, qty));
    }

    /**
     * Puts a price level on the market's tick grid, as the same double a data file holds for that
     * price. Without this, "signal high + one tick" can come out a hair above the true level
     * (200.07 + 0.01 is 200.07999999999998 or 200.08000000000001 depending on the price), and a bar
     * whose high is exactly that level would then miss the order. No-op for markets without a tick size.
     */
    private double snap(double px) {
        return snap(ins, px);
    }

    private static double snap(Instrument ins, double px) {
        double t = ins.tickSize();
        if (!(t > 0) || Double.isNaN(px)) return px;
        return BigDecimal.valueOf(Math.round(px / t)).multiply(BigDecimal.valueOf(t)).doubleValue();
    }

    /** Closes any position at the last close and cancels any working order (end of data). */
    public void closeOut() {
        st.pending = false;
        if (st.side != 0) exitAtClose("end of data");
    }

    private void exitAtClose(String why) {
        double delta = -st.side * st.qty;
        double px = acct.fill(delta, lastClose, lastTime);
        log.accept(String.format("%s  %-20s %s %.4f @ %.2f", lastTime, why, delta > 0 ? "buy " : "sell", Math.abs(delta), px));
        st.side = 0;
        st.qty = 0;
    }

    // ---- intrabar simulation ----

    private State walk(double open, double[] path) {
        State s = st.copy();
        atOpen(s, open);
        double a = open;
        for (double b : path) {
            move(s, a, b);
            a = b;
        }
        return s;
    }

    /** Orders the open has already gone through fill at the open. */
    private void atOpen(State s, double o) {
        if (s.side == 0 && s.pending) {
            if (Double.isNaN(s.pEntry) || (s.pSide > 0 && o >= s.pEntry) || (s.pSide < 0 && o <= s.pEntry)) enter(s, o);
        }
        if (s.side > 0) {
            if (o <= s.stop) exit(s, o, true, "stop");
            else if (!Double.isNaN(s.target) && o >= s.trig) exit(s, o, false, "target");
        } else if (s.side < 0) {
            if (o >= s.stop) exit(s, o, true, "stop");
            else if (!Double.isNaN(s.target) && o <= s.trig) exit(s, o, false, "target");
        }
    }

    /** Moves price from a to b, firing orders in the order price reaches them. */
    private void move(State s, double a, double b) {
        while (a != b) {
            boolean upMove = b > a;
            double best = Double.NaN;
            int kind = 0; // 1 entry, 2 stop, 3 target
            if (upMove) {
                if (s.side == 0 && s.pending && s.pSide > 0 && s.pEntry > a && s.pEntry <= b) { best = s.pEntry; kind = 1; }
                if (s.side > 0 && !Double.isNaN(s.target)) {
                    double trig = s.trig;
                    if (trig > a && trig <= b && (Double.isNaN(best) || trig < best)) { best = trig; kind = 3; }
                }
                if (s.side < 0 && s.stop > a && s.stop <= b && (Double.isNaN(best) || s.stop < best)) { best = s.stop; kind = 2; }
            } else {
                if (s.side == 0 && s.pending && s.pSide < 0 && s.pEntry < a && s.pEntry >= b) { best = s.pEntry; kind = 1; }
                if (s.side < 0 && !Double.isNaN(s.target)) {
                    double trig = s.trig;
                    if (trig < a && trig >= b && (Double.isNaN(best) || trig > best)) { best = trig; kind = 3; }
                }
                if (s.side > 0 && s.stop < a && s.stop >= b && (Double.isNaN(best) || s.stop > best)) { best = s.stop; kind = 2; }
            }
            if (kind == 0) return;
            if (kind == 1) enter(s, s.pEntry);
            else if (kind == 2) exit(s, s.stop, true, "stop");
            else exit(s, s.target, false, "target");
            a = best;
        }
    }

    private static void enter(State s, double level) {
        s.side = s.pSide;
        s.qty = s.pQty;
        s.stop = s.pStop;
        s.target = s.pTarget;
        s.trig = s.pTrig;
        s.pending = false;
        s.fills.add(new Fill(s.pSide * s.pQty, level, true, "entry"));
    }

    private static void exit(State s, double level, boolean stopType, String why) {
        s.fills.add(new Fill(-s.side * s.qty, level, stopType, why));
        s.side = 0;
        s.qty = 0;
    }

    /** Cash effect of a path's fills plus the remaining position marked at the close. */
    private double value(State s, double close) {
        double m = ins.multiplier(), v = 0;
        for (Fill f : s.fills) {
            double px = f.stopType() ? ins.fillPrice(f.level(), Math.signum(f.delta())) : f.level();
            v -= f.delta() * px * m + ins.commission(f.delta(), px);
        }
        return v + s.side * s.qty * close * m - st.side * st.qty * close * m;
    }
}
