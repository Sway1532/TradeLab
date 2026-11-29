# TradeLab

Build, backtest, optimize and automate rule-based trading strategies on any market: stocks,
ETFs, futures, forex, crypto, or anything you can describe in a small settings file and export
as a CSV. Plain Java, no dependencies.

## Build and run

Needs Java 17 or newer. The zip already contains a built `tradelab.jar`, so you can run it
straight away:

    java -jar tradelab.jar help

Rebuild only after changing the code in `src`: `bash build.sh` on Mac or Linux (or in Git Bash
on Windows). In Windows PowerShell, run instead:

    mkdir build -Force; javac --release 17 -d build (Get-ChildItem -Recurse src -Filter *.java).FullName; jar --create --file tradelab.jar --main-class com.tradelab.Main -C build .

With no `--data` it runs on synthetic random bars so you can see everything working. Those
results mean nothing; load real data before drawing any conclusion.

    java -jar tradelab.jar list
    java -jar tradelab.jar markets
    java -jar tradelab.jar backtest    --market crypto   --data BTCUSD.csv --param fast=20 --param slow=100
    java -jar tradelab.jar backtest    --market us-stock --data AAPL.csv --adjusted
    java -jar tradelab.jar backtest    --market us-stock --data-dir sp_stocks/ --adjusted --cash 50000
    java -jar tradelab.jar optimize    --market us-stock --data-dir sp_stocks/ --adjusted --strategy donchian
    java -jar tradelab.jar walkforward --market futures-es --data ES.csv --cash 300000
    java -jar tradelab.jar backtest    --market us-stock --data SPY_5min.csv --session-only --flat-at-close
    java -jar tradelab.jar paper       --market us-stock --data AAPL.csv --adjusted

## Pointing it at a market

Every command takes `--market`, which sets the trading hours, time zone, costs and contract
rules. `java -jar tradelab.jar markets` lists the presets:

| Preset | For | Key rules |
| --- | --- | --- |
| `generic` (default) | anything | 24/7, 0.1% commission, 5 bp slippage, fractional size |
| `crypto` | crypto spot | same as generic |
| `us-stock` | US stocks and ETFs | 09:30-16:00 New York, whole shares, 0.005 per share (min 1), 1 cent tick, short borrow 0.5%/yr |
| `us-stock-fractional` | zero-commission brokers | fractional shares, no commission, no shorting |
| `forex` | spot FX | Sunday 17:00 to Friday 17:00 New York, cost in the spread, size in units |
| `futures-es`, `futures-nq` | CME E-minis | x50 / x20 multiplier, 0.25 tick, 2.50 per contract, one tick of slippage |

**Any other market** goes in a `.properties` file: start from the nearest preset and change
what differs. `markets/example-stock.properties` (a London-listed stock) and
`markets/example-futures.properties` (COMEX gold) are worked examples. Use them with
`--market markets/example-stock.properties`. Settings:

| Setting | Meaning |
| --- | --- |
| `timezone` | IANA zone, e.g. `America/New_York`, `Europe/London`, `Asia/Tokyo` |
| `hours` | `09:30-16:00`, or `24h`; an open later than the close runs overnight (`17:00-16:00`), and equal times (`17:00-17:00`) mean a 24-hour session rolling over at that time |
| `days` | `MON-FRI`, `SUN-FRI`, `ALL`, or a list like `MON,WED,FRI`. For overnight sessions, an evening counts only if the next day is also listed, so `SUN-FRI` opens Sunday evening and closes Friday afternoon |
| `commission-pct` | fraction of traded value |
| `commission-per-unit` | per share, coin or contract |
| `commission-per-order`, `commission-min` | flat charge per order, and the minimum per order |
| `slippage`, `slippage-ticks` | adverse fill as a fraction of price, plus whole ticks |
| `tick-size` | fills are rounded to this, always against you (0 = no rounding) |
| `lot-size` | orders are whole multiples of this (1 = whole shares; 0 = fractional) |
| `multiplier` | value of one point per contract (50 for ES, 1 for stocks) |
| `allow-short`, `borrow-rate` | whether shorting is allowed, and the yearly fee on short value |

Any setting can also be given as a flag to override the chosen market for one run, for example
`--market us-stock --commission-min 0.35 --borrow-rate 0.03`. Preset commissions are
placeholders that resemble common retail pricing: set your broker's.

## Data

