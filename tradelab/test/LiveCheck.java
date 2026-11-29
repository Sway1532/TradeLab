import com.tradelab.core.*;
import com.tradelab.live.*;
import com.tradelab.strategy.Strategy;
import com.tradelab.strategy.StrategyRegistry;

import java.nio.file.*;
import java.util.*;

/**
 * Runs the live trader against the built-in simulated broker on a simulated clock: weeks of
 * 5-minute bars in seconds. Checks decisions against the strategy, survival of outages and
 * restarts without duplicate orders, protective orders on every position, and each safety control.
 * Run after building:  javac -cp build -d /tmp/lc test/LiveCheck.java && java -cp build:/tmp/lc LiveCheck
 */
public class LiveCheck {
    static int fails;
    static final long BAR = 300_000;

    static void check(String what, boolean ok, String detail) {
        if (!ok) fails++;
        System.out.printf("%-74s %s%s%n", what, ok ? "ok" : "FAIL", detail.isEmpty() ? "" : "  (" + detail + ")");
    }

    static int count(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) n++;
        return n;
    }

    static final class SimClock implements Clock {
        long t;
        public long now() { return t; }
        public void sleep(long ms) { t += ms; }
    }

    /** One scenario: its own broker, clock and state folder. */
    static final class Run {
        final SimClock clock = new SimClock();
        final Series data;
        final DemoBroker broker;
        final Instrument ins;
        final Path dir;
        final String strategy;
        final Map<String, Double> params;
        final List<String> decisions = new ArrayList<>();
        LiveTrader trader;
        boolean flatAtClose, enterNow, adopt;
        double maxDailyLoss = 0, maxOrderValue = 0;
        int unprotectedStreak, worstUnprotected, heldOvernight, cycleErrors;

        Run(String strategy, Map<String, Double> params, long seed) throws Exception {
            this.strategy = strategy;
            this.params = params;
            data = DemoBroker.syntheticSession(java.time.Instant.parse("2026-03-13T21:00:00Z").toEpochMilli(), 45, BAR, seed, 100);
            clock.t = data.epoch[78 * 15] + 2 * BAR + 10_000;
            broker = new DemoBroker(Map.of("DEMO", data), BAR, clock, 100_000);
            ins = Instrument.resolve("us-stock", Map.of());
            dir = Files.createTempDirectory("tradelab-live");
        }

        void boot() throws Exception {
            if (trader != null) decisions.addAll(trader.decisions());
            LiveConfig cfg = new LiveConfig(List.of("DEMO"), strategy, params, ins, "5Min", 10_000, 1.0, 0.01, 0, flatAtClose, 5 * 60_000,
                    true, enterNow, adopt, maxDailyLoss, maxOrderValue, dir, 600, 30_000, 1);
            AlpacaClient client = new AlpacaClient(broker.url(), broker.url(), "k", "s", "iex", clock);
            trader = new LiveTrader(cfg, client, new Alerts(dir, null, clock) , clock);
            for (int k = 0; ; k++) {
                try { trader.start(); break; } catch (java.io.IOException e) { if (k > 20) throw e; }
            }
        }

        /** Runs cycles until sim time `until`, skipping closed hours. */
        void runUntil(long until) throws Exception {
            Session se = ins.session();
            while (clock.t < until) {
                try { trader.cycle(); } catch (java.io.IOException e) { cycleErrors++; }
                double pos = broker.position("DEMO");
                if (pos != 0 && broker.openOrderCount("DEMO") == 0) worstUnprotected = Math.max(worstUnprotected, ++unprotectedStreak);
                else unprotectedStreak = 0;
                boolean closed = !se.contains(clock.t);
                if (closed && pos != 0 && !se.contains(clock.t - 30 * 60_000) ) heldOvernight++;
                clock.t += 30_000;
                if (!se.contains(clock.t) && !se.contains(clock.t - 20 * 60_000)) {
                    long probe = clock.t;
                    while (!se.contains(probe + 60_000) && probe < until) probe += 60_000;
                    clock.t = Math.min(probe, until);
                }
            }
        }

        long end() { return data.epoch[data.size() - 1] + BAR + 15 * 60_000; }
        List<String> allDecisions() { List<String> d = new ArrayList<>(decisions); d.addAll(trader.decisions()); return d; }
        String log() throws Exception { return Files.readString(dir.resolve("events.log")); }
        void close() { broker.close(); }
    }

    /** What the strategy itself says, computed straight from the full data. */
    static List<String> expectedTargets(Series data, String strategy, Map<String, Double> params, long startEpoch) {
        Strategy st = (Strategy) StrategyRegistry.get(strategy).factory().apply(params);
        st.init(data);
        List<String> out = new ArrayList<>();
        int prev = Integer.MIN_VALUE;
        for (int i = 0; i < data.size(); i++) {
            int t = st.target(i);
            if (data.epoch[i] + BAR <= startEpoch) { prev = t; continue; }   // bars already complete at start set the baseline
            if (t != prev) out.add("DEMO " + data.epoch[i] + " target " + t);
            prev = t;
        }
        return out;
    }

    public static void main(String[] a) throws Exception {
        java.io.PrintStream real = System.out;
        System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));   // hide the traders' own event lines
        Map<String, Double> sma = Map.of("fast", 5.0, "slow", 20.0);

        // A. Target strategy, clean run.
        Run A = new Run("sma_cross", sma, 11);
        long startA = A.clock.t;
        A.boot();
        A.runUntil(A.end());
        List<String> want = expectedTargets(A.data, "sma_cross", sma, startA);
        List<String> gotA = A.allDecisions();
        int lastTarget = Integer.parseInt(gotA.get(gotA.size() - 1).split(" target ")[1]);
        int ordersA = A.broker.ordersAccepted;
        double posA = A.broker.position("DEMO");

        // B. Same data with every 7th request failing (some after the order was accepted) and five restarts.
        Run B = new Run("sma_cross", sma, 11);
        B.broker.failEvery = 7;
        B.boot();
        long span = (B.end() - B.clock.t) / 6;
        for (int k = 1; k <= 6; k++) {
            B.runUntil(k == 6 ? B.end() : startA + k * span);
            if (k < 6) B.boot();
        }
        List<String> gotB = B.allDecisions();

        // C. Order strategy with attached exits; D. broker refuses attached exits, so exits are placed on fill.
        Map<String, Double> fb = Map.of("lookback", 20.0, "poke", 0.5, "flat", 1.0, "target", 1.5);
        Run C = new Run("failed_breakout", fb, 11);
        C.flatAtClose = true;
        C.boot();
        C.runUntil(C.end());
        Run D = new Run("failed_breakout", fb, 11);
        D.flatAtClose = true;
        D.broker.rejectStopBrackets = true;
        D.boot();
        D.runUntil(D.end());
        // C2. Order strategy through outages and restarts.
        Run C2 = new Run("failed_breakout", fb, 11);
        C2.flatAtClose = true;
        C2.broker.failEvery = 9;
        C2.boot();
        long spanC = (C2.end() - C2.clock.t) / 4;
        long startC = C2.clock.t;
        for (int k = 1; k <= 4; k++) { C2.runUntil(k == 4 ? C2.end() : startC + k * spanC); if (k < 4) C2.boot(); }

        // E1. Daily loss limit: a 1,000 loss appears mid-session.
        Run E1 = new Run("sma_cross", sma, 11);
        E1.enterNow = true;
        E1.maxDailyLoss = 500;
        E1.boot();
        long day2 = E1.data.epoch[78 * 16];
        E1.runUntil(day2 + 60 * 60_000);
        E1.broker.addCash(-1000);
        E1.runUntil(day2 + 70 * 60_000);
        double posAfterLimit = E1.broker.position("DEMO");
        int ordersAtLimit = E1.broker.ordersAccepted;
        E1.runUntil(day2 + 6 * 3_600_000);
        int ordersRestOfDay = E1.broker.ordersAccepted - ordersAtLimit;
        E1.runUntil(E1.data.epoch[78 * 18]);
        int ordersNextDays = E1.broker.ordersAccepted - ordersAtLimit;

        // E2. Kill switch file.
        Run E2 = new Run("sma_cross", sma, 11);
        E2.enterNow = true;
        E2.boot();
        E2.runUntil(day2 + 60 * 60_000);
        double posBeforeKill = E2.broker.position("DEMO");
        Files.createFile(E2.trader.killFile());
        E2.runUntil(day2 + 65 * 60_000);
        double posKilled = E2.broker.position("DEMO");
        int ordersAtKill = E2.broker.ordersAccepted;
        E2.runUntil(E2.data.epoch[78 * 18]);
        int ordersWhileKilled = E2.broker.ordersAccepted - ordersAtKill;
        Files.delete(E2.trader.killFile());
        E2.runUntil(E2.data.epoch[78 * 21]);
        int ordersAfterResume = E2.broker.ordersAccepted - ordersAtKill;

        // E3. Order size cap.
        Run E3 = new Run("sma_cross", sma, 11);
        E3.enterNow = true;
        E3.maxOrderValue = 500;
        E3.boot();
        E3.runUntil(E3.data.epoch[78 * 18]);

        // E4. A position TradeLab did not open: halt, unless told to adopt it.
        Run E4 = new Run("sma_cross", sma, 11);
        E4.enterNow = true;
        E4.boot();
        E4.runUntil(day2 + 60 * 60_000);
        double held = E4.broker.position("DEMO");
        Files.delete(E4.dir.resolve("state.properties"));
        int ordersBefore = E4.broker.ordersAccepted;
        E4.boot();
        E4.runUntil(E4.data.epoch[78 * 18]);
        int ordersHalted = E4.broker.ordersAccepted - ordersBefore;
        Files.delete(E4.dir.resolve("state.properties"));
        E4.adopt = true;
        E4.boot();
        E4.runUntil(E4.data.epoch[78 * 21]);
        int ordersAdopted = E4.broker.ordersAccepted - ordersBefore;

        System.setOut(real);
        check("A1. live decisions equal the strategy's own target changes (" + want.size() + ")", gotA.equals(want),
                gotA.size() + " live vs " + want.size() + " expected");
        check("A2. final position matches the final target and whole-share sizing", Math.signum(posA) == lastTarget && posA == Math.rint(posA), "position " + posA);
        check("B1. same decisions through outages and 5 restarts", gotB.equals(want), gotB.size() + " vs " + want.size() + ", " + B.cycleErrors + " failed cycles");
        check("B2. no duplicate or missing orders (same count as the clean run)", B.broker.ordersAccepted == ordersA, B.broker.ordersAccepted + " vs " + ordersA);
        check("B4. the outages included replies lost after an order was accepted", B.broker.lostReplies > 0, B.broker.lostReplies + " lost replies");
        check("B3. same final position as the clean run", B.broker.position("DEMO") == posA, B.broker.position("DEMO") + " vs " + posA);
        check("C1. order strategy placed entries with attached exits", C.allDecisions().size() >= 10, C.allDecisions().size() + " entries placed");
        check("C1b. entries filled and trades closed by their stop-loss or target", count(C.log(), ": entered ") >= 5 && count(C.log(), "trade closed") >= 3,
                count(C.log(), ": entered ") + " entered, " + count(C.log(), "trade closed") + " closed by exits, " + count(C.log(), "session close") + " closed at session end");
        check("C2. no position was ever left without a resting exit order", C.worstUnprotected == 0, "longest gap " + C.worstUnprotected + " cycles");
        check("C3. flat-at-close: nothing held after any session's close", C.heldOvernight == 0 && C.broker.position("DEMO") == 0, "");
        check("D1. broker refuses attached exits: runner switches to exits-on-fill", D.log().contains("Switching to placing the stop-loss"), "");
        check("D1b. entries filled in that mode", count(D.log(), ": entered ") >= 5, count(D.log(), ": entered ") + " entered");
        check("D2. exits placed within one cycle of each fill", D.worstUnprotected <= 1 && D.allDecisions().size() >= 10, "longest gap " + D.worstUnprotected + " cycle(s)");
        check("D3. flat-at-close holds in that mode too", D.heldOvernight == 0 && D.broker.position("DEMO") == 0, "");
        check("C4. order strategy through outages and 3 restarts: same entries as clean run", C2.allDecisions().equals(C.allDecisions()),
                C2.allDecisions().size() + " vs " + C.allDecisions().size() + ", " + C2.cycleErrors + " failed cycles");
        check("C5. ... and still never unprotected for more than a cycle, flat each night", C2.worstUnprotected <= 1 && C2.heldOvernight == 0, "longest gap " + C2.worstUnprotected);
        check("E1a. daily loss limit: position closed within 10 minutes", posAfterLimit == 0 && E1.log().contains("DAILY LOSS LIMIT"), "position " + posAfterLimit);
        check("E1b. no new orders for the rest of that day", ordersRestOfDay == 0, ordersRestOfDay + " orders");
        check("E1c. trading resumes the next day", ordersNextDays > 0, ordersNextDays + " orders");
        check("E2a. kill switch: position closed", posBeforeKill != 0 && posKilled == 0, posBeforeKill + " -> " + posKilled);
        check("E2b. no orders while the kill file exists (2 days)", ordersWhileKilled == 0, ordersWhileKilled + " orders");
        check("E2c. trading resumes after the file is removed", ordersAfterResume > 0, ordersAfterResume + " orders");
        check("E3. order above --max-order-value is refused", E3.broker.ordersAccepted == 0 && E3.log().contains("above --max-order-value"), E3.broker.ordersAccepted + " orders");
        check("E4a. unexpected position at start: symbol halted, no orders", held != 0 && ordersHalted == 0 && E4.log().contains("halted: account holds"), ordersHalted + " orders");
        check("E4b. with --adopt the position is accepted and trading continues", ordersAdopted > 0, ordersAdopted + " orders");
        for (Run r : List.of(A, B, C, D, C2, E1, E2, E3, E4)) r.close();
        System.out.println(fails == 0 ? "all checks passed" : fails + " checks FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
