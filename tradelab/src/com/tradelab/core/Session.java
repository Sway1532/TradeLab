package com.tradelab.core;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * When a market trades, in its own time zone. {@code open} and {@code close} are null for a
 * market that trades around the clock on its trading days. A session whose open is later than
 * its close runs overnight (for example CME futures, 17:00 to 16:00 the next day); open equal to
 * close is a 24-hour session that rolls over at that time (spot FX, 17:00 to 17:00 New York).
 */
public record Session(ZoneId zone, LocalTime open, LocalTime close, Set<DayOfWeek> days) {

    public boolean hasHours() {
        return open != null;
    }

    public boolean contains(long ms) {
        ZonedDateTime z = Instant.ofEpochMilli(ms).atZone(zone);
        DayOfWeek d = z.getDayOfWeek();
        if (!days.contains(d)) return false;
        if (open == null) return true;
        LocalTime t = z.toLocalTime();
        if (open.isBefore(close)) return !t.isBefore(open) && t.isBefore(close);
        // Overnight session. With days SUN-FRI and hours 17:00-16:00: Sunday evening is open (it
        // runs into Monday), Friday evening is closed (no Saturday), Sunday morning is closed.
        if (!t.isBefore(open)) return days.contains(d.plus(1));
        return t.isBefore(close) && days.contains(d.minus(1));
    }

    /** Epoch ms when the session containing (or last starting before) ms closes; Long.MAX_VALUE without hours. */
    public long closeOf(long ms) {
        if (open == null) return Long.MAX_VALUE;
        ZonedDateTime z = Instant.ofEpochMilli(ms).atZone(zone);
        LocalDate d = z.toLocalDate();
        if (!open.isBefore(close) && !z.toLocalTime().isBefore(open)) d = d.plusDays(1);
        return d.atTime(close).atZone(zone).toInstant().toEpochMilli();
    }

    /** True if the whole window [start, end) lies inside one trading session. */
    public boolean covers(long start, long end) {
        if (!contains(start) || !contains(end - 1)) return false;
        return open == null || end <= closeOf(start);
    }

    public String describe() {
        return zone + " " + (open == null ? "24h" : open + "-" + close) + " " + daysText();
    }

    private String daysText() {
        if (days.size() == 7) return "every day";
        StringBuilder sb = new StringBuilder();
        for (DayOfWeek d : DayOfWeek.values())
            if (days.contains(d)) sb.append(sb.length() > 0 ? "," : "").append(d.name(), 0, 3);
        return sb.toString();
    }

    /** hours: "09:30-16:00" or "24h"; days: "MON-FRI", "SUN-FRI", "ALL" or a list such as "MON,WED,FRI". */
    public static Session parse(String zone, String hours, String days) {
        ZoneId z = ZoneId.of(zone.trim());
        LocalTime o = null, c = null;
        String h = hours.trim().toLowerCase(Locale.ROOT);
        if (!h.equals("24h") && !h.isEmpty()) {
            String[] p = h.split("-");
            if (p.length != 2) throw new IllegalArgumentException("hours must look like 09:30-16:00 or 24h, got " + hours);
            o = time(p[0]);
            c = time(p[1]);
        }
        return new Session(z, o, c, parseDays(days));
    }

    /** Accepts 9:30, 09:30, 16 or 16:00. */
    private static LocalTime time(String s) {
        String t = s.trim();
        if (!t.contains(":")) t = t + ":00";
        if (t.indexOf(':') == 1) t = "0" + t;
        try {
            return LocalTime.parse(t);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Bad time '" + s + "' in hours; use HH:MM such as 09:30");
        }
    }

    private static Set<DayOfWeek> parseDays(String spec) {
        String s = spec.trim().toUpperCase(Locale.ROOT);
        if (s.equals("ALL") || s.isEmpty()) return EnumSet.allOf(DayOfWeek.class);
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (String part : s.split(",")) {
            String[] r = part.trim().split("-");
            DayOfWeek a = day(r[0]), b = r.length > 1 ? day(r[1]) : a;
            for (DayOfWeek d = a; ; d = d.plus(1)) {
                out.add(d);
                if (d == b) break;
            }
        }
        return out;
    }

    private static DayOfWeek day(String s) {
        String t = s.trim();
        for (DayOfWeek d : DayOfWeek.values()) if (d.name().startsWith(t) && t.length() >= 3) return d;
        throw new IllegalArgumentException("Unknown day '" + s + "' (use MON, TUE, ...)");
    }
}
