package com.tradelab.updown;

/**
 * Taker fee: rate * contracts * p * (1 - p), rounded UP per order to the next {@code roundTo}
 * dollars (0 = no rounding). With rate 0.07 and roundTo 0.01 this is the general taker formula
 * Kalshi publishes. Venues change fees and some markets carry their own multiplier, so check
 * the venue's current schedule and set these (or replace this formula) to match.
 */
public record FeeModel(double rate, double roundTo) {
    /** Unrounded fee per contract, used when estimating edge. */
    public double perContract(double price) {
        return rate * price * (1 - price);
    }

    /** Fee charged on one order. */
    public double total(double qty, double price) {
        double raw = qty * perContract(price);
        return roundTo > 0 ? Math.ceil(raw / roundTo - 1e-9) * roundTo : raw;
    }
}
