package gr.pcvmobile.map;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Works out fuel trims from a live-data log recorded with AutoTune off, using the
 * map's own Target AFR table. Offline: nothing here talks to the PCV.
 *
 * <p>For every sample that passes the filters the measured AFR (taken {@code lagMs}
 * later, for the time the exhaust needs to reach the sensor) is divided by the target
 * AFR at that rpm and throttle. The ratio is spread over the four surrounding cells
 * by bilinear weight. A cell's trim is the fuel change that brings its weighted mean
 * ratio to 1, in fuel-table points: {@code (100 + fuel) * (ratio - 1)}.
 */
public final class TrimCalc {
    private TrimCalc() {}

    /** Filters for a "good" sample. Defaults match the owner's AutoTune settings where there is one. */
    public static final class Settings {
        /** Warm engine: same wait as the PCV's AutoTune run-time setting (600 s). */
        public long minRunMs = 600_000;
        /** AFR outside this range is a sensor that is not ready, a fuel cut or a misfire. */
        public double afrMin = 10.5, afrMax = 18.0;
        public double minRpm = 1000;
        /** Closed throttle above this rpm is engine braking (lean, fuel cut). */
        public double decelTps = 1.0, decelRpm = 2000;
        /** Throttle and rpm must be steady from {@code steadyMs} before the sample until the AFR reading. */
        public long steadyMs = 300;
        public double maxTpsSwing = 1.5;
        public double maxRpmSwingPct = 8;
        /** Exhaust transport delay to the sensor. */
        public long lagMs = 100;
        /** Larger gaps between samples break the steady check. */
        public long maxGapMs = 400;
        /** A cell needs this many samples that sit mostly in it, and this much total weight. */
        public int minSamples = 10;
        public double minWeight = 4;
        /** Largest trim written, in fuel-table points. */
        public int cap = 20;
    }

    /** The columns of an app CSV log that the calculation uses. */
    public static final class Log {
        public final int size;
        final long[] t;
        final double[] rpm, tps, afr, run, integrator, trim;
        public final boolean hasRunTime, hasAutoTune;

        private Log(int n, boolean run, boolean at) {
            size = n;
            t = new long[n];
            rpm = new double[n];
            tps = new double[n];
            afr = new double[n];
            this.run = new double[n];
            integrator = new double[n];
            trim = new double[n];
            hasRunTime = run;
            hasAutoTune = at;
        }

        /** Parses a log recorded by this app (header row with the PC5 channel names). */
        public static Log parseCsv(String text) throws IOException {
            String[] lines = text.split("\r?\n");
            if (lines.length < 2) throw new IOException("The log is empty");
            String[] h = lines[0].trim().split(",");
            int ct = col(h, "time_ms"), cr = col(h, "EngineRPM"), cp = col(h, "TPS"), ca = col(h, "WB2AFR0");
            if (ct < 0 || cr < 0 || cp < 0 || ca < 0) {
                throw new IOException("The log needs time_ms, EngineRPM, TPS and WB2AFR0 columns (record it with this app)");
            }
            int cu = col(h, "EngineRunTime"), ci = col(h, "Integrator0"), cl = col(h, "LongTermTrim0");
            List<String[]> rows = new ArrayList<>(lines.length);
            for (int i = 1; i < lines.length; i++) {
                String s = lines[i].trim();
                if (s.isEmpty()) continue;
                String[] f = s.split(",");
                if (f.length < h.length) continue;
                rows.add(f);
            }
            Log l = new Log(rows.size(), cu >= 0, ci >= 0 && cl >= 0);
            int n = 0;
            for (String[] f : rows) {
                try {
                    l.t[n] = Long.parseLong(f[ct].trim());
                    l.rpm[n] = num(f[cr]);
                    l.tps[n] = num(f[cp]);
                    l.afr[n] = num(f[ca]);
                    l.run[n] = cu >= 0 ? num(f[cu]) : Double.MAX_VALUE;
                    l.integrator[n] = ci >= 0 ? num(f[ci]) : 0;
                    l.trim[n] = cl >= 0 ? num(f[cl]) : 0;
                    if (n > 0 && l.t[n] < l.t[n - 1]) continue; // out of order: drop
                    n++;
                } catch (NumberFormatException ignored) {
                    // bad row: skip it
                }
            }
            if (n < 2) throw new IOException("The log has no usable rows");
            if (n == l.size) return l;
            Log c = new Log(n, l.hasRunTime, l.hasAutoTune);
            System.arraycopy(l.t, 0, c.t, 0, n);
            System.arraycopy(l.rpm, 0, c.rpm, 0, n);
            System.arraycopy(l.tps, 0, c.tps, 0, n);
            System.arraycopy(l.afr, 0, c.afr, 0, n);
            System.arraycopy(l.run, 0, c.run, 0, n);
            System.arraycopy(l.integrator, 0, c.integrator, 0, n);
            System.arraycopy(l.trim, 0, c.trim, 0, n);
            return c;
        }

