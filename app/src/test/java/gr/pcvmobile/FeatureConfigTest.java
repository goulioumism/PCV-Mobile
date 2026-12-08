package gr.pcvmobile;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import gr.pcvmobile.pcv.FeatureConfig;
import gr.pcvmobile.pcv.FeatureConfig.Field;
import gr.pcvmobile.pcv.FeatureConfig.Kind;
import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

public class FeatureConfigTest {
    private FakePcv dev;
    private PcvClient client;

    @Before
    public void setUp() {
        dev = new FakePcv();
        client = new PcvClient(dev, null);
        dev.client = client;
    }

    private FeatureConfig get(Kind k) throws IOException {
        for (FeatureConfig f : FeatureConfig.readAll(client)) if (f.kind == k) return f;
        throw new AssertionError(k + " not found");
    }

    private static Field field(Kind k, String label) {
        for (Field f : k.fields) if (f.label.equals(label)) return f;
        throw new AssertionError(label);
    }

    @Test
    public void readsCapturedBlocks() throws IOException {
        List<FeatureConfig> all = FeatureConfig.readAll(client);
        assertEquals(4, all.size());

        FeatureConfig qs = get(Kind.QUICK_SHIFTER);
        assertEquals(0x6879, qs.blockAddr);
        assertFalse(qs.enabled()); // flags 0x70: bit 2 clear
        assertEquals(1, qs.get(field(Kind.QUICK_SHIFTER, "Switch")), 0);
        assertEquals(1, qs.get(field(Kind.QUICK_SHIFTER, "Mode")), 0);
        assertEquals(3000, qs.get(field(Kind.QUICK_SHIFTER, "Minimum RPM")), 0);
        assertEquals(250, qs.get(field(Kind.QUICK_SHIFTER, "Shift interval (ms)")), 0);
        assertEquals(85, qs.get(field(Kind.QUICK_SHIFTER, "Kill time 1–2 (ms)")), 0);
        assertEquals(75, qs.get(field(Kind.QUICK_SHIFTER, "Kill time 2–3 (ms)")), 0);
        assertEquals(70, qs.get(field(Kind.QUICK_SHIFTER, "Kill time 3–4 (ms)")), 0);
        assertEquals(65, qs.get(field(Kind.QUICK_SHIFTER, "Kill time 5–6 (ms)")), 0);

        FeatureConfig ms = get(Kind.MAP_SWITCH);
        assertEquals(0x6870, ms.blockAddr);
        assertFalse(ms.enabled());
        assertEquals(0, ms.get(field(Kind.MAP_SWITCH, "Switch")), 0);

        FeatureConfig ap = get(Kind.ACCEL_PUMP);
        assertTrue(ap.enabled());
        assertEquals(10.0, ap.get(field(Kind.ACCEL_PUMP, "Trigger, throttle change (%)")), 1e-9);
        assertEquals(5, ap.get(field(Kind.ACCEL_PUMP, "Duration (engine revs)")), 0);
        assertEquals(10, ap.get(field(Kind.ACCEL_PUMP, "Fuel adjustment (%)")), 0);

        FeatureConfig sf = get(Kind.START_FUEL);
        assertTrue(sf.enabled());
        assertEquals(10, sf.get(field(Kind.START_FUEL, "Run time (s)")), 1e-9);
        assertEquals(5, sf.get(field(Kind.START_FUEL, "Add fuel (%)")), 0);
        assertEquals(80.0, sf.get(field(Kind.START_FUEL, "Point 2 temperature")), 1e-9);
        assertEquals(15, sf.get(field(Kind.START_FUEL, "Point 1 fuel (%)")), 0);
    }

    @Test
    public void writesOnlyChangedBytesThenUpdates() throws IOException {
        byte[] before = dev.fram.clone();
        FeatureConfig ap = get(Kind.ACCEL_PUMP);
        ap.set(field(Kind.ACCEL_PUMP, "Fuel adjustment (%)"), -7);
        ap.set(field(Kind.ACCEL_PUMP, "Trigger, throttle change (%)"), 12.5);
        ap.setEnabled(false);
        dev.commands.clear();
        ap.write(client);

        // writes, then Clear errors and Update device, then read-back
        int i5001 = dev.commands.indexOf("5001");
        assertTrue(i5001 > 0);
        assertEquals("5000", dev.commands.get(i5001 + 1));
        assertEquals("4", dev.commands.get(i5001 - 1));

        before[0x6848] = 0x60;                 // accel pump bit 4 cleared
        before[0x6904 + 9] = (byte) -7;
        HidFrame.putU16(before, 0x6904 + 5, 125);
        assertArrayEquals(before, dev.fram);

        FeatureConfig again = get(Kind.ACCEL_PUMP);
        assertFalse(again.enabled());
        assertEquals(12.5, again.get(field(Kind.ACCEL_PUMP, "Trigger, throttle change (%)")), 1e-9);
        assertTrue(get(Kind.START_FUEL).enabled());
    }

    @Test
    public void killTimesAreStoredInMicroseconds() throws IOException {
        FeatureConfig qs = get(Kind.QUICK_SHIFTER);
        qs.set(field(Kind.QUICK_SHIFTER, "Kill time 1–2 (ms)"), 90);
        qs.setEnabled(true);
        qs.write(client);
        assertEquals(90000, HidFrame.getU32(dev.fram, 0x6879 + 11));
        assertEquals(0x74, dev.fram[0x6848]);
        // nothing outside the edited fields changed: output channel bytes stay as they were
        assertEquals(1, dev.fram[0x6879 + 31]);
    }

    @Test
    public void refusesOutOfRangeValues() throws IOException {
        FeatureConfig ap = get(Kind.ACCEL_PUMP);
        try {
            ap.set(field(Kind.ACCEL_PUMP, "Fuel adjustment (%)"), 150);
            fail("accepted 150 %");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        assertFalse(ap.changed());
    }

    @Test
    public void refusesUnexpectedBlockSize() throws IOException {
        dev.fram[0x6904] = 12;
        try {
            FeatureConfig.readAll(client);
            fail("accepted a 12-byte accel pump block");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("size"));
        }
    }

    @Test
    public void refusesWhenDeviceChangedSinceRead() throws IOException {
        FeatureConfig ms = get(Kind.MAP_SWITCH);
        FeatureConfig qs = get(Kind.QUICK_SHIFTER);
        ms.setEnabled(true);
        ms.write(client);
        qs.setEnabled(true); // its copy of the flags is now stale
        dev.writes = 0;
        try {
            qs.write(client);
            fail("wrote over a newer flags word");
        } catch (IOException expected) {
            assertEquals(0, dev.writes);
        }
        assertEquals(0x71, dev.fram[0x6848]);
    }
}
