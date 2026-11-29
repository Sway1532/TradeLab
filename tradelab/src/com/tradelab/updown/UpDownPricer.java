package com.tradelab.updown;

/**
 * Student-t valuation of an "Up" contract that pays 1 if the underlying settles at or above K.
 *
 *   p_Up = 1 - T_nu[(ln(K/S) - mu_tau) / s_tau]
 *
 * s_tau is set so the t distribution's variance equals the HAR forecast v_tau:
 * s_tau = sqrt(v_tau * (nu - 2) / nu). mu_tau defaults to -v_tau/2, the drift that makes the
 * price itself (not its log) a martingale; it is tiny over minutes. Down is 1 - p_Up.
 */
public final class UpDownPricer {
    private UpDownPricer() {}

    public static double pUp(double spot, double strike, double varTau, double nu, double driftTau) {
        double mu = driftTau - 0.5 * varTau;
        double s = Math.sqrt(varTau * (nu - 2) / nu);
        return 1 - StudentT.cdf((Math.log(strike / spot) - mu) / s, nu);
    }
}
