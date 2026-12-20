package gr.pcvmobile.tune;

import gr.pcvmobile.map.PcvMap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fuel trims from ride logs: for each fuel table, the AFR measured against the map's target AFR,
 * per cell, from good samples only. Same rules as the PCV Tuner for PC and the datalog viewer.
 * Works on the map in memory only; nothing here talks to the PCV.
 */
public final class Tuner {

    public enum Filter {
        STRICT(0.3, true, 1.5, 0, 0.08), NORMAL(0.3, false, 2, 0.1, 0.12), LOOSE(0.2, false, 3, 0.2, 0.3);

        /** Seconds of steady throttle and rpm needed before the sample. */
        final double before;
        /** Strict also needs them steady from the sample until the AFR reading. */
        final boolean toAfr;
        final double tAbs, tRel, rRel;

        Filter(double before, boolean toAfr, double tAbs, double tRel, double rRel) {
            this.before = before;
            this.toAfr = toAfr;
            this.tAbs = tAbs;
            this.tRel = tRel;
            this.rRel = rRel;
        }
    }

    public static final class Settings {
        public Filter filter = Filter.NORMAL;
        public int minSamples = 5;
        public int maxTrim = 20;
        public boolean skipWarmUp = true;
        public boolean autoDelay = true;
        public double fixedDelay = 0.16;
        /** Leave out AFR readings that stay on exactly the same value for longer than {@link #stuckHold} seconds. */
        public boolean dropStuck = true;
        public double stuckHold = 0.5;
    }

    /** AFR delay fitted from throttle snaps: delay = a + b * 1000 / rpm. */
    public static final class DelayFit {
        public final double a, b, rmin, rmax, spread;
        public final int n;

        DelayFit(double a, double b, int n, double rmin, double rmax, double spread) {
            this.a = a;
            this.b = b;
            this.n = n;
            this.rmin = rmin;
            this.rmax = rmax;
            this.spread = spread;
        }

        public double at(double rpm) {
            return Math.max(0.02, Math.min(1.2, a + b * 1000 / Math.max(Math.max(800, rmin * 0.7), Double.isNaN(rpm) ? 3000 : rpm)));
        }
    }

    public static final class Cell {
        /** Fuel value before (%), new value, and the change. */
        public final int was, now, trim;
        /** Worked-out change before the max-trim limit. */
        public final double raw;
        public final boolean capped;
        public final int samples;
        public final double afr;

        Cell(int was, int now, double raw, boolean capped, int samples, double afr) {
            this.was = was;
            this.now = now;
            this.trim = now - was;
            this.raw = raw;
            this.capped = capped;
            this.samples = samples;
            this.afr = afr;
        }
    }

    /** Result for one fuel data block (one table, or several cylinders that share it). */
    public static final class TableResult {
        public final PcvMap.Table table;
        public final List<Integer> cylinders;
        /** Index of the AFR sensor used (0 = WB2AFR0), or -1 with {@link #error}. */
        public int sensor = -1;
        public String error;
        /** Per cell (row * cols + col); null where there are not enough good samples. */
        public Cell[] cells;
        /** Samples counted per cell (also where there are too few). */
        public int[] counts;
        public int used, trimmed, capped, thin;
        public final Map<String, Integer> leftOut = new LinkedHashMap<>();

        TableResult(PcvMap.Table table, List<Integer> cylinders) {
            this.table = table;
            this.cylinders = cylinders;
        }

        public String label() {
            if (cylinders.size() > 1) return "Fuel, cylinders " + join(cylinders) + " (shared table)";
            return "Fuel, cylinder " + cylinders.get(0);
        }
    }

    public static final class Result {
        public final DelayFit delay;
        public final int snaps;
        public final List<TableResult> tables;

        Result(DelayFit delay, int snaps, List<TableResult> tables) {
            this.delay = delay;
            this.snaps = snaps;
            this.tables = tables;
        }

        public int trimmed() {
            int k = 0;
            for (TableResult t : tables) if (t.error == null) k += t.trimmed;
            return k;
        }
    }

