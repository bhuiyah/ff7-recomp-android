package com.ff7recomp;

/**
 * Where the touch controls' boosters go (FF9Recomp #64), kept free of Android types so it can be tested on
 * a PC. A row at the top between the shoulders when they all fit there with their names readable; else a row
 * lower down, between SELECT and START; else three, then two to a row there; else two to a row as wide as there is room. On a
 * near-square screen (Galaxy Z Fold's inner screen) the top gap is far too narrow and the names overlapped.
 */
final class BoostLayout {
    private BoostLayout() { }

    /**
     * @param w screen width; unit the controls' unit; nameW the widest booster name as drawn
     * @param top y of the top row; low y of the lower row
     * @param shown the shown buttons as {left, top, right, bottom} each
     * @param n how many boosters
     * @return the boxes as {left, top, right, bottom} each
     */
    static float[][] place(float w, float unit, float nameW, float top, float low, int n, float[][] shown) {
        float bh = unit * 0.75f, gap = unit * 0.15f, full = unit * 1.9f, minW = nameW + unit * 0.3f;
        float[][] out;
        if ((out = fit(w, unit, top, bh, gap, full, minW, n, n, shown)) != null) return out;
        if ((out = fit(w, unit, low, bh, gap, full, minW, n, n, shown)) != null) return out;
        if ((out = fit(w, unit, low, bh, gap, full, minW, 3, n, shown)) != null) return out;
        if ((out = fit(w, unit, low, bh, gap, full, minW, 2, n, shown)) != null) return out;
        return fit(w, unit, low, bh, gap, full, 0, 2, n, shown);
    }

    /** The boxes in cols columns from y, in the free span around the middle; null when a box would be narrower than minW. */
    private static float[][] fit(float w, float unit, float y, float bh, float gap, float full, float minW, int cols, int n,
                                 float[][] shown) {
        int rows = (n + cols - 1) / cols;
        float bottom = y + rows * bh + (rows - 1) * gap, lo = unit * 0.25f, hi = w - unit * 0.25f;
        for (float[] r : shown) {
            if (r[3] <= y || r[1] >= bottom) continue;
            if ((r[0] + r[2]) / 2 < w / 2) lo = Math.max(lo, r[2] + gap);
            else hi = Math.min(hi, r[0] - gap);
        }
        float bw = Math.min(full, (hi - lo - (cols - 1) * gap) / cols);
        if (bw < minW) {
            if (minW > 0) return null;
            bw = Math.max(bw, unit * 0.8f);
        }
        float total = cols * bw + (cols - 1) * gap;
        float rx = Math.max(lo, Math.min(hi - total, (w - total) / 2));
        float[][] out = new float[n][];
        for (int i = 0; i < n; i++) {
            float bx = rx + (i % cols) * (bw + gap), by = y + (i / cols) * (bh + gap);
            out[i] = new float[] { bx, by, bx + bw, by + bh };
        }
        return out;
    }
}
