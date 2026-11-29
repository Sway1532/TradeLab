package com.tradelab.exec;

import com.tradelab.core.Bar;
import com.tradelab.core.Series;

/** Replays stored bars as if they were arriving live, optionally pausing between them. */
public final class ReplayFeed implements BarFeed {
    private final Series series;
    private final long delayMillis;
    private int i;

    public ReplayFeed(Series series, long delayMillis) {
        this.series = series;
        this.delayMillis = delayMillis;
    }

    @Override public Bar next() throws InterruptedException {
        if (i >= series.size()) return null;
        if (delayMillis > 0) Thread.sleep(delayMillis);
        return series.bar(i++);
    }
}
