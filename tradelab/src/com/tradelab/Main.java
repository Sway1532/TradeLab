package com.tradelab;

import com.tradelab.core.*;
import com.tradelab.exec.BracketRunner;
import com.tradelab.exec.LiveRunner;
import com.tradelab.exec.PaperBroker;
import com.tradelab.exec.ReplayFeed;
import com.tradelab.optimize.*;
import com.tradelab.strategy.OrderStrategy;
import com.tradelab.strategy.Rule;
import com.tradelab.strategy.Strategy;
import com.tradelab.strategy.StrategyRegistry;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/** Command-line entry point. Run with no arguments for usage. */
public final class Main {
    /** One symbol's data. */
    private record Market(String symbol, Series series) {}

    public static void main(String[] argv) throws Exception {
        if (argv.length == 0 || argv[0].equals("help")) {
            usage();
            return;
        }
        Args a = new Args(argv);
        try {
            switch (argv[0]) {
                case "list" -> list();
                case "markets" -> markets();
                case "backtest" -> backtest(a);
                case "optimize" -> optimize(a);
                case "anneal" -> anneal(a);
                case "walkforward" -> walkForward(a);
                case "paper" -> paper(a);
                case "live", "download" -> com.tradelab.live.LiveCli.run(argv[0], a);
                case "updown-fit", "updown-calibrate", "updown-backtest", "updown-paper", "updown-optimize" ->
                        com.tradelab.updown.UpDownCli.run(argv[0], a);
                default -> {
                    System.err.println("Unknown command: " + argv[0]);
                    usage();
                    System.exit(2);
                }
            }
        } catch (java.nio.file.NoSuchFileException e) {
            Path missing = Path.of(e.getFile());
            System.err.println("Error: file not found: " + e.getFile());
            System.err.println("  TradeLab looked for it at " + missing.toAbsolutePath());
            System.err.println("  Paths are relative to the folder the terminal is in: " + Path.of("").toAbsolutePath());
            Path dir = missing.toAbsolutePath().getParent();
            if (dir != null && Files.isDirectory(dir)) {
                try (Stream<Path> st = Files.list(dir)) {
                    List<String> names = st.map(x -> x.getFileName().toString()).sorted().limit(20).toList();
                    System.err.println("  That folder contains: " + (names.isEmpty() ? "(nothing)" : String.join(", ", names)));
                }
            } else if (dir != null) System.err.println("  The folder " + dir + " does not exist either.");
            System.exit(1);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    // ---- commands ----

    private static void list() {
        for (StrategyRegistry.Entry e : StrategyRegistry.all()) {
            boolean orders = e.factory().apply(e.defaults()) instanceof OrderStrategy;
            System.out.println(e.name() + (orders ? "   [order-based: stop entry, stop-loss, target]" : "") + "   defaults " + new TreeMap<>(e.defaults()));
            for (Param p : e.space().params)
                System.out.printf("    %-8s search %s to %s step %s%n", p.name(), fmt(p.min()), fmt(p.max()), fmt(p.step()));
            System.out.println("    grid size: " + e.space().size() + " combinations");
        }
    }

    private static void markets() throws IOException {
        System.out.println("Built-in markets (use --market NAME, or --market FILE.properties for your own):");
        for (String name : Instrument.presets().keySet()) {
            System.out.printf("  %-20s %s%n", name, Instrument.presets().get(name).get("description"));
            System.out.println("  " + " ".repeat(20) + " " + Instrument.resolve(name, Map.of()).describe());
        }
        System.out.println("Settings you can override on the command line or in a file: " + Instrument.KEYS);
    }

    private static void backtest(Args a) throws Exception {
        Instrument ins = instrument(a);
        List<Market> ms = load(a, ins);
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        Map<String, Double> params = params(a, e);
        BacktestConfig cfg = config(a, ins);
        System.out.println("market " + ins.describe());
        if (cfg.flatAtClose() && (!ins.session().hasHours() || ms.get(0).series().intervalMs() >= Sizing.INTRADAY_MAX_MS))
            System.out.println("note: --flat-at-close has no effect here; it needs intraday bars and a market with trading hours.");

        if (ms.size() == 1) {
            Series s = ms.get(0).series();
            Rule strat = e.factory().apply(params);
            Result r = Backtester.run(s, strat, cfg);
            System.out.printf("%s on %s: %d bars (%s to %s), %.0f bars/year%n", strat.name(), ms.get(0).symbol(), s.size(),
                    s.time[0], s.time[s.size() - 1], r.barsPerYear);
            System.out.println(r.summary());
            warnSmall(r);
            int show = a.getInt("trades", 5);
            if (show > 0 && !r.trades.isEmpty()) {
                System.out.println("last " + Math.min(show, r.trades.size()) + " trades:");
                for (Trade t : r.trades.subList(Math.max(0, r.trades.size() - show), r.trades.size()))
                    System.out.printf("  %s -> %s  %-5s qty %10.3f  in %10.2f  out %10.2f  pnl %+11.2f%n", t.entryTime(), t.exitTime(),
                            t.qty() > 0 ? "long" : "short", Math.abs(t.qty()), t.entryPrice(), t.exitPrice(), t.pnl());
            }
            writeEquity(a, s.epoch, r.equity);
            return;
        }

        System.out.printf("%s on %d symbols, %.2f of capital each, no rebalancing%n", e.factory().apply(params).name(),
                ms.size(), cfg.initialCash() / ms.size());
        BacktestConfig sleeve = cfg.withCash(cfg.initialCash() / ms.size());
        List<Result> rs = new ArrayList<>();
        for (Market m : ms) {
            Result r = Backtester.run(m.series(), e.factory().apply(params), sleeve);
            rs.add(r);
            System.out.printf("  %-12s %s%n", m.symbol(), r.summary());
        }
        Portfolio.Combined p = Portfolio.combine(series(ms), rs, cfg.initialCash(), cfg.barsPerYear());
        System.out.printf("  %-12s %s%n", "PORTFOLIO", p.result().summary());
        warnSmall(p.result());
        writeEquity(a, p.epoch(), p.result().equity);
    }

    private static void optimize(Args a) throws Exception {
        Instrument ins = instrument(a);
        List<Market> ms = load(a, ins);
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        Objective obj = objective(a);
        long t0 = System.currentTimeMillis();
        List<Scored> top = BruteForceOptimizer.run(e.space(), new BasketEvaluator(series(ms), e.factory(), config(a, ins), obj),
                a.getInt("top", 10));
        System.out.printf("brute force: %d combinations of %s on %s in %d ms, objective %s%n", e.space().size(), e.name(),
                scope(ms), System.currentTimeMillis() - t0, obj);
        if (top.isEmpty()) System.out.println("no combination produced at least " + Objective.MIN_TRADES + " trades");
        for (Scored sc : top) System.out.printf("  %-34s %s%n", sc.params(), sc.result().summary());
        overfitNote();
    }

    private static void anneal(Args a) throws Exception {
        Instrument ins = instrument(a);
        List<Market> ms = load(a, ins);
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        Objective obj = objective(a);
        int iters = a.getInt("iterations", 400);
        long t0 = System.currentTimeMillis();
        SimulatedAnnealingOptimizer.Outcome o = SimulatedAnnealingOptimizer.run(e.space(),
                new BasketEvaluator(series(ms), e.factory(), config(a, ins), obj), iters, a.getLong("seed", 1));
        System.out.printf("simulated annealing on %s: %d iterations, %d of %d combinations backtested (%.1f%%) in %d ms, objective %s%n",
                scope(ms), iters, o.evaluations(), e.space().size(), 100.0 * o.evaluations() / e.space().size(),
                System.currentTimeMillis() - t0, obj);
        if (o.best().score() <= Objective.REJECTED) System.out.println("no valid parameter set found");
        else System.out.printf("  %-34s %s%n", o.best().params(), o.best().result().summary());
        overfitNote();
    }

    /**
     * Optimizes on the first part of the time span, then tests the winner on the unseen
     * remainder. With several symbols, one parameter set is chosen for the whole basket and the
     * split falls on the same date for every symbol.
     */
    private static void walkForward(Args a) throws Exception {
        Instrument ins = instrument(a);
        List<Market> ms = load(a, ins);
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        BacktestConfig cfg = config(a, ins);
        long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
        for (Market m : ms) {
            first = Math.min(first, m.series().epoch[0]);
            last = Math.max(last, m.series().epoch[m.series().size() - 1]);
        }
        long cut = first + (long) ((last - first) * a.getDouble("split", 0.7));
        List<Market> train = new ArrayList<>(), test = new ArrayList<>();
        for (Market m : ms) {
            Series tr = m.series().sliceByTime(Long.MIN_VALUE, cut), te = m.series().sliceByTime(cut, Long.MAX_VALUE);
            if (tr.size() < 2 || te.size() < 2) {
                System.out.println("[" + m.symbol() + " has no data on one side of the split; left out]");
                continue;
            }
            train.add(new Market(m.symbol(), tr));
            test.add(new Market(m.symbol(), te));
        }
        if (train.isEmpty()) throw new IllegalArgumentException("No symbol has data on both sides of the split");
        List<Scored> top = BruteForceOptimizer.run(e.space(), new BasketEvaluator(series(train), e.factory(), cfg, objective(a)), 1);
        if (top.isEmpty()) {
            System.out.println("no valid parameter set on the training window");
            return;
        }
        Scored best = top.get(0);
        System.out.println("market " + ins.describe());
        System.out.println("best on training window (" + scope(train) + "): " + best.params());
        System.out.printf("  in-sample     (to %s)    %s%n", Times.iso(cut).substring(0, 10), best.result().summary());
        if (test.size() > 1) {
            BacktestConfig sleeve = cfg.withCash(cfg.initialCash() / test.size());
            for (Market m : test)
                System.out.printf("  out-of-sample %-12s %s%n", m.symbol(), Backtester.run(m.series(), e.factory().apply(best.params()), sleeve).summary());
        }
        Result oos = BasketEvaluator.run(series(test), e.factory(), best.params(), cfg);
        System.out.printf("  out-of-sample (from %s)  %s%n", Times.iso(cut).substring(0, 10), oos.summary());
        System.out.println("If out-of-sample is much worse than in-sample, the parameters were fitted to noise.");
    }

    /** Replays each symbol's data through the live execution loop against the paper broker. */
    private static void paper(Args a) throws Exception {
        Instrument ins = instrument(a);
        List<Market> ms = load(a, ins);
        StrategyRegistry.Entry e = StrategyRegistry.get(a.get("strategy", "sma_cross"));
        Map<String, Double> params = params(a, e);
        BacktestConfig cfg = config(a, ins);
        boolean quiet = a.has("quiet");
        for (Market m : ms) {
            Series s = m.series();
            Rule rule = e.factory().apply(params);
            if (rule instanceof OrderStrategy os) {
                BracketRunner runner = new BracketRunner(os, new ReplayFeed(s, a.getLong("delay-ms", 0)), cfg, s.intervalMs(),
                        quiet ? x -> {} : System.out::println);
                int bars = runner.run();
                System.out.printf("%s paper run finished: %d bars, %d round trips, final equity %.2f%n", m.symbol(), bars,
                        runner.engine().account().trades().size(), runner.engine().equity());
            } else {
                PaperBroker broker = new PaperBroker(cfg.initialCash(), ins);
                LiveRunner runner = new LiveRunner(m.symbol(), (Strategy) rule, broker,
                        new ReplayFeed(s, a.getLong("delay-ms", 0)), cfg.fraction(), cfg.allowShort(), ins, cfg.flatAtClose(),
                        s.intervalMs(), quiet ? x -> {} : System.out::println);
                int bars = runner.run();
                broker.flatten(s.time[s.size() - 1]);
                System.out.printf("%s paper run finished: %d bars, %d fills, %d round trips, final equity %.2f%n", m.symbol(), bars,
                        broker.fills().size(), broker.trades().size(), broker.equity());
            }
            Result bt = Backtester.run(s, e.factory().apply(params), cfg);
            System.out.printf("%s backtest of the same data and parameters ends at        %.2f%n", m.symbol(), bt.equity[bt.equity.length - 1]);
        }
    }

    // ---- helpers ----

    /** --market (preset or file) plus any individual setting given as a flag. */
    public static Instrument instrument(Args a) throws IOException {
        return instrument(a, "generic");
    }

    /** As above, with the market to use when --market is not given. */
    public static Instrument instrument(Args a, String defaultMarket) throws IOException {
        Map<String, String> o = new LinkedHashMap<>();
        if (a.has("commission")) o.put("commission-pct", a.get("commission", null));
        for (String k : Instrument.KEYS) {
            if (!a.has(k)) continue;
            String v = a.get(k, null);
            // "--days 60" is the length of the synthetic Up/Down data, not a list of trading days.
            if (k.equals("days") && v.matches("\\d+")) continue;
            o.put(k, v);
        }
        return Instrument.resolve(a.get("market", defaultMarket), o);
    }

    /** All --data files plus every .csv in --data-dir; synthetic bars if there are none. */
    private static List<Market> load(Args a, Instrument ins) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String f : a.all("data")) files.add(Path.of(f));
        String dir = a.get("data-dir", null);
        if (dir != null) {
            try (Stream<Path> st = Files.list(Path.of(dir))) {
                st.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")).sorted().forEach(files::add);
            }
            if (files.isEmpty()) throw new IOException("No .csv files in " + dir);
        }
        if (files.isEmpty()) {
            System.out.println("[no --data given: using SYNTHETIC random bars. Results are meaningless for real trading.]");
            return List.of(new Market("SYNTH", SyntheticData.generate(a.getInt("bars", 2500), a.getLong("data-seed", 42))));
        }
        List<Market> out = new ArrayList<>();
        for (Path p : files) {
            Series s = CsvLoader.load(p, ins.session().zone(), a.has("adjusted"));
            if (a.has("session-only")) s = sessionOnly(s, ins, p);
            String sym = files.size() == 1 && a.has("symbol") ? a.get("symbol", null)
                    : p.getFileName().toString().replaceFirst("(?i)\\.csv$", "");
            out.add(new Market(sym, s));
        }
        return out;
    }

