package com.tradelab.updown;

import com.tradelab.optimize.Summary;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;

/** Results of an up/down run. Edge figures are per contract, after fees. */
public final class UpDownResult implements Summary {
    public final List<BinaryTrade> trades;
    public final double initialCash, finalCash, maxDrawdown;
    public final int markets, decisions, orders, unsettled;
    public final double pnl, avgPnl, winRate, contracts, modeledEdge, realizedEdge, tStat;

    UpDownResult(List<BinaryTrade> trades, double initialCash, double finalCash, double maxDrawdown, int markets,
                 int decisions, int orders, int unsettled) {
        this.trades = trades;
        this.initialCash = initialCash;
        this.finalCash = finalCash;
        this.maxDrawdown = maxDrawdown;
        this.markets = markets;
        this.decisions = decisions;
        this.orders = orders;
        this.unsettled = unsettled;
        double sum = 0, sumSq = 0, wins = 0, qty = 0, modeled = 0;
        for (BinaryTrade t : trades) {
            sum += t.pnl();
            sumSq += t.pnl() * t.pnl();
            if (t.won()) wins++;
            qty += t.qty();
            modeled += t.modeledEdge() * t.qty();
        }
        int n = trades.size();
        pnl = sum;
        avgPnl = n > 0 ? sum / n : 0;
        winRate = n > 0 ? wins / n : 0;
        contracts = qty;
        modeledEdge = qty > 0 ? modeled / qty : 0;
        realizedEdge = qty > 0 ? sum / qty : 0;
        double var = n > 1 ? (sumSq - n * avgPnl * avgPnl) / (n - 1) : 0;
        tStat = var > 0 ? avgPnl / Math.sqrt(var / n) : 0;
    }

    /** Orders that reached the book too late or after the ask moved above the limit. */
    public int missed() {
        return orders - trades.size() - unsettled;
    }

    @Override public String summary() {
        return String.format("trades %5d  win %5.1f%%  P&L %+11.2f  per trade %+8.2f  edge/contract modeled %+.4f realized %+.4f  t %5.2f  maxDD %9.2f",
                trades.size(), winRate * 100, pnl, avgPnl, modeledEdge, realizedEdge, tStat, maxDrawdown);
    }

    public String report() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("eligible markets %d, decision cycles %d, orders %d, filled %d, missed %d%n",
                markets, decisions, orders, trades.size(), missed()));
        sb.append(summary()).append('\n');
        sb.append(String.format("bankroll %.2f -> %.2f%n", initialCash, finalCash));
        if (unsettled > 0) sb.append(unsettled).append(" fills in an unfinished final market were refunded and left out\n");
        sb.append("by modeled edge (if realized does not rise with modeled, the model is not finding real mispricing):\n");
        double[] cuts = {0, 0.02, 0.04, 0.06, 0.10, 1.01};
        sb.append("   modeled edge      trades   contracts   avg modeled   avg realized\n");
        for (int b = 0; b + 1 < cuts.length; b++) {
            int n = 0;
            double q = 0, m = 0, r = 0;
            for (BinaryTrade t : trades) {
                double e = t.modeledEdge();
                if (e >= cuts[b] && e < cuts[b + 1] || (b == 0 && e < 0)) {
                    n++;
                    q += t.qty();
                    m += e * t.qty();
                    r += t.pnl();
                }
            }
            if (n == 0) continue;
            sb.append(String.format("   %5.0fc to %4.0fc   %7d   %9.0f   %+11.4f   %+12.4f%n", cuts[b] * 100,
                    Math.min(cuts[b + 1], 1) * 100, n, q, m / q, r / q));
        }
        return sb.toString();
    }

    public void writeCsv(Path file) throws IOException {
        try (PrintWriter w = new PrintWriter(file.toFile())) {
            w.println("market_start,fill_time,side,tau_sec,p_model,price,fee,qty,won,pnl");
            for (BinaryTrade t : trades)
                w.printf("%s,%s,%s,%.1f,%.5f,%.4f,%.4f,%.0f,%s,%.4f%n", Times.iso(t.marketStart()), Times.iso(t.time()), t.side(),
                        t.tauSec(), t.pModel(), t.price(), t.fee(), t.qty(), t.won(), t.pnl());
        }
    }
}
