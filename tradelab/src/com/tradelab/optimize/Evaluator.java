package com.tradelab.optimize;

import java.util.Map;

/** Scores one parameter set. Both optimizers work with any implementation. */
@FunctionalInterface
public interface Evaluator {
    Scored evaluate(Map<String, Double> params);
}
