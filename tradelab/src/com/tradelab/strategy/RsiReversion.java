package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.Indicators;

/**
 * Mean reversion, long only: buy when RSI drops below {@code lower}, hold until it rises above
 * {@code upper}. Shows how to write a strategy that carries state from bar to bar.
 */
public final class RsiReversion implements Strategy {
    private final int period;
    private final double lower, upper;
    private int[] targets;

    public RsiReversion(int period, double lower, double upper) {
        this.period = period;
        this.lower = lower;
        this.upper = upper;
    }

    @Override public String name() { return "rsi_reversion(" + period + "," + lower + "," + upper + ")"; }
    @Override public int warmup() { return period + 1; }

    @Override public void init(Series series) {
        double[] rsi = Indicators.rsi(series.close, period);
        targets = new int[series.size()];
        int pos = 0;
        for (int i = 0; i < targets.length; i++) {
            if (!Double.isNaN(rsi[i])) {
                if (pos == 0 && rsi[i] < lower) pos = 1;
                else if (pos == 1 && rsi[i] > upper) pos = 0;
            }
            targets[i] = pos;
        }
    }

    @Override public int target(int i) { return lower < upper ? targets[i] : 0; }
}
