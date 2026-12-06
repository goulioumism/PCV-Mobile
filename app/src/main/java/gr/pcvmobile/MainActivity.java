package gr.pcvmobile;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.graphics.Color;
import android.hardware.usb.*;
import android.os.*;
import android.view.View;
import android.widget.*;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final String PERMISSION = "gr.pcvmobile.USB_PERMISSION";
    private UsbManager usb;
    private TextView status, details;
    private Button scan, query, record, stop, openMap;
    private static final int CREATE_LOG = 71;
    private volatile boolean stopping;
    private Button compareMap;
    private byte[] referenceMap;
    private PcvReadEngine.Channel[] liveChannels=PcvReadEngine.defaultChannels();
    private android.net.Uri logDestination;
    private CheckBox controlMode;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean busy;
    private UsbDevice selected;
    private boolean registered;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (PERMISSION.equals(intent.getAction())) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (device != null && isPcv(device) && selected != null && selected.getDeviceId()==device.getDeviceId()
                        && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false) && usb.hasPermission(device)) {
                    startQuery(device);
                } else { setBusy(false); status.setText("Η άδεια USB δεν δόθηκε ή η συσκευή άλλαξε."); }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                UsbDevice detached=intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if(detached!=null && selected!=null && detached.getDeviceId()==selected.getDeviceId()){
                    status.setText("Αποσύνδεση PCV. Κάνε νέα αναζήτηση."); selected=null; stopping=true; query.setEnabled(false); record.setEnabled(false); stop.setEnabled(false);
                }
            }
        }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); usb=(UsbManager)getSystemService(USB_SERVICE);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(24),dp(40),dp(24),dp(24)); root.setBackgroundColor(Color.rgb(17,24,32)); scroll.addView(root); setContentView(scroll);
        text(root,"PCV MOBILE",28,0xff62d7b3); text(root,"Yamaha FZ8  ·  USB diagnostics",16,0xffb3beca);
        text(root,"0.8  /  ΜΟΝΟ ΑΝΑΓΝΩΣΗ",13,0xfff0bc78);
        status=text(root,"Σύνδεσε το PCV μέσω USB OTG με τον κινητήρα σβηστό.",19,0xfff3f6f9);
        scan=button(root,"Αναζήτηση USB",v->scanDevices());
        button(root,"Επιλογή ζωντανών καναλιών",v->chooseChannels());
        query=button(root,"Ανάγνωση PCV / Live 5 sec",v->requestQuery()); query.setEnabled(false);
        record=button(root,"Συνεχής καταγραφή σε CSV",v->{
            if (selected == null || busy) return;
            Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv")
                    .putExtra(Intent.EXTRA_TITLE,"PCV-"+System.currentTimeMillis()+".csv");
            startActivityForResult(create, CREATE_LOG);
        });
        record.setEnabled(false);
        stop=button(root,"Διακοπή καταγραφής",v->{stopping=true;stop.setEnabled(false);});
        stop.setEnabled(false);
        openMap=button(root,"Άνοιγμα χάρτη PVM",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),72));
        compareMap=button(root,"Σύγκριση με δεύτερο PVM",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),73));
        compareMap.setEnabled(false);
        controlMode=new CheckBox(this);
        controlMode.setText("Εναλλακτική αποστολή HID SET_REPORT");
        controlMode.setTextColor(0xffb3beca); root.addView(controlMode); controlMode.setVisibility(View.GONE);
        details=text(root,"Δεν έχει πραγματοποιηθεί σύνδεση.",15,0xffb3beca); details.setTextIsSelectable(true);
        text(root,"Αυτή η έκδοση δεν αλλάζει χάρτες, trims, Accel Pump, ανάφλεξη ή firmware. Η επικοινωνία USB έχει επιβεβαιωθεί σε PCV. Η ερμηνεία των δεδομένων παραμένει υπό έλεγχο.",14,0xfff0bc78);
        IntentFilter filter=new IntentFilter(PERMISSION); filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33) registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED); else registerReceiver(receiver,filter);
        registered=true;
    }
    private void chooseChannels(){
        if(busy)return;
        final PcvReadEngine.Channel[] options=PcvReadEngine.defaultChannels();
        boolean[] enabled=new boolean[options.length];
        String[] names=new String[options.length];
        for(int i=0;i<options.length;i++){
            names[i]=options[i].label;
            enabled[i]=java.util.Arrays.asList(liveChannels).contains(options[i]);
        }
        new android.app.AlertDialog.Builder(this).setTitle("Ζωντανά κανάλια")
                .setMultiChoiceItems(names,enabled,(dialog,i,value)->enabled[i]=value)
                .setNegativeButton("Άκυρο",null)
                .setPositiveButton("Εφαρμογή",(dialog,which)->{
                    java.util.List<PcvReadEngine.Channel> picked=new java.util.ArrayList<>();
                    for(int i=0;i<options.length;i++)if(enabled[i])picked.add(options[i]);
                    if(picked.isEmpty())Toast.makeText(this,"Χρειάζεται τουλάχιστον ένα κανάλι.",Toast.LENGTH_SHORT).show();
                    else liveChannels=picked.toArray(new PcvReadEngine.Channel[0]);
                }).show();
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(LinearLayout root,String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(9),0,dp(13));root.addView(t);return t;}
    private Button button(LinearLayout root,String label,View.OnClickListener action){Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setOnClickListener(action);root.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;}
    private boolean isPcv(UsbDevice d){return d.getVendorId()==PcvProtocol.VID && d.getProductId()==PcvProtocol.PID;}
    private void scanDevices(){
        if(busy)return; selected=null; int matches=0; StringBuilder b=new StringBuilder();
        for(UsbDevice d:usb.getDeviceList().values()){
            b.append(String.format(Locale.US,"USB %04X:%04X  |  %d interfaces\n",d.getVendorId(),d.getProductId(),d.getInterfaceCount()));
            if(isPcv(d)){selected=d;matches++;}
            for(int i=0;i<d.getInterfaceCount();i++){UsbInterface f=d.getInterface(i);b.append("  Interface ").append(f.getId()).append(" class=").append(f.getInterfaceClass()).append('\n');for(int j=0;j<f.getEndpointCount();j++){UsbEndpoint e=f.getEndpoint(j);b.append(String.format(Locale.US,"    EP %02X, type %d, max %d bytes\n",e.getAddress(),e.getType(),e.getMaxPacketSize()));}}
        }
        if(matches!=1)selected=null;
        status.setText(matches==1?"Εντοπίστηκε PCV σε normal mode.":matches>1?"Σύνδεσε μόνο ένα PCV.":"Δεν εντοπίστηκε PCV (10B6:0502).");
        details.setText(b.length()==0?"Δεν βρέθηκε συσκευή USB.":b.toString());query.setEnabled(selected!=null); record.setEnabled(selected!=null);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if((requestCode==72 || (requestCode==73 && referenceMap!=null)) && resultCode==RESULT_OK && data!=null && data.getData()!=null){
            final android.net.Uri uri=data.getData();
            setBusy(true);
            worker.submit(()->{
                String description;
                try(java.io.InputStream input=getContentResolver().openInputStream(uri);
                    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream()){
                    if(input==null)throw new java.io.IOException("Αποτυχία ανοίγματος.");
                    byte[] buffer=new byte[8192];
                    int n;
                    while((n=input.read(buffer))!=-1){
                        if(bytes.size()+n>4*1024*1024)throw new java.io.IOException("Όριο PVM 4 MiB.");
                        bytes.write(buffer,0,n);
                    }
                    byte[] contents=bytes.toByteArray();
                    if(requestCode==73)description=PvmDirectory.compare(referenceMap,contents);
                    else{
                        description=PvmDirectory.describe(contents);
                        referenceMap=contents;
                    }
                }catch(Exception e){description="Αποτυχία ανάγνωσης PVM: "+e.getMessage();}
                final String message=description;
                runOnUiThread(()->{if(!isDestroyed()){status.setText("Τοπικός χάρτης PVM");details.setText(message);setBusy(false);}});
            });
            return;
        }
        if(requestCode==CREATE_LOG && resultCode==RESULT_OK && data!=null && data.getData()!=null && selected!=null && !busy){
            logDestination=data.getData();
            requestQuery();
        }
    }
    private void setBusy(boolean value){busy=value;openMap.setEnabled(!value);compareMap.setEnabled(!value&&referenceMap!=null);if(!value)logDestination=null;record.setEnabled(!value&&selected!=null);stop.setEnabled(value&&logDestination!=null&&!stopping&&selected!=null);controlMode.setEnabled(!value);scan.setEnabled(!value);query.setEnabled(!value&&selected!=null);}
    private void requestQuery(){
        if(busy||selected==null)return; stopping=false; setBusy(true);
        if(usb.hasPermission(selected)){startQuery(selected);return;}
        try{Intent intent=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT;if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            usb.requestPermission(selected,PendingIntent.getBroadcast(this,1,intent,flags));}
        catch(Exception ex){status.setText("Άδεια USB: "+ex.getMessage());setBusy(false);}
    }
    private void startQuery(UsbDevice d){
        setBusy(true); status.setText("Έλεγχος πρωτοκόλλου USB…");
        final android.net.Uri destination=logDestination; final StringBuilder trace=new StringBuilder();
        worker.submit(()->{try{PcvProtocol.Firmware fw=readFirmware(d,destination,trace);runOnUiThread(()->{if(isDestroyed())return;status.setText(selected==null?"Αποσύνδεση PCV.": "Λήξη ανάγνωσης PCV · "+fw.version);details.setText("Απάντηση PCV επιβεβαιώθηκε από route και command.\nCompatibility: "+(fw.compatibility<0?"Άγνωστο":Long.toString(fw.compatibility))+"\nΔεν έγινε εγγραφή.\n"+trace);setBusy(false);});}
        catch(Exception ex){runOnUiThread(()->{if(isDestroyed())return;status.setText("Δεν επιβεβαιώθηκε επικοινωνία.");details.setText(trace.toString()+"\nERROR: "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage()));setBusy(false);});}});
    }
    private PcvProtocol.Firmware readFirmware(UsbDevice d, android.net.Uri destination, StringBuilder trace) throws Exception {
        if(!isPcv(d)||!usb.hasPermission(d))throw new Exception("Μη επιτρεπόμενη συσκευή.");
        UsbInterface f=null; UsbEndpoint in=null,out=null;
        for(int i=0;i<d.getInterfaceCount();i++){
            UsbInterface x=d.getInterface(i);if(x.getInterfaceClass()!=UsbConstants.USB_CLASS_HID)continue;
            UsbEndpoint a=null,b=null;for(int j=0;j<x.getEndpointCount();j++){UsbEndpoint e=x.getEndpoint(j);if(e.getType()!=UsbConstants.USB_ENDPOINT_XFER_INT||e.getMaxPacketSize()!=64)continue;if(e.getDirection()==UsbConstants.USB_DIR_IN)a=e;else b=e;}
            if(a!=null&&b!=null){if(f!=null)throw new Exception("Πολλαπλές υποψήφιες HID interfaces.");f=x;in=a;out=b;}
        }
        if(f==null)throw new Exception("Δεν βρέθηκαν αναμενόμενα HID endpoints IN/OUT 64 bytes. Δεν στάλθηκε εντολή.");
        UsbDeviceConnection c=usb.openDevice(d);if(c==null)throw new Exception("Αποτυχία openDevice.");
        boolean claimed=false;
        try{
            claimed=c.claimInterface(f,true);if(!claimed)throw new Exception("Αποτυχία claimInterface.");
            trace.append("HID claim OK\n");
            byte[] descriptor=new byte[1024];int length=c.controlTransfer(0x81,0x06,0x2200,f.getId(),descriptor,descriptor.length,1000);
            trace.append("Descriptor length: ").append(length).append("\n");
            if(length>0&&length<descriptor.length)trace.append(hex(descriptor,length)).append("\n");
            if(length<=0||length>=descriptor.length||!PcvProtocol.unnumberedDescriptor(java.util.Arrays.copyOf(descriptor,length)))throw new Exception("Δεν επιβεβαιώθηκε unnumbered HID descriptor. Δεν στάλθηκε εντολή PCV.");
            PcvUsbTransport transport=new PcvUsbTransport(c,in,out);
            int route=1+new Random().nextInt(Integer.MAX_VALUE-1);
            PcvProtocol.Firmware result=transport.exchange(PcvProtocol.firmwareRequest(route),
                    report->PcvProtocol.parseFirmware(report,route),4000,trace);
            trace.append("Firmware reply verified at transport level.\n");
            PcvReadEngine.Framing framing = result.legacy185
                    ? PcvReadEngine.Framing.LEGACY_PCV : PcvReadEngine.Framing.POWER_CORE;
            trace.append("Channel framing: ").append(framing).append('\n');
            String latest="";
            try {
                PcvReadEngine.Channel[] basic={PcvReadEngine.Channel.RPM,PcvReadEngine.Channel.TPS};
                trace.append("\nBasic RPM/TPS request:\n");
                latest=readChannels(transport,basic,framing,trace,null);
                final String initial=latest;
                runOnUiThread(()->{if(!isDestroyed()&&selected!=null&&!stopping){status.setText("PCV — βασικά κανάλια");details.setText(initial);}});
                trace.append("\nFull channel request:\n");
                PcvReadEngine.Channel[] full=liveChannels;
                long until=SystemClock.elapsedRealtime()+5000;
                try(java.io.BufferedWriter log = destination==null ? null : openLog(destination,full)){
                boolean first=true;
                do {
                    if(stopping || Thread.currentThread().isInterrupted())break;
                    StringBuilder transaction=first?trace:new StringBuilder();
                    try{latest=readChannels(transport,full,framing,transaction,log);}
                    catch(Exception failure){if(!first)trace.append(transaction);throw failure;}
                    first=false;
                    final String display=latest;
                    runOnUiThread(()->{if(!isDestroyed()&&selected!=null&&!stopping){status.setText("PCV — ανάγνωση δεδομένων");details.setText(display);}});
                    Thread.sleep(250);
                }while(destination!=null || SystemClock.elapsedRealtime()<until);
                }
            } catch(Exception e) {
                trace.append("Live request: ").append(e.getMessage()).append("\n");
            }
            if(!latest.isEmpty())trace.insert(0,"Τελευταία έγκυρη απάντηση (όχι συνεχής ενημέρωση):\n"+latest+"\n");
            return result;
        }finally{if(claimed)c.releaseInterface(f);c.close();}
    }
    private java.io.BufferedWriter openLog(android.net.Uri destination,PcvReadEngine.Channel[] channels) throws java.io.IOException {
        java.io.OutputStream stream=getContentResolver().openOutputStream(destination,"wt");
        if(stream==null)throw new java.io.IOException("Αποτυχία ανοίγματος CSV");
        java.io.BufferedWriter writer=new java.io.BufferedWriter(new java.io.OutputStreamWriter(stream,java.nio.charset.StandardCharsets.UTF_8));
        try {
            writer.write("timestamp_utc");
            for(PcvReadEngine.Channel channel:channels)writer.write(","+channel.name());
            writer.newLine();
            writer.flush();
            return writer;
        } catch(java.io.IOException failure){writer.close();throw failure;}
    }
    private String readChannels(PcvUsbTransport transport,PcvReadEngine.Channel[] order,PcvReadEngine.Framing framing,StringBuilder trace,java.io.BufferedWriter log) throws Exception {
        int route=1+new Random().nextInt(Integer.MAX_VALUE-1);
        byte[] request=PcvReadEngine.channelRequest(route,order,framing);
        PcvReadEngine.ReplyReader reader=new PcvReadEngine.ReplyReader(route,PcvReadEngine.GET_CHANNEL_STATUS,framing);
        byte[] payload=transport.exchange(request,reader::accept,3500,trace,framing);
        try{
            java.util.Map<PcvReadEngine.Channel,Double> values=PcvReadEngine.decodeChannels(order,payload);
            java.time.Instant timestamp=java.time.Instant.now();
            if(log!=null){
                log.write(timestamp.toString());
                for(PcvReadEngine.Channel channel:order)log.write(","+values.get(channel));
                log.newLine();
                log.flush();
            }
            return timestamp.toString()+"\n"+PcvReadEngine.format(values);
        }
        catch(IllegalArgumentException ex){throw new Exception(ex.getMessage()+"; RX="+hex(payload,payload.length));}
    }
    private static String hex(byte[] data,int count){StringBuilder s=new StringBuilder();for(int i=0;i<count;i++){if(i>0)s.append(' ');s.append(String.format(Locale.US,"%02X",data[i]&255));}return s.toString();}
    private int transfer(UsbDeviceConnection c, UsbEndpoint e, byte[] bytes,long timeout) throws Exception{
        UsbRequest request=new UsbRequest();try{
            if(!request.initialize(c,e))throw new Exception("USB request initialization failed.");
            ByteBuffer b=ByteBuffer.allocateDirect(bytes.length);if(e.getDirection()==UsbConstants.USB_DIR_OUT){b.put(bytes);b.flip();}
            if(!request.queue(b))throw new Exception("USB queue failed.");
            UsbRequest completed=c.requestWait(timeout);if(completed!=request)throw new Exception("Unexpected USB completion.");
            int n=b.position();if(e.getDirection()==UsbConstants.USB_DIR_IN){b.flip();b.get(bytes,0,n);}return n;
        }catch(TimeoutException ex){request.cancel();throw new Exception("USB timeout.");}finally{request.close();}
    }
    @Override protected void onDestroy(){if(registered)unregisterReceiver(receiver);worker.shutdownNow();super.onDestroy();}
}
