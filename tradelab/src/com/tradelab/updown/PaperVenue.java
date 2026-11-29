package com.tradelab.updown;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Simulated venue. An order reaches the book latencyMs after it is sent and is checked against
 * the quote at that moment: if the ask is still at or below the limit it fills at that ask, up to
 * the size shown; otherwise it is cancelled. Fees come from the fee model. No money moves.
 */
public final class PaperVenue implements UpDownVenue {
    private record Pending(long id, long market, Side side, double qty, double limit, long fillAt) {}

    private final QuoteSource quotes;
    private final FeeModel fees;
    private final long latencyMs, marketMs;
    private final List<Pending> pending = new ArrayList<>();
    private long nextId = 1;

    public PaperVenue(QuoteSource quotes, FeeModel fees, long latencyMs, long marketMs) {
        this.quotes = quotes;
        this.fees = fees;
        this.latencyMs = latencyMs;
        this.marketMs = marketMs;
    }

    @Override public Quote quote(long marketStart, long now) { return quotes.at(marketStart, now); }

    @Override public double strike(long marketStart) { return quotes.strike(marketStart); }

    @Override public long submit(long marketStart, Side side, double qty, double limitPrice, long now) {
        long id = nextId++;
        pending.add(new Pending(id, marketStart, side, qty, limitPrice, now + latencyMs));
        return id;
    }

    @Override public List<Fill> poll(long now) {
        if (pending.isEmpty()) return List.of();
        List<Fill> out = new ArrayList<>();
        Iterator<Pending> it = pending.iterator();
        while (it.hasNext()) {
            Pending p = it.next();
            if (p.fillAt > now) continue;
            it.remove();
            Quote q = p.fillAt <= p.market + marketMs ? quotes.at(p.market, p.fillAt) : null;
            if (q == null) continue;
            double ask = p.side == Side.UP ? q.upAsk() : q.downAsk();
            double size = p.side == Side.UP ? q.upSize() : q.downSize();
            if (ask > p.limit + 1e-9 || size < 1) continue;
            double qty = Math.floor(Math.min(p.qty, size));
            out.add(new Fill(p.id, p.market, p.side, qty, ask, fees.total(qty, ask), p.fillAt));
        }
        return out;
    }
}
