package gr.pcvmobile.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.view.WindowInsetsController;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.widget.SeekBar;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import gr.pcvmobile.map.DeviceMapIO;
import gr.pcvmobile.map.MapOps;
import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.PvmFile;
import gr.pcvmobile.pcv.AutoTuneConfig;
import gr.pcvmobile.pcv.FeatureConfig;
import gr.pcvmobile.pcv.Channels;
import gr.pcvmobile.pcv.LiveSampler;
import gr.pcvmobile.pcv.PcvClient;
import gr.pcvmobile.proto.HidFrame;
import gr.pcvmobile.tune.RideLog;
import gr.pcvmobile.tune.Tuner;
import gr.pcvmobile.usb.UsbHidLink;

import java.io.InputStreamReader;
import java.io.Reader;
import java.util.LinkedHashMap;
import java.util.Map;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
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

import static gr.pcvmobile.ui.Ui.Style;

public final class MainActivity extends Activity {

    private static final String ACTION_USB_PERMISSION = "gr.pcvmobile.USB_PERMISSION";
    private static final int REQ_OPEN_PVM = 1, REQ_SAVE_PVM = 2, REQ_EXPORT_LOG = 3, REQ_EXPORT_CSV = 4, REQ_EXPORT_FRAM = 5, REQ_TUNE_CSV = 6;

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
    private Writer csv;
    private File csvFile;
    private int csvRows;
    /** The rider pressed Record and has not pressed Stop: keep recording across disconnects. */
    private volatile boolean recWanted;
    private volatile boolean connecting;
    private String rideStamp;
    private int ridePart;
    private boolean permAsked;

    // map
    private PcvMap map;
    private PcvMap deviceMap;
    private int tableIdx = -1;
    /** Each undo step = list of (block, previous bytes). */
    private final Deque<List<Object[]>> undo = new ArrayDeque<>();
    private byte[] pendingFramDump;
    /** The map as it was before the last Tune, to mark changed cells when there is no PCV map to compare with. */
    private PcvMap tuneBase;
    /** Rides picked for Tune: display name -> app file or document Uri. Kept for this session. */
    private final Map<String, Object> tuneRides = new LinkedHashMap<>();
    private final java.util.Set<String> tuneChecked = new java.util.HashSet<>();

