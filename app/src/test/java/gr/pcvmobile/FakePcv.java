package gr.pcvmobile;

import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.Cmd;
import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Simulated PCV that answers the commands the app uses, with a memory layout
 * shaped like the owner's device (address table at flash 0x5000, table list at
 * FRAM 0x6000, four fuel tables sharing data at FRAM 0x0000, notes at 0x7800).
 */
final class FakePcv implements PcvClient.Link {
    final byte[] fram = new byte[0x8000];
    final byte[] flash = new byte[0x30000];
    final List<String> commands = new ArrayList<>();
    int writes;
    boolean editMode;
    /** Like the real PCV (log of 2026-12-08): after 0x5003 it stores the map and answers nothing for a while. */
    boolean quietAfterExit;
    boolean quiet;
    /** Stores the map without answering 0x5003 at all (seen on the owner's PCV: map saved, app showed an error). */
    boolean silentExit;
    private final HidFrame.Assembler asm = new HidFrame.Assembler();
    PcvClient client;
    /** Channel sizes reported by this fake device (id -> size); 0 = not reported. */
    final int[] channelSize = new int[256];
    final long[] channelValue = new long[256];

    FakePcv() {
        // default address table
        put32(flash, 0x5000, 0x14);
        put32(flash, 0x5004, 0x80006000);
        put32(flash, 0x5008, 0x00010000);
        put32(flash, 0x500C, 0x80006800);
        put32(flash, 0x5010, 0x00008000);
        put32(flash, 0x5014, 0x00007000);
        // RO flash table -> identity block
        put32(flash, 0x7000, 0x0c);
        put32(flash, 0x7004, 0x7014);
        byte[] ident = HidFrame.unhex("19 00 00 00 04 04 06 00 01 02 03 01 01 01 01 51 fe af 00 7f 00");
        System.arraycopy(ident, 0, flash, 0x7014, ident.length);
        flash[0x20014] = (byte) 0x98;
        // FRAM address table: entry 0 -> Feature Address Table, entry 7 -> config block
        put32(fram, 0x6800, 0x44);
        put32(fram, 0x6800 + 4, 0x6844);
        put32(fram, 0x6800 + 4 + 7 * 4, 0x6a3c);
        // Feature Address Table and AutoTune settings exactly as the official software wrote them in the capture
        byte[] feat = HidFrame.unhex("2c 00 00 00 70 00 00 00 70 68 00 00 79 68 00 00 9c 68 00 00 ae 68 00 00 db 68 00 00 04 69 00 00 0e 69 00 00 00 00 00 00 00 00 00 00");
        System.arraycopy(feat, 0, fram, 0x6844, feat.length);
        byte[] at = HidFrame.unhex("2e 00 00 00 01 00 00 00 14 14 c0 27 09 00 00 00 0a fb 96 6e a0 73 00 00 00 00 00 00 01 10 02 19 01 10 02 19 00 00 00 00 00 00 00 01 fa 00");
        System.arraycopy(at, 0, fram, 0x690E, at.length);
        // Map switch, quick shifter and rev limiter blocks as read in the capture
        byte[] ms = HidFrame.unhex("09 00 00 00 00 01 fa 00 02");
        System.arraycopy(ms, 0, fram, 0x6870, ms.length);
        byte[] qs = HidFrame.unhex("23 00 00 00 01 01 01 b8 0b fa 00 08 4c 01 00 f8 24 01 00 70 11 01 00 e8 fd 00 00 e8 fd 00 00 01 01 01 01");
        System.arraycopy(qs, 0, fram, 0x6879, qs.length);
        byte[] rl = HidFrame.unhex("12 00 00 00 50 2d 01 01 01 01 00 00 64 00 c8 00 00 00");
        System.arraycopy(rl, 0, fram, 0x689C, rl.length);
        // Start fuel and accel pump were not read in the capture: made up in the driver's layout
        byte[] sf = new byte[41];
        put32(sf, 0, 41);
        put32(sf, 5, 10000);        // 10 s
        sf[9] = 5;                  // +5 %
        sf[10] = 2;
        put16(sf, 11, 200);         // 20.0°
        sf[13] = 15;
        put16(sf, 14, 800);         // 80.0°
        sf[16] = 0;
        System.arraycopy(sf, 0, fram, 0x68DB, sf.length);
        byte[] ap = HidFrame.unhex("0a 00 00 00 00 64 00 05 00 0a"); // 10.0 %, 5 revs, +10 %
        System.arraycopy(ap, 0, fram, 0x6904, ap.length);
        byte[] cfg = HidFrame.unhex("0f 00 00 00 01 be 05 00 c8 00 0f 00 c8 00 00");
        System.arraycopy(cfg, 0, fram, 0x6a3c, cfg.length);
        // axes
        fram[0x6078] = 10;
        fram[0x6079] = (byte) 0xC5;
        int[] tps = {0, 20, 50, 100, 150, 200, 400, 600, 800, 1000};
        for (int i = 0; i < 10; i++) put16(fram, 0x607C + 2 * i, tps[i]);
        fram[0x6090] = 51;
        fram[0x6091] = 0x1C;
        for (int i = 0; i < 51; i++) put16(fram, 0x6094 + 2 * i, 500 + 250 * i);
        // table list
        put32(fram, 0x6000, 7);
        put32(fram, 0x6004, 0x80006008);
        long[][] t = {
                {0xd03f40c1L, 0x80000000L}, {0xd13f40c1L, 0x80000000L}, {0xd23f40c1L, 0x80000000L}, {0xd33f40c1L, 0x80000000L},
                {0x7c3f4ac1L, 0x800001feL}, {0x7a3f4bc1L, 0x800003fcL}, {0x7e3f4cc1L, 0x800005faL}};
        for (int i = 0; i < t.length; i++) {
            int e = 0x6008 + 16 * i;
            put32(fram, e, (int) t[i][0]);
            put32(fram, e + 4, 0x80006078);
            put32(fram, e + 8, 0x80006090);
            put32(fram, e + 12, (int) t[i][1]);
        }
        for (int i = 0; i < 510; i++) {
            fram[i] = (byte) (100 + (i % 7) - 3);          // fuel
            fram[0x1fe + i] = (byte) (i % 10 < 2 ? 0 : 135); // target AFR 13.5
        }
        byte[] notes = "Test map\r\n".getBytes();
        System.arraycopy(notes, 0, fram, 0x7800, notes.length);
        channelSize[0x1C] = 2;
        channelSize[0xC5] = 2;
        channelSize[0x7E] = 2;
        channelSize[0x8F] = 4;
    }

