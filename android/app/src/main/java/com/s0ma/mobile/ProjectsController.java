package com.s0ma.mobile;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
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

/**
 * Mobile-friendly flat terminal Projects tab (`Stream | Projects | Overview | Term`).
 * Mirrors s0ma's `Alt+P` Projects workflow (open / review / verification / complete / archived)
 * with list -> detail drill-down, reports, board tree (leads/findings/hints), review notes,
 * verification reports, delivered files, and full workflow stage transitions.
 */
final class ProjectsController {

    interface Host {
        void sendAction(JSONObject action, String reqKind);
        void toast(String msg);
    }

    private static final String[] STAGE_KEYS = {"open", "review", "verification", "complete", "archived"};
    private static final String[] STAGE_LABELS = {"open", "review", "verify", "done", "arch"};
    private static final String[] SECTION_KEYS = {"reports", "board", "notes", "verify", "files"};

    private final Context ctx;
    private final Host host;

    private final LinearLayout root;

    // List mode views
    private final LinearLayout listModeContainer;
    private final TextView[] stageBtns = new TextView[STAGE_KEYS.length];
    private final LinearLayout listBody;

    // Detail mode views
    private final LinearLayout detailModeContainer;
    private final TextView detailTitle;
    private final TextView detailSub;
    private final TextView[] sectionBtns = new TextView[SECTION_KEYS.length];
    private final LinearLayout detailBody;
    private final LinearLayout detailActionBar;

    // State
    private int activeStageIdx = 0;
    private int activeSectionIdx = 0;
    private JSONObject lastListJson = null;
    private String selectedBoardName = null;
    private JSONObject lastDetailJson = null;

    ProjectsController(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_TERM);

