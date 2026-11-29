package com.tradelab.updown;

import java.time.Instant;
import java.util.Random;
import java.util.SplittableRandom;

/**
 * Fake BTC ticks plus a fake "Up or Down" order book, so the whole pipeline runs without data.
 *
 * Ticks: one per second. Volatility is stochastic with a fast component (about 2-minute memory)
 * and a slow one (about 1-hour memory), and returns have fat tails (Student-t, 5 degrees of
 * freedom). That gives the HAR model real structure to find.
 *
 * Quotes: the simulated market is deliberately hard to beat. It knows the hidden volatility
 * state and prices each contract from the exact expected variance over the remaining time.
 * Its prices then carry a random mispricing (market-noise, held for 20 s at a time) and a
 * half-spread on each side, rounded to the cent. Any profit a strategy shows here can only
 * come from picking off that noise after paying spread and fees. Nothing here describes how
 * real markets behave.
 */
public final class SyntheticMarket implements QuoteSource {
    private static final double SBAR = 6.5e-5;               // per-second volatility scale (about 55%/yr overall)
    private static final double PHI_A = Math.exp(-1 / 120.0), VAR_A = 0.25;
    private static final double PHI_B = Math.exp(-1 / 3600.0), VAR_B = 0.16;
    private static final long NOISE_HOLD_MS = 20_000;

    public final TickTape tape;
    private final double[] a, b;
    private final long t0, marketMs, seed;
    private final double noiseSd, halfSpread, depth;

    private SyntheticMarket(TickTape tape, double[] a, double[] b, long marketMs, long seed, double noiseSd, double halfSpread) {
        this.tape = tape;
        this.a = a;
        this.b = b;
        this.t0 = tape.time[0];
        this.marketMs = marketMs;
        this.seed = seed;
        this.noiseSd = noiseSd;
        this.halfSpread = halfSpread;
        this.depth = 1000;
    }

    public static SyntheticMarket generate(int days, long seed, long marketMs, double noiseSd, double halfSpread) {
        int n = days * 86_400 + 1;
        long start = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
        Random r = new Random(seed);
        long[] t = new long[n];
        double[] p = new double[n], aa = new double[n], bb = new double[n];
        double sa = Math.sqrt(VAR_A * (1 - PHI_A * PHI_A)), sb = Math.sqrt(VAR_B * (1 - PHI_B * PHI_B));
        double av = r.nextGaussian() * Math.sqrt(VAR_A), bv = r.nextGaussian() * Math.sqrt(VAR_B);
        double px = 90_000;
        for (int i = 0; i < n; i++) {
            t[i] = start + i * 1000L;
            p[i] = Math.round(px * 100) / 100.0;
            aa[i] = av;
            bb[i] = bv;
            double chi = 0;
            for (int k = 0; k < 5; k++) { double g = r.nextGaussian(); chi += g * g; }
            double eps = r.nextGaussian() / Math.sqrt(chi / 5) / Math.sqrt(5.0 / 3);
            px *= Math.exp(SBAR * Math.exp(av + bv) * eps);
            av = PHI_A * av + sa * r.nextGaussian();
            bv = PHI_B * bv + sb * r.nextGaussian();
        }
        return new SyntheticMarket(new TickTape(t, p), aa, bb, marketMs, seed, noiseSd, halfSpread);
    }

    /** Exact expected integrated variance over the next tau seconds given the hidden state at tick i. */
    double forwardVariance(int i, double tauSec) {
        double sum = 0;
        double step = 10;
        for (double s0 = 0; s0 < tauSec; s0 += step) {
            double len = Math.min(step, tauSec - s0);
            double s = s0 + len / 2;
            double fa = Math.pow(PHI_A, s), fb = Math.pow(PHI_B, s);
            double mean = a[i] * fa + b[i] * fb;
            double var = VAR_A * (1 - fa * fa) + VAR_B * (1 - fb * fb);
            sum += SBAR * SBAR * Math.exp(2 * mean + 2 * var) * len;
        }
        return sum;
    }

    @Override public Quote at(long marketStart, long t) {
        int i = (int) ((t - t0) / 1000), i0 = (int) ((marketStart - t0) / 1000);
        if (i < 0 || i0 < 0 || i >= tape.size()) return null;
        double tau = (marketStart + marketMs - t) / 1000.0;
        if (tau <= 0) return null;
        double v = forwardVariance(i, tau);
        double fair = StudentT.normalCdf((Math.log(tape.price[i] / tape.price[i0]) - 0.5 * v) / Math.sqrt(v));
        long bucket = (t - marketStart) / NOISE_HOLD_MS;
        double noise = noiseSd == 0 ? 0 : new SplittableRandom(marketStart * 1_000_003L + bucket * 7919L + seed).nextGaussian() * noiseSd;
        double up = fair + noise;
        return new Quote(t, cents(up + halfSpread), cents(1 - up + halfSpread), depth, depth);
    }

    private static double cents(double x) {
        return Math.min(0.99, Math.max(0.01, Math.round(x * 100) / 100.0));
    }
}