    @Override
    public void send(byte[] report) throws IOException {
        HidFrame.Message m = asm.feed(report, report.length, 0);
        if (m == null) return;
        if (quiet) throw new AssertionError("PCV contacted right after leaving edit mode: " + Integer.toHexString(m.command));
        commands.add(Integer.toHexString(m.command));
        byte[] reply = handle(m);
        if (reply == null) return; // no answer
        // Reply travels through the real framing code, one 64-byte report at a time.
        HidFrame.Assembler a = new HidFrame.Assembler();
        HidFrame.Message done = null;
        for (byte[] r : HidFrame.encode(m.route, m.command, reply)) done = a.feed(r, 64, 0);
        if (done == null) throw new AssertionError("reply did not assemble");
        client.onMessage(done);
    }

    private byte[] handle(HidFrame.Message m) {
        byte[] p = m.payload;
        switch (m.command) {
            case Cmd.READ_FRAM:
            case Cmd.READ_FLASH: {
                byte[] mem = m.command == Cmd.READ_FRAM ? fram : flash;
                int a = HidFrame.getS32(p, 0), n = HidFrame.getU16(p, 4);
                byte[] r = new byte[n + 1];
                System.arraycopy(mem, a, r, 1, n);
                return r;
            }
            case Cmd.WRITE_FRAM: {
                int a = HidFrame.getS32(p, 0), n = HidFrame.getU16(p, 4);
                if (p.length != n + 6) throw new AssertionError("bad write length");
                if (n + 6 > HidFrame.FIRST_PAYLOAD) throw new AssertionError("write does not fit one report");
                if (a < 0x6000 && !editMode) throw new AssertionError("map data written outside edit mode");
                if (a >= 0x6800 && editMode) throw new AssertionError("configuration written in map edit mode");
                System.arraycopy(p, 6, fram, a, n);
                writes++;
                return new byte[4];
            }
            case Cmd.ENTER_EDIT_MODE:
                editMode = true;
                return new byte[1];
            case Cmd.EXIT_EDIT_MODE:
                editMode = false;
                if (quietAfterExit || silentExit) quiet = true;
                return silentExit ? null : new byte[1];
            case Cmd.CLEAR_ERRORS:
            case Cmd.UPDATE_DEVICE:
                return new byte[4];
            case Cmd.FIRMWARE_INFO:
                return HidFrame.unhex("05 08 01 00 00 00 00 00");
            case Cmd.CHANNEL_STATUS: {
                // values only, no status byte; channels this device lacks add nothing
                int total = 0;
                for (byte id : p) total += channelSize[id & 0xff];
                byte[] r = new byte[total];
                int o = 0;
                for (byte id : p) {
                    int s = channelSize[id & 0xff];
                    long v = channelValue[id & 0xff];
                    for (int k = 0; k < s; k++) r[o + k] = (byte) (v >>> (8 * k));
                    o += s;
                }
                return r;
            }
            default:
                throw new AssertionError("Unexpected command " + Integer.toHexString(m.command));
        }
    }

    static void put16(byte[] b, int o, int v) { HidFrame.putU16(b, o, v); }

    static void put32(byte[] b, int o, int v) { HidFrame.putU32(b, o, v); }

    @SuppressWarnings("unused")
    static int cells(PcvMap.Table t) { return t.cells(); }
}
