package gr.pcvmobile.pcv;

import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The PCV feature settings the official software shows on its Accel Pump, Quick
 * Shifter, Start-Up Fuel and Map Switch pages (the *UserConfig classes in its PC5
 * driver), read and written the way that driver does.
 *
 * <p>Layouts come from the driver's serializers (DJ.Devices.PC5.Configs.*
 * DeserializeBinary/SerializeBinary). Every block starts with its size as u32.
 * <pre>
 * Feature Address Table: size | flags (bit 0 MapSwitch, 2 QuickShift, 4 AccelPump,
 *     5 StartFuel, 6 AutoTune) | MapSwitch +8 | QuickShifter +12 | RevLimiter +16
 *     | RevXtend +20 | StartFuel +24 | AccelPump +28 | AutoTune +32 (u32 addresses)
 * MapSwitch (9):     input u8 +4 | trigger state u8 +5 | filter ms u16 +6 | map position u8 +8
 * QuickShift (35):   input u8 +4 | trigger edge u8 +5 | mode u8 +6 | minimum rpm u16 +7
 *     | shift interval ms u16 +9 | kill time 1-2 … 5-6 u32 µs +11,+15,+19,+23,+27
 *     | output channel 1-4 kill u8 +31..+34
 * StartFuel (41):    mode u8 +4 | time u32 ms +5 | adjustment s8 % +9 | translations u8 +10
 *     | 10 × (temperature u16 /10, adjustment s8 %) +11
 * AccelPump (10):    mode u8 +4 | trigger s16 /10 % +5 | duration u16 revs +7 | adjustment s8 % +9
 * </pre>
 * Writing is the driver's configuration path, as for {@link AutoTuneConfig}: only
 * changed bytes of the fields listed here, then Clear errors (0x5001) and Update
 * device (0x5000), then everything is read back and compared. A block whose size
 * is not the one the driver writes is refused.
 */
public final class FeatureConfig {

    public enum Type { U8, S8, U16, S16, U32 }

    /** One editable value: offset in the block, storage, scale (stored = value × scale) and allowed range. */
    public static final class Field {
        public final String label;
        public final int offset;
        public final Type type;
        public final double scale, min, max;
        /** Choice labels by stored value, or null for a number. */
        public final String[] options;

        Field(String label, int offset, Type type, double scale, double min, double max, String... options) {
            this.label = label;
            this.offset = offset;
            this.type = type;
            this.scale = scale;
            this.min = min;
            this.max = max;
            this.options = options.length == 0 ? null : options;
        }

        int size() {
            switch (type) {
                case U8: case S8: return 1;
                case U16: case S16: return 2;
                default: return 4;
            }
        }

        public boolean signed() { return type == Type.S8 || type == Type.S16 || min < 0; }
    }

    private static final String[] SWITCHES = {"Switch input 1", "Switch input 2"};

    public enum Kind {
        ACCEL_PUMP("Accel pump", 4, 28, 10, new Field[]{
                new Field("Trigger, throttle change (%)", 5, Type.S16, 10, 0, 100),
                new Field("Duration (engine revs)", 7, Type.U16, 1, 0, 1000),
                new Field("Fuel adjustment (%)", 9, Type.S8, 1, -100, 100)}),
        QUICK_SHIFTER("Quick shifter", 2, 12, 35, new Field[]{
                new Field("Switch", 4, Type.U8, 1, 0, 1, SWITCHES),
                new Field("Switch style", 5, Type.U8, 1, 0, 1, "Normally closed", "Normally open"),
                new Field("Mode", 6, Type.U8, 1, 0, 1, "Single time", "Gear dependent"),
                new Field("Minimum RPM", 7, Type.U16, 1, 0, 20000),
                new Field("Shift interval (ms)", 9, Type.U16, 1, 0, 10000),
                new Field("Kill time 1–2 (ms)", 11, Type.U32, 1000, 0, 1000),
                new Field("Kill time 2–3 (ms)", 15, Type.U32, 1000, 0, 1000),
                new Field("Kill time 3–4 (ms)", 19, Type.U32, 1000, 0, 1000),
                new Field("Kill time 4–5 (ms)", 23, Type.U32, 1000, 0, 1000),
                new Field("Kill time 5–6 (ms)", 27, Type.U32, 1000, 0, 1000)}),
        START_FUEL("Start-up fuel", 5, 24, 41, startFuelFields()),
        MAP_SWITCH("Map switch", 0, 8, 9, new Field[]{
                new Field("Switch", 4, Type.U8, 1, 0, 1, SWITCHES)});

        public final String title;
        /** Bit in the feature flags that turns this feature on. */
        public final int flagBit;
        /** Offset of this feature's block address in the Feature Address Table. */
        public final int tableOffset;
        /** Block size the driver's serializer writes. */
        public final int size;
        public final List<Field> fields;

