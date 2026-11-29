package com.tradelab.exec;

import com.tradelab.core.Bar;
import com.tradelab.core.Instrument;
import com.tradelab.core.Series;
import com.tradelab.core.Sizing;
import com.tradelab.strategy.Strategy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Automated execution loop. For each completed bar from the feed it re-runs the strategy on the
 * history so far and, if the desired position changed, sends a market order for the difference.
 * Decisions, sizing (whole lots), shorting rules and flat-at-close follow the same code as the
 * backtester, so a strategy behaves the same way here as it did in research.
 */
public final class LiveRunner {
    private final String symbol;
    private final Strategy strategy;
    private final Broker broker;
    private final BarFeed feed;
    private final double fraction;
    private final boolean allowShort;
    private final Instrument ins;
    private final boolean flatAtClose;
    private final long intervalMs;
    private final Consumer<String> log;

    /**
     * @param intervalMs bar length, used to recognise the last bar of a session for flat-at-close
     */
    public LiveRunner(String symbol, Strategy strategy, Broker broker, BarFeed feed, double fraction, boolean allowShort,
                      Instrument ins, boolean flatAtClose, long intervalMs, Consumer<String> log) {
        this.symbol = symbol;
        this.strategy = strategy;
        this.broker = broker;
        this.feed = feed;
        this.fraction = fraction;
        this.allowShort = allowShort && ins.allowShort();
        this.ins = ins;
        this.flatAtClose = flatAtClose;
        this.intervalMs = intervalMs;
        this.log = log;
    }

    /** Runs until the feed ends or the thread is interrupted. Returns the number of bars processed. */
    public int run() throws InterruptedException {
        List<Bar> history = new ArrayList<>();
        int target = 0;
        Bar bar;
        while ((bar = feed.next()) != null) {
            broker.onBar(symbol, bar);
            history.add(bar);
            int i = history.size() - 1;

            if (flatAtClose && Sizing.mustBeFlat(ins.session(), bar.epochMs(), intervalMs)) {
                double pos = broker.position(symbol);
                if (pos != 0) {
                    String id = broker.submitMarketOnClose(symbol, -pos);
                    log.accept(String.format("%s  session close: flatten  order %s  qty %+.4f  (close %.2f)", bar.time(), id, -pos, bar.close()));
                }
                target = 0;
                continue;
            }
            if (i < strategy.warmup()) continue;

            strategy.init(new Series(history));
            int t = strategy.target(i);
            if (!allowShort && t < 0) t = 0;
            if (t == target) continue;

            double desired = Sizing.target(t, fraction, broker.equity(), bar.close(), ins);
            double delta = desired - broker.position(symbol);
            if (delta != 0) {
                String id = broker.submitMarketOrder(symbol, delta);
                log.accept(String.format("%s  target %+d  order %s  qty %+.4f  (close %.2f)", bar.time(), t, id, delta, bar.close()));
            }
            target = t;
        }
        return history.size();
    }
}
