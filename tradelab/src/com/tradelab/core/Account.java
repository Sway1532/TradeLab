package com.tradelab.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Cash, position and fill accounting for one instrument. The backtester and the paper broker
 * both use this class, so a strategy sees identical costs in research and in paper trading.
 *
 * Quantities are in units of the instrument (shares, coins, contracts). Cash moves by
 * quantity x price x multiplier, so futures are booked at full notional: equity stays correct,
 * but no margin or margin calls are modeled.
 */
public final class Account {
    private final Instrument ins;
    private double cash;
    private double qty;
    private double entryPrice;
    private double entryCost;     // commissions and borrow fees charged to the open position
    private String entryTime;
    private double feesPaid, borrowPaid;
    private final List<Trade> trades = new ArrayList<>();

    public Account(double cash, Instrument ins) {
        this.cash = cash;
        this.ins = ins;
    }

    public double cash() { return cash; }
    public double qty() { return qty; }
    public List<Trade> trades() { return trades; }
    public double feesPaid() { return feesPaid; }
    public double borrowPaid() { return borrowPaid; }
    public double equity(double markPrice) { return cash + qty * markPrice * ins.multiplier(); }

    /** Charges short-borrow interest for holding the current position for the given time. */
    public void accrueBorrow(double markPrice, double years) {
        if (qty >= 0 || ins.borrowRate() <= 0 || years <= 0) return;
        double fee = -qty * markPrice * ins.multiplier() * ins.borrowRate() * years;
        cash -= fee;
        entryCost += fee;
        borrowPaid += fee;
    }

    /** Executes a signed quantity at a reference price, applying slippage, tick rounding and commission. Returns the fill price. */
    public double fill(double delta, double refPrice, String time) {
        if (delta == 0) return refPrice;
        return fillAt(delta, ins.fillPrice(refPrice, Math.signum(delta)), time);
    }

    /** Executes at exactly this price (a limit order filled at its limit): commission, no slippage. */
    public double fillAt(double delta, double px, String time) {
        if (delta == 0) return px;
        double fee = ins.commission(delta, px);
        double after = qty + delta;
        if (qty != 0 && Math.abs(after) > 1e-12 && Math.signum(after) != Math.signum(qty)) {
            // A flip (long to short or back) is one order at one price with one commission,
            // booked as a close followed by an open with the commission split by size.
            double closeShare = Math.abs(qty / delta);
            book(-qty, px, fee * closeShare, time);
            book(after, px, fee * (1 - closeShare), time);
        } else book(delta, px, fee, time);
        return px;
    }

    private void book(double delta, double px, double fee, String time) {
        double after = qty + delta;
        double m = ins.multiplier();
        cash -= delta * px * m + fee;
        feesPaid += fee;
        if (qty == 0) {
            entryPrice = px;
            entryCost = fee;
            entryTime = time;
            qty = delta;
        } else if (Math.abs(after) < 1e-12) {
            double pnl = qty * (px - entryPrice) * m - entryCost - fee;
            trades.add(new Trade(entryTime, time, qty, entryPrice, px, pnl));
            qty = 0;
        } else if (Math.signum(delta) == Math.signum(qty)) {
            // Adding to a position: blend the entry price.
            entryPrice = (entryPrice * qty + px * delta) / after;
            entryCost += fee;
            qty = after;
        } else {
            // Partial close: book the closed slice as its own trade.
            double closed = -delta;
            double share = closed / qty;
            double pnl = closed * (px - entryPrice) * m - entryCost * share - fee;
            trades.add(new Trade(entryTime, time, closed, entryPrice, px, pnl));
            entryCost *= (1 - share);
            qty = after;
        }
    }
}
