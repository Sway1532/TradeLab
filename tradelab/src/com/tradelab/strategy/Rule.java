package com.tradelab.strategy;

import com.tradelab.core.Series;

/**
 * Anything the engine can trade. There are two kinds:
 *   {@link Strategy}      says which position to hold; orders fill at the next bar's open.
 *   {@link OrderStrategy} places entry orders with a protective stop and a target, filled inside bars.
 */
public interface Rule {
    String name();

    /** Called with the full history available so far. Must not read past the bar being decided. */
    void init(Series series);

    /** Number of leading bars to skip while indicators fill up. */
    int warmup();
}
