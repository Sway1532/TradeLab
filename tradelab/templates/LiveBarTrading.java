import com.tradelab.core.Bar;
import com.tradelab.core.Instrument;
import com.tradelab.exec.BarFeed;
import com.tradelab.exec.Broker;
import com.tradelab.exec.LiveRunner;
import com.tradelab.strategy.Strategy;
import com.tradelab.strategy.StrategyRegistry;

import java.util.Map;

/**
 * TEMPLATE: run a target-position strategy (sma_cross, rsi_reversion, donchian) on live bars
 * through a real broker. Fill in the two adapter classes, then:
 *
 *   javac -cp tradelab.jar -d build-live templates/LiveBarTrading.java
 *   java  -cp tradelab.jar:build-live LiveBarTrading
 *
 * Point the broker at a PAPER account first (for example Alpaca's paper endpoint, or IB Gateway
 * logged into a paper account) and leave it there until paper results match the backtest.
 * Keep API keys in environment variables, never in this file.
 */
public class LiveBarTrading {

    /** Delivers each COMPLETED bar. next() must block until the bar closes. */
    static final class MyBarFeed implements BarFeed {
        @Override public Bar next() throws InterruptedException {
            // TODO: subscribe to your data source's bar stream (or poll its bars endpoint once per
            // bar interval), wait for the bar to close, and return it:
            //   return new Bar(isoTime, epochMs, open, high, low, close, volume);
            // Return null to stop the runner.
            throw new UnsupportedOperationException("connect MyBarFeed to a data source");
        }
    }

    /** Sends orders to the broker and reports position and equity. */
    static final class MyBroker implements Broker {
        @Override public String submitMarketOrder(String symbol, double qty) {
            // TODO: POST a market order (qty > 0 buy, < 0 sell); return the broker's order id.
            throw new UnsupportedOperationException("connect MyBroker to a broker API");
        }

        @Override public String submitMarketOnClose(String symbol, double qty) {
            // TODO: only needed with flat-at-close: send a market-on-close order (or a market order
            // a few seconds before the close).
            throw new UnsupportedOperationException("market-on-close not implemented");
        }

        @Override public double position(String symbol) {
            // TODO: read the signed position from the broker (positions endpoint), not a local copy.
            throw new UnsupportedOperationException();
        }

        @Override public double equity() {
            // TODO: read account equity from the broker.
            throw new UnsupportedOperationException();
        }
    }

    public static void main(String[] args) throws Exception {
        String symbol = "SPY";
        Instrument market = Instrument.resolve("us-stock", Map.of());          // same --market you tested with
        Strategy strategy = (Strategy) StrategyRegistry.get("sma_cross").factory()
                .apply(Map.of("fast", 20.0, "slow", 100.0));                     // the parameters walkforward chose
        long barMs = 5 * 60_000L;                                              // bar length of the live feed

        LiveRunner runner = new LiveRunner(symbol, strategy, new MyBroker(), new MyBarFeed(),
                1.0,          // --fraction
                true,         // shorting allowed (false = --long-only)
                market,
                true,         // --flat-at-close
                barMs,
                System.out::println);
        runner.run();
    }
}
