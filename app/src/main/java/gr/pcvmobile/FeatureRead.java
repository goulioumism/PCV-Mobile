package gr.pcvmobile;

import java.nio.*;
import java.util.concurrent.ThreadLocalRandom;

final class FeatureRead {
    static ByteBuffer read(PcvUsbTransport usb,int offset,int count,boolean fram,StringBuilder trace) throws Exception {
        int limit=fram?0x8000:0x200000;
        if(offset<=0 || count<1 || count>44 || offset>limit-count)throw new Exception("Μη έγκυρη διεύθυνση ρύθμισης.");
        int route=ThreadLocalRandom.current().nextInt(1,Integer.MAX_VALUE), cmd=fram?3:6;
        byte[] tx=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(route).putShort((short)cmd)
                .putShort((short)10).putInt(offset).putShort((short)count).array();
        byte[] data=usb.exchange(tx,report->{
            ByteBuffer b=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN);
            if(b.getInt()!=route || b.getShort()!=cmd)return null;
            if(b.getShort()!=5+count || b.get()!=0)throw new IllegalArgumentException("Μη έγκυρη απάντηση ρύθμισης.");
            byte[] out=new byte[count];b.get(out);return out;
        },3500,trace,PcvReadEngine.Framing.LEGACY_PCV);
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static ByteBuffer block(PcvUsbTransport usb,int address,int limit,StringBuilder trace)throws Exception{
        int offset=address&0x7fffffff;
        int size=read(usb,offset,4,true,trace).getInt();
        if(size<4 || size>0x8000-offset)throw new Exception("Άγνωστο μέγεθος ρύθμισης.");
        return read(usb,offset,Math.min(size,limit),true,trace);
    }
    static String inspect(PcvUsbTransport usb,int feature,String name,StringBuilder trace)throws Exception{
        ByteBuffer defaults=read(usb,0x5000,24,false,trace);
        ByteBuffer fram=block(usb,defaults.getInt(12),8,trace);
        if(fram.remaining()<8)throw new Exception("Λείπει ο κατάλογος λειτουργιών.");
        ByteBuffer features=block(usb,fram.getInt(4),44,trace);
        int field=8+4*feature;
        if(field+4>features.limit() || features.getInt(field)==0)return name+" · μη διαθέσιμο";
        ByteBuffer cfg=block(usb,features.getInt(field),32,trace);
        int[] flagBits={0,2,1,3,5,4,6,8,9}; int mask=1<<flagBits[feature];
        String text=name+"\n"+((features.getInt(4)&mask)!=0?"Ενεργό":"Ανενεργό")+"\nΜέγεθος ρύθμισης: "+cfg.getInt(0)+" bytes";
        if(feature==1 && cfg.limit()>=9)text+="\nΕλάχιστες RPM: "+Short.toUnsignedInt(cfg.getShort(7));
        if (feature == 5) {
            if (cfg.limit() >= 7) text += "\nΜεταβολή γκαζιού: " + cfg.getShort(5) / 10.0 + "%";
            if (cfg.limit() >= 9) text += "\nΔιάρκεια: " + Short.toUnsignedInt(cfg.getShort(7)) + " περιστροφές κινητήρα";
            if (cfg.limit() >= 10) text += "\nΔιόρθωση καυσίμου: " + cfg.get(9) + "%";
        }
        if (feature == 6) {
            if (cfg.limit() >= 8) text += "\nΦίλτρο TPS: " + ((cfg.getInt(4) & 8) != 0 ? "ενεργό" : "ανενεργό");
            if (cfg.limit() >= 14) text += "\nΕλάχιστος χρόνος λειτουργίας: " + Integer.toUnsignedLong(cfg.getInt(10)) / 1000.0 + " s";
            if (cfg.limit() >= 16) text += "\nΌριο θερμοκρασίας (μονάδα αισθητήρα): " + cfg.getShort(14) / 10.0;
            if (cfg.limit() >= 17) text += "\nΜέγιστος εμπλουτισμός: " + cfg.get(16) + "%";
            if (cfg.limit() >= 18) text += "\nΜέγιστη μείωση καυσίμου: " + (-cfg.get(17)) + "%";
            if (cfg.limit() >= 20) text += "\nΣτόχος AFR (ελάχ. – μέγ.): " + (cfg.get(19) & 255) / 10.0 + " – " + (cfg.get(18) & 255) / 10.0;
            if (cfg.limit() >= 22) text += "\nΔείγμα AFR (ελάχ. – μέγ.): " + (cfg.get(21) & 255) / 10.0 + " – " + (cfg.get(20) & 255) / 10.0;
        }
        return text;
    }
}

