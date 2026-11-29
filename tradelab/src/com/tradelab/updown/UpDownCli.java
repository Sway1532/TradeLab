package com.tradelab.updown;

import com.tradelab.Args;
import com.tradelab.optimize.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Command-line handling for the binary up/down commands. */
public final class UpDownCli {
    private record Data(TickTape tape, QuoteSource quotes, boolean synthetic) {}

    private UpDownCli() {}

    public static void run(String cmd, Args a) throws Exception {
        Data d = data(a);
        switch (cmd) {
            case "updown-fit" -> fit(a, d);
            case "updown-calibrate" -> calibrate(a, d);
            case "updown-backtest" -> backtest(a, d, false);
            case "updown-paper" -> backtest(a, d, true);
            case "updown-optimize" -> optimize(a, d);
            default -> throw new IllegalArgumentException("Unknown command " + cmd);
        }
    }

    // ---- commands ----

    private static void fit(Args a, Data d) throws Exception {
        long[] w = windows(a, d.tape, a.getDouble("fit-share", 1.0));
        HarModel m = HarModel.fit(d.tape, w[0], w[1], a.getLong("fit-sample-sec", 15) * 1000, gapMs(a));
        System.out.println("fit window " + Times.iso(w[0]) + " to " + Times.iso(w[1]));
        printModel(m);
        String out = a.get("model-out", null);
        if (out != null) {
            m.save(Path.of(out));
            System.out.println("model written to " + out + " (load it with --model)");
        }
    }

    /**
     * Scores probabilities against what actually happened, without trading. Needs only the
     * underlying ticks. Compares the HAR + Student-t model with a naive baseline (normal
     * distribution, volatility from the last hour) and, when quotes are available, with the
     * market's own prices.
     */
    private static void calibrate(Args a, Data d) throws Exception {
        UpDownConfig cfg = config(a, Map.of());
        Model mt = model(a, d.tape);
        RollingRV rv = new RollingRV(3_600_000, cfg.gapResetMs());
        List<double[]> pts = new ArrayList<>(), marketPts = new ArrayList<>();
        long curStart = Long.MIN_VALUE, lastTime = Long.MIN_VALUE, lastDecision = Long.MIN_VALUE;
        double k = Double.NaN, last = Double.NaN;
        boolean ok = false;
        SettleAverager settleValue = new SettleAverager(cfg.settleAvgSec());
        TickTape t = d.tape;
        for (int i = t.firstIndexAtOrAfter(mt.testFrom - 3_660_000); i < t.size(); i++) {
            long ti = t.time[i];
            if (curStart != Long.MIN_VALUE && ti > curStart + cfg.marketMs()) {
                double close = settleValue.value(curStart + cfg.marketMs());
                double o = close > k || (close == k && cfg.tieUp()) ? 1 : 0;
                for (double[] p : marketPts) pts.add(new double[]{p[0], p[1], p[2], o});
                marketPts.clear();
            }
            long start = cfg.marketStart(ti);
            if (start != curStart) {
                curStart = start;
                lastDecision = Long.MIN_VALUE;
                double vk = d.quotes == null ? Double.NaN : d.quotes.strike(start);
                k = Double.isNaN(vk) ? settleValue.value(start) : vk;
                ok = start >= mt.testFrom && cfg.inSession(start) && (!Double.isNaN(vk) || (lastTime != Long.MIN_VALUE && start - lastTime <= 5000));
            }
            rv.add(ti, t.price[i]);
            settleValue.add(ti, t.price[i]);
            lastTime = ti;
            last = t.price[i];
            if (!ok || !rv.warm(ti) || (lastDecision != Long.MIN_VALUE && ti - lastDecision < cfg.stepMs())) continue;
            double tau = (curStart + cfg.marketMs() - ti) / 1000.0;
            if (tau < cfg.minTauSec() || tau > cfg.maxTauSec()) continue;
            lastDecision = ti;
            double rv1 = rv.rv(ti, HarModel.W1), rv5 = rv.rv(ti, HarModel.W5), rv15 = rv.rv(ti, HarModel.W15);
            if (!HarModel.usable(rv1, rv5, rv15)) continue;
            double tauEff = cfg.effectiveTau(tau);
            double v = mt.model.variance(rv1, rv5, rv15, tauEff);
            double pModel = UpDownPricer.pUp(last, k, v, mt.model.nu, cfg.driftPerSec() * tauEff);
            double vBase = rv.rv(ti, 3_600_000) / 3600 * tauEff;
            double pBase = StudentT.normalCdf((Math.log(last / k) - 0.5 * vBase) / Math.sqrt(vBase));
            double pMkt = Double.NaN;
            Quote q = d.quotes == null ? null : d.quotes.at(curStart, ti);
            if (q != null) pMkt = (q.upAsk() + (1 - q.downAsk())) / 2;
            marketPts.add(new double[]{pModel, pBase, pMkt});
        }
        if (pts.isEmpty()) throw new IllegalArgumentException("No decision points in the test window");
        // Compare like with like: when market prices exist, score every forecaster on the same points.
        boolean hasMarket = pts.stream().anyMatch(p -> !Double.isNaN(p[2]));
        if (hasMarket) {
            int all = pts.size();
            pts.removeIf(p -> Double.isNaN(p[2]));
            if (pts.size() < all) System.out.printf("%d of %d forecasts had a market quote; scoring only those%n", pts.size(), all);
        }

        System.out.printf("scored %d probability forecasts on the test window (%s onward), tau %.0f-%.0fs%n", pts.size(),
                Times.iso(mt.testFrom), cfg.minTauSec(), cfg.maxTauSec());
        System.out.println("lower is better.                       Brier      log loss");
        score("HAR + Student-t model", pts, 0);
        score("baseline: normal, last-hour vol", pts, 1);
        if (hasMarket) score("market mid price", pts, 2);
        System.out.printf("  %-34s %.5f   %.5f%n", "coin flip (always 0.50)", 0.25, Math.log(2));
        System.out.println("reliability of the model (forecasts grouped by probability; observed should match forecast):");
        System.out.println("   forecast   count   mean forecast   observed Up rate");
        for (int b = 0; b < 10; b++) {
            double lo = b / 10.0, hi = (b + 1) / 10.0, sum = 0, obs = 0;
            int n = 0;
            for (double[] p : pts)
                if (p[0] >= lo && (p[0] < hi || b == 9)) { n++; sum += p[0]; obs += p[3]; }
            if (n > 0) System.out.printf("   %.1f-%.1f   %6d   %13.3f   %16.3f%n", lo, hi, n, sum / n, obs / n);
        }
        System.out.println("Forecasts within one market are correlated, so treat small differences as noise.");
    }

