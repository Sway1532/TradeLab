package com.tradelab.updown;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The trading cycle, shared by backtest, paper and live trading.
 *
 * For each underlying tick:
 *   1. apply any fills the venue reports;
 *   2. if the current market has closed, settle it: Up wins if the settlement value (last price
 *      at or before the close, or the average of the final settleAvgSec seconds) is above K, or
 *      equal to K when tieUp is set; each contract pays 1 or 0;
 *   3. open the next market, with K from the venue or else computed the same way at the open;
 *   4. every stepMs, while the remaining time tau is inside [minTau, maxTau]:
 *      forecast v_tau with the HAR model, value Up and Down with the Student-t,
 *      compare each with its ask plus fee, and buy the side with the larger edge if that edge
 *      is at least minEdge. Positions are held to settlement.
 */
public final class UpDownEngine {
    private record Decision(double pModel, double tauSec) {}

    private final HarModel model;
    private final UpDownConfig cfg;
    private final UpDownVenue venue;
    private final FeeModel fees;
    private final Consumer<String> log;
    private final long tradeFrom;
    private final RollingRV rv;
    private final SettleAverager settleValue;

    private long curStart = Long.MIN_VALUE, lastTime = Long.MIN_VALUE, lastDecision = Long.MIN_VALUE;
    private double strike = Double.NaN;
    private boolean tradable;
    private int entries;
    private Side held;
    private final List<UpDownVenue.Fill> open = new ArrayList<>();
    private final Map<Long, Decision> decisions = new HashMap<>();
    private final List<BinaryTrade> trades = new ArrayList<>();
    private double cash, peak, maxDrawdown;
    private int markets, decisionCount, orders;

    /** @param tradeFrom no market that opens before this time is traded (ticks before it only warm up the model) */
    public UpDownEngine(HarModel model, UpDownConfig cfg, UpDownVenue venue, long tradeFrom, Consumer<String> log) {
        this.model = model;
        this.cfg = cfg;
        this.venue = venue;
        this.fees = cfg.fees();
        this.tradeFrom = tradeFrom;
        this.log = log;
        this.cash = this.peak = cfg.cash();
        this.settleValue = new SettleAverager(cfg.settleAvgSec());
        this.rv = new RollingRV(HarModel.W15, cfg.gapResetMs());
    }

    public UpDownResult run(PriceFeed feed) throws InterruptedException {
        PriceFeed.Tick k;
        while ((k = feed.next()) != null) onTick(k.time(), k.price());
        return finish();
    }

    public void onTick(long t, double price) {
        if (t < lastTime) throw new IllegalArgumentException("ticks out of order at " + Times.iso(t));
        for (UpDownVenue.Fill f : venue.poll(t)) applyFill(f);
        if (curStart != Long.MIN_VALUE && t > curStart + cfg.marketMs()) settle();
        long start = cfg.marketStart(t);
        if (start != curStart) openMarket(start);
        rv.add(t, price);
        settleValue.add(t, price);
        lastTime = t;
        maybeTrade(t, price);
    }

    private void openMarket(long start) {
        curStart = start;
        entries = 0;
        held = null;
        lastDecision = Long.MIN_VALUE;
        double k = venue.strike(start);
        if (!Double.isNaN(k)) {
            strike = k;
            tradable = true;
        } else {
            // Compute K from our own ticks, if they run close enough to the open to stand in for it.
            strike = settleValue.value(start);
            tradable = lastTime != Long.MIN_VALUE && start - lastTime <= 5_000 && !Double.isNaN(strike);
        }
        tradable &= start >= tradeFrom && cfg.inSession(start);
        if (tradable) markets++;
    }