    // ui
    private static final int TAB_HOME = 0, TAB_LIVE = 1, TAB_MAP = 2, TAB_DEVICE = 3, TAB_LOG = 4;
    private View rootView, navLine;
    private FrameLayout content;
    private LinearLayout body;
    private boolean landscape;
    // home pane
    private LinearLayout homeGrid;
    private TextView homeStatus, homeMap;
    // live pane layout
    private LinearLayout livePage, liveGauges, tpsCard;
    private LinearLayout header, nav;
    private TextView status;
    private View statusDot;
    private Button connectBtn;
    private final List<View[]> navItems = new ArrayList<>();
    private final List<View> panes = new ArrayList<>();
    private int currentTab;
    // live pane
    private GaugeView rpmGauge, afrGauge;
    private TextView tpsValue;
    private View tpsFill;
    private LinearLayout liveTiles;
    private Button liveBtn, recordBtn;
    // map pane
    private LinearLayout tableChips;
    private final List<Button> chipButtons = new ArrayList<>();
    private final List<Integer> chipTables = new ArrayList<>();
    private TextView mapSource, mapTitle, mapInfo, selInfo;
    private LinearLayout tableCard;
    private TableView tableView;
    // device pane
    private LinearLayout deviceRows;
    private TextView deviceHint;
    // log pane
    private TextView logText;
    private final StringBuilder logBuf = new StringBuilder();
    private boolean traceIo;
    private AlertDialog busyDialog;
    private TextView busyMsg;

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
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, f);
        log("PCV Mobile " + versionName() + " started");
        recoverRides();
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
        recWanted = false;
        main.removeCallbacks(reconnectTick);
        stopLive();
        disconnect("App closed");
        io.shutdownNow();
        super.onDestroy();
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d != null && !ACTION_USB_PERMISSION.equals(i.getAction())) {
                log(String.format(Locale.US, "USB %s: %04X:%04X%s",
                        UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction()) ? "attached" : "detached",
                        d.getVendorId(), d.getProductId(), UsbHidLink.isPcv(d) ? " (PCV)" : ""));
            }
            if (ACTION_USB_PERMISSION.equals(i.getAction())) {
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && d != null) connect(d);
                else setStatus("USB permission denied", Ui.RED);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())) {
                if (UsbHidLink.isPcv(d)) disconnect("PCV unplugged");
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) {
                if (UsbHidLink.isPcv(d) && recWanted) reconnectTick.run();
            }
        }
    };

    // ------------------------------------------------------------ UI build

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildHeader());
        View stripe = new View(this);
        stripe.setBackgroundColor(Ui.ACCENT);
        root.addView(stripe, new LinearLayout.LayoutParams(-1, dp(3)));

        content = new FrameLayout(this);
        panes.add(buildHomePane());
        panes.add(buildLivePane());
        panes.add(buildMapPane());
        panes.add(buildDevicePane());
        panes.add(buildLogPane());
        for (View p : panes) content.addView(p, new FrameLayout.LayoutParams(-1, -1));

        body = new LinearLayout(this);
        navLine = new View(this);
        navLine.setBackgroundColor(Ui.OUTLINE);
        buildNav();
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        rootView = root;
        applyOrientation(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        applyEdgeToEdge(root);
        showTab(TAB_HOME);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        boolean land = c.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (land != landscape) {
            applyOrientation(land);
            if (rootView != null) rootView.requestApplyInsets();
        }
    }

    /**
     * Portrait: tabs at the bottom, gauges side by side, two tiles per row.
     * Landscape: tabs in a rail on the left, gauges and throttle in one row, four tiles per row.
     */
    private void applyOrientation(boolean land) {
        landscape = land;
        body.removeAllViews();
        nav.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        nav.setGravity(land ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
        for (View[] it : navItems) {
            View item = (View) it[0].getParent();
            item.setLayoutParams(land ? Ui.margins(this, -1, -2, 0, 0, 4, 0, 4) : new LinearLayout.LayoutParams(0, -2, 1));
        }
        if (land) {
            body.setOrientation(LinearLayout.HORIZONTAL);
            body.addView(nav, new LinearLayout.LayoutParams(dp(88), -1));
            body.addView(navLine, new LinearLayout.LayoutParams(1, -1));
            body.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        } else {
            body.setOrientation(LinearLayout.VERTICAL);
            body.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
            body.addView(navLine, new LinearLayout.LayoutParams(-1, 1));
            body.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        }
        // live pane: throttle card next to the gauges in landscape, under them in portrait
        if (tpsCard != null && tpsCard.getParent() != null) ((ViewGroup) tpsCard.getParent()).removeView(tpsCard);
        if (tpsCard != null) {
            if (land) liveGauges.addView(tpsCard, Ui.margins(this, 0, -2, 1, 6, 12, 0, 0));
            else livePage.addView(tpsCard, livePage.indexOfChild(liveGauges) + 1, Ui.margins(this, -1, -2, 0, 0, 12, 0, 0));
        }
        rebuildLiveViews();
        fillHome();
    }

    /**
     * Android 15 draws apps under the status and navigation bars. Draw the
     * background there on every version, and push the header and the bottom
     * navigation clear of the system bars and any display cutout.
     */
    private void applyEdgeToEdge(View root) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        // dark header under the status bar (light icons), white tab bar under the navigation bar (dark icons)
        if (Build.VERSION.SDK_INT >= 30 && w.getInsetsController() != null) {
            w.getInsetsController().setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS | WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
        }
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                l = i.left;
                t = i.top;
                r = i.right;
                b = i.bottom;
            } else {
                l = in.getSystemWindowInsetLeft();
                t = in.getSystemWindowInsetTop();
                r = in.getSystemWindowInsetRight();
                b = in.getSystemWindowInsetBottom();
            }
            v.setPadding(l, 0, r, 0);
            header.setPadding(dp(18), t + dp(landscape ? 6 : 12), dp(14), dp(landscape ? 6 : 10));
            if (landscape) {
                nav.setPadding(dp(4), dp(10), dp(4), b + dp(8));
                content.setPadding(0, 0, 0, b);
            } else {
                nav.setPadding(dp(8), dp(8), dp(8), b + dp(8));
                content.setPadding(0, 0, 0, 0);
            }
            return in;
        });
        root.requestApplyInsets();
    }

    private View buildHeader() {
        header = Ui.row(this);
        header.setBackgroundColor(Ui.HEAD);
        header.setPadding(dp(18), dp(12), dp(14), dp(10));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        android.text.SpannableString brand = new android.text.SpannableString("PCV MOBILE");
        brand.setSpan(new android.text.style.ForegroundColorSpan(0xFFFF2A2F), 0, 3, 0);
        TextView title = Ui.text(this, "", 22, Ui.HEAD_TEXT);
        title.setText(brand);
        title.setTypeface(Ui.CONDENSED);
        title.setLetterSpacing(0.04f);
        titles.addView(title);
        LinearLayout st = Ui.row(this);
        statusDot = new View(this);
        statusDot.setBackground(dot(Ui.HEAD_MUTED));
        st.addView(statusDot, Ui.margins(this, dp(8), dp(8), 0, 0, 1, 8, 0));
        status = Ui.text(this, "Not connected", 13, Ui.HEAD_MUTED);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        st.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        titles.addView(st);
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        connectBtn = Ui.button(this, "Connect", Style.PRIMARY, v -> {
            if (client == null && !recWanted) findAndConnect();
            else {
                recWanted = false;
                main.removeCallbacks(reconnectTick);
                disconnect("Disconnected");
            }
        });
        header.addView(connectBtn, Ui.margins(this, -2, -2, 0, 10, 0, 0, 0));
        return header;
    }

    private View buildNav() {
        nav = Ui.row(this);
        nav.setBackgroundColor(Ui.SURFACE);
        String[] names = {"Home", "Live", "Map", "Device", "Log"};
        String[] glyphs = {"⌂", "◉", "▦", "◈", "☰"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setOnClickListener(v -> showTab(idx));
            item.setBackground(Ui.ripple(null, 0x22000000, dp(16)));
            TextView pill = Ui.text(this, glyphs[i], 17, Ui.MUTED);
            pill.setGravity(Gravity.CENTER);
            item.addView(pill, new LinearLayout.LayoutParams(dp(60), dp(30)));
            TextView lbl = Ui.text(this, names[i], 12, Ui.MUTED);
            lbl.setTypeface(Ui.MEDIUM);
            lbl.setGravity(Gravity.CENTER);
            item.addView(lbl, Ui.margins(this, -2, -2, 0, 0, 3, 0, 0));
            nav.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
            navItems.add(new View[]{pill, lbl});
        }
        return nav;
    }

    private void showTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < panes.size(); i++) {
            boolean on = i == idx;
            panes.get(i).setVisibility(on ? View.VISIBLE : View.GONE);
            TextView pill = (TextView) navItems.get(i)[0];
            TextView lbl = (TextView) navItems.get(i)[1];
            pill.setBackground(on ? Ui.shape(Ui.ACCENT_SOFT, dp(15), 0, 0) : null);
            pill.setTextColor(on ? Ui.ACCENT : Ui.MUTED);
            lbl.setTextColor(on ? Ui.TEXT : Ui.MUTED);
        }
        if (idx == TAB_LOG) refreshLog();
        if (idx == TAB_HOME) updateHome();
    }

    /** Vertical scrolling page with standard padding. Returns the inner column. */
    private LinearLayout page(List<View> out) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(4), dp(16), dp(20));
        sv.addView(col);
        out.add(sv);
        return col;
    }

    private View buildHomePane() {
        List<View> holder = new ArrayList<>();
        LinearLayout p = page(holder);
        p.setPadding(dp(16), dp(14), dp(16), dp(20));

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(Ui.shape(Ui.HEAD, dp(10), 0, 0));
        hero.setElevation(dp(2));
        hero.setPadding(dp(18), dp(16), dp(18), dp(16));
        TextView cap = Ui.caption(this, "Power Commander V");
        cap.setTextColor(0xFFFF4D52);
        hero.addView(cap);
        homeStatus = Ui.text(this, "Not connected", 22, Ui.HEAD_TEXT);
        homeStatus.setTypeface(Ui.CONDENSED);
        hero.addView(homeStatus, Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
        homeMap = Ui.text(this, "", 13, Ui.HEAD_MUTED);
        hero.addView(homeMap, Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
        View bar = new View(this);
        bar.setBackgroundColor(Ui.ACCENT);
        hero.addView(bar, Ui.margins(this, dp(44), dp(3), 0, 0, 12, 0, 0));
        p.addView(hero);

        homeGrid = new LinearLayout(this);
        homeGrid.setOrientation(LinearLayout.VERTICAL);
        p.addView(homeGrid);

        LinearLayout safe = new LinearLayout(this);
        safe.setOrientation(LinearLayout.VERTICAL);
        safe.setBackground(Ui.shape(Ui.AMBER_SOFT, dp(10), 0, 0));
        safe.setPadding(dp(14), dp(12), dp(14), dp(12));
        safe.addView(Ui.text(this, "Writes to the PCV need the engine off, save a backup first and are read back to check them. Never use the phone while riding.", 13, Ui.AMBER));
        p.addView(safe, Ui.margins(this, -1, -2, 0, 0, 18, 0, 0));
        return holder.get(0);
    }

    private interface Act {
        void run();
    }

    /** The home tiles, laid out for the current orientation. */
    private void fillHome() {
        if (homeGrid == null) return;
        homeGrid.removeAllViews();
        int cols = landscape ? 4 : 2;
        homeSection("Ride", cols, new Object[][]{
                {"◉", "Live data", "Gauges and every channel", (Act) () -> showTab(TAB_LIVE)},
                {"●", "Record a ride", "Log to CSV, survives cable drops", (Act) () -> {
                    showTab(TAB_LIVE);
                    if (csv == null && !recWanted) toggleRecord();
                }},
        });
        homeSection("Map", cols, new Object[][]{
                {"↓", "Read map from PCV", "Load the map the PCV has", (Act) this::readMapFromDevice},
                {"▤", "Open map file", "A .pvm from the phone", (Act) this::openPvm},
                {"▦", "Map editor", "Fuel, ignition, target AFR", (Act) () -> showTab(TAB_MAP)},
                {"✎", "Tune from rides", "Fuel trims from your logs", (Act) this::openTune},
        });
        homeSection("Device", cols, new Object[][]{
                {"◈", "Device info", "Firmware, serial, status", (Act) () -> showTab(TAB_DEVICE)},
                {"↻", "AutoTune", "Settings and limits", (Act) this::openAutoTune},
                {"⚙", "Features", "Quick shifter, accel pump…", (Act) this::openFeatures},
                {"◫", "Backups", "Maps saved before writes", (Act) this::showBackups},
                {"☰", "Log", "What the app did", (Act) () -> showTab(TAB_LOG)},
        });
        updateHome();
    }

    private void homeSection(String title, int cols, Object[][] tiles) {
        homeGrid.addView(Ui.caption(this, title), Ui.margins(this, -2, -2, 0, 2, 20, 0, 8));
        LinearLayout row = null;
        for (int i = 0; i < tiles.length; i++) {
            if (i % cols == 0) {
                row = Ui.row(this);
                row.setGravity(Gravity.TOP);
                homeGrid.addView(row, Ui.margins(this, -1, -2, 0, 0, i == 0 ? 0 : 10, 0, 0));
            }
            Object[] t = tiles[i];
            row.addView(homeTile((String) t[0], (String) t[1], (String) t[2], (Act) t[3]), homeTileLp(i % cols, cols));
        }
        for (int i = tiles.length; i % cols != 0; i++) row.addView(new View(this), homeTileLp(i % cols, cols));
    }

    private LinearLayout.LayoutParams homeTileLp(int k, int cols) {
        return Ui.margins(this, 0, -1, 1, k == 0 ? 0 : 5, 0, k == cols - 1 ? 0 : 5, 0);
    }

    private View homeTile(String glyph, String title, String sub, Act act) {
        LinearLayout tile = Ui.card(this);
        tile.setPadding(dp(14), dp(14), dp(14), dp(14));
        tile.setForeground(Ui.ripple(null, 0x22000000, dp(10)));
        tile.setClickable(true);
        tile.setOnClickListener(v -> act.run());
        TextView g = Ui.text(this, glyph, 20, Ui.ACCENT);
        g.setGravity(Gravity.CENTER);
        g.setBackground(Ui.shape(Ui.ACCENT_SOFT, dp(8), 0, 0));
        tile.addView(g, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView tt = Ui.text(this, title, 15, Ui.TEXT);
        tt.setTypeface(Ui.MEDIUM);
        tile.addView(tt, Ui.margins(this, -2, -2, 0, 0, 10, 0, 0));
        tile.addView(Ui.text(this, sub, 12, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 2, 0, 0));
        return tile;
    }

    private void updateHome() {
        if (homeStatus == null) return;
        main.post(() -> {
            if (status != null) homeStatus.setText(status.getText());
            homeMap.setText(map == null ? "No map loaded. Read it from the PCV or open a .pvm file."
                    : "Map: " + map.sourceName + " · " + map.tables.size() + " tables");
        });
    }

    private View buildLivePane() {
        List<View> holder = new ArrayList<>();
        LinearLayout p = page(holder);

        LinearLayout bar = Ui.row(this);
        liveBtn = Ui.button(this, "Start live", Style.PRIMARY, v -> {
            if (liveRunning) stopLive();
            else startLive();
        });
        recordBtn = Ui.button(this, "● Record", Style.TONAL, v -> toggleRecord());
        bar.addView(liveBtn);
        bar.addView(recordBtn, Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        bar.addView(Ui.button(this, "Export CSV", Style.OUTLINE, v -> exportCsv()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        p.addView(hscroll(bar));

        LinearLayout gauges = Ui.row(this);
        LinearLayout rc = Ui.card(this);
        rc.setPadding(dp(6), dp(8), dp(6), dp(4));
        rpmGauge = new GaugeView(this, "Engine", "rpm", 0, 12000, 0);
        rpmGauge.setRedZone(10500);
        rc.addView(rpmGauge);
        LinearLayout ac = Ui.card(this);
        ac.setPadding(dp(6), dp(8), dp(6), dp(4));
        afrGauge = new GaugeView(this, "AFR", "air : fuel", 10, 18, 1);
        afrGauge.setColour(Ui.BLUE);
        ac.addView(afrGauge);
        gauges.addView(rc, Ui.margins(this, 0, -2, 1, 0, 12, 6, 0));
        gauges.addView(ac, Ui.margins(this, 0, -2, 1, 6, 12, 0, 0));
        gauges.setGravity(Gravity.TOP);
        p.addView(gauges);
        livePage = p;
        liveGauges = gauges;

        LinearLayout tc = Ui.card(this);
        LinearLayout th = Ui.row(this);
        th.addView(Ui.caption(this, "Throttle"), new LinearLayout.LayoutParams(0, -2, 1));
        tpsValue = Ui.text(this, "–", 15, Ui.TEXT);
        tpsValue.setTypeface(Ui.MEDIUM);
        th.addView(tpsValue);
        tc.addView(th);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(Ui.shape(Ui.SURFACE2, dp(5), 0, 0));
        tpsFill = new View(this);
        tpsFill.setBackground(Ui.shape(Ui.ACCENT, dp(5), 0, 0));
        track.addView(tpsFill, new FrameLayout.LayoutParams(0, -1));
        tc.addView(track, Ui.margins(this, -1, dp(10), 0, 0, 10, 0, 2));
        p.addView(tc, Ui.margins(this, -1, -2, 0, 0, 12, 0, 0));
        tpsCard = tc;

        TextView sec = Ui.caption(this, "All channels");
        p.addView(sec, Ui.margins(this, -2, -2, 0, 4, 20, 0, 4));
        liveTiles = new LinearLayout(this);
        liveTiles.setOrientation(LinearLayout.VERTICAL);
        p.addView(liveTiles);

        LinearLayout warn = new LinearLayout(this);
        warn.setOrientation(LinearLayout.VERTICAL);
        warn.setBackground(Ui.shape(Ui.AMBER_SOFT, dp(14), 0, 0));
        warn.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView wt = Ui.text(this, "Watch live data with the bike stationary or let a passenger hold the phone. Never operate the phone while riding.", 13, Ui.AMBER);
        warn.addView(wt);
        p.addView(warn, Ui.margins(this, -1, -2, 0, 0, 16, 0, 0));

        rebuildLiveViews();
        return holder.get(0);
    }

    private View buildMapPane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);

        LinearLayout actions = Ui.row(this);
        actions.setPadding(dp(16), dp(4), dp(16), dp(4));
        actions.addView(Ui.button(this, "Read PCV", Style.PRIMARY, v -> readMapFromDevice()));
        actions.addView(Ui.button(this, "Open", Style.TONAL, v -> openPvm()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Save", Style.TONAL, v -> savePvm()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Tune from rides", Style.TONAL, v -> openTune()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Send to PCV", Style.WARN, v -> sendMapToDevice()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Notes", Style.OUTLINE, v -> editNotes()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        HorizontalScrollView hs = hscroll(actions);
        p.addView(hs);

        ScrollView sv = new ScrollView(this);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(8), dp(16), dp(16));
        sv.addView(col);

        LinearLayout info = Ui.card(this);
        mapSource = Ui.caption(this, "No map loaded");
        info.addView(mapSource);
        mapTitle = Ui.text(this, "Read the map from the PCV or open a .pvm file", 18, Ui.TEXT);
        mapTitle.setTypeface(Ui.MEDIUM);
        info.addView(mapTitle, Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
        mapInfo = Ui.text(this, "Tables appear here. Tap a cell to select it; long-press and drag, or turn on Drag select below, to select a block.", 13, Ui.MUTED);
        info.addView(mapInfo, Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
        tableChips = Ui.row(this);
        HorizontalScrollView chipScroll = hscroll(tableChips);
        info.addView(chipScroll, Ui.margins(this, -1, -2, 0, 0, 10, 0, 0));
        col.addView(info);

        selInfo = Ui.text(this, "", 13, Ui.TEXT);
        selInfo.setTypeface(Ui.MEDIUM);
        col.addView(selInfo, Ui.margins(this, -2, -2, 0, 4, 14, 4, 8));

        tableCard = Ui.card(this);
        tableCard.setPadding(dp(6), dp(8), dp(8), dp(8));
        tableView = new TableView(this);
        tableView.setListener(this::updateSelInfo);
        tableCard.addView(tableView);
        tableCard.setVisibility(View.GONE);
        col.addView(tableCard);

        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout edits = Ui.row(this);
        edits.setPadding(dp(12), dp(8), dp(12), dp(8));
        addChips(edits,
                Ui.button(this, "−5", Style.CHIP, v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), -5 * t.step()))),
                Ui.button(this, "−1", Style.CHIP, v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), -t.step()))),
                Ui.button(this, "+1", Style.CHIP, v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), t.step()))),
                Ui.button(this, "+5", Style.CHIP, v -> edit(t -> MapOps.add(t, s0(), s1(), s2(), s3(), 5 * t.step()))),
                Ui.button(this, "Set…", Style.CHIP, v -> askNumber("Set selected cells to", n -> edit(t -> MapOps.set(t, s0(), s1(), s2(), s3(), n)))),
                Ui.button(this, "± %…", Style.CHIP, v -> askNumber("Change selected cells by percent of their value", n -> edit(t -> MapOps.scale(t, s0(), s1(), s2(), s3(), n)))),
                Ui.button(this, "Smooth", Style.CHIP, v -> edit(t -> MapOps.interpolate(t, s0(), s1(), s2(), s3()))),
                Ui.button(this, "✥ Drag select", Style.CHIP, v -> {
                    boolean on = !tableView.dragSelect();
                    tableView.setDragSelect(on);
                    Ui.styleButton((Button) v, on ? Style.CHIP_ON : Style.CHIP);
                    toast(on ? "Drag across the table to select cells. Scroll the page from the row/column labels or turn this off."
                            : "Drag select off: long-press then drag to select");
                }),
                Ui.button(this, "Select all", Style.CHIP, v -> tableView.selectAll()),
                Ui.button(this, "↶ Undo", Style.CHIP, v -> undo()),
                Ui.button(this, "Copy to…", Style.CHIP, v -> copyTableTo()),
                Ui.button(this, "Accept trims", Style.CHIP, v -> acceptTrims()),
                Ui.button(this, "Reset trims", Style.CHIP, v -> resetTrims()));
        HorizontalScrollView eh = hscroll(edits);
        eh.setBackgroundColor(Ui.SURFACE);
        View line = new View(this);
        line.setBackgroundColor(Ui.OUTLINE);
        p.addView(line, new LinearLayout.LayoutParams(-1, 1));
        p.addView(eh);
        return p;
    }

    private View buildDevicePane() {
        List<View> holder = new ArrayList<>();
        LinearLayout p = page(holder);
        LinearLayout actions = Ui.row(this);
        actions.addView(Ui.button(this, "Refresh", Style.PRIMARY, v -> refreshDeviceInfo()));
        actions.addView(Ui.button(this, "AutoTune", Style.TONAL, v -> openAutoTune()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Features", Style.TONAL, v -> openFeatures()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Probe channels", Style.TONAL, v -> probeChannels()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "FRAM backup", Style.TONAL, v -> framBackup()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "Backups", Style.OUTLINE, v -> showBackups()), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        p.addView(hscroll(actions));

        LinearLayout card = Ui.card(this);
        card.addView(Ui.caption(this, "Power Commander V"));
        deviceHint = Ui.text(this, "Connect the PCV with a USB OTG cable, ignition on, engine off.", 14, Ui.MUTED);
        card.addView(deviceHint, Ui.margins(this, -2, -2, 0, 0, 6, 0, 0));
        deviceRows = new LinearLayout(this);
        deviceRows.setOrientation(LinearLayout.VERTICAL);
        card.addView(deviceRows);
        p.addView(card, Ui.margins(this, -1, -2, 0, 0, 12, 0, 0));

        LinearLayout safe = Ui.card(this);
        safe.addView(Ui.caption(this, "Safety"));
        safe.addView(Ui.text(this, "• Only fuel, target AFR and AutoTune tables, and the AutoTune, accel pump, quick shifter, start-up fuel and map switch settings, are ever written.\n"
                + "• A backup is saved before every write, and every write is read back and verified.\n"
                + "• Writing is refused while the engine is running.", 13, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 6, 0, 0));
        p.addView(safe, Ui.margins(this, -1, -2, 0, 0, 12, 0, 0));
        return holder.get(0);
    }

    private void showDeviceRows(String heading, List<String[]> rows) {
        deviceRows.removeAllViews();
        deviceHint.setText(heading);
        deviceHint.setVisibility(heading.isEmpty() ? View.GONE : View.VISIBLE);
        for (int i = 0; i < rows.size(); i++) {
            String[] kv = rows.get(i);
            if (i > 0 || !heading.isEmpty()) {
                View div = new View(this);
                div.setBackgroundColor(Ui.OUTLINE);
                deviceRows.addView(div, Ui.margins(this, -1, 1, 0, 0, 8, 0, 0));
            }
            LinearLayout r = Ui.row(this);
            r.setPadding(0, dp(8), 0, 0);
            TextView k = Ui.text(this, kv[0], 14, Ui.MUTED);
            TextView v = Ui.text(this, kv[1], 14, Ui.TEXT);
            v.setTypeface(Ui.MEDIUM);
            v.setGravity(Gravity.END);
            v.setTextIsSelectable(true);
            r.addView(k, new LinearLayout.LayoutParams(0, -2, 1));
            r.addView(v, new LinearLayout.LayoutParams(0, -2, 1.4f));
            deviceRows.addView(r);
        }
    }

    private View buildLogPane() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        LinearLayout actions = Ui.row(this);
        actions.setPadding(dp(16), dp(4), dp(16), dp(4));
        actions.addView(Ui.button(this, "Export log", Style.PRIMARY, v -> exportLog()));
        actions.addView(Ui.button(this, "Clear", Style.TONAL, v -> {
            synchronized (logBuf) { logBuf.setLength(0); }
            refreshLog();
        }), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        actions.addView(Ui.button(this, "USB trace", Style.CHIP, v -> {
            traceIo = !traceIo;
            Ui.styleButton((Button) v, traceIo ? Style.CHIP_ON : Style.CHIP);
            if (client != null) client.setTraceIo(traceIo);
        }), Ui.margins(this, -2, -2, 0, 8, 0, 0, 0));
        p.addView(hscroll(actions));

        LinearLayout card = Ui.card(this);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        ScrollView sv = new ScrollView(this);
        logText = Ui.text(this, "", 11, Ui.TEXT);
        logText.setTypeface(Ui.MONO);
        logText.setTextIsSelectable(true);
        logText.setLineSpacing(0, 1.15f);
        sv.addView(logText);
        card.addView(sv, new LinearLayout.LayoutParams(-1, -1));
        p.addView(card, Ui.margins(this, -1, 0, 1, 16, 8, 16, 16));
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
                setStatus("Waiting for USB permission…", Ui.AMBER);
            }
            return;
        }
        setStatus("No PCV found. Check the OTG cable. (Log tab lists the USB devices seen.)", Ui.RED);
        logUsbDevices("Connect");
    }

    /**
     * Diagnostic: every USB device Android reports, with its ids and interfaces, so a log shows
     * whether the PCV is missing entirely or present under other ids (e.g. when it already had power).
     */
    private void logUsbDevices(String why) {
        java.util.Collection<UsbDevice> all = usb.getDeviceList().values();
        log(why + ": USB devices seen by the phone: " + all.size()
                + (all.isEmpty() ? " (none: the phone sees nothing on the OTG port)" : ""));
        for (UsbDevice d : all) {
            StringBuilder b = new StringBuilder(String.format(Locale.US, "  %04X:%04X class %d",
                    d.getVendorId(), d.getProductId(), d.getDeviceClass()));
            try {
                String name = d.getProductName(), maker = d.getManufacturerName();
                if (maker != null) b.append(" \"").append(maker).append('"');
                if (name != null) b.append(" \"").append(name).append('"');
            } catch (RuntimeException ignored) {
            }
            b.append(", ").append(d.getInterfaceCount()).append(" interface(s)");
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                android.hardware.usb.UsbInterface f = d.getInterface(i);
                b.append(String.format(Locale.US, " [class %d, %d endpoints]", f.getInterfaceClass(), f.getEndpointCount()));
            }
            if (UsbHidLink.isPcv(d)) b.append("  <- PCV");
            log(b.toString());
        }
    }

    private void connect(UsbDevice d) {
        if (client != null || connecting) return;
        connecting = true;
        setStatus("Connecting…", Ui.AMBER);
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
                long t0 = System.currentTimeMillis();
                log("USB link open");
                // Live channels first, so live data and recording start at once. The device info
                // reads come after: with the engine running they can be slow to answer.
                sampler.probe(c, this::log, rememberedChannels());
                if (!sampler.active().isEmpty()) rememberChannels(sampler.ids());
                log("Live channels ready after " + (System.currentTimeMillis() - t0) + " ms");
                main.post(() -> {
                    connecting = false;
                    rebuildLiveViews();
                    connectBtn.setText("Disconnect");
                    Ui.styleButton(connectBtn, Style.OUTLINE);
                    setStatus("Connected", Ui.GREEN);
                    if (recWanted) {
                        log("PCV back, recording again");
                        startRecording();
                    }
                });
                List<String[]> info = readDeviceInfo(c);
                log("Device info read after " + (System.currentTimeMillis() - t0) + " ms");
                main.post(() -> {
                    if (client != c) return;
                    setStatus("Connected · " + deviceSummary, Ui.GREEN);
                    showDeviceRows("", info);
                });
            } catch (Exception e) {
                log("Connect failed: " + e.getMessage());
                main.post(() -> {
                    connecting = false;
                    disconnect("Connect failed: " + e.getMessage());
                });
            }
        });
    }

    /**
     * While recording, look for the PCV every 3 s after it drops out (a loose cable) and reconnect,
     * so the ride carries on in a new part file.
     */
    private final Runnable reconnectTick = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (!recWanted || client != null) return;
            if (!connecting) {
                for (UsbDevice d : usb.getDeviceList().values()) {
                    if (!UsbHidLink.isPcv(d)) continue;
                    if (usb.hasPermission(d)) {
                        connect(d);
                    } else if (!permAsked) {
                        permAsked = true;
                        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
                        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                        usb.requestPermission(d, PendingIntent.getBroadcast(MainActivity.this, 0, i, flags));
                    }
                    break;
                }
            }
            main.postDelayed(this, 3000);
        }
    };

    private int[] rememberedChannels() {
        String s = getSharedPreferences("pcv", MODE_PRIVATE).getString("channels", "");
        if (s.isEmpty()) return null;
        try {
            String[] p = s.split(",");
            int[] out = new int[p.length];
            for (int i = 0; i < p.length; i++) out[i] = Integer.parseInt(p[i]);
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void rememberChannels(int[] ids) {
        StringBuilder b = new StringBuilder();
        for (int id : ids) b.append(b.length() == 0 ? "" : ",").append(id);
        getSharedPreferences("pcv", MODE_PRIVATE).edit().putString("channels", b.toString()).apply();
    }

    private void disconnect(String why) {
        stopLive(recWanted);
        PcvClient c = client;
        UsbHidLink l = link;
        client = null;
        link = null;
        if (c != null) c.close();
        if (l != null) {
            new Thread(l::close).start();
        }
        if (connectBtn != null) {
            connectBtn.setText(recWanted ? "Stop waiting" : "Connect");
            Ui.styleButton(connectBtn, recWanted ? Style.OUTLINE : Style.PRIMARY);
        }
        log(why);
        if (recWanted) {
            setStatus(why + ". Ride saved; recording resumes when the PCV is back.", Ui.AMBER);
            permAsked = false;
            main.postDelayed(reconnectTick, 1500);
        } else {
            setStatus(why, why.startsWith("Connect failed") || why.contains("unplugged") ? Ui.RED : Ui.MUTED);
        }
    }

    private PcvClient requireClient() {
        PcvClient c = client;
        if (c == null) toast("Connect the PCV first");
        return c;
    }

    private List<String[]> readDeviceInfo(PcvClient c) {
        List<String[]> s = new ArrayList<>();
        String fw = "?";
        try {
            PcvClient.FirmwareInfo f = c.firmware();
            fw = f.versionString();
            s.add(new String[]{"Firmware", fw});
            if (f.compatibility >= 0) s.add(new String[]{"Compatibility", String.valueOf(f.compatibility)});
        } catch (IOException e) {
            s.add(new String[]{"Firmware", "(" + e.getMessage() + ")"});
        }
        try {
            byte[] sn = c.readFlash(0x6110, 16);
            s.add(new String[]{"Serial", ascii(sn)});
        } catch (IOException e) {
            s.add(new String[]{"Serial", "(" + e.getMessage() + ")"});
        }
        try {
            byte[] id = c.readFlash(0x20000, 22);
            s.add(new String[]{"Map part no.", ascii(java.util.Arrays.copyOfRange(id, 4, 20))});
        } catch (IOException e) {
            s.add(new String[]{"Map part no.", "(" + e.getMessage() + ")"});
        }
        try {
            long[] bi = c.bootInfo();
            StringBuilder b = new StringBuilder();
            for (long w : bi) b.append(String.format(Locale.US, "%X ", w));
            s.add(new String[]{"Boot info", b.toString().trim()});
        } catch (IOException e) {
            s.add(new String[]{"Boot info", "(" + e.getMessage() + ")"});
        }
        deviceSummary = "firmware " + fw;
        return s;
    }

    private void refreshDeviceInfo() {
        PcvClient c = requireClient();
        if (c == null) return;
        io.execute(() -> {
            List<String[]> info = readDeviceInfo(c);
            main.post(() -> showDeviceRows("", info));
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
                if (!sampler.active().isEmpty()) rememberChannels(sampler.ids());
                List<String[]> rows = new ArrayList<>();
                for (LiveSampler.Active a : sampler.active()) {
                    rows.add(new String[]{String.format(Locale.US, "%02X  %s", a.def.id, a.def.label),
                            a.size + " byte" + (a.size == 1 ? "" : "s")});
                }
                main.post(() -> {
                    showDeviceRows("Live channels reported by this PCV", rows);
                    rebuildLiveViews();
                    if (was) startLive();
                });
            } catch (IOException e) {
                fail("Probe", e);
            }
        });
    }

    // ------------------------------------------------------------ live

    /** (value view, channel index) for every tile. */
    private final List<Object[]> liveViews = new ArrayList<>();

    private void rebuildLiveViews() {
        if (liveTiles == null) return;
        liveTiles.removeAllViews();
        liveViews.clear();
        rpmGauge.setValue(Double.NaN, null);
        afrGauge.setValue(Double.NaN, null);
        afrGauge.setTarget(Double.NaN);
        tpsValue.setText("–");
        setTpsFill(0);
        List<LiveSampler.Active> act = sampler.active();
        if (act.isEmpty()) {
            TextView t = Ui.text(this, "Connect the PCV and press Start live to see every channel the unit reports.", 14, Ui.MUTED);
            t.setPadding(dp(4), dp(4), dp(4), dp(4));
            liveTiles.addView(t);
            return;
        }
        LinearLayout r = null;
        int n = 0, cols = landscape ? 4 : 2;
        for (int i = 0; i < act.size(); i++) {
            LiveSampler.Active a = act.get(i);
            if (a.def.id == Channels.RPM || a.def.id == Channels.TPS) continue;
            if (n % cols == 0) {
                r = Ui.row(this);
                r.setGravity(Gravity.TOP);
                liveTiles.addView(r, Ui.margins(this, -1, -2, 0, 0, n == 0 ? 0 : 10, 0, 0));
            }
            LinearLayout tile = Ui.card(this);
            tile.setPadding(dp(14), dp(12), dp(14), dp(12));
            TextView name = Ui.caption(this, a.def.label);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            tile.addView(name);
            LinearLayout vr = Ui.row(this);
            vr.setGravity(Gravity.BOTTOM);
            TextView val = Ui.text(this, "–", 22, Ui.TEXT);
            val.setTypeface(Ui.CONDENSED);
            val.setSingleLine(true);
            vr.addView(val);
            if (a.def.kind == Channels.Kind.NUMBER && !a.def.unit.isEmpty()) {
                TextView u = Ui.text(this, a.def.unit, 12, Ui.MUTED);
                vr.addView(u, Ui.margins(this, -2, -2, 0, 5, 0, 0, 3));
            }
            tile.addView(vr, Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
            int k = n % cols;
            r.addView(tile, Ui.margins(this, 0, -2, 1, k == 0 ? 0 : 5, 0, k == cols - 1 ? 0 : 5, 0));
            liveViews.add(new Object[]{val, i});
            n++;
        }
        while (n % cols != 0 && r != null) {
            int k = n % cols;
            r.addView(new View(this), Ui.margins(this, 0, 1, 1, k == 0 ? 0 : 5, 0, k == cols - 1 ? 0 : 5, 0));
            n++;
        }
    }

    private void setTpsFill(double pct) {
        View track = (View) tpsFill.getParent();
        int w = track.getWidth();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tpsFill.getLayoutParams();
        lp.width = (int) Math.round(w * Math.max(0, Math.min(100, pct)) / 100.0);
        tpsFill.setLayoutParams(lp);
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
        Ui.styleButton(liveBtn, Style.OUTLINE);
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
                            if (recWanted && client == c) {
                                // The link is open but the PCV stopped answering (cable glitch):
                                // save the ride, drop the link and let the reconnect pick it up again.
                                disconnect("PCV stopped answering");
                                return;
                            }
                            liveBtn.setText("Start live");
                            Ui.styleButton(liveBtn, Style.PRIMARY);
                            setStatus("Live data stopped: " + e.getMessage(), Ui.RED);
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
        stopLive(false);
    }

    /** Stops live data and finishes any recording. keepRecording: the PCV dropped out, carry on when it is back. */
    private void stopLive(boolean keepRecording) {
        liveRunning = false;
        if (liveThread != null) liveThread.interrupt();
        liveThread = null;
        if (liveBtn != null) {
            liveBtn.setText("Start live");
            Ui.styleButton(liveBtn, Style.PRIMARY);
        }
        if (!keepRecording) {
            recWanted = false;
            main.removeCallbacks(reconnectTick);
        }
        finishRecording();
    }

    private void updateRecordBtn() {
        if (recordBtn == null) return;
        if (csv != null) {
            recordBtn.setText("■ Stop rec");
            recordBtn.setBackground(Ui.ripple(Ui.shape(Ui.RED, dp(8), 0, 0), 0x44FFFFFF, dp(8)));
            recordBtn.setTextColor(0xFFFFFFFF);
        } else if (recWanted) {
            recordBtn.setText("■ Stop (waiting for PCV)");
            recordBtn.setBackground(Ui.ripple(Ui.shape(Ui.AMBER, dp(8), 0, 0), 0x44FFFFFF, dp(8)));
            recordBtn.setTextColor(0xFFFFFFFF);
        } else {
            recordBtn.setText("● Record");
            Ui.styleButton(recordBtn, Style.TONAL);
        }
    }

    private void showSample(LiveSampler.Sample s) {
        List<LiveSampler.Active> act = sampler.active();
        int ri = sampler.indexOf(Channels.RPM);
        if (ri >= 0 && ri < s.raw.length) {
            double v = act.get(ri).def.scale(s.raw[ri]);
            rpmGauge.setValue(v, String.format(Locale.US, "%.0f", v));
        }
        int ti = sampler.indexOf(Channels.TPS);
        if (ti >= 0 && ti < s.raw.length) {
            double v = act.get(ti).def.scale(s.raw[ti]);
            tpsValue.setText(act.get(ti).def.format(s.raw[ti]) + " %");
            setTpsFill(v);
        }
        int ai = sampler.indexOf(Channels.AFR1);
        if (ai >= 0 && ai < s.raw.length) {
            if (s.raw[ai] == 0) afrGauge.setValue(Double.NaN, null);
            else afrGauge.setValue(act.get(ai).def.scale(s.raw[ai]), act.get(ai).def.format(s.raw[ai]));
        }
        int gi = sampler.indexOf(Channels.TARGET_AFR1);
        if (gi >= 0 && gi < s.raw.length) afrGauge.setTarget(act.get(gi).def.scale(s.raw[gi]));
        for (Object[] v : liveViews) {
            int idx = (Integer) v[1];
            if (idx >= s.raw.length) continue;
            Channels.Def d = act.get(idx).def;
            String txt = d.format(s.raw[idx]);
            if ((d.id == Channels.AFR1 || d.id == Channels.AFR2) && s.raw[idx] == 0) txt = "no sensor";
            ((TextView) v[0]).setText(txt);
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
        if (csv != null || recWanted) {
            recWanted = false;
            main.removeCallbacks(reconnectTick);
            finishRecording();
            if (client == null && connectBtn != null) {
                connectBtn.setText("Connect");
                Ui.styleButton(connectBtn, Style.PRIMARY);
                setStatus("Not connected", Ui.MUTED);
            }
            return;
        }
        if (requireClient() == null) return;
        recWanted = true;
        // PCV_LOG__DD_MM_YYYY_HHMM (24-hour start time, phone clock). A colon can't be in a file name, so 20:11 is 2011.
        String base = "PCV_LOG__" + new SimpleDateFormat("dd_MM_yyyy_HHmm", Locale.US).format(new Date());
        rideStamp = base;
        for (int k = 2; new File(ridesDir(), rideStamp + ".csv").exists(); k++) rideStamp = base + "_" + k;
        ridePart = 0;
        startRecording();
    }

    /** Opens a new part file for the current ride. Rows are flushed every second, so a crash loses at most that. */
    private void startRecording() {
        if (!liveRunning) startLive();
        if (!liveRunning) {
            updateRecordBtn();
            return;
        }
        try {
            File dir = ridesDir();
            ridePart++;
            csvFile = new File(dir, rideStamp + (ridePart > 1 ? "_part" + ridePart : "") + ".csv");
            Writer w = new BufferedWriter(new FileWriter(csvFile));
            StringBuilder h = new StringBuilder("time_ms");
            for (LiveSampler.Active a : sampler.active()) h.append(',').append(a.def.name);
            w.write(h.append('\n').toString());
            w.flush();
            synchronized (this) {
                csv = w;
                csvRows = 0;
            }
            log("Recording to " + csvFile.getName());
        } catch (IOException e) {
            recWanted = false;
            fail("Record", e);
        }
        updateRecordBtn();
    }

    private File ridesDir() {
        File dir = new File(getExternalFilesDir(null), "rides");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private synchronized void writeCsv(LiveSampler.Sample s) {
        if (csv == null) return;
        StringBuilder b = new StringBuilder().append(s.timeMs);
        List<LiveSampler.Active> act = sampler.active();
        for (int i = 0; i < s.raw.length; i++) b.append(',').append(act.get(i).def.format(s.raw[i]));
        try {
            csv.write(b.append('\n').toString());
            if (++csvRows % 10 == 0) csv.flush();
        } catch (IOException e) {
            log("Recording write failed: " + e.getMessage());
            try { csv.close(); } catch (IOException ignored) { }
            csv = null;
        }
    }

    /** Closes the open part file, if any, and copies it to Downloads/PCV Mobile. */
    private void finishRecording() {
        File f;
        int rows;
        synchronized (this) {
            f = csv != null ? csvFile : null;
            rows = csvRows;
            if (csv != null) {
                try { csv.close(); } catch (IOException ignored) { }
                csv = null;
            }
        }
        updateRecordBtn();
        if (f == null) return;
        if (rows == 0) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return;
        }
        exportRide(f);
    }

    private void exportRide(File f) {
        new Thread(() -> {
            try {
                String where = saveToDownloads(f);
                //noinspection ResultOfMethodCallIgnored
                new File(f.getPath() + ".saved").createNewFile();
                main.post(() -> {
                    log("Ride saved to " + where);
                    toast("Ride saved to " + where);
                });
            } catch (IOException e) {
                main.post(() -> log("Could not save " + f.getName() + " to Downloads (" + e.getMessage()
                        + "). It is kept in the app; use Export CSV."));
            }
        }, "ride-export").start();
    }

    private String saveToDownloads(File f) throws IOException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException("needs Android 10 or newer");
        ContentResolver r = getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PCV Mobile");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("could not create the file");
        try (OutputStream o = r.openOutputStream(u); InputStream in = new FileInputStream(f)) {
            if (o == null) throw new IOException("could not open the file");
            copy(in, o);
        } catch (IOException e) {
            r.delete(u, null, null);
            throw e;
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        r.update(u, v, null, null);
        return "Downloads/PCV Mobile/" + f.getName();
    }

    private static void copy(InputStream in, OutputStream o) throws IOException {
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
    }

    /** Rides left unsaved by a crash or the app being killed are saved to Downloads at the next start. */
    private void recoverRides() {
        File[] fs = ridesDir().listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.getName().endsWith(".csv") || new File(f.getPath() + ".saved").exists()) continue;
            if (f.length() < 200) continue;
            log("Saving ride left over from last time: " + f.getName());
            exportRide(f);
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
        tuneBase = null;
        undo.clear();
        updateHome();
        tableChips.removeAllViews();
        chipButtons.clear();
        chipTables.clear();
        List<PcvMap.DataBlock> seen = new ArrayList<>();
        for (int i = 0; i < m.tables.size(); i++) {
            PcvMap.Table t = m.tables.get(i);
            boolean dup = false;
            for (PcvMap.DataBlock b : seen) if (b == t.block) dup = true;
            if (dup) continue;
            seen.add(t.block);
            final int idx = i;
            Button chip = Ui.button(this, chipName(m, t), Style.CHIP, v -> selectTable(idx));
            tableChips.addView(chip, Ui.margins(this, -2, -2, 0, 0, 0, 8, 0));
            chipButtons.add(chip);
            chipTables.add(i);
        }
        tableCard.setVisibility(View.VISIBLE);
        selectTable(chipTables.isEmpty() ? -1 : chipTables.get(0));
        showTab(TAB_MAP);
    }

    private static String chipName(PcvMap m, PcvMap.Table t) {
        int n = m.tablesUsing(t.block).size();
        if (n <= 1) return t.name();
        if (t.kind() == PcvMap.Kind.FUEL) return "Fuel · all " + n + " cyl";
        return t.name() + " ×" + n;
    }

    private void selectTable(int pos) {
        if (map == null || pos < 0 || pos >= map.tables.size()) return;
        tableIdx = pos;
        PcvMap.Table t = map.tables.get(pos);
        for (int i = 0; i < chipButtons.size(); i++) {
            Ui.styleButton(chipButtons.get(i), map.tables.get(chipTables.get(i)).block == t.block ? Style.CHIP_ON : Style.CHIP);
        }
        tableView.setTable(t);
        PcvMap.Table cmp = null;
        PcvMap ref = deviceMap != null ? deviceMap : tuneBase;
        if (ref != null) {
            for (PcvMap.Table d : ref.tables) if (d.id == t.id && d.cells() == t.cells()) cmp = d;
        }
        tableView.setCompare(cmp);
        List<PcvMap.Table> sh = map.tablesUsing(t.block);
        mapSource.setText(map.sourceName.toUpperCase(Locale.ROOT));
        mapTitle.setText(sh.size() > 1 && t.kind() == PcvMap.Kind.FUEL ? "Fuel · all cylinders" : t.name());
        StringBuilder info = new StringBuilder(String.format(Locale.US, "%d × %d cells · %s by %s · values in %s",
                t.rows(), t.cols(), t.y.name(), t.x.name(), t.unit()));
        if (sh.size() > 1) info.append("\nShared by ").append(sh.size()).append(" tables in the PCV: editing this edits all of them.");
        if (cmp != null) info.append(deviceMap != null ? "\nAmber values differ from what is in the PCV." : "\nAmber values were changed by Tune from rides.");
        mapInfo.setText(info.toString());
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
        selInfo.setText(String.format(Locale.US, "%s %s–%s  ·  %s %s–%s  ·  %d cell%s  ·  avg %s %s",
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
        e.setGravity(Gravity.TOP);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        new AlertDialog.Builder(this).setTitle("Map notes").setMessage("Saved inside the .pvm file.").setView(wrap)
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
                requireEngineOff(c);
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
                boolean answered = DeviceMapIO.execute(c, snapshot, plan, (w, d, t) -> busyText(w + " (" + d + "/" + t + ")"));
                log("Map written and verified (" + plan.changedBytes + " cells)"
                        + (answered ? "" : "; the PCV did not answer 'leave edit mode' (it is storing the map), which is normal"));
                main.post(() -> {
                    unbusy();
                    deviceMap = snapshot.copy();
                    selectTable(tableIdx);
                    // The PCV stores the map after leaving edit mode and doesn't answer for a while,
                    // so live data is not restarted here.
                    new AlertDialog.Builder(this).setTitle("Done")
                            .setMessage("Written and verified by reading it back. The PCV is now storing the map and won't answer for a few seconds. "
                                    + "Turn the ignition off and on, reconnect, and use Read PCV to see the stored map before starting the engine.")
                            .setPositiveButton("OK", null).show();
                });
            } catch (IOException e) {
                c.clearWriteWindows();
                fail("Write map", e);
            }
        });
    }

    /** Refuses unless the PCV reports 0 rpm. */
    private void requireEngineOff(PcvClient c) throws IOException {
        int rpmIdx = sampler.indexOf(Channels.RPM);
        if (rpmIdx < 0) {
            sampler.probe(c, this::log);
            rpmIdx = sampler.indexOf(Channels.RPM);
            main.post(this::rebuildLiveViews);
        }
        if (rpmIdx < 0) throw new IOException("Can't read engine RPM from the PCV, so writing is refused. Check the Log tab.");
        LiveSampler.Sample s = sampler.poll(c);
        if (s.raw[rpmIdx] != 0) throw new IOException("Engine is running (" + s.raw[rpmIdx] + " rpm). Stop the engine, leave the ignition on, and try again.");
    }

    // ------------------------------------------------------------ AutoTune settings

    private void openAutoTune() {
        PcvClient c = requireClient();
        if (c == null) return;
        boolean wasLive = liveRunning;
        stopLive();
        busy("Reading AutoTune settings…");
        io.execute(() -> {
            try {
                AutoTuneConfig cfg = AutoTuneConfig.read(c);
                log(String.format(Locale.US, "AutoTune settings: feature table %04X, block %04X, enabled=%b",
                        cfg.featureAddr, cfg.autoTuneAddr, cfg.enabled()));
                main.post(() -> {
                    unbusy();
                    showAutoTune(c, cfg, wasLive);
                });
            } catch (IOException e) {
                fail("Read AutoTune settings", e);
                if (wasLive) main.post(this::startLive);
            }
        });
    }

    private void showAutoTune(PcvClient c, AutoTuneConfig cfg, boolean wasLive) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        CheckBox enabled = check("AutoTune on", cfg.enabled());
        f.addView(enabled);
        EditText enrich = numberField(String.valueOf(cfg.maxEnrichment()), false);
        EditText enlean = numberField(String.valueOf(cfg.maxEnleanment()), false);
        f.addView(labeled("Max fuel it may add (%)", enrich));
        f.addView(labeled("Max fuel it may remove (%)", enlean));
        CheckBox reqRun = check("Wait for engine run time", cfg.requireRunTime());
        EditText runTime = numberField(fmt(cfg.runTimeSeconds()), false);
        f.addView(reqRun, Ui.margins(this, -1, -2, 0, 0, 10, 0, 0));
        f.addView(labeled("Run time (s)", runTime));
        CheckBox reqTemp = check("Wait for engine temperature", cfg.requireTemperature());
        EditText temp = numberField(fmt(cfg.engineTemperature()), true);
        f.addView(reqTemp, Ui.margins(this, -1, -2, 0, 0, 10, 0, 0));
        f.addView(labeled("Engine temperature", temp));
        f.addView(Ui.text(this, String.format(Locale.US,
                "Read from the PCV, not editable here: target AFR range %.1f–%.1f, sample AFR range %.1f–%.1f, closed-loop rate %d.",
                cfg.minTargetAfr(), cfg.maxTargetAfr(), cfg.minSampleAfr(), cfg.maxSampleAfr(), cfg.closedLoopRate()),
                12, Ui.MUTED), Ui.margins(this, -1, -2, 0, 0, 12, 0, 4));
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        new AlertDialog.Builder(this).setTitle("AutoTune settings").setView(sv)
                .setPositiveButton("Save to PCV", (d, w) -> {
                    try {
                        cfg.setEnabled(enabled.isChecked());
                        cfg.setMaxEnrichment(parseInt(enrich));
                        cfg.setMaxEnleanment(parseInt(enlean));
                        cfg.setRequireRunTime(reqRun.isChecked());
                        cfg.setRunTimeSeconds(parseNum(runTime));
                        cfg.setRequireTemperature(reqTemp.isChecked());
                        cfg.setEngineTemperature(parseNum(temp));
                    } catch (IllegalArgumentException ex) {
                        toast(ex.getMessage());
                        if (wasLive) startLive();
                        return;
                    }
                    if (!cfg.changed()) {
                        toast("Nothing changed");
                        if (wasLive) startLive();
                        return;
                    }
                    writeAutoTune(c, cfg, wasLive);
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    if (wasLive) startLive();
                })
                .setCancelable(false).show();
    }

    private void writeAutoTune(PcvClient c, AutoTuneConfig cfg, boolean wasLive) {
        busy("Writing AutoTune settings…");
        io.execute(() -> {
            try {
                requireEngineOff(c);
                File b = saveConfigBackup(cfg);
                cfg.write(c);
                log("AutoTune settings written and verified (backup " + b.getName() + ")");
                main.post(() -> {
                    unbusy();
                    new AlertDialog.Builder(this).setTitle("Done")
                            .setMessage("AutoTune is now " + (cfg.enabled() ? "ON" : "OFF")
                                    + ". Written and verified by reading it back.\n\nTurn the ignition off and on before starting the engine.")
                            .setPositiveButton("OK", null).show();
                    if (wasLive) startLive();
                });
            } catch (IOException e) {
                fail("Write AutoTune settings", e);
            }
        });
    }

    /** Text file with the original bytes and their FRAM addresses, for manual recovery. */
    private File saveConfigBackup(AutoTuneConfig cfg) throws IOException {
        File dir = new File(getExternalFilesDir(null), "backups");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File f = new File(dir, "pcv-autotune-before-" + stamp() + ".txt");
        try (FileWriter w = new FileWriter(f)) {
            w.write(String.format(Locale.US, "Feature Address Table @ FRAM %04X\n%s\n", cfg.featureAddr, HidFrame.hex(cfg.originalFeatureBytes())));
            w.write(String.format(Locale.US, "AutoTune settings @ FRAM %04X\n%s\n", cfg.autoTuneAddr, HidFrame.hex(cfg.originalBlockBytes())));
        }
        return f;
    }

    // ------------------------------------------------------------ other features

    private void openFeatures() {
        PcvClient c = requireClient();
        if (c == null) return;
        boolean wasLive = liveRunning;
        stopLive();
        busy("Reading feature settings…");
        io.execute(() -> {
            try {
                List<FeatureConfig> list = FeatureConfig.readAll(c);
                for (FeatureConfig fc : list) {
                    log(String.format(Locale.US, "%s: block %04X, %s, %s", fc.kind.title, fc.blockAddr,
                            fc.enabled() ? "on" : "off", HidFrame.hex(fc.originalBlockBytes())));
                }
                main.post(() -> {
                    unbusy();
                    showFeatureList(c, list, wasLive);
                });
            } catch (IOException e) {
                fail("Read feature settings", e);
                if (wasLive) main.post(this::startLive);
            }
        });
    }

    private void showFeatureList(PcvClient c, List<FeatureConfig> list, boolean wasLive) {
        if (list.isEmpty()) {
            toast("This PCV has none of these features");
            if (wasLive) startLive();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = list.get(i).kind.title + "  —  " + (list.get(i).enabled() ? "ON" : "off");
        }
        new AlertDialog.Builder(this).setTitle("PCV features")
                .setItems(names, (d, w) -> showFeature(c, list.get(w), wasLive))
                .setNegativeButton("Close", (d, w) -> {
                    if (wasLive) startLive();
                })
                .setCancelable(false).show();
    }

    private void showFeature(PcvClient c, FeatureConfig cfg, boolean wasLive) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        CheckBox enabled = check(cfg.kind.title + " on", cfg.enabled());
        f.addView(enabled);
        List<FeatureConfig.Field> fields = cfg.kind.fields;
        View[] inputs = new View[fields.size()];
        for (int i = 0; i < inputs.length; i++) {
            FeatureConfig.Field fd = fields.get(i);
            double v = cfg.get(fd);
            if (fd.options != null) {
                Button b = Ui.button(this, "", Style.OUTLINE, null);
                int cur = (int) v;
                b.setTag(cur);
                b.setText(cur >= 0 && cur < fd.options.length ? fd.options[cur] : "Value " + cur);
                b.setOnClickListener(x -> {
                    int n = ((Integer) b.getTag() + 1) % fd.options.length;
                    if (n < 0) n = 0;
                    b.setTag(n);
                    b.setText(fd.options[n]);
                });
                inputs[i] = b;
            } else {
                inputs[i] = numberField(fd.scale > 1 ? fmt3(v) : fmt(v), fd.signed());
            }
            f.addView(labeled(fd.label, inputs[i]), Ui.margins(this, -1, -2, 0, 0, 4, 0, 0));
        }
        f.addView(Ui.text(this, cfg.readOnlySummary(), 12, Ui.MUTED), Ui.margins(this, -1, -2, 0, 0, 12, 0, 4));
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        new AlertDialog.Builder(this).setTitle(cfg.kind.title).setView(sv)
                .setPositiveButton("Save to PCV", (d, w) -> {
                    try {
                        cfg.setEnabled(enabled.isChecked());
                        for (int i = 0; i < inputs.length; i++) {
                            FeatureConfig.Field fd = fields.get(i);
                            double v = fd.options != null ? (Integer) inputs[i].getTag() : parseNum((EditText) inputs[i]);
                            cfg.set(fd, v);
                        }
                    } catch (IllegalArgumentException ex) {
                        toast(ex.getMessage());
                        if (wasLive) startLive();
                        return;
                    }
                    if (!cfg.changed()) {
                        toast("Nothing changed");
                        if (wasLive) startLive();
                        return;
                    }
                    writeFeature(c, cfg, wasLive);
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    if (wasLive) startLive();
                })
                .setCancelable(false).show();
    }

    private void writeFeature(PcvClient c, FeatureConfig cfg, boolean wasLive) {
        busy("Writing " + cfg.kind.title + " settings…");
        io.execute(() -> {
            try {
                requireEngineOff(c);
                File b = saveFeatureBackup(cfg);
                cfg.write(c);
                log(cfg.kind.title + " settings written and verified (backup " + b.getName() + ")");
                main.post(() -> {
                    unbusy();
                    new AlertDialog.Builder(this).setTitle("Done")
                            .setMessage(cfg.kind.title + " is now " + (cfg.enabled() ? "ON" : "OFF")
                                    + ". Written and verified by reading it back.\n\nTurn the ignition off and on before starting the engine.")
                            .setPositiveButton("OK", null).show();
                    if (wasLive) startLive();
                });
            } catch (IOException e) {
                fail("Write " + cfg.kind.title + " settings", e);
            }
        });
    }

    private File saveFeatureBackup(FeatureConfig cfg) throws IOException {
        File dir = new File(getExternalFilesDir(null), "backups");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String tag = cfg.kind.name().toLowerCase(Locale.US).replace('_', '-');
        File f = new File(dir, "pcv-" + tag + "-before-" + stamp() + ".txt");
        try (FileWriter w = new FileWriter(f)) {
            w.write(String.format(Locale.US, "Feature Address Table @ FRAM %04X\n%s\n", cfg.featureAddr, HidFrame.hex(cfg.originalFeatureBytes())));
            w.write(String.format(Locale.US, "%s settings @ FRAM %04X\n%s\n", cfg.kind.title, cfg.blockAddr, HidFrame.hex(cfg.originalBlockBytes())));
        }
        return f;
    }

    /** Up to three decimals, for values stored in finer units (µs, ms, tenths). */
    private static String fmt3(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        String s = String.format(Locale.US, "%.3f", v);
        return s.replaceAll("0+$", "");
    }

    private CheckBox check(String label, boolean on) {
        CheckBox b = new CheckBox(this);
        b.setText(label);
        b.setTextColor(Ui.TEXT);
        b.setChecked(on);
        return b;
    }

    private EditText numberField(String value, boolean signed) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | (signed ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        e.setText(value);
        e.setTextColor(Ui.TEXT);
        e.setSelectAllOnFocus(true);
        return e;
    }

    private View labeled(String label, View field) {
        LinearLayout r = Ui.row(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(Ui.text(this, label, 14, Ui.MUTED), new LinearLayout.LayoutParams(0, -2, 1.4f));
        r.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }

    private static double parseNum(EditText e) {
        try {
            return Double.parseDouble(e.getText().toString().trim().replace(',', '.'));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Not a number: " + e.getText());
        }
    }

    private static int parseInt(EditText e) {
        double v = parseNum(e);
        if (v != Math.rint(v)) throw new IllegalArgumentException("Whole numbers only: " + e.getText());
        return (int) v;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.1f", v);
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

    // ------------------------------------------------------------ tune from rides

    private Tuner.Settings tuneSettings() {
        SharedPreferences p = getSharedPreferences("tune", MODE_PRIVATE);
        Tuner.Settings s = new Tuner.Settings();
        try {
            s.filter = Tuner.Filter.valueOf(p.getString("filter", s.filter.name()));
        } catch (IllegalArgumentException ignored) { }
        s.minSamples = p.getInt("minSamples", s.minSamples);
        s.maxTrim = p.getInt("maxTrim", s.maxTrim);
        s.skipWarmUp = p.getBoolean("skipWarmUp", s.skipWarmUp);
        s.dropStuck = p.getBoolean("dropStuck", s.dropStuck);
        s.autoDelay = p.getBoolean("autoDelay", s.autoDelay);
        s.fixedDelay = p.getFloat("fixedDelay", (float) s.fixedDelay);
        return s;
    }

    private void saveTuneSettings(Tuner.Settings s) {
        getSharedPreferences("tune", MODE_PRIVATE).edit()
                .putString("filter", s.filter.name())
                .putInt("minSamples", s.minSamples)
                .putInt("maxTrim", s.maxTrim)
                .putBoolean("skipWarmUp", s.skipWarmUp)
                .putBoolean("dropStuck", s.dropStuck)
                .putBoolean("autoDelay", s.autoDelay)
                .putFloat("fixedDelay", (float) s.fixedDelay)
                .apply();
    }

    /** Files picked this session first, then the app's own rides, newest first. */
    private void refreshTuneRides() {
        Map<String, Object> picked = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : tuneRides.entrySet()) if (e.getValue() instanceof Uri) picked.put(e.getKey(), e.getValue());
        tuneRides.clear();
        tuneRides.putAll(picked);
        File[] fs = ridesDir().listFiles();
        List<File> files = new ArrayList<>();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".csv") && f.length() > 0) files.add(f);
        files.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = 0; i < files.size() && i < 60; i++) tuneRides.putIfAbsent(files.get(i).getName(), files.get(i));
    }

    private void openTune() {
        if (map == null) {
            new AlertDialog.Builder(this).setTitle("Tune from rides")
                    .setMessage("First load the map that was in the PCV when you recorded the rides: Read PCV, or Open its .pvm file.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        refreshTuneRides();
        Tuner.Settings s = tuneSettings();
        AlertDialog[] dlg = new AlertDialog[1];
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(22), dp(6), dp(22), dp(8));
        col.addView(Ui.text(this, "Tick the rides recorded with this map in the PCV. The trims go into the map here in the app; you then Save it or Send it to the PCV.", 13, Ui.MUTED));

        col.addView(Ui.caption(this, "Rides"), Ui.margins(this, -2, -2, 0, 0, 16, 0, 2));
        if (tuneRides.isEmpty()) {
            col.addView(Ui.text(this, "No rides yet. Record one on the Live tab, or add CSV files.", 14, Ui.TEXT));
        }
        for (Map.Entry<String, Object> e : tuneRides.entrySet()) {
            String name = e.getKey();
            String size = e.getValue() instanceof File ? "  ·  " + sizeText(((File) e.getValue()).length()) : "  ·  added file";
            CheckBox cb = check(name + size, tuneChecked.contains(name));
            cb.setOnCheckedChangeListener((v, on) -> {
                if (on) tuneChecked.add(name);
                else tuneChecked.remove(name);
            });
            col.addView(cb);
        }
        LinearLayout addRow = Ui.row(this);
        addRow.addView(Ui.button(this, "Add CSV files…", Style.OUTLINE, v -> {
            saveTuneSettings(s);
            if (dlg[0] != null) dlg[0].dismiss();
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_TUNE_CSV);
        }));
        col.addView(addRow, Ui.margins(this, -2, -2, 0, 0, 6, 0, 0));

        col.addView(Ui.caption(this, "Sample filter"), Ui.margins(this, -2, -2, 0, 0, 18, 0, 6));
        Tuner.Filter[] filters = Tuner.Filter.values();
        col.addView(hscroll(chipGroup(new String[]{"Strict", "Normal", "Loose"}, s.filter.ordinal(), k -> s.filter = filters[k])));
        col.addView(Ui.text(this, "Strict: throttle and rpm steady until the AFR reading. Loose: more samples, less exact.", 12, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));

        TextView minL = Ui.caption(this, "Min samples per cell: " + s.minSamples);
        col.addView(minL, Ui.margins(this, -2, -2, 0, 0, 18, 0, 0));
        SeekBar minB = new SeekBar(this);
        minB.setMax(38);
        minB.setProgress(Math.max(0, Math.min(38, s.minSamples - 2)));
        minB.setOnSeekBarChangeListener(seek(p -> {
            s.minSamples = p + 2;
            minL.setText(("Min samples per cell: " + s.minSamples).toUpperCase(Locale.ROOT));
        }));
        col.addView(minB);

        col.addView(Ui.caption(this, "Max trim"), Ui.margins(this, -2, -2, 0, 0, 14, 0, 6));
        int[] caps = {5, 10, 15, 20, 25};
        int capIdx = 3;
        for (int i = 0; i < caps.length; i++) if (caps[i] == s.maxTrim) capIdx = i;
        col.addView(hscroll(chipGroup(new String[]{"±5 %", "±10 %", "±15 %", "±20 %", "±25 %"}, capIdx, k -> s.maxTrim = caps[k])));

        CheckBox warm = check("Skip warm-up (first 10 minutes of running, added up across short stops). Untick if the engine was already warm.", s.skipWarmUp);
        warm.setOnCheckedChangeListener((v, on) -> s.skipWarmUp = on);
        col.addView(warm, Ui.margins(this, -1, -2, 0, 0, 14, 0, 0));

        CheckBox stuck = check("Leave out stuck AFR readings (the same value for over 0.5 s while the engine runs). A live sensor changes every sample; a frozen one is stale data.", s.dropStuck);
        stuck.setOnCheckedChangeListener((v, on) -> s.dropStuck = on);
        col.addView(stuck, Ui.margins(this, -1, -2, 0, 0, 6, 0, 0));

        col.addView(Ui.caption(this, "AFR delay"), Ui.margins(this, -2, -2, 0, 0, 14, 0, 6));
        TextView fixL = Ui.text(this, "", 13, Ui.TEXT);
        SeekBar fixB = new SeekBar(this);
        fixB.setMax(40);
        fixB.setProgress((int) Math.round(s.fixedDelay / 0.02));
        Runnable fixShow = () -> {
            fixL.setText(String.format(Locale.US, "Fixed delay %.2f s", s.fixedDelay));
            fixL.setVisibility(s.autoDelay ? View.GONE : View.VISIBLE);
            fixB.setVisibility(s.autoDelay ? View.GONE : View.VISIBLE);
        };
        fixB.setOnSeekBarChangeListener(seek(p -> {
            s.fixedDelay = p * 0.02;
            fixShow.run();
        }));
        col.addView(hscroll(chipGroup(new String[]{"Auto (measured from the rides)", "Fixed"}, s.autoDelay ? 0 : 1, k -> {
            s.autoDelay = k == 0;
            fixShow.run();
        })));
        col.addView(fixL, Ui.margins(this, -2, -2, 0, 0, 8, 0, 0));
        col.addView(fixB);
        fixShow.run();

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        dlg[0] = new AlertDialog.Builder(this).setTitle("Tune from rides").setView(sv)
                .setPositiveButton("Calculate", null)
                .setNegativeButton("Cancel", (d, w) -> saveTuneSettings(s))
                .show();
        dlg[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<String> names = new ArrayList<>();
            List<Object> srcs = new ArrayList<>();
            for (Map.Entry<String, Object> e : tuneRides.entrySet()) {
                if (tuneChecked.contains(e.getKey())) {
                    names.add(e.getKey());
                    srcs.add(e.getValue());
                }
            }
            if (names.isEmpty()) {
                toast("Tick at least one ride");
                return;
            }
            saveTuneSettings(s);
            dlg[0].dismiss();
            runTune(names, srcs, s);
        });
    }

    private interface IntPick {
        void pick(int k);
    }

    /** A row of chips with one selected. */
    private LinearLayout chipGroup(String[] labels, int selected, IntPick onPick) {
        LinearLayout row = Ui.row(this);
        List<Button> bs = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            Button b = Ui.button(this, labels[i], i == selected ? Style.CHIP_ON : Style.CHIP, v -> {
                for (int j = 0; j < bs.size(); j++) Ui.styleButton(bs.get(j), j == k ? Style.CHIP_ON : Style.CHIP);
                onPick.pick(k);
            });
            bs.add(b);
        }
        addChips(row, bs.toArray(new View[0]));
        return row;
    }

    private static SeekBar.OnSeekBarChangeListener seek(IntPick onChange) {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) { onChange.pick(p); }

            @Override
            public void onStartTrackingTouch(SeekBar b) { }

            @Override
            public void onStopTrackingTouch(SeekBar b) { }
        };
    }

    private static String sizeText(long bytes) {
        if (bytes >= 1 << 20) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return Math.max(1, bytes / 1024) + " KB";
    }

    private void addTuneDocuments(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData cd = data.getClipData();
        if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) uris.add(cd.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        for (Uri u : uris) {
            String name = displayName(u);
            if (!name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
                toast(name + " is not a .csv ride log");
                continue;
            }
            tuneRides.remove(name);
            tuneRides.put(name, u);
            tuneChecked.add(name);
        }
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) { }
        return nameOf(u);
    }

    private Reader openRide(Object src) throws IOException {
        InputStream in = src instanceof File ? new FileInputStream((File) src) : getContentResolver().openInputStream((Uri) src);
        if (in == null) throw new IOException("Cannot open the file");
        return new InputStreamReader(in, StandardCharsets.UTF_8);
    }

    private void runTune(List<String> names, List<Object> srcs, Tuner.Settings s) {
        PcvMap m = map;
        busy("Reading rides…");
        io.execute(() -> {
            try {
                List<RideLog> logs = new ArrayList<>();
                for (int i = 0; i < names.size(); i++) {
                    busyText("Reading " + names.get(i) + "…");
                    try (Reader r = openRide(srcs.get(i))) {
                        logs.add(RideLog.parse(names.get(i), r));
                    }
                }
                // In the order they were recorded, so the warm-up time adds up across stops.
                logs.sort((a, b) -> {
                    double ta = a.parts.get(0).abs, tb = b.parts.get(0).abs;
                    if (!Double.isNaN(ta) && !Double.isNaN(tb)) return Double.compare(ta, tb);
                    return a.parts.get(0).name.compareTo(b.parts.get(0).name);
                });
                busyText("Working out the trims…");
                RideLog ride = RideLog.merge(logs);
                Tuner.Result res = Tuner.run(ride, m, s);
                StringBuilder l = new StringBuilder(String.format(Locale.US, "Tune from rides: %d ride(s), %.1f min, filter %s, min %d, max ±%d %%, skip warm-up %s, drop stuck AFR %s, delay %s",
                        logs.size(), ride.duration() / 60, s.filter, s.minSamples, s.maxTrim, s.skipWarmUp, s.dropStuck,
                        s.autoDelay && res.delay != null ? String.format(Locale.US, "auto (%.3f + %.3f×1000/rpm, %d snaps)", res.delay.a, res.delay.b, res.delay.n)
                                : String.format(Locale.US, "fixed %.2f s", s.fixedDelay)));
                for (Tuner.TableResult t : res.tables) {
                    l.append("\n  ").append(t.label()).append(": ")
                            .append(t.error != null ? t.error : String.format(Locale.US, "AFR %d, %d good samples, %d trims, %d limited", t.sensor + 1, t.used, t.trimmed, t.capped));
                }
                log(l.toString());
                main.post(() -> {
                    unbusy();
                    if (map == m) showTuneResult(res, ride, s, m);
                });
            } catch (IOException | RuntimeException e) {
                fail("Tune from rides", e);
            }
        });
    }

    private void showTuneResult(Tuner.Result res, RideLog ride, Tuner.Settings s, PcvMap m) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(6), dp(18), dp(8));
        int rides = ride.parts.size();
        StringBuilder top = new StringBuilder(String.format(Locale.US, "%d ride%s, %.1f minutes. ", rides, rides == 1 ? "" : "s", (ride.duration() - RideLog.GAP * (rides - 1)) / 60));
        if (s.autoDelay && res.delay != null) {
            Tuner.DelayFit f = res.delay;
            top.append(String.format(Locale.US, "AFR delay measured from %d throttle snaps: ", f.n));
            if (f.b > 0) {
                List<String> pts = new ArrayList<>();
                for (int r : new int[]{1500, 2000, 3000, 4000, 6000, 8000, 10000}) {
                    if (r >= f.rmin * 0.8 && r <= f.rmax * 1.25) pts.add(String.format(Locale.US, "%.2f s at %,d", f.at(r), r));
                }
                if (pts.isEmpty()) pts.add(String.format(Locale.US, "%.2f s at %,d", f.at(f.rmin), Math.round(f.rmin / 100) * 100));
                top.append(TextUtils.join(", ", pts)).append(" rpm.");
            } else {
                top.append(String.format(Locale.US, "%.2f s at every rpm.", f.a));
            }
        } else if (s.autoDelay) {
            top.append(String.format(Locale.US, "Only %d usable throttle snaps (4 are needed), so the fixed delay of %.2f s is used.", res.snaps, s.fixedDelay));
        } else {
            top.append(String.format(Locale.US, "Fixed AFR delay of %.2f s.", s.fixedDelay));
        }
        col.addView(Ui.text(this, top.toString(), 13, Ui.MUTED));

        for (Tuner.TableResult t : res.tables) {
            col.addView(Ui.caption(this, t.label()), Ui.margins(this, -2, -2, 0, 0, 18, 0, 4));
            if (t.error != null) {
                col.addView(Ui.text(this, t.error, 14, Ui.RED));
                continue;
            }
            StringBuilder b = new StringBuilder(String.format(Locale.US, "Checked against AFR %d. %,d of %,d samples are good. %d cell%s get a trim",
                    t.sensor + 1, t.used, ride.n, t.trimmed, t.trimmed == 1 ? "" : "s"));
            if (t.capped > 0) b.append(String.format(Locale.US, ", %d limited to ±%d %%", t.capped, s.maxTrim));
            b.append('.');
            if (t.thin > 0) b.append(String.format(Locale.US, " %d more have fewer than %d good samples (empty).", t.thin, s.minSamples));
            col.addView(Ui.text(this, b.toString(), 14, Ui.TEXT));
            Integer at = t.leftOut.get("AutoTune correcting");
            if (at != null && at > t.used) {
                col.addView(Ui.text(this, "AutoTune was correcting in these rides, so those samples are left out: record with AutoTune off.", 13, Ui.AMBER), Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
            }
            List<Map.Entry<String, Integer>> why = new ArrayList<>(t.leftOut.entrySet());
            why.sort((x, y) -> y.getValue() - x.getValue());
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < why.size() && i < 4; i++) parts.add(String.format(Locale.US, "%s %,d", why.get(i).getKey(), why.get(i).getValue()));
            if (!parts.isEmpty()) col.addView(Ui.text(this, "Left out: " + TextUtils.join(" · ", parts), 12, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 4, 0, 0));
            View preview = trimPreview(t);
            if (preview != null) col.addView(preview, Ui.margins(this, -1, -2, 0, 0, 8, 0, 0));
            else col.addView(Ui.text(this, "No cell has enough good samples. Lower Min samples, try Loose, or untick Skip warm-up if the engine was warm.", 13, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 6, 0, 0));
        }
        col.addView(Ui.text(this, "Numbers are the change in fuel %: orange adds fuel (was lean), blue takes fuel away (was rich).", 12, Ui.MUTED), Ui.margins(this, -2, -2, 0, 0, 14, 0, 0));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        int n = res.trimmed();
        AlertDialog.Builder bd = new AlertDialog.Builder(this).setTitle(n > 0 ? n + " trims" : "No trims").setView(sv)
                .setNeutralButton("Settings", (d, w) -> openTune())
                .setNegativeButton("Close", null);
        if (n > 0) bd.setPositiveButton("Apply to map", (d, w) -> applyTune(res, m));
        bd.show();
    }

    /** The trims of one table as a view-only grid, cropped to the rows that have any. */
    private View trimPreview(Tuner.TableResult t) {
        PcvMap.Table ft = t.table;
        int C = ft.cols(), r0 = -1, r1 = -1;
        for (int q = 0; q < t.cells.length; q++) {
            if (t.cells[q] == null) continue;
            if (r0 < 0) r0 = q / C;
            r1 = q / C;
        }
        if (r0 < 0) return null;
        int R = r1 - r0 + 1;
        byte[] yr = new byte[PcvMap.AXIS_RECORD];
        yr[0] = (byte) R;
        yr[1] = ft.y.raw[1];
        System.arraycopy(ft.y.raw, 4 + 2 * r0, yr, 4, 2 * R);
        byte[] data = new byte[R * C];
        boolean[] blank = new boolean[R * C];
        for (int row = r0; row <= r1; row++) {
            for (int c = 0; c < C; c++) {
                Tuner.Cell cell = t.cells[row * C + c];
                int q = (row - r0) * C + c;
                if (cell == null) blank[q] = true;
                else data[q] = (byte) cell.trim;
            }
        }
        TableView tv = new TableView(this);
        tv.setTable(new PcvMap.Table(0x7EL << 24, ft.x, new PcvMap.Axis(yr), new PcvMap.DataBlock(data)));
        tv.setBlank(blank);
        tv.setReadOnly(true);
        return tv;
    }

    private void applyTune(Tuner.Result res, PcvMap m) {
        if (map != m) {
            toast("The map changed; run Tune again");
            return;
        }
        PcvMap before = map.copy();
        snapshotAll();
        int n = Tuner.apply(res);
        tuneBase = before;
        log("Tune from rides: " + n + " fuel cells changed in the map in the app");
        for (int i : chipTables) {
            if (map.tables.get(i).kind() == PcvMap.Kind.FUEL) {
                selectTable(i);
                break;
            }
        }
        showTab(TAB_MAP);
        new AlertDialog.Builder(this).setTitle(n + " fuel cells changed")
                .setMessage("The trims are in the map here in the app (amber cells). Save it as a .pvm, or Send to PCV with the engine off. Undo puts the old values back.\n\n"
                        + "Ride again on the new map and tune from those new rides only.")
                .setPositiveButton("OK", null).show();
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
        if (req == REQ_TUNE_CSV) {
            if (res == RESULT_OK && data != null) addTuneDocuments(data);
            openTune();
            return;
        }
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
                    try (InputStream in = new FileInputStream(csvFile);
                         OutputStream o = getContentResolver().openOutputStream(uri, "wt")) {
                        if (o == null) throw new IOException("Cannot write file");
                        copy(in, o);
                    }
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
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(e);
        new AlertDialog.Builder(this).setTitle(title).setView(wrap)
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
        LinearLayout r = Ui.row(this);
        r.setPadding(dp(24), dp(22), dp(24), dp(22));
        ProgressBar pb = new ProgressBar(this);
        pb.setIndeterminate(true);
        r.addView(pb, new LinearLayout.LayoutParams(dp(36), dp(36)));
        busyMsg = Ui.text(this, msg, 15, Ui.TEXT);
        r.addView(busyMsg, Ui.margins(this, 0, -2, 1, 18, 0, 0, 0));
        busyDialog = new AlertDialog.Builder(this).setView(r).setCancelable(false).show();
    }

    private void busyText(String msg) {
        main.post(() -> {
            if (busyDialog != null && busyMsg != null) busyMsg.setText(msg);
        });
    }

    private void unbusy() {
        if (busyDialog != null) busyDialog.dismiss();
        busyDialog = null;
        busyMsg = null;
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
                status.setTextColor(colour == Ui.MUTED ? Ui.HEAD_MUTED : Ui.HEAD_TEXT);
                // brighter dots for the dark header
                int c = colour == Ui.GREEN ? 0xFF22C55E : colour == Ui.AMBER ? 0xFFF59E0B : colour == Ui.RED ? 0xFFEF4444 : Ui.HEAD_MUTED;
                statusDot.setBackground(dot(c));
                updateHome();
            }
        });
    }

    private static GradientDrawable dot(int colour) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(colour);
        return g;
    }

    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + s + "\n";
        synchronized (logBuf) {
            logBuf.append(line);
            if (logBuf.length() > 400_000) logBuf.delete(0, logBuf.length() - 300_000);
        }
        if (currentTab == TAB_LOG) main.post(this::refreshLog);
    }

    private void refreshLog() {
        if (logText == null) return;
        synchronized (logBuf) { logText.setText(logBuf.length() == 0 ? "Log is empty." : logBuf.toString()); }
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

    private int dp(int v) { return Ui.dp(this, v); }

    private static void addChips(LinearLayout row, View... views) {
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = Ui.dp(row.getContext(), 8);
            row.addView(views[i], lp);
        }
    }

    private HorizontalScrollView hscroll(View content) {
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        h.setClipToPadding(false);
        h.addView(content);
        return h;
    }
}
