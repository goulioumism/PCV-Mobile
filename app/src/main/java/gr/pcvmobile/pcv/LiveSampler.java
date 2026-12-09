package gr.pcvmobile.pcv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Polls live channels the way the PC5 driver does
 * (BaseMainChannelValueProvider.ProcessRequests): each value has the size of its
 * channel type, requests are grouped so a reply stays within 128 bytes, and a
 * reply must be exactly the sum of the sizes.
 */
public final class LiveSampler {

    /** Largest reply the official software asks for in one request. */
    static final int MAX_REPLY = 128;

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
    /** Request groups: [start index, end index (exclusive), reply bytes]. */
    private final List<int[]> groups = new ArrayList<>();

    public List<Active> active() { return active; }

    /**
     * Uses every catalog channel at its type size. If the PCV does not answer a
     * request for all of them with the expected length, each channel is asked for
     * alone and kept only if its reply has the expected size.
     */
    public void probe(PcvClient c, PcvClient.Log log) throws IOException {
        List<Active> all = new ArrayList<>();
        for (Channels.Def d : Channels.all()) all.add(new Active(d, d.nominalSize));
        set(all);
        try {
            poll(c);
            if (log != null) log.log("Live channels: all " + all.size() + " answered");
            return;
        } catch (PcvClient.DeviceException e) {
            if (log != null) log.log("Live channels: group request failed (" + e.getMessage() + "); checking one by one");
        } catch (IOException e) {
            if (log != null) log.log("Live channels: no answer to group request (" + e.getMessage() + "); checking one by one");
        }
        List<Active> ok = new ArrayList<>();
        for (Channels.Def d : Channels.all()) {
            int n = c.probeChannel(d.id);
            if (n == d.nominalSize) {
                ok.add(new Active(d, n));
            } else if (log != null) {
                log.log(String.format(Locale.US, "Channel %02X %s: %s", d.id, d.name,
                        n < 0 ? "no answer" : "reply " + n + " bytes, expected " + d.nominalSize));
            }
        }
        set(ok);
    }

    /**
     * Tries the channel set that answered last time first: one request instead of a full probe,
     * so reconnecting (for example with the engine running, after a loose cable) is quick.
     * Falls back to {@link #probe(PcvClient, PcvClient.Log)} when it does not answer.
     */
    public void probe(PcvClient c, PcvClient.Log log, int[] remembered) throws IOException {
        if (remembered != null && remembered.length > 0) {
            List<Active> l = new ArrayList<>();
            for (int id : remembered) {
                Channels.Def d = Channels.byId(id);
                if (d != null) l.add(new Active(d, d.nominalSize));
            }
            if (!l.isEmpty()) {
                set(l);
                try {
                    poll(c);
                    if (log != null) log.log("Live channels: the " + l.size() + " from last time answered");
                    return;
                } catch (IOException e) {
                    if (log != null) log.log("Live channels from last time did not answer (" + e.getMessage() + "); probing again");
                }
            }
        }
        probe(c, log);
    }

    /** Ids of the channels in use, in order. */
    public int[] ids() { return ids.clone(); }

    /** Use a known channel set without probing (used by tests). */
    public void set(List<Active> l) {
        active = Collections.unmodifiableList(new ArrayList<>(l));
        ids = new int[l.size()];
        groups.clear();
        int start = 0, bytes = 0;
        for (int i = 0; i < l.size(); i++) {
            ids[i] = l.get(i).def.id;
            int s = l.get(i).size;
            if (bytes + s > MAX_REPLY && i > start) {
                groups.add(new int[]{start, i, bytes});
                start = i;
                bytes = 0;
            }
            bytes += s;
        }
        if (l.size() > start) groups.add(new int[]{start, l.size(), bytes});
    }

    public static Active of(Channels.Def d, int size) { return new Active(d, size); }

    public Sample poll(PcvClient c) throws IOException {
        if (ids.length == 0) throw new IOException("No live channels");
        int total = 0;
        for (int[] g : groups) total += g[2];
        byte[] all = new byte[total];
        int o = 0;
        for (int[] g : groups) {
            int[] part = new int[g[1] - g[0]];
            System.arraycopy(ids, g[0], part, 0, part.length);
            byte[] b = c.channelStatus(part, g[2]);
            System.arraycopy(b, 0, all, o, b.length);
            o += b.length;
        }
        return new Sample(System.currentTimeMillis(), decode(all));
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
