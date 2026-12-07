package gr.pcvmobile.map;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Offline map operations. None of these touch the device. */
public final class MapOps {
    private MapOps() {}

    /**
     * AutoTune "accept trims": adds the learned trim (AutoTune trim 1, channel 0x7E)
     * to every fuel table cell and clears the trim table. Fuel tables that share a
     * data block are updated once. Requires the trim table to use the same axes.
     *
     * @return number of fuel cells that changed
     */
    public static int acceptTrims(PcvMap m) {
        PcvMap.Table trim = m.find(0x7E);
        if (trim == null) throw new IllegalStateException("This map has no AutoTune trim table");
        if (m.find(0x7F) != null) throw new IllegalStateException("Dual-channel trims are not supported yet");
        List<PcvMap.Table> fuel = new ArrayList<>();
        IdentityHashMap<PcvMap.DataBlock, Boolean> done = new IdentityHashMap<>();
        for (PcvMap.Table t : m.tables) {
            if (t.kind() == PcvMap.Kind.FUEL && done.put(t.block, Boolean.TRUE) == null) fuel.add(t);
        }
        for (PcvMap.Table f : fuel) {
            if (!f.x.sameAs(trim.x) || !f.y.sameAs(trim.y)) {
                throw new IllegalStateException(f.name() + " and the trim table have different axes");
            }
        }
        int changed = 0;
        for (PcvMap.Table f : fuel) {
            for (int r = 0; r < f.rows(); r++) {
                for (int c = 0; c < f.cols(); c++) {
                    double t = trim.value(r, c);
                    if (t == 0) continue;
                    double v = Math.max(f.minValue(), Math.min(f.maxValue(), f.value(r, c) + t));
                    int before = f.raw(r, c);
                    f.setValue(r, c, v);
                    if (f.raw(r, c) != before) changed++;
                }
            }
        }
        clear(trim);
        return changed;
    }

    /** Zeroes every AutoTune trim/correction table. */
    public static void resetTrims(PcvMap m) {
        for (PcvMap.Table t : m.tables) if (t.kind() == PcvMap.Kind.TRIM) clear(t);
    }

    private static void clear(PcvMap.Table t) {
        java.util.Arrays.fill(t.block.data, (byte) 0);
    }

    /** Adds {@code delta} to a rectangular selection (inclusive bounds). */
    public static void add(PcvMap.Table t, int r0, int c0, int r1, int c1, double delta) {
        for (int r = r0; r <= r1; r++)
            for (int c = c0; c <= c1; c++)
                t.setValue(r, c, Math.max(t.minValue(), Math.min(t.maxValue(), t.value(r, c) + delta)));
    }

    /** Scales a selection by {@code percent} (e.g. 5 = +5% of the current value). */
    public static void scale(PcvMap.Table t, int r0, int c0, int r1, int c1, double percent) {
        for (int r = r0; r <= r1; r++)
            for (int c = c0; c <= c1; c++) {
                double v = t.value(r, c);
                t.setValue(r, c, Math.max(t.minValue(), Math.min(t.maxValue(), v + v * percent / 100.0)));
            }
    }

    public static void set(PcvMap.Table t, int r0, int c0, int r1, int c1, double value) {
        double v = Math.max(t.minValue(), Math.min(t.maxValue(), value));
        for (int r = r0; r <= r1; r++)
            for (int c = c0; c <= c1; c++) t.setValue(r, c, v);
    }

    /** Fills the inside of a selection by bilinear interpolation between its corner cells. */
    public static void interpolate(PcvMap.Table t, int r0, int c0, int r1, int c1) {
        double a = t.value(r0, c0), b = t.value(r0, c1), c = t.value(r1, c0), d = t.value(r1, c1);
        for (int r = r0; r <= r1; r++) {
            double fy = r1 == r0 ? 0 : (double) (r - r0) / (r1 - r0);
            for (int col = c0; col <= c1; col++) {
                double fx = c1 == c0 ? 0 : (double) (col - c0) / (c1 - c0);
                double top = a + (b - a) * fx, bottom = c + (d - c) * fx;
                t.setValue(r, col, top + (bottom - top) * fy);
            }
        }
    }

    /** Copies one table's values into another of the same shape (no-op if they share storage). */
    public static void copyValues(PcvMap.Table from, PcvMap.Table to) {
        if (from.block == to.block) return;
        if (!from.x.sameAs(to.x) || !from.y.sameAs(to.y)) throw new IllegalStateException("Tables have different axes");
        System.arraycopy(from.block.data, 0, to.block.data, 0, from.block.data.length);
    }
}
