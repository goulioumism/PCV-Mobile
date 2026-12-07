package gr.pcvmobile;

import java.nio.*;
import java.util.concurrent.ThreadLocalRandom;

final class FeatureRead {
    static byte[] deviceInfoRequest(int route) {
        return ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(route)
            .putShort((short)0xea).putShort((short)4).array();
    }

    static int defaultTable(PcvUsbTransport usb,StringBuilder trace)throws Exception{
        int route=ThreadLocalRandom.current().nextInt(1,Integer.MAX_VALUE);
        byte[] request=deviceInfoRequest(route);
        return usb.exchange(request,report->{
            ByteBuffer reply=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN);
            if(reply.getInt()!=route || reply.getShort()!=0xea)return null;
            if(reply.getShort()!=37 || reply.get()!=0)throw new IllegalArgumentException("Invalid device information reply.");
            return reply.getInt(9+20);
        },3500,trace,PcvReadEngine.Framing.LEGACY_PCV);
    }
    static ByteBuffer read(PcvUsbTransport usb,int offset,int count,boolean fram,StringBuilder trace) throws Exception {
        int limit=fram?0x8000:0x200000;
        if(offset<0 || (!fram && offset==0) || count<1 || count>44 || offset>limit-count)throw new Exception("Invalid configuration address.");
        int route=ThreadLocalRandom.current().nextInt(1,Integer.MAX_VALUE), cmd=fram?3:6;
        byte[] tx=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(route).putShort((short)cmd)
                .putShort((short)10).putInt(offset).putShort((short)count).array();
        byte[] data=usb.exchange(tx,report->{
            ByteBuffer b=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN);
            if(b.getInt()!=route || b.getShort()!=cmd)return null;
            if(b.getShort()!=5+count || b.get()!=0)throw new IllegalArgumentException("Invalid configuration response.");
            byte[] out=new byte[count];b.get(out);return out;
        },3500,trace,PcvReadEngine.Framing.LEGACY_PCV);
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static ByteBuffer block(PcvUsbTransport usb,int address,int limit,StringBuilder trace)throws Exception{
        if(address==0)throw new Exception("Missing configuration address.");
        int offset=address&0x7fffffff;
        int size=read(usb,offset,4,true,trace).getInt();
        if(size<4 || size>0x8000-offset)throw new Exception("Unknown configuration size.");
        return read(usb,offset,Math.min(size,limit),true,trace);
    }
    static String inspect(PcvUsbTransport usb,int feature,String name,StringBuilder trace)throws Exception{
        ByteBuffer defaults=read(usb,0x5000,24,false,trace);
        ByteBuffer fram=block(usb,defaults.getInt(12),8,trace);
        if(fram.remaining()<8)throw new Exception("Feature directory missing.");
        ByteBuffer features=block(usb,fram.getInt(4),44,trace);
        int field=8+4*feature;
        if(field+4>features.limit() || features.getInt(field)==0)return name+" · unavailable";
        ByteBuffer cfg=block(usb,features.getInt(field),32,trace);
        int[] flagBits={0,2,1,3,5,4,6,8,9}; int mask=1<<flagBits[feature];
        String text=name+"\n"+((features.getInt(4)&mask)!=0?"Enabled":"Disabled")+"\nConfiguration size: "+cfg.getInt(0)+" bytes";
        if(feature==1 && cfg.limit()>=9)text+="\nMinimum RPM: "+Short.toUnsignedInt(cfg.getShort(7));
        if (feature == 5) {
            if (cfg.limit() >= 7) text += "\nThrottle change: " + cfg.getShort(5) / 10.0 + "%";
            if (cfg.limit() >= 9) text += "\nDuration: " + Short.toUnsignedInt(cfg.getShort(7)) + " engine revolutions";
            if (cfg.limit() >= 10) text += "\nFuel adjustment: " + cfg.get(9) + "%";
        }
        if (feature == 6) {
            if (cfg.limit() >= 8) text += "\nTPS filter: " + ((cfg.getInt(4) & 8) != 0 ? "enabled" : "disabled");
            if (cfg.limit() >= 14) text += "\nMinimum run time: " + Integer.toUnsignedLong(cfg.getInt(10)) / 1000.0 + " s";
            if (cfg.limit() >= 16) text += "\nTemperature threshold (sensor units): " + cfg.getShort(14) / 10.0;
            if (cfg.limit() >= 17) text += "\nMaximum enrichment: " + cfg.get(16) + "%";
            if (cfg.limit() >= 18) text += "\nMaximum enleanment: " + (-cfg.get(17)) + "%";
            if (cfg.limit() >= 20) text += "\nTarget AFR (min – max): " + (cfg.get(19) & 255) / 10.0 + " – " + (cfg.get(18) & 255) / 10.0;
            if (cfg.limit() >= 22) text += "\nSample AFR (min – max): " + (cfg.get(21) & 255) / 10.0 + " – " + (cfg.get(20) & 255) / 10.0;
        }
        return text;
    }
}
