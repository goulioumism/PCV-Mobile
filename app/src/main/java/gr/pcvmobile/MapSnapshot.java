package gr.pcvmobile;

import java.nio.*;
import java.util.*;
import org.json.*;

final class MapSnapshot {
    interface Memory { byte[] read(int address,int count) throws Exception; }
    private final Memory memory;
    private final Map<Integer,byte[]> cache=new HashMap<>();
    private int total;
    MapSnapshot(Memory memory){this.memory=memory;}
    static ByteBuffer le(byte[] raw){return ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);}
    private byte[] get(int address,int n)throws Exception{
        long offset=address&0x7fffffffL;
        long limit=address<0?0x8000:0x200000;
        if(address==0 || n<=0 || n>16384 || offset+n>limit)throw new Exception(String.format(Locale.ROOT,"Invalid table range (address 0x%08X, length %d bytes).",address,n));
        byte[] existing=cache.get(address);
        if(existing!=null && existing.length>=n)return Arrays.copyOf(existing,n);
        total+=n;
        if(total>512*1024)throw new Exception("Map size limit exceeded.");
        byte[] data=new byte[n];
        for(int i=0;i<n;i+=44){
            int count=Math.min(44,n-i);
            byte[] part=memory.read(address+i,count);
            if(part.length!=count)throw new Exception("Incomplete read.");
            System.arraycopy(part,0,data,i,count);
        }
        cache.put(address,data);
        return data;
    }
    private JSONObject axis(int address)throws Exception{
        byte[] header=get(address,4);
        int n=header[0]&255, id=header[1]&255;
        if(n==0||n>94||(id!=0xc5 && id!=0x1c && id!=0x77))throw new Exception("Unsupported axis "+id);
        ByteBuffer b=le(get(address,4+n*2));
        JSONArray values=new JSONArray();
        for(int i=0;i<n;i++)values.put(Short.toUnsignedInt(b.getShort(4+i*2)));
        return new JSONObject().put("channel",id).put("rawValues",values);
    }
    private static int directoryPointer(int encoded)throws Exception{
        int offset=encoded & Integer.MAX_VALUE;
        if(offset<0x6000 || offset>0x67ff)throw new Exception(String.format(Locale.ROOT,"Invalid legacy directory pointer 0x%08X.",encoded));
        return offset | Integer.MIN_VALUE;
    }

    JSONObject capture(int defaultTable)throws Exception{
        if(defaultTable<0x5000 || defaultTable>0x6000)throw new Exception("Invalid default address table.");
        int list=directoryPointer(le(get(defaultTable,24)).getInt(4));
        ByteBuffer directory=le(get(list,8));
        int count=directory.getInt(), address=directory.getInt();
        if(count<1||count>100)throw new Exception("Invalid table count.");
        ByteBuffer headers=le(get(directoryPointer(address),count*16));
        JSONArray tables=new JSONArray();
        for(int i=0;i<count;i++){
            int flags=headers.getInt(),x=headers.getInt(),y=headers.getInt(),data=headers.getInt();
            if((flags&64)==0)continue;
            int channel=flags>>>24;
            if(!(channel>=0xd0 && channel<=0xd7 || channel>=0x7a && channel<=0x7f))
                throw new Exception("Unsupported table channel "+channel);
            JSONObject table=new JSONObject().put("position",flags&63).put("header",Integer.toUnsignedLong(flags)).put("channel",channel);
            JSONObject ax=axis(x | Integer.MIN_VALUE);table.put("x",ax);
            int cells=ax.getJSONArray("rawValues").length();
            if((flags&128)!=0){
                JSONObject ay=axis(y | Integer.MIN_VALUE);table.put("y",ay);cells*=ay.getJSONArray("rawValues").length();
            }
            JSONArray values=new JSONArray();
            for(byte v:get(data | Integer.MIN_VALUE,cells))values.put(v&255);
            tables.put(table.put("rawCells",values));
        }
        if(tables.length()==0)throw new Exception("Empty directory.");
        return new JSONObject().put("format","pcv-raw-tables-v1").put("firmware","1.8.5").put("tables",tables);
    }
}
