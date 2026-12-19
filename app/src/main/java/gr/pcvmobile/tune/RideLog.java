package gr.pcvmobile.tune;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One or more ride logs (CSV, as recorded by this app or the PC datalog viewer), placed end to end.
 * Time is in seconds from the start of the first log; consecutive logs are {@link #GAP} seconds apart,
 * so no check reaches from one ride into the next.
 */
public final class RideLog {

    public static final double GAP = 5;

    /** One file's place in the combined log. */
    public static final class Part {
        public final String name;
        /** Start time in the combined log, seconds. */
        public final double t;
        public final int n;
        /** Wall-clock time of the part's first row, epoch ms, or NaN when the log has none. */
        public final double abs;

        Part(String name, double t, int n, double abs) {
            this.name = name;
            this.t = t;
            this.n = n;
            this.abs = abs;
        }
    }

    public final double[] t;
    public final int n;
    public final Map<String, double[]> cols;
    public final List<Part> parts;

    private RideLog(double[] t, Map<String, double[]> cols, List<Part> parts) {
        this.t = t;
        this.n = t.length;
        this.cols = cols;
        this.parts = parts;
    }

    public double duration() { return n == 0 ? 0 : t[n - 1]; }

    public double[] col(String key) { return cols.get(key); }

    /** Reads one CSV log. Needs a header row and an EngineRPM column. */
    public static RideLog parse(String name, Reader r) throws IOException {
        BufferedReader br = r instanceof BufferedReader ? (BufferedReader) r : new BufferedReader(r);
        String h0;
        do {
            h0 = br.readLine();
            if (h0 == null) throw new IOException(name + ": the file is empty");
        } while (h0.trim().isEmpty());
        char sep = h0.indexOf('\t') >= 0 ? '\t' : (count(h0, ';') > count(h0, ',') ? ';' : ',');
        String[] head = split(h0, sep);
        for (int i = 0; i < head.length; i++) head[i] = unquote(head[i].trim());
        int ti = -1;
        for (int i = 0; i < head.length; i++) if (head[i].toLowerCase(java.util.Locale.ROOT).startsWith("time")) { ti = i; break; }
        List<double[]> rows = new ArrayList<>();
        String line;
        while ((line = br.readLine()) != null) {
            if (line.trim().isEmpty()) continue;
            String[] p = split(line, sep);
            double[] v = new double[head.length];
            for (int c = 0; c < head.length; c++) {
                String s = c < p.length ? unquote(p[c].trim()) : "";
                if (sep == ';') s = s.replace(',', '.');
                v[c] = num(s);
            }
            rows.add(v);
        }
        int n = rows.size();
        if (n < 2) throw new IOException(name + ": the file needs a header row and at least two rows of data");
        double[] t = new double[n];
        double abs0 = Double.NaN;
        if (ti >= 0) {
            boolean ms = head[ti].toLowerCase(java.util.Locale.ROOT).contains("ms");
            double t0 = Double.NaN;
            for (double[] v : rows) if (!Double.isNaN(v[ti])) { t0 = v[ti]; break; }
            if (ms && t0 > 1e12) abs0 = t0;
            double prev = 0;
            for (int i = 0; i < n; i++) {
                double v = (rows.get(i)[ti] - t0) / (ms ? 1000 : 1);
                if (Double.isNaN(v) || v < prev) v = prev;
                t[i] = prev = v;
            }
        } else {
            for (int i = 0; i < n; i++) t[i] = i / 10.0;
        }
        Map<String, double[]> cols = new LinkedHashMap<>();
        for (int c = 0; c < head.length; c++) {
            if (c == ti || head[c].isEmpty()) continue;
            double[] d = new double[n];
            boolean afr = head[c].startsWith("WB2AFR");
            for (int i = 0; i < n; i++) {
                double v = rows.get(i)[c];
                d[i] = afr && !(v > 0) ? Double.NaN : v;
            }
            cols.put(head[c], d);
        }
        if (!cols.containsKey("EngineRPM")) throw new IOException(name + ": no EngineRPM column, so this is not a PCV log");
        List<Part> parts = new ArrayList<>();
        parts.add(new Part(name, 0, n, abs0));
        return new RideLog(t, cols, parts);
    }

    /** Places logs end to end, {@link #GAP} seconds apart. Columns missing from a log are NaN there. */
    public static RideLog merge(List<RideLog> list) {
        List<String> keys = new ArrayList<>();
        int n = 0;
        for (RideLog l : list) {
            n += l.n;
            for (String k : l.cols.keySet()) if (!keys.contains(k)) keys.add(k);
        }
        double[] t = new double[n];
        Map<String, double[]> cols = new LinkedHashMap<>();
        for (String k : keys) {
            double[] d = new double[n];
            Arrays.fill(d, Double.NaN);
            cols.put(k, d);
        }
        List<Part> parts = new ArrayList<>();
        int o = 0;
        double off = 0;
        for (RideLog l : list) {
            for (Part p : l.parts) parts.add(new Part(p.name, p.t + off, p.n, p.abs));
            for (int i = 0; i < l.n; i++) t[o + i] = l.t[i] + off;
            for (Map.Entry<String, double[]> e : l.cols.entrySet()) System.arraycopy(e.getValue(), 0, cols.get(e.getKey()), o, l.n);
            o += l.n;
            off += l.duration() + GAP;
        }
        return new RideLog(t, cols, parts);
    }

    /** First index with t >= tt. */
    int lo(double tt) {
        int a = 0, b = n;
        while (a < b) {
            int m = (a + b) >>> 1;
            if (t[m] < tt) a = m + 1;
            else b = m;
        }
        return a;
    }

    /** Index of the row nearest to tt. */
    int idxAt(double tt) {
        int i = Math.min(n - 1, lo(tt));
        return i > 0 && tt - t[i - 1] < t[i] - tt ? i - 1 : i;
    }

    private static int count(String s, char c) {
        int k = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) k++;
        return k;
    }

    private static String[] split(String s, char sep) {
        List<String> out = new ArrayList<>();
        int a = 0;
        for (int i = 0; i <= s.length(); i++) {
            if (i == s.length() || s.charAt(i) == sep) {
                out.add(s.substring(a, i));
                a = i + 1;
            }
        }
        return out.toArray(new String[0]);
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') return s.substring(1, s.length() - 1);
        return s;
    }

    private static double num(String s) {
        if (s.isEmpty() || s.startsWith("0x") || s.startsWith("0X")) return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
