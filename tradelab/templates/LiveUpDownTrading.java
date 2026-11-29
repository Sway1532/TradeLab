import com.tradelab.core.Instrument;
import com.tradelab.updown.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * TEMPLATE: run the Up/Down engine on live prices against a prediction-market venue.
 * Fill in the two adapters, then:
 *
 *   javac -cp tradelab.jar -d build-live templates/LiveUpDownTrading.java
 *   java  -cp tradelab.jar:build-live LiveUpDownTrading
 *
 * Start with the venue's demo environment (Kalshi has one, with separate demo API keys), or
 * make submit() record orders without sending them. Keep keys in environment variables.
 */
public class LiveUpDownTrading {

    /** Streams the underlying's price from the venue's settlement source. */
    static final class MyPriceFeed implements PriceFeed {
        @Override public Tick next() throws InterruptedException {
            // TODO: read the next price from a websocket (or poll once a second) and return
            //   new Tick(epochMs, price);   null stops the engine.
            throw new UnsupportedOperationException("connect MyPriceFeed to the settlement source");
        }
    }

    /** Quotes, strike, orders and fills for the venue's Up/Down markets. */
    static final class MyVenue implements UpDownVenue {
        @Override public Quote quote(long marketStart, long now) {
            // TODO: find the market that opened at marketStart and return its best asks and sizes:
            //   new Quote(now, upAsk, downAsk, upSize, downSize)
            // If the book is quoted in Yes terms: upAsk = best Yes ask, downAsk = 1 - best Yes bid.
            // Return null if there is no fresh quote.
            throw new UnsupportedOperationException();
        }

        @Override public double strike(long marketStart) {
            // TODO: the market's reference level K from the venue, or Double.NaN to let the engine
            // use the underlying price at the open.
            return Double.NaN;
        }

        @Override public long submit(long marketStart, Side side, double qty, double limitPrice, long now) {
            // TODO: send a limit buy at limitPrice that cannot rest on the book (fill-or-kill or
            // immediate-or-cancel). Return a numeric id you can match to fills.
            throw new UnsupportedOperationException();
        }

        @Override public List<Fill> poll(long now) {
            // TODO: return fills since the last call (from the venue's fills endpoint or a fill
            // websocket channel), each with its price and the fee actually charged.
            return List.of();
        }
    }

    public static void main(String[] args) throws Exception {
        HarModel model = HarModel.load(Path.of("har.properties"));   // from updown-fit --model-out
        Instrument underlying = Instrument.resolve("crypto", Map.of());
        UpDownConfig cfg = new UpDownConfig(
                15 * 60_000L,      // --market-minutes 15
                10_000L,           // --step-sec 10
                60, 600,           // --min-tau, --max-tau
                0.03,              // --min-edge
                1,                 // --max-entries
                10, 0, 10,         // --contracts, --kelly, --max-contracts: start tiny
                1_000,             // bankroll the engine may use
                0.07, 0.01,        // --fee-rate, --fee-round
                60,                // --settle-avg-sec (Kalshi 15-minute BTC: 60)
                0,                 // --drift-per-sec
                true,              // --tie up
                0,                 // latency: ignored by a real venue
                underlying.session(),
                0,                 // --market-offset-min
                300_000L);         // --gap-reset-sec 300
        UpDownEngine engine = new UpDownEngine(model, cfg, new MyVenue(), System.currentTimeMillis(), System.out::println);
        System.out.println(engine.run(new MyPriceFeed()).report());
    }
}