        Kind(String title, int flagBit, int tableOffset, int size, Field[] fields) {
            this.title = title;
            this.flagBit = flagBit;
            this.tableOffset = tableOffset;
            this.size = size;
            this.fields = Collections.unmodifiableList(Arrays.asList(fields));
        }
    }

    private static Field[] startFuelFields() {
        List<Field> f = new ArrayList<>();
        f.add(new Field("Mode", 4, Type.U8, 1, 0, 1, "Run time", "Engine temperature"));
        f.add(new Field("Run time (s)", 5, Type.U32, 1000, 0, 600));
        f.add(new Field("Add fuel (%)", 9, Type.S8, 1, -100, 100));
        f.add(new Field("Temperature points used", 10, Type.U8, 1, 0, 10));
        for (int i = 0; i < 10; i++) {
            f.add(new Field("Point " + (i + 1) + " temperature", 11 + 3 * i, Type.U16, 10, 0, 300));
            f.add(new Field("Point " + (i + 1) + " fuel (%)", 13 + 3 * i, Type.S8, 1, -100, 100));
        }
        return f.toArray(new Field[0]);
    }

    /** FRAM area that holds configuration blocks on the owner's PCV (below the notes). */
    static final long CONFIG_START = 0x6800, CONFIG_END = 0x7800;

    public final Kind kind;
    public final long featureAddr;
    public final long blockAddr;
    private final byte[] featureOrig, blockOrig;
    private final byte[] feature, block;

    private FeatureConfig(Kind kind, long featureAddr, byte[] feature, long blockAddr, byte[] block) {
        this.kind = kind;
        this.featureAddr = featureAddr;
        this.blockAddr = blockAddr;
        this.featureOrig = feature.clone();
        this.blockOrig = block.clone();
        this.feature = feature.clone();
        this.block = block.clone();
    }

    /** Parses blocks already read from the device. */
    public static FeatureConfig parse(Kind kind, long featureAddr, byte[] feature, long blockAddr, byte[] block) throws IOException {
        if (feature.length < 36) throw new IOException("Feature table too short");
        if (block.length != kind.size || HidFrame.getU32(block, 0) != kind.size) {
            throw new IOException(String.format(Locale.US, "%s settings have an unexpected size (%d, expected %d); not supported",
                    kind.title, block.length >= 4 ? HidFrame.getU32(block, 0) : block.length, kind.size));
        }
        return new FeatureConfig(kind, featureAddr, feature, blockAddr, block);
    }

    /** Reads every feature in {@link Kind} that this PCV has (address not 0). */
    public static List<FeatureConfig> readAll(PcvClient c) throws IOException {
        long featureAddr = featureTableAddr(c);
        int fsize = (int) HidFrame.getU32(c.readFram(featureAddr, 4), 0);
        if (fsize < 36 || fsize > 64) throw new IOException("Unexpected Feature Address Table size " + fsize);
        requireConfig(featureAddr, fsize, "Feature Address Table");
        byte[] feature = c.readFram(featureAddr, fsize);
        List<FeatureConfig> out = new ArrayList<>();
        for (Kind k : Kind.values()) {
            long a = HidFrame.getU32(feature, k.tableOffset) & 0x7fffffffL;
            if (a == 0) continue;
            requireConfig(a, k.size, k.title + " settings");
            if (a < featureAddr + fsize && featureAddr < a + k.size) throw new IOException(k.title + " settings overlap the feature table");
            out.add(parse(k, featureAddr, feature, a, c.readFram(a, k.size)));
        }
        return out;
    }

    static long featureTableAddr(PcvClient c) throws IOException {
        byte[] at = c.readFlash(0x5000, 16);
        long framTable = HidFrame.getU32(at, 12) & 0x7fffffffL;
        requireConfig(framTable, 8, "FRAM address table");
        long featureAddr = HidFrame.getU32(c.readFram(framTable, 8), 4) & 0x7fffffffL;
        requireConfig(featureAddr, 8, "Feature Address Table");
        return featureAddr;
    }

    private static void requireConfig(long a, int len, String what) throws IOException {
        if (a < CONFIG_START || a + len > CONFIG_END) {
            throw new IOException(String.format(Locale.US, "Unexpected %s address %06X", what, a));
        }
    }

    // ------------------------------------------------------------- values

    public boolean enabled() { return (HidFrame.getU32(feature, 4) >>> kind.flagBit & 1) != 0; }

    public void setEnabled(boolean on) {
        int v = HidFrame.getS32(feature, 4);
        v = on ? v | (1 << kind.flagBit) : v & ~(1 << kind.flagBit);
        HidFrame.putU32(feature, 4, v);
    }

    public double get(Field f) { return raw(block, f) / f.scale; }

