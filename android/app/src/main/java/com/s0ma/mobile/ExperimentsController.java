package com.s0ma.mobile;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Full native mobile Experiments tab (`Alt+L` parity):
 * - Sub-tabs: `live`, `tree`, `bench`, `logs`
 * - Compact 1-line telemetry bar (backend, GPU, queue, active run)
 * - `live`: unified foldable source tree, inline search, remote `/v1/live` URL connect/remove,
 *   folded `[~] archive N` section, full-screen Live Generation Chat Viewer (with 1.5s live polling,
 *   thought & tool-output accordions, MarkdownView/raw toggle, follow auto-scroll), and Source Log Viewer
 * - `tree`: experiment switcher, proposed experiment/suite approval, canonical-mark trial tree,
 *   folded `[~] archive N`, trial detail with clickable bench pills & sparklines, scrollable action bar
 * - `bench`: bench file picker, `all|failed|reg|imp` filters, search, sample list, and drill-down
 *   sample diff viewer (`you>`, `s0ma>` think + MarkdownView, verdict, `gold>`, `parent>`)
 * - `logs`: commit, artifact, SHA-256 immutable verification, colored git diff, and `run.log` tail
 */
final class ExperimentsController {

    interface Host {
        void sendAction(JSONObject action, String reqKind);
        void toast(String msg);
        void onLiveActiveChanged(boolean active);
    }

    private static final String[] MODE_LABELS = {"live", "tree", "bench", "logs"};
    private static final int MODE_LIVE = 0;
    private static final int MODE_TREE = 1;
    private static final int MODE_BENCH = 2;
    private static final int MODE_LOGS = 3;

    private static final int UI_MAIN = 0;
    private static final int UI_LIVE_CHAT = 1;
    private static final int UI_SOURCE_LOG = 2;
    private static final int UI_BENCH_SAMPLE = 3;

    private static final String[] BENCH_FILTER_KEYS = {"all", "failed", "regressed", "improved"};
    private static final String[] BENCH_FILTER_LABELS = {"all", "failed", "reg", "imp"};

    private final Context ctx;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final LinearLayout root;

    // ── UI_MAIN ──
    private final LinearLayout mainContainer;
    private final TextView[] modeBtns = new TextView[MODE_LABELS.length];
    private final TextView telemetryBar;
    private final LinearLayout livePanel;
    private final EditText liveSearchInput;
    private final LinearLayout liveListHost;
    private final LinearLayout treePanel;
    private final LinearLayout treeBody;
    private final LinearLayout treeActionBar;
    private final LinearLayout benchPanel;
    private final LinearLayout benchKeysRow;
    private final TextView[] benchFilterBtns = new TextView[BENCH_FILTER_KEYS.length];
    private final EditText benchSearchInput;
    private final TextView benchSummaryTv;
    private final LinearLayout benchListHost;
    private final LinearLayout logsPanel;
    private final LinearLayout logsBody;

    // ── UI_LIVE_CHAT ──
    private final LinearLayout liveChatContainer;
    private final TextView liveChatTitle;
    private final TextView liveChatSub;
    private final TextView chatThinkBtn;
    private final TextView chatToolOutBtn;
    private final TextView chatFollowBtn;
    private final TextView chatRawBtn;
    private final ScrollView liveChatScroll;
    private final LinearLayout liveChatBody;

    // ── UI_SOURCE_LOG ──
    private final LinearLayout sourceLogContainer;
    private final TextView sourceLogTitle;
    private final TextView sourceLogSub;
    private final LinearLayout sourceLogActions;
    private final LinearLayout sourceLogBody;

    // ── UI_BENCH_SAMPLE ──
    private final LinearLayout benchSampleContainer;
    private final TextView benchSampleTitle;
    private final TextView benchSampleSub;
    private final TextView benchPrevBtn;
    private final TextView benchNextBtn;
    private final LinearLayout benchSampleBody;

    // ── State ──
    private int uiMode = UI_MAIN;
    private int activeMode = MODE_LIVE;
    private boolean userSelectedMode = false;
    private boolean tabVisible = false;
    private boolean lastLiveActive = false;

    private JSONObject lastSnapshot = null;

    // Live tree state
    private String liveSearchQuery = "";
    private final Map<String, Boolean> sourceOpenState = new HashMap<>();
    private boolean showArchivedLive = false;

    // Live chat drill-down state
    private String openLiveSourceId = null;
    private String openLiveItemId = null;
    private boolean openLiveItemIsLive = false;
    private JSONObject lastLiveDetail = null;
    private boolean chatExpandAllThoughts = false;
    private boolean chatExpandAllToolOut = false;
    private boolean chatFollow = true;
    private boolean chatRawMode = false;
    private final Map<Integer, Boolean> chatTurnThoughtOverride = new HashMap<>();
    private final Set<String> chatExpandedTools = new HashSet<>();

    // Source log drill-down state
    private String openLogSourceId = null;

    // Tree state
    private String selectedExpName = null;
    private String selectedTrialId = null;
    private boolean showArchivedTrials = false;

    // Bench state
    private String selectedBenchKey = null;
    private String benchFilter = "all";
    private String benchSearchQuery = "";
    private int benchSampleIdx = 0;
    private JSONObject lastBenchDiff = null;
    private boolean benchThinkExpanded = false;
    private boolean benchParentThinkExpanded = false;
    private final Runnable benchSearchDebounce = this::requestBenchDiff;

    // Logs state
    private JSONObject lastTrialLogs = null;

    private final Runnable liveDetailPollTick = new Runnable() {
        @Override
        public void run() {
            if (tabVisible && uiMode == UI_LIVE_CHAT && openLiveItemIsLive
                    && openLiveSourceId != null && openLiveItemId != null) {
                requestLiveDetail(openLiveSourceId, openLiveItemId);
                handler.postDelayed(this, 1500);
            }
        }
    };

    ExperimentsController(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_TERM);

        // ════════════════════ UI_MAIN ════════════════════
        mainContainer = new LinearLayout(ctx);
        mainContainer.setOrientation(LinearLayout.VERTICAL);
        mainContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Sub-tab bar: live | tree | bench | logs
        LinearLayout modeBar = new LinearLayout(ctx);
        modeBar.setOrientation(LinearLayout.HORIZONTAL);
        modeBar.setBackgroundColor(AsciiUi.BG_TERM);
        modeBar.setPadding(dp(10), dp(7), dp(10), dp(7));
        for (int i = 0; i < MODE_LABELS.length; i++) {
            final int idx = i;
            TextView b = AsciiUi.statefulButton(
                    ctx, MODE_LABELS[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == activeMode,
                    12f, 10, 6, () -> selectMode(idx, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < MODE_LABELS.length - 1) lp.rightMargin = dp(6);
            b.setLayoutParams(lp);
            modeBtns[i] = b;
            modeBar.addView(b);
        }
        mainContainer.addView(modeBar);
        mainContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // Compact 1-line telemetry bar
        HorizontalScrollView teleScroll = new HorizontalScrollView(ctx);
        teleScroll.setHorizontalScrollBarEnabled(false);
        teleScroll.setBackgroundColor(AsciiUi.BG_INSET);
        teleScroll.setPadding(dp(10), dp(5), dp(10), dp(5));
        telemetryBar = AsciiUi.monoText(ctx, "[ ] loading experiments…", AsciiUi.FG_MUTED, 11.5f, false);
        telemetryBar.setSingleLine(true);
        teleScroll.addView(telemetryBar);
        mainContainer.addView(teleScroll);
        mainContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // ── MODE 0: LIVE ──
        livePanel = new LinearLayout(ctx);
        livePanel.setOrientation(LinearLayout.VERTICAL);
        livePanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout liveToolbar = new LinearLayout(ctx);
        liveToolbar.setOrientation(LinearLayout.HORIZONTAL);
        liveToolbar.setGravity(Gravity.CENTER_VERTICAL);
        liveToolbar.setBackgroundColor(AsciiUi.BG_TERM);
        liveToolbar.setPadding(dp(10), dp(6), dp(10), dp(6));

        TextView slashLbl = AsciiUi.monoText(ctx, "/", AsciiUi.FG_GREEN, 14f, true);
        slashLbl.setPadding(dp(2), 0, dp(6), 0);
        liveToolbar.addView(slashLbl);

        liveSearchInput = new EditText(ctx);
        liveSearchInput.setHint("filter live runs…");
        liveSearchInput.setHintTextColor(AsciiUi.FG_MUTED);
        liveSearchInput.setTextColor(AsciiUi.FG_GREEN);
        liveSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        liveSearchInput.setTypeface(Typeface.MONOSPACE);
        liveSearchInput.setSingleLine(true);
        liveSearchInput.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        liveSearchInput.setPadding(dp(8), dp(5), dp(8), dp(5));
        liveSearchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lsLp.rightMargin = dp(6);
        liveSearchInput.setLayoutParams(lsLp);
        liveSearchInput.addTextChangedListener(new SimpleWatcher(() -> {
            liveSearchQuery = liveSearchInput.getText().toString().trim().toLowerCase(Locale.US);
            renderLiveList();
        }));
        liveToolbar.addView(liveSearchInput);

        TextView addUrlBtn = AsciiUi.flatButton(
                ctx, "+ url", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11.5f, 8, 5, () -> promptText("connect remote /v1/live", "http://host:port/v1/live",
                        url -> sendExpMut(makeObj("ConnectLiveUrl", "url", url))));
        LinearLayout.LayoutParams auLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        auLp.rightMargin = dp(6);
        addUrlBtn.setLayoutParams(auLp);
        liveToolbar.addView(addUrlBtn);

        TextView refreshBtn = AsciiUi.flatButton(
                ctx, "↻", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                13f, 9, 4, () -> {
                    sendExpOp("RefreshLive", "exp_mut");
                    requestSnapshot();
                });
        liveToolbar.addView(refreshBtn);

        livePanel.addView(liveToolbar);
        livePanel.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView liveScroll = new ScrollView(ctx);
        liveScroll.setBackgroundColor(AsciiUi.BG_TERM);
        liveScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        liveListHost = new LinearLayout(ctx);
        liveListHost.setOrientation(LinearLayout.VERTICAL);
        liveListHost.setPadding(dp(10), dp(6), dp(10), dp(20));
        liveListHost.addView(AsciiUi.monoText(ctx, "loading live feeds…", AsciiUi.FG_MUTED, 12.5f, false));
        liveScroll.addView(liveListHost);
        livePanel.addView(liveScroll);

        // ── MODE 1: TREE ──
        treePanel = new LinearLayout(ctx);
        treePanel.setOrientation(LinearLayout.VERTICAL);
        treePanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        treePanel.setVisibility(View.GONE);

        ScrollView treeScroll = new ScrollView(ctx);
        treeScroll.setBackgroundColor(AsciiUi.BG_TERM);
        treeScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        treeBody = new LinearLayout(ctx);
        treeBody.setOrientation(LinearLayout.VERTICAL);
        treeBody.setPadding(dp(10), dp(8), dp(10), dp(18));
        treeScroll.addView(treeBody);
        treePanel.addView(treeScroll);

        treePanel.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
        HorizontalScrollView treeActScroll = new HorizontalScrollView(ctx);
        treeActScroll.setHorizontalScrollBarEnabled(false);
        treeActScroll.setBackgroundColor(AsciiUi.BG_TERM);
        treeActScroll.setPadding(dp(10), dp(7), dp(10), dp(7));
        treeActionBar = new LinearLayout(ctx);
        treeActionBar.setOrientation(LinearLayout.HORIZONTAL);
        treeActScroll.addView(treeActionBar);
        treePanel.addView(treeActScroll);

        // ── MODE 2: BENCH ──
        benchPanel = new LinearLayout(ctx);
        benchPanel.setOrientation(LinearLayout.VERTICAL);
        benchPanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        benchPanel.setVisibility(View.GONE);

        HorizontalScrollView bKeysScroll = new HorizontalScrollView(ctx);
        bKeysScroll.setHorizontalScrollBarEnabled(false);
        bKeysScroll.setPadding(dp(10), dp(6), dp(10), dp(4));
        benchKeysRow = new LinearLayout(ctx);
        benchKeysRow.setOrientation(LinearLayout.HORIZONTAL);
        bKeysScroll.addView(benchKeysRow);
        benchPanel.addView(bKeysScroll);

        LinearLayout bFilterRow = new LinearLayout(ctx);
        bFilterRow.setOrientation(LinearLayout.HORIZONTAL);
        bFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        bFilterRow.setPadding(dp(10), dp(4), dp(10), dp(6));
        for (int i = 0; i < BENCH_FILTER_KEYS.length; i++) {
            final int idx = i;
            TextView fb = AsciiUi.statefulButton(
                    ctx, BENCH_FILTER_LABELS[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == 0,
                    11f, 8, 4, () -> {
                        benchFilter = BENCH_FILTER_KEYS[idx];
                        benchSampleIdx = 0;
                        updateBenchFilterBtns();
                        requestBenchDiff();
                    });
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.rightMargin = dp(5);
            fb.setLayoutParams(fLp);
            benchFilterBtns[i] = fb;
            bFilterRow.addView(fb);
        }

        benchSearchInput = new EditText(ctx);
        benchSearchInput.setHint("/ search…");
        benchSearchInput.setHintTextColor(AsciiUi.FG_MUTED);
        benchSearchInput.setTextColor(AsciiUi.FG_GREEN);
        benchSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        benchSearchInput.setTypeface(Typeface.MONOSPACE);
        benchSearchInput.setSingleLine(true);
        benchSearchInput.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        benchSearchInput.setPadding(dp(7), dp(4), dp(7), dp(4));
        benchSearchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        benchSearchInput.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        benchSearchInput.addTextChangedListener(new SimpleWatcher(() -> {
            benchSearchQuery = benchSearchInput.getText().toString().trim();
            benchSampleIdx = 0;
            handler.removeCallbacks(benchSearchDebounce);
            handler.postDelayed(benchSearchDebounce, 300);
        }));
        bFilterRow.addView(benchSearchInput);
        benchPanel.addView(bFilterRow);

        benchSummaryTv = AsciiUi.monoText(ctx, "select a trial with benchmark samples", AsciiUi.FG_MUTED, 11.5f, false);
        benchSummaryTv.setPadding(dp(10), dp(2), dp(10), dp(6));
        benchPanel.addView(benchSummaryTv);
        benchPanel.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView benchScroll = new ScrollView(ctx);
        benchScroll.setBackgroundColor(AsciiUi.BG_TERM);
        benchScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        benchListHost = new LinearLayout(ctx);
        benchListHost.setOrientation(LinearLayout.VERTICAL);
        benchListHost.setPadding(dp(10), dp(6), dp(10), dp(18));
        benchScroll.addView(benchListHost);
        benchPanel.addView(benchScroll);

        // ── MODE 3: LOGS ──
        logsPanel = new LinearLayout(ctx);
        logsPanel.setOrientation(LinearLayout.VERTICAL);
        logsPanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        logsPanel.setVisibility(View.GONE);

        ScrollView logsScroll = new ScrollView(ctx);
        logsScroll.setBackgroundColor(AsciiUi.BG_TERM);
        logsScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        logsBody = new LinearLayout(ctx);
        logsBody.setOrientation(LinearLayout.VERTICAL);
        logsBody.setPadding(dp(10), dp(8), dp(10), dp(20));
        logsScroll.addView(logsBody);
        logsPanel.addView(logsScroll);

        mainContainer.addView(livePanel);
        mainContainer.addView(treePanel);
        mainContainer.addView(benchPanel);
        mainContainer.addView(logsPanel);

        // ════════════════════ UI_LIVE_CHAT ════════════════════
        liveChatContainer = new LinearLayout(ctx);
        liveChatContainer.setOrientation(LinearLayout.VERTICAL);
        liveChatContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        liveChatContainer.setVisibility(View.GONE);

        LinearLayout chatHdr = new LinearLayout(ctx);
        chatHdr.setOrientation(LinearLayout.HORIZONTAL);
        chatHdr.setGravity(Gravity.CENTER_VERTICAL);
        chatHdr.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView chatBackBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::closeLiveDetail);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.rightMargin = dp(8);
        chatBackBtn.setLayoutParams(cbLp);
        chatHdr.addView(chatBackBtn);

        LinearLayout chatTitleCol = new LinearLayout(ctx);
        chatTitleCol.setOrientation(LinearLayout.VERTICAL);
        chatTitleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        liveChatTitle = AsciiUi.monoText(ctx, "", AsciiUi.FG_GREEN, 13.5f, true);
        liveChatTitle.setSingleLine(true);
        liveChatSub = AsciiUi.monoText(ctx, "", AsciiUi.FG_ACCENT, 11f, false);
        liveChatSub.setSingleLine(true);
        chatTitleCol.addView(liveChatTitle);
        chatTitleCol.addView(liveChatSub);
        chatHdr.addView(chatTitleCol);
        liveChatContainer.addView(chatHdr);
        liveChatContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        liveChatScroll = new ScrollView(ctx);
        liveChatScroll.setBackgroundColor(AsciiUi.BG_TERM);
        liveChatScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        liveChatBody = new LinearLayout(ctx);
        liveChatBody.setOrientation(LinearLayout.VERTICAL);
        liveChatBody.setPadding(dp(12), dp(10), dp(12), dp(22));
        liveChatScroll.addView(liveChatBody);

        HorizontalScrollView chatTogglesScroll = new HorizontalScrollView(ctx);
        chatTogglesScroll.setHorizontalScrollBarEnabled(false);
        chatTogglesScroll.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout chatToggles = new LinearLayout(ctx);
        chatToggles.setOrientation(LinearLayout.HORIZONTAL);

        chatThinkBtn = AsciiUi.statefulButton(ctx, "think", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11f, 9, 4, () -> {
                    chatExpandAllThoughts = !chatExpandAllThoughts;
                    chatTurnThoughtOverride.clear();
                    updateChatToggleBtns();
                    renderLiveDetail();
                });
        chatToolOutBtn = AsciiUi.statefulButton(ctx, "tool out", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11f, 9, 4, () -> {
                    chatExpandAllToolOut = !chatExpandAllToolOut;
                    chatExpandedTools.clear();
                    updateChatToggleBtns();
                    renderLiveDetail();
                });
        chatFollowBtn = AsciiUi.statefulButton(ctx, "follow", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, true,
                11f, 9, 4, () -> {
                    chatFollow = !chatFollow;
                    updateChatToggleBtns();
                    if (chatFollow) {
                        liveChatScroll.post(() -> liveChatScroll.fullScroll(View.FOCUS_DOWN));
                    }
                });
        chatRawBtn = AsciiUi.statefulButton(ctx, "raw", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11f, 9, 4, () -> {
                    chatRawMode = !chatRawMode;
                    updateChatToggleBtns();
                    renderLiveDetail();
                });

        TextView[] tBtns = {chatThinkBtn, chatToolOutBtn, chatFollowBtn, chatRawBtn};
        for (int i = 0; i < tBtns.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < tBtns.length - 1) lp.rightMargin = dp(6);
            tBtns[i].setLayoutParams(lp);
            chatToggles.addView(tBtns[i]);
        }
        chatTogglesScroll.addView(chatToggles);
        liveChatContainer.addView(chatTogglesScroll);
        liveChatContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        liveChatScroll.setOnScrollChangeListener((v, sx, sy, ox, oy) -> {
            if (sy < oy) {
                int diff = liveChatBody.getBottom() - (liveChatScroll.getHeight() + sy);
                if (diff > dp(90) && chatFollow) {
                    chatFollow = false;
                    updateChatToggleBtns();
                }
            }
        });
        liveChatContainer.addView(liveChatScroll);

        // ════════════════════ UI_SOURCE_LOG ════════════════════
        sourceLogContainer = new LinearLayout(ctx);
        sourceLogContainer.setOrientation(LinearLayout.VERTICAL);
        sourceLogContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sourceLogContainer.setVisibility(View.GONE);

        LinearLayout srcHdr = new LinearLayout(ctx);
        srcHdr.setOrientation(LinearLayout.HORIZONTAL);
        srcHdr.setGravity(Gravity.CENTER_VERTICAL);
        srcHdr.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView srcBackBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::closeSourceLog);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.rightMargin = dp(8);
        srcBackBtn.setLayoutParams(sbLp);
        srcHdr.addView(srcBackBtn);

