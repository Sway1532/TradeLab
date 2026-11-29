package com.tradelab.updown;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * HAR volatility model for the remaining life of a market, plus the Student-t tail parameter.
 *
 *   ln(rate) = b0 + b1 ln(RV1/60s) + b5 ln(RV5/300s) + b15 ln(RV15/900s) + b_tau ln(tau)
 *   v_tau    = rate * tau * smear(tau)
 *
 * RV1, RV5, RV15 are realized variances over the last 1, 5 and 15 minutes. They are turned into
 * per-second rates so the coefficients mean the same thing whatever tau is. The ln(tau) term is
 * an addition to the textbook HAR form: it lets short horizons track recent volatility more
 * closely than long ones, which revert toward the average. Its fitted value can be near zero.
 *
 * Exponentiating a log-regression underestimates the mean, so each fitted horizon gets a
 * smearing factor (mean of exp(residual)) that makes v_tau an unbiased variance forecast.
 *
 * nu is chosen by maximum likelihood on the standardized future returns r / sqrt(v_tau).
 */
public final class HarModel {
    public static final long W1 = 60_000, W5 = 300_000, W15 = 900_000;
    private static final double RATE_FLOOR = 1e-14;
    private static final long[] FIT_HORIZONS_SEC = {30, 60, 120, 180, 300, 450, 600, 900};
    private static final double[] NU_GRID = {2.2, 2.5, 3, 3.5, 4, 4.5, 5, 6, 7, 8, 10, 12, 15, 20, 30, 50, 100};

    /** Fit statistics, present only on a freshly fitted model. */
    public record Diagnostics(int samples, double r2, double[] meanZ2ByHorizon, double logLikT, double logLikNormal) {}

    final double[] beta;
    final double[] horizonSec;
    final double[] smear;
    public final double nu;
    public final Diagnostics diag;

    HarModel(double[] beta, double[] horizonSec, double[] smear, double nu, Diagnostics diag) {
        this.beta = beta;
        this.horizonSec = horizonSec;
        this.smear = smear;
        this.nu = nu;
        this.diag = diag;
    }

    /** Forecast variance of the log return over the next tauSec seconds. */
    public double variance(double rv1, double rv5, double rv15, double tauSec) {
        double[] x = features(rv1, rv5, rv15, tauSec);
        double lr = 0;
        for (int k = 0; k < x.length; k++) lr += beta[k] * x[k];
        return Math.exp(lr) * smearAt(tauSec) * tauSec;
    }

    /** False when any window shows no price movement at all (stale or missing ticks); do not forecast then. */
    public static boolean usable(double rv1, double rv5, double rv15) {
        return rv1 > 0 && rv5 > 0 && rv15 > 0;
    }

    static double[] features(double rv1, double rv5, double rv15, double tauSec) {
        return new double[]{1,
                Math.log(Math.max(rv1 / 60, RATE_FLOOR)),
                Math.log(Math.max(rv5 / 300, RATE_FLOOR)),
                Math.log(Math.max(rv15 / 900, RATE_FLOOR)),
                Math.log(tauSec)};
    }

    private double smearAt(double tau) {
        double lt = Math.log(tau);
        if (lt <= Math.log(horizonSec[0])) return smear[0];
        for (int k = 1; k < horizonSec.length; k++) {
            double l0 = Math.log(horizonSec[k - 1]), l1 = Math.log(horizonSec[k]);
            if (lt <= l1) return smear[k - 1] + (smear[k] - smear[k - 1]) * (lt - l0) / (l1 - l0);
        }
        return smear[smear.length - 1];
    }

    public double[] coefficients() { return beta.clone(); }

    /**
     * Fits on ticks in [from, to). Every sampleEveryMs a sample is taken: features from the
     * trailing windows, target from realized variance over the next horizon (cycling through
     * 30 s to 15 min). Samples whose horizon runs past {@code to} are dropped, so nothing from
     * after the fit window is used.
     */
    public static HarModel fit(TickTape tape, long from, long to, long sampleEveryMs) {
        return fit(tape, from, to, sampleEveryMs, Long.MAX_VALUE);
    }

