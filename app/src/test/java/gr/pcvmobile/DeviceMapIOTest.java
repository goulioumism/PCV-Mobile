package gr.pcvmobile;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import gr.pcvmobile.map.DeviceMapIO;
import gr.pcvmobile.map.MapOps;
import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.PvmFile;
import gr.pcvmobile.pcv.AutoTuneConfig;
import gr.pcvmobile.pcv.Channels;
import gr.pcvmobile.pcv.LiveSampler;
import gr.pcvmobile.pcv.PcvClient;

import java.io.IOException;

import org.junit.Before;
import org.junit.Test;

public class DeviceMapIOTest {
    private FakePcv dev;
    private PcvClient client;

    @Before
    public void setUp() {
        dev = new FakePcv();
        client = new PcvClient(dev, null);
        dev.client = client;
    }

    @Test
    public void firmwareVersion() throws IOException {
        assertEquals("0.1.8.5", client.firmware().versionString());
    }

    @Test
    public void readsMapFromDevice() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        assertEquals(7, m.tables.size());
        assertSame(m.tables.get(0).block, m.tables.get(3).block); // four fuel tables share storage
        assertEquals(4, m.blocks().size());
        PcvMap.Table fuel = m.tables.get(0);
        assertEquals(PcvMap.Kind.FUEL, fuel.kind());
        assertEquals(10, fuel.cols());
        assertEquals(51, fuel.rows());
        assertEquals("100", fuel.x.label(9));
        assertEquals(13000, fuel.y.value(50));
        assertEquals(-3.0, fuel.value(0, 0), 0);
        PcvMap.Table afr = m.find(0x7C);
        assertEquals(13.5, afr.value(0, 2), 1e-9);
        assertEquals("Test map", m.notesText().trim());
        assertEquals(0x98, m.headerWord4);
        assertEquals(0x04, m.headerExtra[0]);
        assertEquals(0x0f, m.headerExtra[11]);
    }

    @Test
    public void pvmRoundTripIsExact() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        byte[] f = PvmFile.write(m);
        // layout of the owner's file: 7 entries, 2 axes, 4 data blocks, notes
        assertEquals(0x30 + 8 + 7 * 16 + 2 * 196 + 4 * 510 + 256, f.length);
        PcvMap back = PvmFile.read(f);
        assertArrayEquals(f, PvmFile.write(back));
        assertSame(back.tables.get(0).block, back.tables.get(2).block);
    }

    @Test
    public void writesOnlyChangedCellsAndVerifies() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        PcvMap.Table fuel = m.tables.get(1);
        MapOps.add(fuel, 10, 2, 12, 5, 4); // 12 cells
        DeviceMapIO.Plan plan = DeviceMapIO.plan(client, m, null);
        assertEquals(12, plan.changedBytes);
        dev.quietAfterExit = true;
        DeviceMapIO.execute(client, m, plan, null);
        assertTrue(dev.writes >= 1);
        // nothing was sent after 0x5003 (the fake throws if it was); wake it for the checks below
        dev.quietAfterExit = false;
        dev.quiet = false;
        PcvMap again = DeviceMapIO.read(client, null);
        assertArrayEquals(m.tables.get(0).block.data, again.tables.get(0).block.data);
        // nothing left to write
        assertEquals(0, DeviceMapIO.plan(client, again, null).writes.size());
        // map writes are wrapped in edit mode, as MapWriter.Write does, with no config commit
        int enter = dev.commands.indexOf("5002"), exit = dev.commands.indexOf("5003");
        assertTrue(enter >= 0 && exit > enter);
        // verified by reading back inside edit mode, after the last write
        assertEquals("3", dev.commands.get(exit - 1));
        assertTrue(dev.commands.lastIndexOf("4") < exit - 1);
        for (int i = 0; i < dev.commands.size(); i++) {
            if (dev.commands.get(i).equals("4")) assertTrue(i > enter && i < exit);
        }
        assertFalse(dev.commands.contains("5000"));
        assertFalse(dev.commands.contains("5001"));
        assertFalse(dev.editMode);
    }

    @Test
    public void readsAndWritesAutoTuneSettings() throws IOException {
        AutoTuneConfig cfg = AutoTuneConfig.read(client);
        assertEquals(0x6844, cfg.featureAddr);
        assertEquals(0x690E, cfg.autoTuneAddr);
        assertTrue(cfg.enabled());
        assertTrue(cfg.requireRunTime());
        assertFalse(cfg.requireTemperature());
        assertEquals(600.0, cfg.runTimeSeconds(), 0);
        assertEquals(10, cfg.maxEnrichment());
        assertEquals(5, cfg.maxEnleanment());
        assertEquals(15.0, cfg.maxTargetAfr(), 1e-9);
        assertEquals(11.0, cfg.minTargetAfr(), 1e-9);

        byte[] before = java.util.Arrays.copyOfRange(dev.fram, 0x690E, 0x690E + 46);
        cfg.setEnabled(false);
        cfg.setMaxEnleanment(8);
        cfg.write(client);
        // only the AutoTune bit and the enleanment byte changed on the device
        assertEquals(0x30, dev.fram[0x6848]);
        assertEquals((byte) -8, dev.fram[0x690E + 17]);
        before[17] = (byte) -8;
        assertArrayEquals(before, java.util.Arrays.copyOfRange(dev.fram, 0x690E, 0x690E + 46));
        // configuration writes end with Clear errors then Update device, as in the capture
        int last4 = dev.commands.lastIndexOf("4");
        assertEquals("5001", dev.commands.get(last4 + 1));
        assertEquals("5000", dev.commands.get(last4 + 2));
        assertFalse(dev.commands.contains("5002"));

        AutoTuneConfig again = AutoTuneConfig.read(client);
        assertFalse(again.enabled());
        assertEquals(8, again.maxEnleanment());
    }

    @Test
    public void autoTuneWritesStayInsideTheEditedFields() throws IOException {
        AutoTuneConfig cfg = AutoTuneConfig.read(client);
        cfg.setRunTimeSeconds(120);
        for (Object[] w : cfg.writes()) {
            long a = (Long) w[0];
            int n = ((byte[]) w[1]).length;
            assertTrue(a >= 0x690E + 4 && a + n <= 0x690E + 18);
        }
        cfg.write(client);
        assertEquals(120.0, AutoTuneConfig.read(client).runTimeSeconds(), 0);
    }

    /** The PCV stores the map without answering 0x5003: the verified write is a success, and 0x5003 is sent only once. */
    @Test
    public void noAnswerToLeaveEditModeIsNotAnError() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        MapOps.add(m.tables.get(0), 0, 0, 3, 3, 2);
        DeviceMapIO.Plan plan = DeviceMapIO.plan(client, m, null);
        dev.silentExit = true;
        boolean answered = DeviceMapIO.execute(client, m, plan, null);
        org.junit.Assert.assertFalse(answered);
        assertArrayEquals(m.tables.get(0).block.data, java.util.Arrays.copyOfRange(dev.fram, 0, 510));
        assertEquals(1, java.util.Collections.frequency(dev.commands, "5003"));
        assertEquals("5003", dev.commands.get(dev.commands.size() - 1));
    }

    @Test
    public void largeChangeIsSplitIntoSingleReportWrites() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        MapOps.add(m.tables.get(0), 0, 0, 50, 9, 1);
        DeviceMapIO.Plan plan = DeviceMapIO.plan(client, m, null);
        DeviceMapIO.execute(client, m, plan, null); // FakePcv asserts each write fits one report
        assertEquals(11, dev.writes); // 510 bytes / 50
        assertArrayEquals(m.tables.get(0).block.data, java.util.Arrays.copyOfRange(dev.fram, 0, 510));
    }

    @Test
    public void refusesMapWithDifferentAxes() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        m.tables.get(0).y.raw[4] = 1; // change first RPM breakpoint
        try {
            DeviceMapIO.plan(client, m, null);
            fail("should refuse");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("axes"));
        }
        assertEquals(0, dev.writes);
    }

    @Test
    public void refusesWritesOutsideMapData() throws IOException {
        try {
            client.writeFram(0x6000, new byte[]{1});
            fail("should refuse");
        } catch (IOException expected) {
            assertFalse(dev.commands.contains("4"));
        }
    }

    @Test
    public void acceptTrimsAddsToSharedFuelOnce() throws IOException {
        PcvMap m = DeviceMapIO.read(client, null);
        PcvMap.Table trim = m.find(0x7E);
        trim.setValue(20, 3, 6);
        trim.setValue(21, 4, -2);
        double before = m.tables.get(0).value(20, 3);
        double before2 = m.tables.get(0).value(21, 4);
        int n = MapOps.acceptTrims(m);
        assertEquals(2, n);
        assertEquals(before + 6, m.tables.get(2).value(20, 3), 0);
        assertEquals(before2 - 2, m.tables.get(2).value(21, 4), 0);
        assertEquals(0, trim.value(20, 3), 0);
    }

    @Test
    public void liveSamplerUsesAllChannelsWhenTheDeviceAnswersThem() throws IOException {
        for (Channels.Def d : Channels.all()) dev.channelSize[d.id] = d.nominalSize;
        dev.channelValue[0x1C] = 4100;
        LiveSampler s = new LiveSampler();
        s.probe(client, null);
        assertEquals(Channels.all().size(), s.active().size());
        assertEquals(4100, s.poll(client).raw[s.indexOf(Channels.RPM)]);
    }

    @Test
    public void liveSamplerDropsChannelsTheDeviceLacks() throws IOException {
        dev.channelValue[0x1C] = 3250;
        dev.channelValue[0xC5] = 125;
        dev.channelValue[0x7E] = -350 & 0xffff;
        dev.channelValue[0x8F] = 0x90;
        LiveSampler s = new LiveSampler();
        s.probe(client, null);
        assertEquals(4, s.active().size());
        LiveSampler.Sample x = s.poll(client);
        assertEquals(3250, x.raw[s.indexOf(Channels.RPM)]);
        assertEquals("12.5", Channels.byId(Channels.TPS).format(x.raw[s.indexOf(Channels.TPS)]));
        assertEquals("-3.50", Channels.byId(Channels.TRIM1).format(x.raw[s.indexOf(Channels.TRIM1)]));
        assertEquals(0x90, x.raw[s.indexOf(Channels.SYSTEM_FLAGS)]);
    }

    @Test
    public void liveSamplerReusesRememberedChannels() throws IOException {
        dev.channelValue[0x1C] = 5200;
        dev.channelValue[0xC5] = 300;
        LiveSampler s = new LiveSampler();
        s.probe(client, null, new int[]{Channels.RPM, Channels.TPS});
        assertEquals(2, s.active().size());
        assertEquals(5200, s.poll(client).raw[s.indexOf(Channels.RPM)]);
    }

    @Test
    public void liveSamplerProbesAgainWhenRememberedChannelsFail() throws IOException {
        dev.channelValue[0x1C] = 3250;
        dev.channelValue[0xC5] = 125;
        dev.channelValue[0x7E] = -350 & 0xffff;
        dev.channelValue[0x8F] = 0x90;
        int missing = -1;
        for (Channels.Def d : Channels.all()) {
            if (dev.channelSize[d.id] == 0) { missing = d.id; break; }
        }
        LiveSampler s = new LiveSampler();
        s.probe(client, null, new int[]{Channels.RPM, missing});
        assertEquals(4, s.active().size());
        assertEquals(3250, s.poll(client).raw[s.indexOf(Channels.RPM)]);
    }
}