`--data FILE` loads one symbol; repeat it, or use `--data-dir DIR`, for several (one symbol per
`.csv`, named after the file). The loader reads the exports of most sources as they are:

- TradingView, Yahoo Finance, Nasdaq.com, MetaTrader, broker and exchange downloads.
- Comma, semicolon or tab delimiters; quoted fields; `$1,234.50` and `1234,50` numbers.
- Column names matched from common aliases (`Date`, `Time`, `Close/Last`, `<CLOSE>`, `Adj Close`, ...);
  separate date and time columns are joined. Only a time and a close (or price) are required.
- Epoch seconds or milliseconds, ISO dates, `MM/DD/YYYY`, `YYYY.MM.DD`, `YYYYMMDD`. A timestamp
  with no zone is read in the market's time zone, so set `--market` (or `--timezone`) first.
- Newest-first files are reversed, duplicate timestamps keep the last row, and rows with missing
  prices (Yahoo's `null` rows) are skipped.
- `--adjusted` uses the `Adj Close` column to remove split and dividend jumps. Use it for stock
  data from Yahoo: without it a 4-for-1 split looks like a 75% crash.
- `--session-only` drops intraday bars outside the market's hours (pre-market, after-hours).

Annualized figures use bars per year measured from the data (about 252 for daily stocks, 365
for daily crypto); `--bars-per-year` overrides it.

## Several symbols and portfolios

With more than one symbol, `--cash` is split into equal sleeves, one per symbol, never
rebalanced, and results are shown per symbol and for the combined portfolio. `optimize` and
`anneal` score the combined portfolio, so they look for one parameter set that works across the
whole basket rather than one lucky chart. `walkforward` splits every symbol on the same date,
picks one parameter set on the earlier part and reports each symbol and the portfolio on the
later part. `paper` replays each symbol separately and checks it against the backtest.

## Adding a strategy

1. Create a class in `src/com/tradelab/strategy/` implementing `Strategy`. In `init` compute
   your indicators and, bar by bar, the position you want; `target(i)` returns it: +1 long,
   -1 short, 0 flat. `RsiReversion.java` is the template for rules that remember state.
2. Add one `register(...)` call in `StrategyRegistry.java` with its parameters and the grid to
   search.

That one class then works in the backtester, both optimizers and the execution loop.

## Live trading with Alpaca (`live`, `download`)

`live` runs any TradeLab strategy on live bars through an Alpaca account, on its own, with
safety limits and a web dashboard. It trades the **paper** account unless you add
`--real-money`. Nothing here has been run against Alpaca's real servers yet: it is tested against
a built-in simulated broker that imitates Alpaca's API as documented. Do your first runs on the
paper account and watch them.

    java -jar tradelab.jar live --demo                      # no account: simulated broker, fast clock
    java -jar tradelab.jar live --symbols SPY,QQQ --strategy sma_cross --timeframe 5Min --flat-at-close
    java -jar tradelab.jar live --symbols SPY --strategy pullback_h2l2 --flat-at-close --risk 0.005
    java -jar tradelab.jar live --symbols BTC/USD --strategy donchian --timeframe 1Hour --long-only
    java -jar tradelab.jar download --symbols SPY,QQQ --timeframe 5Min --start 2025-01-01 --out data/stocks

Setup: create a free Alpaca account, generate **paper** API keys, and put them in the environment
(`APCA_API_KEY_ID`, `APCA_API_SECRET_KEY`). Keys are never read from the command line or a file in
the project. Then open the dashboard at http://127.0.0.1:8787.

What the runner does every few seconds (`--poll-sec`):

1. Checks the kill switch and the daily loss limit.
2. Fetches newly completed bars (stocks: regular hours only; free accounts get the IEX feed).
3. On a bar that has just closed, asks the strategy what it wants.
4. Works orders until the account matches, and saves its state.

- **Target strategies** (`sma_cross`, `rsi_reversion`, `donchian`): when the target changes, the
  position is moved with market orders; a reversal is a close followed by an open. On first start
  it waits for the strategy's next change (`--enter-now` joins immediately).
- **Order strategies** (`pullback_h2l2`, `failed_breakout`, `wedge_reversal`): each signal becomes
  a stop entry with an attached stop-loss and target at the broker, using the same price levels
  and sizing code as the backtest. Unfilled entries are cancelled after one bar. If Alpaca refuses
  attached exits on a stop entry, the runner switches to sending the entry alone and placing the
  exits the moment it fills (a gap of up to one poll interval). Stocks only: Alpaca has no
  bracket orders for crypto.
- **Sizing** uses a fixed `--budget`, split equally across symbols, not the account's equity and
  not compounding. `--fraction` and `--risk` apply to each symbol's share.

Safety controls:

| Control | Flag | What happens |
| --- | --- | --- |
| Daily loss limit | `--max-daily-loss` (default 2% of budget) | When account equity is that far below the day's start, everything is closed and trading stops until the next day |
| Order size cap | `--max-order-value` (default one symbol's budget) | An order adding more than this is refused and an alert is raised; closing orders are never blocked |
| Kill switch | dashboard button, or a file named `KILL` in the state folder | Orders cancelled, positions closed, no trading until the file is removed |
| Startup check | `--adopt` to override | A symbol whose position is not what TradeLab left there is halted, not traded |
| Unprotected position | automatic | An order-strategy position with no resting exit gets a stop-loss placed and an alert |
| Alerts | `--alert-webhook URL` | Every alert is also posted to a Slack or Discord webhook |
| Real money | `--real-money` | Requires `--budget`, `--max-daily-loss` and `--max-order-value` to be given explicitly |

The daily loss limit watches the whole account's equity, including anything you trade by hand.

**Staying up.** The loop survives errors: reads are retried, failed cycles back off and alert
after three in a row, and orders carry ids so a dropped connection cannot double an order. State
lives in the state folder (`live-paper`, `live-real` or `live-demo`), so after a crash or restart
it carries on from the broker's actual positions and orders. `deploy/` has a restart loop for
Mac/Linux (`run-live.sh`) and Windows (`run-live.ps1`), and a systemd unit for a Linux server.
While the runner is down, attached stop-losses and targets stay at the broker, but target-strategy
positions are unmanaged and nothing new is decided.

The state folder also holds `events.log`, `equity.csv`, and `bars/SYMBOL_TF.csv`: the live bars
as received, ready to feed to `backtest` to compare live results with what the backtest says.

Differences from the backtest: fixed budget instead of compounding; with `--flat-at-close`
positions close `--flatten-min` (5) minutes before the bell, not at the final bar's close; live
bars from the free IEX feed differ slightly from full-market (SIP) history, which `download` uses
by default; fills are whatever the market gives.

Know before real money:

- US **pattern day trader** rules restrict margin accounts under $25,000 to a few day trades per
  week. An intraday strategy will hit that quickly; Alpaca then rejects orders.
- Market holidays and early closes are not known to TradeLab. On a half day, `--flat-at-close`
  acts on the normal closing time, which is too late.
- The dashboard has no login. It listens only on the machine it runs on; view it remotely through
  an SSH tunnel, never by opening the port.

`test/LiveCheck.java` runs the trader against the simulated broker through outages, restarts and
every safety control:

    javac -cp build -d /tmp/lc test/LiveCheck.java && java -cp build:/tmp/lc LiveCheck

## Price-action setups (order-based strategies)

Three setups in the style of Al Brooks's *Reading Price Charts Bar by Bar*. They are mechanical
approximations: the book relies on judgment about context that rules only partly capture, so a
backtest tests these rules, not the book.

| Strategy | Idea | Entry and exits |
| --- | --- | --- |
| `pullback_h2l2` | In a trend (20-bar EMA rising), a two-legged pullback to the EMA sets up a "High 2" (mirror: "Low 2") | Buy stop one tick above the signal bar, stop one tick below it, target a multiple of the risk |
| `failed_breakout` | In a range (flat EMA), price pokes just beyond the range and closes back inside on a reversal bar | Enter beyond the reversal bar away from the breakout, stop beyond the breakout extreme |
| `wedge_reversal` | Three pushes to successively higher swing highs (or lower lows), then a reversal bar | Enter beyond the reversal bar, stop beyond the third push |

    java -jar tradelab.jar backtest    --strategy pullback_h2l2 --market futures-es --data ES_5min.csv --session-only --flat-at-close --cash 100000 --fraction 20
    java -jar tradelab.jar walkforward --strategy failed_breakout --market us-stock --data SPY_5min.csv --session-only --flat-at-close
    java -jar tradelab.jar paper       --strategy wedge_reversal --market us-stock --data SPY_5min.csv --session-only --flat-at-close

These run on a separate order engine (`BracketEngine`), one position at a time:

- **Sizing by risk.** Quantity is set so that hitting the stop loses `--risk` of equity (default
  1%), capped at `--fraction` of equity in notional. For futures, raise `--fraction` (for example
  20) because one contract's notional far exceeds a small account; margin is not modeled.
- **Stop orders** (entries and protective stops) fill at their level, or at the open if the bar
  gaps through it, then take the market's slippage and tick rounding.
- **Targets** are limit orders: they fill at their price with no slippage, and only if price
  trades at least one tick through them. A touch does not count.
- **Inside one bar** the order of prices is unknown. `--intrabar worst` (default) tries both
  plausible paths and keeps the one that leaves less money, so a bar that hits both stop and
  target counts as a loss. `--intrabar path` assumes open-low-high-close for up bars and
  open-high-low-close for down bars.
- An unfilled entry is cancelled after one bar. `--max-hold N` exits at the close after N bars;
  `--flat-at-close` exits at each session's last bar.

Things to know before trusting a result:

- On markets with no tick size (`generic`, `crypto`) there is no one-tick offset and a target
  touch counts as a fill, which is slightly optimistic. Add `--tick-size 0.01` (or the real tick).
- Order levels are rounded to the market's tick grid, so with off-grid prices (split-adjusted
  data) a level can sit up to half a tick from the raw signal level.
- The setups' moving average, ATR, swing points and pullback counts run straight across
  overnight gaps, so early-session signals on intraday data can rest on the previous day's bars.
- With `--flat-at-close`, working entry orders are cancelled before the session's last bar.
- Worst-case mode chooses between the two standard paths through a bar. It is conservative, not
  a guaranteed lower bound.

To write your own, implement `OrderStrategy`: return a `Bracket` (side, entry level, stop level,
target) from `signal(i)` and register it. Compute signals in a forward loop that never reads past
bar i. `paper` re-runs the strategy on growing history bar by bar, so if `paper` and `backtest`
disagree, the strategy is looking ahead. `PriceAction.java` has the building blocks: bar shape,
High/Low pullback counts, swing pivots.

`test/BracketCheck.java` checks every fill rule and the pullback count on hand-built bars:

    javac -cp build -d /tmp/bc test/BracketCheck.java && java -cp build:/tmp/bc BracketCheck

## How it is laid out

    core/        Bar, Series, CSV loader, Instrument + Session (market rules), Account, Sizing,
                 Backtester, Portfolio, Result metrics
    indicators/  SMA, EMA, RSI, ATR, rolling high/low
    strategy/    Strategy interface, three examples, StrategyRegistry
    optimize/    BruteForceOptimizer, SimulatedAnnealingOptimizer, BasketEvaluator, objectives
    markets/     example market definition files
    templates/   starting points for live trading: adapters stubbed out, runners wired up
    exec/        Broker interface, PaperBroker, BarFeed, LiveRunner
    updown/      binary Up/Down markets: HAR model, Student-t pricer, engine, paper venue
    live/        Alpaca client, live trading loop, safety controls, dashboard, simulated broker
    deploy/      scripts that keep the live runner up on a server
    Main.java    command line

## Rules the simulation follows

- A strategy sees a bar only after it closes. Orders fill at the next bar's open.
- Every fill pays the market's slippage, is rounded to its tick size against you, and pays its
  commission (percentage, per unit and per order, with the minimum applied).
- Position size is `--fraction` of equity, decided at the signal bar's close and rounded down to
  whole lots. If one lot costs more than that (one ES contract is about 50 x the index), the
  signal is skipped and the run says how many were. Raise `--cash`, or set `--fraction` above 1
  for leverage. Futures are booked at full notional; margin and margin calls are not modeled.
- Short positions pay `borrow-rate` per year on their value, for as long as they are held.
- `--flat-at-close` (intraday bars only; it is ignored with a note on daily bars) closes any
  position at the close of the last bar of each session and trades only inside the session:
  nothing opens on the last bar or on pre-market and after-hours bars, so nothing is held
  overnight. Exchange holidays and early closes are not in the session rules; on a half day the
  position is closed on the first bar after the usual closing time, or at the next day's first
  bar if the data stops at the early close.
- A reversal (long to short or back) is one order: one commission and one minimum, split
  between the closing and opening legs.
- The backtester and the paper broker share `Account` and `Sizing`, so `paper` reproduces
  `backtest` to the cent on the same data. That is the check to rerun after changing the engine.

## Going live

Execution currently runs against `PaperBroker` only. To trade a real account, implement two
interfaces in `exec/`:

- `Broker`: `submitMarketOrder`, `position`, `equity`, calling your broker's API (and
  `submitMarketOnClose` if you use `--flat-at-close`).
