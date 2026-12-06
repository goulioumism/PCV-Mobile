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
    private LinearLayout home, live, features, tables, footer;
    private TextView mapDetails;
    private int featureIndex=-1;
    private final String[] featureNames={"Map Switch","Quickshifter","Rev Limiter","Rev X-tend","Start Fuel","Accel Pump","AutoTune","Launch Control","Speed Limiter"};
    private void show(LinearLayout page){
        for(LinearLayout p:new LinearLayout[]{home,live,features,tables})p.setVisibility(p==page?View.VISIBLE:View.GONE);
        footer.setVisibility(page==home?View.VISIBLE:View.GONE);
    }
    private LinearLayout section(LinearLayout root){
        LinearLayout p=new LinearLayout(this);p.setOrientation(LinearLayout.VERTICAL);root.addView(p);return p;
    }
    @Override public void onBackPressed(){
        if(home.getVisibility()!=View.VISIBLE){show(home);return;}
        super.onBackPressed();
    }
    private TextView status, details;
    private Button scan, query, record, stop, openMap;
    private static final int CREATE_LOG = 71;
    private volatile boolean stopping;
    private Button compareMap, getMap, exportSnapshot;
    private String snapshot;
    private org.json.JSONArray capturedTables;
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
                    status.setText("Αποσύνδεση PCV. Κάνε νέα αναζήτηση."); selected=null; stopping=true;getMap.setEnabled(false); query.setEnabled(false); record.setEnabled(false); stop.setEnabled(false);
                }
            }
        }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); usb=(UsbManager)getSystemService(USB_SERVICE);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(20),dp(16),dp(20),dp(18)); root.setBackgroundColor(Color.rgb(17,24,32)); scroll.addView(root);
        LinearLayout shell=new LinearLayout(this);shell.setOrientation(LinearLayout.VERTICAL);
        shell.setFitsSystemWindows(true);shell.setBackgroundColor(Color.rgb(17,24,32));
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(shell);
        text(root,"PCV  /  MOBILE",28,0xff65dcc6);
        status=text(root,"Yamaha FZ8 · USB OTG",16,0xffb3beca);
        home=section(root);live=section(root);features=section(root);tables=section(root);footer=section(shell);footer.setPadding(dp(20),0,dp(20),dp(8));
        scan=button(home,"Σύνδεση USB",v->scanDevices());
        button(home,"Live   ›",v->show(live));
        button(home,"Features   ›",v->show(features));
        button(home,"Tables   ›",v->show(tables));
        for(LinearLayout page:new LinearLayout[]{live,features,tables})button(page,"‹   Κεντρικό μενού",v->show(home));
        text(live,"Live",26,0xfff3f6f9);
        text(tables,"Tables",26,0xfff3f6f9);
        text(features,"Features",26,0xfff3f6f9);
        for(int i=0;i<featureNames.length;i++){
            final int choice=i;
            button(features,featureNames[i],v->{
                if(busy||selected==null){Toast.makeText(this,"Σύνδεσε το PCV και ολοκλήρωσε την τρέχουσα ανάγνωση.",Toast.LENGTH_SHORT).show();return;}
                featureIndex=choice;requestQuery();
            });
        }
        text(features,"Warmup Fuel · εκκρεμεί επιβεβαίωση για το 1.8.5",14,0xffb3beca);
        getMap=button(footer,"Get Map",v->{if(!busy && selected!=null){featureIndex=-2;requestQuery();}});
        Button send=button(footer,"Send Map",v->{});
        getMap.setEnabled(false);send.setEnabled(false);
        text(footer,"Get Map · Ανάγνωση πινάκων από το PCV σε JSON.",14,0xffb3beca);
        button(live,"Επιλογή ζωντανών καναλιών",v->chooseChannels());
        query=button(live,"Έναρξη Live",v->{featureIndex=-1;requestQuery();}); query.setEnabled(false);
        record=button(live,"Συνεχής καταγραφή σε CSV",v->{
            if (selected == null || busy) return;
            Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv")
                    .putExtra(Intent.EXTRA_TITLE,"PCV-"+System.currentTimeMillis()+".csv");
            startActivityForResult(create, CREATE_LOG);
        });
        record.setEnabled(false);
        stop=button(live,"Διακοπή",v->{stopping=true;stop.setEnabled(false);});
        stop.setEnabled(false);
        openMap=button(tables,"Άνοιγμα χάρτη PVM",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),72));
        compareMap=button(tables,"Σύγκριση με δεύτερο PVM",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),73));
        compareMap.setEnabled(false);
        controlMode=new CheckBox(this);
        controlMode.setText("Εναλλακτική αποστολή HID SET_REPORT");
        controlMode.setTextColor(0xffb3beca); root.addView(controlMode); controlMode.setVisibility(View.GONE);
        details=text(live,"Δεν έχει πραγματοποιηθεί σύνδεση.",15,0xffb3beca); details.setTextIsSelectable(true);
        mapDetails=text(tables,"Άνοιξε ένα αρχείο PVM.",15,0xffd5e0e9);
        mapDetails.setTextIsSelectable(true);
        button(tables,"Επεξεργασία κελιών PVM",v->{
            if (busy || referenceMap == null) return;
            String[] labels = PvmDirectory.editableTables(referenceMap);
            new android.app.AlertDialog.Builder(this).setTitle("Πίνακες ανά περιοχή δεδομένων · ID")
                .setItems(labels,(dialog,index)->editCells(index,labels[index])).show();
        });
        button(tables,"Αποθήκευση αντιγράφου PVM",v->{
            if (!busy && referenceMap != null) startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,"edited-map.pvm"),75);
        });
        button(tables,"Πίνακες από PCV",v->{
            if(capturedTables==null){Toast.makeText(this,"Χρειάζεται πρώτα Get Map.",Toast.LENGTH_SHORT).show();return;}
            try{
                String[] labels=new String[capturedTables.length()];
                for(int i=0;i<labels.length;i++){
                    org.json.JSONObject t=capturedTables.getJSONObject(i);
                    int id=t.getInt("channel");
                    String name=id>=0xd0&&id<=0xd3?"Fuel "+(id-0xcf):id>=0xd4&&id<=0xd7?"Ignition "+(id-0xd3):
                        id==0x7c||id==0x7d?"Target AFR "+(id-0x7b):String.format(Locale.ROOT,"Κανάλι %02X",id);
                    labels[i]="Θέση "+t.getInt("position")+" · "+name;
                }
                new android.app.AlertDialog.Builder(this).setTitle("Πίνακες PCV").setItems(labels,(dlg,index)->{
                    try{
                        org.json.JSONObject table=capturedTables.getJSONObject(index);
                        int width=table.getJSONObject("x").getJSONArray("rawValues").length();
                        org.json.JSONArray cells=table.getJSONArray("rawCells");
                        StringBuilder grid=new StringBuilder(labels[index]+"\nΤιμές αρχείου (raw)\n");
                        for(int cell=0;cell<cells.length();cell++){
                            if(cell%width==0)grid.append('\n');
                            grid.append(cells.getInt(cell)).append(' ');
                        }
                        mapDetails.setText(grid.toString());
                    }catch(org.json.JSONException e){mapDetails.setText(e.getMessage());}
                }).show();
            }catch(org.json.JSONException e){mapDetails.setText(e.getMessage());}
        });
        exportSnapshot=button(tables,"Αποθήκευση πινάκων USB (.json)",v->startActivityForResult(
            new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE,"pcv-tables.json"),74));
        exportSnapshot.setEnabled(false);
        show(home);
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
    private Button button(LinearLayout root,String label,View.OnClickListener action){Button b=new Button(this);b.setText(label);b.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.START);b.setPadding(dp(18),0,dp(18),0);b.setMinHeight(dp(52));b.setTextColor(0xffe6f2ef);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff263c44));b.setAllCaps(false);b.setOnClickListener(action);root.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;}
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
        details.setText(b.length()==0?"Δεν βρέθηκε συσκευή USB.":b.toString());query.setEnabled(selected!=null); record.setEnabled(selected!=null);getMap.setEnabled(selected!=null);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==75 && resultCode==RESULT_OK && data!=null && data.getData()!=null && referenceMap!=null){
            byte[] copy=referenceMap.clone();
            android.net.Uri uri=data.getData();
            worker.submit(()->{
                try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new java.io.IOException();
                    out.write(copy);
                }catch(Exception e){runOnUiThread(()->status.setText("Αποτυχία αποθήκευσης PVM."));return;}
                runOnUiThread(()->status.setText("Το αντίγραφο PVM αποθηκεύτηκε."));
            });
            return;
        }
        if(requestCode==74 && resultCode==RESULT_OK && data!=null && data.getData()!=null && snapshot!=null){
            final String content=snapshot;final android.net.Uri uri=data.getData();
            worker.submit(()->{try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new java.io.IOException();
                out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                runOnUiThread(()->status.setText("Αποθηκεύτηκαν οι πίνακες USB."));
            }catch(Exception e){runOnUiThread(()->status.setText("Αποτυχία αποθήκευσης JSON."));}});
            return;
        }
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
                runOnUiThread(()->{if(!isDestroyed()){status.setText("Τοπικός χάρτης PVM");mapDetails.setText(message);setBusy(false);}});
            });
            return;
        }
        if(requestCode==CREATE_LOG && resultCode==RESULT_OK && data!=null && data.getData()!=null && selected!=null && !busy){
            featureIndex=-1; logDestination=data.getData();
            requestQuery();
        }
    }
    private void editCells(int table, String label) {
        java.nio.ByteBuffer cells = PvmDirectory.cells(referenceMap, table);
        String[] rows = new String[cells.capacity()];
        for (int i = 0; i < rows.length; i++) rows[i] = (i + 1) + "     " + (cells.get(i) & 255);
        new android.app.AlertDialog.Builder(this).setTitle("Κελί · ακατέργαστη τιμή (ID " + label + ")")
            .setItems(rows,(list,cell)->{
                android.widget.EditText value = new android.widget.EditText(this);
                value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
                value.setText(Integer.toString(cells.get(cell) & 255));
                value.selectAll();
                new android.app.AlertDialog.Builder(this).setTitle("Κελί " + (cell+1) + " · ID " + label)
                    .setMessage("Τιμή byte 0–255 για όλους τους αναγραφόμενους πίνακες.")
                    .setView(value).setNegativeButton("Ακύρωση",null)
                    .setPositiveButton("Αλλαγή",(dialog,ok)->{
                        try {
                            int raw = Integer.parseInt(value.getText().toString());
                            if (raw < 0 || raw > 255) throw new NumberFormatException();
                            cells.put(cell,(byte)raw);
                            status.setText("Αλλαγή στο τοπικό PVM. Αποθήκευσε αντίγραφο.");
                        } catch (NumberFormatException e) { status.setText("Χρειάζεται ακέραιος 0–255."); }
                    }).show();
            }).show();
    }
    private void setBusy(boolean value){busy=value;getMap.setEnabled(!value&&selected!=null);openMap.setEnabled(!value);compareMap.setEnabled(!value&&referenceMap!=null);if(!value)logDestination=null;record.setEnabled(!value&&selected!=null);stop.setEnabled(false);controlMode.setEnabled(!value);scan.setEnabled(!value);query.setEnabled(!value&&selected!=null);}
    private void requestQuery(){
        if(busy||selected==null)return; stopping=false; setBusy(true);
        if(usb.hasPermission(selected)){startQuery(selected);return;}
        try{Intent intent=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT;if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            usb.requestPermission(selected,PendingIntent.getBroadcast(this,1,intent,flags));}
        catch(Exception ex){status.setText("Άδεια USB: "+ex.getMessage());setBusy(false);}
    }
    private void startQuery(UsbDevice d){
        setBusy(true); stop.setEnabled(featureIndex<0); status.setText("Έλεγχος πρωτοκόλλου USB…");
        final android.net.Uri destination=logDestination; final StringBuilder trace=new StringBuilder();
        worker.submit(()->{try{PcvProtocol.Firmware fw=readFirmware(d,destination,trace);runOnUiThread(()->{if(isDestroyed())return;status.setText(selected==null?"Αποσύνδεση PCV.": "Λήξη ανάγνωσης PCV · "+fw.version);details.setText("Απάντηση PCV επιβεβαιώθηκε από route και command.\nCompatibility: "+(fw.compatibility<0?"Άγνωστο":Long.toString(fw.compatibility))+"\nΔεν έγινε εγγραφή.\n"+trace);setBusy(false);});}
        catch(Exception ex){runOnUiThread(()->{if(isDestroyed())return;status.setText("Αποτυχία ανάγνωσης: "+ex.getMessage());details.setText(trace.toString()+"\nERROR: "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage()));setBusy(false);});}});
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
            if(featureIndex==-2){
                if(!result.legacy185)throw new Exception("Απαιτείται firmware 1.8.5.");
                MapSnapshot reader=new MapSnapshot((address,count)->{
                    if(stopping || Thread.currentThread().isInterrupted())throw new InterruptedException("Διακοπή");
                    return FeatureRead.read(transport,address&0x7fffffff,count,address<0,new StringBuilder()).array();
                });
                org.json.JSONObject map=reader.capture();
                String json=map.toString();
                int n=map.getJSONArray("tables").length();
                runOnUiThread(()->{if(!isDestroyed()){capturedTables=map.optJSONArray("tables");snapshot=json;exportSnapshot.setEnabled(true);
                    mapDetails.setText("Τελευταία πλήρης ανάγνωση PCV: "+n+" πίνακες. Διαθέσιμη εξαγωγή JSON.");show(tables);}});
                return result;
            }
            if(featureIndex>=0){
                if(!result.legacy185)throw new Exception("Απαιτείται firmware 1.8.5.");
                String report=FeatureRead.inspect(transport,featureIndex,featureNames[featureIndex],trace);
                runOnUiThread(()->{if(!isDestroyed())new android.app.AlertDialog.Builder(this).setTitle("Ρύθμιση PCV").setMessage(report).setPositiveButton("OK",null).show();});
                return result;
            }
            String latest="";
            try {
                PcvReadEngine.Channel[] basic={PcvReadEngine.Channel.RPM,PcvReadEngine.Channel.TPS};
                trace.append("\nBasic RPM/TPS request:\n");
                latest=readChannels(transport,basic,framing,trace,null);
                final String initial=latest;
                runOnUiThread(()->{if(!isDestroyed()&&selected!=null&&!stopping){status.setText("PCV — βασικά κανάλια");details.setText(initial);}});
                trace.append("\nFull channel request:\n");
                PcvReadEngine.Channel[] full=liveChannels;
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
                }while(!stopping && !Thread.currentThread().isInterrupted());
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
