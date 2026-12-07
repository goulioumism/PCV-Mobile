package gr.pcvmobile;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import gr.pcvmobile.proto.HidFrame;

import java.util.List;

import org.junit.Test;

/** Framing checked against reports captured from the official software and a real PCV (fw 0.1.8.5). */
public class HidFrameTest {

    private static byte[] report(String hex) {
        byte[] b = HidFrame.unhex(hex);
        byte[] r = new byte[64];
        System.arraycopy(b, 0, r, 0, b.length);
        return r;
    }

    @Test
    public void encodesBootInfoRequestLikeTheOfficialSoftware() {
        List<byte[]> r = HidFrame.encode(0x00822ae6, 0xEA, new byte[0]);
        assertEquals(1, r.size());
        assertArrayEquals(report("e6 2a 82 00 ea 00 04 00"), r.get(0));
    }

    @Test
    public void encodesFramReadLikeTheOfficialSoftware() {
        byte[] p = HidFrame.unhex("00 68 00 00 44 00");
        List<byte[]> r = HidFrame.encode(0x05501524, 0x03, p);
        assertArrayEquals(report("24 15 50 05 03 00 0a 00 00 68 00 00 44 00"), r.get(0));
    }

    @Test
    public void encodesLongPayloadAcrossContinuationReports() {
        byte[] p = new byte[130];
        for (int i = 0; i < p.length; i++) p[i] = (byte) i;
        List<byte[]> r = HidFrame.encode(0x11223344, 0x04, p);
        assertEquals(3, r.size()); // 56 + 60 + 14
        assertEquals(134, HidFrame.getU16(r.get(0), 6));
        assertEquals(56, r.get(1)[4]);
        assertEquals(116, r.get(2)[4]);
        HidFrame.Assembler a = new HidFrame.Assembler();
        assertNull(a.feed(r.get(0), 64, 0));
        assertNull(a.feed(r.get(1), 64, 0));
        HidFrame.Message m = a.feed(r.get(2), 64, 0);
        assertNotNull(m);
        assertArrayEquals(p, m.payload);
    }

    @Test
    public void assemblesCapturedTwoReportFramReply() {
        HidFrame.Assembler a = new HidFrame.Assembler();
        byte[] first = report("24 15 50 05 03 00 49 00 00 44 00 00 00 44 68 00 00 3c 69 00 00 70 69 00 00 00 00 00 00 cf 69 00 00 01 6a 00 00 33 6a 00 00 3c 6a 00 00 00 00 00 00 00 00 00 00 00 00 00 00 4b 6a 00 00 62 6a 00");
        byte[] second = report("24 15 50 05 00 4b 6d 00 00 00 00 00 00 75 6d 00 00 3c 69 00 00 70 69 00 00 00 00 00 00 cf 69 00 00 01 6a 00 00 33 6a 00 00 3c 6a 00 00 00 00 00 00 00 00 00 00 00 00 00 00 4b 6a 00 00 62 6a 00");
        // unsolicited CAN traffic interleaved on another route must not disturb assembly
        byte[] can = report("15 b4 3f 25 02 21 1a 00 03 0a 11 00 4c 7e 00 00 03 0a 11 00 4c 7f 00 00 03 0a 11 00 4c c5");
        assertNull(a.feed(first, 64, 0));
        HidFrame.Message c = a.feed(can, 64, 0);
        assertNotNull(c);
        assertEquals(0x2102, c.command);
        HidFrame.Message m = a.feed(second, 64, 0);
        assertNotNull(m);
        assertEquals(0x03, m.command);
        assertEquals(0x05501524, m.route);
        assertEquals(1 + 0x44, m.payload.length);
        assertEquals(0, m.payload[0]);
        assertEquals(0x44, HidFrame.getS32(m.payload, 1));
        assertEquals(0x6d75, HidFrame.getS32(m.payload, 1 + 0x40));
    }

    @Test
    public void capturedFirmwareReplyFromEarlierAppTest() {
        // v0.2 hardware test: "26 4C 1F 2F EB 00 0C 00 05 08 01 00 00 00 ..." -> 8 payload bytes
        HidFrame.Message m = new HidFrame.Assembler().feed(report("26 4c 1f 2f eb 00 0c 00 05 08 01 00 00 00 00 00"), 64, 0);
        assertNotNull(m);
        assertEquals(8, m.payload.length);
        assertEquals("0.1.8.5", m.payload[3] + "." + m.payload[2] + "." + m.payload[1] + "." + m.payload[0]);
    }
}
