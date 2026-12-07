package gr.pcvmobile.map;

import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Power Commander V map file (.pvm), version 2, as written by the official software.
 *
 * <pre>
 * 0x00 u32 version (2)
 * 0x04 u32 map type word (0x98 on the owner's file)
 * 0x08 u32 offset of table list header
 * 0x0C u32 notes length (256)
 * 0x10 u32 offset of notes
 * 0x14 28 bytes: device identity + config block (kept verbatim)
 * 0x30 table list header: u32 count, u32 offset of entries
 *      entries: id u32, x-axis ptr, y-axis ptr, data ptr  (ptr = 0x80000000 | file offset)
 *      axis records (196 bytes each), then data blocks (cols*rows bytes), then notes.
 * </pre>
 * Layout verified byte-for-byte against the owner's after.pvm and against the
 * device memory captured while the official software read the same map.
 */
public final class PvmFile {
    private PvmFile() {}

    private static final long PTR = 0x80000000L;

    public static PcvMap read(byte[] f) throws IOException {
        if (f.length < 0x38) throw new IOException("File too small to be a .pvm");
        int version = HidFrame.getS32(f, 0);
        if (version != 2) throw new IOException("Unsupported .pvm version " + version);
        PcvMap m = new PcvMap();
        m.headerWord4 = HidFrame.getS32(f, 4);
        int listOff = off(f, HidFrame.getU32(f, 8), 8);
        int notesLen = HidFrame.getS32(f, 12);
        int notesOff = off(f, HidFrame.getU32(f, 16), 0);
        System.arraycopy(f, 0x14, m.headerExtra, 0, m.headerExtra.length);
        int count = HidFrame.getS32(f, listOff);
        int entries = off(f, HidFrame.getU32(f, listOff + 4), count * 16L);
        if (count <= 0 || count > 64) throw new IOException("Bad table count " + count);
        Map<Integer, PcvMap.Axis> axes = new LinkedHashMap<>();
        Map<Integer, PcvMap.DataBlock> blocks = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            int e = entries + 16 * i;
            long id = HidFrame.getU32(f, e);
            int xo = off(f, HidFrame.getU32(f, e + 4), PcvMap.AXIS_RECORD);
            int yo = off(f, HidFrame.getU32(f, e + 8), PcvMap.AXIS_RECORD);
            PcvMap.Axis x = axes.computeIfAbsent(xo, o -> new PcvMap.Axis(slice(f, o, PcvMap.AXIS_RECORD)));
            PcvMap.Axis y = axes.computeIfAbsent(yo, o -> new PcvMap.Axis(slice(f, o, PcvMap.AXIS_RECORD)));
            int size = x.count() * y.count();
            if (size == 0 || x.count() > 96 || y.count() > 96) throw new IOException("Bad table dimensions in entry " + i);
            int dOff = off(f, HidFrame.getU32(f, e + 12), size);
            PcvMap.DataBlock b = blocks.get(dOff);
            if (b == null) {
                b = new PcvMap.DataBlock(slice(f, dOff, size));
                blocks.put(dOff, b);
            } else if (b.data.length != size) {
                throw new IOException("Tables sharing data disagree on size");
            }
            m.tables.add(new PcvMap.Table(id, x, y, b));
        }
        if (notesLen > 0 && notesOff + notesLen <= f.length) {
            System.arraycopy(f, notesOff, m.notes, 0, Math.min(notesLen, PcvMap.NOTES_SIZE));
        }
        return m;
    }

    public static byte[] write(PcvMap m) {
        int count = m.tables.size();
        int listOff = 0x30;
        int entries = listOff + 8;
        int pos = entries + 16 * count;
        IdentityHashMap<PcvMap.Axis, Integer> axisOff = new IdentityHashMap<>();
        IdentityHashMap<PcvMap.DataBlock, Integer> dataOff = new IdentityHashMap<>();
        // Axes in order of first appearance (x before y), then data blocks.
        java.util.List<PcvMap.Axis> axisOrder = new java.util.ArrayList<>();
        for (PcvMap.Table t : m.tables) {
            for (PcvMap.Axis a : new PcvMap.Axis[]{t.x, t.y}) {
                if (!axisOff.containsKey(a)) {
                    axisOff.put(a, pos);
                    axisOrder.add(a);
                    pos += PcvMap.AXIS_RECORD;
                }
            }
        }
        List<PcvMap.DataBlock> blockOrder = m.blocks();
        for (PcvMap.DataBlock b : blockOrder) {
            dataOff.put(b, pos);
            pos += b.data.length;
        }
        int notesOff = pos;
        pos += PcvMap.NOTES_SIZE;

        byte[] f = new byte[pos];
        HidFrame.putU32(f, 0, 2);
        HidFrame.putU32(f, 4, m.headerWord4);
        HidFrame.putU32(f, 8, listOff);
        HidFrame.putU32(f, 12, PcvMap.NOTES_SIZE);
        HidFrame.putU32(f, 16, notesOff);
        System.arraycopy(m.headerExtra, 0, f, 0x14, m.headerExtra.length);
        HidFrame.putU32(f, listOff, count);
        HidFrame.putU32(f, listOff + 4, entries);
        for (int i = 0; i < count; i++) {
            PcvMap.Table t = m.tables.get(i);
            int e = entries + 16 * i;
            HidFrame.putU32(f, e, (int) t.id);
            HidFrame.putU32(f, e + 4, (int) (PTR | axisOff.get(t.x)));
            HidFrame.putU32(f, e + 8, (int) (PTR | axisOff.get(t.y)));
            HidFrame.putU32(f, e + 12, (int) (PTR | dataOff.get(t.block)));
        }
        for (PcvMap.Axis a : axisOrder) System.arraycopy(a.raw, 0, f, axisOff.get(a), PcvMap.AXIS_RECORD);
        for (PcvMap.DataBlock b : blockOrder) System.arraycopy(b.data, 0, f, dataOff.get(b), b.data.length);
        System.arraycopy(m.notes, 0, f, notesOff, PcvMap.NOTES_SIZE);
        return f;
    }

    private static int off(byte[] f, long ptr, long need) throws IOException {
        long o = ptr & 0x7fffffffL;
        if (o < 0 || o + need > f.length) throw new IOException(String.format("Pointer %08X outside file", ptr));
        return (int) o;
    }

    private static byte[] slice(byte[] f, int o, int n) {
        byte[] b = new byte[n];
        System.arraycopy(f, o, b, 0, n);
        return b;
    }
}
