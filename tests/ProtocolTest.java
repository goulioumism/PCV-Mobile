import gr.pcvmobile.PcvProtocol;
import java.nio.*;
public class ProtocolTest {
 public static void main(String[] args) {
  byte[] q=PcvProtocol.firmwareRequest(0x12345678);
  byte[] expected={(byte)0x78,0x56,0x34,0x12,(byte)0xeb,0,6,0};
  for(int i=0;i<64;i++) if(q[i]!=(i<8?expected[i]:0))throw new AssertionError("request byte "+i);
  byte[] a=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x12345678).putShort((short)0xeb).putShort((short)14).put(new byte[]{0,2,14,1}).putInt(42).array();
  PcvProtocol.Firmware v=PcvProtocol.parseFirmware(a,0x12345678);
  if(v==null||!v.version.equals("1.14.2.0")||v.compatibility!=42)throw new AssertionError("parse");
  if(PcvProtocol.parseFirmware(a,1)!=null)throw new AssertionError("route");
  a[4]=0;if(PcvProtocol.parseFirmware(a,0x12345678)!=null)throw new AssertionError("command");
  if(!PcvProtocol.unnumberedDescriptor(new byte[]{(byte)0x81,2,(byte)0x91,2}))throw new AssertionError("descriptor");
  if(PcvProtocol.unnumberedDescriptor(new byte[]{(byte)0x85,1,(byte)0x81,2,(byte)0x91,2}))throw new AssertionError("numbered descriptor");
  // First actual response transcribed from the user's USB diagnostic screenshot.
  byte[] real=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
      .putInt(0x2F1F4C26).putShort((short)0xEB).putShort((short)12)
      .put(new byte[]{5,8,1,0,0,0}).putInt(0xA65C0000).array();
  PcvProtocol.Firmware old=PcvProtocol.parseFirmware(real,0x2F1F4C26);
  if(old==null||!old.version.equals("1.8.5 (unverified)")||old.compatibility!=-1)throw new AssertionError("real response");
  if(PcvProtocol.parseFirmware(real,0x12345678)!=null)throw new AssertionError("real route");
  real[4]=2; real[5]=0x21;
  if(PcvProtocol.parseFirmware(real,0x2F1F4C26)!=null)throw new AssertionError("unsolicited stream");
  real[4]=(byte)0xeb; real[5]=0; real[6]=11;
  if(PcvProtocol.parseFirmware(real,0x2F1F4C26)!=null)throw new AssertionError("invalid length");
  System.out.println("PASS: synthetic codec tests (request, response, route, command, HID report ID). No hardware test.");
 }
}
