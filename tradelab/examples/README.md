Synthetic sample files in common export formats, for trying the loader. The prices are random,
not real market data.

- yahoo-format.csv: Yahoo Finance daily export with Adj Close, a 4-for-1 split and a null row.
  Try: java -jar tradelab.jar backtest --market us-stock --data examples/yahoo-format.csv --adjusted
- nasdaq-format.csv: Nasdaq.com export, newest first, MM/DD/YYYY dates and $ prices.
- metatrader-5min.csv: MetaTrader tab-separated 5-minute bars with extended hours.
  Try: java -jar tradelab.jar backtest --market us-stock --data examples/metatrader-5min.csv --session-only --flat-at-close
