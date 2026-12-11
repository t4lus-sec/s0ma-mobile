package com.s0ma.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity implements NativeBridge.SessionCallback {

    private static final String PREFS_NAME = "s0ma_mobile_prefs";
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_SERVER_PIN = "server_pin";
    private static final String KEY_WG_CONF = "wg_conf";
    private static final String KEY_WG_MODE = "wg_mode";
    private static final String KEY_FONT_SIZE = "font_size";
    private static final int REQ_PICK_WG_CONF = 4201;

    private static final int BG_DARK = Color.parseColor("#080D14");
    private static final int BG_BAR = Color.parseColor("#0D1520");
    private static final int BG_CARD = Color.parseColor("#111B29");
    private static final int BG_PILL = Color.parseColor("#162333");
    private static final int BG_PILL_ACTIVE = Color.parseColor("#1B4D3E");
    private static final int BORDER_SUBTLE = Color.parseColor("#1E3245");
    private static final int FG_MAIN = Color.parseColor("#D8E6E3");
    private static final int FG_DIM = Color.parseColor("#7F95A0");
    private static final int ACCENT_GREEN = Color.parseColor("#33FF33");
    private static final int ACCENT_TEAL = Color.parseColor("#40E0D0");
    private static final int ACCENT_RED = Color.parseColor("#FF5C5C");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private String clientFingerprint = "";

    private WebView webView;
    private TextView statusBadge;
    private TextView ctrlBtn;
    private TextView altBtn;

    private volatile boolean webReady = false;
    private volatile int termCols = 80;
    private volatile int termRows = 32;
    private volatile int termXPixel = 0;
    private volatile int termYPixel = 0;

    private boolean stickyCtrl = false;
    private boolean stickyAlt = false;
    private int fontSize = 12;

    // Reference to live Settings dialog WireGuard EditText for file picker import.
    private EditText activeWgEdit = null;
    private TextView activeWgStatus = null;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window win = getWindow();
        win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        win.setStatusBarColor(BG_BAR);
        win.setNavigationBarColor(BG_BAR);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        fontSize = prefs.getInt(KEY_FONT_SIZE, 12);

        clientFingerprint = NativeBridge.nativeInit(getFilesDir().getAbsolutePath());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG_DARK);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        View topBar = buildTopBar();
        root.addView(topBar);

        webView = new WebView(this);
        webView.setBackgroundColor(BG_DARK);
        LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f
        );
        webView.setLayoutParams(webLp);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(false);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        webView.addJavascriptInterface(new JsTermBridge(), "AndroidTerm");
        webView.loadUrl("file:///android_asset/terminal.html");
        root.addView(webView);

        View shortcutBar = buildShortcutBar();
        root.addView(shortcutBar);

        // Android 15 (API 35) enforces edge-to-edge: pad topBar below status bar/cutout
        // and shortcutBar above gesture nav bar & soft keyboard (IME), then refit xterm.js.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset;
            int bottomInset;
            int leftInset;
            int rightInset;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime()
                );
                topInset = bars.top;
                bottomInset = bars.bottom;
                leftInset = bars.left;
                rightInset = bars.right;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
                leftInset = insets.getSystemWindowInsetLeft();
                rightInset = insets.getSystemWindowInsetRight();
            }
            topBar.setPadding(dp(8) + leftInset, dp(8) + topInset, dp(8) + rightInset, dp(8));
            shortcutBar.setPadding(dp(6) + leftInset, dp(6), dp(6) + rightInset, dp(8) + bottomInset);
            if (webReady && webView != null) {
                mainHandler.post(() -> webView.evaluateJavascript("window.s0maFit()", null));
            }
            return insets;
        });

        setContentView(root);
        root.post(root::requestApplyInsets);
    }

    @Override
    protected void onDestroy() {
        NativeBridge.nativeDisconnect();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable pillBg(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(6));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(BG_BAR);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));

        statusBadge = new TextView(this);
        statusBadge.setText("○ Offline");
        statusBadge.setTextColor(FG_DIM);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusBadge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        statusBadge.setPadding(dp(10), dp(6), dp(10), dp(6));
        statusBadge.setBackground(pillBg(BG_PILL, BORDER_SUBTLE));
        statusBadge.setOnClickListener(v -> showSettingsDialog());
        bar.addView(statusBadge);

        HorizontalScrollView quickScroll = new HorizontalScrollView(this);
        quickScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        scrollLp.leftMargin = dp(6);
        scrollLp.rightMargin = dp(4);
        quickScroll.setLayoutParams(scrollLp);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.addView(makeChip("s0ma", () -> sendRawBytes(new byte[]{0x1b})));
        chips.addView(makeChip("Alt+O", () -> sendRawBytes(new byte[]{0x1b, 'o'})));
        chips.addView(makeChip("Alt+W", () -> sendRawBytes(new byte[]{0x1b, 'w'})));
        chips.addView(makeChip("Sh1", () -> sendRawBytes(new byte[]{0x1b, '1'})));
        chips.addView(makeChip("A-", () -> adjustFontSize(-1)));
        chips.addView(makeChip("A+", () -> adjustFontSize(1)));
        quickScroll.addView(chips);
        bar.addView(quickScroll);

        bar.addView(makeIconButton("↻", this::connectNow));
        bar.addView(makeIconButton("⚙", this::showSettingsDialog));
        return bar;
    }

    private View buildShortcutBar() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setBackgroundColor(BG_BAR);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setPadding(dp(4), dp(5), dp(4), dp(6));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        row.addView(makeKeyButton("Esc", () -> sendRawBytes(new byte[]{0x1b})));
        row.addView(makeKeyButton("Tab", () -> sendRawBytes(new byte[]{'\t'})));

        ctrlBtn = makeKeyButton("Ctrl", this::toggleCtrl);
        row.addView(ctrlBtn);
        altBtn = makeKeyButton("Alt", this::toggleAlt);
        row.addView(altBtn);

        row.addView(makeKeyButton("^C", () -> sendRawBytes(new byte[]{0x03})));
        row.addView(makeKeyButton("↑", () -> sendAscii("\u001b[A")));
        row.addView(makeKeyButton("↓", () -> sendAscii("\u001b[B")));
        row.addView(makeKeyButton("←", () -> sendAscii("\u001b[D")));
        row.addView(makeKeyButton("→", () -> sendAscii("\u001b[C")));
        row.addView(makeKeyButton("PgUp", () -> sendAscii("\u001b[5~")));
        row.addView(makeKeyButton("PgDn", () -> sendAscii("\u001b[6~")));
        row.addView(makeKeyButton("Home", () -> sendAscii("\u001b[H")));
        row.addView(makeKeyButton("End", () -> sendAscii("\u001b[F")));
        row.addView(makeKeyButton("/", () -> sendAscii("/")));
        row.addView(makeKeyButton("-", () -> sendAscii("-")));
        row.addView(makeKeyButton("|", () -> sendAscii("|")));

        scroll.addView(row);
        return scroll;
    }

    private TextView makeChip(String label, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ACCENT_TEAL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(pillBg(BG_PILL, BORDER_SUBTLE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            action.run();
            focusTerminal();
        });
        return tv;
    }

    private TextView makeIconButton(String glyph, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(glyph);
        tv.setTextColor(ACCENT_GREEN);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(dp(11), dp(5), dp(11), dp(5));
        tv.setBackground(pillBg(BG_PILL, BORDER_SUBTLE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> action.run());
        return tv;
    }

    private TextView makeKeyButton(String label, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(FG_MAIN);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setBackground(pillBg(BG_PILL, BORDER_SUBTLE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            action.run();
            focusTerminal();
        });
        return tv;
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
            ctrlBtn.setBackground(pillBg(stickyCtrl ? BG_PILL_ACTIVE : BG_PILL,
                    stickyCtrl ? ACCENT_GREEN : BORDER_SUBTLE));
            ctrlBtn.setTextColor(stickyCtrl ? ACCENT_GREEN : FG_MAIN);
            altBtn.setBackground(pillBg(stickyAlt ? BG_PILL_ACTIVE : BG_PILL,
                    stickyAlt ? ACCENT_GREEN : BORDER_SUBTLE));
            altBtn.setTextColor(stickyAlt ? ACCENT_GREEN : FG_MAIN);
            webView.evaluateJavascript("window.s0maSetMods(" + stickyCtrl + "," + stickyAlt + ")", null);
        });
    }

    private void adjustFontSize(int delta) {
        fontSize = Math.max(8, Math.min(22, fontSize + delta));
        prefs.edit().putInt(KEY_FONT_SIZE, fontSize).apply();
        webView.evaluateJavascript("window.s0maSetFontSize(" + fontSize + ")", null);
    }

    private void focusTerminal() {
        webView.requestFocus();
        webView.evaluateJavascript("window.s0maFocus()", null);
    }

    private void sendAscii(String s) {
        sendRawBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private void sendRawBytes(byte[] bytes) {
        NativeBridge.nativeSendInput(bytes);
    }

    private void writeTermNotice(String msg) {
        String safe = msg.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ");
        mainHandler.post(() -> webView.evaluateJavascript("window.s0maWriteNotice('" + safe + "')", null));
    }

    private void connectNow() {
        String host = prefs.getString(KEY_HOST, "").trim();
        int port = prefs.getInt(KEY_PORT, 42420);
        String pin = prefs.getString(KEY_SERVER_PIN, "").trim();
        String wgConf = prefs.getString(KEY_WG_CONF, "");
        int wgMode = prefs.getInt(KEY_WG_MODE, 0);

        if (host.isEmpty() || pin.isEmpty()) {
            writeTermNotice("Not configured yet — opening Settings (tap ⚙ anytime).");
            showSettingsDialog();
            return;
        }

        mainHandler.post(() -> webView.evaluateJavascript("window.s0maClear()", null));
        String devName = (Build.MODEL != null && !Build.MODEL.trim().isEmpty())
                ? Build.MODEL.trim().replaceAll("[^A-Za-z0-9._-]", "-")
                : "android";

        NativeBridge.nativeConnect(
                host,
                port,
                pin,
                wgConf,
                wgMode,
                devName,
                termCols,
                termRows,
                termXPixel,
                termYPixel,
                this
        );
    }

    // ------------------------------------------------------------------ NativeBridge.SessionCallback

    @Override
    public void onTerminalOutput(byte[] data) {
        if (data == null || data.length == 0) return;
        String b64 = Base64.encodeToString(data, Base64.NO_WRAP);
        mainHandler.post(() -> webView.evaluateJavascript("window.s0maWriteBase64('" + b64 + "')", null));
    }

    @Override
    public void onStateChanged(String state, String detail) {
        mainHandler.post(() -> {
            switch (state) {
                case "connected":
                    statusBadge.setText("● " + detail);
                    statusBadge.setTextColor(detail.contains("WG") ? ACCENT_GREEN : ACCENT_TEAL);
                    statusBadge.setBackground(pillBg(BG_PILL_ACTIVE, ACCENT_GREEN));
                    focusTerminal();
                    break;
                case "connecting":
                    statusBadge.setText("◐ " + detail);
                    statusBadge.setTextColor(ACCENT_TEAL);
                    statusBadge.setBackground(pillBg(BG_PILL, ACCENT_TEAL));
                    writeTermNotice(detail);
                    break;
                case "error":
                    statusBadge.setText("× Error");
                    statusBadge.setTextColor(ACCENT_RED);
                    statusBadge.setBackground(pillBg(BG_PILL, ACCENT_RED));
                    writeTermNotice("Error: " + detail);
                    break;
                default:
                    statusBadge.setText("○ " + detail);
                    statusBadge.setTextColor(FG_DIM);
                    statusBadge.setBackground(pillBg(BG_PILL, BORDER_SUBTLE));
                    writeTermNotice(detail);
                    break;
            }
        });
    }

    @Override
    public void onClipboardCopy(String text) {
        mainHandler.post(() -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("s0ma", text));
                Toast.makeText(this, "Copied from s0ma", Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ------------------------------------------------------------------ WebView JS bridge

    private final class JsTermBridge {
        @JavascriptInterface
        public void onReady(int cols, int rows) {
            termCols = Math.max(20, cols);
            termRows = Math.max(8, rows);
            webReady = true;
            mainHandler.post(() -> {
                webView.evaluateJavascript("window.s0maSetFontSize(" + fontSize + ")", null);
                String host = prefs.getString(KEY_HOST, "").trim();
                String pin = prefs.getString(KEY_SERVER_PIN, "").trim();
                if (!host.isEmpty() && !pin.isEmpty()) {
                    connectNow();
                } else {
                    writeTermNotice("s0ma mobile (QUIC + embedded WireGuard)");
                    writeTermNotice("Tap ⚙ to configure workstation IP, mTLS pin, and wireguard.conf.");
                    showSettingsDialog();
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

    // ------------------------------------------------------------------ Settings & Pairing dialog

    private void showSettingsDialog() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_DARK);
        scroll.setFitsSystemWindows(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(24));

        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int topI;
            int botI;
            int leftI;
            int rightI;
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
            box.setPadding(dp(16) + leftI, dp(16) + topI, dp(16) + rightI, dp(24) + botI);
            return insets;
        });

        // Header
        TextView title = new TextView(this);
        title.setText("s0ma // QUIC + WIREGUARD");
        title.setTextColor(ACCENT_GREEN);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Mutual-TLS Ed25519 over QUIC + embedded BoringTun WireGuard");
        sub.setTextColor(FG_DIM);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sub.setPadding(0, dp(2), 0, dp(14));
        box.addView(sub);

        // Phone identity card
        LinearLayout idCard = makeCard();
        idCard.addView(makeSectionLabel("1. PHONE IDENTITY (AUTHORIZE OVER SSH)"));
        TextView fpView = new TextView(this);
        fpView.setText(clientFingerprint);
        fpView.setTextColor(ACCENT_TEAL);
        fpView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        fpView.setTypeface(Typeface.MONOSPACE);
        fpView.setTextIsSelectable(true);
        fpView.setPadding(0, dp(4), 0, dp(8));
        idCard.addView(fpView);

        Button copyBootstrapBtn = makeActionButton("Copy Bootstrap Command (for SSH)", BG_PILL_ACTIVE, ACCENT_GREEN);
        copyBootstrapBtn.setOnClickListener(v -> {
            String dev = (Build.MODEL != null && !Build.MODEL.trim().isEmpty())
                    ? Build.MODEL.trim().replaceAll("[^A-Za-z0-9._-]", "-")
                    : "android";
            String cmd = "~/s0ma/target/release/s0ma --quic-bootstrap " + clientFingerprint + " " + dev;
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("s0ma-bootstrap", cmd));
                Toast.makeText(this, "Copied! Run on workstation via SSH & paste JSON reply below.", Toast.LENGTH_LONG).show();
            }
        });
        idCard.addView(copyBootstrapBtn);
        box.addView(idCard);

        // Workstation card
        LinearLayout srvCard = makeCard();
        srvCard.addView(makeSectionLabel("2. WORKSTATION QUIC ENDPOINT"));

        EditText hostEdit = makeEditText("Workstation LAN IP or hostname", prefs.getString(KEY_HOST, ""), false);
        srvCard.addView(hostEdit);

        EditText portEdit = makeEditText("QUIC UDP Port (42420)", String.valueOf(prefs.getInt(KEY_PORT, 42420)), false);
        portEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        srvCard.addView(portEdit);

        EditText pinEdit = makeEditText(
                "Server fingerprint (sha256:...) or paste --quic-bootstrap JSON",
                prefs.getString(KEY_SERVER_PIN, ""),
                true
        );
        pinEdit.setMinLines(2);
        srvCard.addView(pinEdit);

        TextView pinStatus = new TextView(this);
        pinStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pinStatus.setTypeface(Typeface.MONOSPACE);
        pinStatus.setPadding(0, dp(4), 0, 0);
        srvCard.addView(pinStatus);

        Runnable updatePinStatus = () -> {
            String raw = pinEdit.getText().toString().trim();
            if (raw.isEmpty()) {
                pinStatus.setText("Run the copied command via SSH on your phone and paste the JSON output here.");
                pinStatus.setTextColor(FG_DIM);
                return;
            }
            String res = NativeBridge.nativeParseServerPin(raw);
            if (res.startsWith("OK:")) {
                String[] parts = res.substring(3).split("\\|", -1);
                String fp = parts[0];
                pinStatus.setText("✓ Valid mTLS pin: " + fp.substring(0, Math.min(24, fp.length())) + "…");
                pinStatus.setTextColor(ACCENT_GREEN);
                if (parts.length > 1 && !parts[1].isEmpty()) {
                    portEdit.setText(parts[1]);
                }
            } else {
                pinStatus.setText("× " + res.replaceFirst("^ERR:", ""));
                pinStatus.setTextColor(ACCENT_RED);
            }
        };
        updatePinStatus.run();
        pinEdit.addTextChangedListener(new SimpleTextWatcher(updatePinStatus));
        box.addView(srvCard);

        // WireGuard card
        LinearLayout wgCard = makeCard();
        wgCard.addView(makeSectionLabel("3. EMBEDDED WIREGUARD SPLIT TUNNEL"));

        RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        int savedMode = prefs.getInt(KEY_WG_MODE, 0);
        String[] modeLabels = new String[]{
                "Auto (Direct on LAN, WireGuard off-LAN)",
                "Force Embedded WireGuard",
                "Direct LAN Only"
        };
        for (int idx = 0; idx < modeLabels.length; idx++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + idx);
            rb.setText(modeLabels[idx]);
            rb.setTextColor(FG_MAIN);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            if (idx == savedMode) rb.setChecked(true);
            modeGroup.addView(rb);
        }
        wgCard.addView(modeGroup);

        Button importWgBtn = makeActionButton("Import wireguard.conf File", BG_PILL, ACCENT_TEAL);
        importWgBtn.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_PICK_WG_CONF);
        });
        wgCard.addView(importWgBtn);

        EditText wgEdit = makeEditText(
                "Or paste WireGuard .conf ([Interface] PrivateKey/Address + [Peer] PublicKey/Endpoint)",
                prefs.getString(KEY_WG_CONF, ""),
                true
        );
        wgEdit.setMinLines(5);
        wgEdit.setMaxLines(10);
        wgCard.addView(wgEdit);

        TextView wgStatus = new TextView(this);
        wgStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        wgStatus.setTypeface(Typeface.MONOSPACE);
        wgStatus.setPadding(0, dp(4), 0, 0);
        wgCard.addView(wgStatus);

        activeWgEdit = wgEdit;
        activeWgStatus = wgStatus;

        Runnable updateWgStatus = () -> refreshWgStatus(wgEdit.getText().toString(), wgStatus);
        updateWgStatus.run();
        wgEdit.addTextChangedListener(new SimpleTextWatcher(updateWgStatus));
        box.addView(wgCard);

        // Action buttons row
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(10), 0, 0);

        Button cancelBtn = makeActionButton("Close", BG_PILL, FG_DIM);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancelBtn.setLayoutParams(cLp);
        cancelBtn.setOnClickListener(v -> dlg.dismiss());
        actions.addView(cancelBtn);

        Button saveBtn = makeActionButton("Save & Connect", BG_PILL_ACTIVE, ACCENT_GREEN);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f);
        saveBtn.setLayoutParams(sLp);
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
            if (webReady) {
                connectNow();
            }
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
            dw.setStatusBarColor(BG_DARK);
            dw.setNavigationBarColor(BG_DARK);
            dw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dlg.show();
        scroll.requestApplyInsets();
    }

    private void refreshWgStatus(String wgText, TextView statusView) {
        String res = NativeBridge.nativeValidateWgConfig(wgText);
        if ("NONE".equals(res)) {
            statusView.setText("No WireGuard config (direct LAN QUIC only)");
            statusView.setTextColor(FG_DIM);
        } else if (res.startsWith("OK:")) {
            statusView.setText("✓ " + res.substring(3).trim());
            statusView.setTextColor(ACCENT_GREEN);
        } else {
            statusView.setText("× " + res.replaceFirst("^ERR:", ""));
            statusView.setTextColor(ACCENT_RED);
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
                Toast.makeText(this, "Imported WireGuard config", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Failed to read file: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pillBg(BG_CARD, BORDER_SUBTLE));
        card.setPadding(dp(12), dp(10), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ACCENT_TEAL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private EditText makeEditText(String hint, String value, boolean multiline) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(FG_DIM);
        et.setText(value);
        et.setTextColor(FG_MAIN);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        et.setTypeface(Typeface.MONOSPACE);
        et.setBackground(pillBg(BG_DARK, BORDER_SUBTLE));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (multiline) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        et.setLayoutParams(lp);
        return et;
    }

    private Button makeActionButton(String label, int bgColor, int textColor) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(pillBg(bgColor, textColor == ACCENT_GREEN ? ACCENT_GREEN : BORDER_SUBTLE));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private static final class SimpleTextWatcher implements TextWatcher {
        private final Runnable onChange;
        SimpleTextWatcher(Runnable onChange) { this.onChange = onChange; }
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable s) { onChange.run(); }
    }
}
