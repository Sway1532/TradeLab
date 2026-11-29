package com.tradelab.optimize;

import com.tradelab.core.BacktestConfig;
import com.tradelab.core.Backtester;
import com.tradelab.core.Portfolio;
import com.tradelab.core.Result;
import com.tradelab.core.Series;
import com.tradelab.strategy.Rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Scores one parameter set across one or more symbols. With several symbols it backtests each
 * in an equal sleeve of the capital and scores the combined portfolio, so the optimizer looks for
 * settings that work across the whole basket rather than on one lucky chart.
 */
public final class BasketEvaluator implements Evaluator {
    private final List<Series> series;
    private final Function<Map<String, Double>, Rule> factory;
    private final BacktestConfig cfg;
    private final Objective objective;

    public BasketEvaluator(List<Series> series, Function<Map<String, Double>, Rule> factory, BacktestConfig cfg, Objective objective) {
        this.series = series;
        this.factory = factory;
        this.cfg = cfg;
        this.objective = objective;
    }

    @Override public Scored evaluate(Map<String, Double> params) {
        Result r = run(series, factory, params, cfg);
        return new Scored(params, objective.score(r), r);
    }

    /** One symbol: a plain backtest. Several: equal sleeves combined into a portfolio. */
    public static Result run(List<Series> series, Function<Map<String, Double>, Rule> factory, Map<String, Double> params,
                             BacktestConfig cfg) {
        if (series.size() == 1) return Backtester.run(series.get(0), factory.apply(params), cfg);
        BacktestConfig sleeve = cfg.withCash(cfg.initialCash() / series.size());
        List<Result> rs = new ArrayList<>();
        for (Series s : series) rs.add(Backtester.run(s, factory.apply(params), sleeve));
        return Portfolio.combine(series, rs, cfg.initialCash(), cfg.barsPerYear()).result();
    }
}
