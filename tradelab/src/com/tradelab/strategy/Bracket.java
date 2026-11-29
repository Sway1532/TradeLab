package com.tradelab.strategy;

/**
 * An entry order with its exits, in raw price levels. The engine moves the entry and the stop
 * one tick further out (--entry-offset-ticks), so a long Bracket(entry = signal high, stop =
 * signal low) buys one tick above the signal bar and stops out one tick below it.
 *
 * @param side      +1 buy, -1 sell short
 * @param entry     stop-entry level; NaN to enter at the next bar's open
 * @param stop      protective stop level
 * @param target    profit target level, or NaN to use targetR
 * @param targetR   target as a multiple of the risk (entry to stop); 0 = no target
 * @param validBars bars the entry order stays working before it is cancelled
 * @param setup     label for reports
 */
public record Bracket(int side, double entry, double stop, double target, double targetR, int validBars, String setup) {}
