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
    private byte[] previousMap;

    private void rememberChange(byte[] before) {
        if (!java.util.Arrays.equals(before,referenceMap)) previousMap=before;
    }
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
                } else { setBusy(false); status.setText("USB permission denied or device changed."); }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                UsbDevice detached=intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if(detached!=null && selected!=null && detached.getDeviceId()==selected.getDeviceId()){
                    status.setText("PCV disconnected. Scan again to reconnect."); selected=null; stopping=true;getMap.setEnabled(false); query.setEnabled(false); record.setEnabled(false); stop.setEnabled(false);
                }
            }
        }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); usb=(UsbManager)getSystemService(USB_SERVICE);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(20),dp(16),dp(20),dp(18)); root.setBackgroundColor(Color.rgb(15,18,23)); scroll.addView(root);
        LinearLayout shell=new LinearLayout(this);shell.setOrientation(LinearLayout.VERTICAL);
        shell.setFitsSystemWindows(true);shell.setBackgroundColor(Color.rgb(15,18,23));
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(shell);
        TextView title=text(root,"PCV Control Center",30,0xfffafafa);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
        status=text(root,"USB OTG  ·  Disconnected",16,0xffb3beca);
        home=section(root);live=section(root);features=section(root);tables=section(root);footer=section(shell);footer.setPadding(dp(20),0,dp(20),dp(8));
        scan=button(home,"Connect via USB",v->scanDevices());
        button(home,"Live Data    ›",v->show(live));
        button(home,"Features   ›",v->show(features));
        button(home,"Tables   ›",v->show(tables));
        for(LinearLayout page:new LinearLayout[]{live,features,tables})button(page,"‹   Control Center",v->show(home));
        text(live,"Live Data",26,0xfff3f6f9);
        text(tables,"Tables",26,0xfff3f6f9);
        text(features,"Features",26,0xfff3f6f9);
        for(int i=0;i<featureNames.length;i++){
            final int choice=i;
            button(features,featureNames[i],v->{
                if(busy||selected==null){Toast.makeText(this,"Connect a PCV and wait for the current read to finish.",Toast.LENGTH_SHORT).show();return;}
                featureIndex=choice;requestQuery();
            });
        }
        text(features,"Warmup Fuel · unverified on firmware 1.8.5",14,0xffb3beca);
        LinearLayout transfers=section(footer);
        transfers.setOrientation(LinearLayout.HORIZONTAL);
        getMap=button(transfers,"Get Map",v->{
            if(!busy && selected!=null){
                capturedTables=null;
                snapshot=null;
                exportSnapshot.setEnabled(false);
                featureIndex=-2;
                requestQuery();
            }
        });
        Button send=button(transfers,"Send Map",v->{});
        for(Button action:new Button[]{getMap,send}){
            LinearLayout.LayoutParams half=new LinearLayout.LayoutParams(0,-2,1);
            half.setMargins(dp(3),dp(4),dp(3),0);
            action.setLayoutParams(half);
            action.setGravity(android.view.Gravity.CENTER);
        }
        getMap.setEnabled(false);send.setEnabled(false);
        text(footer,"Get Map reads device tables for JSON export.",14,0xffb3beca);
        button(live,"Select channels",v->chooseChannels());
        query=button(live,"Start live data",v->{featureIndex=-1;requestQuery();}); query.setEnabled(false);
        record=button(live,"Record to CSV",v->{
            if (selected == null || busy) return;
            Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv")
                    .putExtra(Intent.EXTRA_TITLE,"PCV-"+System.currentTimeMillis()+".csv");
            startActivityForResult(create, CREATE_LOG);
        });
        record.setEnabled(false);
        stop=button(live,"Stop",v->{stopping=true;stop.setEnabled(false);});
        stop.setEnabled(false);
        openMap=button(tables,"Open PVM map",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),72));
        compareMap=button(tables,"Compare with another PVM",v->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),73));
        compareMap.setEnabled(false);
        controlMode=new CheckBox(this);
        controlMode.setText("Alternate HID SET_REPORT transfer");
        controlMode.setTextColor(0xffb3beca); root.addView(controlMode); controlMode.setVisibility(View.GONE);
        details=text(live,"No device connected.",15,0xffb3beca); details.setTextIsSelectable(true);
        mapDetails=text(tables,"Open a PVM map to view its tables.",15,0xffd5e0e9);
        mapDetails.setTextIsSelectable(true);
        button(tables,"View RPM × TPS grid",v->{
            if (busy || referenceMap == null) {
                Toast.makeText(this,"Open a PVM map first.",Toast.LENGTH_SHORT).show();
                return;
            }
            String[] ids=PvmDirectory.editableTables(referenceMap);
            new android.app.AlertDialog.Builder(this).setTitle("Select table IDs")
                .setItems(ids,(dialog,index)->{
                    String first=ids[index].split(",")[0];
                    int id=Integer.parseInt(first,16);
                    String unit=id>=0xd0 && id<=0xd3 ? "Fuel (%)" :
                        id==0x7c || id==0x7d ? "Target AFR" : "Raw bytes";
                    TextView grid=new TextView(this);
                    grid.setTypeface(android.graphics.Typeface.MONOSPACE);
                    grid.setTextSize(13);
                    grid.setPadding(dp(12),dp(8),dp(12),dp(8));
                    grid.setText(PvmDirectory.comparisonGrid(referenceMap,index));
                    HorizontalScrollView horizontal=new HorizontalScrollView(this);
                    horizontal.addView(grid);
                    ScrollView vertical=new ScrollView(this);
                    vertical.addView(horizontal);
                    new android.app.AlertDialog.Builder(this).setTitle(unit+" · "+ids[index])
                        .setMessage("Comparison preview · verify against Control Center.")
                        .setView(vertical).setPositiveButton("Close",null).show();
                }).show();
        });
        button(tables,"Map Notes",v->{
            if (busy || referenceMap == null) {
                Toast.makeText(this,"Open a PVM map first.",Toast.LENGTH_SHORT).show();
                return;
            }
            String notes=PvmDirectory.notes(referenceMap);
            if(notes==null){status.setText("Unsupported map notes layout.");return;}
            EditText input=new EditText(this);
            input.setMinLines(3);
            input.setText(notes.replace("\r\n","\n"));
            android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
                .setTitle("Map Notes").setView(input).setNegativeButton("Cancel",null)
                .setPositiveButton("Apply",null).create();
            dialog.setOnShowListener(ignored->dialog.getButton(-1).setOnClickListener(apply->{
                try {
                    byte[] before=referenceMap.clone();
                    PvmDirectory.setNotes(referenceMap,input.getText().toString());
                    rememberChange(before);
                    status.setText("Map notes updated. Save a PVM copy to keep your changes.");
                    dialog.dismiss();
                } catch(IllegalArgumentException ex){input.setError(ex.getMessage());}
            }));
            dialog.show();
        });
        button(tables,"Edit PVM cells",v->{
            if (busy || referenceMap == null) return;
            String[] labels = PvmDirectory.editableTables(referenceMap);
            new android.app.AlertDialog.Builder(this).setTitle("Tables by shared data region · IDs")
                .setItems(labels,(dialog,index)->editCells(index,labels[index])).show();
        });
        button(tables,"Undo last map edit",v->{
            if(busy)return;
            if(previousMap==null){status.setText("No local edit to undo.");return;}
            referenceMap=previousMap;
            previousMap=null;
            status.setText("Last local map edit undone.");
        });
        button(tables,"Save PVM copy",v->{
            if (!busy && referenceMap != null) startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,"edited-map.pvm"),75);
        });
        button(tables,"Compare device tables with PVM",v->{
            if(busy)return;
            if(referenceMap==null || capturedTables==null){status.setText("Open a PVM and read device tables first.");return;}
            try{
                byte[] matched=PvmDirectory.applyCapturedTables(referenceMap,capturedTables);
                String comparison=PvmDirectory.compare(referenceMap,matched);
                new android.app.AlertDialog.Builder(this).setTitle("Open PVM → captured device tables")
                    .setMessage(comparison).setNegativeButton("Close",null)
                    .setPositiveButton("Use captured cells",(dialog,choice)->{
                        byte[] before=referenceMap;
                        referenceMap=matched;
                        rememberChange(before);
                        status.setText("Local PVM now uses captured table cells. Save a copy.");
                    }).show();
            }catch(IllegalArgumentException | org.json.JSONException e){status.setText("Cannot match device tables: "+e.getMessage());}
        });
        button(tables,"View device tables",v->{
            if(capturedTables==null){Toast.makeText(this,"Use Get Map first.",Toast.LENGTH_SHORT).show();return;}
            try{
                String[] labels=new String[capturedTables.length()];
                for(int i=0;i<labels.length;i++){
                    org.json.JSONObject t=capturedTables.getJSONObject(i);
                    int id=t.getInt("channel");
                    String name=id>=0xd0&&id<=0xd3?"Fuel "+(id-0xcf):id>=0xd4&&id<=0xd7?"Ignition "+(id-0xd3):
                        id==0x7c||id==0x7d?"Target AFR "+(id-0x7b):String.format(Locale.ROOT,"Channel %02X",id);
                    labels[i]="Position "+t.getInt("position")+" · "+name;
                }
                new android.app.AlertDialog.Builder(this).setTitle("PCV tables").setItems(labels,(dlg,index)->{
                    try{
                        org.json.JSONObject table=capturedTables.getJSONObject(index);
                        int width=table.getJSONObject("x").getJSONArray("rawValues").length();
                        org.json.JSONArray cells=table.getJSONArray("rawCells");
                        StringBuilder grid=new StringBuilder(labels[index]+"\nRaw cell values\n");
                        for(int cell=0;cell<cells.length();cell++){
                            if(cell%width==0)grid.append('\n');
                            grid.append(cells.getInt(cell)).append(' ');
                        }
                        mapDetails.setText(grid.toString());
                    }catch(org.json.JSONException e){mapDetails.setText(e.getMessage());}
                }).show();
            }catch(org.json.JSONException e){mapDetails.setText(e.getMessage());}
        });
        exportSnapshot=button(tables,"Export device tables (.json)",v->startActivityForResult(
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
        new android.app.AlertDialog.Builder(this).setTitle("Live channels")
                .setMultiChoiceItems(names,enabled,(dialog,i,value)->enabled[i]=value)
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Apply",(dialog,which)->{
                    java.util.List<PcvReadEngine.Channel> picked=new java.util.ArrayList<>();
                    for(int i=0;i<options.length;i++)if(enabled[i])picked.add(options[i]);
                    if(picked.isEmpty())Toast.makeText(this,"Select at least one channel.",Toast.LENGTH_SHORT).show();
                    else liveChannels=picked.toArray(new PcvReadEngine.Channel[0]);
                }).show();
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(LinearLayout root,String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(9),0,dp(13));root.addView(t);return t;}
    private Button button(LinearLayout root,String label,View.OnClickListener action){
        Button b=new Button(this);
        boolean primary=label.equals("Connect via USB") || label.equals("Start live data");
        android.graphics.drawable.GradientDrawable surface=new android.graphics.drawable.GradientDrawable();
        surface.setCornerRadius(dp(12));
        surface.setColor(primary?0xffab3027:0xff202630);
        surface.setStroke(dp(1),primary?0xffd85641:0xff37404d);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33ffffff),surface,null));
        b.setTextColor(new android.content.res.ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
            new int[]{0xff929baa,0xfff5f6f8}));
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setLetterSpacing(0);
        b.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));
        b.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.START);
        b.setPadding(dp(18),dp(6),dp(18),dp(6));
        b.setMinHeight(dp(50));
        b.setOnClickListener(action);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(3),0,dp(3));
        root.addView(b,params);
        return b;
    }
    private boolean isPcv(UsbDevice d){return d.getVendorId()==PcvProtocol.VID && d.getProductId()==PcvProtocol.PID;}
    private void scanDevices(){
        if(busy)return; selected=null; int matches=0; StringBuilder b=new StringBuilder();
        for(UsbDevice d:usb.getDeviceList().values()){
            b.append(String.format(Locale.US,"USB %04X:%04X  |  %d interfaces\n",d.getVendorId(),d.getProductId(),d.getInterfaceCount()));
            if(isPcv(d)){selected=d;matches++;}
            for(int i=0;i<d.getInterfaceCount();i++){UsbInterface f=d.getInterface(i);b.append("  Interface ").append(f.getId()).append(" class=").append(f.getInterfaceClass()).append('\n');for(int j=0;j<f.getEndpointCount();j++){UsbEndpoint e=f.getEndpoint(j);b.append(String.format(Locale.US,"    EP %02X, type %d, max %d bytes\n",e.getAddress(),e.getType(),e.getMaxPacketSize()));}}
        }
        if(matches!=1)selected=null;
        status.setText(matches==1?"PCV connected in normal mode.":matches>1?"Connect one PCV at a time.":"PCV not detected (10B6:0502).");
        details.setText(b.length()==0?"No USB device found.":b.toString());query.setEnabled(selected!=null); record.setEnabled(selected!=null);getMap.setEnabled(selected!=null);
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
                }catch(Exception e){runOnUiThread(()->status.setText("Could not save PVM."));return;}
                runOnUiThread(()->status.setText("PVM copy saved."));
            });
            return;
        }
        if(requestCode==74 && resultCode==RESULT_OK && data!=null && data.getData()!=null && snapshot!=null){
            final String content=snapshot;final android.net.Uri uri=data.getData();
            worker.submit(()->{try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new java.io.IOException();
                out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                runOnUiThread(()->status.setText("Device tables saved."));
            }catch(Exception e){runOnUiThread(()->status.setText("Could not save JSON."));}});
            return;
        }
        if((requestCode==72 || (requestCode==73 && referenceMap!=null)) && resultCode==RESULT_OK && data!=null && data.getData()!=null){
            final android.net.Uri uri=data.getData();
            setBusy(true);
            worker.submit(()->{
                String description;
                try(java.io.InputStream input=getContentResolver().openInputStream(uri);
                    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream()){
                    if(input==null)throw new java.io.IOException("Could not open file.");
                    byte[] buffer=new byte[8192];
                    int n;
                    while((n=input.read(buffer))!=-1){
                        if(bytes.size()+n>4*1024*1024)throw new java.io.IOException("PVM exceeds the 4 MiB limit.");
                        bytes.write(buffer,0,n);
                    }
                    byte[] contents=bytes.toByteArray();
                    if(requestCode==73)description=PvmDirectory.compare(referenceMap,contents);
                    else{
                        description=PvmDirectory.describe(contents);
                        referenceMap=contents;
                        previousMap=null;
                    }
                }catch(Exception e){description="Could not read PVM: "+e.getMessage();}
                final String message=description;
                runOnUiThread(()->{if(!isDestroyed()){status.setText("Local PVM map");mapDetails.setText(message);setBusy(false);}});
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
        String[] coordinates = PvmDirectory.cellCoordinates(referenceMap, table);
        int channel=Integer.parseInt(label.split(",")[0],16);
        String unit=channel>=0xd0 && channel<=0xd3 ? "Fuel (%)" :
            channel==0x7c || channel==0x7d ? "Target AFR" : "Raw byte";
        for (int i = 0; i < rows.length; i++)
            rows[i] = coordinates[i] + "     " + PvmDirectory.displayCell(channel,cells.get(i) & 255);
        new android.app.AlertDialog.Builder(this).setTitle(unit+" · ID " + label)
            .setItems(rows,(list,cell)->{
                android.widget.EditText value = new android.widget.EditText(this);
                value.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                value.setMaxLines(8);
                value.setText(PvmDirectory.displayCell(channel,cells.get(cell) & 255));
                value.selectAll();
                new android.app.AlertDialog.Builder(this).setTitle(coordinates[cell] + " · ID " + label)
                    .setMessage(unit + " · Enter a value or paste rows with tab-separated columns. Changes apply to every listed table ID.")
                    .setView(value).setNegativeButton("Cancel",null)
                    .setNeutralButton("Range tools",(dialog,which)->{
                        String[] actions={"Copy cells","Interpolate along TPS","Interpolate along RPM"};
                        new android.app.AlertDialog.Builder(this).setTitle("Range tools")
                            .setItems(actions,(menu,action)->new android.app.AlertDialog.Builder(this).setTitle("Select opposite corner")
                            .setItems(coordinates,(range,end)->{
                                if(action!=0) {
                                    try {
                                        byte[] before=referenceMap.clone();
                                        int count=PvmDirectory.interpolate(referenceMap,table,cell,end,action==1);
                                        rememberChange(before);
                                        status.setText(count+" local cells changed by interpolation.");
                                    } catch(IllegalArgumentException ex){status.setText(ex.getMessage());}
                                    return;
                                }
                                String text=PvmDirectory.copyCells(referenceMap,table,cell,end);
                                android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
                                clipboard.setPrimaryClip(ClipData.newPlainText("PCV table cells",text));
                                status.setText("Table selection copied.");
                            }).show()).show();
                    })
                    .setPositiveButton("Change",(dialog,ok)->{
                        try {
                            byte[] before=referenceMap.clone();
                            int count=PvmDirectory.pasteCells(referenceMap,table,cell,value.getText().toString());
                            rememberChange(before);
                            status.setText(count+" local cells updated. Save a PVM copy to keep your edits.");
                        } catch (IllegalArgumentException | ArithmeticException e) { status.setText("Invalid selection or value. Check the range and precision."); }
                    }).show();
            }).show();
    }
    private void setBusy(boolean value){busy=value;getMap.setEnabled(!value&&selected!=null);openMap.setEnabled(!value);compareMap.setEnabled(!value&&referenceMap!=null);if(!value)logDestination=null;record.setEnabled(!value&&selected!=null);stop.setEnabled(false);controlMode.setEnabled(!value);scan.setEnabled(!value);query.setEnabled(!value&&selected!=null);}
    private void requestQuery(){
        if(busy||selected==null)return; stopping=false; setBusy(true);
        if(usb.hasPermission(selected)){startQuery(selected);return;}
        try{Intent intent=new Intent(PERMISSION).setPackage(getPackageName());int flags=PendingIntent.FLAG_UPDATE_CURRENT;if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            usb.requestPermission(selected,PendingIntent.getBroadcast(this,1,intent,flags));}
        catch(Exception ex){status.setText("USB permission: "+ex.getMessage());setBusy(false);}
    }
    private void startQuery(UsbDevice d){
        setBusy(true); stop.setEnabled(featureIndex<0); status.setText("Checking USB protocol…");
        final android.net.Uri destination=logDestination; final StringBuilder trace=new StringBuilder();
        worker.submit(()->{try{PcvProtocol.Firmware fw=readFirmware(d,destination,trace);runOnUiThread(()->{if(isDestroyed())return;status.setText(selected==null?"PCV disconnected.": "PCV read finished · "+fw.version);details.setText("PCV reply matched route and command.\nCompatibility: "+(fw.compatibility<0?"Unknown":Long.toString(fw.compatibility))+"\nNo data written.\n"+trace);setBusy(false);});}
        catch(Exception ex){runOnUiThread(()->{if(isDestroyed())return;status.setText("Read failed: "+ex.getMessage());details.setText(trace.toString()+"\nERROR: "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage()));setBusy(false);});}});
    }
    private PcvProtocol.Firmware readFirmware(UsbDevice d, android.net.Uri destination, StringBuilder trace) throws Exception {
        if(!isPcv(d)||!usb.hasPermission(d))throw new Exception("Unsupported device.");
        UsbInterface f=null; UsbEndpoint in=null,out=null;
        for(int i=0;i<d.getInterfaceCount();i++){
            UsbInterface x=d.getInterface(i);if(x.getInterfaceClass()!=UsbConstants.USB_CLASS_HID)continue;
            UsbEndpoint a=null,b=null;for(int j=0;j<x.getEndpointCount();j++){UsbEndpoint e=x.getEndpoint(j);if(e.getType()!=UsbConstants.USB_ENDPOINT_XFER_INT||e.getMaxPacketSize()!=64)continue;if(e.getDirection()==UsbConstants.USB_DIR_IN)a=e;else b=e;}
            if(a!=null&&b!=null){if(f!=null)throw new Exception("Multiple candidate HID interfaces.");f=x;in=a;out=b;}
        }
        if(f==null)throw new Exception("Expected 64-byte HID IN/OUT endpoints missing. No command sent.");
        UsbDeviceConnection c=usb.openDevice(d);if(c==null)throw new Exception("Could not open USB device.");
        boolean claimed=false;
        try{
            claimed=c.claimInterface(f,true);if(!claimed)throw new Exception("Could not claim USB interface.");
            trace.append("HID claim OK\n");
            byte[] descriptor=new byte[1024];int length=c.controlTransfer(0x81,0x06,0x2200,f.getId(),descriptor,descriptor.length,1000);
            trace.append("Descriptor length: ").append(length).append("\n");
            if(length>0&&length<descriptor.length)trace.append(hex(descriptor,length)).append("\n");
            if(length<=0||length>=descriptor.length||!PcvProtocol.unnumberedDescriptor(java.util.Arrays.copyOf(descriptor,length)))throw new Exception("Unnumbered HID descriptor not confirmed. No PCV command sent.");
            PcvUsbTransport transport=new PcvUsbTransport(c,in,out);
            int route=1+new Random().nextInt(Integer.MAX_VALUE-1);
            PcvProtocol.Firmware result=transport.exchange(PcvProtocol.firmwareRequest(route),
                    report->PcvProtocol.parseFirmware(report,route),4000,trace);
            trace.append("Firmware reply verified at transport level.\n");
            PcvReadEngine.Framing framing = result.legacy185
                    ? PcvReadEngine.Framing.LEGACY_PCV : PcvReadEngine.Framing.POWER_CORE;
            trace.append("Channel framing: ").append(framing).append('\n');
            if(featureIndex==-2){
                if(!result.legacy185)throw new Exception("Firmware 1.8.5 required.");
                MapSnapshot reader=new MapSnapshot((address,count)->{
                    if(stopping || Thread.currentThread().isInterrupted())throw new InterruptedException("Stop");
                    return FeatureRead.read(transport,address&0x7fffffff,count,address<0,new StringBuilder()).array();
                });
                org.json.JSONObject map=reader.capture(FeatureRead.defaultTable(transport,trace));
                String json=map.toString();
                int n=map.getJSONArray("tables").length();
                runOnUiThread(()->{if(!isDestroyed()){capturedTables=map.optJSONArray("tables");snapshot=json;exportSnapshot.setEnabled(true);
                    mapDetails.setText("Last complete device read: "+n+" tables. JSON export available.");show(tables);}});
                return result;
            }
            if(featureIndex>=0){
                if(!result.legacy185)throw new Exception("Firmware 1.8.5 required.");
                String report=FeatureRead.inspect(transport,featureIndex,featureNames[featureIndex],trace);
                runOnUiThread(()->{if(!isDestroyed())new android.app.AlertDialog.Builder(this).setTitle("PCV configuration").setMessage(report).setPositiveButton("OK",null).show();});
                return result;
            }
            String latest="";
            try {
                PcvReadEngine.Channel[] basic={PcvReadEngine.Channel.RPM,PcvReadEngine.Channel.TPS};
                trace.append("\nBasic RPM/TPS request:\n");
                latest=readChannels(transport,basic,framing,trace,null);
                final String initial=latest;
                runOnUiThread(()->{if(!isDestroyed()&&selected!=null&&!stopping){status.setText("PCV basic channels");details.setText(initial);}});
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
                    runOnUiThread(()->{if(!isDestroyed()&&selected!=null&&!stopping){status.setText("Read PCV data");details.setText(display);}});
                    Thread.sleep(250);
                }while(!stopping && !Thread.currentThread().isInterrupted());
                }
            } catch(Exception e) {
                trace.append("Live request: ").append(e.getMessage()).append("\n");
            }
            if(!latest.isEmpty())trace.insert(0,"Last valid reply:\n"+latest+"\n");
            return result;
        }finally{if(claimed)c.releaseInterface(f);c.close();}
    }
    private java.io.BufferedWriter openLog(android.net.Uri destination,PcvReadEngine.Channel[] channels) throws java.io.IOException {
        java.io.OutputStream stream=getContentResolver().openOutputStream(destination,"wt");
        if(stream==null)throw new java.io.IOException("Could not open CSV");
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
