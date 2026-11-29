package com.tradelab.optimize;

import java.util.Comparator;
import java.util.List;
import java.util.stream.LongStream;

/**
 * Exhaustive grid search: backtests every combination in the parameter space across all CPU
 * cores and returns the best {@code topN}. Guaranteed to find the grid optimum, but the work
 * grows multiplicatively with each parameter, which is where simulated annealing takes over.
 */
public final class BruteForceOptimizer {
    private BruteForceOptimizer() {}

    public static List<Scored> run(ParamSpace space, Evaluator evaluator, int topN) {
        return LongStream.range(0, space.size()).parallel()
                .mapToObj(k -> evaluator.evaluate(space.values(space.decode(k))))
                .filter(s -> s.score() > Objective.REJECTED)
                .sorted(Comparator.comparingDouble(Scored::score).reversed())
                .limit(topN)
                .toList();
    }
}
