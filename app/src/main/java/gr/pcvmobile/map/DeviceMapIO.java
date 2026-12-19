package gr.pcvmobile.map;

import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads and writes the map on a connected PCV using the same discovery path the
 * official software was observed to use:
 * <ol>
 * <li>flash 0x5000: default address table (u32 size, table list ptr, ?, FRAM address table ptr, RW flash ptr, RO flash ptr)</li>
 * <li>table list (FRAM): u32 count, u32 entries ptr; entries = id, x ptr, y ptr, data ptr</li>
 * <li>axis records (196 bytes) and data blocks (cols*rows bytes) in FRAM</li>
 * <li>notes: 256 bytes at FRAM 0x7800</li>
 * </ol>
 * Nothing is hard-coded except the address table location and the notes address,
 * both of which come straight from the capture / host library.
 */
public final class DeviceMapIO {
    private DeviceMapIO() {}

    public static final long ADDRESS_TABLE_FLASH = 0x5000;
    public static final long NOTES_FRAM = 0x7800;

    public interface Progress {
        void step(String what, int done, int total);
    }

    /** What the device's directory looks like: entries plus where each table's data lives. */
    public static final class Layout {
        public final List<long[]> entries = new ArrayList<>(); // id, x, y, data (device pointers)
        public final Map<Long, PcvMap.Axis> axes = new LinkedHashMap<>();
        public long tableList;
        public long framAddressTable;
        public long roFlashTable;
    }

    public static Layout readLayout(PcvClient c) throws IOException {
        Layout l = new Layout();
        byte[] at = c.readFlash(ADDRESS_TABLE_FLASH, 24);
        long size = HidFrame.getU32(at, 0);
        if (size < 0x10 || size > 0x40) throw new IOException(String.format(Locale.US, "Unexpected address table size %d", size));
        l.tableList = HidFrame.getU32(at, 4);
        l.framAddressTable = HidFrame.getU32(at, 12);
        l.roFlashTable = HidFrame.getU32(at, 20);
        requireFram(l.tableList, "table list");
        byte[] hdr = c.readFram(l.tableList, 8);
        int count = HidFrame.getS32(hdr, 0);
        long entriesPtr = HidFrame.getU32(hdr, 4);
        if (count <= 0 || count > 64) throw new IOException("Unexpected table count " + count);
        requireFram(entriesPtr, "table entries");
        byte[] ent = c.readFram(entriesPtr, 16 * count);
        for (int i = 0; i < count; i++) {
            long[] e = new long[4];
            for (int k = 0; k < 4; k++) e[k] = HidFrame.getU32(ent, 16 * i + 4 * k);
            requireFram(e[1], "x axis");
            requireFram(e[2], "y axis");
            requireFram(e[3], "table data");
            l.entries.add(e);
            for (int k = 1; k <= 2; k++) {
                if (!l.axes.containsKey(e[k])) l.axes.put(e[k], new PcvMap.Axis(c.readFram(e[k], PcvMap.AXIS_RECORD)));
            }
        }
        return l;
    }

    public static PcvMap read(PcvClient c, Progress p) throws IOException {
        if (p != null) p.step("Reading table directory", 0, 1);
        Layout l = readLayout(c);
        PcvMap m = new PcvMap();
        Map<Long, PcvMap.DataBlock> blocks = new LinkedHashMap<>();
        int i = 0;
        for (long[] e : l.entries) {
            PcvMap.Axis x = l.axes.get(e[1]);
            PcvMap.Axis y = l.axes.get(e[2]);
            int size = x.count() * y.count();
            if (size <= 0 || x.count() > 96 || y.count() > 96) throw new IOException("Bad table dimensions");
            PcvMap.DataBlock b = blocks.get(e[3]);
            if (b == null) {
                if (p != null) p.step(String.format(Locale.US, "Reading table %08X", e[0]), i, l.entries.size());
                b = new PcvMap.DataBlock(c.readFram(e[3], size));
                blocks.put(e[3], b);
            }
            m.tables.add(new PcvMap.Table(e[0], x, y, b));
            i++;
        }
        if (p != null) p.step("Reading notes", l.entries.size(), l.entries.size());
        m.notes = c.readFram(NOTES_FRAM, PcvMap.NOTES_SIZE);
        readHeaderExtras(c, l, m);
        return m;
    }

    /** Best-effort fill of the .pvm header fields that come from the device. */
    private static void readHeaderExtras(PcvClient c, Layout l, PcvMap m) {
        try {
            byte[] ro = c.readFlash(l.roFlashTable, 8);
            long first = HidFrame.getU32(ro, 4);
            byte[] id = c.readFlash(first + 4, 11);
            System.arraycopy(id, 0, m.headerExtra, 0, 11);
        } catch (Exception ignored) {
        }
        try {
            byte[] ft = c.readFram(l.framAddressTable, 4 + 8 * 4);
            long cfg = HidFrame.getU32(ft, 4 + 7 * 4);
            if (cfg != 0) {
                byte[] blk = c.readFram(cfg, 15);
                System.arraycopy(blk, 0, m.headerExtra, 11, 15);
            }
        } catch (Exception ignored) {
        }
        m.headerExtra[26] = 0x4b; // constant observed in the owner's file; meaning unknown
        m.headerExtra[27] = 0;
        try {
            byte[] t = c.readFlash(0x20000, 22);
            int w = HidFrame.getU16(t, 20);
            if (w != 0 && w != 0xffff) m.headerWord4 = w;
        } catch (Exception ignored) {
        }
    }

