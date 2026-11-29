package com.tradelab.exec;

import com.tradelab.core.Account;
import com.tradelab.core.Bar;
import com.tradelab.core.Instrument;
import com.tradelab.core.Times;
import com.tradelab.core.Trade;

import java.util.ArrayList;
import java.util.List;

/**
 * Simulated broker for one symbol. Market orders rest until the next bar and fill at its open;
 * market-on-close orders fill at the current bar's close. Costs, tick rounding, lot sizes and
 * short borrow follow the same {@link Account} rules the backtester uses. No real money moves.
 */
public final class PaperBroker implements Broker {
    public record Fill(String orderId, String time, double qty, double price) {}

    private final Account account;
    private final List<Fill> fills = new ArrayList<>();
    private final List<double[]> pending = new ArrayList<>(); // {orderNumber, qty}
    private double lastPrice = Double.NaN;
    private long lastEpoch = Long.MIN_VALUE;
    private String lastTime;
    private int nextOrder = 1;

    public PaperBroker(double cash, Instrument instrument) {
        this.account = new Account(cash, instrument);
    }

    @Override public String submitMarketOrder(String symbol, double qty) {
        int id = nextOrder++;
        pending.add(new double[]{id, qty});
        return "paper-" + id;
    }

    @Override public String submitMarketOnClose(String symbol, double qty) {
        String id = "paper-" + nextOrder++;
        double px = account.fill(qty, lastPrice, lastTime);
        fills.add(new Fill(id, lastTime, qty, px));
        return id;
    }

    @Override public double position(String symbol) { return account.qty(); }

    @Override public double equity() {
        return Double.isNaN(lastPrice) ? account.cash() : account.equity(lastPrice);
    }

    @Override public void onBar(String symbol, Bar bar) {
        if (lastEpoch != Long.MIN_VALUE) account.accrueBorrow(lastPrice, (bar.epochMs() - lastEpoch) / Times.YEAR_MS);
        for (double[] o : pending) {
            double px = account.fill(o[1], bar.open(), bar.time());
            fills.add(new Fill("paper-" + (int) o[0], bar.time(), o[1], px));
        }
        pending.clear();
        lastPrice = bar.close();
        lastEpoch = bar.epochMs();
        lastTime = bar.time();
    }

    /** Closes any open position immediately at the last seen price. */
    public void flatten(String time) {
        pending.clear();
        if (account.qty() != 0) {
            double qty = -account.qty();
            double px = account.fill(qty, lastPrice, time);
            fills.add(new Fill("paper-" + nextOrder++, time, qty, px));
        }
    }

    public List<Fill> fills() { return fills; }
    public List<Trade> trades() { return account.trades(); }
}
