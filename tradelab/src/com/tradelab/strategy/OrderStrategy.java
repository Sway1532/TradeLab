package com.tradelab.strategy;

/**
 * A strategy that trades with orders rather than target positions, the way most discretionary
 * price-action traders do: an entry stop beyond a signal bar, a protective stop beyond its other
 * end, and a profit target. Positions are held until the stop, the target, the session close
 * (with flat-at-close) or the maximum holding time.
 *
 * signal(i) is asked only while the account is flat. It may use bars up to and including i;
 * the order works from bar i+1. Compute signals in init() in a forward loop so the answer for
 * bar i never depends on later bars: the paper runner re-runs init() on growing history each bar
 * and must reach the same decisions as the backtest.
 */
public interface OrderStrategy extends Rule {
    /** Entry to work after bar i closes, or null. */
    Bracket signal(int i);
}
