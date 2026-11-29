package com.tradelab.updown;

/**
 * Entry rules and simulation settings.
 *
 * @param marketMs     market length (markets open on multiples of this, UTC)
 * @param stepMs       how often to re-evaluate a market
 * @param minTauSec    do not enter with less than this many seconds left
 * @param maxTauSec    do not enter with more than this many seconds left
 * @param minEdge      required modeled edge per contract: p_model - (ask + fee)
 * @param maxEntries   orders allowed per market (all on the same side)
 * @param contracts    fixed contracts per order (used when kelly is 0)
 * @param kelly        fraction of the Kelly stake to bet; 0 to use fixed contracts
 * @param maxContracts cap per order
 * @param cash         starting bankroll
 * @param feeRate      see {@link FeeModel}
 * @param feeRound     fee is rounded up per order to this many dollars (0 = none)
 * @param settleAvgSec 0: K and settlement use the last price; N: both use the N-second average
 * @param driftPerSec  expected log drift per second added to mu_tau (default 0)
 * @param tieUp        if true, settling exactly at K counts as Up
 * @param latencyMs    paper venue: delay before an order reaches the book
 * @param session      trading hours of the underlying; markets that do not fit inside one session are skipped
 * @param offsetMs     markets open at multiples of marketMs after this offset (UTC midnight = 0)
 * @param gapResetMs   a gap in ticks longer than this restarts the volatility windows
 */
public record UpDownConfig(long marketMs, long stepMs, double minTauSec, double maxTauSec, double minEdge,
                           int maxEntries, double contracts, double kelly, double maxContracts, double cash,
                           double feeRate, double feeRound, double settleAvgSec, double driftPerSec, boolean tieUp,
                           long latencyMs, com.tradelab.core.Session session, long offsetMs, long gapResetMs) {
    /** Open time of the market that tick time t belongs to. Markets cover (start, start + length]. */
    public long marketStart(long t) {
        return Math.floorDiv(t - 1 - offsetMs, marketMs) * marketMs + offsetMs;
    }

    /** True if a market opening at start trades entirely inside one session of the underlying. */
    public boolean inSession(long start) {
        return session.covers(start, start + marketMs);
    }

    public FeeModel fees() {
        return new FeeModel(feeRate, feeRound);
    }

    /**
     * Horizon to forecast variance over. An average of the last N seconds varies less than the
     * final price: for a random walk its variance is that of a horizon 2N/3 shorter.
     */
    public double effectiveTau(double tauSec) {
        return tauSec - settleAvgSec * 2.0 / 3.0;
    }
}
