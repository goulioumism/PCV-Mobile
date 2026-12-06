package gr.pcvmobile;

import android.hardware.usb.*;
import android.os.SystemClock;
import java.nio.*;
import java.util.concurrent.TimeoutException;
import java.util.Locale;

/** Read-only request/response transport. Keep an interrupt IN queued while
 * interrupt OUT is pending, as with a host HID reader. Never send map writes. */
final class PcvUsbTransport {
    private final UsbDeviceConnection conn;
    private final UsbEndpoint in,out;
    PcvUsbTransport(UsbDeviceConnection conn,UsbEndpoint in,UsbEndpoint out) {
        this.conn=conn; this.in=in; this.out=out;
    }

    interface Matcher<T> { T accept(byte[] report); }

    <T> T exchange(byte[] tx, Matcher<T> matcher, long timeoutMs, StringBuilder trace) throws Exception {
        return exchange(tx, matcher, timeoutMs, trace, PcvReadEngine.Framing.POWER_CORE);
    }

    <T> T exchange(byte[] tx, Matcher<T> matcher, long timeoutMs, StringBuilder trace,
                   PcvReadEngine.Framing framing) throws Exception {
        if(tx==null || tx.length!=64)throw new IllegalArgumentException("Expected 64-byte HID report.");
        ByteBuffer header=ByteBuffer.wrap(tx).order(ByteOrder.LITTLE_ENDIAN);
        int route=header.getInt();
        int cmd=Short.toUnsignedInt(header.getShort());
        int len=Short.toUnsignedInt(header.getShort());
        boolean configRead=framing==PcvReadEngine.Framing.LEGACY_PCV && (cmd==3 || cmd==6) && len==10 && header.getInt(8)>=0 && header.getInt(8)<=(cmd==3?0x8000:0x200000)-header.getShort(12) && header.getShort(12)>0 && header.getShort(12)<=44;
        if(route<=0 || !(configRead||(cmd==0xEB&&len==6)||(cmd==5&&len>framing.headerLength&&len<=framing.headerLength+32)))
            throw new IllegalArgumentException("Only firmware and channel-status reads permitted.");
        UsbRequest receive=new UsbRequest(),send=new UsbRequest();
        boolean rxPending=false,txPending=false,txDone=false;
        int rxReports=0,matchingRoute=0,rxShort=0;
        ByteBuffer rb=ByteBuffer.allocateDirect(64),tb=ByteBuffer.allocateDirect(64);
        tb.put(tx).flip();
        long deadline=SystemClock.elapsedRealtime()+timeoutMs;
        T result=null;
        trace.append(String.format(Locale.US,"TX cmd %04X route %08X: ",cmd,route)).append(hex(tx,Math.min(64,8+len-framing.headerLength))).append('\n');
        try {
            if(!receive.initialize(conn,in)||!send.initialize(conn,out))throw new Exception("USB initialize failed.");
            if(!receive.queue(rb))throw new Exception("IN queue failed.");
            rxPending=true;
            if(!send.queue(tb))throw new Exception("OUT queue failed.");
            txPending=true;
            while(SystemClock.elapsedRealtime()<deadline&&!Thread.currentThread().isInterrupted()){
                UsbRequest done;
                try {done=conn.requestWait(Math.max(1,deadline-SystemClock.elapsedRealtime()));}
                catch(TimeoutException e){break;}
                if(done==send) {
                    txPending=false;
                    int count=tb.position();
                    trace.append("OUT completed: ").append(count).append(" bytes\n");
                    if(count!=64)throw new Exception("OUT incomplete.");
                    txDone=true;
                } else if(done==receive) {
                    rxPending=false;
                    int n=rb.position();rxReports++;
                    if(n==64){
                        rb.flip();
                        byte[] report=new byte[64];rb.get(report);
                        int r=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN).getInt();
                        if(r==route) {
                            matchingRoute++;
                            trace.append("Matching route: ").append(hex(report,64)).append('\n');
                        } else if(rxReports<=2) {
                            trace.append("Other RX header: ").append(hex(report,8)).append('\n');
                        }
                        result=matcher.accept(report);
                    } else {rxShort++;}
                    if(result==null) {
                        rb.clear();
                        if(!receive.queue(rb))throw new Exception("IN requeue failed.");
                        rxPending=true;
                    }
                } else {
                    throw new Exception("Unexpected USB completion.");
                }
                if(txDone&&result!=null){
                    trace.append("Matched reply; RX reports=").append(rxReports).append('\n');
                    return result;
                }
            }
            throw new Exception((txDone?"IN timeout: no matching response":"OUT timeout: send not confirmed")
                +"; RX reports="+rxReports+", matching route="+matchingRoute+", short="+rxShort);
        } finally {
            // On failure the caller closes this connection before another exchange.
            if(rxPending)receive.cancel();
            if(txPending)send.cancel();
            receive.close();
            send.close();
        }
    }

    private static String hex(byte[] b,int n){
        StringBuilder s=new StringBuilder();
        for(int i=0;i<n;i++){if(i>0)s.append(' ');s.append(String.format(Locale.US,"%02X",b[i]&255));}
        return s.toString();
    }
}
