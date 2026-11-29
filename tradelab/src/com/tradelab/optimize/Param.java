package com.tradelab.optimize;

/** One tunable parameter and the grid of values it may take: min, min+step, ... up to max. */
public record Param(String name, double min, double max, double step) {
    public Param {
        if (step <= 0 || max < min) throw new IllegalArgumentException("Bad range for " + name);
    }

    public int count() {
        return (int) Math.floor((max - min) / step + 1e-9) + 1;
    }

    public double value(int index) {
        return Math.round((min + index * step) * 1e9) / 1e9;
    }
}