    /** Drops intraday bars outside the market's trading hours (pre-market, after-hours). */
    private static Series sessionOnly(Series s, Instrument ins, Path p) {
        if (!ins.session().hasHours() || s.intervalMs() >= 20 * 3_600_000L) return s;
        List<Bar> keep = new ArrayList<>();
        for (int i = 0; i < s.size(); i++) if (ins.session().contains(s.epoch[i])) keep.add(s.bar(i));
        if (keep.size() < 2) throw new IllegalArgumentException("No bars in " + p + " fall inside " + ins.session().describe());
        if (keep.size() < s.size())
            System.out.println("[" + p.getFileName() + ": dropped " + (s.size() - keep.size()) + " bars outside trading hours]");
        return new Series(keep);
    }

    private static List<Series> series(List<Market> ms) {
        return ms.stream().map(Market::series).toList();
    }

    private static String scope(List<Market> ms) {
        return ms.size() == 1 ? ms.get(0).symbol() : ms.size() + " symbols";
    }

    public static BacktestConfig config(Args a, Instrument ins) {
        String intrabar = a.get("intrabar", "worst");
        if (!intrabar.equals("worst") && !intrabar.equals("path"))
            throw new IllegalArgumentException("--intrabar must be worst or path");
        return new BacktestConfig(a.getDouble("cash", 10_000), a.getDouble("fraction", 1.0), !a.has("long-only"),
                a.getDouble("bars-per-year", 0), ins, a.has("flat-at-close"), a.getDouble("risk", 0.01),
                a.getInt("max-hold", 0), intrabar.equals("worst"), a.getInt("entry-offset-ticks", 1));
    }