        LinearLayout srcTitleCol = new LinearLayout(ctx);
        srcTitleCol.setOrientation(LinearLayout.VERTICAL);
        srcTitleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sourceLogTitle = AsciiUi.monoText(ctx, "", AsciiUi.FG_GREEN, 13.5f, true);
        sourceLogTitle.setSingleLine(true);
        sourceLogSub = AsciiUi.monoText(ctx, "", AsciiUi.FG_ACCENT, 11f, false);
        sourceLogSub.setSingleLine(true);
        srcTitleCol.addView(sourceLogTitle);
        srcTitleCol.addView(sourceLogSub);
        srcHdr.addView(srcTitleCol);
        sourceLogContainer.addView(srcHdr);
        sourceLogContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        sourceLogActions = new LinearLayout(ctx);
        sourceLogActions.setOrientation(LinearLayout.HORIZONTAL);
        sourceLogActions.setPadding(dp(10), dp(6), dp(10), dp(6));
        sourceLogContainer.addView(sourceLogActions);
        sourceLogContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView srcLogScroll = new ScrollView(ctx);
        srcLogScroll.setBackgroundColor(AsciiUi.BG_TERM);
        srcLogScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        sourceLogBody = new LinearLayout(ctx);
        sourceLogBody.setOrientation(LinearLayout.VERTICAL);
        sourceLogBody.setPadding(dp(12), dp(10), dp(12), dp(20));
        srcLogScroll.addView(sourceLogBody);
        sourceLogContainer.addView(srcLogScroll);

        // ════════════════════ UI_BENCH_SAMPLE ════════════════════
        benchSampleContainer = new LinearLayout(ctx);
        benchSampleContainer.setOrientation(LinearLayout.VERTICAL);
        benchSampleContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        benchSampleContainer.setVisibility(View.GONE);