        // ── LIST MODE ──
        listModeContainer = new LinearLayout(ctx);
        listModeContainer.setOrientation(LinearLayout.VERTICAL);
        listModeContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        HorizontalScrollView stageScroll = new HorizontalScrollView(ctx);
        stageScroll.setHorizontalScrollBarEnabled(false);
        stageScroll.setBackgroundColor(AsciiUi.BG_TERM);
        stageScroll.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout stageRow = new LinearLayout(ctx);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < STAGE_KEYS.length; i++) {
            final int idx = i;
            TextView b = AsciiUi.statefulButton(
                    ctx, STAGE_LABELS[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == 0,
                    12f, 10, 6, () -> selectStage(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < STAGE_KEYS.length - 1) lp.rightMargin = dp(6);
            b.setLayoutParams(lp);
            stageBtns[i] = b;
            stageRow.addView(b);
        }
        stageScroll.addView(stageRow);
        listModeContainer.addView(stageScroll);
        listModeContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView listScroll = new ScrollView(ctx);
        listScroll.setBackgroundColor(AsciiUi.BG_TERM);
        listScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        listBody = new LinearLayout(ctx);
        listBody.setOrientation(LinearLayout.VERTICAL);
        listBody.setPadding(dp(12), dp(8), dp(12), dp(16));
        listBody.addView(AsciiUi.monoText(ctx, "loading projects…", AsciiUi.FG_MUTED, 12.5f, false));
        listScroll.addView(listBody);
        listModeContainer.addView(listScroll);

        // ── DETAIL MODE ──
        detailModeContainer = new LinearLayout(ctx);
        detailModeContainer.setOrientation(LinearLayout.VERTICAL);
        detailModeContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        detailModeContainer.setVisibility(View.GONE);

        LinearLayout detailHdr = new LinearLayout(ctx);
        detailHdr.setOrientation(LinearLayout.HORIZONTAL);
        detailHdr.setGravity(Gravity.CENTER_VERTICAL);
        detailHdr.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView backBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::closeDetail);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.rightMargin = dp(10);
        backBtn.setLayoutParams(bLp);
        detailHdr.addView(backBtn);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        detailTitle = AsciiUi.monoText(ctx, "", AsciiUi.FG_GREEN, 14f, true);
        detailTitle.setSingleLine(true);
        detailSub = AsciiUi.monoText(ctx, "", AsciiUi.FG_ACCENT, 11.5f, false);
        detailSub.setSingleLine(true);
        titleCol.addView(detailTitle);
        titleCol.addView(detailSub);
        detailHdr.addView(titleCol);

        detailModeContainer.addView(detailHdr);
        detailModeContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        HorizontalScrollView secScroll = new HorizontalScrollView(ctx);
        secScroll.setHorizontalScrollBarEnabled(false);
        secScroll.setBackgroundColor(AsciiUi.BG_TERM);
        secScroll.setPadding(dp(10), dp(6), dp(10), dp(6));

        LinearLayout secRow = new LinearLayout(ctx);
        secRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < SECTION_KEYS.length; i++) {
            final int idx = i;
            TextView b = AsciiUi.statefulButton(
                    ctx, SECTION_KEYS[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == 0,
                    11.5f, 10, 5, () -> selectSection(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < SECTION_KEYS.length - 1) lp.rightMargin = dp(6);
            b.setLayoutParams(lp);
            sectionBtns[i] = b;
            secRow.addView(b);
        }
        secScroll.addView(secRow);
        detailModeContainer.addView(secScroll);
        detailModeContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView detailScroll = new ScrollView(ctx);
        detailScroll.setBackgroundColor(AsciiUi.BG_TERM);
        detailScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        detailBody = new LinearLayout(ctx);
        detailBody.setOrientation(LinearLayout.VERTICAL);
        detailBody.setPadding(dp(12), dp(10), dp(12), dp(16));
        detailScroll.addView(detailBody);
        detailModeContainer.addView(detailScroll);

        detailModeContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        HorizontalScrollView actScroll = new HorizontalScrollView(ctx);
        actScroll.setHorizontalScrollBarEnabled(false);
        actScroll.setBackgroundColor(AsciiUi.BG_TERM);
        actScroll.setPadding(dp(10), dp(7), dp(10), dp(7));
        detailActionBar = new LinearLayout(ctx);
        detailActionBar.setOrientation(LinearLayout.HORIZONTAL);
        actScroll.addView(detailActionBar);
        detailModeContainer.addView(actScroll);

        root.addView(listModeContainer);
        root.addView(detailModeContainer);
    }

    View getView() {
        return root;
    }

    boolean isInDetail() {
        return selectedBoardName != null;
    }

    void closeDetail() {
        selectedBoardName = null;
        lastDetailJson = null;
        detailModeContainer.setVisibility(View.GONE);
        listModeContainer.setVisibility(View.VISIBLE);
        requestList();
    }

    void refreshCurrent() {
        if (selectedBoardName != null) {
            requestDetail(selectedBoardName);
        } else {
            requestList();
        }
    }

    void requestList() {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", JSONObject.NULL);
            JSONObject action = new JSONObject();
            action.put("ProjectsSnapshot", inner);
            host.sendAction(action, "projects_list");
        } catch (Exception ignored) {
        }
    }

    void requestDetail(String boardName) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            JSONObject action = new JSONObject();
            action.put("ProjectsSnapshot", inner);
            host.sendAction(action, "projects_detail");
        } catch (Exception ignored) {
        }
    }

    void handleListJson(String rawJson) {
        try {
            lastListJson = new JSONObject(rawJson);
            updateStageCounts();
            renderList();
        } catch (Exception ignored) {
        }
    }

    void handleDetailJson(String rawJson) {
        try {
            lastDetailJson = new JSONObject(rawJson);
            renderDetail();
        } catch (Exception ignored) {
        }
    }

    void handleError(String err) {
        if (selectedBoardName == null && lastListJson == null) {
            listBody.removeAllViews();
            listBody.addView(AsciiUi.monoText(
                    ctx,
                    "projects unavailable: " + err + "\n\nrestart workstation s0ma if newly updated.",
                    AsciiUi.FG_MUTED, 12.5f, false));
        }
    }

    private void selectStage(int idx) {
        activeStageIdx = idx;
        for (int i = 0; i < stageBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, stageBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == idx);
        }
        renderList();
    }

    private void selectSection(int idx) {
        activeSectionIdx = idx;
        for (int i = 0; i < sectionBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, sectionBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == idx);
        }
        renderDetailSection();
    }

    private void openBoard(String name, String stage) {
        selectedBoardName = name;
        lastDetailJson = null;
        detailTitle.setText(name);
        detailSub.setText("loading…");
        detailBody.removeAllViews();
        detailBody.addView(AsciiUi.monoText(ctx, "loading project…", AsciiUi.FG_MUTED, 12.5f, false));
        detailActionBar.removeAllViews();

        // Pick default section matching OG projects_view.rs
        if ("working".equals(stage)) activeSectionIdx = 1; // board
        else if ("verification".equals(stage)) activeSectionIdx = 3; // verify
        else activeSectionIdx = 0; // reports
        for (int i = 0; i < sectionBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, sectionBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == activeSectionIdx);
        }

        listModeContainer.setVisibility(View.GONE);
        detailModeContainer.setVisibility(View.VISIBLE);
        requestDetail(name);
    }

    private void updateStageCounts() {
        if (lastListJson == null) return;
        for (int i = 0; i < STAGE_KEYS.length; i++) {
            JSONArray arr = lastListJson.optJSONArray(STAGE_KEYS[i]);
            int n = arr != null ? arr.length() : 0;
            stageBtns[i].setText(n > 0 ? STAGE_LABELS[i] + " " + n : STAGE_LABELS[i]);
            AsciiUi.styleFlatButton(ctx, stageBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == activeStageIdx);
        }
    }

    private void renderList() {
        listBody.removeAllViews();
        if (lastListJson == null) {
            listBody.addView(AsciiUi.monoText(ctx, "loading projects…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }
        String key = STAGE_KEYS[activeStageIdx];
        JSONArray arr = lastListJson.optJSONArray(key);
        if (arr == null || arr.length() == 0) {
            listBody.addView(AsciiUi.monoText(ctx, "no projects in " + key, AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }

        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            final String name = item.optString("name", "");
            final String stage = item.optString("stage", "working");
            String title = item.optString("title", "");
            String status = item.optString("status", "");
            boolean waiting = item.optBoolean("waiting", false);
            int round = item.optInt("round", 1);
            int notes = item.optInt("notes", 0);
            int files = item.optInt("files", 0);
            int used = item.optInt("steps_used", 0);
            int budget = item.optInt("step_budget", 0);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundColor(AsciiUi.BG_TERM);
            row.setPadding(dp(2), dp(10), dp(2), dp(10));
            row.setClickable(true);
            row.setOnClickListener(v -> openBoard(name, stage));

            LinearLayout topLine = new LinearLayout(ctx);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);

            String nameDisplay = waiting ? "[!] " + name : name;
            TextView nameTv = AsciiUi.monoText(
                    ctx, nameDisplay, waiting ? AsciiUi.FG_GREEN : AsciiUi.FG_WHITE, 14f, true);
            nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            topLine.addView(nameTv);

            String rightMeta = "working".equals(stage)
                    ? used + "/" + budget + " steps"
                    : "r" + round + " · " + status.replace('_', ' ');
            topLine.addView(AsciiUi.monoText(ctx, rightMeta, AsciiUi.FG_ACCENT, 11.5f, false));
            row.addView(topLine);

            if (!title.isEmpty()) {
                TextView titleTv = AsciiUi.monoText(ctx, title, AsciiUi.FG_TEXT, 12.5f, false);
                titleTv.setPadding(0, dp(3), 0, dp(2));
                row.addView(titleTv);
            }

            StringBuilder meta = new StringBuilder();
            meta.append(status.replace('_', ' '));
            if (files > 0) meta.append(" · ").append(files).append(files == 1 ? " file" : " files");
            if (notes > 0) meta.append(" · ").append(notes).append(notes == 1 ? " note" : " notes");
            row.addView(AsciiUi.monoText(ctx, meta.toString(), AsciiUi.FG_MUTED, 11.5f, false));

            listBody.addView(row);
            listBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
        }
    }

    private void renderDetail() {
        if (lastDetailJson == null) return;
        JSONObject board = lastDetailJson.optJSONObject("board");
        JSONObject flow = lastDetailJson.optJSONObject("flow");
        if (board == null) return;

        String name = board.optString("name", selectedBoardName);
        String status = board.optString("status", "");
        String stage = flow != null ? flow.optString("stage", "working") : "working";
        int round = flow != null ? flow.optInt("round", 1) : 1;

        detailTitle.setText(name);
        detailSub.setText(stage + " · round " + round + " · " + status.replace('_', ' '));

        // Update section button counts
        JSONArray reports = flow != null ? flow.optJSONArray("reports") : null;
        JSONArray notes = lastDetailJson.optJSONArray("notes");
        JSONArray files = flow != null ? flow.optJSONArray("files") : null;
        sectionBtns[0].setText(reports != null && reports.length() > 0 ? "reports " + reports.length() : "reports");
        sectionBtns[2].setText(notes != null && notes.length() > 0 ? "notes " + notes.length() : "notes");
        sectionBtns[4].setText(files != null && files.length() > 0 ? "files " + files.length() : "files");

        renderDetailSection();
        renderDetailActions(name, stage, status, flow);
    }

    private void renderDetailSection() {
        detailBody.removeAllViews();
        if (lastDetailJson == null) return;

        JSONObject board = lastDetailJson.optJSONObject("board");
        JSONObject flow = lastDetailJson.optJSONObject("flow");
        String boardName = board != null ? board.optString("name", selectedBoardName) : selectedBoardName;

        switch (activeSectionIdx) {
            case 0: // reports
                renderReportsSection(flow);
                break;
            case 1: // board
                renderBoardSection(boardName, board);
                break;
            case 2: // notes
                renderNotesSection(boardName);
                break;
            case 3: // verify
                renderVerifySection(flow);
                break;
            case 4: // files
                renderFilesSection(flow);
                break;
            default:
                break;
        }
    }

    private void renderReportsSection(JSONObject flow) {
        JSONArray reports = flow != null ? flow.optJSONArray("reports") : null;
        if (reports == null || reports.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "no report written yet.", AsciiUi.FG_MUTED, 13f, false));
            return;
        }
        for (int i = 0; i < reports.length(); i++) {
            JSONObject r = reports.optJSONObject(i);
            if (r == null) continue;
            int round = r.optInt("round", 1);
            String at = r.optString("at", "");
            String text = AsciiUi.stripAnsi(r.optString("text", "")).trim();

            TextView hdr = AsciiUi.monoText(
                    ctx,
                    "round " + round + (at.isEmpty() ? "" : " · " + at),
                    AsciiUi.FG_GREEN, 12.5f, true);
            hdr.setPadding(0, i == 0 ? 0 : dp(12), 0, dp(6));
            detailBody.addView(hdr);

            TextView body = AsciiUi.monoText(ctx, text, AsciiUi.FG_TEXT, 13.5f, false);
            body.setLineSpacing(0f, 1.32f);
            body.setTextIsSelectable(true);
            body.setPadding(0, 0, 0, dp(10));
            detailBody.addView(body);

            if (i < reports.length() - 1) {
                detailBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
            }
        }
    }

    private void renderBoardSection(String boardName, JSONObject board) {
        if (board != null) {
            String title = board.optString("title", "");
            String goal = board.optString("goal", "");
            String origin = board.optString("origin", "");
            int used = board.optInt("steps_used", 0);
            int budget = board.optInt("step_budget", 0);

            if (!title.isEmpty()) {
                TextView t = AsciiUi.monoText(ctx, title, AsciiUi.FG_WHITE, 14f, true);
                t.setPadding(0, 0, 0, dp(6));
                detailBody.addView(t);
            }
            addLabeledText("goal", goal);
            if (!origin.isEmpty()) addLabeledText("origin", origin);
            addLabeledText("budget", used + " / " + budget + " steps");
        }

        // Hints
        detailBody.addView(sectionSubhead("hints"));
        JSONArray hints = lastDetailJson.optJSONArray("hints");
        if (hints == null || hints.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "  none", AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            for (int i = 0; i < hints.length(); i++) {
                JSONObject h = hints.optJSONObject(i);
                if (h == null) continue;
                final String hid = h.optString("id", "");
                String text = h.optString("text", "");
                boolean seen = !h.isNull("consumed_at");

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(4), 0, dp(4));

                TextView tv = AsciiUi.monoText(
                        ctx, (seen ? "· " : "* ") + text, seen ? AsciiUi.FG_TEXT : AsciiUi.FG_GREEN, 12.5f, false);
                tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                tv.setTextIsSelectable(true);
                row.addView(tv);

                TextView rm = AsciiUi.flatButton(
                        ctx, "×", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                        12f, 8, 4, () -> sendUnhint(boardName, hid));
                row.addView(rm);
                detailBody.addView(row);
            }
        }

        // Leads (intents)
        LinearLayout leadHdrRow = new LinearLayout(ctx);
        leadHdrRow.setOrientation(LinearLayout.HORIZONTAL);
        leadHdrRow.setGravity(Gravity.CENTER_VERTICAL);
        leadHdrRow.setPadding(0, dp(14), 0, dp(4));
        TextView lh = AsciiUi.monoText(ctx, "leads", AsciiUi.FG_GREEN, 13f, true);
        lh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        leadHdrRow.addView(lh);
        leadHdrRow.addView(AsciiUi.flatButton(
                ctx, "+ lead", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11.5f, 8, 4, () -> promptText("add lead", "direction to explore…", text -> sendAddLead(boardName, text))));
        detailBody.addView(leadHdrRow);

        JSONArray intents = lastDetailJson.optJSONArray("intents");
        if (intents == null || intents.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "  none", AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            for (int i = 0; i < intents.length(); i++) {
                JSONObject it = intents.optJSONObject(i);
                if (it == null) continue;
                String st = it.optString("state", "open");
                String dir = it.optString("direction", "");
                String glyph = "open".equals(st) ? "○" : ("claimed".equals(st) ? "●" : ("explored".equals(st) ? "✓" : "×"));
                int col = "open".equals(st) || "claimed".equals(st) ? AsciiUi.FG_TEXT : AsciiUi.FG_MUTED;
                TextView tv = AsciiUi.monoText(ctx, "  " + glyph + " " + dir, col, 12.5f, false);
                tv.setPadding(0, dp(3), 0, dp(3));
                tv.setLineSpacing(0f, 1.25f);
                tv.setTextIsSelectable(true);
                detailBody.addView(tv);
            }
        }

        // Findings (facts)
        detailBody.addView(sectionSubhead("findings"));
        JSONArray facts = lastDetailJson.optJSONArray("facts");
        if (facts == null || facts.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "  none yet", AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            for (int i = 0; i < facts.length(); i++) {
                JSONObject f = facts.optJSONObject(i);
                if (f == null) continue;
                String pol = f.optString("polarity", "");
                String stmt = f.optString("statement", "");
                String mark = "supports".equals(pol) ? "+" : ("rules_out".equals(pol) ? "-" : "·");
                int col = "rules_out".equals(pol) ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT;
                TextView tv = AsciiUi.monoText(ctx, "  [" + mark + "] " + stmt, col, 12.5f, false);
                tv.setPadding(0, dp(3), 0, dp(4));
                tv.setLineSpacing(0f, 1.25f);
                tv.setTextIsSelectable(true);
                detailBody.addView(tv);
            }
        }
    }

    private void renderNotesSection(String boardName) {
        JSONArray notes = lastDetailJson.optJSONArray("notes");
        if (notes == null || notes.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "no review notes yet.", AsciiUi.FG_MUTED, 13f, false));
            return;
        }
        for (int i = 0; i < notes.length(); i++) {
            JSONObject n = notes.optJSONObject(i);
            if (n == null) continue;
            final String nid = n.optString("id", "");
            int round = n.optInt("round", 1);
            String text = n.optString("text", "");
            String answer = n.isNull("answer") ? "" : n.optString("answer", "");

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            row.setPadding(0, dp(6), 0, dp(4));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            col.addView(AsciiUi.monoText(ctx, "round " + round, AsciiUi.FG_ACCENT, 11f, true));
            TextView nt = AsciiUi.monoText(ctx, text, AsciiUi.FG_WHITE, 13f, false);
            nt.setLineSpacing(0f, 1.25f);
            nt.setTextIsSelectable(true);
            col.addView(nt);

            if (!answer.isEmpty()) {
                TextView at = AsciiUi.monoText(ctx, "s0ma: " + answer, AsciiUi.FG_TEXT, 12.5f, false);
                at.setPadding(dp(8), dp(4), 0, dp(2));
                at.setLineSpacing(0f, 1.25f);
                at.setTextIsSelectable(true);
                col.addView(at);
            }
            row.addView(col);

            TextView rm = AsciiUi.flatButton(
                    ctx, "×", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                    12f, 8, 4, () -> sendProjectMove(boardName, makeMove("Unnote", "id", nid)));
            row.addView(rm);

            detailBody.addView(row);
            detailBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
        }
    }

    private void renderVerifySection(JSONObject flow) {
        if (flow == null) {
            detailBody.addView(AsciiUi.monoText(ctx, "no verification data.", AsciiUi.FG_MUTED, 13f, false));
            return;
        }
        String verdict = flow.isNull("verdict") ? "" : flow.optString("verdict", "");
        String verification = flow.isNull("verification") ? "" : AsciiUi.stripAnsi(flow.optString("verification", ""));
        String vState = flow.isNull("verifier_state") ? "" : flow.optString("verifier_state", "");
        String vReport = flow.isNull("verifier_report") ? "" : AsciiUi.stripAnsi(flow.optString("verifier_report", ""));
        String vNote = flow.isNull("verifier_note") ? "" : flow.optString("verifier_note", "");
        String ownVerdict = flow.isNull("own_verdict") ? "" : flow.optString("own_verdict", "");
        String ownReport = flow.isNull("own_report") ? "" : AsciiUi.stripAnsi(flow.optString("own_report", ""));

        if (verdict.isEmpty() && verification.isEmpty() && vState.isEmpty() && ownReport.isEmpty()) {
            detailBody.addView(AsciiUi.monoText(ctx, "not verified yet.", AsciiUi.FG_MUTED, 13f, false));
            return;
        }
        if (!verdict.isEmpty()) {
            addLabeledText("verdict", verdict);
        }
        if (!verification.isEmpty()) {
            detailBody.addView(sectionSubhead("reconciled verification"));
            TextView tv = AsciiUi.monoText(ctx, verification, AsciiUi.FG_TEXT, 13f, false);
            tv.setLineSpacing(0f, 1.3f);
            tv.setTextIsSelectable(true);
            detailBody.addView(tv);
        }
        if (!vState.isEmpty() || !vReport.isEmpty()) {
            detailBody.addView(sectionSubhead("independent verifier (" + (vState.isEmpty() ? "idle" : vState) + ")"));
            if (!vNote.isEmpty()) {
                detailBody.addView(AsciiUi.monoText(ctx, vNote, AsciiUi.FG_MUTED, 12f, false));
            }
            if (!vReport.isEmpty()) {
                TextView tv = AsciiUi.monoText(ctx, vReport, AsciiUi.FG_TEXT, 12.5f, false);
                tv.setLineSpacing(0f, 1.28f);
                tv.setTextIsSelectable(true);
                detailBody.addView(tv);
            }
        }
        if (!ownReport.isEmpty()) {
            detailBody.addView(sectionSubhead("agent check" + (ownVerdict.isEmpty() ? "" : " (" + ownVerdict + ")")));
            TextView tv = AsciiUi.monoText(ctx, ownReport, AsciiUi.FG_TEXT, 12.5f, false);
            tv.setLineSpacing(0f, 1.28f);
            tv.setTextIsSelectable(true);
            detailBody.addView(tv);
        }
    }

    private void renderFilesSection(JSONObject flow) {
        JSONArray files = flow != null ? flow.optJSONArray("files") : null;
        if (files == null || files.length() == 0) {
            detailBody.addView(AsciiUi.monoText(ctx, "no delivered files.", AsciiUi.FG_MUTED, 13f, false));
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            String path = f.optString("path", "");
            long bytes = f.optLong("bytes", 0);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(5), 0, dp(5));

            TextView p = AsciiUi.monoText(ctx, path, AsciiUi.FG_TEXT, 12.5f, false);
            p.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            p.setTextIsSelectable(true);
            row.addView(p);

            row.addView(AsciiUi.monoText(ctx, formatBytes(bytes), AsciiUi.FG_ACCENT, 11.5f, false));
            detailBody.addView(row);
        }
    }

    private void renderDetailActions(String boardName, String stage, String status, JSONObject flow) {
        detailActionBar.removeAllViews();
        boolean proposedExhausted = "proposed_exhausted".equals(status);
        boolean hasVerification = flow != null && !flow.isNull("verification") && !flow.optString("verification", "").isEmpty();

        if ("review".equals(stage)) {
            if (proposedExhausted) {
                addActionBtn("close exhausted", AsciiUi.FG_GREEN, true, () ->
                        confirmAction("Close '" + boardName + "' as exhausted?",
                                () -> sendProjectMove(boardName, "Exhaust")));
                addActionBtn("reopen", AsciiUi.FG_GREEN, false, () ->
                        promptText("reopen " + boardName, "why reopen…",
                                why -> sendProjectMove(boardName, makeMove("Reopen", "why", why))));
            } else {
                addActionBtn("verify", AsciiUi.FG_GREEN, true, () ->
                        confirmAction("Send '" + boardName + "' to verification?",
                                () -> sendProjectMove(boardName, "Verify")));
                addActionBtn("send back", AsciiUi.FG_GREEN, false, () ->
                        promptText("send back " + boardName, "why send back to s0ma…",
                                why -> sendProjectMove(boardName, makeMove("Back", "why", why))));
            }
            addActionBtn("+ note", AsciiUi.FG_GREEN, false, () ->
                    promptText("add review note", "note for s0ma…",
                            text -> sendProjectMove(boardName, makeMove("Note", "text", text))));
            addActionBtn("discard", AsciiUi.FG_RED, false, () ->
                    confirmAction("Discard '" + boardName + "'?",
                            () -> sendProjectMove(boardName, "Discard")));
        } else if ("verification".equals(stage)) {
            if (hasVerification) {
                addActionBtn("accept", AsciiUi.FG_GREEN, true, () ->
                        confirmAction("Accept verified board '" + boardName + "'?",
                                () -> sendProjectMove(boardName, "Accept")));
            }
            addActionBtn("to review", AsciiUi.FG_GREEN, false, () ->
                    promptText("back to review", "reason…",
                            why -> sendProjectMove(boardName, makeMove("Review", "why", why))));
            addActionBtn("send back", AsciiUi.FG_GREEN, false, () ->
                    promptText("send back " + boardName, "why send back to s0ma…",
                            why -> sendProjectMove(boardName, makeMove("Back", "why", why))));
            addActionBtn("+ note", AsciiUi.FG_GREEN, false, () ->
                    promptText("add review note", "note…",
                            text -> sendProjectMove(boardName, makeMove("Note", "text", text))));
        } else if ("deliverable".equals(stage)) {
            addActionBtn("re-verify", AsciiUi.FG_GREEN, false, () ->
                    confirmAction("Send '" + boardName + "' to verification again?",
                            () -> sendProjectMove(boardName, "Verify")));
            addActionBtn("to review", AsciiUi.FG_GREEN, false, () ->
                    promptText("back to review", "reason…",
                            why -> sendProjectMove(boardName, makeMove("Review", "why", why))));
            addActionBtn("send back", AsciiUi.FG_GREEN, false, () ->
                    promptText("send back " + boardName, "why reopen for s0ma…",
                            why -> sendProjectMove(boardName, makeMove("Back", "why", why))));
        } else if ("discarded".equals(stage) || "exhausted".equals(status) || "abandoned".equals(status)) {
            addActionBtn("bring back", AsciiUi.FG_GREEN, true, () ->
                    confirmAction("Bring '" + boardName + "' back to open?",
                            () -> sendProjectMove(boardName, "BringBack")));
        } else {
            // working / open
            addActionBtn("+ hint", AsciiUi.FG_GREEN, true, () ->
                    promptText("add hint on " + boardName, "operator hint…",
                            text -> sendHint(boardName, text)));
            addActionBtn("+ note", AsciiUi.FG_GREEN, false, () ->
                    promptText("add note", "note…",
                            text -> sendProjectMove(boardName, makeMove("Note", "text", text))));
            addActionBtn("discard", AsciiUi.FG_RED, false, () ->
                    confirmAction("Discard '" + boardName + "'?",
                            () -> sendProjectMove(boardName, "Discard")));
        }
    }

    private void addActionBtn(String label, int color, boolean inverted, Runnable onClick) {
        TextView btn = AsciiUi.flatButton(ctx, label, color, color, inverted, 12f, 12, 8, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        btn.setLayoutParams(lp);
        detailActionBar.addView(btn);
    }

    // ------------------------------------------------------------------ Actions -> primary s0ma

    private Object makeMove(String variant, String field, String val) {
        try {
            JSONObject inner = new JSONObject();
            inner.put(field, val);
            JSONObject wrap = new JSONObject();
            wrap.put(variant, inner);
            return wrap;
        } catch (Exception e) {
            return variant;
        }
    }

    private void sendProjectMove(String boardName, Object move) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            inner.put("done", move);
            JSONObject action = new JSONObject();
            action.put("Project", inner);
            host.sendAction(action, "project_mut");
        } catch (Exception ignored) {
        }
    }

    private void sendHint(String boardName, String text) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            inner.put("text", text);
            JSONObject action = new JSONObject();
            action.put("Hint", inner);
            host.sendAction(action, "project_mut");
        } catch (Exception ignored) {
        }
    }

    private void sendUnhint(String boardName, String id) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            inner.put("id", id);
            JSONObject action = new JSONObject();
            action.put("Unhint", inner);
            host.sendAction(action, "project_mut");
        } catch (Exception ignored) {
        }
    }

    private void sendAddLead(String boardName, String text) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            inner.put("adding", "Lead");
            inner.put("about", JSONObject.NULL);
            inner.put("text", text);
            JSONObject action = new JSONObject();
            action.put("Add", inner);
            host.sendAction(action, "project_mut");
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ Flat Dialogs & Helpers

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
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setMinLines(2);
        et.setMaxLines(5);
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

    private void addLabeledText(String label, String value) {
        if (value == null || value.isEmpty()) return;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(3));

        TextView l = AsciiUi.monoText(ctx, label, AsciiUi.FG_MUTED, 12f, false);
        l.setMinWidth(dp(72));
        row.addView(l);

        TextView v = AsciiUi.monoText(ctx, value, AsciiUi.FG_TEXT, 12.5f, false);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        v.setLineSpacing(0f, 1.25f);
        v.setTextIsSelectable(true);
        row.addView(v);
        detailBody.addView(row);
    }

    private TextView sectionSubhead(String title) {
        TextView tv = AsciiUi.monoText(ctx, title, AsciiUi.FG_GREEN, 13f, true);
        tv.setPadding(0, dp(14), 0, dp(4));
        return tv;
    }

    private String formatBytes(long b) {
        if (b >= 1024 * 1024) return String.format("%.1f MB", b / (1024.0 * 1024.0));
        if (b >= 1024) return String.format("%.1f KB", b / 1024.0);
        return b + " B";
    }

    private int dp(int v) {
        return AsciiUi.dp(ctx, v);
    }
}
