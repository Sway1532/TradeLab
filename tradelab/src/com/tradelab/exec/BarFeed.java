package com.tradelab.exec;

import com.tradelab.core.Bar;

/**
 * Source of completed bars for the live runner. A real implementation blocks in {@link #next()}
 * until the market closes the next bar (polling a REST endpoint or reading a websocket).
 */
public interface BarFeed {
    /** Next completed bar, or null when the feed ends. */
    Bar next() throws InterruptedException;
}
