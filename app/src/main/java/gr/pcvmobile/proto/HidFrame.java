package gr.pcvmobile.proto;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * PCV USB HID message framing, as observed on the wire (USBPcap of the official
 * software talking to a PC5 on firmware 0.1.8.5):
 *
 * <pre>
 * first report : route u32 LE | command u16 LE | length u16 LE | payload[0..56)
 * continuation : route u32 LE | payload[..60)
 * length       = 4 + payload length   (counts the command and length fields)
 * </pre>
 *
 * The route is a per-request tag chosen by the host; the device echoes it on the
 * reply. Unsolicited CAN pass-through traffic (command 0x2102) uses its own routes.
 * Reports are always 64 bytes; unused bytes are padding and must be ignored.
 */
public final class HidFrame {
    public static final int REPORT_SIZE = 64;
    public static final int FIRST_PAYLOAD = 56;
    public static final int CONT_PAYLOAD = 60;
    public static final int MAX_LENGTH = 4096;

    private HidFrame() {}

    /** One complete message. */
    public static final class Message {
        public final int route;
        public final int command;
        public final byte[] payload;

        public Message(int route, int command, byte[] payload) {
            this.route = route;
            this.command = command;
            this.payload = payload;
        }
    }

    public static List<byte[]> encode(int route, int command, byte[] payload) {
        if (payload == null) payload = new byte[0];
        if (payload.length + 4 > MAX_LENGTH) throw new IllegalArgumentException("payload too long");
        List<byte[]> out = new ArrayList<>();
        byte[] r = new byte[REPORT_SIZE];
        putU32(r, 0, route);
        putU16(r, 4, command);
        putU16(r, 6, payload.length + 4);
        int n = Math.min(FIRST_PAYLOAD, payload.length);
        System.arraycopy(payload, 0, r, 8, n);
        out.add(r);
        int pos = n;
        while (pos < payload.length) {
            byte[] c = new byte[REPORT_SIZE];
            putU32(c, 0, route);
            int k = Math.min(CONT_PAYLOAD, payload.length - pos);
            System.arraycopy(payload, pos, c, 4, k);
            out.add(c);
            pos += k;
        }
        return out;
    }

    /**
     * Re-assembles messages from 64-byte reports. Partial messages are keyed by
     * route so an interleaved message on another route does not corrupt them.
     */
    public static final class Assembler {
        private static final class Partial {
            final int command;
            final byte[] data;
            int have;
            final long startedMs;

            Partial(int command, int need, long now) {
                this.command = command;
                this.data = new byte[need];
                this.startedMs = now;
            }
        }

        private final Map<Integer, Partial> partial = new HashMap<>();
        private long dropped;

        public long droppedReports() { return dropped; }

        /** @return a complete message, or null if more reports are needed / report ignored. */
        public Message feed(byte[] report, int length, long nowMs) {
            if (length < 8) { dropped++; return null; }
            expire(nowMs);
            int route = getS32(report, 0);
            Partial p = partial.get(route);
            if (p != null) {
                int k = Math.min(CONT_PAYLOAD, Math.min(length - 4, p.data.length - p.have));
                System.arraycopy(report, 4, p.data, p.have, k);
                p.have += k;
                if (p.have >= p.data.length) {
                    partial.remove(route);
                    return new Message(route, p.command, p.data);
                }
                return null;
            }
            int command = getU16(report, 4);
            int len = getU16(report, 6);
            if (len < 4 || len > MAX_LENGTH) { dropped++; return null; }
            int need = len - 4;
            int k = Math.min(FIRST_PAYLOAD, Math.min(need, length - 8));
            if (k == need) {
                byte[] data = new byte[need];
                System.arraycopy(report, 8, data, 0, k);
                return new Message(route, command, data);
            }
            Partial np = new Partial(command, need, nowMs);
            System.arraycopy(report, 8, np.data, 0, k);
            np.have = k;
            partial.put(route, np);
            return null;
        }

        private void expire(long now) {
            if (partial.isEmpty()) return;
            Iterator<Partial> it = partial.values().iterator();
            while (it.hasNext()) {
                if (now - it.next().startedMs > 3000) { it.remove(); dropped++; }
            }
        }
    }

    // ---- little-endian helpers ----
    public static void putU16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
    }

    public static void putU32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
        b[o + 2] = (byte) (v >>> 16);
        b[o + 3] = (byte) (v >>> 24);
    }

    public static int getU8(byte[] b, int o) { return b[o] & 0xff; }

    public static int getU16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }

    public static int getS16(byte[] b, int o) { return (short) getU16(b, o); }

    public static int getS32(byte[] b, int o) {
        return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24;
    }

    public static long getU32(byte[] b, int o) { return getS32(b, o) & 0xffffffffL; }

    public static String hex(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder(len * 3);
        for (int i = 0; i < len && off + i < b.length; i++) {
            if (i > 0) sb.append(' ');
            int v = b[off + i] & 0xff;
            sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    public static String hex(byte[] b) { return hex(b, 0, b.length); }

    public static byte[] unhex(String s) {
        s = s.replaceAll("[^0-9a-fA-F]", "");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
