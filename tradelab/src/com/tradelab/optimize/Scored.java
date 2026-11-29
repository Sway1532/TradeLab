package com.tradelab.optimize;

import java.util.Map;

/** A parameter set with its objective score and the full result it produced. */
public record Scored(Map<String, Double> params, double score, Summary result) {}
