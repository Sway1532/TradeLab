package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.Indicators;

/** Trend following: long while the fast average is above the slow one, short while below. */
public final class SmaCross implements Strategy {
    private final int fast, slow;
    private double[] f, s;

    public SmaCross(int fast, int slow) {
        this.fast = fast;
        this.slow = slow;
    }

    @Override public String name() { return "sma_cross(" + fast + "," + slow + ")"; }
    @Override public int warmup() { return Math.max(fast, slow); }

    @Override public void init(Series series) {
        f = Indicators.sma(series.close, fast);
        s = Indicators.sma(series.close, slow);
    }

    @Override public int target(int i) {
        if (fast >= slow || Double.isNaN(f[i]) || Double.isNaN(s[i])) return 0;
        return f[i] > s[i] ? 1 : f[i] < s[i] ? -1 : 0;
    }
}
