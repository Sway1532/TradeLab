package com.tradelab.core;

/** Position sizing shared by the backtester and the live runner, so both size orders identically. */
public final class Sizing {
    private Sizing() {}

    /** Signed quantity for direction t (+1, -1, 0), rounded down to whole lots. 0 if equity is gone. */
    public static double target(int t, double fraction, double equity, double price, Instrument ins) {
        if (t == 0 || equity <= 0) return 0;
        return ins.roundQty(t * fraction * equity / (price * ins.multiplier()));
    }

    /** Bars this long or longer are not intraday; flat-at-close does not apply to them. */
    public static final long INTRADAY_MAX_MS = 12 * 3_600_000L;

    /**
     * For flat-at-close: true if the bar starting at t is the last bar of its session, or lies
     * outside trading hours (pre-market, after-hours). On such a bar any position is closed and
     * no new one is opened. Always false for daily or longer bars and for markets without hours.
     * Early closes (half days) are not known to the session, so on those days the position is
     * closed on the first bar after the regular close time instead.
     */
    public static boolean mustBeFlat(Session s, long t, long intervalMs) {
        if (!s.hasHours() || intervalMs >= INTRADAY_MAX_MS) return false;
        return !s.contains(t) || t + intervalMs >= s.closeOf(t);
    }
}
