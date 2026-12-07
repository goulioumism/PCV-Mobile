package gr.pcvmobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

/** Independently implemented, read-only USBv3 decoder.
 * Wire layout derived from DJ.Devices UsbV3 and DJ.Devices.PC5 BaseMainUsbDriver.
 * No arbitrary command sender, writes, edit mode or boot commands. */
public final class PcvReadEngine {
    public static final int GET_CHANNEL_STATUS=0x0005;
    public static final int GET_FIRMWARE_INFO=0x00EB;
    public static final int CAN_PASS=0x2102, CAN_PASS_TIME=0x2103;
    private static final int REPORT_SIZE=64, MAX_PAYLOAD=4090;
    private PcvReadEngine() {}

    public enum Framing {
        POWER_CORE(6), LEGACY_PCV(4);
        public final int headerLength;
        Framing(int headerLength) { this.headerLength = headerLength; }
    }

    public enum Channel {
        RPM(0x1C,2,false,0,"RPM"),
        TPS(0xC5,2,false,1,"TPS %"),
        TPS_RATE(0xC6,2,true,2,"TPS ROC"),
        AFR(0xE0,2,false,2,"Wideband AFR 1"),
        AFR2(0xE3,2,false,2,"Wideband AFR 2"),
        TARGET(0x7C,1,false,1,"Target AFR 1"),
        TRIM(0x7E,2,true,2,"Long-term trim 1"),
        TEMP(0x71,2,true,1,"Engine temperature"),
        GEAR(0x1F,1,false,0,"Gear"),
        FLAGS(0x8E,4,false,0,"AutoTune flags");
        public final int id, bytes, decimals;
        public final boolean signed;
        public final String label;
        Channel(int id,int bytes,boolean signed,int decimals,String label) {
            this.id=id;this.bytes=bytes;this.signed=signed;this.decimals=decimals;this.label=label;
        }
    }
    // A conservative first group, small enough for a single HID response.
    public static Channel[] defaultChannels() {
        return new Channel[]{Channel.RPM,Channel.TPS,Channel.AFR,Channel.TARGET,Channel.TRIM,Channel.FLAGS,Channel.TPS_RATE};
    }
    public static byte[] channelRequest(int route,Channel[] channels) {
        return channelRequest(route, channels, Framing.POWER_CORE);
    }
    public static byte[] channelRequest(int route, Channel[] channels, Framing framing) {
        if(route<=0||channels==null||channels.length<1||channels.length>32)
            throw new IllegalArgumentException("Invalid route/channel count");
        ByteBuffer b=ByteBuffer.allocate(REPORT_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(route).putShort((short)GET_CHANNEL_STATUS).putShort((short)(framing.headerLength+channels.length));
        boolean[] seen=new boolean[256];
        for(Channel c:channels) {
            if(c==null||seen[c.id])throw new IllegalArgumentException("Duplicate or unknown channel");
            seen[c.id]=true;b.put((byte)c.id);
        }
        return b.array();
    }
    /** Reassembles the first 56 bytes then 60-byte continuation chunks.
     * Vendor resets partial messages when another route arrives.
     * Here only the selected read request is tracked; unrelated reports are discarded.
     * Matching route/command does not validate the meaning of values on older firmware. */
    public static final class ReplyReader {
        private final int route,command;
        private final Framing framing;
        private byte[] payload;
        private int used;
        private boolean done;
        public ReplyReader(int route,int command) {
            this(route, command, Framing.POWER_CORE);
        }
        public ReplyReader(int route, int command, Framing framing) {
            this.framing = framing;
            if(route<=0||(command!=GET_CHANNEL_STATUS&&command!=GET_FIRMWARE_INFO))
                throw new IllegalArgumentException("Read-only command");
            this.route=route;this.command=command;
        }
        public byte[] accept(byte[] report) {
            if(done||report==null||report.length!=REPORT_SIZE)return null;
            ByteBuffer b=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN);
            if(b.getInt()!=route) {payload=null;used=0;return null;}
            if(payload==null) {
                if(Short.toUnsignedInt(b.getShort())!=command)return null;
                int length=Short.toUnsignedInt(b.getShort());
                if(length<framing.headerLength||length>MAX_PAYLOAD+6)return null;
                payload=new byte[length-framing.headerLength];used=0;
            }
            int n=Math.min(b.remaining(),payload.length-used);
            b.get(payload,used,n);used+=n;
            if(used==payload.length){done=true;return Arrays.copyOf(payload,payload.length);}
            return null;
        }
    }
    public static Map<Channel,Double> decodeChannels(Channel[] order,byte[] payload) {
        if(order==null||payload==null)throw new IllegalArgumentException("Missing channel reply");
        int expected=0;
        for(Channel c:order)expected+=c.bytes;
        if(payload.length!=expected)throw new IllegalArgumentException("Channel payload length "+payload.length+"; expected "+expected);
        ByteBuffer b=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        Map<Channel,Double> values=new LinkedHashMap<>();
        for(Channel c:order) {
            long raw;
            if(c.bytes==1){byte x=b.get();raw=c.signed?x:Byte.toUnsignedInt(x);}
            else if(c.bytes==2){short x=b.getShort();raw=c.signed?x:Short.toUnsignedInt(x);}
            else{int x=b.getInt();raw=c.signed?x:Integer.toUnsignedLong(x);}
            values.put(c,raw/Math.pow(10,c.decimals));
        }
        return values;
    }
    public static String format(Map<Channel,Double> values) {
        StringBuilder out=new StringBuilder("PCV channels (Power Core scaling, pending verification)\n");
        for(Map.Entry<Channel,Double> e:values.entrySet()) {
            Channel c=e.getKey();double v=e.getValue();
            if(c==Channel.FLAGS) {
                long f=(long)v;
                out.append(String.format(Locale.US,"AutoTune flags: 0x%08X\n",f));
                out.append("  TPS filter flag: ").append((f&0x10)!=0?"1":"0").append('\n');
                out.append("  Closed loop 1 flag: ").append((f&0x20)!=0?"1":"0").append('\n');
                out.append("  Closed loop 2 flag: ").append((f&0x40)!=0?"1":"0").append('\n');
            }else{
                out.append(c.label).append(": ").append(String.format(Locale.US,"%."+c.decimals+"f",v)).append('\n');
            }
        }
        return out.toString();
    }
}
