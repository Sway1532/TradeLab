package com.tradelab.updown;

/**
 * Streaming realized variance: the sum of squared log returns over trailing windows.
 * RV over window w at time now = sum of r_i^2 for ticks with time in (now - w, now].
 * Used both to fit the HAR model and in the trading engine, so features are computed the
 * same way in research and in live trading.
 *
 * A gap between ticks longer than gapResetMs (a market closed overnight, a data outage) starts
 * the windows afresh, so a jump across the gap is never counted as one huge return. The windows
 * then need their full length of new data before {@link #warm} is true again.
 */
public final class RollingRV {
    private final long maxWindowMs, gapResetMs;
    private long lastTime = Long.MIN_VALUE;
    private long[] t = new long[4096];
    private double[] cum = new double[4096];
    private int head, size;
    private double lastPrice = Double.NaN, total;
    private long firstTime = Long.MIN_VALUE;

    public RollingRV(long maxWindowMs) {
        this(maxWindowMs, Long.MAX_VALUE);
    }

    public RollingRV(long maxWindowMs, long gapResetMs) {
        this.maxWindowMs = maxWindowMs;
        this.gapResetMs = gapResetMs;
    }

    public void add(long time, double price) {
        if (lastTime != Long.MIN_VALUE && time - lastTime > gapResetMs) {
            size = 0;
            head = 0;
            lastPrice = Double.NaN;
        }
        lastTime = time;
        if (Double.isNaN(lastPrice)) firstTime = time;
        else {
            double r = Math.log(price / lastPrice);
            total += r * r;
        }
        lastPrice = price;
        if (size == t.length) grow();
        int k = (head + size) % t.length;
        t[k] = time;
        cum[k] = total;
        size++;
        // Keep exactly one entry at or before (time - maxWindow) as the window's base.
        while (size >= 2 && timeAt(1) <= time - maxWindowMs) {
            head = (head + 1) % t.length;
            size--;
        }
    }

    /** True once the full longest window is covered by data. */
    public boolean warm(long now) {
        return firstTime != Long.MIN_VALUE && firstTime <= now - maxWindowMs;
    }

    /** Realized variance over (now - windowMs, now]. Call with now >= the last added tick time. */
    public double rv(long now, long windowMs) {
        if (size == 0) return 0;
        long cutoff = now - windowMs;
        int lo = 0, hi = size - 1, base = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (timeAt(mid) <= cutoff) { base = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return total - cumAt(base < 0 ? 0 : base);
    }

    private long timeAt(int i) { return t[(head + i) % t.length]; }
    private double cumAt(int i) { return cum[(head + i) % cum.length]; }

    private void grow() {
        long[] nt = new long[t.length * 2];
        double[] nc = new double[t.length * 2];
        for (int i = 0; i < size; i++) {
            nt[i] = timeAt(i);
            nc[i] = cumAt(i);
        }
        t = nt;
        cum = nc;
        head = 0;
    }
}