- `BarFeed`: `next()` blocks until the next bar completes and returns it.

Pass both to `LiveRunner` in place of the paper versions. `templates/LiveBarTrading.java` is a
compiling starting point with both adapters stubbed out and the runner wired up. Before real
money, a live adapter also needs things the paper broker does not model: order rejections and
partial fills, reconnects, position reconciliation on restart, and a hard loss limit.

For Alpaca none of this needs writing: the `live` command above is a complete runner for both
kinds of strategy. The interfaces and template are for connecting a different broker.

## Binary "Up or Down" markets (`updown/`)

A second engine for short-dated binary contracts: "will BTC be at or above its opening level
K when this 15-minute market closes?" Each contract pays 1 if right and 0 if wrong.

The model:

1. **HAR volatility.** Realized variance over the last 1, 5 and 15 minutes (sums of squared
   log returns) forecasts the variance of the return over the time left, tau:
   `ln(rate) = b0 + b1 ln RV1 + b5 ln RV5 + b15 ln RV15 + b_tau ln tau`, `v_tau = rate * tau`.
   Variances are per-second rates so one set of coefficients covers every tau. The `ln tau`
   term is an addition to the textbook form; it lets longer horizons revert toward average
   volatility. A per-horizon smearing factor removes the bias from exponentiating a log fit.
