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
import android.text.TextWatcher;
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
import java.util.List;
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
    private static final int TAB_DECK = 1;
    private static final int TAB_TERM = 2;
    private static final int MAX_STREAM_CARDS = 80;
    private static final String[] SPINNER = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong nextReqId = new AtomicLong(1);
    private final Map<Long, String> pendingReqKind = new HashMap<>();

    private SharedPreferences prefs;
    private String clientFingerprint = "";

    // Top chrome & pinned approval overlay
    private View topBar;
    private TextView statusBadge;
    private LinearLayout approvalBannerHost;

    // 3 tab root containers & bottom tab rail
    private int activeTab = TAB_STREAM;
    private View streamView;
    private View deckView;
    private View termView;
    private LinearLayout bottomChrome;
    private LinearLayout tabBar;
    private final TextView[] tabButtons = new TextView[3];

    // Stream tab views & state
    private ScrollView streamScroll;
    private LinearLayout streamFeed;
    private LinearLayout activityStrip;
    private TextView activityLabel;
    private EditText composerInput;
    private TextView sendBtn;
    private TextView legacyBanner;

    private final List<StreamCard> streamCards = new ArrayList<>();
    private StreamCard currentAssistantCard = null;
    private boolean turnActive = false;
    private String currentActivity = "";
    private String transientNote = "";
    private int queuedCount = 0;
    private int spinnerFrame = 0;
    private boolean streamRenderPending = false;
    private boolean autoScrollPinned = true;

    // Deck tab views & state
    private TextView patchbayAsciiView;
    private TextView deckReplyBanner;
    private TextView deckTelemetryView;
    private final Map<String, TextView> deckToggleBtns = new HashMap<>();
    private boolean deckConnected = false;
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
    private long ovCtxUsed = 0;
    private long ovCtxWindow = 0;
    private long ovLastReplySeq = 0;

    // Term tab views & state (on-demand Stream B)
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

    // Periodic timers (activity spinner + deck overview poll)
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

    private final Runnable deckPollTick = new Runnable() {
        @Override
        public void run() {
            if (deckConnected && !legacyServerMode && activeTab == TAB_DECK) {
                requestOverviewSnapshot();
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
        win.setStatusBarColor(AsciiUi.BG_HEADER);
        win.setNavigationBarColor(AsciiUi.BG_HEADER);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        fontSize = prefs.getInt(KEY_FONT_SIZE, 12);
        clientFingerprint = NativeBridge.nativeInit(getFilesDir().getAbsolutePath());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_DARK);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        topBar = buildTopBar();
        root.addView(topBar);
        root.addView(AsciiUi.hRule(this, AsciiUi.BORDER_MID));

        // Pinned approval overlay visible across all 3 tabs
        approvalBannerHost = new LinearLayout(this);
        approvalBannerHost.setOrientation(LinearLayout.VERTICAL);
        approvalBannerHost.setVisibility(View.GONE);
        root.addView(approvalBannerHost);

        // Main 3-tab content container
        FrameLayout contentHost = new FrameLayout(this);
        contentHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        streamView = buildStreamTab();
        deckView = buildDeckTab();
        termView = buildTermTab();

        contentHost.addView(streamView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(deckView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(termView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(contentHost);

        // Bottom ASCII tab rail container
        bottomChrome = new LinearLayout(this);
        bottomChrome.setOrientation(LinearLayout.VERTICAL);
        bottomChrome.setBackgroundColor(AsciiUi.BG_HEADER);
        bottomChrome.addView(AsciiUi.hRule(this, AsciiUi.BORDER_MID));
        tabBar = buildTabBar();
        bottomChrome.addView(tabBar);
        root.addView(bottomChrome);

        // Android 15 edge-to-edge inset handling (status bar, display cutout, nav bar, IME)
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset;
            int bottomInset;
            int leftInset;
            int rightInset;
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
            topBar.setPadding(dp(8) + leftInset, dp(6) + topInset, dp(8) + rightInset, dp(6));
            // Hide 3-tab rail while typing so composer/terminal gets full vertical room above IME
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

        // Auto-connect if configured; otherwise prompt Settings
        String host = prefs.getString(KEY_HOST, "").trim();
        String pin = prefs.getString(KEY_SERVER_PIN, "").trim();
        if (!host.isEmpty() && !pin.isEmpty()) {
            connectNow();
        } else {
            showSettingsDialog();
        }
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

    // ------------------------------------------------------------------ Top ASCII Bezel & Tab Rail

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(AsciiUi.BG_HEADER);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView brand = AsciiUi.monoText(this, "╔═[⊕] S0MA", AsciiUi.FG_GREEN, 13f, true);
        brand.setPadding(dp(2), 0, dp(8), 0);
        bar.addView(brand);

        statusBadge = AsciiUi.asciiButton(
                this,
                "[ ○ OFFLINE ]",
                AsciiUi.FG_DIM,
                AsciiUi.BG_PANEL,
                AsciiUi.BORDER_DIM,
                11.5f,
                8,
                5,
                this::showSettingsDialog
        );
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        sbLp.rightMargin = dp(6);
        statusBadge.setLayoutParams(sbLp);
        statusBadge.setSingleLine(true);
        bar.addView(statusBadge);

        TextView reconnectBtn = AsciiUi.asciiButton(
                this, "[ ↻ ]", AsciiUi.FG_GREEN, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM, 13f, 8, 5, this::connectNow);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = dp(5);
        reconnectBtn.setLayoutParams(rLp);
        bar.addView(reconnectBtn);

        TextView settingsBtn = AsciiUi.asciiButton(
                this, "[ ⚙ ]", AsciiUi.FG_TEAL, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM, 13f, 8, 5, this::showSettingsDialog);
        bar.addView(settingsBtn);

        return bar;
    }

    private LinearLayout buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(AsciiUi.BG_HEADER);
        bar.setPadding(dp(6), dp(5), dp(6), dp(6));

        String[] labels = {"[ ◉ STREAM ]", "[ ⊞ DECK ]", "[ >_ TERM ]"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView btn = AsciiUi.asciiButton(
                    this, labels[i], AsciiUi.FG_DIM, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM,
                    12f, 6, 9, () -> switchTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
            if (i < 2) lp.rightMargin = dp(5);
            btn.setLayoutParams(lp);
            tabButtons[i] = btn;
            bar.addView(btn);
        }
        return bar;
    }

    private void switchTab(int tab) {
        activeTab = tab;
        streamView.setVisibility(tab == TAB_STREAM ? View.VISIBLE : View.GONE);
        deckView.setVisibility(tab == TAB_DECK ? View.VISIBLE : View.GONE);
        termView.setVisibility(tab == TAB_TERM ? View.VISIBLE : View.GONE);

        for (int i = 0; i < 3; i++) {
            boolean sel = (i == tab);
            tabButtons[i].setTextColor(sel ? AsciiUi.FG_GREEN : AsciiUi.FG_DIM);
            tabButtons[i].setBackground(AsciiUi.box(
                    this,
                    sel ? AsciiUi.BG_ACTIVE : AsciiUi.BG_PANEL,
                    sel ? AsciiUi.FG_GREEN : AsciiUi.BORDER_DIM
            ));
        }

        mainHandler.removeCallbacks(deckPollTick);
        if (tab == TAB_DECK && deckConnected && !legacyServerMode) {
            requestOverviewSnapshot();
            mainHandler.postDelayed(deckPollTick, 2500);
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

    // ------------------------------------------------------------------ Tab 0: [ ◉ STREAM ]

    private View buildStreamTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(AsciiUi.BG_DARK);

        legacyBanner = AsciiUi.monoText(
                this,
                "[!] WORKSTATION DAEMON PRE-2.2 · RESTART s0ma FOR NATIVE STREAM/DECK · [ >_ TERM ] ACTIVE",
                AsciiUi.FG_AMBER, 11f, true);
        legacyBanner.setBackground(AsciiUi.box(this, AsciiUi.BG_AMBER, AsciiUi.FG_AMBER));
        legacyBanner.setPadding(dp(10), dp(7), dp(10), dp(7));
        legacyBanner.setVisibility(View.GONE);
        legacyBanner.setOnClickListener(v -> switchTab(TAB_TERM));
        col.addView(legacyBanner);

        streamScroll = new ScrollView(this);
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
        streamFeed.setPadding(dp(8), dp(8), dp(8), dp(10));
        streamScroll.addView(streamFeed);
        col.addView(streamScroll);

        // Live working spinner strip + [ ■ STOP ]
        activityStrip = new LinearLayout(this);
        activityStrip.setOrientation(LinearLayout.HORIZONTAL);
        activityStrip.setGravity(Gravity.CENTER_VERTICAL);
        activityStrip.setBackground(AsciiUi.box(this, AsciiUi.BG_HEADER, AsciiUi.BORDER_MID));
        activityStrip.setPadding(dp(10), dp(6), dp(8), dp(6));
        activityStrip.setVisibility(View.GONE);

        activityLabel = AsciiUi.monoText(this, "⠋ working…", AsciiUi.FG_TEAL, 12f, true);
        activityLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        activityStrip.addView(activityLabel);

        TextView stopBtn = AsciiUi.asciiButton(
                this, "[ ■ STOP ]", AsciiUi.FG_RED, AsciiUi.BG_WARN, AsciiUi.FG_RED,
                11.5f, 10, 6, this::sendInterrupt);
        activityStrip.addView(stopBtn);
        col.addView(activityStrip);

        // Quick '/' slash chips
        HorizontalScrollView slashScroll = new HorizontalScrollView(this);
        slashScroll.setHorizontalScrollBarEnabled(false);
        slashScroll.setBackgroundColor(AsciiUi.BG_PANEL);
        slashScroll.setPadding(dp(6), dp(5), dp(6), dp(5));

        LinearLayout slashRow = new LinearLayout(this);
        slashRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] cmds = {"/status", "/mode ", "/machine ", "/browser ", "/loop ", "/sleep ", "/compact", "/help"};
        for (String cmd : cmds) {
            final String c = cmd;
            TextView chip = AsciiUi.asciiButton(
                    this, "[ " + c.trim() + " ]", AsciiUi.FG_TEAL, AsciiUi.BG_DARK, AsciiUi.BORDER_DIM,
                    11f, 8, 5, () -> onSlashChipTap(c));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(5);
            chip.setLayoutParams(lp);
            slashRow.addView(chip);
        }
        slashScroll.addView(slashRow);
        col.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));
        col.addView(slashScroll);
        col.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));

        // Native Android touchscreen ASCII composer
        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.BOTTOM);
        composer.setBackgroundColor(AsciiUi.BG_HEADER);
        composer.setPadding(dp(6), dp(6), dp(6), dp(6));

        TextView prompt = AsciiUi.monoText(this, "❯", AsciiUi.FG_GREEN, 16f, true);
        prompt.setPadding(dp(4), 0, dp(6), dp(10));
        composer.addView(prompt);

        composerInput = new EditText(this);
        composerInput.setHint("message s0ma…");
        composerInput.setHintTextColor(AsciiUi.FG_DIM);
        composerInput.setTextColor(AsciiUi.FG_MAIN);
        composerInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        composerInput.setTypeface(Typeface.MONOSPACE);
        composerInput.setBackground(AsciiUi.box(this, AsciiUi.BG_DARK, AsciiUi.BORDER_MID));
        composerInput.setPadding(dp(10), dp(9), dp(10), dp(9));
        composerInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composerInput.setMaxLines(4);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        inLp.rightMargin = dp(6);
        composerInput.setLayoutParams(inLp);
        composer.addView(composerInput);

        sendBtn = AsciiUi.asciiButton(
                this, "[ SEND ]", AsciiUi.FG_GREEN, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN,
                12f, 11, 10, () -> submitComposer(false));
        sendBtn.setOnLongClickListener(v -> {
            if (turnActive) {
                submitComposer(true);
                return true;
            }
            return false;
        });
        composer.addView(sendBtn);

        col.addView(composer);
        return col;
    }

    private void onSlashChipTap(String cmd) {
        String cur = composerInput.getText().toString();
        if (cur.trim().equals(cmd.trim()) && !cmd.endsWith(" ")) {
            submitComposer(false);
            return;
        }
        composerInput.setText(cmd);
        composerInput.setSelection(cmd.length());
        composerInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(composerInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void submitComposer(boolean steerNow) {
        String text = composerInput.getText().toString().trim();
        if (text.isEmpty()) return;
        if (!deckConnected || legacyServerMode) {
            Toast.makeText(this, "Not connected to native stream", Toast.LENGTH_SHORT).show();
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
        Toast.makeText(this, "[ ■ INTERRUPT SENT ]", Toast.LENGTH_SHORT).show();
    }

    private void refreshComposerMode() {
        if (turnActive) {
            sendBtn.setText("[ STEER ]");
            sendBtn.setTextColor(AsciiUi.FG_AMBER);
            sendBtn.setBackground(AsciiUi.box(this, AsciiUi.BG_AMBER, AsciiUi.FG_AMBER));
        } else {
            sendBtn.setText("[ SEND ]");
            sendBtn.setTextColor(AsciiUi.FG_GREEN);
            sendBtn.setBackground(AsciiUi.box(this, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN));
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
            sb.append("  [queued: ").append(queuedCount).append("]");
        }
        activityLabel.setText(sb.toString());
    }

    private void ensureSpinnerRunning() {
        mainHandler.removeCallbacks(spinnerTick);
        if (turnActive || !transientNote.isEmpty()) {
            mainHandler.post(spinnerTick);
        }
    }

    // ------------------------------------------------------------------ Stream Card Model & ASCII Renderer

    private static final class StreamCard {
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

        // Bound Android views for in-place updates
        LinearLayout root;
        TextView thoughtToggle;
        TextView thoughtBody;
        TextView opsToggle;
        TextView opsBody;
        LinearLayout bodyHost;

        StreamCard(int kind) {
            this.kind = kind;
        }
    }

    private void renderEmptyWelcome() {
        streamFeed.removeAllViews();
        streamCards.clear();
        currentAssistantCard = null;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.BORDER_MID));
        box.setPadding(dp(12), dp(12), dp(12), dp(12));

        TextView art = AsciiUi.monoText(
                this,
                "╔══════════════════════════════╗\n"
                        + "║  s0ma // ASCII CYBERDECK     ║\n"
                        + "║  QUIC mTLS + BORINGTUN WG    ║\n"
                        + "╠══════════════════════════════╣\n"
                        + "║  ◉ STREAM · structured feed  ║\n"
                        + "║  ⊞ DECK   · signal patchbay  ║\n"
                        + "║  >_ TERM  · full live PTY    ║\n"
                        + "╚══════════════════════════════╝",
                AsciiUi.FG_GREEN, 12f, true);
        art.setLineSpacing(0f, 1.15f);
        box.addView(art);

        TextView hint = AsciiUi.monoText(
                this,
                "\nMulti-device safe: phone + laptop + workstation share one ordered session bus.",
                AsciiUi.FG_DIM, 11.5f, false);
        box.addView(hint);

        streamFeed.addView(box);
    }

    private StreamCard appendCard(int kind) {
        if (streamCards.isEmpty()) {
            streamFeed.removeAllViews();
        }
        StreamCard card = new StreamCard(kind);
        buildCardViews(card);
        streamCards.add(card);
        streamFeed.addView(card.root);

        while (streamCards.size() > MAX_STREAM_CARDS) {
            StreamCard old = streamCards.remove(0);
            streamFeed.removeView(old.root);
            if (old == currentAssistantCard) {
                currentAssistantCard = null;
            }
        }
        return card;
    }

    private void buildCardViews(StreamCard card) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int borderColor = card.kind == StreamCard.KIND_YOU
                ? AsciiUi.FG_BLUE
                : (card.kind == StreamCard.KIND_S0MA ? AsciiUi.BORDER_MID : AsciiUi.BORDER_DIM);
        int fillColor = card.kind == StreamCard.KIND_YOU ? AsciiUi.BG_HEADER : AsciiUi.BG_PANEL;
        root.setBackground(AsciiUi.box(this, fillColor, borderColor));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        root.setLayoutParams(lp);
        card.root = root;

        // ASCII Card Header bar
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setBackgroundColor(AsciiUi.BG_HEADER);
        hdr.setPadding(dp(10), dp(5), dp(10), dp(5));

        String title;
        int titleColor;
        if (card.kind == StreamCard.KIND_YOU) {
            title = "┌─ YOU";
            titleColor = AsciiUi.FG_BLUE;
        } else if (card.kind == StreamCard.KIND_S0MA) {
            title = "┌─ S0MA";
            titleColor = AsciiUi.FG_GREEN;
        } else {
            title = "┌─ SYS";
            titleColor = AsciiUi.FG_TEAL;
        }
        TextView hdrTv = AsciiUi.monoText(this, title, titleColor, 11.5f, true);
        hdrTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        hdr.addView(hdrTv);

        if (card.kind == StreamCard.KIND_S0MA) {
            TextView copyAll = AsciiUi.asciiButton(
                    this, "[ COPY ]", AsciiUi.FG_DIM, AsciiUi.BG_DARK, AsciiUi.BORDER_DIM,
                    10f, 6, 3, () -> copyToClipboard(card.answer.toString().trim(), "Copied reply"));
            hdr.addView(copyAll);
        }
        root.addView(hdr);
        root.addView(AsciiUi.hRule(this, borderColor));

        // Collapsible thought accordion (S0MA cards only)
        if (card.kind == StreamCard.KIND_S0MA) {
            card.thoughtToggle = AsciiUi.monoText(this, "[▸ THOUGHT]", AsciiUi.FG_DIM, 11.5f, true);
            card.thoughtToggle.setPadding(dp(10), dp(6), dp(10), dp(6));
            card.thoughtToggle.setBackgroundColor(AsciiUi.BG_CODE);
            card.thoughtToggle.setVisibility(View.GONE);
            card.thoughtToggle.setOnClickListener(v -> {
                card.reasoningExpanded = !card.reasoningExpanded;
                updateCardAccordions(card);
            });
            root.addView(card.thoughtToggle);

            card.thoughtBody = AsciiUi.monoText(this, "", AsciiUi.FG_DIM, 12f, false);
            card.thoughtBody.setPadding(dp(12), dp(6), dp(10), dp(8));
            card.thoughtBody.setBackgroundColor(AsciiUi.BG_CODE);
            card.thoughtBody.setLineSpacing(0f, 1.2f);
            card.thoughtBody.setTextIsSelectable(true);
            card.thoughtBody.setVisibility(View.GONE);
            root.addView(card.thoughtBody);

            // Collapsible tool/ops accordion
            card.opsToggle = AsciiUi.monoText(this, "[▸ OPS]", AsciiUi.FG_TEAL, 11.5f, true);
            card.opsToggle.setPadding(dp(10), dp(6), dp(10), dp(6));
            card.opsToggle.setBackgroundColor(AsciiUi.BG_DARK);
            card.opsToggle.setVisibility(View.GONE);
            card.opsToggle.setOnClickListener(v -> {
                card.opsExpanded = !card.opsExpanded;
                updateCardAccordions(card);
            });
            root.addView(card.opsToggle);

            card.opsBody = AsciiUi.monoText(this, "", AsciiUi.FG_DIM, 11.5f, false);
            card.opsBody.setPadding(dp(12), dp(4), dp(10), dp(8));
            card.opsBody.setBackgroundColor(AsciiUi.BG_DARK);
            card.opsBody.setLineSpacing(0f, 1.2f);
            card.opsBody.setTextIsSelectable(true);
            card.opsBody.setVisibility(View.GONE);
            root.addView(card.opsBody);
        }

        card.bodyHost = new LinearLayout(this);
        card.bodyHost.setOrientation(LinearLayout.VERTICAL);
        card.bodyHost.setPadding(dp(10), dp(8), dp(10), dp(9));
        root.addView(card.bodyHost);
    }

    private void updateCardAccordions(StreamCard card) {
        if (card.kind != StreamCard.KIND_S0MA) return;

        String thought = card.reasoning.toString().trim();
        if (thought.isEmpty()) {
            card.thoughtToggle.setVisibility(View.GONE);
            card.thoughtBody.setVisibility(View.GONE);
        } else {
            int estTok = Math.max(1, Math.round(thought.length() / 3.8f));
            String arrow = card.reasoningExpanded ? "▾" : "▸";
            card.thoughtToggle.setText("[" + arrow + " THOUGHT · ~" + estTok + " tok]");
            card.thoughtToggle.setVisibility(View.VISIBLE);
            card.thoughtBody.setText(thought);
            card.thoughtBody.setVisibility(card.reasoningExpanded ? View.VISIBLE : View.GONE);
        }

        if (card.ops.isEmpty()) {
            card.opsToggle.setVisibility(View.GONE);
            card.opsBody.setVisibility(View.GONE);
        } else {
            String arrow = card.opsExpanded ? "▾" : "▸";
            int n = card.ops.size();
            String last = card.ops.get(n - 1);
            if (last.length() > 42) last = last.substring(0, 41) + "…";
            card.opsToggle.setText("[" + arrow + " " + n + (n == 1 ? " OP" : " OPS") + " · " + last + "]");
            card.opsToggle.setTextColor(card.hasProblemOp ? AsciiUi.FG_AMBER : AsciiUi.FG_TEAL);
            card.opsToggle.setVisibility(View.VISIBLE);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < card.ops.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(card.ops.get(i));
            }
            card.opsBody.setText(sb.toString());
            card.opsBody.setVisibility(card.opsExpanded ? View.VISIBLE : View.GONE);
        }
    }

    private void renderCardBody(StreamCard card) {
        updateCardAccordions(card);
        card.bodyHost.removeAllViews();

        String text = card.answer.toString().trim();
        if (text.isEmpty()) {
            card.bodyHost.setVisibility(View.GONE);
            return;
        }
        card.bodyHost.setVisibility(View.VISIBLE);

        // Split fenced code blocks ```lang ... ``` into inset scrollable ASCII code boxes with [ COPY ]
        if (card.kind == StreamCard.KIND_S0MA && text.contains("```")) {
            String[] parts = text.split("```", -1);
            for (int i = 0; i < parts.length; i++) {
                String seg = parts[i];
                if (i % 2 == 0) {
                    String trimmed = seg.trim();
                    if (!trimmed.isEmpty()) {
                        card.bodyHost.addView(makeProseView(trimmed, AsciiUi.FG_MAIN, 14f));
                    }
                } else {
                    String lang = "code";
                    String code = seg;
                    int nl = seg.indexOf('\n');
                    if (nl >= 0) {
                        String first = seg.substring(0, nl).trim();
                        if (!first.isEmpty() && first.length() <= 20 && !first.contains(" ")) {
                            lang = first;
                            code = seg.substring(nl + 1);
                        }
                    }
                    code = code.replaceAll("\\n+$", "");
                    card.bodyHost.addView(makeCodeBlockView(lang, code));
                }
            }
        } else {
            int fg = card.kind == StreamCard.KIND_SYS ? AsciiUi.FG_TEAL : AsciiUi.FG_MAIN;
            float sz = card.kind == StreamCard.KIND_SYS ? 12.5f : 14f;
            card.bodyHost.addView(makeProseView(text, fg, sz));
        }
        card.dirty = false;
    }

    private TextView makeProseView(String text, int color, float sp) {
        TextView tv = AsciiUi.monoText(this, text, color, sp, false);
        tv.setLineSpacing(0f, 1.25f);
        tv.setTextIsSelectable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View makeCodeBlockView(String lang, String code) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.box(this, AsciiUi.BG_CODE, AsciiUi.BORDER_MID));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(6);
        box.setLayoutParams(lp);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setBackgroundColor(AsciiUi.BG_HEADER);
        hdr.setPadding(dp(8), dp(4), dp(6), dp(4));

        TextView lbl = AsciiUi.monoText(this, "┌─ " + lang.toUpperCase(), AsciiUi.FG_TEAL, 10.5f, true);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        hdr.addView(lbl);

        final String copyPayload = code;
        TextView copyBtn = AsciiUi.asciiButton(
                this, "[ COPY ]", AsciiUi.FG_GREEN, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN,
                10f, 6, 3, () -> copyToClipboard(copyPayload, "Copied code block"));
        hdr.addView(copyBtn);
        box.addView(hdr);
        box.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(true);
        TextView codeTv = AsciiUi.monoText(this, code, AsciiUi.FG_MAIN, 12f, false);
        codeTv.setPadding(dp(8), dp(7), dp(8), dp(7));
        codeTv.setLineSpacing(0f, 1.2f);
        codeTv.setTextIsSelectable(true);
        hsv.addView(codeTv);
        box.addView(hsv);
        return box;
    }

    private void scheduleStreamRender() {
        if (streamRenderPending) return;
        streamRenderPending = true;
        mainHandler.postDelayed(() -> {
            streamRenderPending = false;
            for (StreamCard c : streamCards) {
                if (c.dirty) {
                    renderCardBody(c);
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

    private StreamCard ensureAssistantCard() {
        if (currentAssistantCard == null) {
            currentAssistantCard = appendCard(StreamCard.KIND_S0MA);
        }
        return currentAssistantCard;
    }

    private void applyEntry(Object entryObj) {
        if (entryObj == null) return;
        if (entryObj instanceof String) {
            String tag = (String) entryObj;
            if ("Turn".equals(tag)) {
                currentAssistantCard = null;
            } else if ("Pass".equals(tag)) {
                if (currentAssistantCard != null && currentAssistantCard.answer.length() > 0) {
                    currentAssistantCard.answer.append("\n");
                    currentAssistantCard.dirty = true;
                }
            }
            return;
        }
        if (!(entryObj instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) entryObj;

        if (obj.has("Operator")) {
            String text = AsciiUi.stripAnsi(obj.optString("Operator", "")).trim();
            if (!text.isEmpty()) {
                currentAssistantCard = null;
                StreamCard c = appendCard(StreamCard.KIND_YOU);
                c.answer.append(text);
                c.dirty = true;
            }
        } else if (obj.has("Reasoning")) {
            String text = AsciiUi.stripAnsi(obj.optString("Reasoning", ""));
            if (!text.isEmpty()) {
                StreamCard c = ensureAssistantCard();
                c.reasoning.append(text);
                c.dirty = true;
            }
        } else if (obj.has("Answer")) {
            String text = AsciiUi.stripAnsi(obj.optString("Answer", ""));
            if (!text.isEmpty()) {
                StreamCard c = ensureAssistantCard();
                c.answer.append(text);
                c.dirty = true;
            }
        } else if (obj.has("AnswerTail")) {
            String text = AsciiUi.stripAnsi(obj.optString("AnswerTail", ""));
            if (!text.isEmpty()) {
                StreamCard c = ensureAssistantCard();
                c.answer.append(text);
                c.dirty = true;
            }
        } else if (obj.has("Status")) {
            String text = AsciiUi.stripAnsi(obj.optString("Status", "")).trim();
            if (!text.isEmpty()) {
                StreamCard c = ensureAssistantCard();
                c.ops.add("[*] " + text);
                c.dirty = true;
            }
        } else if (obj.has("Note")) {
            String text = AsciiUi.stripAnsi(obj.optString("Note", "")).trim();
            if (!text.isEmpty()) {
                StreamCard c = ensureAssistantCard();
                c.ops.add("· " + text);
                c.dirty = true;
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
                        // Approvals already have the dedicated pinned banner; log compactly in ops.
                        StreamCard c = ensureAssistantCard();
                        c.ops.add("[!] " + display.split("\\n")[0]);
                        c.dirty = true;
                    } else if ("Problem".equals(mark)) {
                        StreamCard c = ensureAssistantCard();
                        c.ops.add("[-] " + display);
                        c.hasProblemOp = true;
                        c.dirty = true;
                    } else {
                        StreamCard c = ensureAssistantCard();
                        c.ops.add(("Done".equals(mark) ? "[+] " : "[*] ") + display);
                        c.dirty = true;
                    }
                }
            }
        } else if (obj.has("Line")) {
            String text = AsciiUi.stripAnsi(obj.optString("Line", "")).trim();
            if (!text.isEmpty()) {
                // Skip startup cowsay/banner noise on mobile stream
                if (text.contains("Hack the planet!") || text.contains("░▒▓██")) return;
                StreamCard c = appendCard(StreamCard.KIND_SYS);
                c.answer.append(text);
                c.dirty = true;
            }
        } else if (obj.has("Raw")) {
            JSONObject r = obj.optJSONObject("Raw");
            if (r != null) {
                String text = AsciiUi.stripAnsi(r.optString("text", "")).trim();
                boolean op = r.optBoolean("operator", false);
                if (!text.isEmpty() && !text.contains("Hack the planet!") && !text.contains("░▒▓██")) {
                    StreamCard c = appendCard(op ? StreamCard.KIND_YOU : StreamCard.KIND_SYS);
                    c.answer.append(text);
                    c.dirty = true;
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

    // ------------------------------------------------------------------ Pinned Live Approval Banner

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
        box.setBackground(AsciiUi.boxThick(this, AsciiUi.BG_WARN, AsciiUi.FG_AMBER));
        box.setPadding(dp(10), dp(8), dp(10), dp(9));

        String hdrText = "╔═[!] APPROVAL #" + reqId + " · " + who.toUpperCase()
                + (more > 0 ? " (+" + more + ")" : "") + " ═╗";
        box.addView(AsciiUi.monoText(this, hdrText, AsciiUi.FG_AMBER, 12f, true));

        String summary = !head.isEmpty() ? head : what;
        if (!summary.isEmpty()) {
            TextView sumTv = AsciiUi.monoText(this, summary, AsciiUi.FG_MAIN, 13f, true);
            sumTv.setPadding(0, dp(4), 0, dp(2));
            box.addView(sumTv);
        }

        if (!warning.trim().isEmpty()) {
            TextView warnTv = AsciiUi.monoText(this, "[!!!] " + warning.trim(), AsciiUi.FG_RED, 11.5f, true);
            warnTv.setPadding(0, dp(3), 0, dp(3));
            box.addView(warnTv);
        }

        if (!why.trim().isEmpty()) {
            TextView whyTv = AsciiUi.monoText(this, "WHY: " + why.trim(), AsciiUi.FG_DIM, 11.5f, false);
            whyTv.setPadding(0, dp(2), 0, dp(4));
            box.addView(whyTv);
        }

        if (!detail.trim().isEmpty() && !detail.trim().equals(summary.trim())) {
            String shown = detail.trim();
            if (shown.length() > 420) shown = shown.substring(0, 420) + "\n…";
            TextView cmdTv = AsciiUi.monoText(this, shown, AsciiUi.FG_TEAL, 11.5f, false);
            cmdTv.setBackground(AsciiUi.box(this, AsciiUi.BG_CODE, AsciiUi.BORDER_MID));
            cmdTv.setPadding(dp(8), dp(6), dp(8), dp(6));
            cmdTv.setMaxLines(7);
            cmdTv.setTextIsSelectable(true);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = dp(8);
            cmdTv.setLayoutParams(cLp);
            box.addView(cmdTv);
        }

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView denyBtn = AsciiUi.asciiButton(
                this, "[ × DENY ]", AsciiUi.FG_RED, AsciiUi.BG_DARK, AsciiUi.FG_RED,
                12.5f, 10, 10, () -> sendApprovalAnswer(reqId, false));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        dLp.rightMargin = dp(8);
        denyBtn.setLayoutParams(dLp);
        btnRow.addView(denyBtn);

        TextView approveBtn = AsciiUi.asciiButton(
                this, "[ ✓ APPROVE ]", AsciiUi.FG_GREEN, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN,
                12.5f, 10, 10, () -> sendApprovalAnswer(reqId, true));
        approveBtn.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f));
        btnRow.addView(approveBtn);

        box.addView(btnRow);
        approvalBannerHost.addView(box);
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

    // ------------------------------------------------------------------ Tab 1: [ ⊞ DECK ]

    private View buildDeckTab() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_DARK);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), dp(10), dp(10), dp(16));

        // Live ASCII Eurorack Signal Patchbay faceplate
        patchbayAsciiView = AsciiUi.monoText(
                this,
                AsciiUi.buildPatchbayAscii("vm", "", false, false, 0, 0, "off", false),
                AsciiUi.FG_GREEN, 12.5f, true);
        patchbayAsciiView.setGravity(Gravity.CENTER_HORIZONTAL);
        patchbayAsciiView.setLineSpacing(0f, 1.2f);
        patchbayAsciiView.setBackground(AsciiUi.box(this, AsciiUi.BG_CODE, AsciiUi.BORDER_MID));
        patchbayAsciiView.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.bottomMargin = dp(8);
        patchbayAsciiView.setLayoutParams(pbLp);
        col.addView(patchbayAsciiView);

        // Last command reply bar
        deckReplyBanner = AsciiUi.monoText(this, "", AsciiUi.FG_TEAL, 11.5f, true);
        deckReplyBanner.setBackground(AsciiUi.box(this, AsciiUi.BG_HEADER, AsciiUi.BORDER_MID));
        deckReplyBanner.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        repLp.bottomMargin = dp(8);
        deckReplyBanner.setLayoutParams(repLp);
        deckReplyBanner.setVisibility(View.GONE);
        col.addView(deckReplyBanner);

        // Controls panel
        LinearLayout ctrlBox = new LinearLayout(this);
        ctrlBox.setOrientation(LinearLayout.VERTICAL);
        ctrlBox.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.BORDER_MID));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.bottomMargin = dp(10);
        ctrlBox.setLayoutParams(cbLp);

        TextView ctrlHdr = AsciiUi.monoText(this, "┌─ PATCHBAY CONTROLS", AsciiUi.FG_TEAL, 11.5f, true);
        ctrlHdr.setBackgroundColor(AsciiUi.BG_HEADER);
        ctrlHdr.setPadding(dp(10), dp(6), dp(10), dp(6));
        ctrlBox.addView(ctrlHdr);
        ctrlBox.addView(AsciiUi.hRule(this, AsciiUi.BORDER_MID));

        addDeckRow(ctrlBox, "reasoning", "REASONING", this::cycleReasoning);
        addDeckRow(ctrlBox, "subagents", "SUBAGENTS", this::cycleWorkerReasoning);
        addDeckRow(ctrlBox, "machine",   "MACHINE  ", this::cycleMachineTarget);
        addDeckRow(ctrlBox, "browser",   "BROWSER  ", this::cycleBrowserAccess);
        addDeckRow(ctrlBox, "approval",  "APPROVAL ", () -> sendOverviewCommand("/approval " + (ovApproval ? "off" : "on")));
        addDeckRow(ctrlBox, "loop",      "LOOP     ", () -> sendOverviewCommand("/loop " + (ovLooping ? "off" : "on")));
        addDeckRow(ctrlBox, "vm",        "VM ACCESS", () -> sendOverviewCommand("/vm " + (ovVmAccess ? "off" : "on")));
        addDeckRow(ctrlBox, "voice",     "VOICE    ", () -> sendOverviewCommand("/voice " + (ovVoiceOn ? "off" : "on")));
        col.addView(ctrlBox);

        // Telemetry panel
        LinearLayout telBox = new LinearLayout(this);
        telBox.setOrientation(LinearLayout.VERTICAL);
        telBox.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(10);
        telBox.setLayoutParams(tbLp);

        TextView telHdr = AsciiUi.monoText(this, "┌─ AGENT TELEMETRY", AsciiUi.FG_TEAL, 11.5f, true);
        telHdr.setBackgroundColor(AsciiUi.BG_HEADER);
        telHdr.setPadding(dp(10), dp(6), dp(10), dp(6));
        telBox.addView(telHdr);
        telBox.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));

        deckTelemetryView = AsciiUi.monoText(this, "waiting for overview snapshot…", AsciiUi.FG_DIM, 11.5f, false);
        deckTelemetryView.setPadding(dp(10), dp(8), dp(10), dp(9));
        deckTelemetryView.setLineSpacing(0f, 1.25f);
        deckTelemetryView.setTextIsSelectable(true);
        telBox.addView(deckTelemetryView);
        col.addView(telBox);

        // Deck quick actions row
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView refBtn = AsciiUi.asciiButton(
                this, "[ ↻ SYNC ]", AsciiUi.FG_GREEN, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN,
                11.5f, 8, 9, this::requestOverviewSnapshot);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(6);
        refBtn.setLayoutParams(lp1);
        actRow.addView(refBtn);

        TextView compactBtn = AsciiUi.asciiButton(
                this, "[ /COMPACT ]", AsciiUi.FG_TEAL, AsciiUi.BG_PANEL, AsciiUi.BORDER_MID,
                11.5f, 8, 9, () -> sendOverviewCommand("/compact"));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.rightMargin = dp(6);
        compactBtn.setLayoutParams(lp2);
        actRow.addView(compactBtn);

        TextView sleepBtn = AsciiUi.asciiButton(
                this, "[ /SLEEP ]", AsciiUi.FG_AMBER, AsciiUi.BG_AMBER, AsciiUi.FG_AMBER,
                11.5f, 8, 9, () -> sendOverviewCommand("/sleep"));
        sleepBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actRow.addView(sleepBtn);
        col.addView(actRow);

        scroll.addView(col);
        return scroll;
    }

    private void addDeckRow(LinearLayout parent, String key, String label, Runnable onTap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView lbl = AsciiUi.monoText(this, label, AsciiUi.FG_MAIN, 12.5f, true);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        row.addView(lbl);

        TextView valBtn = AsciiUi.asciiButton(
                this, "[ --- ]", AsciiUi.FG_DIM, AsciiUi.BG_DARK, AsciiUi.BORDER_DIM,
                12f, 12, 8, onTap);
        valBtn.setMinWidth(dp(120));
        deckToggleBtns.put(key, valBtn);
        row.addView(valBtn);

        parent.addView(row);
        parent.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));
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

    private void requestOverviewSnapshot() {
        if (!deckConnected || legacyServerMode) return;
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
        if (!deckConnected || legacyServerMode) {
            Toast.makeText(this, "Connect to workstation first", Toast.LENGTH_SHORT).show();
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
            deckReplyBanner.setText("[*] queued: " + cmd);
            deckReplyBanner.setTextColor(AsciiUi.FG_TEAL);
            deckReplyBanner.setVisibility(View.VISIBLE);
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

        ovCtxUsed = 0;
        ovCtxWindow = 0;
        JSONObject ctxObj = snap.optJSONObject("context");
        if (ctxObj != null && ctxObj.has("Ok")) {
            JSONArray pair = ctxObj.optJSONArray("Ok");
            if (pair != null && pair.length() >= 2) {
                ovCtxUsed = pair.optLong(0, 0);
                ovCtxWindow = pair.optLong(1, 0);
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
                    deckReplyBanner.setText((prob ? "[×] " : "[✓] ") + text);
                    deckReplyBanner.setTextColor(prob ? AsciiUi.FG_RED : AsciiUi.FG_GREEN);
                    deckReplyBanner.setVisibility(View.VISIBLE);
                }
            }
        }

        refreshDeckUi(snap);
    }

    private void refreshDeckUi(JSONObject snap) {
        patchbayAsciiView.setText(AsciiUi.buildPatchbayAscii(
                ovMachineTarget, ovMachineClient, ovMachineClientExec,
                ovBusy || turnActive, ovCtxUsed, ovCtxWindow, ovBrowserAccess, ovApproval));

        setToggleBtn("reasoning", ovReasoning.replace("forced ", "").toUpperCase() + " ▸", AsciiUi.FG_GREEN, true);
        setToggleBtn("subagents", ovWorkerReasoning.toUpperCase() + " ▸", AsciiUi.FG_TEAL, true);
        String machLbl = ovMachineTarget.toUpperCase()
                + ("client".equalsIgnoreCase(ovMachineTarget) && !ovMachineClient.isEmpty() ? "*" : "") + " ▸";
        setToggleBtn("machine", machLbl, "host".equalsIgnoreCase(ovMachineTarget) ? AsciiUi.FG_AMBER : AsciiUi.FG_GREEN, true);

        int brColor = "full".equalsIgnoreCase(ovBrowserAccess) ? AsciiUi.FG_GREEN
                : ("read".equalsIgnoreCase(ovBrowserAccess) ? AsciiUi.FG_TEAL : AsciiUi.FG_DIM);
        setToggleBtn("browser", ovBrowserAccess.toUpperCase() + " ▸", brColor, !"off".equalsIgnoreCase(ovBrowserAccess));

        setToggleBtn("approval", ovApproval ? "● ON" : "○ OFF", ovApproval ? AsciiUi.FG_AMBER : AsciiUi.FG_DIM, ovApproval);
        setToggleBtn("loop", ovLooping ? "● ON" : "○ OFF", ovLooping ? AsciiUi.FG_GREEN : AsciiUi.FG_DIM, ovLooping);
        setToggleBtn("vm", ovVmAccess ? "● ON" : "○ OFF", ovVmAccess ? AsciiUi.FG_GREEN : AsciiUi.FG_RED, ovVmAccess);
        setToggleBtn("voice", ovVoiceOn ? "● ON" : "○ OFF", ovVoiceOn ? AsciiUi.FG_TEAL : AsciiUi.FG_DIM, ovVoiceOn);

        if (snap != null) {
            StringBuilder tel = new StringBuilder();
            String goal = snap.optString("goal", "none");
            String sleep = snap.optString("sleep", "off");
            String mor = snap.optString("mor_line", "");
            String jobs = snap.optString("jobs", "");
            JSONObject model = snap.optJSONObject("model");
            String modelName = model != null ? model.optString("model", "") : "";
            JSONArray mcp = snap.optJSONArray("mcp");
            int mcpCount = mcp != null ? mcp.length() : 0;

            tel.append("GOAL  : ").append(goal.isEmpty() ? "none" : goal).append('\n');
            tel.append("SLEEP : ").append(sleep.isEmpty() ? "off" : sleep).append('\n');
            if (!mor.isEmpty()) tel.append("MoR   : ").append(mor).append('\n');
            if (!modelName.isEmpty()) tel.append("MODEL : ").append(modelName).append('\n');
            if (!jobs.isEmpty()) tel.append("JOBS  : ").append(jobs).append('\n');
            tel.append("MCP   : ").append(mcpCount).append(mcpCount == 1 ? " server" : " servers");
            if (mcp != null && mcpCount > 0) {
                tel.append(" (");
                for (int i = 0; i < mcpCount; i++) {
                    if (i > 0) tel.append(", ");
                    JSONObject s = mcp.optJSONObject(i);
                    if (s != null) tel.append(s.optString("name", "?"));
                }
                tel.append(")");
            }
            deckTelemetryView.setText(tel.toString());
        }
    }

    private void setToggleBtn(String key, String label, int color, boolean active) {
        TextView btn = deckToggleBtns.get(key);
        if (btn == null) return;
        btn.setText("[ " + label + " ]");
        btn.setTextColor(color);
        btn.setBackground(AsciiUi.box(
                this,
                active ? (color == AsciiUi.FG_AMBER ? AsciiUi.BG_AMBER : AsciiUi.BG_ACTIVE) : AsciiUi.BG_DARK,
                active ? color : AsciiUi.BORDER_DIM
        ));
    }

    // ------------------------------------------------------------------ Tab 2: [ >_ TERM ] (On-Demand PTY)

    @SuppressLint("SetJavaScriptEnabled")
    private View buildTermTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(AsciiUi.BG_DARK);

        webView = new WebView(this);
        webView.setBackgroundColor(AsciiUi.BG_DARK);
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

        col.addView(AsciiUi.hRule(this, AsciiUi.BORDER_DIM));

        // Square ASCII terminal key bar
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_HEADER);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setPadding(dp(5), dp(5), dp(5), dp(5));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        row.addView(makeKeyBtn("ESC", () -> sendRawBytes(new byte[]{0x1b})));
        row.addView(makeKeyBtn("TAB", () -> sendRawBytes(new byte[]{'\t'})));
        ctrlBtn = makeKeyBtn("CTRL", this::toggleCtrl);
        row.addView(ctrlBtn);
        altBtn = makeKeyBtn("ALT", this::toggleAlt);
        row.addView(altBtn);
        row.addView(makeKeyBtn("^C", () -> sendRawBytes(new byte[]{0x03})));
        row.addView(makeKeyBtn("↑", () -> sendAscii("\u001b[A")));
        row.addView(makeKeyBtn("↓", () -> sendAscii("\u001b[B")));
        row.addView(makeKeyBtn("←", () -> sendAscii("\u001b[D")));
        row.addView(makeKeyBtn("→", () -> sendAscii("\u001b[C")));
        row.addView(makeKeyBtn("ALT+O", () -> sendRawBytes(new byte[]{0x1b, 'o'})));
        row.addView(makeKeyBtn("ALT+W", () -> sendRawBytes(new byte[]{0x1b, 'w'})));
        row.addView(makeKeyBtn("ALT+1", () -> sendRawBytes(new byte[]{0x1b, '1'})));
        row.addView(makeKeyBtn("A-", () -> adjustFontSize(-1)));
        row.addView(makeKeyBtn("A+", () -> adjustFontSize(1)));
        scroll.addView(row);
        col.addView(scroll);

        return col;
    }

    private TextView makeKeyBtn(String label, Runnable action) {
        TextView tv = AsciiUi.asciiButton(
                this, "[" + label + "]", AsciiUi.FG_MAIN, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM,
                11.5f, 8, 7, () -> {
                    action.run();
                    focusTerminal();
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void ensureTermStreamOpen() {
        if (termOpened || !deckConnected || legacyServerMode) return;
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
            ctrlBtn.setBackground(AsciiUi.box(this,
                    stickyCtrl ? AsciiUi.BG_ACTIVE : AsciiUi.BG_PANEL,
                    stickyCtrl ? AsciiUi.FG_GREEN : AsciiUi.BORDER_DIM));
            ctrlBtn.setTextColor(stickyCtrl ? AsciiUi.FG_GREEN : AsciiUi.FG_MAIN);
            altBtn.setBackground(AsciiUi.box(this,
                    stickyAlt ? AsciiUi.BG_ACTIVE : AsciiUi.BG_PANEL,
                    stickyAlt ? AsciiUi.FG_GREEN : AsciiUi.BORDER_DIM));
            altBtn.setTextColor(stickyAlt ? AsciiUi.FG_GREEN : AsciiUi.FG_MAIN);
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
            Toast.makeText(this, "[✓] " + toast, Toast.LENGTH_SHORT).show();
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

        deckConnected = false;
        legacyServerMode = false;
        termOpened = false;
        legacyBanner.setVisibility(View.GONE);
        pendingReqKind.clear();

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
                streamCards.clear();
                currentAssistantCard = null;

                JSONObject disp = snap.optJSONObject("display");
                if (disp != null) {
                    JSONArray entries = disp.optJSONArray("entries");
                    if (entries != null) {
                        // Only replay recent tail if snapshot has thousands of entries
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
                if (!snap.isNull("machine_target")) {
                    ovMachineTarget = snap.optString("machine_target", "vm").toLowerCase();
                }
                JSONObject mc = snap.optJSONObject("machine_client");
                if (mc != null) {
                    ovMachineClient = mc.optString("host", "");
                    ovMachineClientExec = mc.optBoolean("exec_capable", false);
                }

                if (streamCards.isEmpty()) {
                    renderEmptyWelcome();
                } else {
                    autoScrollPinned = true;
                    scheduleStreamRender();
                }
                // Kick off an overview snapshot so Deck & Patchbay are warm immediately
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
                            currentAssistantCard = null;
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
                    refreshDeckUi(null);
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
                        } else if ("approve".equals(kind) || "deny".equals(kind)) {
                            Toast.makeText(this, "[✓] " + okText, Toast.LENGTH_SHORT).show();
                        }
                    } else if (acted.has("Err")) {
                        String err = acted.optString("Err", "error");
                        Toast.makeText(this, "[×] " + err, Toast.LENGTH_SHORT).show();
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
            switch (state) {
                case "connected":
                    deckConnected = true;
                    legacyServerMode = false;
                    legacyBanner.setVisibility(View.GONE);
                    statusBadge.setText("[ ● " + detail + " ]");
                    statusBadge.setTextColor(detail.contains("WG") ? AsciiUi.FG_GREEN : AsciiUi.FG_TEAL);
                    statusBadge.setBackground(AsciiUi.box(this, AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN));
                    if (activeTab == TAB_TERM) {
                        ensureTermStreamOpen();
                    } else if (activeTab == TAB_DECK) {
                        requestOverviewSnapshot();
                        mainHandler.removeCallbacks(deckPollTick);
                        mainHandler.postDelayed(deckPollTick, 2500);
                    }
                    break;
                case "legacy_connected":
                    deckConnected = true;
                    legacyServerMode = true;
                    termOpened = true;
                    legacyBanner.setVisibility(View.VISIBLE);
                    statusBadge.setText("[ ● " + detail + "·PTY ]");
                    statusBadge.setTextColor(AsciiUi.FG_AMBER);
                    statusBadge.setBackground(AsciiUi.box(this, AsciiUi.BG_AMBER, AsciiUi.FG_AMBER));
                    switchTab(TAB_TERM);
                    break;
                case "connecting":
                    deckConnected = false;
                    statusBadge.setText("[ ◐ " + detail + " ]");
                    statusBadge.setTextColor(AsciiUi.FG_TEAL);
                    statusBadge.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.FG_TEAL));
                    break;
                case "error":
                    deckConnected = false;
                    termOpened = false;
                    statusBadge.setText("[ × ERR ]");
                    statusBadge.setTextColor(AsciiUi.FG_RED);
                    statusBadge.setBackground(AsciiUi.box(this, AsciiUi.BG_WARN, AsciiUi.FG_RED));
                    Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
                    break;
                default:
                    deckConnected = false;
                    termOpened = false;
                    turnActive = false;
                    refreshComposerMode();
                    refreshActivityStrip();
                    statusBadge.setText("[ ○ " + detail + " ]");
                    statusBadge.setTextColor(AsciiUi.FG_DIM);
                    statusBadge.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.BORDER_DIM));
                    break;
            }
        });
    }

    @Override
    public void onClipboardCopy(String text) {
        mainHandler.post(() -> copyToClipboard(text, "Copied from s0ma"));
    }

    // ------------------------------------------------------------------ WebView JS Bridge ([ >_ TERM ])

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
                if (activeTab == TAB_TERM && deckConnected && !legacyServerMode) {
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

    // ------------------------------------------------------------------ Square ASCII Settings Dialog

    private void showSettingsDialog() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AsciiUi.BG_DARK);
        scroll.setFitsSystemWindows(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(14), dp(14), dp(22));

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
            box.setPadding(dp(14) + leftI, dp(14) + topI, dp(14) + rightI, dp(22) + botI);
            return insets;
        });

        TextView title = AsciiUi.monoText(this, "╔═[⚙]═ QUIC + WIREGUARD CONFIG ═╗", AsciiUi.FG_GREEN, 14f, true);
        box.addView(title);
        TextView sub = AsciiUi.monoText(this, "  mTLS Ed25519 · BoringTun · Multi-Device Native Bus", AsciiUi.FG_DIM, 11f, false);
        sub.setPadding(0, dp(3), 0, dp(12));
        box.addView(sub);

        // 1. Phone Identity
        LinearLayout idCard = makeSettingsBox("┌─ 1. PHONE IDENTITY (AUTHORIZE OVER SSH)");
        TextView fpView = AsciiUi.monoText(this, clientFingerprint, AsciiUi.FG_TEAL, 11f, false);
        fpView.setTextIsSelectable(true);
        fpView.setPadding(0, dp(4), 0, dp(6));
        idCard.addView(fpView);

        Button copyBoot = AsciiUi.asciiDialogButton(this, "COPY BOOTSTRAP COMMAND", AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN);
        copyBoot.setOnClickListener(v -> {
            String dev = (Build.MODEL != null && !Build.MODEL.trim().isEmpty())
                    ? Build.MODEL.trim().replaceAll("[^A-Za-z0-9._-]", "-")
                    : "android";
            String cmd = "~/s0ma/target/release/s0ma --quic-bootstrap " + clientFingerprint + " " + dev;
            copyToClipboard(cmd, "Copied! Run via SSH & paste JSON reply below");
        });
        idCard.addView(copyBoot);
        box.addView(idCard);

        // 2. Workstation Endpoint
        LinearLayout srvCard = makeSettingsBox("┌─ 2. WORKSTATION QUIC ENDPOINT");
        EditText hostEdit = makeSettingsEdit("Workstation LAN IP or hostname", prefs.getString(KEY_HOST, ""), false);
        srvCard.addView(hostEdit);

        EditText portEdit = makeSettingsEdit("QUIC UDP Port (42420)", String.valueOf(prefs.getInt(KEY_PORT, 42420)), false);
        portEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        srvCard.addView(portEdit);

        EditText pinEdit = makeSettingsEdit(
                "Server pin (sha256:...) or --quic-bootstrap JSON",
                prefs.getString(KEY_SERVER_PIN, ""), true);
        pinEdit.setMinLines(2);
        srvCard.addView(pinEdit);

        TextView pinStatus = AsciiUi.monoText(this, "", AsciiUi.FG_DIM, 11f, false);
        pinStatus.setPadding(0, dp(4), 0, 0);
        srvCard.addView(pinStatus);

        Runnable updatePinStatus = () -> {
            String raw = pinEdit.getText().toString().trim();
            if (raw.isEmpty()) {
                pinStatus.setText("Run copied command via SSH and paste JSON reply here.");
                pinStatus.setTextColor(AsciiUi.FG_DIM);
                return;
            }
            String res = NativeBridge.nativeParseServerPin(raw);
            if (res.startsWith("OK:")) {
                String[] parts = res.substring(3).split("\\|", -1);
                String fp = parts[0];
                pinStatus.setText("[✓] VALID PIN: " + fp.substring(0, Math.min(24, fp.length())) + "…");
                pinStatus.setTextColor(AsciiUi.FG_GREEN);
                if (parts.length > 1 && !parts[1].isEmpty()) {
                    portEdit.setText(parts[1]);
                }
            } else {
                pinStatus.setText("[×] " + res.replaceFirst("^ERR:", ""));
                pinStatus.setTextColor(AsciiUi.FG_RED);
            }
        };
        updatePinStatus.run();
        pinEdit.addTextChangedListener(new SimpleTextWatcher(updatePinStatus));
        box.addView(srvCard);

        // 3. Embedded WireGuard
        LinearLayout wgCard = makeSettingsBox("┌─ 3. EMBEDDED WIREGUARD SPLIT TUNNEL");
        RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        int savedMode = prefs.getInt(KEY_WG_MODE, 0);
        String[] modeLabels = {
                "AUTO (Direct on LAN, WireGuard off-LAN)",
                "FORCE EMBEDDED WIREGUARD",
                "DIRECT LAN ONLY"
        };
        for (int idx = 0; idx < modeLabels.length; idx++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + idx);
            rb.setText(modeLabels[idx]);
            rb.setTextColor(AsciiUi.FG_MAIN);
            rb.setTypeface(Typeface.MONOSPACE);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            if (idx == savedMode) rb.setChecked(true);
            modeGroup.addView(rb);
        }
        wgCard.addView(modeGroup);

        Button importWgBtn = AsciiUi.asciiDialogButton(this, "IMPORT WIREGUARD.CONF", AsciiUi.BG_DARK, AsciiUi.FG_TEAL);
        importWgBtn.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_PICK_WG_CONF);
        });
        wgCard.addView(importWgBtn);

        EditText wgEdit = makeSettingsEdit(
                "Or paste WireGuard .conf ([Interface] + [Peer])",
                prefs.getString(KEY_WG_CONF, ""), true);
        wgEdit.setMinLines(4);
        wgEdit.setMaxLines(9);
        wgCard.addView(wgEdit);

        TextView wgStatus = AsciiUi.monoText(this, "", AsciiUi.FG_DIM, 11f, false);
        wgStatus.setPadding(0, dp(4), 0, 0);
        wgCard.addView(wgStatus);

        activeWgEdit = wgEdit;
        activeWgStatus = wgStatus;
        Runnable updateWgStatus = () -> refreshWgStatus(wgEdit.getText().toString(), wgStatus);
        updateWgStatus.run();
        wgEdit.addTextChangedListener(new SimpleTextWatcher(updateWgStatus));
        box.addView(wgCard);

        // Save / Close row
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(8), 0, 0);

        Button cancelBtn = AsciiUi.asciiDialogButton(this, "CLOSE", AsciiUi.BG_PANEL, AsciiUi.FG_DIM);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancelBtn.setLayoutParams(cLp);
        cancelBtn.setOnClickListener(v -> dlg.dismiss());
        actions.addView(cancelBtn);

        Button saveBtn = AsciiUi.asciiDialogButton(this, "SAVE & CONNECT", AsciiUi.BG_ACTIVE, AsciiUi.FG_GREEN);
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
            dw.setStatusBarColor(AsciiUi.BG_DARK);
            dw.setNavigationBarColor(AsciiUi.BG_DARK);
            dw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dlg.show();
        scroll.requestApplyInsets();
    }

    private LinearLayout makeSettingsBox(String header) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AsciiUi.box(this, AsciiUi.BG_PANEL, AsciiUi.BORDER_MID));
        card.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        TextView lbl = AsciiUi.monoText(this, header, AsciiUi.FG_GREEN, 11.5f, true);
        lbl.setPadding(0, 0, 0, dp(4));
        card.addView(lbl);
        return card;
    }

    private EditText makeSettingsEdit(String hint, String value, boolean multiline) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(AsciiUi.FG_DIM);
        et.setText(value);
        et.setTextColor(AsciiUi.FG_MAIN);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        et.setTypeface(Typeface.MONOSPACE);
        et.setBackground(AsciiUi.box(this, AsciiUi.BG_DARK, AsciiUi.BORDER_DIM));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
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
            statusView.setText("No WireGuard config (direct LAN QUIC only)");
            statusView.setTextColor(AsciiUi.FG_DIM);
        } else if (res.startsWith("OK:")) {
            statusView.setText("[✓] " + res.substring(3).trim());
            statusView.setTextColor(AsciiUi.FG_GREEN);
        } else {
            statusView.setText("[×] " + res.replaceFirst("^ERR:", ""));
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
                Toast.makeText(this, "[✓] Imported WireGuard config", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "[×] Failed to read file: " + e.getMessage(), Toast.LENGTH_LONG).show();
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
