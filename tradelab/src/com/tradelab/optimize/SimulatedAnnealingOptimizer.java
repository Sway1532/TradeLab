package com.tradelab.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Simulated annealing over the parameter grid, for spaces too large to enumerate.
 *
 * Starts from a random point and repeatedly proposes a nearby one (one parameter moved a few
 * grid steps). Better points are always accepted; worse ones are accepted with probability
 * exp(scoreDrop / temperature). The temperature falls geometrically, so the search roams widely
 * at first and settles into the best region found. Jump size shrinks along with temperature.
 * Results are cached, so a combination is never backtested twice.
 *
 * It usually finds the grid optimum or something close after evaluating a small fraction of the
 * grid, but unlike brute force that is not guaranteed. Run it with a few seeds to check.
 */
public final class SimulatedAnnealingOptimizer {
    /** Best point found, how many distinct combinations were backtested, and the best-so-far score per iteration. */
    public record Outcome(Scored best, int evaluations, double[] bestByIteration) {}

    private SimulatedAnnealingOptimizer() {}

    public static Outcome run(ParamSpace space, Evaluator evaluator, int iterations, long seed) {
        Random rnd = new Random(seed);
        Map<Long, Scored> cache = new HashMap<>();
        int dims = space.params.size();

        // Calibrate the starting temperature to the typical spread of scores in this space.
        List<Double> sample = new ArrayList<>();
        int[] cur = null;
        Scored curScore = null;
        for (int k = 0; k < Math.max(10, iterations / 20); k++) {
            int[] idx = randomPoint(space, rnd);
            Scored s = eval(space, evaluator, cache, idx);
            if (s.score() > Objective.REJECTED) sample.add(s.score());
            if (curScore == null || s.score() > curScore.score()) {
                cur = idx;
                curScore = s;
            }
        }
        double t0 = Math.max(stdDev(sample), 1e-6);
        double tEnd = t0 * 1e-3;
        double alpha = Math.pow(tEnd / t0, 1.0 / Math.max(1, iterations));

        Scored best = curScore;
        double[] trace = new double[iterations];
        double t = t0;
        for (int it = 0; it < iterations; it++, t *= alpha) {
            int[] cand = cur.clone();
            int d = rnd.nextInt(dims);
            int count = space.params.get(d).count();
            int maxJump = Math.max(1, (int) Math.round(count * 0.25 * t / t0));
            int jump = (1 + rnd.nextInt(maxJump)) * (rnd.nextBoolean() ? 1 : -1);
            cand[d] = Math.min(count - 1, Math.max(0, cand[d] + jump));

            Scored s = eval(space, evaluator, cache, cand);
            double delta = s.score() - curScore.score();
            if (delta >= 0 || rnd.nextDouble() < Math.exp(delta / t)) {
                cur = cand;
                curScore = s;
                if (s.score() > best.score()) best = s;
            }
            trace[it] = best.score();
        }
        return new Outcome(best, cache.size(), trace);
    }

    private static Scored eval(ParamSpace space, Evaluator ev, Map<Long, Scored> cache, int[] idx) {
        return cache.computeIfAbsent(space.encode(idx), k -> ev.evaluate(space.values(idx)));
    }

    private static int[] randomPoint(ParamSpace space, Random rnd) {
        int[] idx = new int[space.params.size()];
        for (int d = 0; d < idx.length; d++) idx[d] = rnd.nextInt(space.params.get(d).count());
        return idx;
    }

    private static double stdDev(List<Double> xs) {
        if (xs.size() < 2) return 1;
        double mean = xs.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double var = xs.stream().mapToDouble(x -> (x - mean) * (x - mean)).sum() / (xs.size() - 1);
        return Math.sqrt(var);
    }
}
