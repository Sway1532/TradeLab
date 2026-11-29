package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.Indicators;
import com.tradelab.indicators.PriceAction;

/**
 * Trend pullback entry in the style of Al Brooks's High 2 / Low 2.
 *
 * Long, after bar i closes, when all hold:
 *   - trend up: the 20-bar EMA is higher than it was `slope` bars ago;
 *   - the pullback has set up a High `count` (count = 2 by default: a two-legged pullback);
 *   - the signal bar's low is within `near` ATRs of the EMA (a pullback to the average, not a collapse);
 *   - the signal bar closes in its upper half.
 * Order: buy stop one tick above the signal bar's high, protective stop one tick below its low,
 * target `targetR` times the risk. The order is cancelled if the next bar does not trigger it.
 * Shorts are the mirror image (Low 2 in a downtrend).
 */
public final class PullbackH2L2 implements OrderStrategy {
    private static final int EMA = 20, ATR = 20;
    private final int slope, count;
    private final double near, targetR;
    private Bracket[] signals;

    public PullbackH2L2(int slope, double near, double targetR, int count) {
        this.slope = slope;
        this.near = near;
        this.targetR = targetR;
        this.count = count;
    }

    @Override public String name() { return "pullback_h2l2(slope " + slope + ", near " + near + ", target " + targetR + "R, H/L" + count + ")"; }
    @Override public int warmup() { return Math.max(EMA, ATR) + slope + 1; }

    @Override public void init(Series s) {
        int n = s.size();
        double[] ema = Indicators.ema(s.close, EMA), atr = Indicators.atr(s.high, s.low, s.close, ATR);
        int[] hc = PriceAction.pendingHighCount(s, 20), lc = PriceAction.pendingLowCount(s, 20);
        signals = new Bracket[n];
        for (int i = warmup(); i < n; i++) {
            if (Double.isNaN(ema[i - slope]) || Double.isNaN(atr[i]) || atr[i] <= 0) continue;
            double band = near * atr[i];
            if (ema[i] > ema[i - slope] && hc[i] == count && Math.abs(s.low[i] - ema[i]) <= band
                    && PriceAction.closePos(s, i) >= 0.5 - PriceAction.EPS)
                signals[i] = new Bracket(1, s.high[i], s.low[i], Double.NaN, targetR, 1, "H" + count);
            else if (ema[i] < ema[i - slope] && lc[i] == count && Math.abs(s.high[i] - ema[i]) <= band
                    && PriceAction.closePos(s, i) <= 0.5 + PriceAction.EPS)
                signals[i] = new Bracket(-1, s.low[i], s.high[i], Double.NaN, targetR, 1, "L" + count);
        }
    }

    @Override public Bracket signal(int i) { return signals[i]; }
}
