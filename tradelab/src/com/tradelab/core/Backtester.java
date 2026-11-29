package com.tradelab.core;

import com.tradelab.strategy.OrderStrategy;
import com.tradelab.strategy.Rule;
import com.tradelab.strategy.Strategy;

/**
 * Event-driven bar backtester.
 *
 * Timing, which is what keeps it honest: the strategy reads bar i only after it has closed,
 * and any resulting order fills at the open of bar i+1 with the market's slippage, tick
 * rounding and commission. Position size is decided from equity at the close of bar i and
 * rounded down to whole lots. Short positions pay borrow interest for the time they are held.
 * With flatAtClose, any position is closed at the close of the last bar of each session and no
 * new position is opened on that bar. An open position is closed at the final bar's close so
 * every trade is counted.
 */
public final class Backtester {
    private Backtester() {}

    /** Runs either kind of rule: target-position strategies here, order strategies on {@link BracketEngine}. */
    public static Result run(Series s, Rule rule, BacktestConfig cfg) {
        if (rule instanceof Strategy st) return run(s, st, cfg);
        if (rule instanceof OrderStrategy os) return runOrders(s, os, cfg);
        throw new IllegalArgumentException("Unsupported rule type: " + rule.getClass());
    }

    /** Order strategies: signal at each close while flat, orders filled inside later bars. */
    public static Result runOrders(Series s, OrderStrategy strategy, BacktestConfig cfg) {
        int n = s.size();
        strategy.init(s);
        BracketEngine eng = new BracketEngine(cfg, s.intervalMs(), x -> {});
        double[] equity = new double[n];
        int warmup = strategy.warmup();
        for (int i = 0; i < n; i++) {
            eng.onBar(s.bar(i));
            if (i >= warmup && i < n - 1 && eng.wantsSignal()) eng.place(strategy.signal(i));
            equity[i] = eng.equity();
        }
        eng.closeOut();
        equity[n - 1] = eng.equity();
        double bpy = cfg.barsPerYear() > 0 ? cfg.barsPerYear() : s.barsPerYear();
        return new Result(equity, eng.account().trades(), cfg.initialCash(), bpy, s.close[n - 1] / s.close[0] - 1, eng.tooSmall());
    }

    public static Result run(Series s, Strategy strategy, BacktestConfig cfg) {
        int n = s.size();
        strategy.init(s);
        Instrument ins = cfg.instrument();
        Account acct = new Account(cfg.initialCash(), ins);
        long interval = s.intervalMs();
        double[] equity = new double[n];
        int target = 0, tooSmall = 0;
        double pendingDelta = 0;
        boolean pending = false;
        int warmup = strategy.warmup();

        for (int i = 0; i < n; i++) {
            if (i > 0) acct.accrueBorrow(s.close[i - 1], (s.epoch[i] - s.epoch[i - 1]) / Times.YEAR_MS);
            if (pending) {
                acct.fill(pendingDelta, s.open[i], s.time[i]);
                pending = false;
            }
            boolean sessionEnd = cfg.flatAtClose() && Sizing.mustBeFlat(ins.session(), s.epoch[i], interval);
            if (sessionEnd) {
                if (acct.qty() != 0) acct.fill(-acct.qty(), s.close[i], s.time[i]);
                target = 0;
            }
            equity[i] = acct.equity(s.close[i]);
            if (!sessionEnd && i >= warmup && i < n - 1) {
                int t = strategy.target(i);
                if (!cfg.shortingAllowed() && t < 0) t = 0;
                if (t != target) {
                    double desired = Sizing.target(t, cfg.fraction(), equity[i], s.close[i], ins);
                    if (t != 0 && desired == 0) tooSmall++;
                    pendingDelta = desired - acct.qty();
                    pending = pendingDelta != 0;
                    target = t;
                }
            }
        }
        if (acct.qty() != 0) {
            acct.fill(-acct.qty(), s.close[n - 1], s.time[n - 1]);
            equity[n - 1] = acct.equity(s.close[n - 1]);
        }
        double buyHold = s.close[n - 1] / s.close[0] - 1;
        double bpy = cfg.barsPerYear() > 0 ? cfg.barsPerYear() : s.barsPerYear();
        return new Result(equity, acct.trades(), cfg.initialCash(), bpy, buyHold, tooSmall);
    }
}
