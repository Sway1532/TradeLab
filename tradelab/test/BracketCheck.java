import com.tradelab.core.*;
import com.tradelab.indicators.PriceAction;
import com.tradelab.strategy.Bracket;
import com.tradelab.strategy.OrderStrategy;

import java.util.*;

/**
 * Hand-built bars with known answers for every fill rule of the order engine, and for the
 * High/Low pullback count. No costs, tick 1, so every number can be checked by hand.
 * Run after building:  javac -cp build -d /tmp/bc test/BracketCheck.java && java -cp build:/tmp/bc BracketCheck
 */
public class BracketCheck {
    static int fails;

    static void check(String what, double got, double want) {
        boolean ok = Math.abs(got - want) < 1e-6;
        if (!ok) fails++;
        System.out.printf("%-62s got %10.2f want %10.2f %s%n", what, got, want, ok ? "ok" : "FAIL");
    }

    /** Emits one bracket after bar `at`. */
    static OrderStrategy once(int at, Bracket b) {
        return new OrderStrategy() {
            public String name() { return "test"; }
            public void init(Series s) {}
            public int warmup() { return 0; }
            public Bracket signal(int i) { return i == at ? b : null; }
        };
    }

    /** Bars as {open, high, low, close}; one per day. */
    static Series bars(double[]... ohlc) {
        List<Bar> out = new ArrayList<>();
        for (int i = 0; i < ohlc.length; i++)
            out.add(new Bar("d" + i, 86_400_000L * i, ohlc[i][0], ohlc[i][1], ohlc[i][2], ohlc[i][3], 0));
        return new Series(out);
    }

    static double[] b(double o, double h, double l, double c) { return new double[]{o, h, l, c}; }

    static Result run(Series s, OrderStrategy st, boolean worst) throws Exception {
        Instrument ins = Instrument.resolve("generic", Map.of("commission-pct", "0", "slippage", "0", "tick-size", "1", "lot-size", "1"));
        BacktestConfig cfg = new BacktestConfig(100_000, 1.0, true, 252, ins, false, 0.01, 0, worst, 1);
        return Backtester.run(s, st, cfg);
    }

    /** Cent ticks, no costs; with hours set, 5-minute bars and flat-at-close. */
    static Result runCents(Series s, OrderStrategy st, boolean flatAtClose) throws Exception {
        Map<String, String> o = new HashMap<>(Map.of("commission-pct", "0", "slippage", "0", "tick-size", "0.01", "lot-size", "1"));
        if (flatAtClose) o.putAll(Map.of("timezone", "UTC", "hours", "09:30-16:00", "days", "ALL"));
        BacktestConfig cfg = new BacktestConfig(100_000, 1.0, true, 252, Instrument.resolve("generic", o), flatAtClose, 0.01, 0, true, 1);
        return Backtester.run(s, st, cfg);
    }

    /** 5-minute bars starting at hh:mm UTC on day 0. */
    static Series bars5m(int hh, int mm, double[]... ohlc) {
        List<Bar> out = new ArrayList<>();
        long t0 = (hh * 60L + mm) * 60_000L;
        for (int i = 0; i < ohlc.length; i++)
            out.add(new Bar("m" + i, t0 + 300_000L * i, ohlc[i][0], ohlc[i][1], ohlc[i][2], ohlc[i][3], 0));
        return new Series(out);
    }

    static double pnl(Result r) { return r.trades.stream().mapToDouble(Trade::pnl).sum(); }

