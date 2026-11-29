package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.Indicators;
import com.tradelab.indicators.PriceAction;

/**
 * Failed breakout of a trading range, in the spirit of Al Brooks's observation that most
 * attempts to break out of a range fail.
 *
 * Short, after bar i closes, when all hold:
 *   - the market is ranging: the 20-bar EMA has moved less than `flat` ATRs over the last 10 bars;
 *   - bar i or the bar before it traded above the highest high of the previous `lookback` bars,
 *     but by no more than `poke` ATRs (a probe, not a strong breakout);
 *   - bar i closes back below that range high, as a bear bar closing in its lower 40%.
 * Order: sell stop one tick below bar i's low, protective stop one tick above the breakout high,
 * target `targetR` times the risk. Longs are the mirror image at the range low.
 */
public final class FailedBreakout implements OrderStrategy {
    private static final int EMA = 20, ATR = 20, SLOPE = 10;
    private final int lookback;
    private final double poke, flat, targetR;
    private Bracket[] signals;

    public FailedBreakout(int lookback, double poke, double flat, double targetR) {
        this.lookback = lookback;
        this.poke = poke;
        this.flat = flat;
        this.targetR = targetR;
    }

    @Override public String name() { return "failed_breakout(lookback " + lookback + ", poke " + poke + ", flat " + flat + ", target " + targetR + "R)"; }
    @Override public int warmup() { return Math.max(Math.max(EMA, ATR) + SLOPE, lookback + 2); }

    @Override public void init(Series s) {
        int n = s.size();
        double[] ema = Indicators.ema(s.close, EMA), atr = Indicators.atr(s.high, s.low, s.close, ATR);
        signals = new Bracket[n];
        for (int i = warmup(); i < n; i++) {
            if (Double.isNaN(ema[i - SLOPE]) || Double.isNaN(atr[i]) || atr[i] <= 0) continue;
            if (Math.abs(ema[i] - ema[i - SLOPE]) > flat * atr[i]) continue;
            double rangeHigh = Double.NEGATIVE_INFINITY, rangeLow = Double.POSITIVE_INFINITY;
            for (int j = i - lookback - 1; j <= i - 2; j++) {
                rangeHigh = Math.max(rangeHigh, s.high[j]);
                rangeLow = Math.min(rangeLow, s.low[j]);
            }
            double probeHigh = Math.max(s.high[i - 1], s.high[i]), probeLow = Math.min(s.low[i - 1], s.low[i]);
            if (probeHigh > rangeHigh && probeHigh - rangeHigh <= poke * atr[i] && s.close[i] < rangeHigh
                    && PriceAction.bearSignalBar(s, i, 0.4))
                signals[i] = new Bracket(-1, s.low[i], probeHigh, Double.NaN, targetR, 1, "failed BO up");
            else if (probeLow < rangeLow && rangeLow - probeLow <= poke * atr[i] && s.close[i] > rangeLow
                    && PriceAction.bullSignalBar(s, i, 0.6))
                signals[i] = new Bracket(1, s.high[i], probeLow, Double.NaN, targetR, 1, "failed BO down");
        }
    }

    @Override public Bracket signal(int i) { return signals[i]; }
}
