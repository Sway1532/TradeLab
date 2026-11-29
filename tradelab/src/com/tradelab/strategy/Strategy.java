package com.tradelab.strategy;

/**
 * A strategy turns bar history into a desired position.
 *
 * To port a strategy from TradingView or a video, implement two things:
 *   init(series): compute indicators and decide, bar by bar, what position you want.
 *   target(i):    return that decision for bar i: +1 long, -1 short, 0 flat.
 *
 * The engine handles orders, sizing, fills and costs. The decision for bar i may use data up
 * to and including bar i's close; the engine fills it at the next bar's open. The same class
 * runs unchanged in the backtester, both optimizers and the live runner. For strategies that
 * enter on stop orders with a protective stop and a target, see {@link OrderStrategy}.
 */
public interface Strategy extends Rule {
    /** Desired position after bar i closes: +1 long, -1 short, 0 flat. */
    int target(int i);
}
