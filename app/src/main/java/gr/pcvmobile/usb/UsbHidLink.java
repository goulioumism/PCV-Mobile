package gr.pcvmobile.usb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.HidFrame;

import java.io.IOException;

/**
 * Raw USB HID link to the PCV (VID 10B6, PID 0502): interface class 3,
 * interrupt IN 0x81 and OUT 0x01, 64-byte unnumbered reports.
 * A dedicated thread drains the IN endpoint continuously (the device streams
 * CAN pass-through traffic all the time) and hands assembled messages to the client.
 */
public final class UsbHidLink implements PcvClient.Link {
    public static final int VID = 0x10B6;
    public static final int PID = 0x0502;

    public interface Listener {
        void onMessage(HidFrame.Message m);

        void onFatal(String reason);
    }

    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in;
    private final UsbEndpoint out;
    private final Thread reader;
    private volatile boolean running = true;
    private volatile long rxReports;

    public static boolean isPcv(UsbDevice d) {
        return d != null && d.getVendorId() == VID && d.getProductId() == PID;
    }

    public UsbHidLink(UsbManager mgr, UsbDevice dev, Listener listener) throws IOException {
        UsbInterface found = null;
        UsbEndpoint fin = null, fout = null;
        for (int i = 0; i < dev.getInterfaceCount() && found == null; i++) {
            UsbInterface f = dev.getInterface(i);
            UsbEndpoint a = null, b = null;
            for (int k = 0; k < f.getEndpointCount(); k++) {
                UsbEndpoint e = f.getEndpoint(k);
                if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
                if (e.getDirection() == UsbConstants.USB_DIR_IN) a = e;
                else b = e;
            }
            if (a != null && b != null) {
                found = f;
                fin = a;
                fout = b;
            }
        }
        if (found == null) throw new IOException("PCV interrupt endpoints not found");
        UsbDeviceConnection c = mgr.openDevice(dev);
        if (c == null) throw new IOException("Could not open the PCV (permission?)");
        if (!c.claimInterface(found, true)) {
            c.close();
            throw new IOException("Could not claim the PCV interface");
        }
        conn = c;
        intf = found;
        in = fin;
        out = fout;
        reader = new Thread(() -> readLoop(listener), "pcv-usb-reader");
        reader.setDaemon(true);
        reader.start();
    }

    public long rxReports() { return rxReports; }

    private void readLoop(Listener listener) {
        HidFrame.Assembler asm = new HidFrame.Assembler();
        byte[] buf = new byte[HidFrame.REPORT_SIZE];
        while (running) {
            int n = conn.bulkTransfer(in, buf, buf.length, 200);
            if (!running) break;
            if (n > 0) {
                rxReports++;
                HidFrame.Message m = asm.feed(buf, n, SystemClock.elapsedRealtime());
                if (m != null) {
                    try {
                        listener.onMessage(m);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            // n < 0 means "nothing within the timeout" (or an error). Unplugging is
            // reported separately through ACTION_USB_DEVICE_DETACHED.
        }
    }

    @Override
    public synchronized void send(byte[] report) throws IOException {
        if (!running) throw new IOException("Not connected");
        int n = conn.bulkTransfer(out, report, report.length, 1000);
        if (n != report.length) throw new IOException("USB write failed (" + n + ")");
    }

    public void close() {
        running = false;
        try {
            reader.join(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            conn.releaseInterface(intf);
        } catch (RuntimeException ignored) {
        }
        conn.close();
    }
}
