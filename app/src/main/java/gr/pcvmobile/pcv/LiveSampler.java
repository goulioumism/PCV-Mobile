package gr.pcvmobile.pcv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Discovers which live channels the connected PCV reports (and with what value
 * size), then polls them all with one CHANNEL_STATUS request per sample.
 */
public final class LiveSampler {

    public static final class Active {
        public final Channels.Def def;
        public final int size;

        Active(Channels.Def def, int size) {
            this.def = def;
            this.size = size;
        }

        public boolean signed() { return def.signed; }
    }

    public static final class Sample {
        public final long timeMs;
        public final long[] raw;

        Sample(long timeMs, long[] raw) {
            this.timeMs = timeMs;
            this.raw = raw;
        }
    }

    private List<Active> active = Collections.emptyList();
    private int[] ids = new int[0];
    private int expected;

    public List<Active> active() { return active; }

    public void probe(PcvClient c, PcvClient.Log log) throws IOException {
        List<Active> l = new ArrayList<>();
        for (Channels.Def d : Channels.all()) {
            int size = c.probeChannel(d.id);
            if (size <= 0) {
                if (log != null) log.log(String.format(Locale.US, "Channel %02X %s: not reported", d.id, d.name));
                continue;
            }
            if (size != d.nominalSize && log != null) {
                log.log(String.format(Locale.US, "Channel %02X %s: device uses %d byte(s), host library says %d", d.id, d.name, size, d.nominalSize));
            }
            l.add(new Active(d, size));
        }
        set(l);
    }

    /** Use a known channel set without probing (used by tests). */
    public void set(List<Active> l) {
        active = Collections.unmodifiableList(new ArrayList<>(l));
        ids = new int[l.size()];
        expected = 0;
        for (int i = 0; i < l.size(); i++) {
            ids[i] = l.get(i).def.id;
            expected += l.get(i).size;
        }
    }

    public static Active of(Channels.Def d, int size) { return new Active(d, size); }

    public Sample poll(PcvClient c) throws IOException {
        if (ids.length == 0) throw new IOException("No live channels; probe first");
        byte[] b = c.channelStatus(ids, expected);
        return new Sample(System.currentTimeMillis(), decode(b));
    }

    public long[] decode(byte[] b) {
        long[] out = new long[active.size()];
        int o = 0;
        for (int i = 0; i < out.length; i++) {
            Active a = active.get(i);
            out[i] = Channels.decode(b, o, a.size, a.signed());
            o += a.size;
        }
        return out;
    }

    public int indexOf(int id) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == id) return i;
        return -1;
    }
}
