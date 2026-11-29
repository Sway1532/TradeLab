package com.tradelab.exec;

import com.tradelab.core.BacktestConfig;
import com.tradelab.core.Bar;
import com.tradelab.core.BracketEngine;
import com.tradelab.core.Series;
import com.tradelab.strategy.OrderStrategy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Paper-trading loop for order strategies. Bars arrive one at a time; after each bar the strategy
 * is re-initialised on the history so far and asked for a signal, exactly as it would be live.
 * Because init() then never sees a later bar, any look-ahead in a strategy shows up as a
 * difference from the backtest.
 *
 * A live version would send each entry to the broker as a stop order with an attached stop-loss
 * and target (a bracket or OCO order) instead of simulating fills with {@link BracketEngine}.
 */
public final class BracketRunner {
    private final OrderStrategy strategy;
    private final BarFeed feed;
    private final BracketEngine engine;

    public BracketRunner(OrderStrategy strategy, BarFeed feed, BacktestConfig cfg, long intervalMs, Consumer<String> log) {
        this.strategy = strategy;
        this.feed = feed;
        this.engine = new BracketEngine(cfg, intervalMs, log);
    }

    /** Runs to the end of the feed, then closes any position. Returns the number of bars processed. */
    public int run() throws InterruptedException {
        List<Bar> history = new ArrayList<>();
        Bar bar;
        while ((bar = feed.next()) != null) {
            engine.onBar(bar);
            history.add(bar);
            int i = history.size() - 1;
            if (i >= strategy.warmup() && engine.wantsSignal()) {
                strategy.init(new Series(history));
                engine.place(strategy.signal(i));
            }
        }
        engine.closeOut();
        return history.size();
    }

    public BracketEngine engine() { return engine; }
}