    private final RideLog log;
    private final PcvMap map;
    private final Settings s;
    private DelayFit fit;

    private Tuner(RideLog log, PcvMap map, Settings s) {
        this.log = log;
        this.map = map;
        this.s = s;
    }

    public static Result run(RideLog log, PcvMap map, Settings s) {
        Tuner t = new Tuner(log, map, s);
        List<double[]> ev = t.findDelays();
        t.fit = fitDelays(ev);
        List<TableResult> out = new ArrayList<>();
        IdentityHashMap<PcvMap.DataBlock, TableResult> byBlock = new IdentityHashMap<>();
        for (PcvMap.Table tb : map.tables) {
            if (tb.kind() != PcvMap.Kind.FUEL) continue;
            TableResult r = byBlock.get(tb.block);
            if (r == null) {
                r = new TableResult(tb, new ArrayList<>());
                byBlock.put(tb.block, r);
                out.add(r);
            }
            r.cylinders.add(tb.channel() - 0xD0 + 1);
        }
        for (TableResult r : out) t.compute(r);
        return new Result(t.fit, ev.size(), out);
    }

    /** Writes the new values into the map's fuel tables. Returns the number of cells changed. */
    public static int apply(Result r) {
        int k = 0;
        for (TableResult tr : r.tables) {
            if (tr.error == null && tr.cells != null) k += apply(tr);
        }
        return k;
    }

    static int apply(TableResult tr) {
        PcvMap.Table t = tr.table;
        int k = 0;
        for (int q = 0; q < tr.cells.length; q++) {
            Cell c = tr.cells[q];
            if (c == null || c.trim == 0) continue;
            int row = q / t.cols(), col = q % t.cols();
            t.setValue(row, col, c.now);
            k++;
        }
        return k;
    }

    // ------------------------------------------------------------ AFR delay

    double delayAt(double rpm) {
        if (s.autoDelay && fit != null) return fit.at(rpm);
        return s.fixedDelay;
    }

    private static boolean ok(double v) { return v >= 9 && v <= 22; }

    /**
     * AFR readings that are stale: the same value, to the last digit, for longer than hold seconds.
     * A live wideband reading moves every sample; in the owner's logs both sensors sometimes froze
     * together for up to a minute while rpm kept changing. The first readings of a run are kept.
     */
    static boolean[] stuckFlags(double[] t, double[] a, double hold) {
        int n = a.length;
        boolean[] st = new boolean[n];
        int start = 0;
        for (int i = 1; i < n; i++) {
            if (Double.isNaN(a[i]) || a[i] != a[i - 1]) { start = i; continue; }
            st[i] = t[i] - t[start] > hold + 1e-9;
        }
        return st;
    }

    private boolean[] stuck(double[] a) { return s.dropStuck && a != null ? stuckFlags(log.t, a, s.stuckHold) : null; }

