package com.tradelab.updown;

import java.time.ZoneId;
import java.time.ZoneOffset;

/** Timestamps are epoch milliseconds (UTC) everywhere in this package. Parsing is shared with the bar engine. */
public final class Times {
    private Times() {}

    /** Accepts the formats listed in {@link com.tradelab.core.Times}; a timestamp with no zone is UTC. */
    public static long parse(String raw) {
        return com.tradelab.core.Times.parse(raw, ZoneOffset.UTC);
    }

    /** As {@link #parse(String)}, reading a timestamp with no zone in the given zone. */
    public static long parse(String raw, ZoneId zone) {
        return com.tradelab.core.Times.parse(raw, zone);
    }

    public static String iso(long ms) {
        return com.tradelab.core.Times.iso(ms);
    }
}
