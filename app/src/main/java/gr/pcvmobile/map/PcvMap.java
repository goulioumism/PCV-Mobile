package gr.pcvmobile.map;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * In-memory PCV map. Mirrors the device's table directory:
 * each table entry = id u32, x-axis pointer, y-axis pointer, data pointer.
 * Several entries may share an axis or a data block (on the owner's PCV the four
 * cylinder fuel tables share one data block), so axes and data blocks are shared
 * objects here as well.
 */
public final class PcvMap {

    /** Size of an axis record as stored by the device and the .pvm file: count, channel, 2 bytes, 96 x u16. */
    public static final int AXIS_RECORD = 196;
    public static final int NOTES_SIZE = 256;

    public static final class Axis {
        /** The raw 196-byte record, kept verbatim so files round-trip exactly. */
        public final byte[] raw;

        public Axis(byte[] raw) {
            if (raw.length != AXIS_RECORD) throw new IllegalArgumentException("axis record must be " + AXIS_RECORD + " bytes");
            this.raw = raw;
        }

        public int count() { return raw[0] & 0xff; }

        public int channel() { return raw[1] & 0xff; }

        public int value(int i) { return (raw[4 + 2 * i] & 0xff) | (raw[5 + 2 * i] & 0xff) << 8; }

        /** Compares the meaningful part (count, channel, values) only. */
        public boolean sameAs(Axis o) {
            if (count() != o.count() || channel() != o.channel()) return false;
            for (int i = 0; i < count(); i++) if (value(i) != o.value(i)) return false;
            return true;
        }

        public String label(int i) {
            int v = value(i);
            if (channel() == 0xC5) return (v % 10 == 0) ? String.valueOf(v / 10) : String.format(Locale.US, "%.1f", v / 10.0);
            return String.valueOf(v);
        }

        public String name() {
            switch (channel()) {
                case 0xC5: return "TPS %";
                case 0x1C: return "RPM";
                default: return String.format(Locale.US, "ch %02X", channel());
            }
        }
    }

    public static final class DataBlock {
        public byte[] data;

        public DataBlock(byte[] data) { this.data = data; }
    }

    public enum Kind { FUEL, IGNITION, TARGET_AFR, TRIM, OTHER }

    public static final class Table {
        public final long id;
        public final Axis x;
        public final Axis y;
        public DataBlock block;

        public Table(long id, Axis x, Axis y, DataBlock block) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.block = block;
        }

        public int channel() { return (int) ((id >>> 24) & 0xff); }

        public int cols() { return x.count(); }

        public int rows() { return y.count(); }

        public int cells() { return cols() * rows(); }

        public Kind kind() {
            int c = channel();
            if (c >= 0xD0 && c <= 0xD3) return Kind.FUEL;
            if (c >= 0xD4 && c <= 0xD7) return Kind.IGNITION;
            if (c == 0x7C || c == 0x7D) return Kind.TARGET_AFR;
            if (c == 0x7A || c == 0x7B || c == 0x7E || c == 0x7F) return Kind.TRIM;
            return Kind.OTHER;
        }

        public String name() {
            int c = channel();
            switch (kind()) {
                case FUEL: return "Fuel cyl " + (c - 0xD0 + 1);
                case IGNITION: return "Ignition cyl " + (c - 0xD4 + 1);
                case TARGET_AFR: return "Target AFR " + (c - 0x7C + 1);
                case TRIM:
                    if (c == 0x7E || c == 0x7F) return "AutoTune trim " + (c - 0x7E + 1);
                    return "AutoTune correction " + (c - 0x7A + 1);
                default: return String.format(Locale.US, "Table %08X", id);
            }
        }

        /** Raw stored byte for (row, col). Rows follow the y axis (RPM), columns the x axis (TPS). */
        public int raw(int row, int col) { return block.data[row * cols() + col] & 0xff; }

        public void setRaw(int row, int col, int v) { block.data[row * cols() + col] = (byte) v; }