    /** Throttle snaps and how long the AFR took to answer: each event is {rpm, delay, opening ? 1 : 0}. */
    List<double[]> findDelays() {
        List<double[]> ev = new ArrayList<>();
        double[] td = log.col("TPS"), rd = log.col("EngineRPM"), ad = log.col("WB2AFR0"), t = log.t;
        if (td == null || rd == null || ad == null) return ev;
        boolean[] st = stuck(ad);
        int n = log.n;
        final double L = 2, S6 = 0.6;
        for (int i = 1; i < n; i++) {
            boolean up = td[i] >= L && td[i - 1] < L, down = td[i] < L && td[i - 1] >= L;
            if (!up && !down || t[i] - t[i - 1] > 0.3) continue;
            double te = t[i - 1] + (td[i - 1] - L) / (td[i - 1] - td[i]) * (t[i] - t[i - 1]);
            int k = log.lo(t[i] - 0.6);
            if (!(rd[i] >= 1200) || k >= i - 1) continue;
            boolean gap = false;
            for (int q = k + 1; q < i; q++) if (t[q] - t[q - 1] > 0.3) gap = true;
            if (gap) continue;
            if (up) {
                boolean shut = true;
                for (int q = k; q < i; q++) if (!(td[q] < L)) { shut = false; break; }
                if (!shut) continue;
                double mx = 0;
                for (int q = i; q < n && t[q] - t[i] <= 0.5; q++) mx = Math.max(mx, td[q]);
                if (mx < 5) continue;
            } else {
                boolean open = true;
                for (int q = k; q < i; q++) if (!(td[q] >= L)) { open = false; break; }
                if (!open) continue;
                double mx = 0;
                for (int q = k; q < i; q++) mx = Math.max(mx, td[q]);
                if (mx < 8) continue;
                if (td[log.lo(te - 0.25)] < mx * 0.5) continue;
            }
            int kb = log.lo(te - 0.3);
            double bl = Double.POSITIVE_INFINITY, bh = Double.NEGATIVE_INFINITY;
            int bn = 0;
            for (int q = kb; q < i; q++) {
                double v = ad[q];
                if (!ok(v)) { bn = -1; break; }
                bl = Math.min(bl, v);
                bh = Math.max(bh, v);
                bn++;
            }
            if (bn < 2 || bh - bl > 1.6) continue;
            int hit = -1;
            double sg = 0;
            for (int j = i; j < n && t[j] - te <= 1.2; j++) {
                if (t[j] - t[j - 1] > 0.3) break;
                if (down && td[j] >= L) break;
                double v = ad[j];
                if (!ok(v)) {
                    if (!(v < 9)) { hit = j; sg = 1; }
                    break;
                }
                double dv = off(v, bl, bh);
                if (Math.abs(dv) >= S6) {
                    double nx = j + 1 < n ? ad[j + 1] : Double.NaN;
                    if (Math.abs(dv) < 1.2 && !(ok(nx) && Math.signum(off(nx, bl, bh)) == Math.signum(dv) && Math.abs(off(nx, bl, bh)) >= S6 * 0.6)) continue;
                    hit = j;
                    sg = Math.signum(dv);
                    break;
                }
            }
            if (hit < 0) continue;
            if (st != null) {
                boolean frozen = false;
                for (int q = kb; q <= hit; q++) if (st[q]) { frozen = true; break; }
                if (frozen) continue;
            }
            double ta = t[hit];
            double ref = sg > 0 ? bh : bl, vp = ad[hit - 1], vh = ad[hit];
            double a0 = ok(vp) ? (vp - ref) * sg : 0, a1 = ok(vh) ? (vh - ref) * sg : Double.NaN;
            if (a1 > a0 && a0 < S6) ta = t[hit - 1] + (S6 - a0) / (a1 - a0) * (t[hit] - t[hit - 1]);
            double d = ta - te;
            double rs = 0;
            int rn = 0;
            for (int q = i; q <= hit; q++) if (!Double.isNaN(rd[q])) { rs += rd[q]; rn++; }
            double r = rn > 0 ? rs / rn : rd[i];
            if (d > 0.02 && d <= 1.2 && r >= 1000) ev.add(new double[]{r, d, up ? 1 : 0});
        }
        return ev;
    }

    private static double off(double v, double bl, double bh) { return v > bh ? v - bh : v < bl ? v - bl : 0; }