2. **Student-t valuation.** `p_Up = 1 - T_nu[(ln(K/S) - mu_tau) / s_tau]` with
   `s_tau = sqrt(v_tau (nu-2)/nu)` so the distribution's variance equals `v_tau`, and
   `mu_tau = -v_tau/2`. `nu` is fitted by maximum likelihood. Down is `1 - p_Up`.
3. **Entry.** Every `--step-sec` while tau is between `--min-tau` and `--max-tau`, compare each
   side's probability with its ask plus fee. Buy the side with the bigger edge if that edge is at
   least `--min-edge`. Hold to settlement.

Commands:

    java -jar tradelab.jar updown-fit       --ticks btc_1s.csv --model-out har.properties
    java -jar tradelab.jar updown-calibrate --ticks btc_1s.csv
    java -jar tradelab.jar updown-backtest  --ticks btc_1s.csv --quotes quotes.csv --trades-out trades.csv
    java -jar tradelab.jar updown-optimize  --ticks btc_1s.csv --quotes quotes.csv [--method anneal]
    java -jar tradelab.jar updown-paper     --ticks btc_1s.csv --quotes quotes.csv

With no `--ticks`, all of them run on synthetic data (see below).

**Ticks** (`--ticks`): `time,price`, oldest first, ideally one per second. Time can be epoch
seconds, epoch milliseconds or ISO-8601 (UTC if no zone). Use the price source your venue
settles against. Otherwise settlement and K will not match the venue.

