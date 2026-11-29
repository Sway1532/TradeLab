package com.tradelab.optimize;

import com.tradelab.core.Result;

/** What the optimizers maximise. Parameter sets with too few trades are rejected outright. */
public enum Objective {
    SHARPE, RETURN, CALMAR;

    public static final double REJECTED = -1e9;
    public static final int MIN_TRADES = 10;

    public double score(Result r) {
        if (r.trades.size() < MIN_TRADES) return REJECTED;
        return switch (this) {
            case SHARPE -> r.sharpe;
            case RETURN -> r.totalReturn;
            case CALMAR -> r.maxDrawdown > 0 ? r.cagr / r.maxDrawdown : 0;
        };
    }
}
