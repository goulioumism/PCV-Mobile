package gr.pcvmobile.pcv;

import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The AutoTune settings shown on the official software's AutoTune page
 * (AutoTuneUserConfig), read and written the way its PC5 driver does.
 *
 * <pre>
 * flash 0x5000 default address table, +12: FRAM address table pointer (0x80006800)
 * FRAM address table +4: Feature Address Table address
 * Feature Address Table (44 bytes): size u32 | feature flags u32 (bit 6 = AutoTune on)
 *     | MapSwitch | QuickShifter | RevLimiter | RevXtend | StartFuel | AccelPump
 *     | AutoTune (+32) | LaunchControl | SpeedLimiter   (u32 addresses)
 * AutoTune block (46 bytes): size u32 | flags u32 (bit 0 require run time, bit 1 require
 *     temperature, bit 2 require hardware switch, bit 3 TPS filter, bit 4 sensor check,
 *     bit 5 interpolation) | closed-loop rate u8 | min closed-loop rate u8
 *     | engine run time u32 ms (+10) | engine temperature s16 /10 (+14)
 *     | max enrichment s8 % (+16) | max enleanment u8 stored as -% (+17)
 *     | max/min target AFR /10 (+18,+19) | max/min sample AFR /10 (+20,+21)
 *     | TPS filter (+22, 6) | enrichment / enleanment aggressiveness (+28, +32)
 *     | sensor check (+36, 6) | hardware switch (+42, 4)
 * </pre>
 *
 * Writing follows the driver's configuration path: only the changed bytes are
 * written, then Clear errors (0x5001) and Update device (0x5000). The owner's
 * capture shows exactly this sequence for these two blocks (FRAM 0x6844, 0x690E).
 * Only the fields this class edits can be written.
 */
public final class AutoTuneConfig {
    public static final int FEATURE_AUTOTUNE_BIT = 6;
    public static final int FLAG_REQUIRE_RUN_TIME = 0;
    public static final int FLAG_REQUIRE_TEMPERATURE = 1;

    /** FRAM area that holds configuration blocks on the owner's PCV (below the notes). */
    static final long CONFIG_START = 0x6800, CONFIG_END = 0x7800;
    /** Bytes of the AutoTune block this class may change: flags .. max enleanment. */
    static final int EDIT_FROM = 4, EDIT_TO = 18;

    public final long featureAddr;
    public final long autoTuneAddr;
    private final byte[] featureOrig, blockOrig;
    private final byte[] feature, block;

    AutoTuneConfig(long featureAddr, byte[] feature, long autoTuneAddr, byte[] block) {
        this.featureAddr = featureAddr;
        this.autoTuneAddr = autoTuneAddr;
        this.featureOrig = feature.clone();
        this.blockOrig = block.clone();
        this.feature = feature.clone();
        this.block = block.clone();
    }

    /** Parses blocks already read from the device (used by tests and by {@link #read}). */
    public static AutoTuneConfig parse(long featureAddr, byte[] feature, long autoTuneAddr, byte[] block) throws IOException {
        if (feature.length < 36) throw new IOException("Feature table too short");
        if (block.length < 22) throw new IOException("AutoTune block too short");
        return new AutoTuneConfig(featureAddr, feature, autoTuneAddr, block);
    }

    public static AutoTuneConfig read(PcvClient c) throws IOException {
        byte[] at = c.readFlash(0x5000, 16);
        long framTable = HidFrame.getU32(at, 12) & 0x7fffffffL;
        requireConfig(framTable, 8, "FRAM address table");
        byte[] ft = c.readFram(framTable, 8);
        long featureAddr = HidFrame.getU32(ft, 4) & 0x7fffffffL;
        requireConfig(featureAddr, 8, "Feature Address Table");
        int fsize = (int) HidFrame.getU32(c.readFram(featureAddr, 4), 0);
        if (fsize < 36 || fsize > 64) throw new IOException("Unexpected Feature Address Table size " + fsize);
        requireConfig(featureAddr, fsize, "Feature Address Table");
        byte[] feature = c.readFram(featureAddr, fsize);
        long atAddr = HidFrame.getU32(feature, 32) & 0x7fffffffL;
        if (atAddr == 0) throw new IOException("This PCV has no AutoTune settings block (address 0).");
        requireConfig(atAddr, 22, "AutoTune settings");
        int bsize = (int) HidFrame.getU32(c.readFram(atAddr, 4), 0);
        if (bsize < 22 || bsize > 64) throw new IOException("Unexpected AutoTune block size " + bsize);
        requireConfig(atAddr, bsize, "AutoTune settings");
        if (atAddr < featureAddr + fsize && featureAddr < atAddr + bsize) throw new IOException("AutoTune block overlaps the feature table");
        return parse(featureAddr, feature, atAddr, c.readFram(atAddr, bsize));
    }

    private static void requireConfig(long a, int len, String what) throws IOException {
        if (a < CONFIG_START || a + len > CONFIG_END) {
            throw new IOException(String.format(Locale.US, "Unexpected %s address %06X", what, a));
        }
    }