        private static int col(String[] h, String name) {
            for (int i = 0; i < h.length; i++) if (h[i].trim().equals(name)) return i;
            return -1;
        }

        private static double num(String s) {
            s = s.trim();
            if (s.startsWith("0x")) return Long.parseLong(s.substring(2), 16);
            return Double.parseDouble(s);
        }

        public long durationMs() { return size == 0 ? 0 : t[size - 1] - t[0]; }
    }

    public static final class Result {
        public final int rows, cols;
        /** Trim per cell in fuel-table points; {@link #NO_DATA} where the cell had too few good samples. */
        public final int[][] trim;
        /** Samples that sat mostly in each cell. */
        public final int[][] samples;
        public final int total;
        public int used;
        public int clipped;
        /** Why samples were left out, in the order the filters run. */
        public final Map<String, Integer> rejected = new LinkedHashMap<>();

        Result(int rows, int cols, int total) {
            this.rows = rows;
            this.cols = cols;
            this.total = total;
            trim = new int[rows][cols];
            samples = new int[rows][cols];
            for (int[] r : trim) java.util.Arrays.fill(r, NO_DATA);
        }

        public int cells() {
            int n = 0;
            for (int[] r : trim) for (int v : r) if (v != NO_DATA) n++;
            return n;
        }

        public int min() {
            int m = Integer.MAX_VALUE;
            for (int[] r : trim) for (int v : r) if (v != NO_DATA) m = Math.min(m, v);
            return m;
        }

        public int max() {
            int m = Integer.MIN_VALUE;
            for (int[] r : trim) for (int v : r) if (v != NO_DATA) m = Math.max(m, v);
            return m;
        }

        void reject(String why) { rejected.merge(why, 1, Integer::sum); }

        public String summary() {
            StringBuilder b = new StringBuilder(String.format(Locale.US, "%d of %d samples used", used, total));
            for (Map.Entry<String, Integer> e : rejected.entrySet()) {
                b.append(String.format(Locale.US, "\n  left out, %s: %d", e.getKey(), e.getValue()));
            }
            return b.toString();
        }
    }

    public static final int NO_DATA = Integer.MIN_VALUE;

    public static final String R_GAP = "gap in the log";
    public static final String R_WARMUP = "engine still warming up";
    public static final String R_AUTOTUNE = "AutoTune was correcting";
    public static final String R_LOW_RPM = "below minimum rpm";
    public static final String R_DECEL = "closed throttle (engine braking)";
    public static final String R_AFR = "AFR reading not valid";
    public static final String R_THROTTLE = "throttle moving";
    public static final String R_RPM = "rpm changing";
    public static final String R_NO_TARGET = "no target AFR in that area";

    /** Target AFR, fuel and trim tables of a map, checked to share the same axes. */
    static final class Tables {
        final PcvMap.Table target, fuel, trim;

        Tables(PcvMap m) {
            target = m.find(0x7C);
            trim = m.find(0x7E);
            PcvMap.Table f = null;
            for (PcvMap.Table t : m.tables) if (t.kind() == PcvMap.Kind.FUEL) { f = t; break; }
            fuel = f;
            if (target == null) throw new IllegalStateException("This map has no Target AFR table");
            if (fuel == null) throw new IllegalStateException("This map has no fuel table");
            if (trim == null) throw new IllegalStateException("This map has no AutoTune trim table to put the trims in");
            if (m.find(0x7D) != null || m.find(0x7F) != null) throw new IllegalStateException("Two-sensor maps are not supported yet");
            for (PcvMap.Table t : new PcvMap.Table[]{fuel, trim}) {
                if (!t.x.sameAs(target.x) || !t.y.sameAs(target.y)) {
                    throw new IllegalStateException(t.name() + " and the Target AFR table have different axes");
                }
            }
            if (target.y.channel() != 0x1C || target.x.channel() != 0xC5) {
                throw new IllegalStateException("Target AFR table is not RPM by throttle");
            }
        }
    }

