package com.s0ma.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public class MainActivity extends Activity implements NativeBridge.SessionCallback {

    private static final String PREFS_NAME = "s0ma_mobile_prefs";
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_SERVER_PIN = "server_pin";
    private static final String KEY_WG_CONF = "wg_conf";
    private static final String KEY_WG_MODE = "wg_mode";
    private static final String KEY_FONT_SIZE = "font_size";
    private static final int REQ_PICK_WG_CONF = 4201;

    private static final int TAB_STREAM = 0;
    private static final int TAB_EXPERIMENTS = 1;
    private static final int TAB_PROJECTS = 2;
    private static final int TAB_OVERVIEW = 3;
    private static final int TAB_TERM = 4;
    private static final int TAB_COUNT = 5;
    private static final int MAX_STREAM_BLOCKS = 90;
    private static final String[] SPINNER = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong nextReqId = new AtomicLong(1);
    private final Map<Long, String> pendingReqKind = new HashMap<>();

    private SharedPreferences prefs;
    private String clientFingerprint = "";

    // Top flat bar & pinned approval prompt
    private View topBar;
    private TextView headerPath;
    private TextView workersChip;
    private LinearLayout approvalBannerHost;

    // 5 tab root containers & bottom flat nav bar
    private int activeTab = TAB_STREAM;
    private View streamView;
    private View experimentsView;
    private View projectsView;
    private View overviewView;
    private View termView;
    private ExperimentsController experimentsCtrl;
    private ProjectsController projectsCtrl;
    private boolean expLiveActive = false;
    private LinearLayout bottomChrome;
    private LinearLayout tabBar;
    private final TextView[] tabButtons = new TextView[TAB_COUNT];

    // Live subagent workers state (from Snapshot.feeds + ToTerminal::Feed)
    private final Map<String, WorkerFeedState> workerFeeds = new LinkedHashMap<>();
    private Dialog activeWorkersDialog = null;
    private LinearLayout activeWorkersDialogBody = null;

    // Stream tab (flat terminal flow)
    private ScrollView streamScroll;
    private LinearLayout streamFeed;
    private LinearLayout activityStrip;
    private TextView activityLabel;
    private EditText composerInput;
    private TextView sendBtn;
    private TextView legacyBanner;

    private final List<StreamBlock> streamBlocks = new ArrayList<>();
    private StreamBlock currentAssistantBlock = null;
    private boolean turnActive = false;
    private String currentActivity = "";
    private String transientNote = "";
    private int queuedCount = 0;
    private int spinnerFrame = 0;
    private boolean streamRenderPending = false;
    private boolean autoScrollPinned = true;

    // Overview tab (1-to-1 OG Alt+O adapted for mobile touchscreen)
    private TextView patchbayAsciiView;
    private TextView ovReplyBanner;
    private final Map<String, TextView> ovActionBtns = new HashMap<>();
    private final Map<String, TextView> ovValueViews = new HashMap<>();
    private LinearLayout ovGoalActionsRow;
    private TextView ovMorIngestBtn;
    private LinearLayout ovMcpHost;
    private boolean connected = false;
    private boolean legacyServerMode = false;

    // Overview snapshot state
    private String ovReasoning = "auto";
    private String ovWorkerReasoning = "medium";
    private String ovMachineTarget = "vm";
    private String ovMachineClient = "";
    private boolean ovMachineClientExec = false;
    private String ovBrowserAccess = "off";
    private boolean ovApproval = false;
    private boolean ovLooping = false;
    private boolean ovVmAccess = true;
    private boolean ovVoiceOn = false;
    private boolean ovBusy = false;
    private boolean ovDown = false;
    private String ovCtxError = "";
    private String ovSleepAt = "";
    private String ovTzZone = "";
    private boolean ovGoalSet = false;
    private boolean ovModelHosted = true;
    private boolean ovEmbeddings = false;
    private String ovModelServer = "";
    private String ovModelName = "";
    private String ovModelWindow = "";
    private long ovCtxUsed = 0;
    private long ovCtxWindow = 0;
    private int ovMcpOk = 0;
    private int ovMcpTotal = 0;
    private long ovLastReplySeq = 0;

    // Term tab (on-demand Stream B)
    private WebView webView;
    private TextView ctrlBtn;
    private TextView altBtn;
    private volatile boolean webReady = false;
    private boolean termOpened = false;
    private volatile int termCols = 80;
    private volatile int termRows = 32;
    private volatile int termXPixel = 0;
    private volatile int termYPixel = 0;
    private boolean stickyCtrl = false;
    private boolean stickyAlt = false;
    private int fontSize = 12;

    // Live Settings dialog WireGuard references
    private EditText activeWgEdit = null;
    private TextView activeWgStatus = null;

    private final Runnable spinnerTick = new Runnable() {
        @Override
        public void run() {
            if (turnActive || !transientNote.isEmpty()) {
                spinnerFrame = (spinnerFrame + 1) % SPINNER.length;
                refreshActivityStrip();
                mainHandler.postDelayed(this, 140);
            }
        }
    };

    private final Runnable overviewPollTick = new Runnable() {
        @Override
        public void run() {
            if (connected && !legacyServerMode && activeTab == TAB_OVERVIEW) {
                requestOverviewSnapshot();
                mainHandler.postDelayed(this, 2500);
            }
        }
    };

    private final Runnable projectsPollTick = new Runnable() {
        @Override
        public void run() {
            if (connected && !legacyServerMode && activeTab == TAB_PROJECTS && projectsCtrl != null) {
                projectsCtrl.refreshCurrent();
                mainHandler.postDelayed(this, 3000);
            }
        }
    };

    private final Runnable expPollTick = new Runnable() {
        @Override
        public void run() {
            if (connected && !legacyServerMode && activeTab == TAB_EXPERIMENTS && experimentsCtrl != null) {
                experimentsCtrl.requestSnapshot();
                mainHandler.postDelayed(this, 2500);
            }
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window win = getWindow();
        win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        win.setStatusBarColor(AsciiUi.BG_TERM);
        win.setNavigationBarColor(AsciiUi.BG_TERM);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        fontSize = prefs.getInt(KEY_FONT_SIZE, 12);
        clientFingerprint = NativeBridge.nativeInit(getFilesDir().getAbsolutePath());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_TERM);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        topBar = buildTopBar();
        root.addView(topBar);
        root.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));

        approvalBannerHost = new LinearLayout(this);
        approvalBannerHost.setOrientation(LinearLayout.VERTICAL);
        approvalBannerHost.setBackgroundColor(AsciiUi.BG_TERM);
        approvalBannerHost.setVisibility(View.GONE);
        root.addView(approvalBannerHost);

        FrameLayout contentHost = new FrameLayout(this);
        contentHost.setBackgroundColor(AsciiUi.BG_TERM);
        contentHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        streamView = buildStreamTab();
        experimentsCtrl = new ExperimentsController(this, new ExperimentsController.Host() {
            @Override
            public void sendAction(JSONObject action, String reqKind) {
                sendAttachAction(action, reqKind);
            }
            @Override
            public void toast(String msg) {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
            @Override
            public void onLiveActiveChanged(boolean active) {
                expLiveActive = active;
                updateExpTabLabel();
            }
        });
        experimentsView = experimentsCtrl.getView();
        projectsCtrl = new ProjectsController(this, new ProjectsController.Host() {
            @Override
            public void sendAction(JSONObject action, String reqKind) {
                sendAttachAction(action, reqKind);
            }
            @Override
            public void toast(String msg) {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
            @Override
            public void openExperiment(String expName) {
                switchTab(TAB_EXPERIMENTS);
                if (experimentsCtrl != null) {
                    experimentsCtrl.openExperiment(expName);
                }
            }
        });
        projectsView = projectsCtrl.getView();
        overviewView = buildOverviewTab();
        termView = buildTermTab();

        contentHost.addView(streamView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(experimentsView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(projectsView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(overviewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(termView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(contentHost);

        bottomChrome = new LinearLayout(this);
        bottomChrome.setOrientation(LinearLayout.VERTICAL);
        bottomChrome.setBackgroundColor(AsciiUi.BG_TERM);
        bottomChrome.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));
        tabBar = buildTabBar();
        bottomChrome.addView(tabBar);
        root.addView(bottomChrome);

        // Android 15 edge-to-edge inset handling (status bar, cutout, nav bar, IME)
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset, bottomInset, leftInset, rightInset;
            boolean imeVisible = false;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime()
                );
                Insets nav = insets.getInsets(WindowInsets.Type.navigationBars());
                topInset = bars.top;
                bottomInset = bars.bottom;
                leftInset = bars.left;
                rightInset = bars.right;
                imeVisible = (bars.bottom - nav.bottom) > dp(80);
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
                leftInset = insets.getSystemWindowInsetLeft();
                rightInset = insets.getSystemWindowInsetRight();
            }
            topBar.setPadding(dp(12) + leftInset, dp(8) + topInset, dp(12) + rightInset, dp(8));
            tabBar.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
            bottomChrome.setPadding(leftInset, 0, rightInset, bottomInset);
            if (webReady && webView != null && activeTab == TAB_TERM) {
                mainHandler.post(() -> webView.evaluateJavascript("window.s0maFit()", null));
            }
            return insets;
        });

        setContentView(root);
        switchTab(TAB_STREAM);
        renderEmptyWelcome();
        root.post(root::requestApplyInsets);

        String host = prefs.getString(KEY_HOST, "").trim();
        String pin = prefs.getString(KEY_SERVER_PIN, "").trim();
        if (!host.isEmpty() && !pin.isEmpty()) {
            connectNow();
        } else {
            showSettingsDialog();
        }
    }

    @Override
    public void onBackPressed() {
        if (activeTab == TAB_EXPERIMENTS && experimentsCtrl != null && experimentsCtrl.handleBack()) {
            return;
        }
        if (activeTab == TAB_PROJECTS && projectsCtrl != null && projectsCtrl.handleBack()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        NativeBridge.nativeDisconnect();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return AsciiUi.dp(this, v);
    }

    // ------------------------------------------------------------------ Top Bar & Flat Nav Rail

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(AsciiUi.BG_TERM);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        headerPath = AsciiUi.monoText(this, "/s0ma/offline", AsciiUi.FG_ACCENT, 13.5f, true);
        headerPath.setSingleLine(true);
        headerPath.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        headerPath.setOnClickListener(v -> showSettingsDialog());
        bar.addView(headerPath);

        workersChip = AsciiUi.statefulButton(
                this, "[*] 0w", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11.5f, 8, 5, this::showWorkersDialog);
        workersChip.setSingleLine(true);
        workersChip.setVisibility(View.GONE);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.rightMargin = dp(6);
        workersChip.setLayoutParams(wLp);
        bar.addView(workersChip);

        TextView reconnectBtn = AsciiUi.flatButton(
                this, "↻", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false, 14f, 10, 5, this::connectNow);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = dp(6);
        reconnectBtn.setLayoutParams(rLp);
        bar.addView(reconnectBtn);

        TextView settingsBtn = AsciiUi.flatButton(
                this, "cfg", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false, 12f, 10, 6, this::showSettingsDialog);
        bar.addView(settingsBtn);

        return bar;
    }

    private LinearLayout buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(AsciiUi.BG_TERM);
        bar.setPadding(dp(6), dp(7), dp(6), dp(7));

        String[] labels = {"Stream", "Exp", "Projects", "Overview", "Term"};
        for (int i = 0; i < TAB_COUNT; i++) {
            final int idx = i;
            TextView btn = AsciiUi.statefulButton(
                    this, labels[i], AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                    11.5f, 3, 9, () -> switchTab(idx));
            btn.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
            if (i < TAB_COUNT - 1) lp.rightMargin = dp(4);
            btn.setLayoutParams(lp);
            tabButtons[i] = btn;
            bar.addView(btn);
        }
        return bar;
    }

    private void updateExpTabLabel() {
        TextView btn = tabButtons[TAB_EXPERIMENTS];
        if (btn == null) return;
        btn.setText(expLiveActive ? "Exp [*]" : "Exp");
        boolean sel = (activeTab == TAB_EXPERIMENTS);
        int fg = expLiveActive && !sel ? AsciiUi.FG_WARN : AsciiUi.FG_TEAL;
        int border = expLiveActive ? AsciiUi.FG_WARN : AsciiUi.FG_ACCENT;
        AsciiUi.styleFlatButton(this, btn, fg, border, sel);
    }

    private void switchTab(int tab) {
        activeTab = tab;
        streamView.setVisibility(tab == TAB_STREAM ? View.VISIBLE : View.GONE);
        experimentsView.setVisibility(tab == TAB_EXPERIMENTS ? View.VISIBLE : View.GONE);
        projectsView.setVisibility(tab == TAB_PROJECTS ? View.VISIBLE : View.GONE);
        overviewView.setVisibility(tab == TAB_OVERVIEW ? View.VISIBLE : View.GONE);
        termView.setVisibility(tab == TAB_TERM ? View.VISIBLE : View.GONE);

        for (int i = 0; i < TAB_COUNT; i++) {
            boolean sel = (i == tab);
            boolean liveBadge = (i == TAB_EXPERIMENTS && expLiveActive);
            int fg = (liveBadge && !sel) ? AsciiUi.FG_WARN : AsciiUi.FG_TEAL;
            int border = liveBadge ? AsciiUi.FG_WARN : AsciiUi.FG_ACCENT;
            AsciiUi.styleFlatButton(this, tabButtons[i], fg, border, sel);
        }

        mainHandler.removeCallbacks(overviewPollTick);
        mainHandler.removeCallbacks(projectsPollTick);
        mainHandler.removeCallbacks(expPollTick);
        if (experimentsCtrl != null) {
            experimentsCtrl.setTabVisible(tab == TAB_EXPERIMENTS);
        }

        if (tab == TAB_EXPERIMENTS && connected && !legacyServerMode && experimentsCtrl != null) {
            experimentsCtrl.refreshCurrent();
            mainHandler.postDelayed(expPollTick, 2500);
        } else if (tab == TAB_PROJECTS && connected && !legacyServerMode && projectsCtrl != null) {
            projectsCtrl.refreshCurrent();
            mainHandler.postDelayed(projectsPollTick, 3000);
        } else if (tab == TAB_OVERVIEW && connected && !legacyServerMode) {
            requestOverviewSnapshot();
            mainHandler.postDelayed(overviewPollTick, 2500);
        } else if (tab == TAB_TERM) {
            ensureTermStreamOpen();
            if (webReady && webView != null) {
                mainHandler.post(() -> {
                    webView.evaluateJavascript("window.s0maFit()", null);
                    focusTerminal();
                });
            }
        }
    }

    // ------------------------------------------------------------------ Tab 0: Stream

    private View buildStreamTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(AsciiUi.BG_TERM);

        legacyBanner = AsciiUi.monoText(
                this,
                "! daemon pre-2.2 · restart s0ma for native Stream/Overview · tap for Term",
                AsciiUi.FG_WARN, 11.5f, true);
        legacyBanner.setBackgroundColor(AsciiUi.BG_TERM);
        legacyBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        legacyBanner.setVisibility(View.GONE);
        legacyBanner.setOnClickListener(v -> switchTab(TAB_TERM));
        col.addView(legacyBanner);

        streamScroll = new ScrollView(this);
        streamScroll.setBackgroundColor(AsciiUi.BG_TERM);
        streamScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        streamScroll.setFillViewport(true);
        streamScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldX, oldY) -> {
            if (streamFeed != null) {
                int diff = streamFeed.getBottom() - (streamScroll.getHeight() + scrollY);
                autoScrollPinned = diff <= dp(80);
            }
        });

        streamFeed = new LinearLayout(this);
        streamFeed.setOrientation(LinearLayout.VERTICAL);
        streamFeed.setBackgroundColor(AsciiUi.BG_TERM);
        streamFeed.setPadding(dp(14), dp(12), dp(14), dp(14));
        streamScroll.addView(streamFeed);
        col.addView(streamScroll);

        // Live working status line
        activityStrip = new LinearLayout(this);
        activityStrip.setOrientation(LinearLayout.HORIZONTAL);
        activityStrip.setGravity(Gravity.CENTER_VERTICAL);
        activityStrip.setBackgroundColor(AsciiUi.BG_TERM);
        activityStrip.setPadding(dp(12), dp(5), dp(12), dp(5));
        activityStrip.setVisibility(View.GONE);

        activityLabel = AsciiUi.monoText(this, "⠋ working…", AsciiUi.FG_TEAL, 12.5f, false);
        activityLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        activityStrip.addView(activityLabel);
        col.addView(activityStrip);

        col.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));

        // Flat terminal prompt composer: > [input] [↑ / ■]
        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.BOTTOM);
        composer.setBackgroundColor(AsciiUi.BG_TERM);
        composer.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView prompt = AsciiUi.monoText(this, ">", AsciiUi.FG_TEAL, 16f, true);
        prompt.setPadding(dp(2), 0, dp(8), dp(9));
        composer.addView(prompt);

        composerInput = new EditText(this);
        composerInput.setHint("message s0ma…");
        composerInput.setHintTextColor(AsciiUi.FG_MUTED);
        composerInput.setTextColor(AsciiUi.FG_WHITE);
        composerInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        composerInput.setTypeface(Typeface.MONOSPACE);
        composerInput.setBackgroundColor(AsciiUi.BG_TERM);
        composerInput.setPadding(dp(2), dp(8), dp(8), dp(8));
        composerInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composerInput.setMaxLines(4);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        inLp.rightMargin = dp(8);
        composerInput.setLayoutParams(inLp);
        composerInput.addTextChangedListener(new SimpleTextWatcher(this::refreshComposerMode));
        composer.addView(composerInput);

        sendBtn = AsciiUi.statefulButton(
                this, "↑", AsciiUi.FG_TEAL, AsciiUi.FG_TEAL, true,
                16f, 14, 7, () -> {
                    if (turnActive && !composerHasDraft()) {
                        sendInterrupt();
                    } else {
                        submitComposer(false);
                    }
                });
        sendBtn.setMinWidth(dp(44));
        sendBtn.setOnLongClickListener(v -> {
            if (turnActive && composerHasDraft()) {
                submitComposer(true);
                return true;
            }
            return false;
        });
        composer.addView(sendBtn);

        col.addView(composer);
        return col;
    }

    private void submitComposer(boolean steerNow) {
        String text = composerInput.getText().toString().trim();
        if (text.isEmpty()) return;
        if (!connected || legacyServerMode) {
            Toast.makeText(this, "Not connected", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            long id = nextReqId.getAndIncrement();
            JSONObject payload = new JSONObject();
            if (turnActive) {
                JSONObject inner = new JSONObject();
                inner.put("id", id);
                inner.put("text", text);
                inner.put("now", steerNow);
                payload.put("Steer", inner);
                pendingReqKind.put(id, steerNow ? "steer_now" : "steer");
            } else {
                JSONObject inner = new JSONObject();
                inner.put("id", id);
                inner.put("text", text);
                payload.put("Say", inner);
                pendingReqKind.put(id, "say");
            }
            if (NativeBridge.nativeSendAttachJson(payload.toString())) {
                composerInput.setText("");
                autoScrollPinned = true;
                scrollStreamToBottom();
            } else {
                Toast.makeText(this, "Send queue full", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Send error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void sendInterrupt() {
        NativeBridge.nativeSendAttachJson("\"Interrupt\"");
        Toast.makeText(this, "interrupt sent", Toast.LENGTH_SHORT).show();
    }

    private boolean composerHasDraft() {
        return composerInput != null && !composerInput.getText().toString().trim().isEmpty();
    }

    private void refreshComposerMode() {
        if (sendBtn == null) return;
        boolean hasDraft = composerHasDraft();
        if (turnActive && !hasDraft) {
            sendBtn.setText("■");
            AsciiUi.styleFlatButton(this, sendBtn, AsciiUi.FG_RED, AsciiUi.FG_RED, false);
        } else if (turnActive) {
            sendBtn.setText("↑");
            AsciiUi.styleFlatButton(this, sendBtn, AsciiUi.FG_WARN, AsciiUi.FG_WARN, true);
        } else {
            sendBtn.setText("↑");
            AsciiUi.styleFlatButton(this, sendBtn, AsciiUi.FG_TEAL, AsciiUi.FG_TEAL, true);
        }
    }

    private void refreshActivityStrip() {
        if (!turnActive && transientNote.isEmpty()) {
            activityStrip.setVisibility(View.GONE);
            return;
        }
        activityStrip.setVisibility(View.VISIBLE);
        String spin = SPINNER[spinnerFrame % SPINNER.length];
        StringBuilder sb = new StringBuilder();
        sb.append(spin).append(" ");
        if (!transientNote.isEmpty()) {
            sb.append(transientNote);
        } else if (!currentActivity.isEmpty()) {
            sb.append(currentActivity);
        } else {
            sb.append("working…");
        }
        if (queuedCount > 0) {
            sb.append("  (queued ").append(queuedCount).append(")");
        }
        activityLabel.setText(sb.toString());
    }

    private void ensureSpinnerRunning() {
        mainHandler.removeCallbacks(spinnerTick);
        if (turnActive || !transientNote.isEmpty()) {
            mainHandler.post(spinnerTick);
        }
    }

    // ------------------------------------------------------------------ Flat Terminal Stream Blocks

    private static final class StreamBlock {
        static final int KIND_YOU = 0;
        static final int KIND_S0MA = 1;
        static final int KIND_SYS = 2;

        final int kind;
        final StringBuilder answer = new StringBuilder();
        final StringBuilder reasoning = new StringBuilder();
        final List<String> ops = new ArrayList<>();
        boolean hasProblemOp = false;
        boolean reasoningExpanded = false;
        boolean opsExpanded = false;
        boolean dirty = true;

        LinearLayout root;
        TextView thoughtToggle;
        TextView thoughtBody;
        TextView opsToggle;
        TextView opsBody;
        LinearLayout bodyHost;

        StreamBlock(int kind) {
            this.kind = kind;
        }
    }

    private void renderEmptyWelcome() {
        streamFeed.removeAllViews();
        streamBlocks.clear();
        currentAssistantBlock = null;

        TextView intro = AsciiUi.monoText(
                this,
                "s0ma mobile\n\n"
                        + "  quic mTLS + embedded wireguard\n"
                        + "  stream · exp · projects · overview · pty\n\n"
                        + "  tap cfg to configure endpoint & keys.",
                AsciiUi.FG_ACCENT, 13f, false);
        intro.setLineSpacing(0f, 1.3f);
        streamFeed.addView(intro);
    }

    private StreamBlock appendBlock(int kind) {
        if (streamBlocks.isEmpty()) {
            streamFeed.removeAllViews();
        }
        StreamBlock block = new StreamBlock(kind);
        buildBlockViews(block);
        streamBlocks.add(block);
        streamFeed.addView(block.root);

        while (streamBlocks.size() > MAX_STREAM_BLOCKS) {
            StreamBlock old = streamBlocks.remove(0);
            streamFeed.removeView(old.root);
            if (old == currentAssistantBlock) {
                currentAssistantBlock = null;
            }
        }
        return block;
    }

    private void buildBlockViews(StreamBlock block) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_TERM);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        root.setLayoutParams(lp);
        block.root = root;

        if (block.kind == StreamBlock.KIND_S0MA) {
            block.thoughtToggle = AsciiUi.monoText(this, "  ▸ thought", AsciiUi.FG_ACCENT, 12f, false);
            block.thoughtToggle.setPadding(0, dp(3), 0, dp(3));
            block.thoughtToggle.setVisibility(View.GONE);
            block.thoughtToggle.setOnClickListener(v -> {
                block.reasoningExpanded = !block.reasoningExpanded;
                updateBlockAccordions(block);
            });
            root.addView(block.thoughtToggle);

            block.thoughtBody = AsciiUi.monoText(this, "", AsciiUi.FG_MUTED, 12f, false);
            block.thoughtBody.setPadding(dp(12), dp(2), 0, dp(6));
            block.thoughtBody.setLineSpacing(0f, 1.25f);
            block.thoughtBody.setTextIsSelectable(true);
            block.thoughtBody.setVisibility(View.GONE);
            root.addView(block.thoughtBody);

            block.opsToggle = AsciiUi.monoText(this, "  ▸ ops", AsciiUi.FG_ACCENT, 12f, false);
            block.opsToggle.setPadding(0, dp(3), 0, dp(3));
            block.opsToggle.setVisibility(View.GONE);
            block.opsToggle.setOnClickListener(v -> {
                block.opsExpanded = !block.opsExpanded;
                updateBlockAccordions(block);
            });
            root.addView(block.opsToggle);

            block.opsBody = AsciiUi.monoText(this, "", AsciiUi.FG_MUTED, 11.5f, false);
            block.opsBody.setPadding(dp(12), dp(2), 0, dp(6));
            block.opsBody.setLineSpacing(0f, 1.25f);
            block.opsBody.setTextIsSelectable(true);
            block.opsBody.setVisibility(View.GONE);
            root.addView(block.opsBody);
        }

        block.bodyHost = new LinearLayout(this);
        block.bodyHost.setOrientation(LinearLayout.VERTICAL);
        root.addView(block.bodyHost);
    }

    private void updateBlockAccordions(StreamBlock block) {
        if (block.kind != StreamBlock.KIND_S0MA) return;

        String thought = block.reasoning.toString().trim();
        if (thought.isEmpty()) {
            block.thoughtToggle.setVisibility(View.GONE);
            block.thoughtBody.setVisibility(View.GONE);
        } else {
            int estTok = Math.max(1, Math.round(thought.length() / 3.8f));
            String arrow = block.reasoningExpanded ? "▾" : "▸";
            block.thoughtToggle.setText("  " + arrow + " thought (~" + estTok + " tok)");
            block.thoughtToggle.setVisibility(View.VISIBLE);
            block.thoughtBody.setText(thought);
            block.thoughtBody.setVisibility(block.reasoningExpanded ? View.VISIBLE : View.GONE);
        }

        if (block.ops.isEmpty()) {
            block.opsToggle.setVisibility(View.GONE);
            block.opsBody.setVisibility(View.GONE);
        } else {
            String arrow = block.opsExpanded ? "▾" : "▸";
            int n = block.ops.size();
            String last = block.ops.get(n - 1);
            if (last.length() > 44) last = last.substring(0, 43) + "…";
            block.opsToggle.setText("  " + arrow + " " + n + (n == 1 ? " op · " : " ops · ") + last);
            block.opsToggle.setTextColor(block.hasProblemOp ? AsciiUi.FG_RED : AsciiUi.FG_ACCENT);
            block.opsToggle.setVisibility(View.VISIBLE);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < block.ops.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(block.ops.get(i));
            }
            block.opsBody.setText(sb.toString());
            block.opsBody.setVisibility(block.opsExpanded ? View.VISIBLE : View.GONE);
        }
    }

    private void renderBlockBody(StreamBlock block) {
        updateBlockAccordions(block);
        block.bodyHost.removeAllViews();

        String text = block.answer.toString().trim();
        if (text.isEmpty()) {
            block.bodyHost.setVisibility(View.GONE);
            return;
        }
        block.bodyHost.setVisibility(View.VISIBLE);

        if (block.kind == StreamBlock.KIND_YOU) {
            block.bodyHost.addView(makePrefixedProse("you>  ", AsciiUi.FG_BLUE, text, AsciiUi.FG_WHITE, 14.5f));
        } else if (block.kind == StreamBlock.KIND_SYS) {
            block.bodyHost.addView(makeProseView(text, AsciiUi.FG_ACCENT, 12.5f));
        } else {
            TextView hdr = AsciiUi.monoText(this, "s0ma>", AsciiUi.FG_GREEN, 13.5f, true);
            hdr.setPadding(0, 0, 0, dp(3));
            block.bodyHost.addView(hdr);

            LinearLayout mdHost = new LinearLayout(this);
            mdHost.setOrientation(LinearLayout.VERTICAL);
            MarkdownView.renderInto(this, mdHost, text);
            block.bodyHost.addView(mdHost);
        }
        block.dirty = false;
    }

    private TextView makePrefixedProse(String prefix, int prefixColor, String body, int bodyColor, float sp) {
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        ssb.append(prefix);
        ssb.setSpan(new ForegroundColorSpan(prefixColor), 0, prefix.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new StyleSpan(Typeface.BOLD), 0, prefix.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = ssb.length();
        ssb.append(body);
        ssb.setSpan(new ForegroundColorSpan(bodyColor), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

        TextView tv = new TextView(this);
        tv.setText(ssb);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(0f, 1.32f);
        tv.setTextIsSelectable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeProseView(String text, int color, float sp) {
        TextView tv = AsciiUi.monoText(this, text, color, sp, false);
        tv.setLineSpacing(0f, 1.32f);
        tv.setTextIsSelectable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void scheduleStreamRender() {
        if (streamRenderPending) return;
        streamRenderPending = true;
        mainHandler.postDelayed(() -> {
            streamRenderPending = false;
            for (StreamBlock b : streamBlocks) {
                if (b.dirty) {
                    renderBlockBody(b);
                }
            }
            if (autoScrollPinned) {
                scrollStreamToBottom();
            }
        }, 45);
    }

    private void scrollStreamToBottom() {
        streamScroll.post(() -> streamScroll.fullScroll(View.FOCUS_DOWN));
    }

    private StreamBlock ensureAssistantBlock() {
        if (currentAssistantBlock == null) {
            currentAssistantBlock = appendBlock(StreamBlock.KIND_S0MA);
        }
        return currentAssistantBlock;
    }

    private void applyEntry(Object entryObj) {
        if (entryObj == null) return;
        if (entryObj instanceof String) {
            String tag = (String) entryObj;
            if ("Turn".equals(tag)) {
                currentAssistantBlock = null;
            } else if ("Pass".equals(tag)) {
                if (currentAssistantBlock != null && currentAssistantBlock.answer.length() > 0) {
                    currentAssistantBlock.answer.append("\n");
                    currentAssistantBlock.dirty = true;
                }
            }
            return;
        }
        if (!(entryObj instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) entryObj;

        if (obj.has("Operator")) {
            String text = AsciiUi.stripAnsi(obj.optString("Operator", "")).trim();
            if (!text.isEmpty()) {
                currentAssistantBlock = null;
                StreamBlock b = appendBlock(StreamBlock.KIND_YOU);
                b.answer.append(text);
                b.dirty = true;
            }
        } else if (obj.has("Reasoning")) {
            String text = AsciiUi.stripAnsi(obj.optString("Reasoning", ""));
            if (!text.isEmpty()) {
                StreamBlock b = ensureAssistantBlock();
                b.reasoning.append(text);
                b.dirty = true;
            }
        } else if (obj.has("Answer")) {
            String text = AsciiUi.stripAnsi(obj.optString("Answer", ""));
            if (!text.isEmpty()) {
                StreamBlock b = ensureAssistantBlock();
                b.answer.append(text);
                b.dirty = true;
            }
        } else if (obj.has("AnswerTail")) {
            String text = AsciiUi.stripAnsi(obj.optString("AnswerTail", ""));
            if (!text.isEmpty()) {
                StreamBlock b = ensureAssistantBlock();
                b.answer.append(text);
                b.dirty = true;
            }
        } else if (obj.has("Status")) {
            String text = AsciiUi.stripAnsi(obj.optString("Status", "")).trim();
            if (!text.isEmpty()) {
                StreamBlock b = ensureAssistantBlock();
                b.ops.add("[*] " + text);
                b.dirty = true;
            }
        } else if (obj.has("Note")) {
            String text = AsciiUi.stripAnsi(obj.optString("Note", "")).trim();
            if (!text.isEmpty()) {
                StreamBlock b = ensureAssistantBlock();
                b.ops.add("· " + text);
                b.dirty = true;
            }
        } else if (obj.has("Notice")) {
            JSONObject n = obj.optJSONObject("Notice");
            if (n != null) {
                String brief = AsciiUi.stripAnsi(n.optString("brief", "")).trim();
                String full = AsciiUi.stripAnsi(n.optString("full", "")).trim();
                String mark = n.optString("mark", "Work");
                String display = !brief.isEmpty() ? brief : full;
                if (!display.isEmpty()) {
                    if ("Ask".equals(mark)) {
                        StreamBlock b = ensureAssistantBlock();
                        b.ops.add("[!] " + display.split("\\n")[0]);
                        b.dirty = true;
                    } else if ("Problem".equals(mark)) {
                        StreamBlock b = ensureAssistantBlock();
                        b.ops.add("[-] " + display);
                        b.hasProblemOp = true;
                        b.dirty = true;
                    } else {
                        StreamBlock b = ensureAssistantBlock();
                        b.ops.add(("Done".equals(mark) ? "[+] " : "[*] ") + display);
                        b.dirty = true;
                    }
                }
            }
        } else if (obj.has("Line")) {
            String text = AsciiUi.stripAnsi(obj.optString("Line", "")).trim();
            if (!text.isEmpty()) {
                if (text.contains("Hack the planet!") || text.contains("░▒▓██")) return;
                StreamBlock b = appendBlock(StreamBlock.KIND_SYS);
                b.answer.append(text);
                b.dirty = true;
            }
        } else if (obj.has("Raw")) {
            JSONObject r = obj.optJSONObject("Raw");
            if (r != null) {
                String text = AsciiUi.stripAnsi(r.optString("text", "")).trim();
                boolean op = r.optBoolean("operator", false);
                if (!text.isEmpty() && !text.contains("Hack the planet!") && !text.contains("░▒▓██")) {
                    StreamBlock b = appendBlock(op ? StreamBlock.KIND_YOU : StreamBlock.KIND_SYS);
                    b.answer.append(text);
                    b.dirty = true;
                }
            }
        }
    }

    private String parseActivityLabel(Object actObj) {
        if (actObj == null) return "";
        if (actObj instanceof String) {
            String s = (String) actObj;
            switch (s) {
                case "Waiting": return "waiting for model…";
                case "Thinking": return "thinking…";
                case "Writing": return "writing…";
                case "Sleeping": return "sleeping…";
                case "Compacting": return "compacting…";
                default: return s.toLowerCase();
            }
        }
        if (actObj instanceof JSONObject) {
            JSONObject o = (JSONObject) actObj;
            if (o.has("Tool")) {
                return "running " + o.optString("Tool", "tool") + "…";
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ Subagent Workers Feed & Dialog

    private static final class WorkerFeedState {
        int slot;
        String runId;
        String task;
        boolean running;
        String finishedStatus = "";
        String paused = "";
        final List<String> lines = new ArrayList<>();
        final StringBuilder streamBuf = new StringBuilder();
        boolean streamIsReasoning = false;

        void addLine(String line) {
            if (line == null) return;
            String clean = AsciiUi.stripAnsi(line).trim();
            if (clean.isEmpty()) return;
            lines.add(clean);
            while (lines.size() > 24) lines.remove(0);
        }

        void flushStream() {
            if (streamBuf.length() == 0) return;
            String txt = AsciiUi.stripAnsi(streamBuf.toString()).trim();
            streamBuf.setLength(0);
            if (!txt.isEmpty()) {
                addLine((streamIsReasoning ? "[think] " : "") + txt);
            }
        }

        String previewText() {
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, lines.size() - 8);
            for (int i = start; i < lines.size(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(lines.get(i));
            }
            String live = AsciiUi.stripAnsi(streamBuf.toString()).trim();
            if (!live.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                if (live.length() > 260) live = "…" + live.substring(live.length() - 260);
                sb.append(streamIsReasoning ? "[think] " : "").append(live);
            }
            return sb.length() == 0 ? "(waiting for output…)" : sb.toString();
        }
    }

    private void applyFeedsSnapshot(JSONArray feeds) {
        workerFeeds.clear();
        if (feeds != null) {
            for (int i = 0; i < feeds.length(); i++) {
                JSONObject f = feeds.optJSONObject(i);
                if (f == null) continue;
                String runId = f.optString("run_id", "");
                if (runId.isEmpty()) continue;
                WorkerFeedState w = new WorkerFeedState();
                w.slot = f.optInt("slot", i + 1);
                w.runId = runId;
                w.task = f.optString("task", "");
                w.paused = f.isNull("paused") ? "" : f.optString("paused", "");
                if (f.isNull("finished")) {
                    w.running = true;
                } else {
                    w.running = false;
                    JSONArray fin = f.optJSONArray("finished");
                    w.finishedStatus = (fin != null && fin.length() >= 2) ? fin.optString(1, "done") : "done";
                }
                JSONArray items = f.optJSONArray("items");
                if (items != null) {
                    int start = Math.max(0, items.length() - 16);
                    for (int j = start; j < items.length(); j++) {
                        appendWorkerItem(w, items.optJSONObject(j));
                    }
                }
                workerFeeds.put(runId, w);
            }
        }
        updateWorkersChip();
        refreshWorkersDialogIfOpen();
    }

    private void applyFeedChange(JSONObject ch) {
        if (ch == null) return;
        if (ch.has("Begin")) {
            JSONObject b = ch.optJSONObject("Begin");
            if (b != null) {
                String runId = b.optString("run_id", "");
                if (!runId.isEmpty()) {
                    WorkerFeedState w = new WorkerFeedState();
                    w.slot = b.optInt("slot", workerFeeds.size() + 1);
                    w.runId = runId;
                    w.task = b.optString("task", "");
                    w.running = true;
                    workerFeeds.put(runId, w);
                }
            }
        } else if (ch.has("Stream")) {
            JSONObject s = ch.optJSONObject("Stream");
            if (s != null) {
                WorkerFeedState w = workerFeeds.get(s.optString("run_id", ""));
                if (w != null) {
                    boolean isReas = s.optBoolean("reasoning", false);
                    if (w.streamBuf.length() > 0 && w.streamIsReasoning != isReas) {
                        w.flushStream();
                    }
                    w.streamIsReasoning = isReas;
                    w.streamBuf.append(s.optString("delta", ""));
                    if (w.streamBuf.length() > 1600) {
                        w.streamBuf.delete(0, w.streamBuf.length() - 1000);
                    }
                }
            }
        } else if (ch.has("Push")) {
            JSONObject p = ch.optJSONObject("Push");
            if (p != null) {
                WorkerFeedState w = workerFeeds.get(p.optString("run_id", ""));
                if (w != null) {
                    w.flushStream();
                    appendWorkerItem(w, p.optJSONObject("item"));
                }
            }
        } else if (ch.has("Finish")) {
            JSONObject f = ch.optJSONObject("Finish");
            if (f != null) {
                WorkerFeedState w = workerFeeds.get(f.optString("run_id", ""));
                if (w != null) {
                    w.flushStream();
                    w.running = false;
                    w.finishedStatus = f.optString("status", "done");
                }
            }
        } else if (ch.has("Paused")) {
            JSONObject p = ch.optJSONObject("Paused");
            if (p != null) {
                WorkerFeedState w = workerFeeds.get(p.optString("run_id", ""));
                if (w != null) {
                    w.paused = p.isNull("paused") ? "" : p.optString("paused", "");
                }
            }
        } else if (ch.has("Forget")) {
            JSONObject f = ch.optJSONObject("Forget");
            if (f != null) {
                workerFeeds.remove(f.optString("run_id", ""));
            }
        }
        updateWorkersChip();
        refreshWorkersDialogIfOpen();
    }

    private void appendWorkerItem(WorkerFeedState w, JSONObject item) {
        if (w == null || item == null) return;
        if (item.has("Call")) {
            JSONObject c = item.optJSONObject("Call");
            if (c != null) {
                String name = c.optString("name", "tool");
                String args = clipShort(c.optString("arguments", ""), 80);
                w.addLine("[*] " + name + (args.isEmpty() ? "" : " " + args));
            }
        } else if (item.has("Result")) {
            w.addLine("[+] " + clipShort(item.optString("Result", ""), 120));
        } else if (item.has("Text")) {
            w.addLine(clipShort(item.optString("Text", ""), 180));
        } else if (item.has("Reasoning")) {
            String r = clipShort(item.optString("Reasoning", ""), 120);
            if (!r.isEmpty()) w.addLine("[think] " + r);
        } else if (item.has("Note")) {
            w.addLine("[!] " + item.optString("Note", ""));
        } else if (item.has("Direction")) {
            JSONObject d = item.optJSONObject("Direction");
            if (d != null) {
                String from = d.optString("from", "Operator");
                String text = clipShort(d.optString("text", ""), 120);
                w.addLine(from.toLowerCase(Locale.US) + "> " + text);
            }
        }
    }

    private void updateWorkersChip() {
        if (workersChip == null) return;
        if (workerFeeds.isEmpty()) {
            workersChip.setVisibility(View.GONE);
            return;
        }
        int running = 0;
        for (WorkerFeedState w : workerFeeds.values()) {
            if (w.running) running++;
        }
        workersChip.setVisibility(View.VISIBLE);
        if (running > 0) {
            workersChip.setText("[*] " + running + "w");
            AsciiUi.styleFlatButton(this, workersChip, AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, false);
        } else {
            workersChip.setText("[+] " + workerFeeds.size() + "w");
            AsciiUi.styleFlatButton(this, workersChip, AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false);
        }
    }

    private void showWorkersDialog() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(AsciiUi.outline(this, AsciiUi.BG_TERM, AsciiUi.FG_TEAL));
        outer.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = AsciiUi.monoText(this, "subagent workers", AsciiUi.FG_TEAL, 14f, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(title);
        hdr.addView(AsciiUi.flatButton(this, "close", AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false,
                11.5f, 9, 4, dlg::dismiss));
        outer.addView(hdr);

        LinearLayout div = new LinearLayout(this);
        div.setPadding(0, dp(8), 0, dp(8));
        div.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));
        outer.addView(div);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        outer.addView(scroll);

        activeWorkersDialog = dlg;
        activeWorkersDialogBody = body;
        renderWorkersDialogBody();

        dlg.setOnDismissListener(d -> {
            if (activeWorkersDialog == dlg) {
                activeWorkersDialog = null;
                activeWorkersDialogBody = null;
            }
        });

        dlg.setContentView(outer);
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void refreshWorkersDialogIfOpen() {
        if (activeWorkersDialog != null && activeWorkersDialog.isShowing() && activeWorkersDialogBody != null) {
            renderWorkersDialogBody();
        }
    }

    private void renderWorkersDialogBody() {
        if (activeWorkersDialogBody == null) return;
        activeWorkersDialogBody.removeAllViews();
        if (workerFeeds.isEmpty()) {
            activeWorkersDialogBody.addView(AsciiUi.monoText(this, "no active or recent workers.", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        // Running workers first, then completed
        List<WorkerFeedState> ordered = new ArrayList<>();
        for (WorkerFeedState w : workerFeeds.values()) if (w.running) ordered.add(w);
        for (WorkerFeedState w : workerFeeds.values()) if (!w.running) ordered.add(w);

        for (int i = 0; i < ordered.size(); i++) {
            final WorkerFeedState w = ordered.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(0, i == 0 ? 0 : dp(8), 0, dp(10));

            String mark = w.running
                    ? (w.paused.isEmpty() ? "[*]" : "[!]")
                    : ("completed".equalsIgnoreCase(w.finishedStatus) ? "[+]" : "[-]");
            int mCol = w.running
                    ? (w.paused.isEmpty() ? AsciiUi.FG_GREEN : AsciiUi.FG_WARN)
                    : ("completed".equalsIgnoreCase(w.finishedStatus) ? AsciiUi.FG_ACCENT : AsciiUi.FG_RED);
            String stateWord = w.running
                    ? (w.paused.isEmpty() ? "running" : w.paused)
                    : (w.finishedStatus.isEmpty() ? "done" : w.finishedStatus);

            String firstTaskLine = w.task == null ? "" : w.task.trim().split("\\n")[0];
            card.addView(AsciiUi.monoText(
                    this,
                    mark + " w" + w.slot + " · " + stateWord + " · " + clipShort(w.runId, 16),
                    mCol, 12.5f, true));
            if (!firstTaskLine.isEmpty()) {
                TextView tTv = AsciiUi.monoText(this, clipShort(firstTaskLine, 90), AsciiUi.FG_WHITE, 12f, false);
                tTv.setPadding(0, dp(2), 0, dp(4));
                card.addView(tTv);
            }

            TextView prevTv = AsciiUi.monoText(this, w.previewText(), AsciiUi.FG_TEXT, 11.5f, false);
            prevTv.setBackground(AsciiUi.outline(this, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
            prevTv.setPadding(dp(8), dp(6), dp(8), dp(6));
            prevTv.setLineSpacing(0f, 1.22f);
            prevTv.setMaxLines(8);
            prevTv.setTextIsSelectable(true);
            card.addView(prevTv);

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setPadding(0, dp(6), 0, 0);

            if (w.running) {
                TextView steerBtn = AsciiUi.flatButton(
                        this, "steer", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                        11.5f, 10, 5, () -> promptOverviewField(
                                "steer w" + w.slot, "direction for worker…", "",
                                text -> { if (!text.isEmpty()) sendWorkerSteer(w.runId, text, false); }));
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.rightMargin = dp(6);
                steerBtn.setLayoutParams(sLp);
                btnRow.addView(steerBtn);

                TextView wrapBtn = AsciiUi.flatButton(
                        this, "wrap up", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                        11.5f, 10, 5, () -> sendWorkerSteer(w.runId, "Wrap up now and report your findings.", true));
                LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                wLp.rightMargin = dp(6);
                wrapBtn.setLayoutParams(wLp);
                btnRow.addView(wrapBtn);

                TextView killBtn = AsciiUi.flatButton(
                        this, "kill", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                        11.5f, 10, 5, () -> sendWorkerKill(w.runId));
                btnRow.addView(killBtn);
            } else {
                TextView forgetBtn = AsciiUi.flatButton(
                        this, "forget", AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false,
                        11.5f, 10, 5, () -> sendWorkerForget(w.runId));
                btnRow.addView(forgetBtn);
            }
            card.addView(btnRow);

            activeWorkersDialogBody.addView(card);
            if (i < ordered.size() - 1) {
                activeWorkersDialogBody.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));
            }
        }
    }

    private void sendWorkerSteer(String runId, String text, boolean wrapUp) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("run_id", runId);
            inner.put("text", text);
            inner.put("wrap_up", wrapUp);
            JSONObject action = new JSONObject();
            action.put("Steer", inner);
            sendAttachAction(action, "worker_mut");
        } catch (Exception ignored) {
        }
    }

    private void sendWorkerKill(String runId) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("run_id", runId);
            JSONObject action = new JSONObject();
            action.put("Kill", inner);
            sendAttachAction(action, "worker_mut");
        } catch (Exception ignored) {
        }
    }

    private void sendWorkerForget(String runId) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("run_id", runId);
            JSONObject action = new JSONObject();
            action.put("Forget", inner);
            sendAttachAction(action, "worker_mut");
            workerFeeds.remove(runId);
            updateWorkersChip();
            refreshWorkersDialogIfOpen();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ Flat Pinned Approval Prompt

    private void renderApprovals(JSONArray approvals) {
        approvalBannerHost.removeAllViews();
        if (approvals == null || approvals.length() == 0) {
            approvalBannerHost.setVisibility(View.GONE);
            return;
        }
        JSONObject req = approvals.optJSONObject(0);
        if (req == null) {
            approvalBannerHost.setVisibility(View.GONE);
            return;
        }

        final long reqId = req.optLong("id", 0);
        String who = req.optString("who", "s0ma");
        String head = req.optString("head", "");
        String what = req.optString("what", "");
        String why = req.optString("why", "");
        String warning = req.optString("warning", "");
        String detail = req.optString("detail", "");
        int more = approvals.length() - 1;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(AsciiUi.BG_TERM);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));

        String hdrText = "[!] approve #" + reqId + " · " + who
                + (more > 0 ? " (+" + more + " more)" : "");
        box.addView(AsciiUi.monoText(this, hdrText, AsciiUi.FG_WARN, 12.5f, true));

        String summary = !head.isEmpty() ? head : what;
        if (!summary.isEmpty()) {
            TextView sumTv = AsciiUi.monoText(this, summary, AsciiUi.FG_WHITE, 13f, true);
            sumTv.setPadding(0, dp(3), 0, dp(2));
            box.addView(sumTv);
        }

        if (!warning.trim().isEmpty()) {
            TextView warnTv = AsciiUi.monoText(this, "WARNING: " + warning.trim(), AsciiUi.FG_RED, 11.5f, true);
            warnTv.setPadding(0, dp(3), 0, dp(3));
            box.addView(warnTv);
        }

        if (!why.trim().isEmpty()) {
            TextView whyTv = AsciiUi.monoText(this, "why: " + why.trim(), AsciiUi.FG_MUTED, 11.5f, false);
            whyTv.setPadding(0, dp(2), 0, dp(4));
            box.addView(whyTv);
        }

        if (!detail.trim().isEmpty() && !detail.trim().equals(summary.trim())) {
            String shown = detail.trim();
            if (shown.length() > 420) shown = shown.substring(0, 420) + "\n…";
            TextView cmdTv = AsciiUi.monoText(this, shown, AsciiUi.FG_TEAL, 12f, false);
            cmdTv.setBackground(AsciiUi.outline(this, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
            cmdTv.setPadding(dp(8), dp(6), dp(8), dp(6));
            cmdTv.setMaxLines(7);
            cmdTv.setTextIsSelectable(true);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = dp(4);
            cLp.bottomMargin = dp(8);
            cmdTv.setLayoutParams(cLp);
            box.addView(cmdTv);
        }

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(4), 0, 0);

        TextView denyBtn = AsciiUi.flatButton(
                this, "Deny", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                13f, 10, 9, () -> sendApprovalAnswer(reqId, false));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        dLp.rightMargin = dp(8);
        denyBtn.setLayoutParams(dLp);
        btnRow.addView(denyBtn);

        TextView approveBtn = AsciiUi.flatButton(
                this, "Approve", AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, true,
                13f, 10, 9, () -> sendApprovalAnswer(reqId, true));
        approveBtn.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f));
        btnRow.addView(approveBtn);

        box.addView(btnRow);
        approvalBannerHost.addView(box);
        approvalBannerHost.addView(AsciiUi.hRule(this, AsciiUi.FG_WARN));
        approvalBannerHost.setVisibility(View.VISIBLE);
    }

    private void sendApprovalAnswer(long approvalId, boolean approve) {
        try {
            long id = nextReqId.getAndIncrement();
            JSONObject ans = new JSONObject();
            ans.put("id", approvalId);
            ans.put("approve", approve);
            JSONObject action = new JSONObject();
            action.put("Answer", ans);
            JSONObject act = new JSONObject();
            act.put("id", id);
            act.put("action", action);
            JSONObject payload = new JSONObject();
            payload.put("Act", act);
            pendingReqKind.put(id, approve ? "approve" : "deny");
            NativeBridge.nativeSendAttachJson(payload.toString());
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ Tab 1: Overview (1-to-1 OG Alt+O)

    private View buildOverviewTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_TERM);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(AsciiUi.BG_TERM);
        col.setPadding(dp(12), dp(10), dp(12), dp(22));

        // Mobile portrait Eurorack Signal Patchbay (exact OG schematic)
        patchbayAsciiView = new TextView(this);
        patchbayAsciiView.setTypeface(Typeface.MONOSPACE);
        patchbayAsciiView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        patchbayAsciiView.setLineSpacing(0f, 1.15f);
        patchbayAsciiView.setGravity(Gravity.CENTER_HORIZONTAL);
        patchbayAsciiView.setPadding(0, dp(2), 0, dp(10));
        patchbayAsciiView.setText(AsciiUi.buildOverviewPatchbay(
                "vm", "", false, true, false, false, 0, 0, "off", false, false, false, 0, 0, "auto"));
        col.addView(patchbayAsciiView);

        // Reply banner
        ovReplyBanner = AsciiUi.monoText(this, "", AsciiUi.FG_TEAL, 12f, false);
        ovReplyBanner.setPadding(dp(2), 0, dp(2), dp(10));
        ovReplyBanner.setVisibility(View.GONE);
        col.addView(ovReplyBanner);

        // ── settings (exact OG order) ──
        col.addView(makeOverviewHeading("settings"));
        addOvButtonRow(col, "reasoning",   "reasoning",   this::cycleReasoning);
        addOvButtonRow(col, "subagents",   "subagents",   this::cycleWorkerReasoning);
        addOvButtonRow(col, "loop",        "loop",        () -> sendOverviewCommand("/loop " + (ovLooping ? "off" : "on")));
        addOvButtonRow(col, "approval",    "approval",    () -> sendOverviewCommand("/approval " + (ovApproval ? "off" : "on")));
        addOvButtonRow(col, "voice",       "voice",        () -> sendOverviewCommand("/voice " + (ovVoiceOn ? "off" : "on")));
        addOvButtonRow(col, "vm",          "s0ma machine", () -> sendOverviewCommand("/vm " + (ovVmAccess ? "off" : "on")));
        addOvButtonRow(col, "browser",     "browser",      this::cycleBrowserAccess);
        addOvButtonRow(col, "machine",     "machine",     this::cycleMachineTarget);
        addOvButtonRow(col, "sleep",       "daily sleep", () -> promptOverviewField(
                "daily sleep", "HHMM (e.g. 0200) or 'off'", ovSleepAt,
                val -> sendOverviewCommand(val.equalsIgnoreCase("off") || val.isEmpty()
                        ? "/sleep off" : "/sleep set " + val.replace(":", ""))));
        addOvButtonRow(col, "tz",          "time zone",   () -> promptOverviewField(
                "time zone", "IANA zone (e.g. America/Denver)", ovTzZone,
                val -> { if (!val.isEmpty()) sendOverviewCommand("/tz " + val); }));

        // ── s0ma (exact OG order) ──
        col.addView(makeOverviewDivider());
        col.addView(makeOverviewHeading("s0ma"));
        addOvInfoRow(col, "context",  "context");
        addOvInfoRow(col, "goal",     "goal");

        ovGoalActionsRow = new LinearLayout(this);
        ovGoalActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        ovGoalActionsRow.setPadding(dp(4), dp(2), 0, dp(8));
        ovGoalActionsRow.setVisibility(View.GONE);
        TextView gPause = AsciiUi.flatButton(this, "pause", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false, 11.5f, 10, 5, () -> sendOverviewCommand("/goal pause"));
        TextView gResume = AsciiUi.flatButton(this, "resume", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false, 11.5f, 10, 5, () -> sendOverviewCommand("/goal resume"));
        TextView gClear = AsciiUi.flatButton(this, "clear", AsciiUi.FG_RED, AsciiUi.FG_RED, false, 11.5f, 10, 5, () -> sendOverviewCommand("/goal clear"));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.rightMargin = dp(6);
        gPause.setLayoutParams(gLp);
        gResume.setLayoutParams(new LinearLayout.LayoutParams(gLp));
        ovGoalActionsRow.addView(gPause);
        ovGoalActionsRow.addView(gResume);
        ovGoalActionsRow.addView(gClear);
        col.addView(ovGoalActionsRow);

        addOvInfoRow(col, "jobs",     "jobs");
        addOvInfoRow(col, "mor",      "mor (rag)");
        ovMorIngestBtn = AsciiUi.flatButton(
                this, "ingest all", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                11.5f, 10, 5, () -> sendOverviewCommand("/mor ingest --all"));
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.leftMargin = dp(4);
        mLp.bottomMargin = dp(6);
        ovMorIngestBtn.setLayoutParams(mLp);
        ovMorIngestBtn.setVisibility(View.GONE);
        col.addView(ovMorIngestBtn);

        addOvInfoRow(col, "commands", "commands");
        addOvInfoRow(col, "watches",  "watches");

        // ── model (exact OG order) ──
        col.addView(makeOverviewDivider());
        col.addView(makeOverviewHeading("model"));
        addOvButtonRow(col, "model_server", "server", () -> promptOverviewField(
                "model server", "https://...", ovModelServer,
                val -> { if (!val.isEmpty()) sendOverviewCommand("/model server " + val); }));
        addOvButtonRow(col, "model_name", "model", () -> promptOverviewField(
                "model name", "vendor/model-name", ovModelName,
                val -> { if (!val.isEmpty()) sendOverviewCommand("/model name " + val); }));
        addOvInfoRow(col, "model_key", "api key");
        addOvButtonRow(col, "model_type", "type", () -> sendOverviewCommand(
                "/model type " + (ovModelHosted ? "local" : "hosted")));
        addOvButtonRow(col, "model_window", "window", () -> promptOverviewField(
                "context window", "tokens (e.g. 1000000) or 'auto'", ovModelWindow,
                val -> { if (!val.isEmpty()) sendOverviewCommand("/model context " + val); }));
        addOvButtonRow(col, "embeddings", "embeddings", () -> sendOverviewCommand(
                "/embeddings " + (ovEmbeddings ? "off" : "on")));

        // ── mcp (exact OG order) ──
        col.addView(makeOverviewDivider());
        col.addView(makeOverviewHeading("mcp"));
        ovMcpHost = new LinearLayout(this);
        ovMcpHost.setOrientation(LinearLayout.VERTICAL);
        ovMcpHost.addView(AsciiUi.monoText(this, "  loading…", AsciiUi.FG_MUTED, 12.5f, false));
        col.addView(ovMcpHost);

        scroll.addView(col);
        return scroll;
    }

    private View makeOverviewDivider() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(10), 0, dp(4));
        wrap.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));
        return wrap;
    }

    private TextView makeOverviewHeading(String title) {
        TextView tv = AsciiUi.monoText(this, title, AsciiUi.FG_TEAL, 13f, true);
        tv.setPadding(dp(2), dp(6), 0, dp(6));
        return tv;
    }

    private void addOvButtonRow(LinearLayout parent, String key, String label, Runnable onTap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(5), 0, dp(5));

        TextView lbl = AsciiUi.monoText(this, label, AsciiUi.FG_TEXT, 13f, false);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        row.addView(lbl);

        TextView valBtn = AsciiUi.statefulButton(
                this, "---", AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false,
                12f, 12, 7, onTap);
        valBtn.setMinWidth(dp(116));
        valBtn.setSingleLine(true);
        ovActionBtns.put(key, valBtn);
        row.addView(valBtn);

        parent.addView(row);
    }

    private void addOvInfoRow(LinearLayout parent, String key, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(4), dp(4), 0, dp(4));

        TextView lbl = AsciiUi.monoText(this, label, AsciiUi.FG_MUTED, 12.5f, false);
        lbl.setMinWidth(dp(96));
        lbl.setPadding(0, 0, dp(8), 0);
        row.addView(lbl);

        TextView val = AsciiUi.monoText(this, "---", AsciiUi.FG_TEXT, 12.5f, false);
        val.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        val.setLineSpacing(0f, 1.25f);
        val.setTextIsSelectable(true);
        ovValueViews.put(key, val);
        row.addView(val);

        parent.addView(row);
    }

    private interface StringConsumer {
        void accept(String value);
    }

    private void promptOverviewField(String title, String hint, String current, StringConsumer onSave) {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.outline(this, AsciiUi.BG_TERM, AsciiUi.FG_TEAL));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        box.addView(AsciiUi.monoText(this, title, AsciiUi.FG_TEAL, 14f, true));
        EditText et = makeSettingsEdit(hint, current == null ? "" : current, false);
        box.addView(et);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);

        Button cancel = AsciiUi.dialogButton(this, "Cancel", AsciiUi.FG_ACCENT, false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancel.setLayoutParams(cLp);
        cancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(cancel);

        Button ok = AsciiUi.dialogButton(this, "Apply", AsciiUi.FG_TEAL, true);
        ok.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ok.setOnClickListener(v -> {
            String val = et.getText().toString().trim();
            dlg.dismiss();
            onSave.accept(val);
        });
        row.addView(ok);
        box.addView(row);

        dlg.setContentView(box);
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
        et.requestFocus();
    }

    private void cycleReasoning() {
        String[] modes = {"auto", "low", "medium", "xhigh"};
        String cur = ovReasoning.replace("forced ", "").trim().toLowerCase();
        int idx = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) {
                idx = (i + 1) % modes.length;
                break;
            }
        }
        sendOverviewCommand("/mode " + modes[idx]);
    }

    private void cycleWorkerReasoning() {
        String[] modes = {"low", "medium", "xhigh"};
        String cur = ovWorkerReasoning.trim().toLowerCase();
        int idx = 1;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) {
                idx = (i + 1) % modes.length;
                break;
            }
        }
        sendOverviewCommand("/mode workers " + modes[idx]);
    }

    private void cycleMachineTarget() {
        String[] targets = ovMachineClientExec
                ? new String[]{"vm", "host", "client"}
                : new String[]{"vm", "host"};
        String cur = ovMachineTarget.trim().toLowerCase();
        int idx = 0;
        for (int i = 0; i < targets.length; i++) {
            if (targets[i].equals(cur)) {
                idx = (i + 1) % targets.length;
                break;
            }
        }
        sendOverviewCommand("/machine " + targets[idx]);
    }

    private void cycleBrowserAccess() {
        String[] modes = {"off", "read", "full"};
        String cur = ovBrowserAccess.trim().toLowerCase();
        int idx = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) {
                idx = (i + 1) % modes.length;
                break;
            }
        }
        sendOverviewCommand("/browser " + modes[idx]);
    }

    private void sendAttachAction(JSONObject action, String reqKind) {
        if (!connected || legacyServerMode) {
            if ("project_mut".equals(reqKind) || "exp_mut".equals(reqKind) || "worker_mut".equals(reqKind)) {
                Toast.makeText(this, "Not connected", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        try {
            long id = nextReqId.getAndIncrement();
            JSONObject act = new JSONObject();
            act.put("id", id);
            act.put("action", action);
            JSONObject payload = new JSONObject();
            payload.put("Act", act);
            pendingReqKind.put(id, reqKind);
            NativeBridge.nativeSendAttachJson(payload.toString());
        } catch (Exception ignored) {
        }
    }

    private void requestOverviewSnapshot() {
        if (!connected || legacyServerMode) return;
        try {
            long id = nextReqId.getAndIncrement();
            JSONObject act = new JSONObject();
            act.put("id", id);
            act.put("action", "Overview");
            JSONObject payload = new JSONObject();
            payload.put("Act", act);
            pendingReqKind.put(id, "overview");
            NativeBridge.nativeSendAttachJson(payload.toString());
        } catch (Exception ignored) {
        }
    }

    private void sendOverviewCommand(String cmd) {
        if (!connected || legacyServerMode) {
            Toast.makeText(this, "Not connected", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            long id = nextReqId.getAndIncrement();
            JSONObject inner = new JSONObject();
            inner.put("text", cmd);
            JSONObject action = new JSONObject();
            action.put("Command", inner);
            JSONObject act = new JSONObject();
            act.put("id", id);
            act.put("action", action);
            JSONObject payload = new JSONObject();
            payload.put("Act", act);
            pendingReqKind.put(id, "cmd:" + cmd);
            NativeBridge.nativeSendAttachJson(payload.toString());
            ovReplyBanner.setText("queued: " + cmd);
            ovReplyBanner.setTextColor(AsciiUi.FG_ACCENT);
            ovReplyBanner.setVisibility(View.VISIBLE);
            mainHandler.postDelayed(this::requestOverviewSnapshot, 450);
            mainHandler.postDelayed(this::requestOverviewSnapshot, 1200);
        } catch (Exception ignored) {
        }
    }

    private void applyOverviewSnapshot(JSONObject snap) {
        if (snap == null) return;
        ovBusy = snap.optBoolean("busy", false);
        ovReasoning = snap.optString("reasoning", "auto");
        ovWorkerReasoning = snap.optString("worker_reasoning", "medium");
        if (ovWorkerReasoning.isEmpty()) ovWorkerReasoning = "medium";
        ovLooping = snap.optBoolean("looping", false);
        ovApproval = snap.optBoolean("approval", false);
        ovVoiceOn = snap.optBoolean("voice_on", false);
        ovVmAccess = snap.optBoolean("vm_access", true);
        ovBrowserAccess = snap.optString("browser_access", "off");
        ovMachineTarget = snap.optString("machine_target", snap.optBoolean("machine_host", false) ? "host" : "vm");
        if (ovMachineTarget.isEmpty()) ovMachineTarget = snap.optBoolean("machine_host", false) ? "host" : "vm";
        ovMachineClient = snap.isNull("machine_client") ? "" : snap.optString("machine_client", "");
        ovMachineClientExec = snap.optBoolean("machine_client_exec", false);
        ovSleepAt = snap.isNull("sleep_at") ? "" : snap.optString("sleep_at", "");
        ovTzZone = snap.isNull("tz_zone") ? "" : snap.optString("tz_zone", "");
        ovGoalSet = snap.optBoolean("goal_set", false);

        ovCtxUsed = 0;
        ovCtxWindow = 0;
        ovCtxError = "";
        boolean ctxErr = false;
        JSONObject ctxObj = snap.optJSONObject("context");
        if (ctxObj != null && ctxObj.has("Ok")) {
            JSONArray pair = ctxObj.optJSONArray("Ok");
            if (pair != null && pair.length() >= 2) {
                ovCtxUsed = pair.optLong(0, 0);
                ovCtxWindow = pair.optLong(1, 0);
            }
        } else if (ctxObj != null && ctxObj.has("Err")) {
            ctxErr = true;
            ovCtxError = ctxObj.optString("Err", "context error");
        }

        boolean modelWarn = false;
        JSONObject model = snap.optJSONObject("model");
        if (model != null) {
            ovModelServer = model.optString("server", "");
            ovModelName = model.optString("model", "");
            ovModelHosted = model.optBoolean("hosted", true);
            ovEmbeddings = model.optBoolean("embeddings", false);
            ovModelWindow = model.isNull("context") ? "" : String.valueOf(model.optLong("context", 0));
            String warn = model.isNull("warning") ? "" : model.optString("warning", "").trim();
            modelWarn = !warn.isEmpty();
        }
        ovDown = snap.optBoolean("restored", false) || ctxErr || modelWarn;

        JSONArray mcp = snap.optJSONArray("mcp");
        ovMcpTotal = mcp != null ? mcp.length() : 0;
        ovMcpOk = 0;
        if (mcp != null) {
            for (int i = 0; i < mcp.length(); i++) {
                JSONObject s = mcp.optJSONObject(i);
                if (s != null && "connected".equalsIgnoreCase(s.optString("state", ""))) {
                    ovMcpOk++;
                }
            }
        }

        JSONObject rep = snap.optJSONObject("reply");
        if (rep != null) {
            long seq = rep.optLong("seq", 0);
            if (seq > ovLastReplySeq) {
                ovLastReplySeq = seq;
                boolean prob = rep.optBoolean("problem", false);
                String text = AsciiUi.stripAnsi(rep.optString("text", "")).trim();
                if (!text.isEmpty()) {
                    ovReplyBanner.setText((prob ? "! " : "ok: ") + text);
                    ovReplyBanner.setTextColor(prob ? AsciiUi.FG_RED : AsciiUi.FG_TEAL);
                    ovReplyBanner.setVisibility(View.VISIBLE);
                }
            }
        }

        refreshOverviewUi(snap);
    }

    private String clipShort(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    private void refreshOverviewUi(JSONObject snap) {
        patchbayAsciiView.setText(AsciiUi.buildOverviewPatchbay(
                ovMachineTarget, ovMachineClient, ovMachineClientExec, ovVmAccess,
                ovBusy || turnActive, ovDown, ovCtxUsed, ovCtxWindow, ovBrowserAccess,
                ovLooping, ovApproval, ovVoiceOn, ovMcpOk, ovMcpTotal, ovReasoning));

        // settings rows
        setOvBtn("reasoning", ovReasoning.replace("forced ", "").toLowerCase(), AsciiUi.FG_TEAL, false);
        setOvBtn("subagents", ovWorkerReasoning.toLowerCase(), AsciiUi.FG_TEAL, false);
        setOvBtn("loop", ovLooping ? "on" : "off", ovLooping ? AsciiUi.FG_GREEN : AsciiUi.FG_ACCENT, ovLooping);
        setOvBtn("approval", ovApproval ? "on" : "off", ovApproval ? AsciiUi.FG_GREEN : AsciiUi.FG_ACCENT, ovApproval);
        setOvBtn("voice", ovVoiceOn ? "on" : "off", ovVoiceOn ? AsciiUi.FG_TEAL : AsciiUi.FG_ACCENT, ovVoiceOn);
        setOvBtn("vm", ovVmAccess ? "on" : "off", ovVmAccess ? AsciiUi.FG_GREEN : AsciiUi.FG_RED, ovVmAccess);

        String brLbl = "read".equalsIgnoreCase(ovBrowserAccess) ? "read-only" : ovBrowserAccess.toLowerCase();
        boolean brOn = !"off".equalsIgnoreCase(ovBrowserAccess);
        setOvBtn("browser", brLbl, brOn ? AsciiUi.FG_TEAL : AsciiUi.FG_RED, false);

        String machLbl;
        if ("host".equalsIgnoreCase(ovMachineTarget)) {
            machLbl = "workstation";
        } else if ("client".equalsIgnoreCase(ovMachineTarget)) {
            machLbl = ovMachineClient.isEmpty() ? "client" : clipShort(ovMachineClient, 14);
        } else {
            machLbl = "s0ma machine";
        }
        setOvBtn("machine", machLbl, AsciiUi.FG_TEAL, false);

        setOvBtn("sleep", ovSleepAt.isEmpty() ? "off" : ovSleepAt, ovSleepAt.isEmpty() ? AsciiUi.FG_ACCENT : AsciiUi.FG_TEAL, false);
        setOvBtn("tz", ovTzZone.isEmpty() ? "host only" : clipShort(ovTzZone, 16), ovTzZone.isEmpty() ? AsciiUi.FG_ACCENT : AsciiUi.FG_TEAL, false);

        if (snap == null) return;

        // s0ma rows
        if (!ovCtxError.isEmpty()) {
            setOvVal("context", "[-] " + ovCtxError, AsciiUi.FG_RED);
        } else if (ovCtxWindow > 0) {
            int pct = (int) Math.min(100, Math.round((ovCtxUsed * 100.0) / ovCtxWindow));
            setOvVal("context", AsciiUi.shortTokens(ovCtxUsed) + " / " + AsciiUi.shortTokens(ovCtxWindow) + " (" + pct + "%)", AsciiUi.FG_TEXT);
        } else {
            setOvVal("context", "not measured yet", AsciiUi.FG_MUTED);
        }

        String goal = snap.optString("goal", "").trim();
        setOvVal("goal", ovGoalSet && !goal.isEmpty() ? goal : "none", ovGoalSet ? AsciiUi.FG_TEXT : AsciiUi.FG_MUTED);
        ovGoalActionsRow.setVisibility(ovGoalSet ? View.VISIBLE : View.GONE);

        String jobs = snap.optString("jobs", "").trim();
        setOvVal("jobs", jobs.isEmpty() ? "none" : jobs, jobs.isEmpty() ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT);

        String mor = snap.optString("mor_line", "").trim();
        setOvVal("mor", mor.isEmpty() ? "s0ma core" : mor, AsciiUi.FG_TEXT);
        ovMorIngestBtn.setVisibility((mor.contains("pending") || mor.contains("staged")) ? View.VISIBLE : View.GONE);

        boolean inShells = snap.optBoolean("in_shells", true);
        setOvVal("commands", inShells ? "in shells you see" : "[!] outside shells", inShells ? AsciiUi.FG_TEXT : AsciiUi.FG_RED);

        JSONObject watches = snap.optJSONObject("watches");
        if (watches != null) {
            String wErr = watches.isNull("error") ? "" : watches.optString("error", "");
            JSONArray running = watches.optJSONArray("running");
            int wCount = running != null ? running.length() : 0;
            if (!wErr.isEmpty()) {
                setOvVal("watches", wErr, AsciiUi.FG_RED);
            } else if (wCount == 0) {
                setOvVal("watches", "none running", AsciiUi.FG_MUTED);
            } else {
                StringBuilder wsb = new StringBuilder(wCount + " running");
                for (int i = 0; i < Math.min(3, wCount); i++) {
                    JSONArray item = running.optJSONArray(i);
                    if (item != null && item.length() > 0) {
                        wsb.append(i == 0 ? ": " : ", ").append(item.optString(0, ""));
                    }
                }
                setOvVal("watches", wsb.toString(), AsciiUi.FG_GREEN);
            }
        }

        // model rows
        JSONObject model = snap.optJSONObject("model");
        String srvShort = ovModelServer.replaceFirst("^https?://", "");
        setOvBtn("model_server", srvShort.isEmpty() ? "not set" : clipShort(srvShort, 18), AsciiUi.FG_TEAL, false);
        setOvBtn("model_name", ovModelName.isEmpty() ? "not set" : clipShort(ovModelName, 18), AsciiUi.FG_TEAL, false);
        String keyStr = (model != null && !model.isNull("key")) ? model.optString("key", "") : "";
        setOvVal("model_key", keyStr.isEmpty() ? "not set" : keyStr, keyStr.isEmpty() ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT);
        setOvBtn("model_type", ovModelHosted ? "hosted API" : "local engine", AsciiUi.FG_TEAL, false);
        String winLabel = "from API";
        if (!ovModelWindow.isEmpty() && !"0".equals(ovModelWindow)) {
            try { winLabel = AsciiUi.shortTokens(Long.parseLong(ovModelWindow)); } catch (Exception ignored) {}
        }
        setOvBtn("model_window", winLabel, AsciiUi.FG_TEAL, false);
        setOvBtn("embeddings", ovEmbeddings ? "on" : "off", ovEmbeddings ? AsciiUi.FG_TEAL : AsciiUi.FG_ACCENT, ovEmbeddings);

        // mcp rows
        ovMcpHost.removeAllViews();
        JSONArray mcp = snap.optJSONArray("mcp");
        if (mcp == null || mcp.length() == 0) {
            ovMcpHost.addView(AsciiUi.monoText(this, "  none configured", AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            for (int i = 0; i < mcp.length(); i++) {
                JSONObject s = mcp.optJSONObject(i);
                if (s == null) continue;
                final String name = s.optString("name", "?");
                String state = s.optString("state", "unknown");
                JSONArray tools = s.optJSONArray("tools");
                int tc = tools != null ? tools.length() : 0;

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(4), dp(5), 0, dp(5));

                LinearLayout infoCol = new LinearLayout(this);
                infoCol.setOrientation(LinearLayout.VERTICAL);
                infoCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                infoCol.addView(AsciiUi.monoText(this, name, AsciiUi.FG_TEXT, 13f, true));
                boolean ok = "connected".equalsIgnoreCase(state);
                infoCol.addView(AsciiUi.monoText(
                        this,
                        state + " · " + tc + (tc == 1 ? " tool" : " tools"),
                        ok ? AsciiUi.FG_ACCENT : AsciiUi.FG_RED, 11.5f, false));
                row.addView(infoCol);

                TextView relBtn = AsciiUi.flatButton(
                        this, "reload", AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                        11.5f, 10, 6, () -> sendOverviewCommand("/mcp reload " + name));
                row.addView(relBtn);
                ovMcpHost.addView(row);
            }
        }
    }

    private void setOvBtn(String key, String label, int accent, boolean inverted) {
        TextView btn = ovActionBtns.get(key);
        if (btn == null) return;
        btn.setText(label);
        AsciiUi.styleFlatButton(this, btn, accent, accent, inverted);
    }

    private void setOvVal(String key, String text, int color) {
        TextView tv = ovValueViews.get(key);
        if (tv == null) return;
        tv.setText(text);
        tv.setTextColor(color);
    }

    // ------------------------------------------------------------------ Tab 2: Term (On-Demand PTY)

    @SuppressLint("SetJavaScriptEnabled")
    private View buildTermTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(AsciiUi.BG_TERM);

        webView = new WebView(this);
        webView.setBackgroundColor(AsciiUi.BG_TERM);
        webView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(false);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        webView.addJavascriptInterface(new JsTermBridge(), "AndroidTerm");
        webView.loadUrl("file:///android_asset/terminal.html");
        col.addView(webView);

        col.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_TERM);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setPadding(dp(8), dp(6), dp(8), dp(6));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        row.addView(makeKeyBtn("esc", () -> sendRawBytes(new byte[]{0x1b})));
        row.addView(makeKeyBtn("tab", () -> sendRawBytes(new byte[]{'\t'})));
        ctrlBtn = makeStatefulKeyBtn("ctrl", this::toggleCtrl);
        row.addView(ctrlBtn);
        altBtn = makeStatefulKeyBtn("alt", this::toggleAlt);
        row.addView(altBtn);
        row.addView(makeKeyBtn("^c", () -> sendRawBytes(new byte[]{0x03})));
        row.addView(makeKeyBtn("^o", () -> sendRawBytes(new byte[]{0x0f})));
        row.addView(makeKeyBtn("↑", () -> sendAscii("\u001b[A")));
        row.addView(makeKeyBtn("↓", () -> sendAscii("\u001b[B")));
        row.addView(makeKeyBtn("←", () -> sendAscii("\u001b[D")));
        row.addView(makeKeyBtn("→", () -> sendAscii("\u001b[C")));
        row.addView(makeKeyBtn("alt+l", () -> sendRawBytes(new byte[]{0x1b, 'l'})));
        row.addView(makeKeyBtn("alt+p", () -> sendRawBytes(new byte[]{0x1b, 'p'})));
        row.addView(makeKeyBtn("alt+m", () -> sendRawBytes(new byte[]{0x1b, 'm'})));
        row.addView(makeKeyBtn("alt+v", () -> sendRawBytes(new byte[]{0x1b, 'v'})));
        row.addView(makeKeyBtn("alt+o", () -> sendRawBytes(new byte[]{0x1b, 'o'})));
        row.addView(makeKeyBtn("alt+w", () -> sendRawBytes(new byte[]{0x1b, 'w'})));
        row.addView(makeKeyBtn("alt+1", () -> sendRawBytes(new byte[]{0x1b, '1'})));
        row.addView(makeKeyBtn("a-", () -> adjustFontSize(-1)));
        row.addView(makeKeyBtn("a+", () -> adjustFontSize(1)));
        scroll.addView(row);
        col.addView(scroll);

        return col;
    }

    private TextView makeKeyBtn(String label, Runnable action) {
        TextView tv = AsciiUi.flatButton(
                this, label, AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                12f, 9, 7, () -> {
                    action.run();
                    focusTerminal();
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeStatefulKeyBtn(String label, Runnable action) {
        TextView tv = AsciiUi.statefulButton(
                this, label, AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, false,
                12f, 9, 7, () -> {
                    action.run();
                    focusTerminal();
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void ensureTermStreamOpen() {
        if (termOpened || !connected || legacyServerMode) return;
        termOpened = NativeBridge.nativeOpenTerm(termCols, termRows, termXPixel, termYPixel);
        if (termOpened && webReady && webView != null) {
            mainHandler.post(() -> webView.evaluateJavascript("window.s0maClear()", null));
        }
    }

    private void toggleCtrl() {
        stickyCtrl = !stickyCtrl;
        syncModButtons();
    }

    private void toggleAlt() {
        stickyAlt = !stickyAlt;
        syncModButtons();
    }

    private void syncModButtons() {
        mainHandler.post(() -> {
            AsciiUi.styleFlatButton(this, ctrlBtn, AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, stickyCtrl);
            AsciiUi.styleFlatButton(this, altBtn, AsciiUi.FG_TEAL, AsciiUi.FG_ACCENT, stickyAlt);
            if (webView != null) {
                webView.evaluateJavascript("window.s0maSetMods(" + stickyCtrl + "," + stickyAlt + ")", null);
            }
        });
    }

    private void adjustFontSize(int delta) {
        fontSize = Math.max(8, Math.min(22, fontSize + delta));
        prefs.edit().putInt(KEY_FONT_SIZE, fontSize).apply();
        if (webView != null) {
            webView.evaluateJavascript("window.s0maSetFontSize(" + fontSize + ")", null);
        }
    }

    private void focusTerminal() {
        if (webView != null) {
            webView.requestFocus();
            webView.evaluateJavascript("window.s0maFocus()", null);
        }
    }

    private void sendAscii(String s) {
        sendRawBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private void sendRawBytes(byte[] bytes) {
        NativeBridge.nativeSendInput(bytes);
    }

    private void copyToClipboard(String text, String toast) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("s0ma", text));
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ Connection Lifecycle

    private void connectNow() {
        String host = prefs.getString(KEY_HOST, "").trim();
        int port = prefs.getInt(KEY_PORT, 42420);
        String pin = prefs.getString(KEY_SERVER_PIN, "").trim();
        String wgConf = prefs.getString(KEY_WG_CONF, "");
        int wgMode = prefs.getInt(KEY_WG_MODE, 0);

        if (host.isEmpty() || pin.isEmpty()) {
            showSettingsDialog();
            return;
        }

        connected = false;
        legacyServerMode = false;
        termOpened = false;
        legacyBanner.setVisibility(View.GONE);
        pendingReqKind.clear();
        workerFeeds.clear();
        updateWorkersChip();

        String devName = (Build.MODEL != null && !Build.MODEL.trim().isEmpty())
                ? Build.MODEL.trim().replaceAll("[^A-Za-z0-9._-]", "-")
                : "android";

        NativeBridge.nativeConnect(host, port, pin, wgConf, wgMode, devName, this);
    }

    // ------------------------------------------------------------------ NativeBridge.SessionCallback

    @Override
    public void onAttachEvent(String jsonLine) {
        if (jsonLine == null || jsonLine.isEmpty()) return;
        mainHandler.post(() -> handleAttachJson(jsonLine));
    }

    private void handleAttachJson(String jsonLine) {
        try {
            JSONObject msg = new JSONObject(jsonLine);

            if (msg.has("Snapshot")) {
                JSONObject snap = msg.optJSONObject("Snapshot");
                if (snap == null) return;
                streamFeed.removeAllViews();
                streamBlocks.clear();
                currentAssistantBlock = null;

                JSONObject disp = snap.optJSONObject("display");
                if (disp != null) {
                    JSONArray entries = disp.optJSONArray("entries");
                    if (entries != null) {
                        int start = Math.max(0, entries.length() - 350);
                        for (int i = start; i < entries.length(); i++) {
                            JSONArray tup = entries.optJSONArray(i);
                            if (tup != null && tup.length() >= 3) {
                                applyEntry(tup.opt(2));
                            }
                        }
                    }
                    turnActive = disp.optBoolean("active", false);
                    currentActivity = parseActivityLabel(disp.opt("activity"));
                    queuedCount = disp.optInt("queued", 0);
                    refreshComposerMode();
                    refreshActivityStrip();
                    ensureSpinnerRunning();
                }

                renderApprovals(snap.optJSONArray("approvals"));
                applyFeedsSnapshot(snap.optJSONArray("feeds"));
                if (!snap.isNull("machine_target")) {
                    ovMachineTarget = snap.optString("machine_target", "vm").toLowerCase();
                }
                JSONObject mc = snap.optJSONObject("machine_client");
                if (mc != null) {
                    ovMachineClient = mc.optString("host", "");
                    ovMachineClientExec = mc.optBoolean("exec_capable", false);
                }

                if (streamBlocks.isEmpty()) {
                    renderEmptyWelcome();
                } else {
                    autoScrollPinned = true;
                    scheduleStreamRender();
                }
                requestOverviewSnapshot();
                return;
            }

            if (msg.has("Display")) {
                Object dispObj = msg.opt("Display");
                if (dispObj instanceof String) {
                    String ev = (String) dispObj;
                    switch (ev) {
                        case "Begin":
                            turnActive = true;
                            refreshComposerMode();
                            refreshActivityStrip();
                            ensureSpinnerRunning();
                            break;
                        case "End":
                            turnActive = false;
                            currentActivity = "";
                            transientNote = "";
                            refreshComposerMode();
                            refreshActivityStrip();
                            break;
                        case "BeginTurn":
                            currentAssistantBlock = null;
                            break;
                        case "HistoryPurged":
                            renderEmptyWelcome();
                            break;
                        default:
                            break;
                    }
                } else if (dispObj instanceof JSONObject) {
                    JSONObject ev = (JSONObject) dispObj;
                    if (ev.has("Entry")) {
                        applyEntry(ev.opt("Entry"));
                        scheduleStreamRender();
                    } else if (ev.has("Activity")) {
                        currentActivity = parseActivityLabel(ev.opt("Activity"));
                        refreshActivityStrip();
                        ensureSpinnerRunning();
                    } else if (ev.has("Queued")) {
                        queuedCount = ev.optInt("Queued", 0);
                        refreshActivityStrip();
                    } else if (ev.has("Transient")) {
                        transientNote = ev.isNull("Transient") ? "" : AsciiUi.stripAnsi(ev.optString("Transient", "")).trim();
                        refreshActivityStrip();
                        ensureSpinnerRunning();
                    }
                }
                return;
            }

            if (msg.has("Approvals")) {
                renderApprovals(msg.optJSONArray("Approvals"));
                return;
            }

            if (msg.has("Feed")) {
                applyFeedChange(msg.optJSONObject("Feed"));
                return;
            }

            if (msg.has("Machine")) {
                JSONObject m = msg.optJSONObject("Machine");
                if (m != null) {
                    ovMachineTarget = m.optString("target", "vm").toLowerCase();
                    JSONObject mc = m.optJSONObject("client");
                    if (mc != null) {
                        ovMachineClient = mc.optString("host", "");
                        ovMachineClientExec = mc.optBoolean("exec_capable", false);
                    } else {
                        ovMachineClient = "";
                        ovMachineClientExec = false;
                    }
                    refreshOverviewUi(null);
                }
                return;
            }

            if (msg.has("Answer")) {
                JSONObject ans = msg.optJSONObject("Answer");
                if (ans == null) return;
                long id = ans.optLong("id", 0);
                String kind = pendingReqKind.remove(id);
                JSONObject body = ans.optJSONObject("answer");
                if (body == null) return;

                if (body.has("Note")) {
                    String note = AsciiUi.stripAnsi(body.optString("Note", "")).trim();
                    if (!note.isEmpty()) {
                        Toast.makeText(this, note, Toast.LENGTH_SHORT).show();
                    }
                } else if (body.has("Acted")) {
                    JSONObject acted = body.optJSONObject("Acted");
                    if (acted == null) return;
                    if (acted.has("Ok")) {
                        String okText = acted.optString("Ok", "");
                        if ("overview".equals(kind)) {
                            if (!okText.isEmpty() && !okText.equals("null")) {
                                JSONArray pair = new JSONArray(okText);
                                if (pair.length() >= 1) {
                                    applyOverviewSnapshot(pair.optJSONObject(0));
                                }
                            }
                        } else if ("projects_list".equals(kind)) {
                            if (projectsCtrl != null) projectsCtrl.handleBoardsListJson(okText);
                        } else if ("projects_detail".equals(kind)) {
                            if (projectsCtrl != null) projectsCtrl.handleBoardDetailJson(okText);
                        } else if ("projects_tree_list".equals(kind)) {
                            if (projectsCtrl != null) projectsCtrl.handleTreeListJson(okText);
                        } else if ("projects_tree_read".equals(kind)) {
                            if (projectsCtrl != null) projectsCtrl.handleFileReadJson(okText);
                        } else if ("projects_tree_mut".equals(kind) || "project_mut".equals(kind)) {
                            if (!okText.isEmpty()) Toast.makeText(this, okText, Toast.LENGTH_SHORT).show();
                            if (projectsCtrl != null) {
                                mainHandler.postDelayed(() -> projectsCtrl.refreshCurrent(), 250);
                            }
                        } else if ("exp_snapshot".equals(kind)) {
                            if (experimentsCtrl != null) experimentsCtrl.handleSnapshotJson(okText);
                        } else if ("exp_live_detail".equals(kind)) {
                            if (experimentsCtrl != null) experimentsCtrl.handleLiveDetailJson(okText);
                        } else if ("exp_bench".equals(kind)) {
                            if (experimentsCtrl != null) experimentsCtrl.handleBenchDiffJson(okText);
                        } else if ("exp_logs".equals(kind)) {
                            if (experimentsCtrl != null) experimentsCtrl.handleTrialLogsJson(okText);
                        } else if ("exp_mut".equals(kind)) {
                            if (experimentsCtrl != null) experimentsCtrl.handleMutationOk(okText);
                        } else if ("worker_mut".equals(kind)) {
                            if (!okText.isEmpty()) Toast.makeText(this, okText, Toast.LENGTH_SHORT).show();
                        } else if ("approve".equals(kind) || "deny".equals(kind)) {
                            Toast.makeText(this, okText, Toast.LENGTH_SHORT).show();
                        }
                    } else if (acted.has("Err")) {
                        String err = acted.optString("Err", "error");
                        if (kind != null && kind.startsWith("projects_")) {
                            if (projectsCtrl != null) projectsCtrl.handleError(kind, err);
                        } else if (kind != null && kind.startsWith("exp_")) {
                            if (experimentsCtrl != null) experimentsCtrl.handleError(kind, err);
                        } else {
                            Toast.makeText(this, "error: " + err, Toast.LENGTH_SHORT).show();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onTerminalOutput(byte[] data) {
        if (data == null || data.length == 0) return;
        String b64 = Base64.encodeToString(data, Base64.NO_WRAP);
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.s0maWriteBase64('" + b64 + "')", null);
            }
        });
    }

    @Override
    public void onStateChanged(String state, String detail) {
        mainHandler.post(() -> {
            String slug = detail == null ? "" : detail.toLowerCase().replace(" ", "_");
            switch (state) {
                case "connected":
                    connected = true;
                    legacyServerMode = false;
                    legacyBanner.setVisibility(View.GONE);
                    headerPath.setText("/s0ma/" + slug);
                    headerPath.setTextColor(AsciiUi.FG_WARN);
                    if (activeTab == TAB_TERM) {
                        ensureTermStreamOpen();
                    } else if (activeTab == TAB_EXPERIMENTS && experimentsCtrl != null) {
                        experimentsCtrl.setTabVisible(true);
                        experimentsCtrl.refreshCurrent();
                        mainHandler.removeCallbacks(expPollTick);
                        mainHandler.postDelayed(expPollTick, 2500);
                    } else if (activeTab == TAB_PROJECTS && projectsCtrl != null) {
                        projectsCtrl.refreshCurrent();
                        mainHandler.removeCallbacks(projectsPollTick);
                        mainHandler.postDelayed(projectsPollTick, 3000);
                    } else if (activeTab == TAB_OVERVIEW) {
                        requestOverviewSnapshot();
                        mainHandler.removeCallbacks(overviewPollTick);
                        mainHandler.postDelayed(overviewPollTick, 2500);
                    }
                    break;
                case "legacy_connected":
                    connected = true;
                    legacyServerMode = true;
                    termOpened = true;
                    legacyBanner.setVisibility(View.VISIBLE);
                    headerPath.setText("/s0ma/" + slug + "/pty");
                    headerPath.setTextColor(AsciiUi.FG_WARN);
                    switchTab(TAB_TERM);
                    break;
                case "connecting":
                    connected = false;
                    headerPath.setText("/s0ma/" + slug);
                    headerPath.setTextColor(AsciiUi.FG_ACCENT);
                    break;
                case "error":
                    connected = false;
                    termOpened = false;
                    headerPath.setText("/s0ma/error");
                    headerPath.setTextColor(AsciiUi.FG_RED);
                    Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
                    break;
                default:
                    connected = false;
                    termOpened = false;
                    turnActive = false;
                    refreshComposerMode();
                    refreshActivityStrip();
                    headerPath.setText("/s0ma/offline");
                    headerPath.setTextColor(AsciiUi.FG_ACCENT);
                    break;
            }
        });
    }

    @Override
    public void onClipboardCopy(String text) {
        mainHandler.post(() -> copyToClipboard(text, "copied from s0ma"));
    }

    // ------------------------------------------------------------------ WebView JS Bridge

    private final class JsTermBridge {
        @JavascriptInterface
        public void onReady(int cols, int rows) {
            termCols = Math.max(20, cols);
            termRows = Math.max(8, rows);
            webReady = true;
            mainHandler.post(() -> {
                if (webView != null) {
                    webView.evaluateJavascript("window.s0maSetFontSize(" + fontSize + ")", null);
                }
                if (activeTab == TAB_TERM && connected && !legacyServerMode) {
                    ensureTermStreamOpen();
                }
            });
        }

        @JavascriptInterface
        public void onResize(int cols, int rows, int xpixel, int ypixel) {
            if (cols <= 0 || rows <= 0) return;
            termCols = cols;
            termRows = rows;
            termXPixel = xpixel;
            termYPixel = ypixel;
            NativeBridge.nativeResize(cols, rows, xpixel, ypixel);
        }

        @JavascriptInterface
        public void onInputBase64(String b64) {
            try {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                NativeBridge.nativeSendInput(bytes);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void onModsCleared() {
            stickyCtrl = false;
            stickyAlt = false;
            syncModButtons();
        }
    }

    // ------------------------------------------------------------------ Flat Terminal Settings Dialog

    private void showSettingsDialog() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_TERM);
        scroll.setFitsSystemWindows(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(AsciiUi.BG_TERM);
        box.setPadding(dp(16), dp(14), dp(16), dp(24));

        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int topI, botI, leftI, rightI;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime()
                );
                topI = bars.top;
                botI = bars.bottom;
                leftI = bars.left;
                rightI = bars.right;
            } else {
                topI = insets.getSystemWindowInsetTop();
                botI = insets.getSystemWindowInsetBottom();
                leftI = insets.getSystemWindowInsetLeft();
                rightI = insets.getSystemWindowInsetRight();
            }
            box.setPadding(dp(16) + leftI, dp(14) + topI, dp(16) + rightI, dp(24) + botI);
            return insets;
        });

        box.addView(AsciiUi.monoText(this, "/s0ma/config", AsciiUi.FG_WARN, 18f, true));
        TextView sub = AsciiUi.monoText(this, "quic mTLS + embedded boringtun wireguard", AsciiUi.FG_ACCENT, 11.5f, false);
        sub.setPadding(0, dp(2), 0, dp(12));
        box.addView(sub);
        box.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));

        // 1. Phone Identity
        box.addView(makeSectionHeading("1. phone identity"));
        TextView fpView = AsciiUi.monoText(this, clientFingerprint, AsciiUi.FG_TEXT, 11.5f, false);
        fpView.setTextIsSelectable(true);
        fpView.setPadding(0, dp(2), 0, dp(6));
        box.addView(fpView);

        Button copyBoot = AsciiUi.dialogButton(this, "Copy Bootstrap Command", AsciiUi.FG_TEAL, false);
        copyBoot.setOnClickListener(v -> {
            String dev = (Build.MODEL != null && !Build.MODEL.trim().isEmpty())
                    ? Build.MODEL.trim().replaceAll("[^A-Za-z0-9._-]", "-")
                    : "android";
            String cmd = "~/s0ma/target/release/s0ma --quic-bootstrap " + clientFingerprint + " " + dev;
            copyToClipboard(cmd, "copied bootstrap command");
        });
        box.addView(copyBoot);

        // 2. Workstation Endpoint
        box.addView(makeSectionHeading("2. workstation endpoint"));
        EditText hostEdit = makeSettingsEdit("workstation IP or hostname", prefs.getString(KEY_HOST, ""), false);
        box.addView(hostEdit);

        EditText portEdit = makeSettingsEdit("quic UDP port (42420)", String.valueOf(prefs.getInt(KEY_PORT, 42420)), false);
        portEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(portEdit);

        EditText pinEdit = makeSettingsEdit(
                "server pin (sha256:...) or --quic-bootstrap JSON",
                prefs.getString(KEY_SERVER_PIN, ""), true);
        pinEdit.setMinLines(2);
        box.addView(pinEdit);

        TextView pinStatus = AsciiUi.monoText(this, "", AsciiUi.FG_ACCENT, 11.5f, false);
        pinStatus.setPadding(0, dp(4), 0, 0);
        box.addView(pinStatus);

        Runnable updatePinStatus = () -> {
            String raw = pinEdit.getText().toString().trim();
            if (raw.isEmpty()) {
                pinStatus.setText("run bootstrap command over ssh and paste JSON reply here");
                pinStatus.setTextColor(AsciiUi.FG_MUTED);
                return;
            }
            String res = NativeBridge.nativeParseServerPin(raw);
            if (res.startsWith("OK:")) {
                String[] parts = res.substring(3).split("\\|", -1);
                String fp = parts[0];
                pinStatus.setText("ok: " + fp.substring(0, Math.min(26, fp.length())) + "…");
                pinStatus.setTextColor(AsciiUi.FG_GREEN);
                if (parts.length > 1 && !parts[1].isEmpty()) {
                    portEdit.setText(parts[1]);
                }
            } else {
                pinStatus.setText("err: " + res.replaceFirst("^ERR:", ""));
                pinStatus.setTextColor(AsciiUi.FG_RED);
            }
        };
        updatePinStatus.run();
        pinEdit.addTextChangedListener(new SimpleTextWatcher(updatePinStatus));

        // 3. Embedded WireGuard
        box.addView(makeSectionHeading("3. wireguard split tunnel"));
        RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        int savedMode = prefs.getInt(KEY_WG_MODE, 0);
        String[] modeLabels = {
                "auto (LAN direct, WireGuard off-LAN)",
                "force embedded WireGuard",
                "direct LAN only"
        };
        for (int idx = 0; idx < modeLabels.length; idx++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + idx);
            rb.setText(modeLabels[idx]);
            rb.setTextColor(AsciiUi.FG_TEXT);
            rb.setTypeface(Typeface.MONOSPACE);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            if (idx == savedMode) rb.setChecked(true);
            modeGroup.addView(rb);
        }
        box.addView(modeGroup);

        Button importWgBtn = AsciiUi.dialogButton(this, "Import wireguard.conf", AsciiUi.FG_TEAL, false);
        importWgBtn.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_PICK_WG_CONF);
        });
        box.addView(importWgBtn);

        EditText wgEdit = makeSettingsEdit(
                "or paste wireguard.conf ([Interface] + [Peer])",
                prefs.getString(KEY_WG_CONF, ""), true);
        wgEdit.setMinLines(4);
        wgEdit.setMaxLines(9);
        box.addView(wgEdit);

        TextView wgStatus = AsciiUi.monoText(this, "", AsciiUi.FG_ACCENT, 11.5f, false);
        wgStatus.setPadding(0, dp(4), 0, dp(10));
        box.addView(wgStatus);

        activeWgEdit = wgEdit;
        activeWgStatus = wgStatus;
        Runnable updateWgStatus = () -> refreshWgStatus(wgEdit.getText().toString(), wgStatus);
        updateWgStatus.run();
        wgEdit.addTextChangedListener(new SimpleTextWatcher(updateWgStatus));

        box.addView(AsciiUi.hRule(this, AsciiUi.FG_ACCENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(10), 0, 0);

        Button cancelBtn = AsciiUi.dialogButton(this, "Close", AsciiUi.FG_ACCENT, false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancelBtn.setLayoutParams(cLp);
        cancelBtn.setOnClickListener(v -> dlg.dismiss());
        actions.addView(cancelBtn);

        Button saveBtn = AsciiUi.dialogButton(this, "Save & Connect", AsciiUi.FG_TEAL, true);
        saveBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        saveBtn.setOnClickListener(v -> {
            String h = hostEdit.getText().toString().trim();
            int p = 42420;
            try {
                p = Integer.parseInt(portEdit.getText().toString().trim());
            } catch (Exception ignored) {
            }
            String rawPin = pinEdit.getText().toString().trim();
            String parsedPin = NativeBridge.nativeParseServerPin(rawPin);
            String cleanPin = rawPin;
            if (parsedPin.startsWith("OK:")) {
                String[] parts = parsedPin.substring(3).split("\\|", -1);
                cleanPin = parts[0];
                if (parts.length > 1 && !parts[1].isEmpty()) {
                    try { p = Integer.parseInt(parts[1]); } catch (Exception ignored) {}
                }
            }
            int chosenMode = Math.max(0, modeGroup.getCheckedRadioButtonId() - 1000);
            prefs.edit()
                    .putString(KEY_HOST, h)
                    .putInt(KEY_PORT, p)
                    .putString(KEY_SERVER_PIN, cleanPin)
                    .putString(KEY_WG_CONF, wgEdit.getText().toString())
                    .putInt(KEY_WG_MODE, chosenMode)
                    .apply();
            dlg.dismiss();
            connectNow();
        });
        actions.addView(saveBtn);
        box.addView(actions);

        dlg.setOnDismissListener(d -> {
            activeWgEdit = null;
            activeWgStatus = null;
        });

        scroll.addView(box);
        dlg.setContentView(scroll);
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            dw.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            dw.setStatusBarColor(AsciiUi.BG_TERM);
            dw.setNavigationBarColor(AsciiUi.BG_TERM);
            dw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dlg.show();
        scroll.requestApplyInsets();
    }

    private TextView makeSectionHeading(String title) {
        TextView tv = AsciiUi.monoText(this, title, AsciiUi.FG_TEAL, 13.5f, true);
        tv.setPadding(0, dp(16), 0, dp(6));
        return tv;
    }

    private EditText makeSettingsEdit(String hint, String value, boolean multiline) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(AsciiUi.FG_MUTED);
        et.setText(value);
        et.setTextColor(AsciiUi.FG_TEAL);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        et.setTypeface(Typeface.MONOSPACE);
        et.setBackground(AsciiUi.outline(this, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        et.setPadding(dp(10), dp(9), dp(10), dp(9));
        if (multiline) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            et.setSingleLine(true);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        et.setLayoutParams(lp);
        return et;
    }

    private void refreshWgStatus(String wgText, TextView statusView) {
        String res = NativeBridge.nativeValidateWgConfig(wgText);
        if ("NONE".equals(res)) {
            statusView.setText("no wireguard config (direct LAN only)");
            statusView.setTextColor(AsciiUi.FG_MUTED);
        } else if (res.startsWith("OK:")) {
            statusView.setText("ok: " + res.substring(3).trim());
            statusView.setTextColor(AsciiUi.FG_GREEN);
        } else {
            statusView.setText("err: " + res.replaceFirst("^ERR:", ""));
            statusView.setTextColor(AsciiUi.FG_RED);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_WG_CONF && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri == null) return;
            try (InputStream is = getContentResolver().openInputStream(uri);
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                String content = sb.toString();
                if (activeWgEdit != null) {
                    activeWgEdit.setText(content);
                    if (activeWgStatus != null) refreshWgStatus(content, activeWgStatus);
                }
                Toast.makeText(this, "imported wireguard.conf", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "failed to read file: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private static final class SimpleTextWatcher implements TextWatcher {
        private final Runnable onChange;
        SimpleTextWatcher(Runnable onChange) { this.onChange = onChange; }
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable s) { onChange.run(); }
    }
}