    private static Objective objective(Args a) {
        return Objective.valueOf(a.get("objective", "sharpe").toUpperCase(Locale.ROOT));
    }

    public static Map<String, Double> params(Args a, StrategyRegistry.Entry e) {
        Map<String, Double> p = new TreeMap<>(e.defaults());
        for (String kv : a.all("param")) {
            String[] parts = kv.split("=", 2);
            if (parts.length != 2 || !p.containsKey(parts[0]))
                throw new IllegalArgumentException("Bad --param '" + kv + "'. " + e.name() + " takes " + p.keySet());
            p.put(parts[0], Double.parseDouble(parts[1]));
        }
        return p;
    }

    private static void writeEquity(Args a, long[] epoch, double[] equity) throws IOException {
        String out = a.get("equity-out", null);
        if (out == null) return;
        try (PrintWriter w = new PrintWriter(out)) {
            w.println("time,equity");
            for (int i = 0; i < epoch.length; i++) w.println(Times.iso(epoch[i]) + "," + equity[i]);
        }
        System.out.println("equity curve written to " + out);
    }

    private static void warnSmall(Result r) {
        if (r.tooSmall > 0)
            System.out.println("note: " + r.tooSmall + " signals were skipped because one lot cost more than the position size."
                    + " Raise --cash or --fraction (leverage), or use a market with smaller lots.");
    }