        LinearLayout bsHdr = new LinearLayout(ctx);
        bsHdr.setOrientation(LinearLayout.HORIZONTAL);
        bsHdr.setGravity(Gravity.CENTER_VERTICAL);
        bsHdr.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView bsBackBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::closeBenchSample);
        LinearLayout.LayoutParams bsbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bsbLp.rightMargin = dp(8);
        bsBackBtn.setLayoutParams(bsbLp);
        bsHdr.addView(bsBackBtn);

        LinearLayout bsTitleCol = new LinearLayout(ctx);
        bsTitleCol.setOrientation(LinearLayout.VERTICAL);
        bsTitleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        benchSampleTitle = AsciiUi.monoText(ctx, "", AsciiUi.FG_GREEN, 13.5f, true);
        benchSampleTitle.setSingleLine(true);
        benchSampleSub = AsciiUi.monoText(ctx, "", AsciiUi.FG_ACCENT, 11f, false);
        benchSampleSub.setSingleLine(true);
        bsTitleCol.addView(benchSampleTitle);
        bsTitleCol.addView(benchSampleSub);
        bsHdr.addView(bsTitleCol);

        benchPrevBtn = AsciiUi.flatButton(ctx, "<", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                12f, 9, 5, () -> stepBenchSample(-1));
        LinearLayout.LayoutParams bpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bpLp.leftMargin = dp(6);
        benchPrevBtn.setLayoutParams(bpLp);
        bsHdr.addView(benchPrevBtn);

        benchNextBtn = AsciiUi.flatButton(ctx, ">", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                12f, 9, 5, () -> stepBenchSample(1));
        LinearLayout.LayoutParams bnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bnLp.leftMargin = dp(5);
        benchNextBtn.setLayoutParams(bnLp);
        bsHdr.addView(benchNextBtn);

        benchSampleContainer.addView(bsHdr);
        benchSampleContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView bsScroll = new ScrollView(ctx);
        bsScroll.setBackgroundColor(AsciiUi.BG_TERM);
        bsScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        benchSampleBody = new LinearLayout(ctx);
        benchSampleBody.setOrientation(LinearLayout.VERTICAL);
        benchSampleBody.setPadding(dp(12), dp(10), dp(12), dp(22));
        bsScroll.addView(benchSampleBody);
        benchSampleContainer.addView(bsScroll);

        root.addView(mainContainer);
        root.addView(liveChatContainer);
        root.addView(sourceLogContainer);
        root.addView(benchSampleContainer);
    }

    View getView() {
        return root;
    }

    void setTabVisible(boolean visible) {
        tabVisible = visible;
        handler.removeCallbacks(liveDetailPollTick);
        if (visible && uiMode == UI_LIVE_CHAT && openLiveItemIsLive
                && openLiveSourceId != null && openLiveItemId != null) {
            requestLiveDetail(openLiveSourceId, openLiveItemId);
            handler.postDelayed(liveDetailPollTick, 1500);
        }
    }

    boolean handleBack() {
        if (uiMode == UI_LIVE_CHAT) {
            closeLiveDetail();
            return true;
        }
        if (uiMode == UI_SOURCE_LOG) {
            closeSourceLog();
            return true;
        }
        if (uiMode == UI_BENCH_SAMPLE) {
            closeBenchSample();
            return true;
        }
        return false;
    }

    /** Jump straight to `tree` mode focused on `expName` (e.g. from Projects `.exp` tap). */
    void openExperiment(String expName) {
        if (expName != null && !expName.trim().isEmpty()) {
            selectedExpName = expName.trim();
            selectedTrialId = null;
        }
        closeAllDrilldowns();
        selectMode(MODE_TREE, true);
        requestSnapshot();
    }

    void refreshCurrent() {
        requestSnapshot();
        if (uiMode == UI_LIVE_CHAT && openLiveSourceId != null && openLiveItemId != null) {
            requestLiveDetail(openLiveSourceId, openLiveItemId);
        } else if (uiMode == UI_MAIN && activeMode == MODE_BENCH) {
            requestBenchDiff();
        } else if (uiMode == UI_MAIN && activeMode == MODE_LOGS) {
            requestTrialLogs();
        }
    }

    private void setUiMode(int mode) {
        uiMode = mode;
        mainContainer.setVisibility(mode == UI_MAIN ? View.VISIBLE : View.GONE);
        liveChatContainer.setVisibility(mode == UI_LIVE_CHAT ? View.VISIBLE : View.GONE);
        sourceLogContainer.setVisibility(mode == UI_SOURCE_LOG ? View.VISIBLE : View.GONE);
        benchSampleContainer.setVisibility(mode == UI_BENCH_SAMPLE ? View.VISIBLE : View.GONE);
        if (mode != UI_LIVE_CHAT) {
            handler.removeCallbacks(liveDetailPollTick);
        }
    }

    private void closeAllDrilldowns() {
        openLiveSourceId = null;
        openLiveItemId = null;
        openLiveItemIsLive = false;
        openLogSourceId = null;
        handler.removeCallbacks(liveDetailPollTick);
        setUiMode(UI_MAIN);
    }

    private void selectMode(int mode, boolean byUser) {
        if (byUser) userSelectedMode = true;
        activeMode = mode;
        for (int i = 0; i < modeBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, modeBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == mode);
        }
        livePanel.setVisibility(mode == MODE_LIVE ? View.VISIBLE : View.GONE);
        treePanel.setVisibility(mode == MODE_TREE ? View.VISIBLE : View.GONE);
        benchPanel.setVisibility(mode == MODE_BENCH ? View.VISIBLE : View.GONE);
        logsPanel.setVisibility(mode == MODE_LOGS ? View.VISIBLE : View.GONE);

        if (mode == MODE_LIVE) {
            renderLiveList();
        } else if (mode == MODE_TREE) {
            renderTreeMode();
        } else if (mode == MODE_BENCH) {
            renderBenchMode();
            requestBenchDiff();
        } else if (mode == MODE_LOGS) {
            renderLogsMode();
            requestTrialLogs();
        }
    }

    // ------------------------------------------------------------------ Wire Requests

    void requestSnapshot() {
        sendExpOp("Snapshot", "exp_snapshot");
    }

    private void requestLiveDetail(String sourceId, String itemId) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("source_id", sourceId);
            inner.put("item_id", itemId);
            JSONObject op = new JSONObject();
            op.put("LiveDetail", inner);
            sendExpOp(op, "exp_live_detail");
        } catch (Exception ignored) {
        }
    }

    private void requestBenchDiff() {
        ensureExperimentAndTrialSelection();
        if (selectedExpName == null || selectedTrialId == null) {
            renderBenchMode();
            return;
        }
        try {
            JSONObject inner = new JSONObject();
            inner.put("experiment", selectedExpName);
            inner.put("trial_id", selectedTrialId);
            if (selectedBenchKey != null && !selectedBenchKey.isEmpty()) {
                inner.put("bench_key", selectedBenchKey);
            } else {
                inner.put("bench_key", JSONObject.NULL);
            }
            inner.put("filter", benchFilter);
            inner.put("search", benchSearchQuery);
            inner.put("sample_idx", benchSampleIdx);
            JSONObject op = new JSONObject();
            op.put("BenchDiff", inner);
            sendExpOp(op, "exp_bench");
        } catch (Exception ignored) {
        }
    }

    private void requestTrialLogs() {
        ensureExperimentAndTrialSelection();
        if (selectedExpName == null || selectedTrialId == null) {
            renderLogsMode();
            return;
        }
        try {
            JSONObject inner = new JSONObject();
            inner.put("experiment", selectedExpName);
            inner.put("trial_id", selectedTrialId);
            JSONObject op = new JSONObject();
            op.put("TrialLogs", inner);
            sendExpOp(op, "exp_logs");
        } catch (Exception ignored) {
        }
    }

    private void sendExpMut(Object op) {
        sendExpOp(op, "exp_mut");
    }

    private void sendExpOp(Object op, String reqKind) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("op", op);
            JSONObject action = new JSONObject();
            action.put("Experiments", inner);
            host.sendAction(action, reqKind);
        } catch (Exception ignored) {
        }
    }

    private JSONObject makeObj(String variant, Object... kv) {
        JSONObject wrap = new JSONObject();
        try {
            JSONObject inner = new JSONObject();
            for (int i = 0; i + 1 < kv.length; i += 2) {
                inner.put(String.valueOf(kv[i]), kv[i + 1]);
            }
            wrap.put(variant, inner);
        } catch (Exception ignored) {
        }
        return wrap;
    }

    // ------------------------------------------------------------------ Response Handlers

    void handleSnapshotJson(String rawJson) {
        try {
            lastSnapshot = new JSONObject(rawJson);
            boolean liveActive = lastSnapshot.optBoolean("live_active", false);
            boolean hasActiveRun = !lastSnapshot.isNull("active_run");
            boolean badgeActive = liveActive || hasActiveRun;
            if (badgeActive != lastLiveActive) {
                lastLiveActive = badgeActive;
                host.onLiveActiveChanged(badgeActive);
            }

            JSONArray exps = lastSnapshot.optJSONArray("experiments");
            boolean noExps = (exps == null || exps.length() == 0);
            if (!userSelectedMode) {
                int targetMode = (liveActive || noExps) ? MODE_LIVE : MODE_TREE;
                if (targetMode != activeMode) {
                    selectMode(targetMode, false);
                }
            }

            ensureExperimentAndTrialSelection();
            renderTelemetry();

            if (uiMode == UI_MAIN) {
                if (activeMode == MODE_LIVE) {
                    renderLiveList();
                } else if (activeMode == MODE_TREE) {
                    renderTreeMode();
                }
            } else if (uiMode == UI_SOURCE_LOG && openLogSourceId != null) {
                renderSourceLog();
            }
        } catch (Exception ignored) {
        }
    }

    void handleLiveDetailJson(String rawJson) {
        try {
            lastLiveDetail = new JSONObject(rawJson);
            JSONObject item = lastLiveDetail.optJSONObject("item");
            boolean isLive = item != null && item.optBoolean("is_live", false);
            openLiveItemIsLive = isLive;

            if (uiMode == UI_LIVE_CHAT) {
                renderLiveDetail();
                handler.removeCallbacks(liveDetailPollTick);
                if (tabVisible && isLive && openLiveSourceId != null && openLiveItemId != null) {
                    handler.postDelayed(liveDetailPollTick, 1500);
                }
            }
        } catch (Exception ignored) {
        }
    }

    void handleBenchDiffJson(String rawJson) {
        try {
            lastBenchDiff = new JSONObject(rawJson);
            String bk = lastBenchDiff.optString("bench_key", "");
            if (!bk.isEmpty()) selectedBenchKey = bk;
            if (uiMode == UI_MAIN && activeMode == MODE_BENCH) {
                renderBenchMode();
            } else if (uiMode == UI_BENCH_SAMPLE) {
                renderBenchSample();
            }
        } catch (Exception ignored) {
        }
    }

    void handleTrialLogsJson(String rawJson) {
        try {
            lastTrialLogs = new JSONObject(rawJson);
            if (uiMode == UI_MAIN && activeMode == MODE_LOGS) {
                renderLogsMode();
            }
        } catch (Exception ignored) {
        }
    }

    void handleMutationOk(String okText) {
        if (okText != null && !okText.trim().isEmpty()) {
            host.toast(okText.trim());
        }
        handler.postDelayed(this::refreshCurrent, 250);
    }

    void handleError(String reqKind, String err) {
        if ("exp_bench".equals(reqKind) && uiMode == UI_MAIN && activeMode == MODE_BENCH) {
            benchSummaryTv.setText("[-] " + err);
            benchSummaryTv.setTextColor(AsciiUi.FG_MUTED);
            benchListHost.removeAllViews();
            benchListHost.addView(AsciiUi.monoText(ctx, err, AsciiUi.FG_MUTED, 12.5f, false));
        } else if ("exp_logs".equals(reqKind) && uiMode == UI_MAIN && activeMode == MODE_LOGS) {
            logsBody.removeAllViews();
            logsBody.addView(AsciiUi.monoText(ctx, "[-] " + err, AsciiUi.FG_MUTED, 12.5f, false));
        } else if ("exp_live_detail".equals(reqKind) && uiMode == UI_LIVE_CHAT) {
            liveChatBody.removeAllViews();
            liveChatBody.addView(AsciiUi.monoText(ctx, "[-] " + err, AsciiUi.FG_RED, 12.5f, false));
        } else if ("exp_snapshot".equals(reqKind) && lastSnapshot == null) {
            telemetryBar.setText("[-] experiments unavailable: " + err);
            telemetryBar.setTextColor(AsciiUi.FG_RED);
            liveListHost.removeAllViews();
            liveListHost.addView(AsciiUi.monoText(
                    ctx,
                    "experiments API unavailable: " + err + "\n\nrestart workstation s0ma to enable Experiments tab.",
                    AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            host.toast("[-] " + err);
        }
    }

    // ------------------------------------------------------------------ Telemetry Bar

    private void renderTelemetry() {
        if (lastSnapshot == null) return;
        SpannableStringBuilder ssb = new SpannableStringBuilder();

        String backend = lastSnapshot.optString("backend", "[ ] unknown");
        boolean backendOk = lastSnapshot.optBoolean("backend_ok", false);
        appendSpan(ssb, backend, backendOk ? AsciiUi.FG_GREEN : AsciiUi.FG_RED, true);

        JSONObject gpu = lastSnapshot.optJSONObject("gpu");
        if (gpu != null) {
            int used = gpu.optInt("used_gb", 0);
            int total = gpu.optInt("total_gb", 0);
            int util = gpu.optInt("util_pct", 0);
            int temp = gpu.optInt("temp_c", 0);
            appendSpan(ssb, "  ·  ", AsciiUi.FG_ACCENT, false);
            String gStr = used + "/" + total + "G " + util + "%" + (temp > 0 ? " " + temp + "C" : "");
            appendSpan(ssb, gStr, AsciiUi.FG_TEXT, false);
        }

        int q = lastSnapshot.optInt("pending_queue", 0);
        appendSpan(ssb, "  ·  ", AsciiUi.FG_ACCENT, false);
        appendSpan(ssb, "q:" + q, q > 0 ? AsciiUi.FG_GREEN : AsciiUi.FG_MUTED, q > 0);

        JSONObject active = lastSnapshot.optJSONObject("active_run");
        if (active != null) {
            String exp = active.optString("experiment", "");
            String tid = active.optString("trial_id", "");
            int elapsed = active.optInt("elapsed_m", 0);
            appendSpan(ssb, "  ·  ", AsciiUi.FG_ACCENT, false);
            appendSpan(ssb, "[*] " + exp + "/" + tid + " " + elapsed + "m", AsciiUi.FG_GREEN, true);
        }

        telemetryBar.setText(ssb);
    }

    // ------------------------------------------------------------------ Mode 0: Live Tree

    private void renderLiveList() {
        liveListHost.removeAllViews();
        if (lastSnapshot == null) {
            liveListHost.addView(AsciiUi.monoText(ctx, "loading live feeds…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        // Remote connection errors
        JSONArray errs = lastSnapshot.optJSONArray("remote_errors");
        if (errs != null && errs.length() > 0) {
            for (int i = 0; i < errs.length(); i++) {
                JSONObject e = errs.optJSONObject(i);
                if (e == null) continue;
                String u = e.optString("url", "");
                String msg = e.optString("error", "");
                TextView etv = AsciiUi.monoText(ctx, "[-] " + u + ": " + msg, AsciiUi.FG_RED, 11.5f, false);
                etv.setPadding(dp(2), dp(2), dp(2), dp(4));
                liveListHost.addView(etv);
            }
            liveListHost.addView(AsciiUi.hRule(ctx, AsciiUi.FG_RED));
        }

        JSONArray sources = lastSnapshot.optJSONArray("live_sources");
        List<JSONObject> activeSources = new ArrayList<>();
        List<JSONObject> archivedSources = new ArrayList<>();
        if (sources != null) {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject src = sources.optJSONObject(i);
                if (src == null) continue;
                if (src.optBoolean("archived", false)) {
                    archivedSources.add(src);
                } else {
                    activeSources.add(src);
                }
            }
        }

        if (activeSources.isEmpty() && archivedSources.isEmpty()) {
            liveListHost.addView(AsciiUi.monoText(
                    ctx,
                    "no live sources detected.\n\ntap + url to connect a remote /v1/live feed, or start an eval/RL run.",
                    AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        boolean searching = !liveSearchQuery.isEmpty();
        int renderedCount = 0;
        for (JSONObject src : activeSources) {
            if (renderLiveSourceGroup(src, false, searching)) {
                renderedCount++;
            }
        }

        if (renderedCount == 0 && searching) {
            liveListHost.addView(AsciiUi.monoText(
                    ctx, "no active live runs match '" + liveSearchQuery + "'", AsciiUi.FG_MUTED, 12.5f, false));
        }

        // Folded archived sources row
        if (!archivedSources.isEmpty()) {
            LinearLayout archHdr = new LinearLayout(ctx);
            archHdr.setOrientation(LinearLayout.HORIZONTAL);
            archHdr.setGravity(Gravity.CENTER_VERTICAL);
            archHdr.setPadding(dp(2), dp(12), dp(2), dp(8));
            archHdr.setClickable(true);
            archHdr.setOnClickListener(v -> {
                showArchivedLive = !showArchivedLive;
                renderLiveList();
            });
            String arrow = showArchivedLive ? "▾" : "▸";
            archHdr.addView(AsciiUi.monoText(
                    ctx,
                    arrow + " [~] archive  " + archivedSources.size(),
                    AsciiUi.FG_MUTED, 12.5f, true));
            liveListHost.addView(archHdr);

            if (showArchivedLive) {
                for (JSONObject src : archivedSources) {
                    renderLiveSourceGroup(src, true, searching);
                }
            }
        }
    }

    private boolean renderLiveSourceGroup(JSONObject src, boolean isArchived, boolean searching) {
        final String srcId = src.optString("id", "");
        final String kind = src.optString("kind", "");
        final String label = src.optString("label", srcId);
        final String subtitle = src.optString("subtitle", "");
        final boolean isActive = src.optBoolean("is_active", false);
        final int activeCount = src.optInt("active_count", 0);
        final double aggTokS = src.optDouble("agg_tok_s", 0.0);
        JSONArray allItems = src.optJSONArray("items");

        List<JSONObject> matchingItems = new ArrayList<>();
        boolean sourceMatches = !searching
                || label.toLowerCase(Locale.US).contains(liveSearchQuery)
                || kind.toLowerCase(Locale.US).contains(liveSearchQuery)
                || subtitle.toLowerCase(Locale.US).contains(liveSearchQuery);

        if (allItems != null) {
            for (int i = 0; i < allItems.length(); i++) {
                JSONObject it = allItems.optJSONObject(i);
                if (it == null) continue;
                if (!searching || sourceMatches || itemMatchesQuery(it, liveSearchQuery)) {
                    matchingItems.add(it);
                }
            }
        }
        if (searching && !sourceMatches && matchingItems.isEmpty()) {
            return false;
        }

        boolean isOpen;
        if (searching) {
            isOpen = true;
        } else if (sourceOpenState.containsKey(srcId)) {
            isOpen = Boolean.TRUE.equals(sourceOpenState.get(srcId));
        } else {
            isOpen = !isArchived && isActive;
        }

        // Parent row
        LinearLayout parentRow = new LinearLayout(ctx);
        parentRow.setOrientation(LinearLayout.HORIZONTAL);
        parentRow.setGravity(Gravity.CENTER_VERTICAL);
        parentRow.setPadding(dp(2), dp(8), dp(2), dp(8));
        parentRow.setClickable(true);
        parentRow.setOnClickListener(v -> {
            sourceOpenState.put(srcId, !isOpen);
            renderLiveList();
        });

        LinearLayout infoCol = new LinearLayout(ctx);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        SpannableStringBuilder titleSsb = new SpannableStringBuilder();
        String fold = isOpen ? "▾ " : "▸ ";
        String mark = isArchived ? "[~]" : (isActive ? "[*]" : "[ ]");
        int markCol = isArchived ? AsciiUi.FG_MUTED : (isActive ? AsciiUi.FG_GREEN : AsciiUi.FG_MUTED);
        appendSpan(titleSsb, fold, AsciiUi.FG_ACCENT, false);
        appendSpan(titleSsb, mark + " ", markCol, isActive && !isArchived);
        if (!kind.isEmpty()) {
            appendSpan(titleSsb, kind + " ", isArchived ? AsciiUi.FG_MUTED : AsciiUi.FG_ACCENT, true);
        }
        appendSpan(titleSsb, label, isArchived ? AsciiUi.FG_MUTED : (isActive ? AsciiUi.FG_WHITE : AsciiUi.FG_TEXT), isActive && !isArchived);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(titleSsb);
        titleTv.setTypeface(Typeface.MONOSPACE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        titleTv.setSingleLine(true);
        infoCol.addView(titleTv);

        StringBuilder sub = new StringBuilder();
        if (!subtitle.isEmpty()) sub.append(subtitle);
        if (activeCount > 0) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(activeCount).append(" active");
        }
        if (aggTokS > 0.1) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(String.format(Locale.US, "%.1ft/s", aggTokS));
        }
        if (allItems != null && allItems.length() > 0) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(allItems.length()).append(allItems.length() == 1 ? " slot" : " slots");
        }
        if (sub.length() > 0) {
            TextView subTv = AsciiUi.monoText(ctx, "    " + sub, AsciiUi.FG_MUTED, 11f, false);
            subTv.setSingleLine(true);
            infoCol.addView(subTv);
        }
        parentRow.addView(infoCol);

        TextView logBtn = AsciiUi.flatButton(
                ctx, "log", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                10.5f, 7, 3, () -> openSourceLog(srcId));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lbLp.leftMargin = dp(4);
        logBtn.setLayoutParams(lbLp);
        parentRow.addView(logBtn);

        TextView archBtn = AsciiUi.flatButton(
                ctx, isArchived ? "unarch" : "arch",
                isArchived ? AsciiUi.FG_GREEN : AsciiUi.FG_ACCENT,
                AsciiUi.FG_ACCENT, false,
                10.5f, 7, 3, () -> sendExpMut(makeObj("ArchiveLive", "source_id", srcId, "archived", !isArchived)));
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.leftMargin = dp(4);
        archBtn.setLayoutParams(abLp);
        parentRow.addView(archBtn);

        liveListHost.addView(parentRow);

        // Child slot rows
        if (isOpen) {
            if (matchingItems.isEmpty()) {
                TextView empty = AsciiUi.monoText(ctx, "    (no slots yet)", AsciiUi.FG_MUTED, 11.5f, false);
                empty.setPadding(dp(6), dp(2), 0, dp(6));
                liveListHost.addView(empty);
            } else {
                for (JSONObject it : matchingItems) {
                    liveListHost.addView(makeLiveChildRow(srcId, it, isArchived));
                }
            }
        }

        liveListHost.addView(AsciiUi.hRule(ctx, AsciiUi.BG_INSET));
        return true;
    }

    private boolean itemMatchesQuery(JSONObject it, String q) {
        return it.optString("title", "").toLowerCase(Locale.US).contains(q)
                || it.optString("task_id", "").toLowerCase(Locale.US).contains(q)
                || it.optString("subtitle", "").toLowerCase(Locale.US).contains(q)
                || it.optString("phase_word", "").toLowerCase(Locale.US).contains(q);
    }

    private View makeLiveChildRow(String srcId, JSONObject it, boolean isArchived) {
        final String itemId = it.optString("id", "");
        String title = it.optString("title", "");
        if (title.isEmpty()) title = it.optString("task_id", itemId);
        String mark = canonicalStatusMark(it.optString("phase_mark", "[ ]"));
        String phaseWord = it.optString("phase_word", "");
        boolean isLive = it.optBoolean("is_live", false);
        int turn = it.optInt("turn", 0);
        long promptToks = it.optLong("prompt_toks", 0);
        long genToks = it.optLong("gen_toks", 0);
        double tokS = it.optDouble("tok_s", 0.0);

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int markCol = isArchived ? AsciiUi.FG_MUTED : AsciiUi.markColor(mark);
        appendSpan(ssb, "  " + mark + " ", markCol, isLive && !isArchived);
        appendSpan(ssb, clip(title, 34), isArchived ? AsciiUi.FG_MUTED : (isLive ? AsciiUi.FG_WHITE : AsciiUi.FG_TEXT), isLive && !isArchived);

        StringBuilder meta = new StringBuilder();
        if (!phaseWord.isEmpty()) meta.append(" · ").append(phaseWord);
        if (turn > 0) meta.append(" · T").append(turn);
        if (promptToks > 0 || genToks > 0) {
            meta.append(" · ").append(shortK(promptToks)).append("→").append(shortK(genToks)).append("t");
        }
        if (tokS > 0.1) {
            meta.append(" · ").append(String.format(Locale.US, "%.1ft/s", tokS));
        }
        appendSpan(ssb, meta.toString(), AsciiUi.FG_MUTED, false);

        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(dp(8), dp(7), dp(4), dp(7));
        tv.setLineSpacing(0f, 1.2f);
        final String itemTitle = title;
        tv.setClickable(true);
        tv.setOnClickListener(v -> openLiveDetail(srcId, itemId, itemTitle, isLive));
        return tv;
    }

    // ------------------------------------------------------------------ Live Chat Drill-Down

    private void openLiveDetail(String sourceId, String itemId, String title, boolean isLive) {
        openLiveSourceId = sourceId;
        openLiveItemId = itemId;
        openLiveItemIsLive = isLive;
        lastLiveDetail = null;
        chatFollow = true;
        chatTurnThoughtOverride.clear();
        chatExpandedTools.clear();
        updateChatToggleBtns();

        liveChatTitle.setText(title);
        liveChatSub.setText("loading live turns…");
        liveChatBody.removeAllViews();
        liveChatBody.addView(AsciiUi.monoText(ctx, "loading generation…", AsciiUi.FG_MUTED, 12.5f, false));

        setUiMode(UI_LIVE_CHAT);
        requestLiveDetail(sourceId, itemId);
        if (tabVisible && isLive) {
            handler.removeCallbacks(liveDetailPollTick);
            handler.postDelayed(liveDetailPollTick, 1500);
        }
    }

    private void closeLiveDetail() {
        openLiveSourceId = null;
        openLiveItemId = null;
        openLiveItemIsLive = false;
        lastLiveDetail = null;
        handler.removeCallbacks(liveDetailPollTick);
        setUiMode(UI_MAIN);
    }

    private void updateChatToggleBtns() {
        AsciiUi.styleFlatButton(ctx, chatThinkBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, chatExpandAllThoughts);
        AsciiUi.styleFlatButton(ctx, chatToolOutBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, chatExpandAllToolOut);
        AsciiUi.styleFlatButton(ctx, chatFollowBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, chatFollow);
        chatRawBtn.setText(chatRawMode ? "md" : "raw");
        AsciiUi.styleFlatButton(ctx, chatRawBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, chatRawMode);
    }

    private void renderLiveDetail() {
        if (lastLiveDetail == null) return;
        JSONObject item = lastLiveDetail.optJSONObject("item");
        if (item == null) return;

        String title = item.optString("title", "");
        if (title.isEmpty()) title = item.optString("task_id", openLiveItemId);
        String mark = canonicalStatusMark(item.optString("phase_mark", "[ ]"));
        String phaseWord = item.optString("phase_word", "");
        int turnNum = item.optInt("turn", 0);
        long promptToks = item.optLong("prompt_toks", 0);
        long genToks = item.optLong("gen_toks", 0);
        double tokS = item.optDouble("tok_s", 0.0);

        liveChatTitle.setText(mark + " " + title);
        liveChatTitle.setTextColor(AsciiUi.markColor(mark));

        StringBuilder sub = new StringBuilder();
        sub.append(phaseWord);
        if (turnNum > 0) sub.append(" · T").append(turnNum);
        sub.append(" · ").append(shortK(promptToks)).append("→").append(shortK(genToks)).append("t");
        if (tokS > 0.1) sub.append(" · ").append(String.format(Locale.US, "%.1ft/s", tokS));
        liveChatSub.setText(sub.toString());

        liveChatBody.removeAllViews();
        JSONArray turns = item.optJSONArray("turns");
        if (turns == null || turns.length() == 0) {
            liveChatBody.addView(AsciiUi.monoText(ctx, "waiting for tokens…", AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            for (int i = 0; i < turns.length(); i++) {
                JSONObject t = turns.optJSONObject(i);
                if (t == null) continue;
                renderLiveTurn(t, i);
            }
        }

        if (!item.isNull("passed")) {
            boolean passed = item.optBoolean("passed", false);
            TextView verdict = AsciiUi.monoText(
                    ctx,
                    passed ? "[+] verdict: passed" : "[-] verdict: failed",
                    passed ? AsciiUi.FG_GREEN : AsciiUi.FG_RED,
                    13f, true);
            verdict.setPadding(0, dp(10), 0, dp(6));
            liveChatBody.addView(verdict);
        }

        if (chatFollow) {
            liveChatScroll.post(() -> liveChatScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void renderLiveTurn(JSONObject t, int idx) {
        int turn = t.optInt("turn", idx + 1);
        long pToks = t.optLong("prompt_toks", 0);
        long cached = t.optLong("cached_toks", 0);
        long gToks = t.optLong("gen_toks", 0);
        double pfMs = t.optDouble("prefill_ms", 0.0);
        double tokS = t.optDouble("tok_s", 0.0);
        double elapsedS = t.optDouble("elapsed_s", 0.0);
        String finishReason = t.optString("finish_reason", "");

        StringBuilder hdr = new StringBuilder();
        hdr.append("── turn ").append(turn);
        if (pfMs > 0.1) hdr.append(String.format(Locale.US, " · pf %.0fms", pfMs));
        if (tokS > 0.1) hdr.append(String.format(Locale.US, " · %.1ft/s", tokS));
        if (pToks > 0) {
            hdr.append(" · ").append(shortK(pToks));
            if (cached > 0) hdr.append(" (").append(shortK(cached)).append("c)");
            hdr.append("→").append(shortK(gToks)).append("t");
        }
        if (elapsedS > 0.1) hdr.append(String.format(Locale.US, " · %.1fs", elapsedS));
        if (!finishReason.isEmpty()) hdr.append(" · ").append(finishReason);
        hdr.append(" ──");

        TextView hdrTv = AsciiUi.monoText(ctx, hdr.toString(), AsciiUi.FG_ACCENT, 11f, false);
        hdrTv.setPadding(0, idx == 0 ? 0 : dp(10), 0, dp(5));
        liveChatBody.addView(hdrTv);

        // Collapsible thought accordion
        String reasoning = AsciiUi.stripAnsi(t.optString("reasoning", "")).trim();
        if (!reasoning.isEmpty()) {
            boolean expanded = chatTurnThoughtOverride.containsKey(turn)
                    ? Boolean.TRUE.equals(chatTurnThoughtOverride.get(turn))
                    : chatExpandAllThoughts;
            int estTok = Math.max(1, Math.round(reasoning.length() / 3.8f));
            TextView thToggle = AsciiUi.monoText(
                    ctx,
                    "  " + (expanded ? "▾" : "▸") + " thought (~" + estTok + " tok)",
                    AsciiUi.FG_ACCENT, 12f, false);
            thToggle.setPadding(0, dp(3), 0, dp(3));
            thToggle.setClickable(true);
            thToggle.setOnClickListener(v -> {
                chatTurnThoughtOverride.put(turn, !expanded);
                renderLiveDetail();
            });
            liveChatBody.addView(thToggle);

            if (expanded) {
                TextView thBody = AsciiUi.monoText(ctx, reasoning, AsciiUi.FG_MUTED, 12f, false);
                thBody.setPadding(dp(12), dp(2), 0, dp(6));
                thBody.setLineSpacing(0f, 1.25f);
                thBody.setTextIsSelectable(true);
                liveChatBody.addView(thBody);
            }
        }

        // Assistant content (`s0ma>`)
        String content = AsciiUi.stripAnsi(t.optString("content", "")).trim();
        if (!content.isEmpty()) {
            TextView s0maHdr = AsciiUi.monoText(ctx, "s0ma>", AsciiUi.FG_GREEN, 13f, true);
            s0maHdr.setPadding(0, dp(3), 0, dp(3));
            liveChatBody.addView(s0maHdr);

            if (chatRawMode) {
                TextView rawTv = AsciiUi.monoText(ctx, content, AsciiUi.FG_TEXT, 12.5f, false);
                rawTv.setLineSpacing(0f, 1.28f);
                rawTv.setTextIsSelectable(true);
                rawTv.setPadding(0, 0, 0, dp(6));
                liveChatBody.addView(rawTv);
            } else {
                LinearLayout mdHost = new LinearLayout(ctx);
                mdHost.setOrientation(LinearLayout.VERTICAL);
                mdHost.setPadding(0, 0, 0, dp(4));
                MarkdownView.renderInto(ctx, mdHost, content);
                liveChatBody.addView(mdHost);
            }
        }

        // Tool calls
        JSONArray calls = t.optJSONArray("tool_calls");
        if (calls != null) {
            for (int c = 0; c < calls.length(); c++) {
                JSONObject tc = calls.optJSONObject(c);
                if (tc == null) continue;
                String name = tc.optString("name", "tool");
                String args = tc.optString("arguments", "").trim();
                final String key = "tc:" + turn + ":" + c;
                boolean expanded = chatExpandedTools.contains(key);

                TextView tcHdr = AsciiUi.monoText(
                        ctx,
                        "  " + (expanded ? "▾" : "▸") + " [*] tool · " + name,
                        AsciiUi.FG_ACCENT, 12f, false);
                tcHdr.setPadding(0, dp(3), 0, dp(3));
                tcHdr.setClickable(true);
                tcHdr.setOnClickListener(v -> {
                    if (chatExpandedTools.contains(key)) chatExpandedTools.remove(key);
                    else chatExpandedTools.add(key);
                    renderLiveDetail();
                });
                liveChatBody.addView(tcHdr);

                if (expanded && !args.isEmpty()) {
                    TextView aTv = AsciiUi.monoText(ctx, args, AsciiUi.FG_MUTED, 11.5f, false);
                    aTv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
                    aTv.setPadding(dp(8), dp(5), dp(8), dp(5));
                    aTv.setTextIsSelectable(true);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.leftMargin = dp(10);
                    lp.bottomMargin = dp(5);
                    aTv.setLayoutParams(lp);
                    liveChatBody.addView(aTv);
                }
            }
        }

        // Tool results
        JSONArray results = t.optJSONArray("tool_results");
        if (results != null) {
            for (int r = 0; r < results.length(); r++) {
                JSONObject tr = results.optJSONObject(r);
                if (tr == null) continue;
                String name = tr.optString("name", "tool");
                String output = AsciiUi.stripAnsi(tr.optString("output", "")).trim();
                double execS = tr.optDouble("exec_s", 0.0);
                boolean isErr = tr.optBoolean("is_error", false);
                final String key = "tr:" + turn + ":" + r;
                boolean expanded = chatExpandedTools.contains(key) ^ chatExpandAllToolOut;

                String mark = isErr ? "[-]" : "[+]";
                String lbl = "  " + (expanded ? "▾" : "▸") + " " + mark + " " + name
                        + (execS > 0.01 ? String.format(Locale.US, " (%.1fs)", execS) : "");
                TextView trHdr = AsciiUi.monoText(ctx, lbl, isErr ? AsciiUi.FG_RED : AsciiUi.FG_MUTED, 11.5f, false);
                trHdr.setPadding(0, dp(3), 0, dp(3));
                trHdr.setClickable(true);
                trHdr.setOnClickListener(v -> {
                    if (chatExpandedTools.contains(key)) chatExpandedTools.remove(key);
                    else chatExpandedTools.add(key);
                    renderLiveDetail();
                });
                liveChatBody.addView(trHdr);

                if (expanded) {
                    TextView oTv = AsciiUi.monoText(
                            ctx,
                            output.isEmpty() ? "(empty output)" : output,
                            isErr ? AsciiUi.FG_RED : AsciiUi.FG_TEXT,
                            11.5f, false);
                    oTv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, isErr ? AsciiUi.FG_RED : AsciiUi.FG_ACCENT));
                    oTv.setPadding(dp(8), dp(5), dp(8), dp(5));
                    oTv.setTextIsSelectable(true);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.leftMargin = dp(10);
                    lp.bottomMargin = dp(6);
                    oTv.setLayoutParams(lp);
                    liveChatBody.addView(oTv);
                }
            }
        }

        // Turn error
        String err = AsciiUi.stripAnsi(t.optString("error", "")).trim();
        if (!err.isEmpty()) {
            TextView errTv = AsciiUi.monoText(ctx, "[-] " + err, AsciiUi.FG_RED, 12f, false);
            errTv.setPadding(dp(4), dp(4), dp(4), dp(4));
            errTv.setTextIsSelectable(true);
            liveChatBody.addView(errTv);
        }
    }

    // ------------------------------------------------------------------ Source Log Drill-Down

    private void openSourceLog(String sourceId) {
        openLogSourceId = sourceId;
        setUiMode(UI_SOURCE_LOG);
        renderSourceLog();
    }

    private void closeSourceLog() {
        openLogSourceId = null;
        setUiMode(UI_MAIN);
    }

    private void renderSourceLog() {
        sourceLogActions.removeAllViews();
        sourceLogBody.removeAllViews();
        JSONObject src = findLiveSource(openLogSourceId);
        if (src == null) {
            sourceLogTitle.setText("source not found");
            sourceLogSub.setText("");
            sourceLogBody.addView(AsciiUi.monoText(ctx, "live source no longer present.", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        final String srcId = src.optString("id", "");
        String kind = src.optString("kind", "");
        String label = src.optString("label", srcId);
        String subtitle = src.optString("subtitle", "");
        boolean isActive = src.optBoolean("is_active", false);
        boolean isArchived = src.optBoolean("archived", false);
        int activeCount = src.optInt("active_count", 0);
        double aggTokS = src.optDouble("agg_tok_s", 0.0);
        final String remUrl = src.isNull("removable_url") ? "" : src.optString("removable_url", "");

        String mark = isArchived ? "[~]" : (isActive ? "[*]" : "[ ]");
        sourceLogTitle.setText(mark + " " + label);
        sourceLogTitle.setTextColor(isArchived ? AsciiUi.FG_MUTED : (isActive ? AsciiUi.FG_GREEN : AsciiUi.FG_TEXT));
        sourceLogSub.setText(kind + (subtitle.isEmpty() ? "" : " · " + subtitle));

        TextView archBtn = AsciiUi.flatButton(
                ctx, isArchived ? "unarchive" : "archive",
                AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11.5f, 10, 6, () -> sendExpMut(makeObj("ArchiveLive", "source_id", srcId, "archived", !isArchived)));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.rightMargin = dp(8);
        archBtn.setLayoutParams(aLp);
        sourceLogActions.addView(archBtn);

        if (!remUrl.isEmpty()) {
            TextView remBtn = AsciiUi.flatButton(
                    ctx, "remove url", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                    11.5f, 10, 6, () -> confirmAction("Remove remote feed '" + remUrl + "'?", () -> {
                        sendExpMut(makeObj("RemoveLiveUrl", "url", remUrl));
                        closeSourceLog();
                    }));
            sourceLogActions.addView(remBtn);
        }

        addInfoRow(sourceLogBody, "id", srcId);
        addInfoRow(sourceLogBody, "kind", kind);
        addInfoRow(sourceLogBody, "state", isArchived ? "[~] archived" : (isActive ? "[*] active (" + activeCount + ")" : "[ ] idle"));
        if (aggTokS > 0.1) addInfoRow(sourceLogBody, "speed", String.format(Locale.US, "%.1f tok/s", aggTokS));
        if (!remUrl.isEmpty()) addInfoRow(sourceLogBody, "url", remUrl);

        TextView tailHdr = AsciiUi.monoText(ctx, "server tail", AsciiUi.FG_GREEN, 12.5f, true);
        tailHdr.setPadding(0, dp(12), 0, dp(6));
        sourceLogBody.addView(tailHdr);

        JSONArray tail = src.optJSONArray("server_tail");
        if (tail == null || tail.length() == 0) {
            sourceLogBody.addView(AsciiUi.monoText(ctx, "(no server log lines)", AsciiUi.FG_MUTED, 12f, false));
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tail.length(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(AsciiUi.stripAnsi(tail.optString(i, "")));
            }
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
            TextView tv = AsciiUi.monoText(ctx, sb.toString(), AsciiUi.FG_TEXT, 11.5f, false);
            tv.setPadding(dp(8), dp(7), dp(8), dp(7));
            tv.setLineSpacing(0f, 1.24f);
            tv.setTextIsSelectable(true);
            hsv.addView(tv);
            sourceLogBody.addView(hsv);
        }
    }

    private JSONObject findLiveSource(String id) {
        if (lastSnapshot == null || id == null) return null;
        JSONArray sources = lastSnapshot.optJSONArray("live_sources");
        if (sources == null) return null;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s != null && id.equals(s.optString("id", ""))) return s;
        }
        return null;
    }

    // ------------------------------------------------------------------ Mode 1: Tree

    private void ensureExperimentAndTrialSelection() {
        if (lastSnapshot == null) return;
        JSONArray exps = lastSnapshot.optJSONArray("experiments");
        if (exps == null || exps.length() == 0) {
            selectedExpName = null;
            selectedTrialId = null;
            return;
        }
        JSONObject foundExp = findSelectedExperiment();
        if (foundExp == null) {
            foundExp = exps.optJSONObject(0);
            selectedExpName = foundExp != null ? foundExp.optString("name", null) : null;
            selectedTrialId = null;
        }
        if (foundExp != null) {
            JSONArray trials = foundExp.optJSONArray("trials");
            if (trials == null || trials.length() == 0) {
                selectedTrialId = null;
            } else if (findTrialIn(foundExp, selectedTrialId) == null) {
                // Default to latest non-archived trial (or first trial)
                String pick = null;
                for (int i = trials.length() - 1; i >= 0; i--) {
                    JSONObject t = trials.optJSONObject(i);
                    if (t != null && !t.optBoolean("archived", false)) {
                        pick = t.optString("id", null);
                        break;
                    }
                }
                if (pick == null) {
                    JSONObject t0 = trials.optJSONObject(0);
                    pick = t0 != null ? t0.optString("id", null) : null;
                }
                selectedTrialId = pick;
            }
        }
    }

    private JSONObject findSelectedExperiment() {
        if (lastSnapshot == null || selectedExpName == null) return null;
        JSONArray exps = lastSnapshot.optJSONArray("experiments");
        if (exps == null) return null;
        for (int i = 0; i < exps.length(); i++) {
            JSONObject e = exps.optJSONObject(i);
            if (e != null && selectedExpName.equals(e.optString("name", ""))) return e;
        }
        return null;
    }

    private JSONObject findTrialIn(JSONObject exp, String trialId) {
        if (exp == null || trialId == null) return null;
        JSONArray trials = exp.optJSONArray("trials");
        if (trials == null) return null;
        for (int i = 0; i < trials.length(); i++) {
            JSONObject t = trials.optJSONObject(i);
            if (t != null && trialId.equals(t.optString("id", ""))) return t;
        }
        return null;
    }

    private void renderTreeMode() {
        treeBody.removeAllViews();
        treeActionBar.removeAllViews();

        if (lastSnapshot == null) {
            treeBody.addView(AsciiUi.monoText(ctx, "loading experiments…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        // Proposed benchmark suites banner (even if no experiments yet)
        JSONArray suites = lastSnapshot.optJSONArray("suites");
        if (suites != null && suites.length() > 0) {
            List<JSONObject> proposedSuites = new ArrayList<>();
            for (int i = 0; i < suites.length(); i++) {
                JSONObject st = suites.optJSONObject(i);
                if (st != null && "proposed".equalsIgnoreCase(st.optString("status", ""))) {
                    proposedSuites.add(st);
                }
            }
            if (!proposedSuites.isEmpty()) {
                for (JSONObject st : proposedSuites) {
                    treeBody.addView(makeProposedSuiteBanner(st));
                }
            }
        }

        JSONArray exps = lastSnapshot.optJSONArray("experiments");
        if (exps == null || exps.length() == 0) {
            treeBody.addView(AsciiUi.monoText(
                    ctx,
                    "no experiments yet.\n\nuse `live` tab to monitor active runs, or ask s0ma to propose an experiment.",
                    AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        // Experiment switcher pills (when > 1 experiment)
        if (exps.length() > 1) {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < exps.length(); i++) {
                JSONObject e = exps.optJSONObject(i);
                if (e == null) continue;
                final String name = e.optString("name", "");
                boolean sel = name.equals(selectedExpName);
                boolean proposed = "proposed".equalsIgnoreCase(e.optString("status", ""));
                String lbl = (proposed ? "[?] " : "") + name;
                TextView pill = AsciiUi.statefulButton(
                        ctx, lbl, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, sel,
                        11.5f, 9, 5, () -> {
                            selectedExpName = name;
                            selectedTrialId = null;
                            selectedBenchKey = null;
                            ensureExperimentAndTrialSelection();
                            renderTreeMode();
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < exps.length() - 1) lp.rightMargin = dp(6);
                pill.setLayoutParams(lp);
                row.addView(pill);
            }
            hsv.addView(row);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.bottomMargin = dp(8);
            hsv.setLayoutParams(hLp);
            treeBody.addView(hsv);
        }

        JSONObject exp = findSelectedExperiment();
        if (exp == null) return;

        final String expName = exp.optString("name", "");
        String title = exp.optString("title", expName);
        String status = exp.optString("status", "");
        String goal = exp.optString("goal", "");
        String target = exp.optString("target", "");
        String gate = exp.optString("gate", "");
        String project = exp.isNull("project") ? "" : exp.optString("project", "");

        // Proposed experiment approval banner
        if ("proposed".equalsIgnoreCase(status)) {
            LinearLayout banner = new LinearLayout(ctx);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_GREEN));
            banner.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.bottomMargin = dp(8);
            banner.setLayoutParams(bLp);

            TextView msg = AsciiUi.monoText(ctx, "[!] proposed experiment: " + expName, AsciiUi.FG_GREEN, 12f, true);
            msg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            banner.addView(msg);

            banner.addView(AsciiUi.flatButton(
                    ctx, "Approve", AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, true,
                    11.5f, 10, 5, () -> sendExpMut(makeObj("ApproveExperiment", "experiment", expName))));
            treeBody.addView(banner);
        }

        // Experiment header
        TextView expHdr = AsciiUi.monoText(ctx, expName + " · " + status, AsciiUi.FG_GREEN, 13.5f, true);
        treeBody.addView(expHdr);
        if (!title.isEmpty() && !title.equals(expName)) {
            TextView tTv = AsciiUi.monoText(ctx, title, AsciiUi.FG_WHITE, 12.5f, false);
            tTv.setPadding(0, dp(2), 0, dp(2));
            treeBody.addView(tTv);
        }
        StringBuilder meta = new StringBuilder();
        if (!target.isEmpty()) meta.append(target);
        if (!gate.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append("gate:").append(gate);
        }
        if (!project.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append("proj:").append(project);
        }
        if (meta.length() > 0) {
            treeBody.addView(AsciiUi.monoText(ctx, meta.toString(), AsciiUi.FG_ACCENT, 11.5f, false));
        }
        if (!goal.isEmpty()) {
            TextView gTv = AsciiUi.monoText(ctx, goal, AsciiUi.FG_MUTED, 11.5f, false);
            gTv.setPadding(0, dp(2), 0, dp(6));
            treeBody.addView(gTv);
        }
        treeBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // Trials list
        JSONArray trials = exp.optJSONArray("trials");
        List<JSONObject> activeTrials = new ArrayList<>();
        List<JSONObject> archivedTrials = new ArrayList<>();
        if (trials != null) {
            for (int i = 0; i < trials.length(); i++) {
                JSONObject t = trials.optJSONObject(i);
                if (t == null) continue;
                if (t.optBoolean("archived", false)) archivedTrials.add(t);
                else activeTrials.add(t);
            }
        }

        if (activeTrials.isEmpty() && archivedTrials.isEmpty()) {
            TextView nt = AsciiUi.monoText(ctx, "no trials yet.", AsciiUi.FG_MUTED, 12.5f, false);
            nt.setPadding(0, dp(8), 0, dp(8));
            treeBody.addView(nt);
            return;
        }

        for (JSONObject t : activeTrials) {
            treeBody.addView(makeTrialRow(t, false));
        }

        if (!archivedTrials.isEmpty()) {
            LinearLayout archRow = new LinearLayout(ctx);
            archRow.setOrientation(LinearLayout.HORIZONTAL);
            archRow.setPadding(dp(2), dp(8), dp(2), dp(6));
            archRow.setClickable(true);
            archRow.setOnClickListener(v -> {
                showArchivedTrials = !showArchivedTrials;
                renderTreeMode();
            });
            archRow.addView(AsciiUi.monoText(
                    ctx,
                    (showArchivedTrials ? "▾" : "▸") + " [~] archive  " + archivedTrials.size(),
                    AsciiUi.FG_MUTED, 12f, true));
            treeBody.addView(archRow);

            if (showArchivedTrials) {
                for (JSONObject t : archivedTrials) {
                    treeBody.addView(makeTrialRow(t, true));
                }
            }
        }

        // Selected trial detail panel
        JSONObject selTrial = findTrialIn(exp, selectedTrialId);
        if (selTrial != null) {
            LinearLayout div = new LinearLayout(ctx);
            div.setPadding(0, dp(10), 0, dp(8));
            div.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
            treeBody.addView(div);
            renderTrialDetail(expName, selTrial);
            renderTrialActions(expName, selTrial);
        }
    }

    private View makeProposedSuiteBanner(JSONObject st) {
        final String project = st.optString("project", "");
        String goal = st.optString("goal", "");
        int count = st.optInt("benchmark_count", 0);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_BLUE));
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(AsciiUi.monoText(
                ctx, "[!] suite: " + project + " (" + count + " benches)", AsciiUi.FG_BLUE, 12f, true));
        if (!goal.isEmpty()) {
            col.addView(AsciiUi.monoText(ctx, clip(goal, 80), AsciiUi.FG_TEXT, 11.5f, false));
        }
        box.addView(col);

        box.addView(AsciiUi.flatButton(
                ctx, "Approve", AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, true,
                11.5f, 10, 5, () -> sendExpMut(makeObj("ApproveSuite", "project", project))));
        return box;
    }

    private View makeTrialRow(JSONObject t, boolean isArchived) {
        final String tid = t.optString("id", "");
        int depth = t.optInt("depth", 0);
        String title = t.optString("title", "");
        String statusMark = canonicalStatusMark(t.optString("status_mark", "[ ]"));
        String review = t.optString("review", "unreviewed");
        String reviewMark = canonicalReviewMark(review, t.optString("review_mark", ""));
        boolean sel = tid.equals(selectedTrialId);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(sel ? AsciiUi.BG_INSET : AsciiUi.BG_TERM);
        row.setPadding(dp(4 + Math.min(depth, 5) * 14), dp(8), dp(4), dp(8));
        row.setClickable(true);
        row.setOnClickListener(v -> {
            selectedTrialId = tid;
            selectedBenchKey = null;
            benchSampleIdx = 0;
            renderTreeMode();
        });

        SpannableStringBuilder left = new SpannableStringBuilder();
        if (sel) appendSpan(left, "> ", AsciiUi.FG_GREEN, true);
        if (isArchived) {
            appendSpan(left, "[~] ", AsciiUi.FG_MUTED, false);
        } else {
            appendSpan(left, statusMark + " ", AsciiUi.markColor(statusMark), true);
        }
        appendSpan(left, tid, isArchived ? AsciiUi.FG_MUTED : (sel ? AsciiUi.FG_GREEN : AsciiUi.FG_WHITE), true);
        if (!title.isEmpty()) {
            appendSpan(left, " " + clip(title, 26), isArchived ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT, false);
        }

        TextView leftTv = new TextView(ctx);
        leftTv.setText(left);
        leftTv.setTypeface(Typeface.MONOSPACE);
        leftTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        leftTv.setSingleLine(true);
        leftTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(leftTv);

        SpannableStringBuilder right = new SpannableStringBuilder();
        if (!t.isNull("score")) {
            double sc = t.optDouble("score", 0.0);
            appendSpan(right, formatScore(sc), isArchived ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT, true);
        }
        if (!t.isNull("delta")) {
            double d = t.optDouble("delta", 0.0);
            String dStr = (d >= 0 ? " +" : " ") + formatScore(d);
            int dCol = isArchived ? AsciiUi.FG_MUTED : (d > 0.0001 ? AsciiUi.FG_GREEN : (d < -0.0001 ? AsciiUi.FG_RED : AsciiUi.FG_MUTED));
            appendSpan(right, dStr, dCol, false);
        }
        if (!reviewMark.isEmpty() && !isArchived) {
            appendSpan(right, " " + reviewMark, "incumbent".equalsIgnoreCase(review) ? AsciiUi.FG_GREEN : AsciiUi.markColor(reviewMark), false);
        }
        long dur = t.optLong("duration_secs", 0);
        if (dur > 0) {
            appendSpan(right, " " + formatDuration(dur), AsciiUi.FG_MUTED, false);
        }

        TextView rightTv = new TextView(ctx);
        rightTv.setText(right);
        rightTv.setTypeface(Typeface.MONOSPACE);
        rightTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        rightTv.setSingleLine(true);
        rightTv.setPadding(dp(6), 0, 0, 0);
        row.addView(rightTv);

        return row;
    }

    private void renderTrialDetail(String expName, JSONObject t) {
        String tid = t.optString("id", "");
        String title = t.optString("title", "");
        String status = t.optString("status", "");
        String review = t.optString("review", "unreviewed");
        String parentId = t.isNull("parent_id") ? "" : t.optString("parent_id", "");
        String hyp = t.optString("hypothesis", "").trim();
        String ablation = t.optString("ablation_var", "").trim();
        String lastErr = t.isNull("last_error") ? "" : t.optString("last_error", "").trim();

        treeBody.addView(AsciiUi.monoText(
                ctx,
                tid + " · " + status + " · " + review + (parentId.isEmpty() ? "" : " · parent:" + parentId),
                AsciiUi.FG_GREEN, 12.5f, true));
        if (!title.isEmpty()) {
            TextView tv = AsciiUi.monoText(ctx, title, AsciiUi.FG_WHITE, 12.5f, false);
            tv.setPadding(0, dp(3), 0, dp(4));
            tv.setTextIsSelectable(true);
            treeBody.addView(tv);
        }
        if (!ablation.isEmpty()) addInfoRow(treeBody, "ablation", ablation);
        if (!hyp.isEmpty()) addInfoRow(treeBody, "hypothesis", hyp);
        if (!lastErr.isEmpty()) {
            TextView eTv = AsciiUi.monoText(ctx, "[-] error: " + lastErr, AsciiUi.FG_RED, 12f, false);
            eTv.setPadding(0, dp(4), 0, dp(4));
            eTv.setTextIsSelectable(true);
            treeBody.addView(eTv);
        }

        // Benchmark scores (clickable pills -> jump to bench mode)
        JSONArray bScores = t.optJSONArray("bench_scores");
        JSONArray bKeys = t.optJSONArray("bench_keys");
        Set<String> availableKeys = new HashSet<>();
        if (bKeys != null) {
            for (int i = 0; i < bKeys.length(); i++) {
                availableKeys.add(bKeys.optString(i, ""));
            }
        }
        if (bScores != null && bScores.length() > 0) {
            TextView bh = AsciiUi.monoText(ctx, "benchmarks", AsciiUi.FG_ACCENT, 11.5f, true);
            bh.setPadding(0, dp(8), 0, dp(4));
            treeBody.addView(bh);

            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < bScores.length(); i++) {
                JSONObject bs = bScores.optJSONObject(i);
                if (bs == null) continue;
                final String bName = bs.optString("name", "");
                double score = bs.optDouble("score", 0.0);
                boolean hasFile = availableKeys.contains(bName);
                TextView pill = AsciiUi.flatButton(
                        ctx,
                        bName + " " + formatScore(score),
                        hasFile ? AsciiUi.FG_GREEN : AsciiUi.FG_TEXT,
                        AsciiUi.FG_ACCENT, false,
                        11.5f, 8, 4, () -> {
                            selectedBenchKey = bName;
                            benchSampleIdx = 0;
                            selectMode(MODE_BENCH, true);
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < bScores.length() - 1) lp.rightMargin = dp(6);
                pill.setLayoutParams(lp);
                row.addView(pill);
            }
            hsv.addView(row);
            treeBody.addView(hsv);
        }

        // Sparklines
        JSONArray sparks = t.optJSONArray("sparklines");
        if (sparks != null && sparks.length() > 0) {
            TextView sh = AsciiUi.monoText(ctx, "curves", AsciiUi.FG_ACCENT, 11.5f, true);
            sh.setPadding(0, dp(8), 0, dp(3));
            treeBody.addView(sh);
            for (int i = 0; i < sparks.length(); i++) {
                TextView spTv = AsciiUi.monoText(ctx, sparks.optString(i, ""), AsciiUi.FG_GREEN, 11.5f, false);
                spTv.setTextIsSelectable(true);
                treeBody.addView(spTv);
            }
        }

        // Notes
        JSONArray notes = t.optJSONArray("notes");
        if (notes != null && notes.length() > 0) {
            TextView nh = AsciiUi.monoText(ctx, "notes", AsciiUi.FG_ACCENT, 11.5f, true);
            nh.setPadding(0, dp(8), 0, dp(3));
            treeBody.addView(nh);
            for (int i = 0; i < notes.length(); i++) {
                JSONObject n = notes.optJSONObject(i);
                if (n == null) continue;
                String author = n.optString("author", "");
                String text = n.optString("text", "");
                TextView nt = AsciiUi.monoText(ctx, author + ": " + text, AsciiUi.FG_TEXT, 12f, false);
                nt.setPadding(0, dp(2), 0, dp(3));
                nt.setTextIsSelectable(true);
                treeBody.addView(nt);
            }
        }
    }

    private void renderTrialActions(String expName, JSONObject t) {
        treeActionBar.removeAllViews();
        final String tid = t.optString("id", "");
        final boolean archived = t.optBoolean("archived", false);
        String status = t.optString("status", "");

        if ("proposed".equalsIgnoreCase(status)) {
            addTreeAction("approve", AsciiUi.FG_GREEN, true, () ->
                    sendExpMut(makeObj("ApproveTrial", "experiment", expName, "trial_id", tid)));
            addTreeAction("reject", AsciiUi.FG_RED, false, () ->
                    confirmAction("Reject trial " + expName + "/" + tid + "?", () ->
                            sendExpMut(makeObj("RejectTrial", "experiment", expName, "trial_id", tid))));
        } else {
            addTreeAction("approve", AsciiUi.FG_GREEN, false, () ->
                    sendExpMut(makeObj("ApproveTrial", "experiment", expName, "trial_id", tid)));
            addTreeAction("reject", AsciiUi.FG_RED, false, () ->
                    confirmAction("Reject trial " + expName + "/" + tid + "?", () ->
                            sendExpMut(makeObj("RejectTrial", "experiment", expName, "trial_id", tid))));
        }

        addTreeAction("branch", AsciiUi.FG_GREEN, false, () ->
                promptText("branch from " + tid, "hypothesis / instruction…", text ->
                        sendExpMut(makeObj("BranchTrial", "experiment", expName, "parent_id", tid, "instruction", text))));

        addTreeAction("incumbent", AsciiUi.FG_GREEN, false, () ->
                sendExpMut(makeObj("TagTrial", "experiment", expName, "trial_id", tid, "tag", "incumbent")));

        addTreeAction(archived ? "unarchive" : "archive", AsciiUi.FG_ACCENT, false, () ->
                sendExpMut(makeObj("TagTrial", "experiment", expName, "trial_id", tid,
                        "tag", archived ? "unreviewed" : "archived")));

        addTreeAction("full eval", AsciiUi.FG_GREEN, false, () ->
                confirmAction("Run full benchmark suite on " + expName + "/" + tid + "?", () ->
                        sendExpMut(makeObj("FullEval", "experiment", expName, "trial_id", tid))));

        addTreeAction("stop", AsciiUi.FG_RED, false, () ->
                confirmAction("Stop running trial " + expName + "/" + tid + "?", () ->
                        sendExpMut(makeObj("StopTrial", "experiment", expName, "trial_id", tid))));

        addTreeAction("comment", AsciiUi.FG_GREEN, false, () ->
                promptText("comment on " + tid, "operator note…", text ->
                        sendExpMut(makeObj("CommentTrial", "experiment", expName, "trial_id", tid, "text", text))));
    }

    private void addTreeAction(String label, int color, boolean inverted, Runnable onClick) {
        TextView btn = AsciiUi.flatButton(ctx, label, color, color, inverted, 11.5f, 10, 7, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        btn.setLayoutParams(lp);
        treeActionBar.addView(btn);
    }

    // ------------------------------------------------------------------ Mode 2: Bench Diff

    private void updateBenchFilterBtns() {
        for (int i = 0; i < BENCH_FILTER_KEYS.length; i++) {
            boolean sel = BENCH_FILTER_KEYS[i].equals(benchFilter);
            AsciiUi.styleFlatButton(ctx, benchFilterBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, sel);
        }
    }

    private void renderBenchMode() {
        benchKeysRow.removeAllViews();
        benchListHost.removeAllViews();

        if (selectedExpName == null || selectedTrialId == null) {
            benchSummaryTv.setText("select an experiment & trial in `tree` first.");
            benchSummaryTv.setTextColor(AsciiUi.FG_MUTED);
            return;
        }

        // Populate bench key pills from lastBenchDiff or selected trial
        JSONArray keys = lastBenchDiff != null ? lastBenchDiff.optJSONArray("bench_keys") : null;
        if (keys == null) {
            JSONObject t = findTrialIn(findSelectedExperiment(), selectedTrialId);
            if (t != null) keys = t.optJSONArray("bench_keys");
        }
        if (keys != null && keys.length() > 0) {
            for (int i = 0; i < keys.length(); i++) {
                final String k = keys.optString(i, "");
                boolean sel = k.equals(selectedBenchKey) || (selectedBenchKey == null && i == 0);
                TextView pill = AsciiUi.statefulButton(
                        ctx, k, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, sel,
                        11.5f, 9, 4, () -> {
                            selectedBenchKey = k;
                            benchSampleIdx = 0;
                            requestBenchDiff();
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < keys.length() - 1) lp.rightMargin = dp(6);
                pill.setLayoutParams(lp);
                benchKeysRow.addView(pill);
            }
        } else {
            benchKeysRow.addView(AsciiUi.monoText(
                    ctx, selectedExpName + "/" + selectedTrialId + " · no bench files",
                    AsciiUi.FG_MUTED, 11.5f, false));
        }

        if (lastBenchDiff == null) {
            benchSummaryTv.setText("loading benchmark diff…");
            benchSummaryTv.setTextColor(AsciiUi.FG_MUTED);
            return;
        }

        int total = lastBenchDiff.optInt("total", 0);
        int passed = lastBenchDiff.optInt("cand_passed", 0);
        double avg = lastBenchDiff.optDouble("cand_avg", 0.0);
        int reg = lastBenchDiff.optInt("regressed", 0);
        int imp = lastBenchDiff.optInt("improved", 0);

        SpannableStringBuilder sumSsb = new SpannableStringBuilder();
        appendSpan(sumSsb, "pass " + passed + "/" + total + " (" + formatScore(avg) + ")", AsciiUi.FG_WHITE, true);
        appendSpan(sumSsb, "  ·  ", AsciiUi.FG_ACCENT, false);
        appendSpan(sumSsb, "[-] " + reg + " reg", reg > 0 ? AsciiUi.FG_RED : AsciiUi.FG_MUTED, reg > 0);
        appendSpan(sumSsb, "  ·  ", AsciiUi.FG_ACCENT, false);
        appendSpan(sumSsb, "[+] " + imp + " imp", imp > 0 ? AsciiUi.FG_GREEN : AsciiUi.FG_MUTED, imp > 0);
        benchSummaryTv.setText(sumSsb);

        // Category breakdown (compact)
        JSONArray cats = lastBenchDiff.optJSONArray("categories");
        if (cats != null && cats.length() > 1) {
            StringBuilder csb = new StringBuilder();
            for (int i = 0; i < cats.length(); i++) {
                JSONObject c = cats.optJSONObject(i);
                if (c == null) continue;
                if (i > 0) csb.append("  ·  ");
                csb.append(c.optString("category", "")).append(" ")
                        .append(c.optInt("cand_pass", 0)).append("/").append(c.optInt("count", 0));
            }
            TextView cTv = AsciiUi.monoText(ctx, csb.toString(), AsciiUi.FG_MUTED, 11f, false);
            cTv.setPadding(dp(2), dp(2), dp(2), dp(8));
            benchListHost.addView(cTv);
        }

        JSONArray samples = lastBenchDiff.optJSONArray("samples");
        if (samples == null || samples.length() == 0) {
            benchListHost.addView(AsciiUi.monoText(ctx, "no samples match current filter.", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        for (int i = 0; i < samples.length(); i++) {
            JSONObject s = samples.optJSONObject(i);
            if (s == null) continue;
            final int sIdx = s.optInt("idx", i);
            String id = s.optString("id", "#" + sIdx);
            String cat = s.optString("category", "");
            String dMark = canonicalStatusMark(s.optString("delta_mark", "[ ]"));
            String dLbl = s.optString("delta_label", "");
            String preview = s.optString("preview", "");

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(2), dp(7), dp(2), dp(7));
            row.setClickable(true);
            row.setOnClickListener(v -> openBenchSample(sIdx));

            SpannableStringBuilder top = new SpannableStringBuilder();
            appendSpan(top, dMark + " ", AsciiUi.markColor(dMark), true);
            appendSpan(top, id, AsciiUi.FG_WHITE, true);
            if (!dLbl.isEmpty()) appendSpan(top, "  " + dLbl, AsciiUi.markColor(dMark), false);
            if (!cat.isEmpty()) appendSpan(top, "  · " + cat, AsciiUi.FG_ACCENT, false);

            TextView topTv = new TextView(ctx);
            topTv.setText(top);
            topTv.setTypeface(Typeface.MONOSPACE);
            topTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            topTv.setSingleLine(true);
            row.addView(topTv);

            if (!preview.isEmpty()) {
                TextView pTv = AsciiUi.monoText(ctx, "  " + preview, AsciiUi.FG_MUTED, 11.5f, false);
                pTv.setMaxLines(2);
                row.addView(pTv);
            }
            benchListHost.addView(row);
            benchListHost.addView(AsciiUi.hRule(ctx, AsciiUi.BG_INSET));
        }
    }

    private void openBenchSample(int idx) {
        benchSampleIdx = Math.max(0, idx);
        benchThinkExpanded = false;
        benchParentThinkExpanded = false;
        benchSampleTitle.setText("sample #" + benchSampleIdx);
        benchSampleSub.setText("loading…");
        benchSampleBody.removeAllViews();
        benchSampleBody.addView(AsciiUi.monoText(ctx, "loading sample…", AsciiUi.FG_MUTED, 12.5f, false));
        setUiMode(UI_BENCH_SAMPLE);
        requestBenchDiff();
    }

    private void closeBenchSample() {
        setUiMode(UI_MAIN);
        renderBenchMode();
    }

    private void stepBenchSample(int delta) {
        if (lastBenchDiff == null) return;
        JSONArray samples = lastBenchDiff.optJSONArray("samples");
        int count = samples != null ? samples.length() : 0;
        if (count <= 0) return;
        int next = Math.max(0, Math.min(count - 1, benchSampleIdx + delta));
        if (next != benchSampleIdx) {
            openBenchSample(next);
        }
    }

    private void renderBenchSample() {
        benchSampleBody.removeAllViews();
        if (lastBenchDiff == null) return;
        JSONObject sel = lastBenchDiff.optJSONObject("selected");
        if (sel == null) {
            benchSampleBody.addView(AsciiUi.monoText(ctx, "no sample selected.", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        String id = sel.optString("id", "#" + benchSampleIdx);
        String cat = sel.optString("category", "");
        String dMark = canonicalStatusMark(sel.optString("delta_mark", "[ ]"));
        String dLbl = sel.optString("delta_label", "");
        String prompt = AsciiUi.stripAnsi(sel.optString("prompt", "")).trim();
        String expected = AsciiUi.stripAnsi(sel.optString("expected", "")).trim();
        String think = AsciiUi.stripAnsi(sel.optString("think", "")).trim();
        String answer = AsciiUi.stripAnsi(sel.optString("answer", "")).trim();
        String reason = AsciiUi.stripAnsi(sel.optString("reason", "")).trim();
        String parentId = sel.isNull("parent_id") ? "" : sel.optString("parent_id", "");
        String parentThink = AsciiUi.stripAnsi(sel.optString("parent_think", "")).trim();
        String parentAnswer = AsciiUi.stripAnsi(sel.optString("parent_answer", "")).trim();

        JSONArray samples = lastBenchDiff.optJSONArray("samples");
        int count = samples != null ? samples.length() : 0;
        benchSampleTitle.setText(dMark + " " + id);
        benchSampleTitle.setTextColor(AsciiUi.markColor(dMark));
        benchSampleSub.setText((benchSampleIdx + 1) + "/" + count
                + (dLbl.isEmpty() ? "" : " · " + dLbl)
                + (cat.isEmpty() ? "" : " · " + cat));

        // Grader verdict banner
        TextView verdict = AsciiUi.monoText(
                ctx,
                dMark + " " + dLbl + (reason.isEmpty() ? "" : " — " + reason),
                AsciiUi.markColor(dMark), 12.5f, true);
        verdict.setPadding(0, 0, 0, dp(8));
        verdict.setTextIsSelectable(true);
        benchSampleBody.addView(verdict);

        // you> prompt
        if (!prompt.isEmpty()) {
            benchSampleBody.addView(AsciiUi.monoText(ctx, "you>", AsciiUi.FG_BLUE, 13f, true));
            TextView pTv = AsciiUi.monoText(ctx, prompt, AsciiUi.FG_WHITE, 12.5f, false);
            pTv.setLineSpacing(0f, 1.28f);
            pTv.setPadding(0, dp(3), 0, dp(10));
            pTv.setTextIsSelectable(true);
            benchSampleBody.addView(pTv);
        }

        // s0ma> thought + MarkdownView answer
        benchSampleBody.addView(AsciiUi.monoText(ctx, "s0ma>", AsciiUi.FG_GREEN, 13f, true));
        if (!think.isEmpty()) {
            int est = Math.max(1, Math.round(think.length() / 3.8f));
            TextView thBtn = AsciiUi.monoText(
                    ctx,
                    "  " + (benchThinkExpanded ? "▾" : "▸") + " thought (~" + est + " tok)",
                    AsciiUi.FG_ACCENT, 12f, false);
            thBtn.setPadding(0, dp(3), 0, dp(4));
            thBtn.setClickable(true);
            thBtn.setOnClickListener(v -> {
                benchThinkExpanded = !benchThinkExpanded;
                renderBenchSample();
            });
            benchSampleBody.addView(thBtn);
            if (benchThinkExpanded) {
                TextView thBody = AsciiUi.monoText(ctx, think, AsciiUi.FG_MUTED, 12f, false);
                thBody.setPadding(dp(10), dp(2), 0, dp(6));
                thBody.setLineSpacing(0f, 1.25f);
                thBody.setTextIsSelectable(true);
                benchSampleBody.addView(thBody);
            }
        }
        LinearLayout ansHost = new LinearLayout(ctx);
        ansHost.setOrientation(LinearLayout.VERTICAL);
        ansHost.setPadding(0, dp(3), 0, dp(10));
        MarkdownView.renderInto(ctx, ansHost, answer);
        benchSampleBody.addView(ansHost);

        // gold> expected
        if (!expected.isEmpty()) {
            benchSampleBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
            TextView gHdr = AsciiUi.monoText(ctx, "gold>", AsciiUi.FG_ACCENT, 12.5f, true);
            gHdr.setPadding(0, dp(8), 0, dp(3));
            benchSampleBody.addView(gHdr);
            TextView gTv = AsciiUi.monoText(ctx, expected, AsciiUi.FG_TEXT, 12.5f, false);
            gTv.setLineSpacing(0f, 1.26f);
            gTv.setPadding(0, 0, 0, dp(10));
            gTv.setTextIsSelectable(true);
            benchSampleBody.addView(gTv);
        }

        // parent> diff
        if (!parentId.isEmpty() && (!parentThink.isEmpty() || !parentAnswer.isEmpty())) {
            benchSampleBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
            TextView parHdr = AsciiUi.monoText(ctx, "parent> (" + parentId + ")", AsciiUi.FG_MUTED, 12.5f, true);
            parHdr.setPadding(0, dp(8), 0, dp(3));
            benchSampleBody.addView(parHdr);

            if (!parentThink.isEmpty()) {
                int est = Math.max(1, Math.round(parentThink.length() / 3.8f));
                TextView pTh = AsciiUi.monoText(
                        ctx,
                        "  " + (benchParentThinkExpanded ? "▾" : "▸") + " parent thought (~" + est + " tok)",
                        AsciiUi.FG_MUTED, 11.5f, false);
                pTh.setPadding(0, dp(2), 0, dp(4));
                pTh.setClickable(true);
                pTh.setOnClickListener(v -> {
                    benchParentThinkExpanded = !benchParentThinkExpanded;
                    renderBenchSample();
                });
                benchSampleBody.addView(pTh);
                if (benchParentThinkExpanded) {
                    TextView ptBody = AsciiUi.monoText(ctx, parentThink, AsciiUi.FG_MUTED, 11.5f, false);
                    ptBody.setPadding(dp(10), dp(2), 0, dp(6));
                    ptBody.setTextIsSelectable(true);
                    benchSampleBody.addView(ptBody);
                }
            }

            if (!parentAnswer.isEmpty()) {
                LinearLayout parHost = new LinearLayout(ctx);
                parHost.setOrientation(LinearLayout.VERTICAL);
                parHost.setPadding(0, dp(2), 0, dp(8));
                MarkdownView.renderInto(ctx, parHost, parentAnswer);
                benchSampleBody.addView(parHost);
            }
        }
    }

    // ------------------------------------------------------------------ Mode 3: Logs & Diff

    private void renderLogsMode() {
        logsBody.removeAllViews();
        if (selectedExpName == null || selectedTrialId == null) {
            logsBody.addView(AsciiUi.monoText(ctx, "select an experiment & trial in `tree` first.", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }
        if (lastTrialLogs == null) {
            logsBody.addView(AsciiUi.monoText(ctx, "loading logs for " + selectedExpName + "/" + selectedTrialId + "…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        String exp = lastTrialLogs.optString("experiment", selectedExpName);
        String tid = lastTrialLogs.optString("trial_id", selectedTrialId);
        String commit = lastTrialLogs.optString("commit", "");
        String artifact = lastTrialLogs.optString("artifact", "");
        String immStatus = lastTrialLogs.optString("immutable_status", "");
        boolean immOk = lastTrialLogs.optBoolean("immutable_ok", true);
        String gitDiff = AsciiUi.stripAnsi(lastTrialLogs.optString("git_diff", ""));
        String runLog = AsciiUi.stripAnsi(lastTrialLogs.optString("run_log", ""));

        logsBody.addView(AsciiUi.monoText(ctx, exp + " / " + tid, AsciiUi.FG_GREEN, 13.5f, true));
        addInfoRow(logsBody, "commit", commit.isEmpty() ? "(none)" : commit);
        addInfoRow(logsBody, "artifact", artifact.isEmpty() ? "(none)" : artifact);

        LinearLayout immRow = new LinearLayout(ctx);
        immRow.setOrientation(LinearLayout.HORIZONTAL);
        immRow.setPadding(0, dp(3), 0, dp(8));
        TextView immLbl = AsciiUi.monoText(ctx, "sha256", AsciiUi.FG_MUTED, 12f, false);
        immLbl.setMinWidth(dp(74));
        immRow.addView(immLbl);
        TextView immVal = AsciiUi.monoText(ctx, immStatus.isEmpty() ? "[~] n/a" : immStatus,
                immOk ? AsciiUi.FG_GREEN : AsciiUi.FG_RED, 12f, !immOk);
        immVal.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        immRow.addView(immVal);
        logsBody.addView(immRow);

        logsBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // Colored git diff
        TextView dh = AsciiUi.monoText(ctx, "git diff", AsciiUi.FG_GREEN, 12.5f, true);
        dh.setPadding(0, dp(8), 0, dp(5));
        logsBody.addView(dh);

        if (gitDiff.trim().isEmpty()) {
            logsBody.addView(AsciiUi.monoText(ctx, "(no diff)", AsciiUi.FG_MUTED, 12f, false));
        } else {
            SpannableStringBuilder dsb = new SpannableStringBuilder();
            String[] lines = gitDiff.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                int col = AsciiUi.FG_TEXT;
                boolean bold = false;
                if (line.startsWith("+++") || line.startsWith("---")) {
                    col = AsciiUi.FG_WHITE;
                    bold = true;
                } else if (line.startsWith("+")) {
                    col = AsciiUi.FG_GREEN;
                } else if (line.startsWith("-")) {
                    col = AsciiUi.FG_RED;
                } else if (line.startsWith("@@")) {
                    col = AsciiUi.FG_BLUE;
                } else if (line.startsWith("diff ")) {
                    col = AsciiUi.FG_ACCENT;
                    bold = true;
                }
                appendSpan(dsb, line, col, bold);
                if (i < lines.length - 1) dsb.append('\n');
            }
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
            TextView diffTv = new TextView(ctx);
            diffTv.setText(dsb);
            diffTv.setTypeface(Typeface.MONOSPACE);
            diffTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            diffTv.setLineSpacing(0f, 1.22f);
            diffTv.setPadding(dp(8), dp(7), dp(8), dp(7));
            diffTv.setTextIsSelectable(true);
            hsv.addView(diffTv);
            logsBody.addView(hsv);
        }

        // run.log tail
        TextView lh = AsciiUi.monoText(ctx, "run.log", AsciiUi.FG_GREEN, 12.5f, true);
        lh.setPadding(0, dp(12), 0, dp(5));
        logsBody.addView(lh);

        if (runLog.trim().isEmpty()) {
            logsBody.addView(AsciiUi.monoText(ctx, "(no run.log output)", AsciiUi.FG_MUTED, 12f, false));
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
            TextView logTv = AsciiUi.monoText(ctx, runLog, AsciiUi.FG_TEXT, 11.5f, false);
            logTv.setLineSpacing(0f, 1.22f);
            logTv.setPadding(dp(8), dp(7), dp(8), dp(7));
            logTv.setTextIsSelectable(true);
            hsv.addView(logTv);
            logsBody.addView(hsv);
        }
    }

    // ------------------------------------------------------------------ Helpers & Dialogs

    private interface TextCallback {
        void onSubmit(String text);
    }

    private void promptText(String title, String hint, TextCallback cb) {
        Dialog dlg = new Dialog(ctx, android.R.style.Theme_Material_Dialog_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_TERM, AsciiUi.FG_GREEN));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        box.addView(AsciiUi.monoText(ctx, title, AsciiUi.FG_GREEN, 14f, true));

        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(AsciiUi.FG_MUTED);
        et.setTextColor(AsciiUi.FG_GREEN);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        et.setTypeface(Typeface.MONOSPACE);
        et.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        et.setPadding(dp(10), dp(9), dp(10), dp(9));
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setMinLines(2);
        et.setMaxLines(4);
        et.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = dp(8);
        et.setLayoutParams(eLp);
        box.addView(et);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);

        Button cancel = AsciiUi.dialogButton(ctx, "Cancel", AsciiUi.FG_ACCENT, false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancel.setLayoutParams(cLp);
        cancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(cancel);

        Button ok = AsciiUi.dialogButton(ctx, "Submit", AsciiUi.FG_GREEN, true);
        ok.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ok.setOnClickListener(v -> {
            String val = et.getText().toString().trim();
            if (val.isEmpty()) {
                host.toast("enter text first");
                return;
            }
            dlg.dismiss();
            cb.onSubmit(val);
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

    private void confirmAction(String message, Runnable onConfirm) {
        Dialog dlg = new Dialog(ctx, android.R.style.Theme_Material_Dialog_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_TERM, AsciiUi.FG_GREEN));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView tv = AsciiUi.monoText(ctx, message, AsciiUi.FG_WHITE, 13.5f, false);
        tv.setLineSpacing(0f, 1.3f);
        tv.setPadding(0, 0, 0, dp(10));
        box.addView(tv);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button cancel = AsciiUi.dialogButton(ctx, "Cancel", AsciiUi.FG_ACCENT, false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        cancel.setLayoutParams(cLp);
        cancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(cancel);

        Button ok = AsciiUi.dialogButton(ctx, "Confirm", AsciiUi.FG_GREEN, true);
        ok.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ok.setOnClickListener(v -> {
            dlg.dismiss();
            onConfirm.run();
        });
        row.addView(ok);
        box.addView(row);

        dlg.setContentView(box);
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void addInfoRow(LinearLayout parent, String label, String value) {
        if (value == null || value.isEmpty()) return;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(3));

        TextView l = AsciiUi.monoText(ctx, label, AsciiUi.FG_MUTED, 11.5f, false);
        l.setMinWidth(dp(74));
        row.addView(l);

        TextView v = AsciiUi.monoText(ctx, value, AsciiUi.FG_TEXT, 12f, false);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        v.setLineSpacing(0f, 1.24f);
        v.setTextIsSelectable(true);
        row.addView(v);
        parent.addView(row);
    }

    private static void appendSpan(SpannableStringBuilder ssb, String text, int color, boolean bold) {
        int start = ssb.length();
        ssb.append(text);
        ssb.setSpan(new ForegroundColorSpan(color), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) {
            ssb.setSpan(new StyleSpan(Typeface.BOLD), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static String canonicalStatusMark(String raw) {
        if (raw == null) return "[ ]";
        String m = raw.trim();
        switch (m) {
            case "[*]":
            case "[!]":
            case "[+]":
            case "[-]":
            case "[?]":
            case "[~]":
            case "[ ]":
                return m;
            default:
                return "[ ]";
        }
    }

    private static String canonicalReviewMark(String review, String rawMark) {
        if (rawMark != null) {
            String m = rawMark.trim();
            if ("[*]".equals(m) || "[!]".equals(m) || "[+]".equals(m)
                    || "[-]".equals(m) || "[?]".equals(m) || "[~]".equals(m) || "[ ]".equals(m)) {
                return m;
            }
        }
        if (review == null) return "";
        switch (review.toLowerCase(Locale.US)) {
            case "incumbent":
            case "useful":
                return "[+]";
            case "negative":
                return "[-]";
            case "archived":
                return "[~]";
            case "inconclusive":
            case "unreviewed":
                return "[?]";
            default:
                return "";
        }
    }

    private static String shortK(long n) {
        if (n >= 1_000_000) return String.format(Locale.US, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.US, "%.1fk", n / 1_000.0);
        return String.valueOf(n);
    }

    private static String formatScore(double v) {
        double abs = Math.abs(v);
        if (abs <= 1.0001) {
            return String.format(Locale.US, "%.1f%%", v * 100.0);
        }
        return String.format(Locale.US, "%.3f", v);
    }

    private static String formatDuration(long secs) {
        if (secs >= 3600) {
            return String.format(Locale.US, "%dh%02dm", secs / 3600, (secs % 3600) / 60);
        }
        if (secs >= 60) {
            return String.format(Locale.US, "%dm%02ds", secs / 60, secs % 60);
        }
        return secs + "s";
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    private int dp(int v) {
        return AsciiUi.dp(ctx, v);
    }

    private static final class SimpleWatcher implements TextWatcher {
        private final Runnable cb;
        SimpleWatcher(Runnable cb) { this.cb = cb; }
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable s) { cb.run(); }
    }
}
