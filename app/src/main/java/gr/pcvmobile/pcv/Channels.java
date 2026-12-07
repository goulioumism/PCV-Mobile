package gr.pcvmobile.pcv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Live channels. Ids, names, nominal types and decimal precision come from the
 * Dynojet PC5 host library (DeviceChannelStatus.GetChannelType/GetChannelPrecision).
 * The size on the wire is the type's size (U8/S8 1, U16/S16 2, U32/S32 4), as in
 * DeviceChannelStatus.GetChannelValueSize; the captured 11-channel poll of the
 * owner's PCV adds up exactly to these sizes.
 */
public final class Channels {
    private Channels() {}

    public enum Kind { NUMBER, FLAGS }

    public static final class Def {
        public final int id;
        public final String name;
        public final String label;
        public final String unit;
        public final boolean signed;
        public final int nominalSize;
        public final int precision;
        public final Kind kind;

        Def(int id, String name, String label, String unit, boolean signed, int size, int precision, Kind kind) {
            this.id = id;
            this.name = name;
            this.label = label;
            this.unit = unit;
            this.signed = signed;
            this.nominalSize = size;
            this.precision = precision;
            this.kind = kind;
        }

        public double scale(long raw) {
            double v = raw;
            for (int i = 0; i < precision; i++) v /= 10.0;
            return v;
        }

        public String format(long raw) {
            if (kind == Kind.FLAGS) return String.format(Locale.US, "0x%08X", raw & 0xffffffffL);
            return String.format(Locale.US, "%." + precision + "f", scale(raw));
        }
    }

    public static final int RPM = 0x1C;
    public static final int TPS = 0xC5;
    public static final int AFR1 = 0xE0;
    public static final int AFR2 = 0xE3;
    public static final int TARGET_AFR1 = 0x7C;
    public static final int TARGET_AFR2 = 0x7D;
    public static final int TRIM1 = 0x7E;
    public static final int TRIM2 = 0x7F;
    public static final int AUTOTUNE_FLAGS = 0x8E;
    public static final int SYSTEM_FLAGS = 0x8F;

    private static final List<Def> ALL;

    static {
        List<Def> l = new ArrayList<>();
        l.add(new Def(RPM, "EngineRPM", "RPM", "rpm", false, 2, 0, Kind.NUMBER));
        l.add(new Def(TPS, "TPS", "Throttle", "%", false, 2, 1, Kind.NUMBER));
        l.add(new Def(AFR1, "WB2AFR0", "AFR 1", "", false, 2, 2, Kind.NUMBER));
        l.add(new Def(AFR2, "WB2AFR1", "AFR 2", "", false, 2, 2, Kind.NUMBER));
        l.add(new Def(TARGET_AFR1, "TargetAFR0", "Target AFR 1", "", false, 1, 1, Kind.NUMBER));
        l.add(new Def(TARGET_AFR2, "TargetAFR1", "Target AFR 2", "", false, 1, 1, Kind.NUMBER));
        l.add(new Def(TRIM1, "LongTermTrim0", "AT trim 1", "%", true, 2, 2, Kind.NUMBER));
        l.add(new Def(TRIM2, "LongTermTrim1", "AT trim 2", "%", true, 2, 2, Kind.NUMBER));
        l.add(new Def(0x7A, "Integrator0", "AT correction 1", "%", true, 1, 0, Kind.NUMBER));
        l.add(new Def(0x7B, "Integrator1", "AT correction 2", "%", true, 1, 0, Kind.NUMBER));
        l.add(new Def(0xC6, "TPSRateOfChange", "TPS rate", "%/s", true, 2, 2, Kind.NUMBER));
        l.add(new Def(0x1D, "Speed", "Speed", "", false, 2, 2, Kind.NUMBER));
        l.add(new Def(0x1F, "Gear", "Gear", "", false, 1, 0, Kind.NUMBER));
        l.add(new Def(0x1B, "MapPosition", "Map slot", "", false, 1, 0, Kind.NUMBER));
        l.add(new Def(0xF9, "MultiMapPosition", "Multi-map", "", false, 1, 0, Kind.NUMBER));
        l.add(new Def(0x71, "EngineTemperature", "Engine temp", "", true, 2, 1, Kind.NUMBER));
        l.add(new Def(0x78, "SystemVoltage", "System voltage (raw)", "", false, 2, 0, Kind.NUMBER));
        l.add(new Def(0x70, "EngineRunTime", "Engine run time (raw)", "", false, 4, 0, Kind.NUMBER));
        l.add(new Def(0xC3, "NumberOfErrors", "Device errors", "", false, 1, 0, Kind.NUMBER));
        l.add(new Def(AUTOTUNE_FLAGS, "AutoTuneFlags", "AutoTune flags", "", false, 4, 0, Kind.FLAGS));
        l.add(new Def(SYSTEM_FLAGS, "SystemFlags", "System flags", "", false, 4, 0, Kind.FLAGS));
        ALL = Collections.unmodifiableList(l);
    }

    public static List<Def> all() { return ALL; }

    public static Def byId(int id) {
        for (Def d : ALL) if (d.id == id) return d;
        return null;
    }

    /** Decode one value of {@code size} bytes at {@code off}. */
    public static long decode(byte[] b, int off, int size, boolean signed) {
        long v = 0;
        for (int i = size - 1; i >= 0; i--) v = (v << 8) | (b[off + i] & 0xff);
        if (signed && size < 8) {
            long sign = 1L << (size * 8 - 1);
            if ((v & sign) != 0) v -= (1L << (size * 8));
        }
        return v;
    }
}