    private static void overfitNote() {
        System.out.println("These are the best fits to past data, not forecasts. Check them with the walkforward command.");
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static void usage() {
        System.out.println("""
                tradelab <command> [options]

                commands
                  list          show strategies, their parameters and search grids
                  markets       show built-in market presets
                  backtest      run one strategy with fixed parameters (one symbol or a portfolio)
                  optimize      brute-force every parameter combination
                  anneal        simulated annealing search of the parameter grid
                  walkforward   optimize on the first part of the data, test on the rest
                  paper         run the live execution loop against the paper broker

                live trading through Alpaca (paper account unless --real-money); see README
                  live          run a strategy on live bars with safety controls and a web dashboard
                                (live --demo runs against a built-in simulated broker; no account needed)
                  download      save historical bars from Alpaca as CSV files for the commands above

                binary "Up or Down" markets (HAR volatility + Student-t valuation); see README
                  updown-fit         fit the HAR model and the Student-t tail parameter
                  updown-calibrate   score model probabilities against real outcomes
                  updown-backtest    trade the edge rule against historical contract prices
                  updown-paper       same engine, printing each order as it happens
                  updown-optimize    tune entry rules on one window, report on an unseen one

                data
                  --data FILE          a CSV of bars; repeat for several symbols (default: synthetic bars)
                  --data-dir DIR       every .csv in a folder, one symbol per file
                  --adjusted           use the Adj Close column to adjust for splits and dividends
                  --session-only       drop intraday bars outside the market's trading hours
                  --symbol NAME        name for a single data file (default: the file name)

                market (run `markets` to see presets)
                  --market NAME|FILE   generic | crypto | us-stock | us-stock-fractional | forex |
                                       futures-es | futures-nq, or a .properties file (default generic)
                  --commission-pct R, --commission-per-unit $, --commission-per-order $, --commission-min $,
                  --slippage R, --slippage-ticks N, --tick-size X, --lot-size N, --multiplier N,
                  --allow-short true|false, --borrow-rate R, --timezone Z, --hours 09:30-16:00|24h, --days MON-FRI
                                       override one setting of the chosen market

                trading
                  --strategy NAME      sma_cross | rsi_reversion | donchian, or the price-action setups
                                       pullback_h2l2 | failed_breakout | wedge_reversal (default sma_cross)
                  --param K=V          set a strategy parameter; repeatable (backtest, paper)
                  --cash N             starting equity (default 10000), split evenly across symbols
                  --fraction R         position notional as a share of equity (default 1.0; above 1 = leverage)
                  --long-only          treat short signals as flat
                  --flat-at-close      close positions at the end of each session (intraday bars)
                  --bars-per-year N    for annualizing (default: measured from the data)

                order-based setups (pullback_h2l2, failed_breakout, wedge_reversal)
                  --risk R             share of equity lost if the stop is hit (default 0.01)
                  --max-hold N         exit at the close after N bars in the trade (default: no limit)
                  --intrabar MODE      worst (default) or path: how to order prices inside a bar
                  --entry-offset-ticks N  entry and stop orders sit N ticks beyond the signal bar (default 1)

                live and download (keys come from the environment: APCA_API_KEY_ID, APCA_API_SECRET_KEY)
                  --symbols A,B        what to trade or download; crypto pairs are written BTC/USD
                  --timeframe TF       1Min, 5Min, 15Min, 30Min, 1Hour, 1Day (default live 5Min, download 1Day)
                  --budget N           dollars TradeLab may use, split equally across symbols (default 10000)
                  --max-daily-loss N   close everything and stop for the day at this loss (default 2% of budget)
                  --max-order-value N  refuse any order adding more than this (default: one symbol's budget)
                  --flat-at-close      close positions before each session ends (--flatten-min N minutes before, default 5)
                  --enter-now          on first start, take the strategy's current position without waiting for a change
                  --adopt              accept positions the account already holds in these symbols
                  --alert-webhook URL  Slack or Discord webhook for alerts (or env TRADELAB_ALERT_WEBHOOK)
                  --port N             dashboard port (default 8787); --no-dashboard switches it off
                  --state-dir DIR      state, logs and recorded bars (default live-paper, live-real or live-demo)
                  --poll-sec N         how often the loop runs (default 5)
                  --history-bars N     bars of history loaded at start (default 600)
                  --feed NAME          stock data feed: iex (free, default for live) or sip (default for download)
                  --real-money         trade the real account; needs --budget, --max-daily-loss, --max-order-value
                  --demo               simulated broker and made-up prices; --speed N sets how fast time runs (default 60)
                  --start D, --end D, --out DIR   download: date range (default last 2 years) and folder (default data)
                  (also: --strategy, --param, --market, --fraction, --risk, --max-hold, --long-only as above)

                optimizing and output
                  --objective NAME     sharpe | return | calmar (default sharpe)
                  --top N              rows to show from optimize (default 10)
                  --iterations N       annealing iterations (default 400)
                  --seed N             annealing random seed (default 1)
                  --split R            walkforward training share of the time span (default 0.7)
                  --equity-out FILE    backtest: write the equity curve (or portfolio curve) as CSV
                  --delay-ms N         paper: pause between bars
                  --quiet              paper: do not print each order
                """);
    }
}