    public static void main(String[] a) throws Exception {
        // Long: signal bar 0 high 100 low 90 -> buy stop 101, stop 89, risk 12/share -> 83 shares (1000 risk), target 1R = 113.
        Bracket longB = new Bracket(1, 100, 90, Double.NaN, 1.0, 1, "t");
        double[] sig = b(95, 100, 90, 98);

        Result r = run(bars(sig, b(100, 102, 99, 101), b(101, 114, 100, 112), b(112, 112, 112, 112)), once(0, longB), true);
        check("1. entry at 101, target 113 traded through: +83 x 12", pnl(r), 83 * 12);

        r = run(bars(sig, b(100, 102, 99, 101), b(101, 113, 100, 112), b(112, 112, 112, 112)), once(0, longB), true);
        check("2. target only touched (no fill); exit at last close 112", pnl(r), 83 * 11);

        r = run(bars(sig, b(100, 102, 99, 101), b(100, 115, 85, 110), b(110, 110, 110, 110)), once(0, longB), true);
        check("3. stop and target in one bar, worst case: stopped at 89", pnl(r), 83 * -12);

        r = run(bars(sig, b(100, 102, 99, 101), b(110, 115, 85, 90), b(90, 90, 90, 90)), once(0, longB), false);
        check("4. same, path mode, down bar (open-high-low): target first", pnl(r), 83 * 12);

        r = run(bars(sig, b(100, 102, 99, 101), b(100, 115, 85, 110), b(110, 110, 110, 110)), once(0, longB), false);
        check("5. same, path mode, up bar (open-low-high): stop first", pnl(r), 83 * -12);

        r = run(bars(sig, b(95, 105, 85, 100), b(100, 100, 100, 100)), once(0, longB), true);
        check("6. entered and stopped in the entry bar (worst case)", pnl(r), 83 * -12);

        r = run(bars(sig, b(100, 102, 99, 101), b(80, 85, 75, 80), b(80, 80, 80, 80)), once(0, longB), true);
        check("7. gap below the stop: filled at the open, 80", pnl(r), 83 * (80 - 101));

        r = run(bars(sig, b(105, 108, 104, 106), b(106, 106, 106, 106)), once(0, longB), true);
        check("8. gap above the entry stop: filled at the open, 105", r.trades.get(0).entryPrice(), 105);

        r = run(bars(sig, b(97, 100, 96, 99), b(99, 104, 98, 103), b(103, 103, 103, 103)), once(0, longB), true);
        check("9. not triggered on the next bar: cancelled, no trade", r.trades.size(), 0);

        // Short mirror: signal low 100 high 110 -> sell stop 99, stop 111, risk 12, target 87 (needs low <= 86).
        Bracket shortB = new Bracket(-1, 100, 110, Double.NaN, 1.0, 1, "t");
        r = run(bars(b(105, 110, 100, 102), b(100, 101, 98, 99), b(99, 100, 86, 88), b(88, 88, 88, 88)), once(0, shortB), true);
        check("10. short: entry 99, target 87 traded through: +83 x 12", pnl(r), 83 * 12);

        // Risk sizing: 1% of 100000 at 12 points of risk = 83 shares.
        check("11. size from risk: 1% of equity / 12 per share", r.trades.get(0).qty(), -83);

        // Pullback count. Highs: 100 101 102 (trend) 101 (lower high: H1 armed) 102.5? no - keep below 102:
        //   i: 0    1    2    3    4    5    6    7    8
        //   H: 100  101  102  101  101.5 100  99   100  103
        //   L: 99   100  101  100  100.5 98   97   98   101
        // bar 3: lower high -> armed for H1 (pending 1)
        // bar 4: high above bar 3 high -> H1 completes; legLow = 100.5; not armed (0)
        // bar 5: lower high and low 98 < 100.5 -> armed for H2 (pending 2)
        // bar 6: lower high, still armed (2)
        // bar 7: high above bar 6 -> H2 completes (0)
        // bar 8: new trend high -> reset (0)
        Series pc = bars(b(99, 100, 99, 100), b(100, 101, 100, 101), b(101, 102, 101, 102), b(101, 101, 100, 100),
                b(100.5, 101.5, 100.5, 101), b(100, 100, 98, 98), b(98, 99, 97, 98), b(98, 100, 98, 100), b(100, 103, 101, 103));
        int[] h = PriceAction.pendingHighCount(pc, 20);
        check("12. pending High count after bar 3 (H1 set up)", h[3], 1);
        check("13. after bar 4 (H1 done, no second leg yet)", h[4], 0);
        check("14. after bar 5 (second leg down: H2 set up)", h[5], 2);
        check("15. after bar 6 (still H2)", h[6], 2);
        check("16. after bar 7 (H2 done)", h[7], 0);
        check("17. after bar 8 (new high resets)", h[8], 0);
        // A decline with bounces completes many counts against the old high. A rally to a new
        // 20-bar high then starts a fresh trend, so the next pullback must count from High 1 again.
        List<double[]> d = new ArrayList<>();
        double p = 200;
        for (int i = 0; i < 30; i++) {           // down 3, up 1: every 4th bar trades above the prior high
            p += (i % 4 == 3) ? 1.5 : -3;
            d.add(b(p, p + 1, p - 1, p));
        }
        int[] before = PriceAction.pendingHighCount(bars(d.toArray(new double[0][])), 20);
        int countedInDecline = 0;
        for (int i = 1; i < before.length; i++) if (before[i] == 0 && before[i - 1] > 0) countedInDecline++;
        for (int i = 0; i < 6; i++) { p += 12; d.add(b(p, p + 1, p - 1, p)); }    // strong rally to a new 20-bar high
        p -= 3; d.add(b(p, p, p - 2, p - 1));                                      // first pullback bar: lower high
        int[] hd = PriceAction.pendingHighCount(bars(d.toArray(new double[0][])), 20);
        check("18. counts completed during the decline (setup works)", countedInDecline >= 3 ? 1 : 0, 1);
        check("19. first pullback after the new high is a High 1 again", hd[hd.length - 1], 1);

        // Target at the open: a touch is not a fill there either; one tick through fills at the open.
        r = run(bars(sig, b(100, 102, 99, 101), b(113, 113, 100, 112), b(112, 112, 112, 112)), once(0, longB), true);
        check("20. bar opens exactly at target 113 (touch): no fill, exit 112", pnl(r), 83 * 11);
        r = run(bars(sig, b(100, 102, 99, 101), b(115, 116, 110, 112), b(112, 112, 112, 112)), once(0, longB), true);
        check("21. bar opens through the target: filled at the open, 115", pnl(r), 83 * 14);
        r = run(bars(b(105, 110, 100, 102), b(100, 101, 98, 99), b(87, 99, 87, 90), b(90, 90, 90, 90)), once(0, shortB), true);
        check("22. short: bar opens exactly at target 87 (touch): exit 90", pnl(r), 83 * 9);

        // Cent ticks. In floating point 64.01 + 0.01 is a hair above 64.02 and 64.02 - 0.01 a hair below
        // 64.01; the order levels must still be exactly 64.02 and 64.01, so a bar that just reaches them fills.
        r = runCents(bars(b(63.80, 64.01, 63.50, 63.90), b(63.90, 64.02, 63.85, 64.00), b(64.00, 64.00, 64.00, 64.00)),
                once(0, new Bracket(1, 64.01, 63.50, Double.NaN, 0, 1, "t")), false);
        check("23. cent grid: high exactly one tick above signal high fills", r.trades.size(), 1);
        check("24.   ... at 64.02", r.trades.isEmpty() ? 0 : r.trades.get(0).entryPrice(), 64.02);
        r = runCents(bars(b(64.20, 64.50, 64.02, 64.10), b(64.10, 64.15, 64.01, 64.05), b(64.05, 64.05, 64.05, 64.05)),
                once(0, new Bracket(-1, 64.02, 64.50, Double.NaN, 0, 1, "t")), false);
        check("25. cent grid, short: low exactly one tick below signal low fills", r.trades.size(), 1);
        // Risk 0.13, target 1.5R = 0.195 above 64.02 -> 64.215, not a price; it is put on the grid (64.22, or 64.21).
        r = runCents(bars(b(63.95, 64.01, 63.90, 64.00), b(64.00, 64.10, 63.95, 64.05), b(64.05, 64.60, 64.05, 64.50), b(64.50, 64.50, 64.50, 64.50)),
                once(0, new Bracket(1, 64.01, 63.90, Double.NaN, 1.5, 1, "t")), false);
        double tp = r.trades.get(0).exitPrice();
        check("26. target is a whole-cent price", Math.abs(tp * 100 - Math.rint(tp * 100)) < 1e-9 && tp > 64.2 && tp < 64.23 ? 1 : 0, 1);

        // Flat-at-close, session 09:30-16:00, 5-minute bars from 15:45. The order placed after the
        // 15:50 bar could only fill in the 15:55 bar, which must end flat: it is cancelled, no trade.
        Bracket late = new Bracket(1, 100.00, 99.00, Double.NaN, 0, 1, "t");
        r = runCents(bars5m(15, 45, b(99.5, 99.8, 99.2, 99.6), b(99.5, 100.00, 99.00, 99.8), b(99.8, 100.50, 99.7, 100.4),
                b(100.4, 100.4, 100.4, 100.4)), once(1, late), true);
        check("27. flat-at-close: no entry on the session's last bar", r.trades.size(), 0);
        // Same order one bar earlier: fills at 100.01 in the 15:45 bar (stop 98.99, risk 1.02 -> 980 shares),
        // held through 15:50, closed at the 15:55 close 100.40.
        r = runCents(bars5m(15, 40, b(99.5, 100.00, 99.00, 99.8), b(99.8, 100.20, 99.7, 100.1), b(100.1, 100.50, 100.0, 100.4),
                b(100.4, 100.4, 100.4, 100.4)), once(0, late), true);
        check("28. flat-at-close: entry a bar earlier, closed at 15:55 close", pnl(r), 980 * (100.40 - 100.01));

        // Signal-bar thresholds on a cent grid: a close exactly 60% (40%) up a 0.30 range must count on both sides.
        Series sb = bars(b(200.05, 200.32, 200.02, 200.20), b(200.30, 200.39, 200.09, 200.21));
        check("29. bull bar closing exactly 60% up its range is a signal bar", PriceAction.bullSignalBar(sb, 0, 0.6) ? 1 : 0, 1);
        check("30. bear bar closing exactly 40% up its range is a signal bar", PriceAction.bearSignalBar(sb, 1, 0.4) ? 1 : 0, 1);

        System.out.println(fails == 0 ? "all checks passed" : fails + " checks FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