    /** Result of comparing a map with the device before writing. */
    public static final class Plan {
        public final List<long[]> writes = new ArrayList<>(); // device addr, length
        public final List<byte[]> data = new ArrayList<>();
        public final List<String> description = new ArrayList<>();
        public int changedBytes;
    }

    /**
     * Works out which device data blocks differ from {@code map}. Refuses if the
     * map's table ids or axes do not match the device exactly: only table values
     * are ever written, never the directory or the axes.
     */
    public static Plan plan(PcvClient c, PcvMap map, Progress p) throws IOException {
        Layout l = readLayout(c);
        if (l.entries.size() != map.tables.size()) {
            throw new IOException("Map has " + map.tables.size() + " tables but the PCV has " + l.entries.size() + ". Refusing to write.");
        }
        IdentityHashMap<PcvMap.DataBlock, Long> blockAddr = new IdentityHashMap<>();
        Map<Long, PcvMap.DataBlock> addrBlock = new LinkedHashMap<>();
        for (int i = 0; i < l.entries.size(); i++) {
            long[] e = l.entries.get(i);
            PcvMap.Table t = map.tables.get(i);
            if (e[0] != t.id) throw new IOException(String.format(Locale.US, "Table %d id %08X does not match PCV %08X. Refusing to write.", i, t.id, e[0]));
            if (!l.axes.get(e[1]).sameAs(t.x) || !l.axes.get(e[2]).sameAs(t.y)) {
                throw new IOException(t.name() + ": axes differ from the PCV. Changing axes is not supported. Refusing to write.");
            }
            Long prev = blockAddr.get(t.block);
            if (prev != null && prev != e[3]) throw new IOException("Map shares data that the PCV keeps separate. Refusing to write.");
            PcvMap.DataBlock other = addrBlock.get(e[3]);
            if (other != null && other != t.block && !java.util.Arrays.equals(other.data, t.block.data)) {
                throw new IOException(t.name() + " differs from a table that shares the same memory on the PCV (e.g. the four cylinder fuel tables). Make them identical first.");
            }
            blockAddr.put(t.block, e[3]);
            addrBlock.putIfAbsent(e[3], t.block);
        }
        Plan plan = new Plan();
        int i = 0;
        for (Map.Entry<Long, PcvMap.DataBlock> en : addrBlock.entrySet()) {
            long addr = en.getKey();
            byte[] want = en.getValue().data;
            if (p != null) p.step("Comparing with PCV", i++, addrBlock.size());
            byte[] have = c.readFram(addr, want.length);
            List<PcvMap.Table> users = map.tablesUsing(en.getValue());
            String name = users.isEmpty() ? String.format(Locale.US, "%06X", addr) : users.get(0).name() + (users.size() > 1 ? " (+" + (users.size() - 1) + " sharing)" : "");
            int diff = 0;
            int k = 0;
            while (k < want.length) {
                if (want[k] == have[k]) { k++; continue; }
                int start = k;
                int last = k;
                // merge differences separated by short equal runs into one write
                while (k < want.length && k - last <= 8) {
                    if (want[k] != have[k]) { last = k; diff++; }
                    k++;
                }
                int len = last - start + 1;
                byte[] chunk = new byte[len];
                System.arraycopy(want, start, chunk, 0, len);
                plan.writes.add(new long[]{(addr & 0x7fffffffL) + start, len});
                plan.data.add(chunk);
                k = last + 1;
            }
            if (diff > 0) plan.description.add(name + ": " + diff + " cells");
            plan.changedBytes += diff;
            c.allowWrite(addr, want.length);
        }
        return plan;
    }

    /**
     * Executes a plan the way the official software sends a map: enter edit mode,
     * write the changed bytes, read them back and compare while still in edit mode
     * (as the restore path does: WriteMemory, ReadDataFile, then ExitEditMode), and
     * exit edit mode last. After 0x5003 the PCV stores the map and does not answer
     * for a while; MapWriter.Write sends nothing more after it, and neither does this.
     */
    /**
     * @return true if the PCV answered "leave edit mode"; false if the write was verified but the PCV
     *         did not answer that last command (it is busy storing the map, which is normal)
     */
    public static boolean execute(PcvClient c, PcvMap map, Plan plan, Progress p) throws IOException {
        int total = plan.writes.size();
        if (p != null) p.step("Entering edit mode", 0, total);
        c.enterEditMode();
        IOException failure = null;
        boolean answered = false;
        try {
            for (int i = 0; i < total; i++) {
                long[] w = plan.writes.get(i);
                if (p != null) p.step(String.format(Locale.US, "Writing %d bytes at %06X", w[1], w[0]), i, total);
                c.writeFram(w[0], plan.data.get(i));
            }
            for (int i = 0; i < total; i++) {
                long[] w = plan.writes.get(i);
                if (p != null) p.step("Verifying", i, total);
                byte[] back = c.readFram(w[0], (int) w[1]);
                if (!java.util.Arrays.equals(back, plan.data.get(i))) {
                    throw new IOException(String.format(Locale.US, "Verify failed at %06X. Re-read the map and check before riding.", w[0]));
                }
            }
        } catch (IOException e) {
            failure = e;
        } finally {
            if (p != null) p.step("Leaving edit mode (the PCV stores the map)", total, total);
            try {
                answered = c.exitEditMode();
            } catch (IOException e) {
                if (failure == null) failure = e;
            }
            c.clearWriteWindows();
        }
        if (failure != null) throw failure;
        return answered;
    }

    private static void requireFram(long ptr, String what) throws IOException {
        long a = ptr & 0x7fffffffL;
        if ((ptr & 0x80000000L) == 0 || a >= 0x8000) {
            throw new IOException(String.format(Locale.US, "Unexpected %s pointer %08X", what, ptr));
        }
    }
}
