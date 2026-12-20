package gr.pcvmobile.tune;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.PvmFile;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

public class TunerTest {

    private static final int[] TPS = {0, 50, 100, 200};       // 0, 5, 10, 20 %
    private static final int[] RPM = {2000, 3000, 4000, 5000};

    private static PcvMap.Axis axis(int ch, int[] v) {
        byte[] raw = new byte[PcvMap.AXIS_RECORD];
        raw[0] = (byte) v.length;
        raw[1] = (byte) ch;
        for (int i = 0; i < v.length; i++) {
            raw[4 + 2 * i] = (byte) v[i];
            raw[5 + 2 * i] = (byte) (v[i] >> 8);
        }
        return new PcvMap.Axis(raw);
    }

    /** Fuel table(s) all 0 % except (4000 rpm, 10 %) = +5 %, target AFR 13.2 everywhere. */
    private static PcvMap map(boolean twoFuelTables) {
        PcvMap m = new PcvMap();
        PcvMap.Axis x = axis(0xC5, TPS), y = axis(0x1C, RPM);
        byte[] fuel = new byte[16];
        Arrays.fill(fuel, (byte) 100);
        fuel[2 * 4 + 2] = (byte) 105;
        PcvMap.DataBlock f1 = new PcvMap.DataBlock(fuel.clone());
        m.tables.add(new PcvMap.Table(0xD0L << 24, x, y, f1));
        m.tables.add(new PcvMap.Table(0xD1L << 24, x, y, twoFuelTables ? new PcvMap.DataBlock(fuel.clone()) : f1));
        byte[] tg = new byte[16];
        Arrays.fill(tg, (byte) 132);
        m.tables.add(new PcvMap.Table(0x7CL << 24, x, y, new PcvMap.DataBlock(tg)));
        return m;
    }

    /**
     * 10 Hz log: 60 s at 3000 rpm / 5 %, then 60 s at 4000 rpm / 10 %, engine long warm. The AFR wobbles
     * by ±0.01 like a live sensor; from frozenFrom on (row index, -1 = never) both sensors stop updating.
     */
    private static String csv(double afr1a, double afr1b, double afr2a, double afr2b, long runTimeMs, int frozenFrom) {
        StringBuilder b = new StringBuilder("time_ms,EngineRPM,TPS,WB2AFR0,WB2AFR1,EngineRunTime,AutoTuneFlags\n");
        long t0 = 1_766_000_000_000L;
        for (int i = 0; i < 1200; i++) {
            boolean first = i < 600;
            int k = frozenFrom >= 0 && i > frozenFrom ? frozenFrom : i;
            boolean f = k < 600;
            double w = k % 2 == 0 ? 0.01 : -0.01, a1 = f ? afr1a : afr1b, a2 = f ? afr2a : afr2b;
            b.append(t0 + i * 100L).append(',')
                    .append(first ? 3000 : 4000).append(',')
                    .append(first ? "5.0" : "10.0").append(',')
                    .append(String.format(Locale.US, "%.2f,%.2f", a1 > 0 ? a1 + w : 0, a2 > 0 ? a2 + w : 0)).append(',')
                    .append(runTimeMs + i * 100L).append(",0x00000000\n");
        }
        return b.toString();
    }

    private static String csv(double afr1a, double afr1b, double afr2a, double afr2b, long runTimeMs) {
        return csv(afr1a, afr1b, afr2a, afr2b, runTimeMs, -1);
    }

    private static RideLog ride(String csv) throws Exception {
        List<RideLog> l = new ArrayList<>();
        l.add(RideLog.parse("ride.csv", new StringReader(csv)));
        return RideLog.merge(l);
    }

    private static Tuner.Settings fixed() {
        Tuner.Settings s = new Tuner.Settings();
        s.autoDelay = false;
        s.fixedDelay = 0.2;
        return s;
    }

    private static int cell(int row, int col) { return row * TPS.length + col; }

    @Test
    public void leanAndRichCellsGetTheRightTrims() throws Exception {
        PcvMap m = map(false);
        // 10 % lean at 3000/5 %, 5 % rich at 4000/10 %
        Tuner.Result r = Tuner.run(ride(csv(13.2 * 1.10, 13.2 * 0.95, 0, 0, 900_000)), m, fixed());
        assertEquals(1, r.tables.size());
        Tuner.TableResult t = r.tables.get(0);
        assertNull(t.error);
        assertEquals(Arrays.asList(1, 2), t.cylinders);
        assertEquals(0, t.sensor);
        Tuner.Cell a = t.cells[cell(1, 1)], b = t.cells[cell(2, 2)];
        assertNotNull(a);
        assertNotNull(b);
        assertEquals(0, a.was);
        assertEquals(10, a.now);
        assertEquals(5, b.was);
        assertEquals(0, b.now);   // 5 + 105 * -5 % = -0.25 -> 0
        assertEquals(2, t.trimmed);
        for (int q = 0; q < 16; q++) if (q != cell(1, 1) && q != cell(2, 2)) assertNull("cell " + q, t.cells[q]);

        byte[] targetBefore = m.find(0x7C).block.data.clone();
        assertEquals(2, Tuner.apply(r));
        PcvMap.Table f = m.find(0xD0);
        assertEquals(10, f.value(1, 1), 0);
        assertEquals(0, f.value(2, 2), 0);
        assertEquals(0, f.value(0, 0), 0);
        assertTrue(Arrays.equals(targetBefore, m.find(0x7C).block.data));
    }

