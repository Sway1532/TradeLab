package com.tradelab.updown;

import java.util.List;

/**
 * Everything the engine needs from a venue. {@link PaperVenue} simulates one from historical or
 * synthetic quotes. To trade a real account, implement this against the venue's API and pass it
 * to {@link UpDownEngine} with a live {@link PriceFeed}; the engine code does not change.
 */
public interface UpDownVenue {
    record Fill(long orderId, long marketStart, Side side, double qty, double price, double fee, long time) {}

    /** Current best asks for a market, or null if none. */
    Quote quote(long marketStart, long now);

    /** The venue's reference level K, or NaN to use the underlying price at market start. */
    double strike(long marketStart);

    /** Limit buy: fills at or below limitPrice, otherwise is cancelled (fill-or-kill). Returns an order id. */
    long submit(long marketStart, Side side, double qty, double limitPrice, long now);

    /** Fills that have happened since the last call, up to time now. */
    List<Fill> poll(long now);
}