    public void set(Field f, double v) {
        checkField(f);
        // An unchanged value is accepted even if it is outside the range offered for editing.
        if (!Double.isNaN(v) && Math.round(v * f.scale) == raw(block, f)) return;
        if (Double.isNaN(v) || v < f.min || v > f.max) {
            throw new IllegalArgumentException(String.format(Locale.US, "%s: %s must be %s to %s",
                    kind.title, f.label, num(f.min), num(f.max)));
        }
        long r = Math.round(v * f.scale);
        switch (f.type) {
            case U8: case S8: block[f.offset] = (byte) r; break;
            case U16: case S16: HidFrame.putU16(block, f.offset, (int) r); break;
            default: HidFrame.putU32(block, f.offset, (int) r);
        }
    }

    private void checkField(Field f) {
        if (!kind.fields.contains(f)) throw new IllegalArgumentException(f.label + " is not a " + kind.title + " setting");
    }

    private static long raw(byte[] b, Field f) {
        switch (f.type) {
            case U8: return b[f.offset] & 0xff;
            case S8: return b[f.offset];
            case U16: return HidFrame.getU16(b, f.offset);
            case S16: return HidFrame.getS16(b, f.offset);
            default: return HidFrame.getU32(b, f.offset);
        }
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.1f", v);
    }

    /** Values the official pages don't edit, for display only. */
    public String readOnlySummary() {
        switch (kind) {
            case MAP_SWITCH:
                return String.format(Locale.US, "Not editable here: trigger state %s, filter %d ms, map position %d.",
                        (block[5] & 0xff) == 0 ? "low" : "high", HidFrame.getU16(block, 6), block[8] & 0xff);
            case QUICK_SHIFTER:
                return String.format(Locale.US, "Not editable here: kill on output channels 1–4 = %s/%s/%s/%s. "
                                + "In Single time mode every shift uses the 1–2 kill time.",
                        yn(block[31]), yn(block[32]), yn(block[33]), yn(block[34]));
            case ACCEL_PUMP:
                return "Mode: simple (the only mode).";
            case START_FUEL:
                return "Run time mode adds the fuel until the run time passes. Engine temperature mode uses the temperature points.";
            default:
                return "";
        }
    }

    private static String yn(byte b) { return b != 0 ? "yes" : "no"; }

    public byte[] featureBytes() { return feature.clone(); }

    public byte[] blockBytes() { return block.clone(); }

    public byte[] originalFeatureBytes() { return featureOrig.clone(); }

    public byte[] originalBlockBytes() { return blockOrig.clone(); }

    public boolean changed() { return !writes().isEmpty(); }

    // ------------------------------------------------------------- write

    /** Changed byte runs as {address, data} pairs, limited to this feature's flag bit byte and its fields. */
    public List<Object[]> writes() {
        boolean[] featMask = new boolean[feature.length];
        featMask[4 + kind.flagBit / 8] = true;
        boolean[] blockMask = new boolean[block.length];
        for (Field f : kind.fields) for (int k = 0; k < f.size(); k++) blockMask[f.offset + k] = true;
        List<Object[]> out = new ArrayList<>();
        diff(out, featureAddr, featureOrig, feature, featMask);
        diff(out, blockAddr, blockOrig, block, blockMask);
        return out;
    }

    /** Writes the changed bytes, then Clear errors and Update device, then reads both blocks back and checks them. */
    public void write(PcvClient c) throws IOException {
        List<Object[]> w = writes();
        if (w.isEmpty()) return;
        // The flags word is shared by every feature: refuse if anything changed since it was read.
        if (!Arrays.equals(c.readFram(featureAddr, feature.length), featureOrig)
                || !Arrays.equals(c.readFram(blockAddr, block.length), blockOrig)) {
            throw new IOException("The PCV's feature settings changed since they were read. Open Features again and retry.");
        }
        c.clearWriteWindows();
        for (Object[] x : w) c.allowWrite((Long) x[0], ((byte[]) x[1]).length);
        try {
            for (Object[] x : w) c.writeFram((Long) x[0], (byte[]) x[1]);
            c.clearErrors();
            c.updateDevice();
        } finally {
            c.clearWriteWindows();
        }
        byte[] f = c.readFram(featureAddr, feature.length);
        byte[] b = c.readFram(blockAddr, block.length);
        if (!Arrays.equals(f, feature) || !Arrays.equals(b, block)) {
            throw new IOException("Verify failed: the PCV's " + kind.title + " settings differ from what was written. Read them again before riding.");
        }
    }

    private static void diff(List<Object[]> out, long base, byte[] was, byte[] now, boolean[] mask) {
        int k = 0;
        while (k < now.length) {
            if (!mask[k] || was[k] == now[k]) { k++; continue; }
            int start = k;
            while (k < now.length && mask[k] && was[k] != now[k]) k++;
            out.add(new Object[]{base + start, Arrays.copyOfRange(now, start, k)});
        }
    }
}
