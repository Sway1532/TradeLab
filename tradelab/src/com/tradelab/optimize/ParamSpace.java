package com.tradelab.optimize;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The full grid of parameter combinations for a strategy. */
public final class ParamSpace {
    public final List<Param> params;

    public ParamSpace(Param... params) {
        this.params = List.of(params);
    }

    /** Total number of combinations. */
    public long size() {
        long n = 1;
        for (Param p : params) n = Math.multiplyExact(n, p.count());
        return n;
    }

    /** Parameter values for a vector of per-parameter grid indexes. */
    public Map<String, Double> values(int[] idx) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int d = 0; d < params.size(); d++) m.put(params.get(d).name(), params.get(d).value(idx[d]));
        return m;
    }

    /** Decodes combination number {@code k} (0..size-1) into per-parameter grid indexes. */
    public int[] decode(long k) {
        int[] idx = new int[params.size()];
        for (int d = params.size() - 1; d >= 0; d--) {
            int c = params.get(d).count();
            idx[d] = (int) (k % c);
            k /= c;
        }
        return idx;
    }

    public long encode(int[] idx) {
        long k = 0;
        for (int d = 0; d < params.size(); d++) k = k * params.get(d).count() + idx[d];
        return k;
    }
}
