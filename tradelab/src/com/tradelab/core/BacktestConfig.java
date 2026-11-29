package com.tradelab.core;

/**
 * Simulation settings.
 *
 * @param initialCash      starting equity
 * @param fraction         position notional as a share of equity (1.0 = fully invested; above 1 is leverage).
 *                         For order-based strategies this is the cap on notional.
 * @param allowShort       if false, short signals are ignored (also false if the market forbids shorting)
 * @param barsPerYear      for annualizing; 0 = measure it from the data
 * @param instrument       market rules and costs
 * @param flatAtClose      close any position at the last bar of each trading session (intraday bars)
 * @param risk             order-based strategies: share of equity lost if the protective stop is hit
 * @param maxHoldBars      order-based strategies: exit at the close after this many bars (0 = no limit)
 * @param worstCase        order-based strategies: when the order of prices inside a bar matters, assume
 *                         the worse one (true) or the usual open-low-high-close / open-high-low-close path
 * @param entryOffsetTicks order-based strategies: entry and stop orders sit this many ticks beyond the signal levels
 */
public record BacktestConfig(double initialCash, double fraction, boolean allowShort, double barsPerYear,
                             Instrument instrument, boolean flatAtClose, double risk, int maxHoldBars,
                             boolean worstCase, int entryOffsetTicks) {
    public static BacktestConfig defaults() {
        return new BacktestConfig(10_000, 1.0, true, 0, Instrument.generic(), false, 0.01, 0, true, 1);
    }

    public BacktestConfig withCash(double cash) {
        return new BacktestConfig(cash, fraction, allowShort, barsPerYear, instrument, flatAtClose, risk, maxHoldBars,
                worstCase, entryOffsetTicks);
    }

    public boolean shortingAllowed() {
        return allowShort && instrument.allowShort();
    }
}