**Quotes** (`--quotes`): `time,market_start,up_ask,down_ask` plus optional `up_size`,
`down_size`, `strike`. `market_start` identifies the market by its open time. `strike` is the
venue's own K; without it, K is the last tick at or before the open. Without sizes, unlimited
depth is assumed, which flatters results. Quotes older than `--quote-max-age-ms` (5000) are
ignored.

**You need historical contract prices to test entries.** Without `--quotes`, only
`updown-fit` and `updown-calibrate` run. Calibration is the first test to pass on real data.
It scores the model's probabilities against real outcomes (Brier score and log loss) next to a
naive last-hour-volatility baseline and, if quotes exist, the market's own mid price. A model
that does not score better than the market mid has no edge to trade, whatever a backtest says.

The backtest report groups trades by modeled edge. If realized edge does not rise along with
modeled edge, the model's "edge" is mostly its own error.

Splits: `updown-backtest` fits the HAR model on the first `--fit-share` (0.5) of the ticks and
trades the rest. `updown-optimize` fits on the first 40%, tunes `min-edge`, `min-tau` and
`max-tau` on the next 30%, and reports the chosen rules on the last 30%. Only that last figure
is an honest estimate. `--model FILE` skips fitting and trades the whole tape, so the file must
come from a fit on earlier data. In live trading, refit regularly (daily, say) on recent data.

