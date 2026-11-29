package com.tradelab.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Timestamps are epoch milliseconds (UTC) internally. This parser accepts the formats that data
 * exports commonly use, and reads a timestamp with no zone in the market's own time zone.
 *
 *   epoch seconds / milliseconds       1704205800, 1704205800000
 *   ISO date or date-time              2024-01-02, 2024-01-02 09:30, 2024-01-02T09:30:00Z, ...-05:00
 *   compact date                       20240102
 *   US style                           01/02/2024, 1/2/2024 09:30
 *   MetaTrader style                   2024.01.02 09:30
 */
public final class Times {
    public static final double YEAR_MS = 365.25 * 86_400_000.0;
    private static final Pattern US = Pattern.compile("^(\\d{1,2})/(\\d{1,2})/(\\d{4})(?:[ T](.+))?$");
    private static final Pattern DOTS = Pattern.compile("^(\\d{4})\\.(\\d{2})\\.(\\d{2})(.*)$");
    private static final Pattern COMPACT = Pattern.compile("^(19|20)\\d{6}$");
    private static final Pattern OFFSET_NO_COLON = Pattern.compile("([+-]\\d{2})(\\d{2})$");

    private Times() {}

    public static long parse(String raw, ZoneId zone) {
        String s = raw.trim().replace("\"", "");
        if (s.isEmpty()) throw new IllegalArgumentException("empty timestamp");
        if (COMPACT.matcher(s).matches())
            return LocalDate.of(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)),
                    Integer.parseInt(s.substring(6))).atStartOfDay(zone).toInstant().toEpochMilli();
        Matcher m = DOTS.matcher(s);
        if (m.matches()) s = m.group(1) + "-" + m.group(2) + "-" + m.group(3) + m.group(4);
        else if (s.chars().allMatch(c -> Character.isDigit(c) || c == '.')) {
            double d = Double.parseDouble(s);
            return d > 1e11 ? (long) d : Math.round(d * 1000);
        }
        m = US.matcher(s);
        if (m.matches())
            s = String.format("%s-%02d-%02d", m.group(3), Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)))
                    + (m.group(4) != null ? "T" + m.group(4) : "");
        if (s.length() == 10) return LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli();
        String iso = s.replaceFirst(" ", "T").replace(" UTC", "Z").replace(" ", "");
        iso = OFFSET_NO_COLON.matcher(iso).replaceFirst("$1:$2");
        try { return Instant.parse(iso).toEpochMilli(); } catch (RuntimeException ignored) {}
        try { return OffsetDateTime.parse(iso).toInstant().toEpochMilli(); } catch (RuntimeException ignored) {}
        try { return ZonedDateTime.parse(iso).toInstant().toEpochMilli(); } catch (RuntimeException ignored) {}
        try {
            return LocalDateTime.parse(iso).atZone(zone).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Unrecognised timestamp: " + raw);
        }
    }

    public static String iso(long ms) {
        return Instant.ofEpochMilli(ms).toString();
    }
}
