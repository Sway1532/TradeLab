package com.tradelab.exec;

import com.tradelab.core.Bar;

/**
 * The only thing the live runner knows about a broker. To trade for real, implement this
 * against your broker's API (Alpaca, Interactive Brokers, an exchange) and pass it to
 * {@link LiveRunner} in place of {@link PaperBroker}. Nothing else changes.
 */
public interface Broker {
    /** Submits a market order. {@code qty} is signed: positive buys, negative sells. Returns an order id. */
    String submitMarketOrder(String symbol, double qty);

    /**
     * Submits an order to fill at the current session's closing price. Used only with
     * flat-at-close; a real adapter would send a market-on-close order.
     */
    default String submitMarketOnClose(String symbol, double qty) {
        throw new UnsupportedOperationException("This broker adapter does not support market-on-close orders");
    }

    /** Current signed position in the symbol. */
    double position(String symbol);

    /** Account equity, marked to the latest price. */
    double equity();

    /**
     * Called by the runner with each new bar before the strategy sees it. A simulated broker
     * uses it to fill resting orders; a real broker adapter can ignore it.
     */
    default void onBar(String symbol, Bar bar) {}
}