    private static void backtest(Args a, Data d, boolean paper) throws Exception {
        if (d.quotes == null) throw new IllegalArgumentException(noQuotes());
        UpDownConfig cfg = config(a, Map.of());
        Model mt = model(a, d.tape);
        Consumer<String> log = paper || a.has("verbose") ? System.out::println : s -> {};
        UpDownResult r = replay(d, mt.model, cfg, mt.testFrom, d.tape.time[d.tape.size() - 1], log, a.getLong("delay-ms", 0));
        System.out.println("traded window " + Times.iso(mt.testFrom) + " to " + Times.iso(d.tape.time[d.tape.size() - 1]));
        System.out.print(r.report());
        String out = a.get("trades-out", null);
        if (out != null) {
            r.writeCsv(Path.of(out));
            System.out.println("trades written to " + out);
        }
    }

    /**
     * Three windows: fit the HAR model on the first, choose entry rules on the second, then report
     * those rules on the third, which neither step has seen.
     */
    private static void optimize(Args a, Data d) throws Exception {
        if (d.quotes == null) throw new IllegalArgumentException(noQuotes());
        TickTape t = d.tape;
        long t0 = t.time[0], t1 = t.time[t.size() - 1], span = t1 - t0;
        long fitEnd = t0 + (long) (span * a.getDouble("fit-share", 0.4));
        long tuneEnd = fitEnd + (long) (span * a.getDouble("tune-share", 0.3));
        HarModel model = HarModel.fit(t, t0, fitEnd, a.getLong("fit-sample-sec", 15) * 1000, gapMs(a));
        double mSec = a.getInt("market-minutes", 15) * 60.0, unit = mSec / 30;
        double minTauLo = Math.max(1, Math.ceil(a.getDouble("settle-avg-sec", 0) / unit)) * unit;
        ParamSpace space = new ParamSpace(new Param("min-edge", 0.01, 0.08, 0.01), new Param("min-tau", minTauLo, 8 * unit, unit),
                new Param("max-tau", mSec / 3, mSec, mSec / 6));
        String objective = a.get("objective", "pnl");
        Evaluator ev = params -> {
            try {
                UpDownResult r = replay(d, model, config(a, params), fitEnd, tuneEnd, s -> {}, 0);
                double score = r.trades.size() < 30 ? Objective.REJECTED : objective.equals("tstat") ? r.tStat : r.pnl;
                return new Scored(params, score, r);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        long started = System.currentTimeMillis();
        Scored best;
        if (a.get("method", "brute").equals("anneal")) {
            SimulatedAnnealingOptimizer.Outcome o = SimulatedAnnealingOptimizer.run(space, ev, a.getInt("iterations", 150), a.getLong("seed", 1));
            System.out.printf("simulated annealing: %d of %d combinations backtested%n", o.evaluations(), space.size());
            best = o.best();
        } else {
            List<Scored> top = BruteForceOptimizer.run(space, ev, a.getInt("top", 5));
            System.out.printf("brute force: %d combinations%n", space.size());
            for (Scored s : top) System.out.printf("  %-52s %s%n", s.params(), s.result().summary());
            best = top.isEmpty() ? null : top.get(0);
        }
        System.out.printf("search took %d ms, objective %s, HAR fitted on %s to %s, rules tuned on %s to %s%n",
                System.currentTimeMillis() - started, objective, Times.iso(t0), Times.iso(fitEnd), Times.iso(fitEnd), Times.iso(tuneEnd));
        if (best == null || best.score() <= Objective.REJECTED) {
            System.out.println("no parameter set produced at least 30 trades on the tuning window");
            return;
        }
        UpDownResult hold = replay(d, model, config(a, best.params()), tuneEnd, t1, s -> {}, 0);
        System.out.println("chosen rules " + best.params());
        System.out.println("  tuning window   " + best.result().summary());
        System.out.println("  unseen window   " + hold.summary());
        System.out.println("Only the unseen window is an honest estimate. The tuning figure is flattered by the search.");
    }

    // ---- helpers ----

    private record Model(HarModel model, long testFrom) {}

    /** Loads --model (testing on all data), or fits on the first fit-share of the data and tests on the rest. */
    private static Model model(Args a, TickTape t) throws Exception {
        String file = a.get("model", null);
        if (file != null) return new Model(HarModel.load(Path.of(file)), t.time[0] + HarModel.W15);
        long[] w = windows(a, t, a.getDouble("fit-share", 0.5));
        HarModel m = HarModel.fit(t, w[0], w[1], a.getLong("fit-sample-sec", 15) * 1000, gapMs(a));
        System.out.printf("HAR fitted on %s to %s (nu = %s); testing after that%n", Times.iso(w[0]), Times.iso(w[1]), fmt(m.nu));
        return new Model(m, w[1]);
    }

    private static long[] windows(Args a, TickTape t, double share) {
        if (share <= 0 || share > 1) throw new IllegalArgumentException("--fit-share must be in (0, 1]");
        long t0 = t.time[0], t1 = t.time[t.size() - 1];
        return new long[]{t0, t0 + (long) ((t1 - t0) * share)};
    }

    private static UpDownResult replay(Data d, HarModel m, UpDownConfig cfg, long tradeFrom, long to, Consumer<String> log, long delayMs)
            throws InterruptedException {
        PaperVenue venue = new PaperVenue(d.quotes, cfg.fees(), cfg.latencyMs(), cfg.marketMs());
        UpDownEngine engine = new UpDownEngine(m, cfg, venue, tradeFrom, log);
        // Start 16 minutes early so the 15-minute volatility window is full when trading begins.
        return engine.run(PriceFeed.replay(d.tape, tradeFrom - 960_000, to, delayMs));
    }

    private static Data data(Args a) throws Exception {
        long marketMs = a.getInt("market-minutes", 15) * 60_000L;
        if (marketMs > 900_000L)
            System.out.println("[warning: the HAR model is fitted for horizons up to 15 minutes; longer markets extrapolate and are untested]");
        String ticks = a.get("ticks", null);
        if (ticks == null) {
            if (a.getDouble("settle-avg-sec", 0) > 0)
                throw new IllegalArgumentException("--settle-avg-sec needs real data: the synthetic market settles on the last price");
            System.out.println("[no --ticks given: using SYNTHETIC BTC ticks and a SYNTHETIC order book. Results say nothing about real markets.]");
            SyntheticMarket m = SyntheticMarket.generate(a.getInt("days", 14), a.getLong("data-seed", 42), marketMs,
                    a.getDouble("market-noise", 0.03), a.getDouble("spread", 0.01));
            return new Data(m.tape, m, true);
        }
        java.time.ZoneId zone = market(a).session().zone();
        TickTape tape = TickTape.load(Path.of(ticks), zone);
        String q = a.get("quotes", null);
        QuoteSource qs = q == null ? null : CsvQuotes.load(Path.of(q), a.getLong("quote-max-age-ms", 5000), zone);
        return new Data(tape, qs, false);
    }

    /** The underlying's market, for its trading hours and the time zone of timestamps that carry none. */
    private static com.tradelab.core.Instrument market(Args a) {
        try {
            return com.tradelab.Main.instrument(a);   // generic (24/7, UTC) unless --market, --timezone, --hours or --days say otherwise
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private static long gapMs(Args a) {
        return (long) (a.getDouble("gap-reset-sec", 300) * 1000);
    }

    private static UpDownConfig config(Args a, Map<String, Double> o) {
        String tie = a.get("tie", "up");
        if (!tie.equals("up") && !tie.equals("down")) throw new IllegalArgumentException("--tie must be up or down");
        double mSec = a.getInt("market-minutes", 15) * 60.0;
        double settleAvg = a.getDouble("settle-avg-sec", 0);
        UpDownConfig c = new UpDownConfig(
                (long) (mSec * 1000),
                (long) (get(a, o, "step-sec", 10) * 1000),
                get(a, o, "min-tau", Math.max(mSec / 15, settleAvg)), get(a, o, "max-tau", mSec * 2 / 3),
                get(a, o, "min-edge", 0.03),
                (int) get(a, o, "max-entries", 1), get(a, o, "contracts", 100), get(a, o, "kelly", 0),
                get(a, o, "max-contracts", 1000), get(a, o, "cash", 10_000), get(a, o, "fee-rate", 0.07),
                get(a, o, "fee-round", 0.01), settleAvg,
                get(a, o, "drift-per-sec", 0), tie.equals("up"), (long) get(a, o, "latency-ms", 500),
                market(a).session(), (long) (a.getDouble("market-offset-min", 0) * 60_000), gapMs(a));
        if (c.minTauSec() >= c.maxTauSec() || c.maxTauSec() > mSec)
            throw new IllegalArgumentException("Need min-tau < max-tau <= market length");
        if (c.minTauSec() < settleAvg)
            throw new IllegalArgumentException("min-tau must be at least settle-avg-sec: inside the averaging window the model does not apply");
        return c;
    }

    private static double get(Args a, Map<String, Double> overrides, String key, double def) {
        return overrides.containsKey(key) ? overrides.get(key) : a.getDouble(key, def);
    }

    private static void score(String label, List<double[]> pts, int col) {
        double brier = 0, ll = 0;
        int n = 0;
        for (double[] p : pts) {
            if (Double.isNaN(p[col])) continue;
            double f = Math.min(1 - 1e-6, Math.max(1e-6, p[col]));
            brier += (f - p[3]) * (f - p[3]);
            ll -= p[3] == 1 ? Math.log(f) : Math.log(1 - f);
            n++;
        }
        System.out.printf("  %-34s %.5f   %.5f%n", label, brier / n, ll / n);
    }

    private static void printModel(HarModel m) {
        double[] b = m.coefficients();
        HarModel.Diagnostics g = m.diag;
        System.out.printf("ln(rate) = %.4f %+.4f ln RV1 %+.4f ln RV5 %+.4f ln RV15 %+.4f ln tau%n", b[0], b[1], b[2], b[3], b[4]);
        System.out.printf("Student-t degrees of freedom nu = %s%n", fmt(m.nu));
        if (g == null) return;
        System.out.printf("%d samples, R^2 of the log-variance regression %.3f%n", g.samples(), g.r2());
        System.out.printf("log-likelihood per forecast: Student-t %.4f vs normal %.4f (higher is better)%n", g.logLikT(), g.logLikNormal());
        System.out.print("mean squared standardized return by horizon (near 1.00 means the variance forecast is right):\n  ");
        long[] h = {30, 60, 120, 180, 300, 450, 600, 900};
        for (int i = 0; i < h.length; i++) System.out.printf("%ds %.2f   ", h[i], g.meanZ2ByHorizon()[i]);
        System.out.println();
    }

    private static String noQuotes() {
        return "Trading needs historical contract prices: pass --quotes FILE (time,market_start,up_ask,down_ask[,up_size,down_size,strike]). "
                + "Without them, updown-calibrate still tests the model's probabilities against real outcomes.";
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }
}
