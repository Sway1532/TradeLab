package com.tradelab.updown;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Underlying price history (for example BTC every second), oldest first.
 * CSV needs a header with a time column (time/timestamp/date/datetime/ts) and a price column
 * (price/close/last/mid). For settlement to match the venue, use the same price source the
 * venue resolves against.
 */
public final class TickTape {
    public final long[] time;
    public final double[] price;

    public TickTape(long[] time, double[] price) {
        this.time = time;
        this.price = price;
    }

    public int size() { return time.length; }

    /** Index of the last tick with time <= t, or -1. */
    public int indexAtOrBefore(long t) {
        int i = Arrays.binarySearch(time, t);
        if (i >= 0) {
            while (i + 1 < time.length && time[i + 1] == t) i++;
            return i;
        }
        return -i - 2;
    }

    /** Index of the first tick with time >= t (size() if none). */
    public int firstIndexAtOrAfter(long t) {
        int i = Arrays.binarySearch(time, t);
        if (i >= 0) {
            while (i > 0 && time[i - 1] == t) i--;
            return i;
        }
        return -i - 1;
    }

    public static TickTape load(Path file) throws IOException {
        return load(file, java.time.ZoneOffset.UTC);
    }

    /** Timestamps without a zone are read in {@code zone}. */
    public static TickTape load(Path file, java.time.ZoneId zone) throws IOException {
        try (BufferedReader r = Files.newBufferedReader(file)) {
            String headerLine = r.readLine();
            if (headerLine == null) throw new IOException("Empty file: " + file);
            String[] h = headerLine.toLowerCase(Locale.ROOT).replace("\"", "").split(",");
            int tc = col(h, "time", "timestamp", "date", "datetime", "ts");
            int pc = col(h, "price", "close", "last", "mid");
            if (tc < 0 || pc < 0) throw new IOException("Tick CSV needs time and price columns. Got: " + headerLine);
            long[] t = new long[1 << 16];
            double[] p = new double[1 << 16];
            int n = 0, lineNo = 1;
            String line;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) continue;
                String[] f = line.split(",");
                long ti;
                double pi;
                try {
                    ti = Times.parse(f[tc], zone);
                    pi = Double.parseDouble(f[pc].trim());
                } catch (RuntimeException e) {
                    throw new IOException("Bad row " + lineNo + " in " + file + ": " + line);
                }
                if (!(pi > 0)) throw new IOException("Non-positive price on row " + lineNo);
                if (n > 0 && ti < t[n - 1]) throw new IOException("Ticks must be oldest first (row " + lineNo + ")");
                if (n == t.length) {
                    t = Arrays.copyOf(t, n * 2);
                    p = Arrays.copyOf(p, n * 2);
                }
                t[n] = ti;
                p[n++] = pi;
            }
            if (n < 2) throw new IOException("Need at least 2 ticks in " + file);
            return new TickTape(Arrays.copyOf(t, n), Arrays.copyOf(p, n));
        }
    }

    static int col(String[] header, String... names) {
        for (int i = 0; i < header.length; i++)
            for (String n : names) if (header[i].trim().equals(n)) return i;
        return -1;
    }
}
