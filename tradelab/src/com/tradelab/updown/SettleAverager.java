package com.tradelab.updown;

/**
 * The value a venue reads off the underlying at a market's open or close. With windowSec 0 it is
 * the last price at or before that moment. With windowSec N it is the simple average of the
 * prices in the N seconds up to that moment, which is how some venues (for example Kalshi's
 * 15-minute crypto markets, N = 60) set both the reference level and the settlement value.
 */
final class SettleAverager {
    private final long windowMs;
    private long[] t = new long[256];
    private double[] p = new double[256];
    private int head, size;
    private double last = Double.NaN;

    SettleAverager(double windowSec) {
        this.windowMs = Math.round(windowSec * 1000);
    }

    void add(long time, double price) {
        last = price;
        if (windowMs == 0) return;
        if (size == t.length) grow();
        int k = (head + size) % t.length;
        t[k] = time;
        p[k] = price;
        size++;
        while (size > 1 && t[head] <= time - windowMs - 5_000) {
            head = (head + 1) % t.length;
            size--;
        }
    }

    /** Value at {@code end}, which must be at or after the last added tick. */
    double value(long end) {
        if (windowMs == 0) return last;
        double sum = 0;
        int n = 0;
        for (int i = 0; i < size; i++) {
            int k = (head + i) % t.length;
            if (t[k] > end - windowMs && t[k] <= end) {
                sum += p[k];
                n++;
            }
        }
        return n == 0 ? last : sum / n;
    }

    private void grow() {
        long[] nt = new long[t.length * 2];
        double[] np = new double[t.length * 2];
        for (int i = 0; i < size; i++) {
            nt[i] = t[(head + i) % t.length];
            np[i] = p[(head + i) % t.length];
        }
        t = nt;
        p = np;
        head = 0;
    }
}