    @Test
    public void maxTrimLimitsTheChange() throws Exception {
        Tuner.Settings s = fixed();
        s.maxTrim = 5;
        Tuner.Result r = Tuner.run(ride(csv(13.2 * 1.10, 13.2, 0, 0, 900_000)), map(false), s);
        Tuner.Cell a = r.tables.get(0).cells[cell(1, 1)];
        assertEquals(5, a.now);
        assertTrue(a.capped);
        assertEquals(10, a.raw, 0.1);   // 2 of ~600 samples read the next hold's AFR
    }

    @Test
    public void eachCylinderUsesItsOwnSensor() throws Exception {
        PcvMap m = map(true);
        Tuner.Result r = Tuner.run(ride(csv(13.2 * 1.10, 13.2, 13.2 * 0.90, 13.2, 900_000)), m, fixed());
        assertEquals(2, r.tables.size());
        assertEquals(0, r.tables.get(0).sensor);
        assertEquals(1, r.tables.get(1).sensor);
        assertEquals(10, r.tables.get(0).cells[cell(1, 1)].now);
        assertEquals(-10, r.tables.get(1).cells[cell(1, 1)].now);
        Tuner.apply(r);
        assertEquals(10, m.find(0xD0).value(1, 1), 0);
        assertEquals(-10, m.find(0xD1).value(1, 1), 0);
    }

    @Test
    public void warmUpIsSkippedUnlessTurnedOff() throws Exception {
        String cold = csv(13.2 * 1.10, 13.2, 0, 0, 0);   // 2 minutes from a cold start
        Tuner.Result r = Tuner.run(ride(cold), map(false), fixed());
        assertEquals(0, r.tables.get(0).trimmed);
        assertTrue(r.tables.get(0).leftOut.get("engine warming up") > 1000);
        Tuner.Settings s = fixed();
        s.skipWarmUp = false;
        r = Tuner.run(ride(cold), map(false), s);
        assertEquals(10, r.tables.get(0).cells[cell(1, 1)].now);
    }

    @Test
    public void tooFewSamplesGiveNoTrim() throws Exception {
        Tuner.Settings s = fixed();
        s.minSamples = 700;   // each hold has 600 rows
        Tuner.Result r = Tuner.run(ride(csv(13.2 * 1.10, 13.2, 0, 0, 900_000)), map(false), s);
        assertEquals(0, r.tables.get(0).trimmed);
        assertTrue(r.tables.get(0).thin >= 2);
    }

    /** Sensors freeze on the first hold's lean reading for the whole second hold, as seen in real logs. */
    @Test
    public void stuckAfrReadingsAreLeftOut() throws Exception {
        String frozen = csv(13.2 * 1.10, 13.2, 0, 0, 900_000, 590);
        Tuner.Result r = Tuner.run(ride(frozen), map(false), fixed());
        Tuner.TableResult t = r.tables.get(0);
        assertEquals(10, t.cells[cell(1, 1)].now);
        assertNull(t.cells[cell(2, 2)]);   // every reading there was the stale 3000 rpm value
        assertTrue(t.leftOut.get("AFR reading stuck") > 550);
        // turned off, the stale lean reading would wrongly add fuel at 4000 rpm / 10 %
        Tuner.Settings s = fixed();
        s.dropStuck = false;
        t = Tuner.run(ride(frozen), map(false), s).tables.get(0);
        assertTrue(t.cells[cell(2, 2)].now > 5);
    }

    @Test
    public void stuckFlagsKeepTheFirstHalfSecond() {
        double[] t = new double[12], a = new double[12];
        for (int i = 0; i < 12; i++) { t[i] = i * 0.1; a[i] = i < 2 ? 13 + i * 0.1 : 14.0; }
        boolean[] st = Tuner.stuckFlags(t, a, 0.5);
        for (int i = 0; i < 12; i++) assertTrue("row " + i, st[i] == (i >= 8));   // run starts at row 2, 0.5 s later is row 7
    }

    @Test
    public void mapWithoutTargetAfrIsReported() throws Exception {
        PcvMap m = map(false);
        m.tables.remove(2);
        Tuner.Result r = Tuner.run(ride(csv(14, 14, 0, 0, 900_000)), m, fixed());
        assertNotNull(r.tables.get(0).error);
        assertEquals(0, Tuner.apply(r));
    }

