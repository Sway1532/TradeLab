package com.tradelab.updown;

/** Contract prices over time, keyed by market start time. */
public interface QuoteSource {
    /** Latest quote at or before t for the market starting at marketStart, or null if none or stale. */
    Quote at(long marketStart, long t);

    /** The venue's reference level K for a market, or NaN to use the underlying price at market start. */
    default double strike(long marketStart) {
        return Double.NaN;
    }
}
