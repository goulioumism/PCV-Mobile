package gr.pcvmobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Read-only USBv3 codec. Windows prepends a zero report-ID byte; this codec
 * operates on unnumbered 64-byte USB reports without that Windows byte. */
public final class PcvProtocol {
    public static final int VID = 0x10B6, PID = 0x0502, SIZE = 64;
    private static final int READ_FIRMWARE_INFO = 0x00EB;
    private PcvProtocol() {}
    public static byte[] firmwareRequest(int route) {
        if (route <= 0) throw new IllegalArgumentException("route");
        return ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(route).putShort((short)READ_FIRMWARE_INFO).putShort((short)6).array();
    }
    public static Firmware parseFirmware(byte[] packet, int route) {
        if (packet == null || packet.length != SIZE) return null;
        ByteBuffer b = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt() != route || Short.toUnsignedInt(b.getShort()) != READ_FIRMWARE_INFO) return null;
        int length = Short.toUnsignedInt(b.getShort());
        if (length != 12 && length != 14) return null;
        int a = Byte.toUnsignedInt(b.get()), c = Byte.toUnsignedInt(b.get());
        int d = Byte.toUnsignedInt(b.get()), e = Byte.toUnsignedInt(b.get());
        if (length == 12) {
            // Length 12 occurs on the physical PCV. Do not interpret trailing bytes
            // as a 32-bit compatibility value. Version layout is provisional.
            String candidate = e == 0 ? d+"."+c+"."+a : e+"."+d+"."+c+"."+a;
            if (a == 5 && c == 8 && d == 1 && e == 0) {
                return new Firmware(candidate, -1, true);
            }
            return new Firmware(candidate+" (unverified)", -1, false);
        }
        return new Firmware(e + "." + d + "." + c + "." + a, Integer.toUnsignedLong(b.getInt()), false);
    }
    public static final class Firmware {
        public final String version; public final long compatibility;
        public final boolean legacy185;
        Firmware(String version, long compatibility, boolean legacy185) { this.legacy185 = legacy185; this.version = version; this.compatibility = compatibility; }
    }
    /** Conservative check: complete short HID items and no numbered reports.
     * Refuse unknown framing instead of sending a guessed packet. */
    public static boolean unnumberedDescriptor(byte[] d) {
        if (d == null || d.length < 4) return false;
        boolean input=false, output=false;
        for (int i=0; i<d.length;) {
            int p = d[i++] & 255;
            if (p == 0xfe) return false;
            int n=p&3; if(n==3)n=4;
            if (i+n>d.length) return false;
            if ((p&0xfc)==0x84) return false; // Global Report ID
            if ((p&0xfc)==0x80) input=true;
            if ((p&0xfc)==0x90) output=true;
            i+=n;
        }
        return input&&output;
    }
}