        /** Display value of a stored byte. */
        public double toValue(int raw) {
            switch (kind()) {
                case FUEL: return raw - 100;
                case TARGET_AFR: return raw / 10.0;
                // Ignition: whole degrees of advance (+) or retard (-), signed byte (0xFF = -1).
                case TRIM: case IGNITION: return (byte) raw;
                default: return raw;
            }
        }

        /** Stored byte for a display value, clamped to the encodable range. */
        public int toRaw(double v) {
            long r;
            switch (kind()) {
                case FUEL: r = Math.round(v + 100); break;
                case TARGET_AFR: r = Math.round(v * 10); break;
                case TRIM: case IGNITION:
                    r = Math.round(v);
                    r = Math.max(-128, Math.min(127, r));
                    return (int) (r & 0xff);
                default: r = Math.round(v);
            }
            return (int) Math.max(0, Math.min(255, r));
        }

        public double value(int row, int col) { return toValue(raw(row, col)); }

        public void setValue(int row, int col, double v) { setRaw(row, col, toRaw(v)); }

        public double minValue() { return kind() == Kind.FUEL ? -100 : kind() == Kind.TRIM || kind() == Kind.IGNITION ? -128 : 0; }

        public double maxValue() { return kind() == Kind.FUEL ? 155 : kind() == Kind.TARGET_AFR ? 25.5 : kind() == Kind.TRIM || kind() == Kind.IGNITION ? 127 : 255; }

        public double step() { return kind() == Kind.TARGET_AFR ? 0.1 : 1; }

        public String format(double v) {
            if (kind() == Kind.TARGET_AFR) return v == 0 ? "-" : String.format(Locale.US, "%.1f", v);
            return String.valueOf((long) Math.rint(v));
        }

        public String unit() {
            switch (kind()) {
                case FUEL: case TRIM: return "%";
                case TARGET_AFR: return "AFR";
                case IGNITION: return "° timing";
                default: return "raw";
            }
        }
    }

    public final List<Table> tables = new ArrayList<>();
    public byte[] notes = new byte[NOTES_SIZE];

    /** .pvm header word at offset 4; matches the u16 at flash 0x20014 on the owner's PCV (0x98). */
    public int headerWord4 = 0x98;
    /** .pvm bytes 0x14..0x30: device identity (flash RO block) + config block; kept verbatim. */
    public byte[] headerExtra = new byte[0x1C];

    public String sourceName = "";

    public List<DataBlock> blocks() {
        Set<DataBlock> s = new LinkedHashSet<>();
        for (Table t : tables) s.add(t.block);
        return new ArrayList<>(s);
    }

    public List<Table> tablesUsing(DataBlock b) {
        List<Table> l = new ArrayList<>();
        for (Table t : tables) if (t.block == b) l.add(t);
        return l;
    }

    public Table find(int channel) {
        for (Table t : tables) if (t.channel() == channel) return t;
        return null;
    }

    public String notesText() {
        int n = 0;
        while (n < notes.length && notes[n] != 0) n++;
        return new String(notes, 0, n, StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
    }

    public void setNotesText(String s) {
        byte[] b = s.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.ISO_8859_1);
        Arrays.fill(notes, (byte) 0);
        System.arraycopy(b, 0, notes, 0, Math.min(b.length, NOTES_SIZE - 1));
    }

    /** Deep copy (data blocks and axes duplicated, sharing preserved). */
    public PcvMap copy() {
        PcvMap m = new PcvMap();
        java.util.IdentityHashMap<Object, Object> seen = new java.util.IdentityHashMap<>();
        for (Table t : tables) {
            Axis x = (Axis) seen.computeIfAbsent(t.x, k -> new Axis(t.x.raw.clone()));
            Axis y = (Axis) seen.computeIfAbsent(t.y, k -> new Axis(t.y.raw.clone()));
            DataBlock d = (DataBlock) seen.computeIfAbsent(t.block, k -> new DataBlock(t.block.data.clone()));
            m.tables.add(new Table(t.id, x, y, d));
        }
        m.notes = notes.clone();
        m.headerWord4 = headerWord4;
        m.headerExtra = headerExtra.clone();
        m.sourceName = sourceName;
        return m;
    }
}
