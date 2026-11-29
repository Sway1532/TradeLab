package com.tradelab;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Minimal --key value parser. Flags without a value are stored as "true". */
public final class Args {
    private final Map<String, List<String>> map = new HashMap<>();

    public Args(String[] argv) {
        for (int i = 1; i < argv.length; i++) {
            if (!argv[i].startsWith("--")) throw new IllegalArgumentException("Unexpected argument: " + argv[i]);
            String key = argv[i].substring(2);
            String val = (i + 1 < argv.length && !argv[i + 1].startsWith("--")) ? argv[++i] : "true";
            map.computeIfAbsent(key, k -> new ArrayList<>()).add(val);
        }
    }

    public boolean has(String k) { return map.containsKey(k); }
    public List<String> all(String k) { return map.getOrDefault(k, List.of()); }
    public String get(String k, String def) { return has(k) ? map.get(k).get(0) : def; }
    public int getInt(String k, int def) { return has(k) ? Integer.parseInt(get(k, null)) : def; }
    public long getLong(String k, long def) { return has(k) ? Long.parseLong(get(k, null)) : def; }
    public double getDouble(String k, double def) { return has(k) ? Double.parseDouble(get(k, null)) : def; }
}
