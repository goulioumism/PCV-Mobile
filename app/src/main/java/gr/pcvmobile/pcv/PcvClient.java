package gr.pcvmobile.pcv;

import gr.pcvmobile.proto.Cmd;
import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Request/response client for the PCV. Transport-agnostic: a {@link Link} sends
 * raw 64-byte reports, and whoever reads the IN endpoint passes complete
 * messages to {@link #onMessage}.
 */
public final class PcvClient {

    public interface Link {
        void send(byte[] report) throws IOException;
    }

    public interface Log {
        void log(String line);
    }

    /** Thrown for a device reply that is present but says "failed". */
    public static final class DeviceException extends IOException {
        public DeviceException(String m) { super(m); }
    }

    public static final int READ_CHUNK = 256;
    /** Largest write chunk whose request still fits in a single 64-byte report (6 + 50 = 56). */
    public static final int WRITE_CHUNK = 50;

    private final Link link;
    private final Log log;
    private final SecureRandom rng = new SecureRandom();
    private final ReentrantLock lock = new ReentrantLock(true);
    private final ConcurrentHashMap<Integer, Pending> pending = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private volatile boolean traceIo;

    /** FRAM byte ranges that writes are allowed to touch, as [start, end) pairs. */
    private final List<long[]> writeWindows = new ArrayList<>();

    private static final class Pending {
        final int command;
        HidFrame.Message reply;

        Pending(int command) { this.command = command; }
    }

    public PcvClient(Link link, Log log) {
        this.link = link;
        this.log = log;
    }

    public void setTraceIo(boolean on) { traceIo = on; }

    public void close() {
        closed = true;
        for (Pending p : pending.values()) {
            synchronized (p) { p.notifyAll(); }
        }
    }

    /** Called by the reader thread for every assembled message. */
    public void onMessage(HidFrame.Message m) {
        if (m.command == Cmd.CAN_PASSTHROUGH) return;
        Pending p = pending.get(m.route);
        if (p == null) return;
        synchronized (p) {
            if (m.command == p.command) {
                p.reply = m;
                p.notifyAll();
            }
        }
    }

    public HidFrame.Message request(int command, byte[] payload, long timeoutMs) throws IOException {
        if (closed) throw new IOException("Not connected");
        try {
            if (!lock.tryLock(timeoutMs + 5000, TimeUnit.MILLISECONDS)) throw new IOException("Device busy");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        }
        try {
            int route;
            do { route = rng.nextInt(); } while (route == 0 || pending.containsKey(route));
            Pending p = new Pending(command);
            pending.put(route, p);
            try {
                if (traceIo && log != null) {
                    log.log(String.format(Locale.US, "TX %04X r=%08X %s", command, route, HidFrame.hex(payload)));
                }
                for (byte[] r : HidFrame.encode(route, command, payload)) link.send(r);
                long deadline = System.currentTimeMillis() + timeoutMs;
                synchronized (p) {
                    while (p.reply == null && !closed) {
                        long left = deadline - System.currentTimeMillis();
                        if (left <= 0) break;
                        p.wait(left);
                    }
                }
                if (p.reply == null) {
                    throw new IOException(closed ? "Disconnected" : String.format(Locale.US, "Timeout waiting for reply to command %04X", command));
                }
                if (traceIo && log != null) {
                    log.log(String.format(Locale.US, "RX %04X r=%08X %s", command, route, HidFrame.hex(p.reply.payload)));
                }
                return p.reply;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            } finally {
                pending.remove(route);
            }
        } finally {
            lock.unlock();
        }
    }

    private HidFrame.Message requestRetry(int command, byte[] payload, long timeoutMs, int attempts) throws IOException {
        IOException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                return request(command, payload, timeoutMs);
            } catch (DeviceException e) {
                throw e;
            } catch (IOException e) {
                last = e;
                if (closed) break;
            }
        }
        throw last;
    }

    // ------------------------------------------------------------------ info

    public static final class FirmwareInfo {
        public final int[] version = new int[4];
        public final long compatibility;
        public final byte[] raw;

        FirmwareInfo(byte[] p) {
            raw = p;
            for (int i = 0; i < 4; i++) version[i] = p.length > 3 - i ? p[3 - i] & 0xff : 0;
            compatibility = p.length >= 8 ? HidFrame.getU32(p, 4) : -1;
        }

        public String versionString() {
            return version[0] + "." + version[1] + "." + version[2] + "." + version[3];
        }
    }

    public FirmwareInfo firmware() throws IOException {
        HidFrame.Message m = requestRetry(Cmd.FIRMWARE_INFO, new byte[0], 1500, 2);
        if (m.payload.length < 4) throw new DeviceException("Short firmware reply");
        return new FirmwareInfo(m.payload);
    }

    /** Raw u32 words of the boot/system info reply (status byte stripped). */
    public long[] bootInfo() throws IOException {
        HidFrame.Message m = requestRetry(Cmd.BOOT_INFO, new byte[0], 1500, 2);
        byte[] p = m.payload;
        if (p.length < 1 || p[0] != 0) throw new DeviceException("Boot info status " + (p.length > 0 ? p[0] : -1));
        int n = (p.length - 1) / 4;
        long[] out = new long[n];
        for (int i = 0; i < n; i++) out[i] = HidFrame.getU32(p, 1 + 4 * i);
        return out;
    }

    // ---------------------------------------------------------------- memory

    public byte[] readFram(long addr, int count) throws IOException {
        return read(Cmd.READ_FRAM, addr & 0x7fffffffL, count);
    }

    public byte[] readFlash(long addr, int count) throws IOException {
        return read(Cmd.READ_FLASH, addr, count);
    }

    private byte[] read(int cmd, long addr, int count) throws IOException {
        if (count < 0 || count > 0x10000) throw new IllegalArgumentException("bad count " + count);
        byte[] out = new byte[count];
        int pos = 0;
        while (pos < count) {
            int n = Math.min(READ_CHUNK, count - pos);
            byte[] req = new byte[6];
            HidFrame.putU32(req, 0, (int) (addr + pos));
            HidFrame.putU16(req, 4, n);
            HidFrame.Message m = requestRetry(cmd, req, 1500, 3);
            if (m.payload.length != n + 1) {
                throw new DeviceException(String.format(Locale.US, "Read %06X: expected %d bytes, got %d", addr + pos, n + 1, m.payload.length));
            }
            if (m.payload[0] != 0) {
                throw new DeviceException(String.format(Locale.US, "Read %06X refused, status %d", addr + pos, m.payload[0] & 0xff));
            }
            System.arraycopy(m.payload, 1, out, pos, n);
            pos += n;
        }
        return out;
    }

    /** Only ranges registered here may be written. Cleared on each call to {@link #clearWriteWindows}. */
    public synchronized void allowWrite(long framAddr, int length) {
        writeWindows.add(new long[]{framAddr & 0x7fffffffL, (framAddr & 0x7fffffffL) + length});
    }

    public synchronized void clearWriteWindows() { writeWindows.clear(); }

    private synchronized boolean writeAllowed(long a, int n) {
        for (long[] w : writeWindows) if (a >= w[0] && a + n <= w[1]) return true;
        return false;
    }

    /**
     * Writes FRAM the way the PC5 driver does (BaseUsbDriver.WriteFram /
     * BaseMainUsbDriver.WriteFramMemory): WRITE_FRAM requests, ACK = first reply
     * byte 0, 1250 ms timeout, 3 attempts. Chunks are kept to one report, as in the
     * capture. This sends no commit: callers wrap map writes in edit mode
     * ({@link #enterEditMode}/{@link #exitEditMode}) and finish configuration
     * writes with {@link #clearErrors} then {@link #updateDevice}.
     */
    public void writeFram(long addr, byte[] data) throws IOException {
        long a0 = addr & 0x7fffffffL;
        if (!writeAllowed(a0, data.length)) {
            throw new IOException(String.format(Locale.US, "Write to %06X (+%d) is outside the allowed area; refused", a0, data.length));
        }
        int pos = 0;
        while (pos < data.length) {
            int n = Math.min(WRITE_CHUNK, data.length - pos);
            byte[] req = new byte[6 + n];
            HidFrame.putU32(req, 0, (int) (a0 + pos));
            HidFrame.putU16(req, 4, n);
            System.arraycopy(data, pos, req, 6, n);
            HidFrame.Message m = requestRetry(Cmd.WRITE_FRAM, req, 1250, 3);
            if (m.payload.length < 1 || m.payload[0] != 0) {
                throw new DeviceException(String.format(Locale.US, "Write %06X refused by the PCV (NAK %s)", a0 + pos, HidFrame.hex(m.payload)));
            }
            pos += n;
        }
    }

    /** 0x5002. The driver sends this before writing map tables; success = 1-byte reply 0. */
    public void enterEditMode() throws IOException {
        HidFrame.Message m = requestRetry(Cmd.ENTER_EDIT_MODE, new byte[0], 500, 3);
        if (m.payload.length != 1 || m.payload[0] != 0) throw new DeviceException("The PCV did not enter map edit mode (" + HidFrame.hex(m.payload) + ")");
    }

    /**
     * 0x5003. Sent once after writing map tables; success = 1-byte reply 0.
     * The PCV starts storing the map when it gets this and often sends no reply (or drops off USB for a moment),
     * so it is not repeated, and no reply returns false instead of failing. A reply other than 0 still fails.
     *
     * @return true if the PCV answered 0, false if it did not answer
     */
    public boolean exitEditMode() throws IOException {
        HidFrame.Message m;
        try {
            m = request(Cmd.EXIT_EDIT_MODE, new byte[0], 3000);
        } catch (DeviceException e) {
            throw e;
        } catch (IOException e) {
            return false;
        }
        if (m.payload.length != 1 || m.payload[0] != 0) throw new DeviceException("The PCV did not leave map edit mode (" + HidFrame.hex(m.payload) + ")");
        return true;
    }

    /** 0x5001. Sent after configuration writes, before {@link #updateDevice}. Success = u32 0. */
    public void clearErrors() throws IOException {
        requireU32Zero(requestRetry(Cmd.CLEAR_ERRORS, new byte[0], 500, 3), "Clear errors");
    }

    /** 0x5000. The PCV reloads its configuration. Success = u32 0. */
    public void updateDevice() throws IOException {
        requireU32Zero(requestRetry(Cmd.UPDATE_DEVICE, new byte[0], 500, 3), "Update device");
    }

    private static void requireU32Zero(HidFrame.Message m, String what) throws DeviceException {
        if (m.payload.length != 4 || HidFrame.getS32(m.payload, 0) != 0) {
            throw new DeviceException(what + " failed: " + HidFrame.hex(m.payload));
        }
    }

    // -------------------------------------------------------------- channels

    /** Reply length for one channel requested alone, or -1 if there is no answer. */
    public int probeChannel(int id) throws IOException {
        HidFrame.Message m;
        try {
            m = request(Cmd.CHANNEL_STATUS, new byte[]{(byte) id}, 500);
        } catch (DeviceException e) {
            throw e;
        } catch (IOException e) {
            if (closed) throw e;
            return -1; // no answer: treat as not supported, don't stall the connection
        }
        return m.payload.length;
    }

    /**
     * Requests the given channels (BaseMainUsbDriver.GetChannelStatus): 500 ms
     * timeout, reply = the values only, and its length must equal the sum of the sizes.
     */
    public byte[] channelStatus(int[] ids, int expectedBytes) throws IOException {
        byte[] req = new byte[ids.length];
        for (int i = 0; i < ids.length; i++) req[i] = (byte) ids[i];
        HidFrame.Message m = request(Cmd.CHANNEL_STATUS, req, 500);
        if (m.payload.length != expectedBytes) {
            throw new DeviceException("Channel reply length " + m.payload.length + ", expected " + expectedBytes);
        }
        return m.payload;
    }
}
