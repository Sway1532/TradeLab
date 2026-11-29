package com.tradelab.core;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generates fake daily bars (random walk with trending and choppy regimes) so the system runs
 * out of the box. Results on this data say nothing about real markets: use it only to check
 * that the plumbing works, then load real data with --data.
 */
public final class SyntheticData {
    private SyntheticData() {}

    public static Series generate(int bars, long seed) {
        Random r = new Random(seed);
        List<Bar> out = new ArrayList<>(bars);
        LocalDate d = LocalDate.of(2015, 1, 1);
        double price = 100;
        double drift = 0;
        int regimeLeft = 0;
        double vol = 0.012;
        for (int i = 0; i < bars; i++) {
            if (regimeLeft-- <= 0) {
                regimeLeft = 40 + r.nextInt(160);
                double pick = r.nextDouble();
                drift = pick < 0.4 ? 0.0012 : pick < 0.7 ? -0.0010 : 0.0;
                vol = 0.008 + r.nextDouble() * 0.012;
            }
            double open = price * (1 + r.nextGaussian() * vol * 0.25);
            double close = open * Math.exp(drift + r.nextGaussian() * vol);
            double high = Math.max(open, close) * (1 + Math.abs(r.nextGaussian()) * vol * 0.5);
            double low = Math.min(open, close) * (1 - Math.abs(r.nextGaussian()) * vol * 0.5);
            long epoch = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            out.add(new Bar(d.toString(), epoch, open, high, low, close, 1_000_000 * (0.5 + r.nextDouble())));
            price = close;
            do d = d.plusDays(1); while (d.getDayOfWeek().getValue() > 5);
        }
        return new Series(out);
    }
}
