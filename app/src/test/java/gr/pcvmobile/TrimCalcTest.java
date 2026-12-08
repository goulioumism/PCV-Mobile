package gr.pcvmobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import gr.pcvmobile.map.MapOps;
import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.TrimCalc;

import java.util.Locale;

import org.junit.Test;

public class TrimCalcTest {

    private static PcvMap.Axis axis(int channel, int... v) {
        byte[] raw = new byte[PcvMap.AXIS_RECORD];
        raw[0] = (byte) v.length;
        raw[1] = (byte) channel;
        for (int i = 0; i < v.length; i++) {
            raw[4 + 2 * i] = (byte) v[i];
            raw[5 + 2 * i] = (byte) (v[i] >> 8);
        }
        return new PcvMap.Axis(raw);
    }

    /** 3 x 3 map: throttle 0/10/20 %, rpm 2000/3000/4000; target 14.0 except a 0 cell at 4000 rpm, 20 %. */
    private static PcvMap map(int fuelPct) {
        PcvMap.Axis x = axis(0xC5, 0, 100, 200), y = axis(0x1C, 2000, 3000, 4000);
        byte[] fuel = new byte[9], target = new byte[9], trim = new byte[9];
        java.util.Arrays.fill(fuel, (byte) (100 + fuelPct));
        java.util.Arrays.fill(target, (byte) 140);
        target[8] = 0;
        PcvMap m = new PcvMap();
        PcvMap.DataBlock fb = new PcvMap.DataBlock(fuel);
        for (int c = 0; c < 4; c++) m.tables.add(new PcvMap.Table((0xD0L + c) << 24 | 0x3F40C1, x, y, fb));
        m.tables.add(new PcvMap.Table(0x7CL << 24 | 0x3F4AC1, x, y, new PcvMap.DataBlock(target)));
        m.tables.add(new PcvMap.Table(0x7AL << 24 | 0x3F4BC1, x, y, new PcvMap.DataBlock(new byte[9])));
        m.tables.add(new PcvMap.Table(0x7EL << 24 | 0x3F4CC1, x, y, new PcvMap.DataBlock(trim)));
        return m;
    }

    private static final String HEADER = "time_ms,EngineRPM,TPS,WB2AFR0,WB2AFR1,TargetAFR0,LongTermTrim0,Integrator0,EngineRunTime,AutoTuneFlags\n";

    private static void row(StringBuilder b, long t, int rpm, double tps, double afr, long run, int integ) {
        b.append(String.format(Locale.US, "%d,%d,%.1f,%.2f,9.99,0.0,0.00,%d,%d,0x00000004\n", t, rpm, tps, afr, integ, run));
    }

    @Test
    public void steadyLeanCellGetsMoreFuel() throws Exception {
        StringBuilder b = new StringBuilder(HEADER);
        long t = 1_000_000;
        // 20 s cold: left out
        for (int i = 0; i < 200; i++, t += 100) row(b, t, 3000, 10.0, 12.0, 100_000 + i * 100L, 0);
        // 30 s warm, steady at 3000 rpm / 10 %, AFR 14.7 against target 14.0: 5 % lean
        for (int i = 0; i < 300; i++, t += 100) row(b, t, 3000, 10.0, 14.7, 700_000 + i * 100L, 0);
        // 5 s of engine braking: left out
        for (int i = 0; i < 50; i++, t += 100) row(b, t, 4000, 0.0, 17.9, 800_000 + i * 100L, 0);
        // 5 s with AutoTune correcting: left out
        for (int i = 0; i < 50; i++, t += 100) row(b, t, 2000, 10.0, 12.0, 900_000 + i * 100L, 12);

        PcvMap m = map(-20);
        TrimCalc.Log lg = TrimCalc.Log.parseCsv(b.toString());
        TrimCalc.Result r = TrimCalc.compute(m, lg, new TrimCalc.Settings());

        assertEquals(1, r.cells());
        // (100 - 20) * (14.7 / 14.0 - 1) = 4
        assertEquals(4, r.trim[1][1]);
        assertTrue(r.rejected.get(TrimCalc.R_WARMUP) >= 200);
        assertTrue(r.rejected.get(TrimCalc.R_DECEL) >= 40);
        assertTrue(r.rejected.get(TrimCalc.R_AUTOTUNE) >= 40);

        assertEquals(1, TrimCalc.apply(m, r));
        PcvMap.Table trim = m.find(0x7E);
        assertEquals(4.0, trim.value(1, 1), 0);
        assertEquals(0.0, trim.value(0, 0), 0);
        MapOps.acceptTrims(m);
        assertEquals(-16.0, m.find(0xD0).value(1, 1), 0);
        assertEquals(-20.0, m.find(0xD0).value(0, 0), 0);
    }

    @Test
    public void movingThrottleAndMissingTargetAreLeftOut() throws Exception {
        StringBuilder b = new StringBuilder(HEADER);
        long t = 1_000_000;
        // throttle sweeping: never steady
        for (int i = 0; i < 300; i++, t += 100) row(b, t, 3000, (i % 2 == 0) ? 5.0 : 15.0, 14.7, 700_000 + i * 100L, 0);
        // steady in the cell with no target
        for (int i = 0; i < 300; i++, t += 100) row(b, t, 4000, 20.0, 14.7, 800_000 + i * 100L, 0);
        TrimCalc.Result r = TrimCalc.compute(map(0), TrimCalc.Log.parseCsv(b.toString()), new TrimCalc.Settings());
        assertEquals(0, r.cells());
        assertTrue(r.rejected.get(TrimCalc.R_THROTTLE) >= 290);
        assertTrue(r.rejected.get(TrimCalc.R_NO_TARGET) >= 290);
    }

    @Test
    public void largeTrimsAreCapped() throws Exception {
        StringBuilder b = new StringBuilder(HEADER);
        long t = 1_000_000;
        for (int i = 0; i < 300; i++, t += 100) row(b, t, 2000, 0.0, 17.5, 700_000 + i * 100L, 0);
        TrimCalc.Result r = TrimCalc.compute(map(0), TrimCalc.Log.parseCsv(b.toString()), new TrimCalc.Settings());
        assertEquals(20, r.trim[0][0]);
        assertEquals(1, r.clipped);
    }
}