    static DelayFit fitDelays(List<double[]> ev) {
        if (ev.size() < 4) return null;
        List<double[]> opens = new ArrayList<>();
        for (double[] e : ev) if (e[2] == 1) opens.add(e);
        List<double[]> base = ev;
        if (opens.size() >= 8) {
            double mn = Double.POSITIVE_INFINITY, mx = Double.NEGATIVE_INFINITY;
            for (double[] e : opens) { mn = Math.min(mn, 1000 / e[0]); mx = Math.max(mx, 1000 / e[0]); }
            if (mx - mn >= 0.12) base = opens;
        }
        List<double[]> pts = base;
        double[] f = fit(pts);
        for (int it = 0; it < 5; it++) {
            double[] res = new double[base.size()];
            for (int k = 0; k < res.length; k++) res[k] = resid(f, base.get(k));
            double lim = Math.max(0.06, 3 * 1.4826 * median(res));
            List<double[]> keep = new ArrayList<>();
            for (int k = 0; k < res.length; k++) if (res[k] <= lim) keep.add(base.get(k));
            if (keep.size() < 4 || keep.equals(pts)) break;
            pts = keep;
            f = fit(pts);
        }
        if (pts.size() < 4) return null;
        double rmin = Double.POSITIVE_INFINITY, rmax = Double.NEGATIVE_INFINITY;
        double[] rs = new double[pts.size()];
        for (int k = 0; k < pts.size(); k++) {
            rmin = Math.min(rmin, pts.get(k)[0]);
            rmax = Math.max(rmax, pts.get(k)[0]);
            rs[k] = resid(f, pts.get(k));
        }
        return new DelayFit(f[0], f[1], pts.size(), rmin, rmax, median(rs));
    }

    private static double resid(double[] f, double[] e) { return Math.abs(e[1] - (f[0] + f[1] * 1000 / e[0])); }

