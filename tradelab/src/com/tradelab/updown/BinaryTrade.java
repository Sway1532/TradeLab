package com.tradelab.updown;

/** One filled order, held to settlement. pModel is the model's probability for the side bought. */
public record BinaryTrade(long marketStart, long time, Side side, double tauSec, double pModel, double price,
                          double fee, double qty, boolean won, double pnl) {
    /** Modeled edge per contract at the fill price, after fees. */
    public double modeledEdge() {
        return pModel - price - fee / qty;
    }
}