    public static Result compute(PcvMap map, Log log, Settings s) {
        Tables tb = new Tables(map);
        PcvMap.Table tg = tb.target;
        int rows = tg.rows(), cols = tg.cols();
        Result r = new Result(rows, cols, log.size);
        double[][] w = new double[rows][cols];
        double[][] sum = new double[rows][cols];
        int j = 0, k = 0;
        int[] cell = new int[4];
        double[] cw = new double[4];
        for (int i = 0; i < log.size; i++) {
            while (j < log.size && log.t[j] < log.t[i] + s.lagMs) j++;
            if (j >= log.size || log.t[j] - log.t[i] > s.lagMs + s.maxGapMs) { r.reject(R_GAP); continue; }
            double rpm = log.rpm[i], tps = log.tps[i], afr = log.afr[j];
            if (log.run[i] < s.minRunMs) { r.reject(R_WARMUP); continue; }
            if (log.integrator[i] != 0 || log.trim[i] != 0) { r.reject(R_AUTOTUNE); continue; }
            if (rpm < s.minRpm) { r.reject(R_LOW_RPM); continue; }
            if (tps < s.decelTps && rpm > s.decelRpm) { r.reject(R_DECEL); continue; }
            if (afr < s.afrMin || afr > s.afrMax) { r.reject(R_AFR); continue; }
            while (k < i && log.t[k] < log.t[i] - s.steadyMs) k++;
            if (k == i || log.t[i] - log.t[k] > s.steadyMs + s.maxGapMs) { r.reject(R_GAP); continue; }
            double tMin = Double.MAX_VALUE, tMax = -Double.MAX_VALUE, rMin = Double.MAX_VALUE, rMax = -Double.MAX_VALUE;
            for (int q = k; q <= j; q++) {
                tMin = Math.min(tMin, log.tps[q]);
                tMax = Math.max(tMax, log.tps[q]);
                rMin = Math.min(rMin, log.rpm[q]);
                rMax = Math.max(rMax, log.rpm[q]);
            }
            if (tMax - tMin > s.maxTpsSwing) { r.reject(R_THROTTLE); continue; }
            if (rMax - rMin > rpm * s.maxRpmSwingPct / 100) { r.reject(R_RPM); continue; }

            // Throttle axis is stored in tenths of a percent, rpm axis in rpm.
            double[] fx = segment(tg.x, tps * 10), fy = segment(tg.y, rpm);
            int c0 = (int) fx[0], r0 = (int) fy[0];
            double cf = fx[1], rf = fy[1];
            int n = 0;
            int[][] pos = {{r0, c0}, {r0, c0 + 1}, {r0 + 1, c0}, {r0 + 1, c0 + 1}};
            double[] ws = {(1 - rf) * (1 - cf), (1 - rf) * cf, rf * (1 - cf), rf * cf};
            boolean noTarget = false;
            double target = 0;
            for (int q = 0; q < 4; q++) {
                if (ws[q] <= 0) continue;
                double tv = tg.value(pos[q][0], pos[q][1]);
                if (tv <= 0) { noTarget = true; break; }
                target += tv * ws[q];
                cell[n] = q;
                cw[n++] = ws[q];
            }
            if (noTarget || target <= 0) { r.reject(R_NO_TARGET); continue; }
            double ratio = afr / target;
            r.used++;
            for (int q = 0; q < n; q++) {
                int rr = pos[cell[q]][0], cc = pos[cell[q]][1];
                w[rr][cc] += cw[q];
                sum[rr][cc] += cw[q] * ratio;
                if (cw[q] >= 0.25) r.samples[rr][cc]++;
            }
        }
        for (int rr = 0; rr < rows; rr++) {
            for (int cc = 0; cc < cols; cc++) {
                if (w[rr][cc] < s.minWeight || r.samples[rr][cc] < s.minSamples) continue;
                double ratio = sum[rr][cc] / w[rr][cc];
                double fuel = tb.fuel.value(rr, cc);
                long t = Math.round((100 + fuel) * (ratio - 1));
                if (Math.abs(t) > s.cap) {
                    r.clipped++;
                    t = Math.max(-s.cap, Math.min(s.cap, t));
                }
                r.trim[rr][cc] = (int) t;
            }
        }
        return r;
    }

    /** Number of non-zero values in the map's AutoTune trim table. */
    public static int existingTrims(PcvMap map) {
        PcvMap.Table t = map.find(0x7E);
        if (t == null) return 0;
        int n = 0;
        for (byte b : t.block.data) if (b != 0) n++;
        return n;
    }

    /**
     * Replaces the map's AutoTune trim table with the result (cells without data
     * become 0), so the usual "Accept trims" adds them to the fuel table.
     *
     * @return number of non-zero trims written
     */
    public static int apply(PcvMap map, Result r) {
        Tables tb = new Tables(map);
        PcvMap.Table t = tb.trim;
        if (t.rows() != r.rows || t.cols() != r.cols) throw new IllegalStateException("Result does not fit the trim table");
        int n = 0;
        for (int rr = 0; rr < r.rows; rr++) {
            for (int cc = 0; cc < r.cols; cc++) {
                int v = r.trim[rr][cc] == NO_DATA ? 0 : r.trim[rr][cc];
                t.setValue(rr, cc, v);
                if (v != 0) n++;
            }
        }
        return n;
    }

    /** [segment index, fraction] of {@code v} on an axis, clamped to its ends. */
    static double[] segment(PcvMap.Axis a, double v) {
        int n = a.count();
        if (n < 2 || v <= a.value(0)) return new double[]{0, 0};
        if (v >= a.value(n - 1)) return new double[]{n - 2, 1};
        for (int i = 0; i < n - 1; i++) {
            double lo = a.value(i), hi = a.value(i + 1);
            if (v <= hi) return new double[]{i, hi > lo ? (v - lo) / (hi - lo) : 0};
        }
        return new double[]{n - 2, 1};
    }
}
