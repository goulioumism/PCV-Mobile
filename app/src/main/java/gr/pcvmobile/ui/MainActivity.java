package gr.pcvmobile.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import gr.pcvmobile.map.DeviceMapIO;
import gr.pcvmobile.map.MapOps;
import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.PvmFile;
import gr.pcvmobile.pcv.Channels;
import gr.pcvmobile.pcv.LiveSampler;
import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.HidFrame;
import gr.pcvmobile.usb.UsbHidLink;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private static final String ACTION_USB_PERMISSION = "gr.pcvmobile.USB_PERMISSION";
    private static final int REQ_OPEN_PVM = 1, REQ_SAVE_PVM = 2, REQ_EXPORT_LOG = 3, REQ_EXPORT_CSV = 4, REQ_EXPORT_FRAM = 5;

    private static final int BG = 0xFF0B0F12, PANEL = 0xFF151B20, ACCENT = 0xFF00B8D4, TEXT = 0xFFECEFF1, DIM = 0xFF90A4AE, WARN = 0xFFFFB300, BAD = 0xFFFF5252, GOOD = 0xFF69F0AE;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private UsbManager usb;

    // connection
    private volatile UsbHidLink link;
    private volatile PcvClient client;
    private final LiveSampler sampler = new LiveSampler();
    private String deviceSummary = "";

    // live
    private volatile boolean liveRunning;
    private Thread liveThread;
    private volatile LiveSampler.Sample lastSample;
    private FileWriter csv;
    private File csvFile;

    // map
    private PcvMap map;
    private PcvMap deviceMap;
    /** Each undo step = list of (block, previous bytes). */
    private final Deque<List<Object[]>> undo = new ArrayDeque<>();
    private byte[] pendingFramDump;

    // ui
    private TextView status;
    private Button connectBtn;
    private final List<Button> tabButtons = new ArrayList<>();
    private final List<View> panes = new ArrayList<>();
    private int currentTab;
    private LinearLayout liveBig, liveList;
    private Button liveBtn, recordBtn;
    private Spinner tableSpinner;
    private TextView mapInfo, selInfo;
    private TableView tableView;
    private TextView deviceText;
    private TextView logText;
    private final StringBuilder logBuf = new StringBuilder();
    private boolean traceIo;
    private AlertDialog busyDialog;

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, f);
        log("PCV Mobile " + versionName() + " started");
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent i) {
        if (i != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (UsbHidLink.isPcv(d) && client == null) connect(d);
        }
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        stopLive();
        disconnect("App closed");
        io.shutdownNow();
        super.onDestroy();
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (ACTION_USB_PERMISSION.equals(i.getAction())) {
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && d != null) connect(d);
                else setStatus("USB permission denied", BAD);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())) {
                if (UsbHidLink.isPcv(d)) disconnect("PCV unplugged");
            }
        }
    };

    // ------------------------------------------------------------ UI build

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout top = row();
        top.setPadding(dp(12), dp(10), dp(8), dp(6));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = label("PCV Mobile", 20, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        status = label("Not connected", 13, DIM);
        titles.addView(title);
        titles.addView(status);
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        connectBtn = button("Connect", v -> {
            if (client == null) findAndConnect();
            else disconnect("Disconnected");
        });
        top.addView(connectBtn);
        root.addView(top);

        LinearLayout tabs = row();
        String[] names = {"Live", "Map", "Device", "Log"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            Button t = button(names[i], v -> showTab(idx));
            tabButtons.add(t);
            tabs.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(tabs);

        FrameLayout content = new FrameLayout(this);
        panes.add(buildLivePane());
        panes.add(buildMapPane());
        panes.add(buildDevicePane());
        panes.add(buildLogPane());
        for (View p : panes) content.addView(p, new FrameLayout.LayoutParams(-1, -1));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        showTab(0);
    }

    private void showTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < panes.size(); i++) {
            panes.get(i).setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabButtons.get(i).setTextColor(i == idx ? ACCENT : DIM);
        }
        if (idx == 3) refreshLog();
    }

    private View buildLivePane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout bar = row();
        liveBtn = button("Start live", v -> {
            if (liveRunning) stopLive();
            else startLive();
        });
        recordBtn = button("Record", v -> toggleRecord());
        bar.addView(liveBtn);
        bar.addView(recordBtn);
        bar.addView(button("Export CSV", v -> exportCsv()));
        p.addView(bar);
        TextView warn = label("Read live data with the bike stationary or let a passenger watch. Never operate the phone while riding.", 12, WARN);
        warn.setPadding(0, dp(4), 0, dp(6));
        p.addView(warn);
        ScrollView sv = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        liveBig = new LinearLayout(this);
        liveBig.setOrientation(LinearLayout.VERTICAL);
        liveList = new LinearLayout(this);
        liveList.setOrientation(LinearLayout.VERTICAL);
        inner.addView(liveBig);
        inner.addView(liveList);
        sv.addView(inner);
        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        rebuildLiveViews();
        return p;
    }

    private View buildMapPane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(4), 0, dp(4), 0);
        p.addView(hscroll(
                button("Read PCV", v -> readMapFromDevice()),
                button("Open .pvm", v -> openPvm()),
                button("Save .pvm", v -> savePvm()),
                button("Send to PCV", v -> sendMapToDevice()),
                button("Notes", v -> editNotes())));
        LinearLayout sel = row();
        tableSpinner = new Spinner(this);
        tableSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> a, View v, int pos, long id) { selectTable(pos); }

            @Override
            public void onNothingSelected(AdapterView<?> a) {}
        });
        sel.addView(tableSpinner, new LinearLayout.LayoutParams(0, -2, 1));
        p.addView(sel);
        mapInfo = label("No map loaded. Read it from the PCV or open a .pvm file.", 12, DIM);
        p.addView(mapInfo);
        selInfo = label("", 12, TEXT);
        p.addView(selInfo);
        ScrollView sv = new ScrollView(this);
        tableView = new TableView(this);
        tableView.setListener(this::updateSelInfo);
        sv.addView(tableView);
        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        p.addView(hscroll(
                button("−5", v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), -5 * t.step()))),
                button("−1", v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), -t.step()))),
                button("+1", v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), t.step()))),
                button("+5", v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), 5 * t.step()))),
                button("Set…", v -> askNumber("Set selected cells to", n -> edit(t -> MapOps.set(t, s0(), s1(), s2(), s3(), n)))),
                button("±%…", v -> askNumber("Change selected cells by percent of their value", n -> edit(t -> MapOps.scale(t, s0(), s1(), s2(), s3(), n)))),
                button("Smooth", v -> edit(t -> MapOps.interpolate(t, s0(), s1(), s2(), s3()))),
                button("All", v -> tableView.selectAll()),
                button("Undo", v -> undo()),
                button("Copy to…", v -> copyTableTo()),
                button("Accept trims", v -> acceptTrims()),
                button("Reset trims", v -> resetTrims())));
        return p;
    }

    private View buildDevicePane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(8), dp(4), dp(8), dp(4));
        p.addView(hscroll(
                button("Refresh info", v -> refreshDeviceInfo()),
                button("Probe channels", v -> probeChannels()),
                button("Full FRAM backup", v -> framBackup()),
                button("Backups folder", v -> showBackups())));
        ScrollView sv = new ScrollView(this);
        deviceText = label("Connect the PCV with a USB OTG cable, ignition on, engine off.", 14, TEXT);
        deviceText.setTypeface(Typeface.MONOSPACE);
        deviceText.setTextIsSelectable(true);
        sv.addView(deviceText);
        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        return p;
    }

    private View buildLogPane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(8), dp(4), dp(8), dp(4));
        p.addView(hscroll(
                button("Export log", v -> exportLog()),
                button("Clear", v -> {
                    synchronized (logBuf) { logBuf.setLength(0); }
                    refreshLog();
                }),
                button("USB trace: off", v -> {
                    traceIo = !traceIo;
                    ((Button) v).setText(traceIo ? "USB trace: on" : "USB trace: off");
                    if (client != null) client.setTraceIo(traceIo);
                })));
        ScrollView sv = new ScrollView(this);
        logText = label("", 11, TEXT);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        sv.addView(logText);
        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        return p;
    }

    // ------------------------------------------------------------ connection

    private void findAndConnect() {
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (!UsbHidLink.isPcv(d)) continue;
            if (usb.hasPermission(d)) {
                connect(d);
            } else {
                Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                usb.requestPermission(d, PendingIntent.getBroadcast(this, 0, i, flags));
                setStatus("Waiting for USB permission…", WARN);
            }
            return;
        }
        setStatus("No PCV found (USB 10B6:0502). Check the OTG cable.", BAD);
    }

    private void connect(UsbDevice d) {
        if (client != null) return;
        setStatus("Connecting…", WARN);
        io.execute(() -> {
            try {
                final UsbHidLink[] holder = new UsbHidLink[1];
                PcvClient c = new PcvClient(r -> {
                    UsbHidLink l = holder[0];
                    if (l == null) throw new IOException("Not connected");
                    l.send(r);
                }, this::log);
                c.setTraceIo(traceIo);
                holder[0] = new UsbHidLink(usb, d, new UsbHidLink.Listener() {
                    @Override
                    public void onMessage(HidFrame.Message m) { c.onMessage(m); }

                    @Override
                    public void onFatal(String reason) { main.post(() -> disconnect(reason)); }
                });
                link = holder[0];
                client = c;
                log("USB link open");
                String info = readDeviceInfo(c);
                sampler.probe(c, this::log);
                main.post(() -> {
                    rebuildLiveViews();
                    connectBtn.setText("Disconnect");
                    setStatus("Connected · " + deviceSummary, GOOD);
                    deviceText.setText(info);
                });
            } catch (Exception e) {
                log("Connect failed: " + e.getMessage());
                main.post(() -> disconnect("Connect failed: " + e.getMessage()));
            }
        });
    }

    private void disconnect(String why) {
        stopLive();
        PcvClient c = client;
        UsbHidLink l = link;
        client = null;
        link = null;
        if (c != null) c.close();
        if (l != null) {
            new Thread(l::close).start();
        }
        if (connectBtn != null) connectBtn.setText("Connect");
        setStatus(why, why.startsWith("Connect failed") || why.contains("unplugged") ? BAD : DIM);
        log(why);
    }

    private PcvClient requireClient() {
        PcvClient c = client;
        if (c == null) toast("Connect the PCV first");
        return c;
    }

    private String readDeviceInfo(PcvClient c) {
        StringBuilder s = new StringBuilder();
        String fw = "?";
        try {
            PcvClient.FirmwareInfo f = c.firmware();
            fw = f.versionString();
            s.append("Firmware      ").append(fw).append('\n');
            if (f.compatibility >= 0) s.append("Compatibility ").append(f.compatibility).append('\n');
        } catch (IOException e) {
            s.append("Firmware      (").append(e.getMessage()).append(")\n");
        }
        try {
            byte[] sn = c.readFlash(0x6110, 16);
            s.append("Serial        ").append(ascii(sn)).append('\n');
        } catch (IOException e) {
            s.append("Serial        (").append(e.getMessage()).append(")\n");
        }
        try {
            byte[] id = c.readFlash(0x20000, 22);
            s.append("Map part no.  ").append(ascii(java.util.Arrays.copyOfRange(id, 4, 20))).append('\n');
        } catch (IOException e) {
            s.append("Map part no.  (").append(e.getMessage()).append(")\n");
        }
        try {
            long[] bi = c.bootInfo();
            s.append("Boot info    ");
            for (long w : bi) s.append(String.format(Locale.US, " %X", w));
            s.append('\n');
        } catch (IOException e) {
            s.append("Boot info     (").append(e.getMessage()).append(")\n");
        }
        deviceSummary = "firmware " + fw;
        return s.toString();
    }

    private void refreshDeviceInfo() {
        PcvClient c = requireClient();
        if (c == null) return;
        io.execute(() -> {
            String info = readDeviceInfo(c);
            main.post(() -> deviceText.setText(info));
        });
    }

    private void probeChannels() {
        PcvClient c = requireClient();
        if (c == null) return;
        boolean was = liveRunning;
        stopLive();
        io.execute(() -> {
            try {
                sampler.probe(c, this::log);
                StringBuilder s = new StringBuilder("Live channels reported by this PCV:\n");
                for (LiveSampler.Active a : sampler.active()) {
                    s.append(String.format(Locale.US, "  %02X %-18s %d byte%s\n", a.def.id, a.def.name, a.size, a.size == 1 ? "" : "s"));
                }
                main.post(() -> {
                    deviceText.setText(s.toString());
                    rebuildLiveViews();
                    if (was) startLive();
                });
            } catch (IOException e) {
                fail("Probe", e);
            }
        });
    }

    // ------------------------------------------------------------ live

    private final List<TextView[]> liveViews = new ArrayList<>();

    private void rebuildLiveViews() {
        if (liveBig == null) return;
        liveBig.removeAllViews();
        liveList.removeAllViews();
        liveViews.clear();
        List<LiveSampler.Active> act = sampler.active();
        if (act.isEmpty()) {
            liveBig.addView(label("Connect to see live data.", 14, DIM));
            return;
        }
        int[] big = {Channels.RPM, Channels.TPS, Channels.AFR1, Channels.TARGET_AFR1, Channels.TRIM1};
        LinearLayout r1 = row();
        for (int id : big) {
            int idx = sampler.indexOf(id);
            if (idx < 0) continue;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setBackgroundColor(PANEL);
            cell.setPadding(dp(6), dp(6), dp(6), dp(6));
            TextView name = label(act.get(idx).def.label, 11, DIM);
            TextView val = label("–", 26, TEXT);
            val.setTypeface(Typeface.DEFAULT_BOLD);
            cell.addView(name);
            cell.addView(val);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            r1.addView(cell, lp);
            liveViews.add(new TextView[]{val, null, tvTag(idx)});
        }
        liveBig.addView(r1);
        for (int i = 0; i < act.size(); i++) {
            LiveSampler.Active a = act.get(i);
            LinearLayout r = row();
            r.setPadding(dp(4), dp(3), dp(4), dp(3));
            TextView name = label(a.def.label, 14, DIM);
            TextView val = label("–", 14, TEXT);
            val.setTypeface(Typeface.MONOSPACE);
            val.setGravity(Gravity.END);
            r.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            r.addView(val, new LinearLayout.LayoutParams(0, -2, 1));
            liveList.addView(r);
            liveViews.add(new TextView[]{val, null, tvTag(i)});
        }
    }

    private TextView tvTag(int idx) {
        TextView t = new TextView(this);
        t.setTag(idx);
        return t;
    }

    private void startLive() {
        PcvClient c = requireClient();
        if (c == null || liveRunning) return;
        if (sampler.active().isEmpty()) {
            toast("No live channels found");
            return;
        }
        liveRunning = true;
        liveBtn.setText("Stop live");
        liveThread = new Thread(() -> {
            int failures = 0;
            while (liveRunning) {
                long t0 = System.currentTimeMillis();
                try {
                    LiveSampler.Sample s = sampler.poll(c);
                    failures = 0;
                    lastSample = s;
                    writeCsv(s);
                    main.post(() -> showSample(s));
                } catch (IOException e) {
                    if (++failures == 5) log("Live data: " + e.getMessage());
                    if (failures > 20) {
                        liveRunning = false;
                        main.post(() -> {
                            liveBtn.setText("Start live");
                            setStatus("Live data stopped: " + e.getMessage(), BAD);
                        });
                    }
                }
                long dt = 100 - (System.currentTimeMillis() - t0);
                if (dt > 0) try { Thread.sleep(dt); } catch (InterruptedException e) { break; }
            }
        }, "pcv-live");
        liveThread.start();
    }

    private void stopLive() {
        liveRunning = false;
        if (liveThread != null) liveThread.interrupt();
        liveThread = null;
        if (liveBtn != null) liveBtn.setText("Start live");
        closeCsv();
        if (recordBtn != null) recordBtn.setText("Record");
    }

    private void showSample(LiveSampler.Sample s) {
        List<LiveSampler.Active> act = sampler.active();
        for (TextView[] v : liveViews) {
            int idx = (Integer) v[2].getTag();
            if (idx >= s.raw.length) continue;
            Channels.Def d = act.get(idx).def;
            String txt = d.format(s.raw[idx]);
            if (d.kind == Channels.Kind.NUMBER && !d.unit.isEmpty()) txt += " " + d.unit;
            if ((d.id == Channels.AFR1 || d.id == Channels.AFR2) && s.raw[idx] == 0) txt = "no sensor";
            v[0].setText(txt);
        }
        updateLiveCursor(s);
    }

    private void updateLiveCursor(LiveSampler.Sample s) {
        PcvMap.Table t = tableView.table();
        if (t == null) return;
        int ri = sampler.indexOf(t.y.channel()), ci = sampler.indexOf(t.x.channel());
        if (ri < 0 || ci < 0) {
            tableView.setLive(-1, -1);
            return;
        }
        tableView.setLive(axisPos(t.y, s.raw[ri]), axisPos(t.x, s.raw[ci]));
    }

    private static float axisPos(PcvMap.Axis a, long v) {
        int n = a.count();
        if (v <= a.value(0)) return 0;
        for (int i = 1; i < n; i++) {
            if (v <= a.value(i)) {
                double f = (double) (v - a.value(i - 1)) / Math.max(1, a.value(i) - a.value(i - 1));
                return (float) (i - 1 + f);
            }
        }
        return n - 1;
    }

    private void toggleRecord() {
        if (csv != null) {
            closeCsv();
            recordBtn.setText("Record");
            toast("Recording saved: " + csvFile.getName());
            return;
        }
        if (!liveRunning) startLive();
        if (!liveRunning) return;
        try {
            File dir = new File(getExternalFilesDir(null), "logs");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            csvFile = new File(dir, "pcv-" + stamp() + ".csv");
            FileWriter w = new FileWriter(csvFile);
            StringBuilder h = new StringBuilder("time_ms");
            for (LiveSampler.Active a : sampler.active()) h.append(',').append(a.def.name);
            w.write(h.append('\n').toString());
            csv = w;
            recordBtn.setText("Stop rec");
        } catch (IOException e) {
            fail("Record", e);
        }
    }

    private synchronized void writeCsv(LiveSampler.Sample s) {
        if (csv == null) return;
        StringBuilder b = new StringBuilder().append(s.timeMs);
        List<LiveSampler.Active> act = sampler.active();
        for (int i = 0; i < s.raw.length; i++) b.append(',').append(act.get(i).def.format(s.raw[i]));
        try {
            csv.write(b.append('\n').toString());
        } catch (IOException e) {
            closeCsv();
        }
    }

    private synchronized void closeCsv() {
        if (csv != null) {
            try { csv.close(); } catch (IOException ignored) { }
            csv = null;
        }
    }

    private void exportCsv() {
        if (csvFile == null || !csvFile.exists()) {
            toast("Record a log first");
            return;
        }
        createDocument(REQ_EXPORT_CSV, "text/csv", csvFile.getName());
    }

    // ------------------------------------------------------------ map

    private void setMap(PcvMap m, String source) {
        map = m;
        map.sourceName = source;
        undo.clear();
        List<String> names = new ArrayList<>();
        for (PcvMap.Table t : m.tables) {
            List<PcvMap.Table> sh = m.tablesUsing(t.block);
            String n = t.name();
            if (sh.size() > 1) n += "  (shared ×" + sh.size() + ")";
            names.add(n);
        }
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        tableSpinner.setAdapter(ad);
        selectTable(0);
        showTab(1);
    }

    private void selectTable(int pos) {
        if (map == null || pos < 0 || pos >= map.tables.size()) return;
        PcvMap.Table t = map.tables.get(pos);
        tableView.setTable(t);
        PcvMap.Table cmp = null;
        if (deviceMap != null) {
            for (PcvMap.Table d : deviceMap.tables) if (d.id == t.id && d.cells() == t.cells()) cmp = d;
        }
        tableView.setCompare(cmp);
        List<PcvMap.Table> sh = map.tablesUsing(t.block);
        String shared = sh.size() > 1 ? " · same memory as " + (sh.size() - 1) + " other table(s): editing one edits all" : "";
        mapInfo.setText(String.format(Locale.US, "%s · %s · %d×%d (%s × %s) · unit %s%s%s",
                map.sourceName, t.name(), t.rows(), t.cols(), t.y.name(), t.x.name(), t.unit(), shared,
                cmp != null ? " · red = differs from PCV" : ""));
        updateSelInfo();
        if (lastSample != null) updateLiveCursor(lastSample);
    }

    private int s0() { return tableView.selR0; }

    private int s1() { return tableView.selC0; }

    private int s2() { return tableView.selR1; }

    private int s3() { return tableView.selC1; }

    private void updateSelInfo() {
        PcvMap.Table t = tableView.table();
        if (t == null) {
            selInfo.setText("");
            return;
        }
        double sum = 0;
        int n = 0;
        for (int r = s0(); r <= s2(); r++) for (int c = s1(); c <= s3(); c++) { sum += t.value(r, c); n++; }
        selInfo.setText(String.format(Locale.US, "%s %s–%s · %s %s–%s · %d cell%s · avg %s %s",
                t.y.name(), t.y.label(s0()), t.y.label(s2()), t.x.name(), t.x.label(s1()), t.x.label(s3()),
                n, n == 1 ? "" : "s", t.format(sum / n), t.unit()));
    }

    private interface TableEdit {
        void apply(PcvMap.Table t);
    }

    private void edit(TableEdit e) {
        PcvMap.Table t = tableView.table();
        if (t == null) {
            toast("Load a map first");
            return;
        }
        pushUndo(t.block);
        try {
            e.apply(t);
        } catch (RuntimeException ex) {
            toast(ex.getMessage());
        }
        tableView.invalidate();
        updateSelInfo();
    }

    private void undo() {
        List<Object[]> step = undo.poll();
        if (step == null) {
            toast("Nothing to undo");
            return;
        }
        for (Object[] u : step) {
            PcvMap.DataBlock b = (PcvMap.DataBlock) u[0];
            byte[] d = (byte[]) u[1];
            System.arraycopy(d, 0, b.data, 0, d.length);
        }
        tableView.invalidate();
        updateSelInfo();
    }

    private void pushUndo(PcvMap.DataBlock... blocks) {
        List<Object[]> step = new ArrayList<>();
        for (PcvMap.DataBlock b : blocks) step.add(new Object[]{b, b.data.clone()});
        undo.push(step);
        while (undo.size() > 50) undo.removeLast();
    }

    private void snapshotAll() {
        pushUndo(map.blocks().toArray(new PcvMap.DataBlock[0]));
    }

    private void acceptTrims() {
        if (map == null) { toast("Load a map first"); return; }
        new AlertDialog.Builder(this)
                .setTitle("Accept AutoTune trims")
                .setMessage("Adds the AutoTune trim table to the fuel table(s) and clears the trims, in this app only. Use “Send to PCV” afterwards to apply it.")
                .setPositiveButton("Accept", (d, w) -> {
                    snapshotAll();
                    try {
                        int n = MapOps.acceptTrims(map);
                        toast(n + " fuel cells changed");
                    } catch (IllegalStateException e) {
                        toast(e.getMessage());
                    }
                    tableView.invalidate();
                    updateSelInfo();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void resetTrims() {
        if (map == null) { toast("Load a map first"); return; }
        new AlertDialog.Builder(this)
                .setTitle("Reset AutoTune trims")
                .setMessage("Clears all AutoTune trim tables in this app. Use “Send to PCV” afterwards to apply it.")
                .setPositiveButton("Reset", (d, w) -> {
                    snapshotAll();
                    MapOps.resetTrims(map);
                    tableView.invalidate();
                    updateSelInfo();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void copyTableTo() {
        PcvMap.Table from = tableView.table();
        if (from == null) return;
        List<PcvMap.Table> targets = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (PcvMap.Table t : map.tables) {
            if (t.block != from.block && t.kind() == from.kind() && t.x.sameAs(from.x) && t.y.sameAs(from.y)) {
                targets.add(t);
                names.add(t.name());
            }
        }
        if (targets.isEmpty()) {
            toast("No other table of the same type and shape");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Copy " + from.name() + " to")
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    PcvMap.Table to = targets.get(w);
                    pushUndo(to.block);
                    MapOps.copyValues(from, to);
                    toast("Copied to " + to.name());
                }).show();
    }

    private void editNotes() {
        if (map == null) { toast("Load a map first"); return; }
        EditText e = new EditText(this);
        e.setText(map.notesText());
        e.setMinLines(5);
        new AlertDialog.Builder(this).setTitle("Map notes (saved in the .pvm file)").setView(e)
                .setPositiveButton("OK", (d, w) -> map.setNotesText(e.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    private void readMapFromDevice() {
        PcvClient c = requireClient();
        if (c == null) return;
        busy("Reading map from PCV…");
        io.execute(() -> {
            try {
                PcvMap m = DeviceMapIO.read(c, (what, done, total) -> busyText(what));
                File f = saveBackup(m, "read");
                log("Map read from PCV: " + m.tables.size() + " tables; saved " + f.getName());
                main.post(() -> {
                    unbusy();
                    deviceMap = m.copy();
                    setMap(m, "PCV " + stamp());
                });
            } catch (IOException e) {
                fail("Read map", e);
            }
        });
    }

    private void sendMapToDevice() {
        PcvClient c = requireClient();
        if (c == null) return;
        if (map == null) { toast("Load a map first"); return; }
        PcvMap snapshot = map.copy();
        boolean wasLive = liveRunning;
        stopLive();
        busy("Checking the PCV…");
        io.execute(() -> {
            try {
                int rpmIdx = sampler.indexOf(Channels.RPM);
                if (rpmIdx >= 0) {
                    LiveSampler.Sample s = sampler.poll(c);
                    if (s.raw[rpmIdx] != 0) throw new IOException("Engine is running (" + s.raw[rpmIdx] + " rpm). Stop the engine, leave the ignition on, and try again.");
                }
                busyText("Backing up the current PCV map…");
                PcvMap before = DeviceMapIO.read(c, (w, d, t) -> busyText("Backup: " + w));
                File backup = saveBackup(before, "before-write");
                busyText("Comparing…");
                DeviceMapIO.Plan plan = DeviceMapIO.plan(c, snapshot, (w, d, t) -> busyText(w));
                main.post(() -> {
                    unbusy();
                    if (plan.writes.isEmpty()) {
                        c.clearWriteWindows();
                        toast("The PCV already has these values");
                        if (wasLive) startLive();
                        return;
                    }
                    StringBuilder msg = new StringBuilder("These changes will be written to the PCV:\n\n");
                    for (String s : plan.description) msg.append("• ").append(s).append('\n');
                    msg.append("\nBackup of the current PCV map: ").append(backup.getName())
                            .append("\n\nKeep the ignition on and the cable connected until it finishes. Engine must stay off.");
                    new AlertDialog.Builder(this).setTitle("Send map to PCV?").setMessage(msg.toString())
                            .setPositiveButton("Write", (d, w) -> executeWrite(c, snapshot, plan, wasLive))
                            .setNegativeButton("Cancel", (d, w) -> {
                                c.clearWriteWindows();
                                if (wasLive) startLive();
                            })
                            .setCancelable(false).show();
                });
            } catch (IOException e) {
                c.clearWriteWindows();
                fail("Send map", e);
            }
        });
    }

    private void executeWrite(PcvClient c, PcvMap snapshot, DeviceMapIO.Plan plan, boolean wasLive) {
        busy("Writing…");
        io.execute(() -> {
            try {
                DeviceMapIO.execute(c, snapshot, plan, (w, d, t) -> busyText(w + " (" + d + "/" + t + ")"));
                log("Map written and verified (" + plan.changedBytes + " cells)");
                main.post(() -> {
                    unbusy();
                    deviceMap = snapshot.copy();
                    selectTable(tableSpinner.getSelectedItemPosition());
                    new AlertDialog.Builder(this).setTitle("Done")
                            .setMessage("Written and verified by reading it back. Turn the ignition off and on before starting the engine.")
                            .setPositiveButton("OK", null).show();
                    if (wasLive) startLive();
                });
            } catch (IOException e) {
                c.clearWriteWindows();
                fail("Write map", e);
            }
        });
    }

    private File saveBackup(PcvMap m, String tag) throws IOException {
        File dir = new File(getExternalFilesDir(null), "backups");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File f = new File(dir, "pcv-" + tag + "-" + stamp() + ".pvm");
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(PvmFile.write(m));
        }
        return f;
    }

    private void showBackups() {
        File dir = new File(getExternalFilesDir(null), "backups");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            toast("No backups yet");
            return;
        }
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] names = new String[files.length];
        for (int i = 0; i < files.length; i++) names[i] = files[i].getName();
        new AlertDialog.Builder(this).setTitle("Open a backup").setItems(names, (d, w) -> {
            File f = files[w];
            if (f.getName().endsWith(".pvm")) {
                try (InputStream in = new FileInputStream(f)) {
                    setMap(PvmFile.read(readAll(in)), f.getName());
                } catch (IOException e) {
                    fail("Open backup", e);
                }
            } else {
                toast("Raw FRAM backups are for recovery analysis only");
            }
        }).show();
    }

    private void framBackup() {
        PcvClient c = requireClient();
        if (c == null) return;
        busy("Reading all 32 KB of FRAM…");
        io.execute(() -> {
            try {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                for (int a = 0; a < 0x8000; a += 0x800) {
                    busyText(String.format(Locale.US, "Reading FRAM %04X…", a));
                    all.write(c.readFram(a, 0x800));
                }
                byte[] img = all.toByteArray();
                File dir = new File(getExternalFilesDir(null), "backups");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                File f = new File(dir, "pcv-fram-" + stamp() + ".bin");
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(img); }
                log("FRAM backup saved: " + f.getName());
                main.post(() -> {
                    unbusy();
                    pendingFramDump = img;
                    createDocument(REQ_EXPORT_FRAM, "application/octet-stream", f.getName());
                });
            } catch (IOException e) {
                fail("FRAM backup", e);
            }
        });
    }

    // ------------------------------------------------------------ files

    private void openPvm() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i, REQ_OPEN_PVM);
    }

    private void savePvm() {
        if (map == null) { toast("Load a map first"); return; }
        createDocument(REQ_SAVE_PVM, "application/octet-stream", "pcv-" + stamp() + ".pvm");
    }

    private void exportLog() {
        createDocument(REQ_EXPORT_LOG, "text/plain", "pcv-log-" + stamp() + ".txt");
    }

    private void createDocument(int req, String mime, String name) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, req);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            switch (req) {
                case REQ_OPEN_PVM:
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        byte[] b = readAll(in);
                        PcvMap m = PvmFile.read(b);
                        setMap(m, nameOf(uri));
                        log("Opened " + nameOf(uri) + ": " + m.tables.size() + " tables");
                    }
                    break;
                case REQ_SAVE_PVM:
                    writeUri(uri, PvmFile.write(map));
                    toast("Saved");
                    break;
                case REQ_EXPORT_LOG:
                    synchronized (logBuf) { writeUri(uri, logBuf.toString().getBytes(StandardCharsets.UTF_8)); }
                    toast("Log exported");
                    break;
                case REQ_EXPORT_CSV:
                    try (InputStream in = new FileInputStream(csvFile)) { writeUri(uri, readAll(in)); }
                    toast("CSV exported");
                    break;
                case REQ_EXPORT_FRAM:
                    if (pendingFramDump != null) writeUri(uri, pendingFramDump);
                    pendingFramDump = null;
                    toast("FRAM backup exported");
                    break;
                default:
                    break;
            }
        } catch (IOException e) {
            fail("File", e);
        }
    }

    private void writeUri(Uri uri, byte[] b) throws IOException {
        try (OutputStream o = getContentResolver().openOutputStream(uri, "wt")) {
            if (o == null) throw new IOException("Cannot write file");
            o.write(b);
        }
    }

    private String nameOf(Uri u) {
        String s = u.getLastPathSegment();
        if (s == null) return "file";
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) throw new IOException("Cannot open file");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) {
            o.write(b, 0, n);
            if (o.size() > 4 << 20) throw new IOException("File too large");
        }
        return o.toByteArray();
    }

    // ------------------------------------------------------------ helpers

    private interface NumberCallback {
        void value(double v);
    }

    private void askNumber(String title, NumberCallback cb) {
        if (tableView.table() == null) { toast("Load a map first"); return; }
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        new AlertDialog.Builder(this).setTitle(title).setView(e)
                .setPositiveButton("OK", (d, w) -> {
                    try {
                        cb.value(Double.parseDouble(e.getText().toString().replace(',', '.')));
                    } catch (NumberFormatException ex) {
                        toast("Not a number");
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void busy(String msg) {
        unbusy();
        busyDialog = new AlertDialog.Builder(this).setTitle("Please wait").setMessage(msg).setCancelable(false).show();
    }

    private void busyText(String msg) {
        main.post(() -> {
            if (busyDialog != null) busyDialog.setMessage(msg);
        });
    }

    private void unbusy() {
        if (busyDialog != null) busyDialog.dismiss();
        busyDialog = null;
    }

    private void fail(String what, Exception e) {
        log(what + " failed: " + e.getMessage());
        main.post(() -> {
            unbusy();
            new AlertDialog.Builder(this).setTitle(what + " failed").setMessage(String.valueOf(e.getMessage()))
                    .setPositiveButton("OK", null).show();
        });
    }

    private void setStatus(String s, int colour) {
        main.post(() -> {
            if (status != null) {
                status.setText(s);
                status.setTextColor(colour);
            }
        });
    }

    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + s + "\n";
        synchronized (logBuf) {
            logBuf.append(line);
            if (logBuf.length() > 400_000) logBuf.delete(0, logBuf.length() - 300_000);
        }
        if (currentTab == 3) main.post(this::refreshLog);
    }

    private void refreshLog() {
        if (logText == null) return;
        synchronized (logBuf) { logText.setText(logBuf.toString()); }
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private static String stamp() { return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()); }

    private static String ascii(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            if (x == 0) break;
            s.append(x >= 32 && x < 127 ? (char) x : '?');
        }
        return s.toString();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView label(String s, int sp, int colour) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(colour);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setOnClickListener(l);
        return b;
    }

    private HorizontalScrollView hscroll(View... views) {
        HorizontalScrollView h = new HorizontalScrollView(this);
        LinearLayout r = row();
        for (View v : views) r.addView(v);
        h.addView(r);
        return h;
    }
}
