package com.tradelab.optimize;

import com.tradelab.core.BacktestConfig;
import com.tradelab.core.Backtester;
import com.tradelab.core.Result;
import com.tradelab.core.Series;
import com.tradelab.strategy.Rule;

import java.util.Map;
import java.util.function.Function;

/** Evaluates a bar strategy: one backtest per parameter set, scored by an {@link Objective}. */
public final class StrategyEvaluator implements Evaluator {
    private final Series series;
    private final Function<Map<String, Double>, Rule> factory;
    private final BacktestConfig cfg;
    private final Objective objective;

    public StrategyEvaluator(Series series, Function<Map<String, Double>, Rule> factory, BacktestConfig cfg, Objective objective) {
        this.series = series;
        this.factory = factory;
        this.cfg = cfg;
        this.objective = objective;
    }

    @Override public Scored evaluate(Map<String, Double> params) {
        Result r = Backtester.run(series, factory.apply(params), cfg);
        return new Scored(params, objective.score(r), r);
    }
}