    private void maybeTrade(long t, double spot) {
        if (!tradable || entries >= cfg.maxEntries() || !rv.warm(t)) return;
        if (lastDecision != Long.MIN_VALUE && t - lastDecision < cfg.stepMs()) return;
        double tau = (curStart + cfg.marketMs() - t) / 1000.0;
        if (tau < cfg.minTauSec() || tau > cfg.maxTauSec()) return;
        lastDecision = t;
        double rv1 = rv.rv(t, HarModel.W1), rv5 = rv.rv(t, HarModel.W5), rv15 = rv.rv(t, HarModel.W15);
        // The model was never fitted on dead-flat windows; it has nothing sensible to say about them.
        if (!HarModel.usable(rv1, rv5, rv15)) return;
        decisionCount++;

        double tauEff = cfg.effectiveTau(tau);
        double v = model.variance(rv1, rv5, rv15, tauEff);
        double pUp = UpDownPricer.pUp(spot, strike, v, model.nu, cfg.driftPerSec() * tauEff);
        Quote q = venue.quote(curStart, t);
        if (q == null) return;

        double costUp = q.upAsk() + fees.perContract(q.upAsk());
        double costDn = q.downAsk() + fees.perContract(q.downAsk());
        double edgeUp = pUp - costUp, edgeDn = (1 - pUp) - costDn;
        Side side = edgeUp >= edgeDn ? Side.UP : Side.DOWN;
        double edge = Math.max(edgeUp, edgeDn);
        if (edge < cfg.minEdge() || (held != null && held != side)) return;

        double cost = side == Side.UP ? costUp : costDn;
        double ask = side == Side.UP ? q.upAsk() : q.downAsk();
        double qty = cfg.kelly() > 0 ? Math.floor(cfg.kelly() * (edge / (1 - cost)) * cash / cost) : cfg.contracts();
        qty = Math.floor(Math.min(qty, Math.min(cfg.maxContracts(), Math.min(side == Side.UP ? q.upSize() : q.downSize(), cash / cost))));
        if (qty < 1) return;

        long id = venue.submit(curStart, side, qty, ask, t);
        decisions.put(id, new Decision(side == Side.UP ? pUp : 1 - pUp, tau));
        orders++;
        entries++;
        held = side;
        log.accept(String.format("%s  K %.2f  S %.2f  tau %4.0fs  p_up %.3f  ask up %.2f down %.2f  -> buy %s x%.0f @ %.2f (edge %+.3f)",
                Times.iso(t), strike, spot, tau, pUp, q.upAsk(), q.downAsk(), side, qty, ask, edge));
    }

    private void applyFill(UpDownVenue.Fill f) {
        cash -= f.qty() * f.price() + f.fee();
        open.add(f);
    }

    private void settle() {
        if (!open.isEmpty()) {
            double close = settleValue.value(curStart + cfg.marketMs());
            boolean upWins = close > strike || (close == strike && cfg.tieUp());
            for (UpDownVenue.Fill f : open) {
                boolean won = (f.side() == Side.UP) == upWins;
                double payout = won ? f.qty() : 0;
                cash += payout;
                Decision d = decisions.remove(f.orderId());
                double pnl = payout - f.qty() * f.price() - f.fee();
                trades.add(new BinaryTrade(f.marketStart(), f.time(), f.side(), d.tauSec(), d.pModel(), f.price(), f.fee(), f.qty(), won, pnl));
            }
            log.accept(String.format("%s  settled: close %.2f vs K %.2f -> %s", Times.iso(curStart + cfg.marketMs()), close, strike,
                    upWins ? "UP" : "DOWN"));
            open.clear();
        }
        peak = Math.max(peak, cash);
        maxDrawdown = Math.max(maxDrawdown, peak - cash);
    }

    /** Settles the last market if the data reached its close; positions in an unfinished market are refunded and reported. */
    public UpDownResult finish() {
        for (UpDownVenue.Fill f : venue.poll(lastTime)) applyFill(f);
        int unsettled = 0;
        if (curStart != Long.MIN_VALUE && lastTime >= curStart + cfg.marketMs()) settle();
        else {
            for (UpDownVenue.Fill f : open) cash += f.qty() * f.price() + f.fee();
            unsettled = open.size();
            open.clear();
        }
        return new UpDownResult(trades, cfg.cash(), cash, maxDrawdown, markets, decisionCount, orders, unsettled);
    }
}
