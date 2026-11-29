package com.tradelab.live;

import com.tradelab.core.Instrument;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings for a live run.
 *
 * @param symbols       what to trade, e.g. SPY, AAPL, BTC/USD
 * @param strategy      registry name, with params
 * @param instrument    market rules (--market): session hours, tick, lot size, shorting
 * @param timeframe     Alpaca bar size: 1Min, 5Min, 15Min, 30Min, 1Hour, 1Day
 * @param budget        dollars TradeLab may use in total; split equally across symbols, not compounded
 * @param fraction      position notional as a share of each symbol's budget (cap for order strategies)
 * @param risk          order strategies: share of the symbol's budget lost if the stop is hit
 * @param maxHold       order strategies: exit after this many bars (0 = no limit)
 * @param flatAtClose   close everything shortly before each session ends
 * @param flattenMs     how long before the close to do that
 * @param allowShort    false = long only
 * @param enterNow      on first start, take the strategy's current position instead of waiting for its next change
 * @param adopt         on start, accept positions the account already holds instead of halting on a mismatch
 * @param maxDailyLoss  flatten and stop for the day when account equity falls this many dollars from the day's start
 * @param maxOrderValue refuse any order that adds more than this many dollars of exposure
 * @param stateDir      folder for state, logs and recorded bars
 * @param historyBars   bars of history to load at start
 * @param pollMs        how often the loop runs
 */
public record LiveConfig(List<String> symbols, String strategy, Map<String, Double> params, Instrument instrument,
                         String timeframe, double budget, double fraction, double risk, int maxHold, boolean flatAtClose,
                         long flattenMs, boolean allowShort, boolean enterNow, boolean adopt, double maxDailyLoss,
                         double maxOrderValue, Path stateDir, int historyBars, long pollMs, int entryOffsetTicks) {

    public long intervalMs() { return intervalMs(timeframe); }

    public static long intervalMs(String tf) {
        String t = tf.toLowerCase(Locale.ROOT);
        try {
            if (t.endsWith("min")) return Integer.parseInt(t.substring(0, t.length() - 3)) * 60_000L;
            if (t.endsWith("hour")) return Integer.parseInt(t.substring(0, t.length() - 4)) * 3_600_000L;
            if (t.equals("1day")) return 86_400_000L;
        } catch (NumberFormatException ignored) {
            // fall through to the error below
        }
        throw new IllegalArgumentException("--timeframe must look like 1Min, 5Min, 15Min, 30Min, 1Hour or 1Day, got " + tf);
    }
}