    // ------------------------------------------------------------- fields

    public boolean enabled() { return bit(feature, 4, FEATURE_AUTOTUNE_BIT); }

    public void setEnabled(boolean on) { setBit(feature, 4, FEATURE_AUTOTUNE_BIT, on); }

    public boolean requireRunTime() { return bit(block, 4, FLAG_REQUIRE_RUN_TIME); }

    public void setRequireRunTime(boolean on) { setBit(block, 4, FLAG_REQUIRE_RUN_TIME, on); }

    public boolean requireTemperature() { return bit(block, 4, FLAG_REQUIRE_TEMPERATURE); }

    public void setRequireTemperature(boolean on) { setBit(block, 4, FLAG_REQUIRE_TEMPERATURE, on); }

    /** Seconds the engine must run before AutoTune starts. */
    public double runTimeSeconds() { return HidFrame.getU32(block, 10) / 1000.0; }

    public void setRunTimeSeconds(double s) {
        if (s < 0 || s > 3600) throw new IllegalArgumentException("Run time must be 0–3600 s");
        HidFrame.putU32(block, 10, (int) Math.round(s * 1000));
    }

    /** Engine temperature AutoTune waits for, in the PCV's temperature units. */
    public double engineTemperature() { return HidFrame.getS16(block, 14) / 10.0; }

    public void setEngineTemperature(double t) {
        if (t < -100 || t > 300) throw new IllegalArgumentException("Temperature must be −100…300");
        HidFrame.putU16(block, 14, (int) Math.round(t * 10));
    }

    /** Most fuel AutoTune may add, %. */
    public int maxEnrichment() { return block[16]; }

    public void setMaxEnrichment(int pct) {
        if (pct < 0 || pct > 100) throw new IllegalArgumentException("Max enrichment must be 0–100 %");
        block[16] = (byte) pct;
    }

    /** Most fuel AutoTune may remove, % (stored as the negative value). */
    public int maxEnleanment() { return (byte) -block[17]; }

    public void setMaxEnleanment(int pct) {
        if (pct < 0 || pct > 100) throw new IllegalArgumentException("Max enleanment must be 0–100 %");
        block[17] = (byte) -pct;
    }

    public int closedLoopRate() { return block[8] & 0xff; }

    public double maxTargetAfr() { return (block[18] & 0xff) / 10.0; }

    public double minTargetAfr() { return (block[19] & 0xff) / 10.0; }

    public double maxSampleAfr() { return (block[20] & 0xff) / 10.0; }

    public double minSampleAfr() { return (block[21] & 0xff) / 10.0; }

    public byte[] featureBytes() { return feature.clone(); }

    public byte[] blockBytes() { return block.clone(); }

    public byte[] originalFeatureBytes() { return featureOrig.clone(); }

    public byte[] originalBlockBytes() { return blockOrig.clone(); }

    public boolean changed() { return !Arrays.equals(feature, featureOrig) || !Arrays.equals(block, blockOrig); }

    // ------------------------------------------------------------- write

    /** Changed byte runs as {address, data} pairs, limited to the editable fields. */
    public List<Object[]> writes() {
        List<Object[]> out = new ArrayList<>();
        diff(out, featureAddr, featureOrig, feature, 4, 8);
        diff(out, autoTuneAddr, blockOrig, block, EDIT_FROM, EDIT_TO);
        return out;
    }

    /**
     * Writes the changed bytes, then Clear errors and Update device, then reads
     * both blocks back and checks them.
     */
    public void write(PcvClient c) throws IOException {
        List<Object[]> w = writes();
        if (w.isEmpty()) return;
        c.clearWriteWindows();
        c.allowWrite(featureAddr + 4, 4);
        c.allowWrite(autoTuneAddr + EDIT_FROM, EDIT_TO - EDIT_FROM);
        try {
            for (Object[] x : w) c.writeFram((Long) x[0], (byte[]) x[1]);
            c.clearErrors();
            c.updateDevice();
        } finally {
            c.clearWriteWindows();
        }
        byte[] f = c.readFram(featureAddr, feature.length);
        byte[] b = c.readFram(autoTuneAddr, block.length);
        if (!Arrays.equals(f, feature) || !Arrays.equals(b, block)) {
            throw new IOException("Verify failed: the PCV's AutoTune settings differ from what was written. Read them again before riding.");
        }
    }

    private static void diff(List<Object[]> out, long base, byte[] was, byte[] now, int from, int to) {
        int k = from;
        while (k < to) {
            if (was[k] == now[k]) { k++; continue; }
            int start = k;
            while (k < to && was[k] != now[k]) k++;
            out.add(new Object[]{base + start, Arrays.copyOfRange(now, start, k)});
        }
    }

    private static boolean bit(byte[] b, int off, int n) { return (HidFrame.getU32(b, off) >>> n & 1) != 0; }

    private static void setBit(byte[] b, int off, int n, boolean on) {
        int v = HidFrame.getS32(b, off);
        v = on ? v | (1 << n) : v & ~(1 << n);
        HidFrame.putU32(b, off, v);
    }
}
