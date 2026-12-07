import gr.pcvmobile.PcvReadEngine;
import java.nio.*;
import java.util.*;
public class EngineTest {
    static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static byte[] report(int route,int command,int len,byte[] payload){
        return ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(route).putShort((short)command).putShort((short)len).put(payload).array();
    }
    public static void main(String[] args) {
        var legacy = PcvReadEngine.Framing.LEGACY_PCV;
        var basic = new PcvReadEngine.Channel[]{PcvReadEngine.Channel.RPM, PcvReadEngine.Channel.TPS};
        byte[] legacyRequest = PcvReadEngine.channelRequest(1, basic, legacy);
        check(Arrays.equals(Arrays.copyOfRange(legacyRequest, 4, 10),
                new byte[]{5, 0, 6, 0, 0x1c, (byte)0xc5}), "legacy request length");
        byte[] basicSample = {0, 0, 0, 0};
        var legacyReader = new PcvReadEngine.ReplyReader(1, 5, legacy);
        check(legacyReader.accept(report(9, 0x2102, 8, basicSample)) == null, "unrelated legacy traffic");
        check(Arrays.equals(legacyReader.accept(report(1, 5, 8, basicSample)), basicSample), "legacy reply");
        var order=PcvReadEngine.defaultChannels();
        byte[] request=PcvReadEngine.channelRequest(0x12345678,order);
        byte[] expected={0x78,0x56,0x34,0x12,5,0,13,0,0x1c,(byte)0xc5,(byte)0xe0,0x7c,0x7e,(byte)0x8e,(byte)0xc6};
        check(Arrays.equals(Arrays.copyOf(request,expected.length),expected),"request");
        byte[] sample=ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN).putShort((short)3500).putShort((short)75).putShort((short)1385).put((byte)140).putShort((short)-325).putInt(0x30).putShort((short)-125).array();
        var values=PcvReadEngine.decodeChannels(order,sample);
        check(values.get(PcvReadEngine.Channel.RPM)==3500&&values.get(PcvReadEngine.Channel.TPS)==7.5,"rpm tps");
        check(values.get(PcvReadEngine.Channel.AFR)==13.85&&values.get(PcvReadEngine.Channel.TRIM)==-3.25,"afr signed trim");
        check(values.get(PcvReadEngine.Channel.TPS_RATE)==-1.25&&values.get(PcvReadEngine.Channel.TARGET)==14.0,"roc target");
        var reader=new PcvReadEngine.ReplyReader(0x12345678,5);
        check(reader.accept(report(9,0x2102,6,new byte[0]))==null,"ignore CAN");
        check(reader.accept(report(0x12345678,0xeb,6,new byte[0]))==null,"ignore wrong command");
        check(Arrays.equals(reader.accept(report(0x12345678,5,21,sample)),sample),"reply match");
        var multi=new PcvReadEngine.ReplyReader(1,5);
        byte[] payload=new byte[80];for(int i=0;i<80;i++)payload[i]=(byte)i;
        check(multi.accept(report(1,5,86,Arrays.copyOf(payload,56)))==null,"partial");
        byte[] more=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(1).put(payload,56,24).array();
        check(Arrays.equals(multi.accept(more),payload),"continuation");
        try{PcvReadEngine.decodeChannels(order,new byte[14]);throw new AssertionError("bad length accepted");}catch(IllegalArgumentException expectedError){}
        System.out.println("PASS: channel request, numeric scaling, route/command, multipart, wrong length (synthetic).");
    }
}
