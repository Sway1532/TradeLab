# AGENTS.md

Guide for AI coding agents working on TradeLab. The user-facing docs are in
`tradelab/README.md`; read it before changing behavior, and keep it in sync with the code.

## Project at a glance

- Plain Java 17, **no dependencies**, no build tool (no Maven/Gradle). Do not add libraries.
- All code lives under `tradelab/`. Run every command below from `tradelab/`.
- Packages in `tradelab/src/com/tradelab/`:
  - `core/` bars, CSV loader, market rules (`Instrument`, `Session`), `Account`, `Sizing`,
    `Backtester`, `BracketEngine`, `Portfolio`, `Result`
  - `indicators/` SMA, EMA, RSI, ATR, price-action helpers
  - `strategy/` `Rule`, `Strategy` (target positions), `OrderStrategy` (brackets), `StrategyRegistry`
  - `optimize/` brute-force and simulated-annealing optimizers, objectives
  - `exec/` `Broker`, `BarFeed`, `PaperBroker`, `LiveRunner`
  - `live/` Alpaca client, live trader, safety controls, dashboard, `DemoBroker` (simulated Alpaca)
  - `updown/` binary Up/Down market engine (HAR volatility, Student-t pricer, fees)
  - `Main.java` command line
- Other folders: `test/` (standalone check programs), `templates/` (compiling live-adapter
  stubs, not part of the jar), `markets/` (example market `.properties`), `examples/` (synthetic
  sample CSVs), `deploy/` (restart scripts and systemd unit for the live runner).

## Build and run

    bash build.sh                       # compiles src/ into build/ and rebuilds tradelab.jar
    java -jar tradelab.jar help         # all commands and flags
    java -jar tradelab.jar backtest     # runs on synthetic bars when no --data is given
    java -jar tradelab.jar live --demo  # live loop against the simulated broker; no account needed

`tradelab.jar` is committed. `build.sh` overwrites it, so only commit the jar when the change is
meant to ship a new binary; otherwise restore it with `git checkout tradelab/tradelab.jar`.
`build/` is git-ignored.

## Tests

There is no test framework. Each file in `test/` is a `main` program that prints one line per
check and ends with `all checks passed` (non-zero exit on failure). Build first, then:

    javac -cp build -d /tmp/bc test/BracketCheck.java && java -cp build:/tmp/bc BracketCheck   # fill rules, pullback counts
    javac -cp build -d /tmp/mc test/MathCheck.java    && java -cp build:/tmp/mc MathCheck      # t/normal CDFs, fee model
    javac -cp build -d /tmp/lc test/LiveCheck.java    && java -cp build:/tmp/lc LiveCheck      # live trader vs simulated broker (~1 min)

Also check that the templates still compile after changing interfaces in `exec/` or `updown/`:

    javac -cp build -d /tmp/tpl templates/*.java

Run all of the above before committing. Add checks to the matching `test/` file when you change
fill rules, pricing math or live-trader behavior.

## Invariants not to break

- **No look-ahead.** A rule's decision for bar `i` may use data up to and including bar `i`'s
  close. Compute signals in `init()` with a forward loop that never reads past `i`.
- **Fills.** Target strategies fill at the next bar's open. Every fill pays slippage, is rounded
  to the tick against the trader, and pays commission (with the minimum applied).
- **`paper` must reproduce `backtest` to the cent** on the same data (they share `Account` and
  `Sizing`). After touching the engine, sizing, or a strategy, run both on the same data and compare:

      java -jar tradelab.jar backtest --market us-stock --data examples/yahoo-format.csv --adjusted
      java -jar tradelab.jar paper    --market us-stock --data examples/yahoo-format.csv --adjusted

- **Live safety.** Do not weaken the daily loss limit, order-size cap, kill switch, startup
  check or the `--real-money` requirements without being asked explicitly.
- **Secrets.** Alpaca keys come only from `APCA_API_KEY_ID` / `APCA_API_SECRET_KEY` in the
  environment. Never read keys from arguments or project files, and never commit `*.env`
  (`deploy/live.env.example` is the only tracked example).
- Never place real-money orders. Use `live --demo`, `LiveCheck`, or the Alpaca paper account.

## Adding a strategy

1. Add a class in `src/com/tradelab/strategy/` implementing `Strategy` (`target(i)` returns
   +1/-1/0) or `OrderStrategy` (`signal(i)` returns a `Bracket` or `null`). Use `SmaCross` as the
   simple template, `RsiReversion` for stateful rules, `PullbackH2L2` for order strategies.
2. Add one `register(...)` call in `StrategyRegistry.java` with a factory, a `ParamSpace`
   (name, min, max, step) and default parameter values.
3. Document it in `tradelab/README.md`, then check it with `backtest`, `paper` (must match) and
   `walkforward`.

## Code style

- 4-space indentation, no tabs; keep line length in line with the surrounding code (mostly under 120 characters).
- `final` classes and fields where possible; records for plain data; Java 17 features
  (switch expressions, `var` sparingly) are fine.
- Short Javadoc on public types and on anything a user ports a strategy against; otherwise
  rely on clear names.
- Keep user-facing output and README wording plain and specific; state limitations honestly.
