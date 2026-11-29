package com.tradelab.indicators;

import java.util.Arrays;

/**
 * Causal indicators: element i depends only on bars 0..i, so nothing leaks from the future.
 * Elements before an indicator has enough history are NaN.
 */
public final class Indicators {
    private Indicators() {}

    public static double[] sma(double[] x, int period) {
        double[] out = nan(x.length);
        double sum = 0;
        for (int i = 0; i < x.length; i++) {
            sum += x[i];
            if (i >= period) sum -= x[i - period];
            if (i >= period - 1) out[i] = sum / period;
        }
        return out;
    }

    public static double[] ema(double[] x, int period) {
        double[] out = nan(x.length);
        if (x.length < period) return out;
        double k = 2.0 / (period + 1), seed = 0;
        for (int i = 0; i < period; i++) seed += x[i];
        out[period - 1] = seed / period;
        for (int i = period; i < x.length; i++) out[i] = x[i] * k + out[i - 1] * (1 - k);
        return out;
    }

    /** Wilder's RSI. */
    public static double[] rsi(double[] close, int period) {
        double[] out = nan(close.length);
        if (close.length <= period) return out;
        double gain = 0, loss = 0;
        for (int i = 1; i <= period; i++) {
            double ch = close[i] - close[i - 1];
            if (ch > 0) gain += ch; else loss -= ch;
        }
        gain /= period;
        loss /= period;
        out[period] = loss == 0 ? 100 : 100 - 100 / (1 + gain / loss);
        for (int i = period + 1; i < close.length; i++) {
            double ch = close[i] - close[i - 1];
            gain = (gain * (period - 1) + Math.max(ch, 0)) / period;
            loss = (loss * (period - 1) + Math.max(-ch, 0)) / period;
            out[i] = loss == 0 ? 100 : 100 - 100 / (1 + gain / loss);
        }
        return out;
    }

    /** Wilder's average true range. */
    public static double[] atr(double[] high, double[] low, double[] close, int period) {
        int n = close.length;
        double[] out = nan(n);
        if (n <= period) return out;
        double sum = 0;
        double prev = Double.NaN;
        for (int i = 1; i < n; i++) {
            double tr = Math.max(high[i] - low[i], Math.max(Math.abs(high[i] - close[i - 1]), Math.abs(low[i] - close[i - 1])));
            if (i <= period) {
                sum += tr;
                if (i == period) prev = out[i] = sum / period;
            } else {
                prev = out[i] = (prev * (period - 1) + tr) / period;
            }
        }
        return out;
    }

    /** Highest value over the last {@code period} bars including bar i. */
    public static double[] highest(double[] x, int period) {
        double[] out = nan(x.length);
        for (int i = period - 1; i < x.length; i++) {
            double m = x[i];
            for (int j = i - period + 1; j < i; j++) m = Math.max(m, x[j]);
            out[i] = m;
        }
        return out;
    }

    /** Lowest value over the last {@code period} bars including bar i. */
    public static double[] lowest(double[] x, int period) {
        double[] out = nan(x.length);
        for (int i = period - 1; i < x.length; i++) {
            double m = x[i];
            for (int j = i - period + 1; j < i; j++) m = Math.min(m, x[j]);
            out[i] = m;
        }
        return out;
    }

    private static double[] nan(int n) {
        double[] a = new double[n];
        Arrays.fill(a, Double.NaN);
        return a;
    }
}
