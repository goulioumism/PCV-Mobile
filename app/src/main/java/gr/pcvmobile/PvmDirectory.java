package gr.pcvmobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/** Offline reader for the observed v2 table directory and 16-bit axes. */
public final class PvmDirectory {
    private final ByteBuffer data;

    private PvmDirectory(byte[] bytes) {
        data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void requireRange(int offset, int size) {
        if (offset < 0 || size < 0 || offset > data.limit() - size)
            throw new IllegalArgumentException("Μη έγκυρο όριο στον κατάλογο PVM.");
    }

    private int fileOffset(int field) {
        return data.getInt(field) & 0x7fffffff;
    }

    private String axis(int offset) {
        requireRange(offset, 4);
        int count = data.get(offset) & 255;
        int channel = data.get(offset + 1) & 255;
        if (count == 0) throw new IllegalArgumentException("Κενός άξονας PVM.");
        if (channel != 0x1c && channel != 0xc5)
            return String.format(Locale.ROOT, "ID %02X · %d σημεία", channel, count);
        requireRange(offset + 4, count * 2);
        StringBuilder values = new StringBuilder(channel == 0x1c ? "RPM " : "TPS (%) ");
        for (int i = 0; i < count; i++) {
            if (i > 0) values.append(", ");
            int raw = Short.toUnsignedInt(data.getShort(offset + 4 + 2 * i));
            if (channel == 0x1c) values.append(raw);
            else values.append(raw / 10.0);
        }
        return values.toString();
    }

    public static String describe(byte[] bytes) {
        return new PvmDirectory(bytes).describe();
    }

    /** Compare raw cell bytes only for matching directory identities, axes and tight one-byte grids. */
    public static String compare(byte[] first, byte[] second) {
        PvmDirectory a=new PvmDirectory(first), b=new PvmDirectory(second);
        java.util.Map<Integer,Integer> left=a.index(), right=b.index();
        StringBuilder out=new StringBuilder("Σύγκριση PVM · αρχικός → δεύτερος");
        java.util.Set<Integer> ids=new java.util.LinkedHashSet<>(left.keySet());
        ids.addAll(right.keySet());
        for(int id:ids){
            out.append(String.format(Locale.ROOT,"\n%08X · ",id));
            Integer x=left.get(id), y=right.get(id);
            if(x==null || y==null){out.append(x==null?"μόνο στον δεύτερο":"μόνο στον αρχικό");continue;}
            int n=a.cellCount(x), m=b.cellCount(y);
            if(n<=0 || n!=m || !a.axis(a.fileOffset(x+4)).equals(b.axis(b.fileOffset(y+4)))
                    || !a.axis(a.fileOffset(x+8)).equals(b.axis(b.fileOffset(y+8)))){
                out.append("διαφορετικοί άξονες ή μη υποστηριζόμενη διάταξη");continue;
            }
            int changed=0, ax=a.fileOffset(x+12), by=b.fileOffset(y+12);
            for(int i=0;i<n;i++)if(a.data.get(ax+i)!=b.data.get(by+i))changed++;
            out.append(changed).append(" / ").append(n).append(" κελιά διαφέρουν");
        }
        return out.toString();
    }

    private java.util.Map<Integer,Integer> index(){
        describe(); // Validate the directory and referenced axes before indexing.
        int directory=data.getInt(8), count=data.getInt(directory), entries=data.getInt(directory+4);
        java.util.Map<Integer,Integer> result=new java.util.LinkedHashMap<>();
        for(int i=0;i<count;i++){
            int entry=entries+i*16;
            if(result.put(data.getInt(entry),entry)!=null)
                throw new IllegalArgumentException("Αμφίσημη ταυτότητα πίνακα PVM.");
        }
        return result;
    }

    private int cellCount(int entry){
        int x=fileOffset(entry+4), y=fileOffset(entry+8), at=fileOffset(entry+12);
        if((data.get(x+1)&255)!=0xc5 || (data.get(y+1)&255)!=0x1c)return 0;
        int n=(data.get(x)&255)*(data.get(y)&255);
        int directory=data.getInt(8), entries=data.getInt(directory+4), end=data.getInt(16);
        if(end>data.limit())return 0;
        for(int i=0;i<data.getInt(directory);i++){
            int row=entries+i*16;
            for(int field=4;field<=12;field+=4){
                int offset=fileOffset(row+field);
                if(offset>at && offset<end)end=offset;
            }
        }
        return end-at==n?n:0;
    }

    static String[] editableTables(byte[] bytes) {
        PvmDirectory map = new PvmDirectory(bytes);
        java.util.Map<Integer,String> labels = new java.util.LinkedHashMap<>();
        for (int entry : map.index().values()) {
            if (map.cellCount(entry) <= 0) continue;
            int address = map.fileOffset(entry + 12);
            String channel = String.format(Locale.ROOT, "%02X", map.data.get(entry + 3));
            String label = labels.get(address);
            labels.put(address, label == null ? channel : label + ", " + channel);
        }
        return labels.values().toArray(new String[0]);
    }

    static ByteBuffer cells(byte[] bytes, int selected) {
        PvmDirectory map = new PvmDirectory(bytes);
        java.util.Set<Integer> seen = new java.util.LinkedHashSet<>();
        for (int entry : map.index().values()) {
            int length = map.cellCount(entry);
            int address = map.fileOffset(entry + 12);
            if (length > 0 && seen.add(address) && seen.size() == selected + 1) {
                map.requireRange(address, length);
                return ByteBuffer.wrap(bytes, address, length).slice();
            }
        }
        throw new IllegalArgumentException("Άγνωστος πίνακας");
    }

    private String describe() {
        requireRange(0, 20);
        if (data.getInt(0) != 2) throw new IllegalArgumentException("Μη υποστηριζόμενη έκδοση PVM.");
        int directory = data.getInt(8);
        requireRange(directory, 8);
        int count = data.getInt(directory);
        if (count < 1 || count > 256) throw new IllegalArgumentException("Μη υποστηριζόμενος κατάλογος PVM.");
        int entries = data.getInt(directory + 4);
        requireRange(entries, 16 * count);
        StringBuilder out = new StringBuilder("Πίνακες PVM: ").append(count);
        for (int i = 0; i < count; i++) {
            int entry = entries + i * 16;
            int channel = data.get(entry + 3) & 255;
            requireRange(fileOffset(entry + 12), 1);
            String label = channel>=0xd0 && channel<=0xd3 ? "Fuel "+(channel-0xcf) :
                    channel==0x7c||channel==0x7d ? "Target AFR "+(channel-0x7b) :
                    channel==0x7e||channel==0x7f ? "Trim "+(channel-0x7d) : "Πίνακας";
            boolean tpsRpm=(data.get(fileOffset(entry+4)+1)&255)==0xc5 && (data.get(fileOffset(entry+8)+1)&255)==0x1c;
            out.append("\n\n").append(tpsRpm?"TPS × RPM · ":"").append(label);
            out.append(String.format(Locale.ROOT,"\nΠίνακας %d · ID %02X\n", i + 1, channel));
            out.append(axis(fileOffset(entry + 4))).append('\n');
            out.append(axis(fileOffset(entry + 8)));
        }
        return out.toString();
    }
}