    @Test
    public void delayFitFollowsRpm() {
        List<double[]> ev = new ArrayList<>();
        for (int k = 0; k < 40; k++) {
            double rpm = 1500 + k * 160;
            ev.add(new double[]{rpm, 0.066 + 0.593 * 1000 / rpm + (k % 3 - 1) * 0.01, 1});
        }
        ev.add(new double[]{3000, 1.1, 1});   // one outlier
        Tuner.DelayFit f = Tuner.fitDelays(ev);
        assertNotNull(f);
        assertEquals(0.066, f.a, 0.02);
        assertEquals(0.593, f.b, 0.05);
        assertEquals(40, f.n);
        assertTrue(f.at(1500) > f.at(6000));
    }

    @Test
    public void narrowRpmRangeGivesOneDelay() {
        List<double[]> ev = new ArrayList<>();
        for (int k = 0; k < 10; k++) ev.add(new double[]{4000 + k * 20, 0.2, 1});
        Tuner.DelayFit f = Tuner.fitDelays(ev);
        assertEquals(0.2, f.a, 1e-9);
        assertEquals(0, f.b, 1e-9);
        assertNull(Tuner.fitDelays(ev.subList(0, 3)));
    }

    @Test
    public void parsesSemicolonFilesAndMergesParts() throws Exception {
        RideLog a = RideLog.parse("a.csv", new StringReader("Time (s);EngineRPM;TPS;WB2AFR0\n0;3000;5,5;13,2\n0,1;3010;5,5;0\n0,2;3020;5,6;13,4\n"));
        assertEquals(3, a.n);
        assertEquals(5.5, a.col("TPS")[0], 1e-9);
        assertTrue(Double.isNaN(a.col("WB2AFR0")[1]));   // 0 = no reading
        assertEquals(0.2, a.duration(), 1e-9);
        RideLog b = RideLog.parse("b.csv", new StringReader("time_ms,EngineRPM,Gear\n1766000000000,2000,3\n1766000000100,2100,3\n"));
        RideLog m = RideLog.merge(Arrays.asList(a, b));
        assertEquals(5, m.n);
        assertEquals(2, m.parts.size());
        assertEquals(0.2 + RideLog.GAP, m.parts.get(1).t, 1e-9);
        assertEquals(1766000000000.0, m.parts.get(1).abs, 0);
        assertTrue(Double.isNaN(m.col("Gear")[0]));
        assertEquals(3, m.col("Gear")[4], 0);
        assertTrue(Double.isNaN(m.col("TPS")[3]));
    }

    @Test(expected = java.io.IOException.class)
    public void refusesFilesWithoutRpm() throws Exception {
        RideLog.parse("x.csv", new StringReader("a,b\n1,2\n3,4\n"));
    }

    /**
     * Optional check on real rides. Private logs and maps are not committed: set PCV_TUNE_PVM to a .pvm
     * and PCV_TUNE_CSV to one or more CSV paths separated by ';' to print the trims.
     */
    @Test
    public void realRides() throws Exception {
        String pvm = System.getenv("PCV_TUNE_PVM"), csvs = System.getenv("PCV_TUNE_CSV");
        assumeTrue(pvm != null && csvs != null && Files.exists(Paths.get(pvm)));
        PcvMap m = PvmFile.read(Files.readAllBytes(Paths.get(pvm)));
        List<RideLog> logs = new ArrayList<>();
        for (String p : csvs.split(";")) {
            Path path = Paths.get(p.trim());
            logs.add(RideLog.parse(path.getFileName().toString(), new StringReader(new String(Files.readAllBytes(path), StandardCharsets.UTF_8))));
        }
        Tuner.Settings s = new Tuner.Settings();
        s.skipWarmUp = !"0".equals(System.getenv("PCV_TUNE_WARM"));
        s.dropStuck = !"0".equals(System.getenv("PCV_TUNE_STUCK"));
        Tuner.Result r = Tuner.run(RideLog.merge(logs), m, s);
        StringBuilder out = new StringBuilder();
        if (r.delay != null) out.append(String.format(Locale.US, "delay a=%.3f b=%.3f n=%d snaps=%d%n", r.delay.a, r.delay.b, r.delay.n, r.snaps));
        for (Tuner.TableResult t : r.tables) {
            out.append(t.label()).append(" -> AFR ").append(t.sensor + 1).append(", good ").append(t.used).append(", trims ").append(t.trimmed)
                    .append(", capped ").append(t.capped).append(", thin ").append(t.thin).append('\n');
            if (t.error != null) { out.append("  ").append(t.error).append('\n'); continue; }
            for (int row = 0; row < t.table.rows(); row++) {
                StringBuilder line = new StringBuilder(String.format(Locale.US, "%6d ", t.table.y.value(row)));
                boolean any = false;
                for (int col = 0; col < t.table.cols(); col++) {
                    Tuner.Cell c = t.cells[row * t.table.cols() + col];
                    any |= c != null;
                    line.append(c == null ? "   ." : String.format(Locale.US, "%4s", (c.trim > 0 ? "+" : "") + c.trim));
                }
                if (any) out.append(line).append('\n');
            }
        }
        System.out.println(out);
        assertFalse(r.tables.isEmpty());
    }
}
