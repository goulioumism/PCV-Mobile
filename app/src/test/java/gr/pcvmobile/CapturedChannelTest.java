package gr.pcvmobile;

import static org.junit.Assert.assertEquals;

import gr.pcvmobile.pcv.Channels;
import gr.pcvmobile.pcv.LiveSampler;
import gr.pcvmobile.proto.HidFrame;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * The official software polled channels 1B 1C 2A 2E C5 8F C3 1D 1F 8E E0 and the
 * PCV answered with 24 value bytes. The host library's nominal sizes add up to 25,
 * which is why sizes are measured per device instead of taken from the library.
 */
public class CapturedChannelTest {
    @Test
    public void decodesCapturedPoll() {
        // reply payload after the status byte, captured at t=25.78 s (one device error present)
        byte[] values = HidFrame.unhex("00 00 00 00 00 00 00 00 00 00 10 00 00 00 01 00 00 00 00 00 00 00 00 00");
        int[][] idSize = {{0x1B, 1}, {0x1C, 2}, {0x2A, 1}, {0x2E, 4}, {0xC5, 2}, {0x8F, 4}, {0xC3, 1}, {0x1D, 2}, {0x1F, 1}, {0x8E, 4}, {0xE0, 2}};
        List<LiveSampler.Active> l = new ArrayList<>();
        int total = 0;
        for (int[] e : idSize) {
            Channels.Def d = Channels.byId(e[0]);
            if (d == null) d = Channels.byId(0x1B); // ids not in the display catalog: any unsigned def of that size works here
            l.add(LiveSampler.of(d, e[1]));
            total += e[1];
        }
        assertEquals(values.length, total);
        LiveSampler s = new LiveSampler();
        s.set(l);
        long[] raw = s.decode(values);
        assertEquals(0x10, raw[5]); // SystemFlags
        assertEquals(1, raw[6]);    // NumberOfErrors
        assertEquals(0, raw[1]);    // RPM, engine off
    }
}
