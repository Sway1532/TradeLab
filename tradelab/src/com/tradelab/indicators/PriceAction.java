package com.tradelab.indicators;

import com.tradelab.core.Series;

/**
 * Bar-reading helpers in the style of price-action trading (as popularised by Al Brooks). These
 * are mechanical approximations of ideas that discretionary traders apply with judgment.
 * Every array is causal: element i uses bars up to i only, except where stated.
 */
public final class PriceAction {
    private PriceAction() {}

    /** Where the close sits in the bar's range: 0 = at the low, 1 = at the high (0.5 for a zero-range bar). */
    public static double closePos(Series s, int i) {
        double r = s.high[i] - s.low[i];
        return r > 0 ? (s.close[i] - s.low[i]) / r : 0.5;
    }

    /** Body as a share of the range: near 1 for a trend bar, near 0 for a doji. */
    public static double bodyFrac(Series s, int i) {
        double r = s.high[i] - s.low[i];
        return r > 0 ? Math.abs(s.close[i] - s.open[i]) / r : 0;
    }

    /**
     * Slack for comparing closePos with a threshold. A close exactly on the threshold (say 40% of
     * a 0.30 range) computes as a hair above or below it depending on the prices, which would make
     * longs and shorts treat the same mirrored bar differently.
     */
    public static final double EPS = 1e-9;

    /** Bull reversal or signal bar: closes above its open and in the upper part of its range. */
    public static boolean bullSignalBar(Series s, int i, double minClosePos) {
        return s.close[i] > s.open[i] && closePos(s, i) >= minClosePos - EPS;
    }

    /** Bear reversal or signal bar: closes below its open and in the lower part of its range. */
    public static boolean bearSignalBar(Series s, int i, double maxClosePos) {
        return s.close[i] < s.open[i] && closePos(s, i) <= maxClosePos + EPS;
    }

    public static boolean insideBar(Series s, int i) {
        return i > 0 && s.high[i] <= s.high[i - 1] && s.low[i] >= s.low[i - 1];
    }

    public static boolean outsideBar(Series s, int i) {
        return i > 0 && s.high[i] > s.high[i - 1] && s.low[i] < s.low[i - 1];
    }

    /**
     * Bull pullback count ("High 1", "High 2", ...). During a pullback from a recent high, each
     * time a bar trades above the prior bar's high completes one more count; the next count needs
     * a new leg down first (a lower high, and for High 2 onwards a low below the bar that made
     * the previous count). A bar reaching the highest high of the previous `window` bars ends the
     * pullback and resets the count, so counting always refers to the current pullback.
     *
     * Element i is the count that a move above bar i's high on the next bar would complete
     * (2 means "a buy stop above this bar would be a High 2 entry"), or 0 if none is set up.
     */
    public static int[] pendingHighCount(Series s, int window) {
        int n = s.size();
        int[] out = new int[n];
        if (n == 0) return out;
        double legLow = s.low[0];
        int count = 0;
        boolean armed = false;
        for (int i = 1; i < n; i++) {
            double recentHigh = Double.NEGATIVE_INFINITY;
            for (int j = Math.max(0, i - window); j < i; j++) recentHigh = Math.max(recentHigh, s.high[j]);
            if (s.high[i] >= recentHigh) {
                count = 0;
                armed = false;
            } else if (armed && s.high[i] > s.high[i - 1]) {
                count++;
                armed = false;
                legLow = s.low[i];
            } else if (s.high[i] < s.high[i - 1] && (count == 0 || s.low[i] < legLow)) {
                armed = true;
            }
            out[i] = armed ? count + 1 : 0;
        }
        return out;
    }

    /** Bear pullback count ("Low 1", "Low 2", ...): the mirror image of {@link #pendingHighCount}. */
    public static int[] pendingLowCount(Series s, int window) {
        int n = s.size();
        int[] out = new int[n];
        if (n == 0) return out;
        double legHigh = s.high[0];
        int count = 0;
        boolean armed = false;
        for (int i = 1; i < n; i++) {
            double recentLow = Double.POSITIVE_INFINITY;
            for (int j = Math.max(0, i - window); j < i; j++) recentLow = Math.min(recentLow, s.low[j]);
            if (s.low[i] <= recentLow) {
                count = 0;
                armed = false;
            } else if (armed && s.low[i] < s.low[i - 1]) {
                count++;
                armed = false;
                legHigh = s.high[i];
            } else if (s.low[i] > s.low[i - 1] && (count == 0 || s.high[i] > legHigh)) {
                armed = true;
            }
            out[i] = armed ? count + 1 : 0;
        }
        return out;
    }

    /**
     * Swing highs: bar p is higher than the k bars before it and at least as high as the k bars
     * after it. A swing high is only known k bars later, so at bar i use only p <= i - k.
     */
    public static boolean[] swingHighs(Series s, int k) {
        int n = s.size();
        boolean[] out = new boolean[n];
        for (int p = k; p + k < n; p++) {
            boolean ok = true;
            for (int j = p - k; j < p && ok; j++) ok = s.high[p] > s.high[j];
            for (int j = p + 1; j <= p + k && ok; j++) ok = s.high[p] >= s.high[j];
            out[p] = ok;
        }
        return out;
    }

    /** Swing lows, the mirror image of {@link #swingHighs}. At bar i use only p <= i - k. */
    public static boolean[] swingLows(Series s, int k) {
        int n = s.size();
        boolean[] out = new boolean[n];
        for (int p = k; p + k < n; p++) {
            boolean ok = true;
            for (int j = p - k; j < p && ok; j++) ok = s.low[p] < s.low[j];
            for (int j = p + 1; j <= p + k && ok; j++) ok = s.low[p] <= s.low[j];
            out[p] = ok;
        }
        return out;
    }
}
