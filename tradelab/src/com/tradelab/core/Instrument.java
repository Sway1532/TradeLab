package com.tradelab.core;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Everything about a market that changes how trades are simulated: trading hours, costs, price
 * and size increments, contract multiplier and short-selling terms.
 *
 * Choose a built-in preset with --market NAME, or describe any market in a .properties file and
 * pass --market path/to/file.properties. A file can start from a preset ("preset=us-stock") and
 * override only what differs. Any single setting can also be overridden on the command line with
 * the same name, for example --commission-min 0.35. Commission defaults in the presets are
 * placeholders that resemble common retail pricing; set them to your own broker's.
 */
public record Instrument(String name, Session session, double commissionPct, double commissionPerUnit,
                         double commissionPerOrder, double commissionMin, double slippage, double slippageTicks,
                         double tickSize, double lotSize, double multiplier, boolean allowShort, double borrowRate) {

    /** Setting names, as used in .properties files and as command-line flags. */
    public static final List<String> KEYS = List.of("name", "timezone", "hours", "days", "commission-pct",
            "commission-per-unit", "commission-per-order", "commission-min", "slippage", "slippage-ticks", "tick-size",
            "lot-size", "multiplier", "allow-short", "borrow-rate");

    private static final Map<String, Map<String, String>> PRESETS = new LinkedHashMap<>();

    static {
        preset("generic", null, "Any market, 24/7, percentage costs (the original TradeLab defaults)",
                "timezone=UTC", "hours=24h", "days=ALL", "commission-pct=0.001", "commission-per-unit=0",
                "commission-per-order=0", "commission-min=0", "slippage=0.0005", "slippage-ticks=0", "tick-size=0",
                "lot-size=0", "multiplier=1", "allow-short=true", "borrow-rate=0");
        preset("crypto", "generic", "Crypto spot, 24/7, 0.1% fee, fractional size");
        preset("us-stock", "generic", "US stocks and ETFs, regular hours, whole shares, per-share commission",
                "timezone=America/New_York", "hours=09:30-16:00", "days=MON-FRI", "commission-pct=0",
                "commission-per-unit=0.005", "commission-min=1.00", "slippage=0.0002", "tick-size=0.01", "lot-size=1",
                "borrow-rate=0.005");
        preset("us-stock-fractional", "us-stock", "US stocks with fractional shares and zero commission (no shorting)",
                "commission-per-unit=0", "commission-min=0", "slippage=0.0003", "lot-size=0", "allow-short=false",
                "borrow-rate=0");
        preset("forex", "generic", "Spot FX, Sunday to Friday, cost in the spread, size in units",
                "timezone=America/New_York", "hours=17:00-17:00", "days=SUN-FRI", "commission-pct=0", "slippage=0.00005");
        preset("futures-es", "generic", "CME E-mini S&P 500: $50 x index, 0.25 tick, per-contract commission",
                "timezone=America/Chicago", "hours=17:00-16:00", "days=SUN-FRI", "commission-pct=0",
                "commission-per-unit=2.50", "slippage=0", "slippage-ticks=1", "tick-size=0.25", "lot-size=1",
                "multiplier=50");
        preset("futures-nq", "futures-es", "CME E-mini Nasdaq-100: $20 x index, 0.25 tick", "multiplier=20");
    }

    private static void preset(String name, String base, String description, String... kv) {
        Map<String, String> m = new LinkedHashMap<>(base == null ? Map.of() : PRESETS.get(base));
        m.put("name", name);
        m.put("description", description);
        for (String s : kv) {
            String[] p = s.split("=", 2);
            m.put(p[0], p[1]);
        }
        PRESETS.put(name, m);
    }

    public static Map<String, Map<String, String>> presets() {
        return PRESETS;
    }

    public static Instrument generic() {
        try {
            return resolve("generic", Map.of());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A preset name or a .properties file, then the overrides on top. */
    public static Instrument resolve(String spec, Map<String, String> overrides) throws IOException {
        Map<String, String> m;
        if (PRESETS.containsKey(spec)) m = new LinkedHashMap<>(PRESETS.get(spec));
        else {
            Path p = Path.of(spec);
            if (!Files.exists(p))
                throw new IllegalArgumentException("Unknown market '" + spec + "'. Use a preset " + PRESETS.keySet()
                        + " or a .properties file (see markets/example-stock.properties)");
            Properties pr = new Properties();
            try (Reader r = Files.newBufferedReader(p)) {
                pr.load(r);
            }
            String base = pr.getProperty("preset", "generic").trim();
            if (!PRESETS.containsKey(base)) throw new IllegalArgumentException("Unknown preset '" + base + "' in " + p);
            m = new LinkedHashMap<>(PRESETS.get(base));
            m.put("name", p.getFileName().toString().replaceFirst("\\.properties$", ""));
            for (String k : pr.stringPropertyNames()) m.put(k.trim(), pr.getProperty(k).trim());
        }
        m.putAll(overrides);
        for (String k : m.keySet())
            if (!KEYS.contains(k) && !k.equals("preset") && !k.equals("description"))
                throw new IllegalArgumentException("Unknown market setting '" + k + "'. Settings: " + KEYS);
        try {
            return new Instrument(m.get("name"), Session.parse(m.get("timezone"), m.get("hours"), m.get("days")),
                    num(m, "commission-pct"), num(m, "commission-per-unit"), num(m, "commission-per-order"),
                    num(m, "commission-min"), num(m, "slippage"), num(m, "slippage-ticks"), num(m, "tick-size"),
                    num(m, "lot-size"), num(m, "multiplier"), bool(m.get("allow-short")),
                    num(m, "borrow-rate"));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Bad market settings: " + e.getMessage());
        }
    }

    private static boolean bool(String v) {
        String t = v.trim().toLowerCase(Locale.ROOT);
        if (t.equals("true") || t.equals("yes")) return true;
        if (t.equals("false") || t.equals("no")) return false;
        throw new IllegalArgumentException("allow-short must be true or false, got '" + v + "'");
    }

    private static double num(Map<String, String> m, String k) {
        double v = Double.parseDouble(m.get(k));
        if (v < 0) throw new IllegalArgumentException(k + " cannot be negative");
        if (k.equals("multiplier") && v == 0) throw new IllegalArgumentException("multiplier cannot be 0");
        return v;
    }

    /** Fill price for an order in direction side (+1 buy, -1 sell): slippage, then rounded to a tick against you. */
    public double fillPrice(double ref, double side) {
        double px = ref * (1 + slippage * side) + side * slippageTicks * tickSize;
        if (tickSize > 0) {
            double k = px / tickSize;
            px = (side > 0 ? Math.ceil(k - 1e-9) : Math.floor(k + 1e-9)) * tickSize;
            px = Math.max(px, tickSize);
        }
        return px;
    }

    /** Commission for one order of qty units at price px. */
    public double commission(double qty, double px) {
        double q = Math.abs(qty);
        if (q == 0) return 0;
        double fee = commissionPct * q * px * multiplier + commissionPerUnit * q + commissionPerOrder;
        return Math.max(fee, commissionMin);
    }

    /** Rounds a signed quantity toward zero to whole lots (unchanged when fractional). */
    public double roundQty(double q) {
        if (lotSize <= 0) return q;
        return Math.signum(q) * Math.floor(Math.abs(q) / lotSize + 1e-9) * lotSize;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(name + ": " + session.describe());
        if (multiplier != 1) sb.append(", multiplier ").append(fmt(multiplier));
        if (tickSize > 0) sb.append(", tick ").append(fmt(tickSize));
        sb.append(lotSize > 0 ? ", lots of " + fmt(lotSize) : ", fractional size");
        sb.append(", commission");
        if (commissionPct > 0) sb.append(' ').append(fmt(commissionPct * 100)).append('%');
        if (commissionPerUnit > 0) sb.append(" ").append(fmt(commissionPerUnit)).append(" per unit");
        if (commissionPerOrder > 0) sb.append(" ").append(fmt(commissionPerOrder)).append(" per order");
        if (commissionMin > 0) sb.append(" (min ").append(fmt(commissionMin)).append(')');
        if (commissionPct == 0 && commissionPerUnit == 0 && commissionPerOrder == 0 && commissionMin == 0) sb.append(" none");
        sb.append(", slippage ").append(fmt(slippage * 10_000)).append(" bp");
        if (slippageTicks > 0) sb.append(" + ").append(fmt(slippageTicks)).append(" tick");
        sb.append(allowShort ? ", shorting allowed" : ", no shorting");
        if (allowShort && borrowRate > 0) sb.append(" (borrow ").append(fmt(borrowRate * 100)).append("%/yr)");
        return sb.toString();
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(Math.round(d * 1e6) / 1e6);
    }
}
