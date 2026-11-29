package com.tradelab.strategy;

import com.tradelab.core.Series;
import com.tradelab.indicators.Indicators;

/**
 * Channel breakout: go long on a close above the prior {@code entry}-bar high, short on a close
 * below the prior {@code entry}-bar low, and exit when price crosses the prior {@code exit}-bar
 * channel the other way.
 */
public final class DonchianBreakout implements Strategy {
    private final int entry, exit;
    private int[] targets;

    public DonchianBreakout(int entry, int exit) {
        this.entry = entry;
        this.exit = exit;
    }

    @Override public String name() { return "donchian(" + entry + "," + exit + ")"; }
    @Override public int warmup() { return Math.max(entry, exit) + 1; }

    @Override public void init(Series s) {
        double[] hiE = Indicators.highest(s.high, entry), loE = Indicators.lowest(s.low, entry);
        double[] hiX = Indicators.highest(s.high, exit), loX = Indicators.lowest(s.low, exit);
        targets = new int[s.size()];
        int pos = 0;
        for (int i = 1; i < targets.length; i++) {
            // Channels come from bar i-1 so the current bar can break out of them.
            if (!Double.isNaN(hiE[i - 1]) && !Double.isNaN(hiX[i - 1])) {
                double c = s.close[i];
                if (pos == 1 && c < loX[i - 1]) pos = 0;
                else if (pos == -1 && c > hiX[i - 1]) pos = 0;
                if (pos == 0) {
                    if (c > hiE[i - 1]) pos = 1;
                    else if (c < loE[i - 1]) pos = -1;
                }
            }
            targets[i] = pos;
        }
    }

    @Override public int target(int i) { return targets[i]; }
}
