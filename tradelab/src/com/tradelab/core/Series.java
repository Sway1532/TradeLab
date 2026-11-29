package com.tradelab.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Immutable column-oriented bar history. Safe to share across optimizer threads. */
public final class Series {
    public final String[] time;
    public final long[] epoch;
    public final double[] open, high, low, close, volume;

    public Series(List<Bar> bars) {
        int n = bars.size();
        time = new String[n];
        epoch = new long[n];
        open = new double[n];
        high = new double[n];
        low = new double[n];
        close = new double[n];
        volume = new double[n];
        for (int i = 0; i < n; i++) {
            Bar b = bars.get(i);
            time[i] = b.time();
            epoch[i] = b.epochMs();
            open[i] = b.open();
            high[i] = b.high();
            low[i] = b.low();
            close[i] = b.close();
            volume[i] = b.volume();
        }
    }

    public int size() {
        return close.length;
    }

    public Bar bar(int i) {
        return new Bar(time[i], epoch[i], open[i], high[i], low[i], close[i], volume[i]);
    }

    /** Bars [from, to). */
    public Series slice(int from, int to) {
        List<Bar> out = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) out.add(bar(i));
        return new Series(out);
    }

    /** Bars with epoch in [fromMs, toMs). */
    public Series sliceByTime(long fromMs, long toMs) {
        List<Bar> out = new ArrayList<>();
        for (int i = 0; i < size(); i++) if (epoch[i] >= fromMs && epoch[i] < toMs) out.add(bar(i));
        return new Series(out);
    }

    /** Typical spacing between bars (the median gap), in milliseconds. */
    public long intervalMs() {
        if (size() < 2) return 86_400_000L;
        long[] d = new long[size() - 1];
        for (int i = 1; i < size(); i++) d[i - 1] = epoch[i] - epoch[i - 1];
        Arrays.sort(d);
        return Math.max(1, d[d.length / 2]);
    }

    /**
     * Bars per year measured from the data itself: about 252 for daily stock bars, 365 for daily
     * crypto, 252 x 78 for 5-minute stock bars in regular hours. Used to annualize returns and Sharpe.
     */
    public double barsPerYear() {
        double years = (epoch[size() - 1] - epoch[0]) / Times.YEAR_MS;
        return years > 0.01 ? (size() - 1) / years : 252;
    }
}
