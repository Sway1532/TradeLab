import com.tradelab.updown.FeeModel;
import com.tradelab.updown.StudentT;
import com.tradelab.updown.UpDownPricer;

/** Checks the distribution functions against published table values. Run after building. */
public class MathCheck {
    static int fails;

    static void check(String what, double got, double want, double tol) {
        boolean ok = Math.abs(got - want) <= tol;
        if (!ok) fails++;
        System.out.printf("%-40s got %.7f want %.7f %s%n", what, got, want, ok ? "ok" : "FAIL");
    }

    public static void main(String[] a) {
        check("normal cdf(1.959964)", StudentT.normalCdf(1.959964), 0.975, 1e-6);
        check("t cdf(2.570582, nu=5)", StudentT.cdf(2.570582, 5), 0.975, 1e-6);
        check("t cdf(1.812461, nu=10)", StudentT.cdf(1.812461, 10), 0.95, 1e-6);
        check("t cdf(-6.313752, nu=1)", StudentT.cdf(-6.313752, 1), 0.05, 1e-6);
        check("t cdf(0, nu=3)", StudentT.cdf(0, 3), 0.5, 1e-12);
        check("t cdf(2.0, nu=1e6) ~ normal", StudentT.cdf(2.0, 1e6), StudentT.normalCdf(2.0), 1e-5);
        check("logGamma(10) = ln(9!)", StudentT.logGamma(10), Math.log(362880), 1e-9);
        double s = 0;
        for (double z = -30; z <= 30; z += 0.001) s += Math.exp(StudentT.logPdfUnitVariance(z, 4)) * z * z * 0.001;
        check("unit-variance t (nu=4): E[z^2] over +-30", s, 1.0, 0.03);
        // At the money with no time value the price is 50/50; far in the money it goes to 1.
        check("p_up at the money", UpDownPricer.pUp(100, 100, 1e-6, 5, 0), 0.5, 1e-3);
        check("p_up deep in the money", UpDownPricer.pUp(101, 100, 1e-6, 5, 0), 1.0, 1e-4);
        // Kalshi's published fee table: 100 contracts at 5c, 20c, 25c, 50c.
        FeeModel fee = new FeeModel(0.07, 0.01);
        check("fee 100 @ 0.05", fee.total(100, 0.05), 0.34, 1e-9);
        check("fee 100 @ 0.20", fee.total(100, 0.20), 1.12, 1e-9);
        check("fee 100 @ 0.25", fee.total(100, 0.25), 1.32, 1e-9);
        check("fee 100 @ 0.50", fee.total(100, 0.50), 1.75, 1e-9);
        check("fee 1 @ 0.50 rounds up to a cent", fee.total(1, 0.50), 0.02, 1e-9);
        System.out.println(fails == 0 ? "all checks passed" : fails + " checks FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