    /** As above; a gap longer than gapResetMs restarts the windows, and no target window may span a gap. */
    public static HarModel fit(TickTape tape, long from, long to, long sampleEveryMs, long gapResetMs) {
        int n = tape.size();
        double[] cum = new double[n];
        int[] gaps = new int[n];
        for (int i = 1; i < n; i++) {
            boolean gap = tape.time[i] - tape.time[i - 1] > gapResetMs;
            double r = gap ? 0 : Math.log(tape.price[i] / tape.price[i - 1]);
            cum[i] = cum[i - 1] + r * r;
            gaps[i] = gaps[i - 1] + (gap ? 1 : 0);
        }
        RollingRV rv = new RollingRV(W15, gapResetMs);
        List<double[]> rows = new ArrayList<>();
        List<Double> ys = new ArrayList<>(), rFut = new ArrayList<>();
        List<Integer> hIdx = new ArrayList<>();
        long next = from;
        int k = 0;
        for (int i = tape.firstIndexAtOrAfter(from); i < n && tape.time[i] < to; i++) {
            long t = tape.time[i];
            rv.add(t, tape.price[i]);
            if (t < next) continue;
            next = t + sampleEveryMs;
            if (!rv.warm(t)) continue;
            int hi = k++ % FIT_HORIZONS_SEC.length;
            long h = FIT_HORIZONS_SEC[hi];
            long end = t + h * 1000;
            if (end >= to) continue;
            int j = tape.indexAtOrBefore(end);
            if (gaps[j] != gaps[i]) continue;
            double fut = cum[j] - cum[i];
            double a = rv.rv(t, W1), b = rv.rv(t, W5), c = rv.rv(t, W15);
            if (fut <= 0 || a <= 0 || b <= 0 || c <= 0) continue;
            rows.add(features(a, b, c, h));
            ys.add(Math.log(fut / h));
            hIdx.add(hi);
            rFut.add(Math.log(tape.price[j] / tape.price[i]));
        }
        int m = rows.size();
        if (m < 200)
            throw new IllegalArgumentException("Only " + m + " usable fit samples. The fit window needs at least about a day of ticks.");

        int p = 5;
        double[][] xtx = new double[p][p];
        double[] xty = new double[p];
        double yMean = 0;
        for (int s = 0; s < m; s++) {
            double[] x = rows.get(s);
            for (int u = 0; u < p; u++) {
                xty[u] += x[u] * ys.get(s);
                for (int v = 0; v < p; v++) xtx[u][v] += x[u] * x[v];
            }
            yMean += ys.get(s) / m;
        }
        double[] beta = solve(xtx, xty);

        int H = FIT_HORIZONS_SEC.length;
        double[] smearSum = new double[H];
        int[] cnt = new int[H];
        double[] lin = new double[m];
        double ssr = 0, sst = 0;
        for (int s = 0; s < m; s++) {
            double[] x = rows.get(s);
            double f = 0;
            for (int u = 0; u < p; u++) f += beta[u] * x[u];
            lin[s] = f;
            double e = ys.get(s) - f;
            ssr += e * e;
            sst += (ys.get(s) - yMean) * (ys.get(s) - yMean);
            smearSum[hIdx.get(s)] += Math.exp(e);
            cnt[hIdx.get(s)]++;
        }
        double[] smear = new double[H];
        double[] hs = new double[H];
        for (int u = 0; u < H; u++) {
            smear[u] = cnt[u] > 0 ? smearSum[u] / cnt[u] : 1;
            hs[u] = FIT_HORIZONS_SEC[u];
        }

        double[] z = new double[m];
        double[] z2Sum = new double[H];
        for (int s = 0; s < m; s++) {
            int hi = hIdx.get(s);
            double v = Math.exp(lin[s]) * smear[hi] * hs[hi];
            z[s] = rFut.get(s) / Math.sqrt(v);
            z2Sum[hi] += z[s] * z[s];
        }
        double[] meanZ2 = new double[H];
        for (int u = 0; u < H; u++) meanZ2[u] = cnt[u] > 0 ? z2Sum[u] / cnt[u] : Double.NaN;

        double bestNu = NU_GRID[0], bestLl = Double.NEGATIVE_INFINITY;
        for (double nu : NU_GRID) {
            double ll = 0;
            for (double zi : z) ll += StudentT.logPdfUnitVariance(zi, nu);
            ll /= m;
            if (ll > bestLl) { bestLl = ll; bestNu = nu; }
        }
        double llN = 0;
        for (double zi : z) llN += -0.5 * Math.log(2 * Math.PI) - zi * zi / 2;
        llN /= m;

        return new HarModel(beta, hs, smear, bestNu, new Diagnostics(m, 1 - ssr / sst, meanZ2, bestLl, llN));
    }

    /** Gaussian elimination with partial pivoting. */
    private static double[] solve(double[][] a, double[] b) {
        int n = b.length;
        double[][] m = new double[n][];
        for (int i = 0; i < n; i++) {
            m[i] = Arrays.copyOf(a[i], n + 1);
            m[i][n] = b[i];
        }
        for (int c = 0; c < n; c++) {
            int piv = c;
            for (int r = c + 1; r < n; r++) if (Math.abs(m[r][c]) > Math.abs(m[piv][c])) piv = r;
            double[] tmp = m[c]; m[c] = m[piv]; m[piv] = tmp;
            if (Math.abs(m[c][c]) < 1e-14) throw new IllegalArgumentException("HAR regression is singular (features do not vary)");
            for (int r = 0; r < n; r++) {
                if (r == c) continue;
                double f = m[r][c] / m[c][c];
                for (int k = c; k <= n; k++) m[r][k] -= f * m[c][k];
            }
        }
        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = m[i][n] / m[i][i];
        return x;
    }

    public void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("beta", join(beta));
        p.setProperty("horizons_sec", join(horizonSec));
        p.setProperty("smear", join(smear));
        p.setProperty("nu", Double.toString(nu));
        try (Writer w = Files.newBufferedWriter(file)) {
            p.store(w, "TradeLab HAR volatility model: ln(rate) = b0 + b1 lnRV1 + b5 lnRV5 + b15 lnRV15 + btau ln(tau)");
        }
    }

    public static HarModel load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        }
        return new HarModel(split(p, "beta"), split(p, "horizons_sec"), split(p, "smear"),
                Double.parseDouble(p.getProperty("nu")), null);
    }

    private static String join(double[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) sb.append(i > 0 ? "," : "").append(a[i]);
        return sb.toString();
    }

    private static double[] split(Properties p, String key) throws IOException {
        String v = p.getProperty(key);
        if (v == null) throw new IOException("Model file is missing '" + key + "'");
        return Arrays.stream(v.split(",")).mapToDouble(Double::parseDouble).toArray();
    }
}
