package com.tradelab.updown;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Historical contract quotes from CSV. Header columns (any order):
 *   time, market_start, up_ask, down_ask            required
 *   up_size, down_size, strike                       optional
 * market_start identifies the market (its open time). strike, if given, is the venue's
 * reference level K for that market. Without sizes, unlimited size is assumed, which flatters
 * results: include them if you have them.
 */
public final class CsvQuotes implements QuoteSource {
    private final Map<Long, long[]> times = new HashMap<>();
    private final Map<Long, Quote[]> quotes = new HashMap<>();
    private final Map<Long, Double> strikes = new HashMap<>();
    private final long maxAgeMs;

    private CsvQuotes(long maxAgeMs) {
        this.maxAgeMs = maxAgeMs;
    }

    public static CsvQuotes load(Path file, long maxAgeMs) throws IOException {
        return load(file, maxAgeMs, java.time.ZoneOffset.UTC);
    }

    /** Timestamps without a zone are read in {@code zone}. */
    public static CsvQuotes load(Path file, long maxAgeMs, java.time.ZoneId zone) throws IOException {
        CsvQuotes q = new CsvQuotes(maxAgeMs);
        Map<Long, List<Quote>> byMarket = new HashMap<>();
        try (BufferedReader r = Files.newBufferedReader(file)) {
            String headerLine = r.readLine();
            if (headerLine == null) throw new IOException("Empty file: " + file);
            String[] h = headerLine.toLowerCase(Locale.ROOT).replace("\"", "").split(",");
            int tc = TickTape.col(h, "time", "timestamp", "ts");
            int mc = TickTape.col(h, "market_start", "market", "market_open");
            int uc = TickTape.col(h, "up_ask", "yes_ask");
            int dc = TickTape.col(h, "down_ask", "no_ask");
            int us = TickTape.col(h, "up_size", "yes_size");
            int ds = TickTape.col(h, "down_size", "no_size");
            int kc = TickTape.col(h, "strike", "reference", "k");
            if (tc < 0 || mc < 0 || uc < 0 || dc < 0)
                throw new IOException("Quote CSV needs time, market_start, up_ask, down_ask. Got: " + headerLine);
            String line;
            int lineNo = 1;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) continue;
                String[] f = line.split(",", -1);
                try {
                    long market = Times.parse(f[mc], zone);
                    Quote qt = new Quote(Times.parse(f[tc], zone), Double.parseDouble(f[uc].trim()), Double.parseDouble(f[dc].trim()),
                            size(f, us), size(f, ds));
                    byMarket.computeIfAbsent(market, k -> new ArrayList<>()).add(qt);
                    if (kc >= 0 && !f[kc].isBlank()) q.strikes.putIfAbsent(market, Double.parseDouble(f[kc].trim()));
                } catch (RuntimeException e) {
                    throw new IOException("Bad row " + lineNo + " in " + file + ": " + line);
                }
            }
        }
        for (Map.Entry<Long, List<Quote>> e : byMarket.entrySet()) {
            List<Quote> list = e.getValue();
            list.sort(Comparator.comparingLong(Quote::time));
            long[] ts = new long[list.size()];
            for (int i = 0; i < ts.length; i++) ts[i] = list.get(i).time();
            q.times.put(e.getKey(), ts);
            q.quotes.put(e.getKey(), list.toArray(new Quote[0]));
        }
        return q;
    }

    private static double size(String[] f, int c) {
        return c >= 0 && c < f.length && !f[c].isBlank() ? Double.parseDouble(f[c].trim()) : Double.POSITIVE_INFINITY;
    }

    @Override public Quote at(long marketStart, long t) {
        long[] ts = times.get(marketStart);
        if (ts == null) return null;
        int lo = 0, hi = ts.length - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (ts[mid] <= t) { best = mid; lo = mid + 1; } else hi = mid - 1;
        }
        if (best < 0 || t - ts[best] > maxAgeMs) return null;
        return quotes.get(marketStart)[best];
    }

    @Override public double strike(long marketStart) {
        return strikes.getOrDefault(marketStart, Double.NaN);
    }

    public int markets() {
        return quotes.size();
    }
}
