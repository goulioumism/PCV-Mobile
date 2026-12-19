package gr.pcvmobile;

import static org.junit.Assert.assertEquals;

import gr.pcvmobile.map.PcvMap;

import org.junit.Test;

public class PcvMapValuesTest {

    private static PcvMap.Table table(int channel, int... raw) {
        byte[] x = new byte[PcvMap.AXIS_RECORD], y = new byte[PcvMap.AXIS_RECORD];
        x[0] = (byte) raw.length;
        y[0] = 1;
        byte[] d = new byte[raw.length];
        for (int i = 0; i < raw.length; i++) d[i] = (byte) raw[i];
        return new PcvMap.Table((long) channel << 24, new PcvMap.Axis(x), new PcvMap.Axis(y), new PcvMap.DataBlock(d));
    }

    /** Ignition bytes as in a real SV1000 map: 0xFF..0xFD retard 1..3 degrees, 0x03..0x06 advance. */
    @Test
    public void ignitionIsSignedDegrees() {
        PcvMap.Table t = table(0xD6, 0xFF, 0xFE, 0xFD, 0x00, 0x03, 0x06);
        assertEquals(PcvMap.Kind.IGNITION, t.kind());
        assertEquals(-1, t.value(0, 0), 0);
        assertEquals(-2, t.value(0, 1), 0);
        assertEquals(-3, t.value(0, 2), 0);
        assertEquals(0, t.value(0, 3), 0);
        assertEquals(6, t.value(0, 5), 0);
        assertEquals("-3", t.format(t.value(0, 2)));
        t.setValue(0, 3, -4);
        assertEquals(0xFC, t.raw(0, 3));
        t.setValue(0, 4, -500);
        assertEquals(0x80, t.raw(0, 4));
    }

    @Test
    public void fuelAndTargetUnchanged() {
        PcvMap.Table f = table(0xD0, 95, 100, 112);
        assertEquals(-5, f.value(0, 0), 0);
        assertEquals(12, f.value(0, 2), 0);
        PcvMap.Table g = table(0x7C, 132);
        assertEquals(13.2, g.value(0, 0), 1e-9);
    }
}