Options (defaults in brackets): `--market-minutes` 15, `--step-sec` 10, `--min-tau` and
`--max-tau` (1/15 and 2/3 of the market length: 60 and 600 for 15 minutes), `--min-edge` 0.03,
`--max-entries` 1 per market, `--contracts` 100 or `--kelly F` (fraction of the Kelly stake),
`--max-contracts` 1000, `--cash` 10000, `--fee-rate` 0.07, `--fee-round` 0.01,
`--settle-avg-sec` 0, `--latency-ms` 500, `--tie up|down`, `--drift-per-sec` 0.

**Settlement rule.** By default K is the last price at the open and the market settles on the
last price at the close. Some venues use averages instead: set `--settle-avg-sec 60` when both
K and the settlement value are the 60-second average before the open and before the close. The
model then forecasts over a horizon 2/3 of the window shorter (an average moves less than the
final price), and `--min-tau` must be at least the window. Read the venue's contract rules to
see which applies; getting this wrong mislabels outcomes near K.

**Fees** are `fee-rate * contracts * p * (1 - p)`, rounded up per order to `--fee-round`
dollars (`FeeModel.java`). The defaults reproduce the general taker formula Kalshi publishes
(checked against its fee table in `test/MathCheck.java`). Venues change fees and other venues
use different formulas, so set this from the venue's current schedule before trusting any
number. Paper orders are fill-or-kill limits at the quoted ask, checked `--latency-ms` after
sending.

The model is fitted for horizons up to 15 minutes; longer markets print a warning. Decision
points where any volatility window shows no price movement at all (stale ticks) are skipped.

**Any underlying, including stocks.** The engine prices whatever the tick file holds. For an
underlying that closes overnight, pass its market (`--market us-stock`, a file, or just
`--timezone`): timestamps without a zone are read in that zone, and markets that do not fit
inside one session are skipped. A gap in ticks longer than `--gap-reset-sec` (300) restarts the
volatility windows, so the overnight jump is never counted as a 1-second return and the first
15 minutes of each session are used only to warm up. `--market-offset-min` shifts the market
schedule (markets open at multiples of the length after that offset from midnight UTC).

### Synthetic data

Synthetic BTC has stochastic volatility (2-minute and 1-hour components) and fat tails. The
synthetic order book is deliberately hard to beat: it prices every contract from the true
hidden volatility, then adds random mispricing (`--market-noise`, default 0.03), a half-spread
(`--spread`, 0.01) and rounding to the cent. Any profit on it comes only from picking off that
noise. Measured on 60-day runs (`--days 60`, three seeds): with the default noise the strategy
makes 1 to 2 cents per contract while its own estimate says 5, and only one seed in three is
clearly distinguishable from zero. With `--market-noise 0` it loses 1.3 to 1.6 cents per
contract, about the spread plus fees; with spread and fees also set to zero it makes nothing.
That is the pattern an engine with no look-ahead should show. It also shows the modeled edge
overstates the real one even here, and that 14-day runs (the default) are too short to trust:
they swing between about +2 and +6 cents per contract.

### Going live

`UpDownEngine` is the only trading loop. Backtest and paper drive it with a replayed
`PriceFeed` and a `PaperVenue`. For live trading, implement `PriceFeed` (live ticks from the
settlement source) and `UpDownVenue` (quotes, the venue's K, limit orders and fills) against
the venue's API, then call `engine.run(feed)`. `templates/LiveUpDownTrading.java` is a
compiling starting point with both adapters stubbed out and every `UpDownConfig` setting
labeled with its command-line flag. A real adapter also needs authentication,
partial fills, reconnects, restart recovery and a daily loss limit. Check that the venue is
legally available to you before connecting an account.

`test/MathCheck.java` checks the t and normal CDFs against table values:

    javac -cp build -d /tmp/mc test/MathCheck.java && java -cp build:/tmp/mc MathCheck

## What it does not do

Bar strategies: no portfolio rebalancing or cross-symbol signals (each symbol trades in its own
sleeve), no currency conversion (each symbol's P&L is in its own price currency, so a mixed-
currency portfolio total is not meaningful), no margin calls, no dividends paid on held
positions (use `--adjusted` prices instead), and no funding costs on perpetual futures. Order-
based strategies hold one position at a time with a fixed stop and target: no trailing stops,
scaling in or out, or partial exits yet.

Optimizers report the best fit to the past. A strong backtest is not evidence of future
profit; use `walkforward` and paper trading before trusting any parameter set. This is
software, not financial advice.
