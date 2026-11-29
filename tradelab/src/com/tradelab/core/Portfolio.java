package com.tradelab.core;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Combines per-symbol backtests into one portfolio: capital is split equally into one sleeve per
 * symbol at the start and never rebalanced. Each sleeve's equity is carried forward between its
 * own bars, so markets with different hours or holidays line up on one timeline.
 */
public final class Portfolio {
    public record Combined(long[] epoch, Result result) {}

    private Portfolio() {}

    public static Combined combine(List<Series> series, List<Result> results, double totalCash, double barsPerYear) {
        TreeSet<Long> all = new TreeSet<>();
        for (Series s : series) for (long t : s.epoch) all.add(t);
        long[] u = all.stream().mapToLong(Long::longValue).toArray();
        int k = series.size();
        double sleeve = totalCash / k;
        double[] eq = new double[u.length];
        int[] ptr = new int[k];
        for (int j = 0; j < k; j++) ptr[j] = -1;
        for (int i = 0; i < u.length; i++) {
            double sum = 0;
            for (int j = 0; j < k; j++) {
                long[] e = series.get(j).epoch;
                while (ptr[j] + 1 < e.length && e[ptr[j] + 1] <= u[i]) ptr[j]++;
                sum += ptr[j] < 0 ? sleeve : results.get(j).equity[ptr[j]];
            }
            eq[i] = sum;
        }
        List<Trade> trades = new ArrayList<>();
        double bh = 0;
        int small = 0;
        for (Result r : results) {
            trades.addAll(r.trades);
            bh += r.buyHoldReturn / k;
            small += r.tooSmall;
        }
        double years = (u[u.length - 1] - u[0]) / Times.YEAR_MS;
        double bpy = barsPerYear > 0 ? barsPerYear : years > 0.01 ? (u.length - 1) / years : 252;
        return new Combined(u, new Result(eq, trades, totalCash, bpy, bh, small));
    }
}
