package com.tradelab.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Loads price bars from the CSV exports of most data sources: TradingView, Yahoo Finance,
 * Nasdaq.com, MetaTrader, broker and exchange downloads, or your own files.
 *
 * - Delimiter is detected (comma, semicolon or tab); quoted fields and "$1,234.50" style numbers work.
 * - Column names are matched case-insensitively from common aliases. A separate date and time
 *   column are joined. Only a time and a close (or price) column are required; missing open,
 *   high or low are filled from the close.
 * - Timestamps without a zone are read in the market's time zone ({@link Times} lists the formats).
 * - Files sorted newest first are reversed; duplicate timestamps keep the last row; rows with
 *   empty or "null" prices are skipped.
 * - With adjusted = true and an "Adj Close" column, prices are scaled for splits and dividends.
 */
public final class CsvLoader {
    private CsvLoader() {}

    public static Series load(Path file) throws IOException {
        return load(file, java.time.ZoneOffset.UTC, false);
    }

    public static Series load(Path file, ZoneId zone, boolean adjusted) throws IOException {
        List<String> lines = Files.readAllLines(file);
        int h = 0;
        while (h < lines.size() && (lines.get(h).isBlank() || lines.get(h).startsWith("#"))) h++;
        if (h >= lines.size()) throw new IOException("Empty file: " + file);
        String headerLine = lines.get(h).replace("﻿", "");
        char d = delimiter(headerLine);
        String[] header = split(headerLine, d);
        for (int i = 0; i < header.length; i++)
            header[i] = header[i].toLowerCase(Locale.ROOT).replace("<", "").replace(">", "").replace('_', ' ').trim().replaceAll("\\s+", " ");

        int dateCol = find(header, "date");
        int timeOnly = find(header, "time");
        int t = find(header, "datetime", "date time", "timestamp", "gmt time", "local time", "ts", "t");
        boolean joinDateTime = false;
        if (t < 0) {
            if (dateCol >= 0 && timeOnly >= 0) { t = dateCol; joinDateTime = true; }
            else t = dateCol >= 0 ? dateCol : timeOnly;
        }
        int c = find(header, "close", "c", "last", "price", "close/last", "close price", "last price");
        int o = find(header, "open", "o", "open price");
        int hi = find(header, "high", "h", "high price");
        int lo = find(header, "low", "l", "low price");
        int v = find(header, "volume", "vol", "v", "tick volume", "tickvol", "vol.");
        int adj = find(header, "adj close", "adjusted close", "adjclose", "adj. close");
        if (t < 0 || c < 0)
            throw new IOException("Could not find a time column and a close/price column in " + file + ". Header: " + headerLine);
        if (adjusted && adj < 0) {
            System.out.println("[" + file.getFileName() + ": no Adj Close column, so prices are used as they are]");
            adjusted = false;
        }

        List<Bar> bars = new ArrayList<>(lines.size());
        int skipped = 0;
        for (int i = h + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] f = split(line, d);
            try {
                String ts = joinDateTime ? f[t] + " " + f[timeOnly] : f[t];
                double close = num(f, c, d);
                if (Double.isNaN(close)) { skipped++; continue; }
                double open = or(num(f, o, d), close), high = or(num(f, hi, d), close), low = or(num(f, lo, d), close);
                double vol;
                try {
                    vol = or(num(f, v, d), 0);
                } catch (NumberFormatException e) {
                    vol = 0;   // volume written like "1.2M"; no strategy here depends on it
                }
                if (adjusted) {
                    double k = num(f, adj, d) / close;
                    if (Double.isNaN(k)) { skipped++; continue; }
                    open *= k; high *= k; low *= k; close *= k;
                    vol = k > 0 ? vol / k : vol;
                }
                if (!(close > 0 && open > 0 && high > 0 && low > 0)) { skipped++; continue; }
                high = Math.max(high, Math.max(open, close));
                low = Math.min(low, Math.min(open, close));
                long epoch = Times.parse(ts, zone);
                String label = ts.trim().matches("\\d{9,}(\\.\\d+)?") ? Times.iso(epoch) : ts.trim();
                bars.add(new Bar(label, epoch, open, high, low, close, vol));
            } catch (RuntimeException e) {
                throw new IOException("Bad row " + (i + 1) + " in " + file + ": " + line + " (" + e.getMessage() + ")");
            }
        }
        if (bars.size() >= 2 && bars.get(0).epochMs() > bars.get(bars.size() - 1).epochMs())
            java.util.Collections.reverse(bars);
        bars.sort(Comparator.comparingLong(Bar::epochMs));
        List<Bar> dedup = new ArrayList<>(bars.size());
        for (Bar b : bars) {
            if (!dedup.isEmpty() && dedup.get(dedup.size() - 1).epochMs() == b.epochMs()) dedup.set(dedup.size() - 1, b);
            else dedup.add(b);
        }
        if (dedup.size() < 2) throw new IOException("Need at least 2 usable rows in " + file);
        if (skipped > 0) System.out.println("[" + file.getFileName() + ": skipped " + skipped + " rows with missing prices]");
        return new Series(dedup);
    }

    private static char delimiter(String header) {
        long comma = header.chars().filter(ch -> ch == ',').count();
        long semi = header.chars().filter(ch -> ch == ';').count();
        long tab = header.chars().filter(ch -> ch == '\t').count();
        return tab > comma && tab >= semi ? '\t' : semi > comma ? ';' : ',';
    }

    static String[] split(String line, char d) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (ch == d && !quoted) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else cur.append(ch);
        }
        out.add(cur.toString().trim());
        return out.toArray(new String[0]);
    }

    /** NaN when the column is absent or the cell holds no number. */
    private static double num(String[] f, int col, char d) {
        if (col < 0 || col >= f.length) return Double.NaN;
        String s = f[col].replace("$", "").replace(" ", "");
        if (s.isEmpty() || s.equalsIgnoreCase("null") || s.equalsIgnoreCase("nan") || s.equals("-")) return Double.NaN;
        // In semicolon files a comma is the decimal mark and a dot groups thousands: 1.234,56
        if (d == ';' && s.indexOf(',') >= 0) s = s.replace(".", "").replace(',', '.');
        else s = s.replace(",", "");
        return Double.parseDouble(s);
    }

    private static double or(double v, double fallback) {
        return Double.isNaN(v) ? fallback : v;
    }

    private static int find(String[] header, String... names) {
        for (String n : names)
            for (int i = 0; i < header.length; i++) if (header[i].equals(n)) return i;
        return -1;
    }
}
