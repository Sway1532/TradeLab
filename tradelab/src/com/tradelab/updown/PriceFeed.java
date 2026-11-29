package com.tradelab.updown;

/**
 * Source of underlying prices for the engine. For live trading, implement {@link #next()} to
 * block until the next price arrives (a websocket or polling loop).
 */
public interface PriceFeed {
    record Tick(long time, double price) {}

    /** Next tick, or null when the feed ends. */
    Tick next() throws InterruptedException;

    /** Replays ticks from a tape with time in [from, to], optionally pausing between them. */
    static PriceFeed replay(TickTape tape, long from, long to, long delayMs) {
        return new PriceFeed() {
            int i = tape.firstIndexAtOrAfter(from);

            @Override public Tick next() throws InterruptedException {
                if (i >= tape.size() || tape.time[i] > to) return null;
                if (delayMs > 0) Thread.sleep(delayMs);
                Tick t = new Tick(tape.time[i], tape.price[i]);
                i++;
                return t;
            }
        };
    }
}