    /** Least squares of delay against 1000/rpm; a flat median when the rpm range is too narrow. */
    private static double[] fit(List<double[]> pts) {
        int n = pts.size();
        double[] xs = new double[n], ds = new double[n];
        double mn = Double.POSITIVE_INFINITY, mx = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < n; k++) {
            xs[k] = 1000 / pts.get(k)[0];
            ds[k] = pts.get(k)[1];
            mn = Math.min(mn, xs[k]);
            mx = Math.max(mx, xs[k]);
        }
        if (mx - mn < 0.12) return new double[]{median(ds), 0};
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int k = 0; k < n; k++) {
            sx += xs[k];
            sy += ds[k];
            sxx += xs[k] * xs[k];
            sxy += xs[k] * ds[k];
        }
        double b = (n * sxy - sx * sy) / (n * sxx - sx * sx), a = (sy - b * sx) / n;
        if (!(b >= 0)) return new double[]{median(ds), 0};
        if (a < 0) {
            a = 0;
            b = sxy / sxx;
        }
        return new double[]{a, b};
    }

    static double median(double[] a) {
        if (a.length == 0) return Double.NaN;
        double[] s = a.clone();
        Arrays.sort(s);
        int m = s.length >> 1;
        return s.length % 2 == 1 ? s[m] : (s[m - 1] + s[m]) / 2;
    }

    // ------------------------------------------------------------ warm-up

    /** Engine warm: 10 minutes of running, added up across stops of up to 20 minutes. */
    boolean[] warmFlags() {
        double[] run = log.col("EngineRunTime"), rpm = log.col("EngineRPM");
        int n = log.n;
        boolean[] w = new boolean[n];
        double acc = 0, last = Double.NaN;
        int pi = 0, next = 0;
        List<RideLog.Part> parts = log.parts;
        for (int i = 0; i < n; i++) {
            while (next < parts.size() && log.t[i] >= parts.get(next).t - 1e-9) {
                pi = next++;
                if (Double.isNaN(parts.get(pi).abs)) last = Double.NaN;
            }
            RideLog.Part p = parts.get(pi);
            double now = !Double.isNaN(p.abs) ? p.abs / 1000 + (log.t[i] - p.t) : log.t[i];
            double rt = run != null ? run[i] : Double.NaN;
            if (rpm != null && rpm[i] > 0) {
                if (now >= last && now - last <= 1200) acc += Math.min(now - last, 1);
                else acc = rt > 0 ? rt / 1000 : 0;
                last = now;
            }
            w[i] = acc >= 600 || rt >= 600000;
        }
        return w;
    }

    // ------------------------------------------------------------ target AFR

    private static double axVal(PcvMap.Axis a, int i) { return a.channel() == 0xC5 ? a.value(i) / 10.0 : a.value(i); }

    static double axPos(PcvMap.Axis a, double v) {
        int n = a.count();
        if (v <= axVal(a, 0)) return 0;
        for (int i = 1; i < n; i++) {
            double b = axVal(a, i);
            if (v <= b) {
                double p = axVal(a, i - 1);
                return i - 1 + (v - p) / Math.max(1e-9, b - p);
            }
        }
        return n - 1;
    }

    private double[] axisInput(PcvMap.Axis a) {
        if (a.channel() == 0xC5) return log.col("TPS");
        if (a.channel() == 0x1C) return log.col("EngineRPM");
        return null;
    }

    /** Target AFR from the map's table for sensor s (0x7C / 0x7D), at every log row; null if none. */
    private double[] targets(int s) {
        PcvMap.Table tb = map.find(0x7C + s);
        if (tb == null) tb = map.find(0x7C);
        if (tb == null) tb = map.find(0x7D);
        if (tb == null || tb.cols() < 2 || tb.rows() < 2) return null;
        double[] xs = axisInput(tb.x), ys = axisInput(tb.y);
        if (xs == null || ys == null) return null;
        int C = tb.cols(), R = tb.rows();
        double[] out = new double[log.n];
        int good = 0;
        for (int i = 0; i < log.n; i++) {
            double vx = xs[i], vy = ys[i];
            if (Double.isNaN(vx) || Double.isNaN(vy)) { out[i] = Double.NaN; continue; }
            double px = axPos(tb.x, vx), py = axPos(tb.y, vy);
            int cx = Math.min(C - 2, (int) Math.floor(px)), cy = Math.min(R - 2, (int) Math.floor(py));
            double fx = px - cx, fy = py - cy, sum = 0;
            boolean bad = false;
            for (int dy = 0; dy < 2 && !bad; dy++) {
                double wy = dy == 0 ? 1 - fy : fy;
                for (int dx = 0; dx < 2; dx++) {
                    double w = (dx == 0 ? 1 - fx : fx) * wy;
                    if (w < 1e-6) continue;
                    double v = tb.raw(cy + dy, cx + dx) / 10.0;
                    if (!(v > 0)) { bad = true; break; }
                    sum += w * v;
                }
            }
            out[i] = bad ? Double.NaN : sum;
            if (!bad) good++;
        }
        return good > 0 ? out : null;
    }

    // ------------------------------------------------------------ trims

    private static void no(TableResult r, String why) { r.leftOut.merge(why, 1, Integer::sum); }

    void compute(TableResult r) {
        PcvMap.Table ft = r.table;
        int cy = r.cylinders.size() == 1 ? r.cylinders.get(0) - 1 : 0;
        int sn = cy > 0 && log.col("WB2AFR" + cy) != null ? cy : 0;
        double[] xc = axisInput(ft.x), yc = axisInput(ft.y), afr = log.col("WB2AFR" + sn), td = log.col("TPS"), rd = log.col("EngineRPM");
        if (xc == null || yc == null || afr == null || td == null || rd == null) {
            r.error = "The logs need EngineRPM, TPS and WB2AFR" + sn + " columns.";
            return;
        }
        double[] tg = targets(sn);
        if (tg == null) {
            r.error = "This map has no Target AFR table.";
            return;
        }
        r.sensor = sn;
        double[] run = log.col("EngineRunTime"), integ = log.col("Integrator" + sn), ltt = log.col("LongTermTrim" + sn);
        boolean warm = s.skipWarmUp && run != null;
        boolean[] wf = warm ? warmFlags() : null;
        boolean[] st = stuck(afr);
        Filter F = s.filter;
        int C = ft.cols(), R = ft.rows(), cells = C * R;
        double[] wt = new double[cells], sm = new double[cells], as = new double[cells];
        int[] cnt = new int[cells];
        double[] t = log.t;
        double T = log.duration();
        for (int i = 0; i < log.n; i++) {
            double t0 = t[i], ta = t0 + delayAt(rd[i]);
            if (ta > T) { no(r, "gap in the log"); continue; }
            int j = log.idxAt(ta);
            if (Math.abs(t[j] - ta) > 0.4) { no(r, "gap in the log"); continue; }
            double rp = rd[i], tp = td[i], a = afr[j];
            if (Double.isNaN(rp) || Double.isNaN(tp)) { no(r, "gap in the log"); continue; }
            if (warm && !wf[i]) { no(r, "engine warming up"); continue; }
            if ((integ != null && integ[i] != 0 && !Double.isNaN(integ[i])) || (ltt != null && ltt[i] != 0 && !Double.isNaN(ltt[i]))) {
                no(r, "AutoTune correcting");
                continue;
            }
            if (rp < 1000) { no(r, "below 1000 rpm"); continue; }
            if (tp < 1 && rp > 2000) { no(r, "engine braking"); continue; }
            if (!(a >= 10.5 && a <= 18)) { no(r, "AFR reading not valid"); continue; }
            if (st != null && st[j]) { no(r, "AFR reading stuck"); continue; }
            int k = log.lo(t0 - F.before), qe = F.toAfr ? j : i;
            if (k >= i) { no(r, "gap in the log"); continue; }
            double tmn = Double.POSITIVE_INFINITY, tmx = Double.NEGATIVE_INFINITY, rmn = Double.POSITIVE_INFINITY, rmx = Double.NEGATIVE_INFINITY;
            for (int q = k; q <= qe; q++) {
                double a1 = td[q], b1 = rd[q];
                if (a1 < tmn) tmn = a1;
                if (a1 > tmx) tmx = a1;
                if (b1 < rmn) rmn = b1;
                if (b1 > rmx) rmx = b1;
            }
            if (!(tmx - tmn <= Math.max(F.tAbs, tp * F.tRel))) { no(r, "throttle moving"); continue; }
            if (!(rmx - rmn <= rp * F.rRel)) { no(r, "rpm changing"); continue; }
            double g = tg[i];
            if (!(g > 0)) { no(r, "no target AFR there"); continue; }
            double ratio = a / g, px = axPos(ft.x, xc[i]), py = axPos(ft.y, yc[i]);
            if (Double.isNaN(px) || Double.isNaN(py)) { no(r, "gap in the log"); continue; }
            int cx = (int) Math.floor(px), cyy = (int) Math.floor(py);
            double fx = px - cx, fy = py - cyy;
            for (int dy = 0; dy < 2; dy++) {
                double wy = dy == 0 ? 1 - fy : fy;
                for (int dx = 0; dx < 2; dx++) {
                    double w = (dx == 0 ? 1 - fx : fx) * wy;
                    if (w < 1e-6) continue;
                    int q = Math.min(R - 1, cyy + dy) * C + Math.min(C - 1, cx + dx);
                    wt[q] += w;
                    sm[q] += w * ratio;
                    as[q] += w * a;
                    if (w >= 0.25) cnt[q]++;
                }
            }
            r.used++;
        }
        r.cells = new Cell[cells];
        r.counts = cnt;
        int minS = s.minSamples, maxC = s.maxTrim;
        for (int q = 0; q < cells; q++) {
            int o = (int) Math.round(ft.value(q / C, q % C));
            if (cnt[q] >= minS && wt[q] >= minS * 0.4) {
                double raw = (100 + o) * (sm[q] / wt[q] - 1);
                boolean cap = Math.abs(raw) > maxC;
                double dl = Math.max(-maxC, Math.min(maxC, raw));
                int nw = (int) Math.max(-100, Math.min(155, Math.round(o + dl)));
                r.cells[q] = new Cell(o, nw, raw, cap, cnt[q], as[q] / wt[q]);
                if (nw != o) r.trimmed++;
                if (cap) r.capped++;
            } else if (cnt[q] > 0) {
                r.thin++;
            }
        }
    }

    private static String join(List<Integer> l) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size(); i++) b.append(i == 0 ? "" : " + ").append(l.get(i));
        return b.toString();
    }
}
