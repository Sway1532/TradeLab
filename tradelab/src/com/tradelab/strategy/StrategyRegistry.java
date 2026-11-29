package com.tradelab.strategy;

import com.tradelab.optimize.Param;
import com.tradelab.optimize.ParamSpace;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * The one place a new strategy has to be registered. Each entry gives a name for the command
 * line, a way to build the strategy from parameter values, and the parameter grid the optimizers
 * search (name, min, max, step), and the default values used by backtest and paper.
 */
public final class StrategyRegistry {
    public record Entry(String name, Function<Map<String, Double>, Rule> factory, ParamSpace space,
                        Map<String, Double> defaults) {}

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    static {
        register("sma_cross",
                p -> new SmaCross(i(p, "fast"), i(p, "slow")),
                new ParamSpace(new Param("fast", 5, 60, 5), new Param("slow", 20, 240, 10)),
                Map.of("fast", 20.0, "slow", 100.0));
        register("rsi_reversion",
                p -> new RsiReversion(i(p, "period"), p.get("lower"), p.get("upper")),
                new ParamSpace(new Param("period", 2, 30, 2), new Param("lower", 10, 45, 5), new Param("upper", 50, 90, 5)),
                Map.of("period", 14.0, "lower", 30.0, "upper", 60.0));
        register("donchian",
                p -> new DonchianBreakout(i(p, "entry"), i(p, "exit")),
                new ParamSpace(new Param("entry", 10, 120, 5), new Param("exit", 5, 60, 5)),
                Map.of("entry", 55.0, "exit", 20.0));

        // Price-action setups (order-based: stop entry, protective stop, target), after Al Brooks.
        register("pullback_h2l2",
                p -> new PullbackH2L2(i(p, "slope"), p.get("near"), p.get("target"), i(p, "count")),
                new ParamSpace(new Param("slope", 5, 20, 5), new Param("near", 0.5, 2.0, 0.5),
                        new Param("target", 1.0, 3.0, 0.5), new Param("count", 1, 2, 1)),
                Map.of("slope", 10.0, "near", 1.0, "target", 1.5, "count", 2.0));
        register("failed_breakout",
                p -> new FailedBreakout(i(p, "lookback"), p.get("poke"), p.get("flat"), p.get("target")),
                new ParamSpace(new Param("lookback", 10, 60, 10), new Param("poke", 0.25, 1.0, 0.25),
                        new Param("flat", 0.5, 2.0, 0.5), new Param("target", 1.0, 3.0, 0.5)),
                Map.of("lookback", 20.0, "poke", 0.5, "flat", 1.0, "target", 1.5));
        register("wedge_reversal",
                p -> new WedgeReversal(i(p, "pivot"), i(p, "lookback"), p.get("target")),
                new ParamSpace(new Param("pivot", 1, 3, 1), new Param("lookback", 20, 80, 20), new Param("target", 1.0, 3.0, 0.5)),
                Map.of("pivot", 2.0, "lookback", 40.0, "target", 2.0));
    }

    private StrategyRegistry() {}

    public static void register(String name, Function<Map<String, Double>, Rule> factory, ParamSpace space,
                                Map<String, Double> defaults) {
        ENTRIES.put(name, new Entry(name, factory, space, defaults));
    }

    public static Entry get(String name) {
        Entry e = ENTRIES.get(name);
        if (e == null) throw new IllegalArgumentException("Unknown strategy '" + name + "'. Available: " + ENTRIES.keySet());
        return e;
    }

    public static Iterable<Entry> all() {
        return ENTRIES.values();
    }

    private static int i(Map<String, Double> p, String key) {
        return (int) Math.round(p.get(key));
    }
}
