package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.PriceAction;

/**
 * Wedge (three-push) reversal in the style of Al Brooks.
 *
 * Short, after bar i closes, when all hold:
 *   - the last three confirmed swing highs (pivots of `k` bars each side) within `lookback` bars
 *     are each higher than the one before: three pushes up;
 *   - no bar since the third push has traded above it;
 *   - bar i is a bear signal bar closing in its lower 40%;
 *   - this is the first such signal bar after that third push.
 * Order: sell stop one tick below bar i's low, protective stop one tick above the third push,
 * target `targetR` times the risk. Wedge bottoms are the mirror image.
 *
 * A swing is only confirmed k bars after it forms, so the entry comes at least k bars after the
 * third push; a discretionary trader reading the chart live might enter sooner.
 */
public final class WedgeReversal implements OrderStrategy {
    private final int k, lookback;
    private final double targetR;
    private Bracket[] signals;

    public WedgeReversal(int k, int lookback, double targetR) {
        this.k = k;
        this.lookback = lookback;
        this.targetR = targetR;
    }

    @Override public String name() { return "wedge_reversal(pivot " + k + ", lookback " + lookback + ", target " + targetR + "R)"; }
    @Override public int warmup() { return lookback + k + 1; }

    @Override public void init(Series s) {
        int n = s.size();
        boolean[] sh = PriceAction.swingHighs(s, k), sl = PriceAction.swingLows(s, k);
        signals = new Bracket[n];
        int usedTop = -1, usedBottom = -1;
        for (int i = warmup(); i < n; i++) {
            int top = thirdPush(s, sh, i, true);
            if (top >= 0 && top != usedTop && PriceAction.bearSignalBar(s, i, 0.4)) {
                signals[i] = new Bracket(-1, s.low[i], s.high[top], Double.NaN, targetR, 1, "wedge top");
                usedTop = top;
                continue;
            }
            int bottom = thirdPush(s, sl, i, false);
            if (bottom >= 0 && bottom != usedBottom && PriceAction.bullSignalBar(s, i, 0.6)) {
                signals[i] = new Bracket(1, s.high[i], s.low[bottom], Double.NaN, targetR, 1, "wedge bottom");
                usedBottom = bottom;
            }
        }
    }

    /** Index of the third push if the last three confirmed swings form three pushes still intact at bar i, else -1. */
    private int thirdPush(Series s, boolean[] swing, int i, boolean up) {
        int[] p = new int[3];
        int found = 0;
        for (int j = i - k; j >= Math.max(0, i - lookback) && found < 3; j--) if (swing[j]) p[found++] = j;
        if (found < 3) return -1;
        double[] x = up ? s.high : s.low;
        double sign = up ? 1 : -1;
        if (!((x[p[0]] - x[p[1]]) * sign > 0 && (x[p[1]] - x[p[2]]) * sign > 0)) return -1;
        for (int j = p[0] + 1; j <= i; j++) if ((x[j] - x[p[0]]) * sign > 0) return -1;
        return p[0];
    }

    @Override public Bracket signal(int i) { return signals[i]; }
}
