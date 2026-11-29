package com.tradelab.core;

import java.util.List;

/** Output of one backtest: per-bar equity, completed trades and summary statistics. */
public final class Result implements com.tradelab.optimize.Summary {
    public final double[] equity;
    public final List<Trade> trades;
    public final double totalReturn, cagr, sharpe, maxDrawdown, winRate, profitFactor, buyHoldReturn, barsPerYear;
    /** Signals that could not be acted on because one lot cost more than the position size allowed. */
    public final int tooSmall;

    public Result(double[] equity, List<Trade> trades, double initialCash, double barsPerYear, double buyHoldReturn, int tooSmall) {
        this.equity = equity;
        this.trades = trades;
        this.buyHoldReturn = buyHoldReturn;
        this.barsPerYear = barsPerYear;
        this.tooSmall = tooSmall;
        int n = equity.length;
        double end = equity[n - 1];
        totalReturn = end / initialCash - 1;
        double years = n / barsPerYear;
        cagr = end > 0 && years > 0 ? Math.pow(end / initialCash, 1 / years) - 1 : -1;

        double sum = 0, sumSq = 0, peak = initialCash, dd = 0, prev = initialCash;
        for (double e : equity) {
            double r = prev > 0 ? e / prev - 1 : 0;
            sum += r;
            sumSq += r * r;
            prev = e;
            if (e > peak) peak = e;
            dd = Math.max(dd, peak > 0 ? 1 - e / peak : 0);
        }
        double mean = sum / n;
        double var = n > 1 ? (sumSq - n * mean * mean) / (n - 1) : 0;
        sharpe = var > 1e-18 ? mean / Math.sqrt(var) * Math.sqrt(barsPerYear) : 0;
        maxDrawdown = dd;

        double wins = 0, gross = 0, loss = 0;
        for (Trade t : trades) {
            if (t.pnl() > 0) { wins++; gross += t.pnl(); } else loss -= t.pnl();
        }
        winRate = trades.isEmpty() ? 0 : wins / trades.size();
        profitFactor = loss > 0 ? gross / loss : (gross > 0 ? Double.POSITIVE_INFINITY : 0);
    }

    public String summary() {
        return String.format(
                "return %7.2f%%  CAGR %6.2f%%  Sharpe %5.2f  maxDD %6.2f%%  trades %4d  win %5.1f%%  PF %5.2f  buy&hold %7.2f%%",
                totalReturn * 100, cagr * 100, sharpe, maxDrawdown * 100, trades.size(), winRate * 100,
                profitFactor, buyHoldReturn * 100);
    }
}
