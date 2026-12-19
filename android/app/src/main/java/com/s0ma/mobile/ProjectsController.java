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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Full mobile Projects tab (`Alt+P` parity):
 * - Interactive directory tree (`projects/`): folders, index.md, .md pages, .board items, .audit, files
 * - Native Markdown renderer + inline full-screen Markdown editor (`edit` / `save` / `raw`)
 * - Click directly into any `.board` item from the tree (or stage tabs) for full board view:
 *   rendered reports, board tree (leads/findings/hints), review notes, verification, files, and stage moves.
 */
final class ProjectsController {

    interface Host {
        void sendAction(JSONObject action, String reqKind);
        void toast(String msg);
        void openExperiment(String expName);
    }

    // Top subtabs matching desktop Alt+P: tree, open, review, verify, done
    private static final String[] TOP_KEYS = {"tree", "open", "review", "verification", "complete"};
    private static final String[] TOP_LABELS = {"tree", "open", "review", "verify", "done"};
    private static final String[] SECTION_KEYS = {"reports", "board", "notes", "verify", "files"};

    private static final int MODE_BROWSE = 0;
    private static final int MODE_BOARD_DETAIL = 1;
    private static final int MODE_FILE_VIEW = 2;

    private final Context ctx;
    private final Host host;

    private final LinearLayout root;

    // ── Mode 0: Browse (Tree + Stage Tabs) ──
    private final LinearLayout browseContainer;
    private final TextView[] topBtns = new TextView[TOP_KEYS.length];
    private final LinearLayout treeToolbar;
    private final TextView archivedToggleBtn;
    private final LinearLayout browseBody;

    // ── Mode 1: Board Detail ──
    private final LinearLayout boardDetailContainer;
    private final TextView detailTitle;
    private final TextView detailSub;
    private final TextView[] sectionBtns = new TextView[SECTION_KEYS.length];
    private final LinearLayout detailBody;
    private final LinearLayout detailActionBar;

    // ── Mode 2: Markdown File Viewer & Editor ──
    private final LinearLayout fileContainer;
    private final TextView fileTitle;
    private final TextView filePathSub;
    private final TextView rawToggleBtn;
    private final TextView editToggleBtn;
    private final ScrollView fileViewScroll;
    private final LinearLayout fileRenderHost;
    private final LinearLayout fileEditorHost;
    private final EditText fileEditorInput;

    // State
    private int uiMode = MODE_BROWSE;
    private int activeTopIdx = 0; // 0 = tree
    private int activeSectionIdx = 0;

    // Tree state
    private final Set<String> openFolders = new HashSet<>();
    private boolean treeInitialized = false;
    private boolean showArchived = false;
    private JSONArray lastTreeNodes = null;

    // Boards stage list state
    private JSONObject lastBoardsJson = null;

    // Active board detail state
    private String selectedBoardName = null;
    private JSONObject lastDetailJson = null;

    // Active markdown file state
    private String openFileRel = null;
    private String openFileDisplayRel = null;
    private String openFileName = "";
    private String openFileContent = "";
    private boolean openFileIsMarkdown = true;
    private boolean openFileEditable = true;
    private boolean fileRawMode = false;
    private boolean fileEditing = false;

    ProjectsController(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AsciiUi.BG_TERM);

        // ════════════════════ MODE 0: BROWSE (TREE + STAGES) ════════════════════
        browseContainer = new LinearLayout(ctx);
        browseContainer.setOrientation(LinearLayout.VERTICAL);
        browseContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        HorizontalScrollView topScroll = new HorizontalScrollView(ctx);
        topScroll.setHorizontalScrollBarEnabled(false);
        topScroll.setBackgroundColor(AsciiUi.BG_TERM);
        topScroll.setPadding(dp(10), dp(7), dp(10), dp(7));

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TOP_KEYS.length; i++) {
            final int idx = i;
            TextView b = AsciiUi.statefulButton(
                    ctx, TOP_LABELS[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == 0,
                    12f, 10, 6, () -> selectTopTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < TOP_KEYS.length - 1) lp.rightMargin = dp(6);
            b.setLayoutParams(lp);
            topBtns[i] = b;
            topRow.addView(b);
        }
        topScroll.addView(topRow);
        browseContainer.addView(topScroll);
        browseContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // Tree toolbar (+ project, + page, archived)
        treeToolbar = new LinearLayout(ctx);
        treeToolbar.setOrientation(LinearLayout.HORIZONTAL);
        treeToolbar.setGravity(Gravity.CENTER_VERTICAL);
        treeToolbar.setBackgroundColor(AsciiUi.BG_TERM);
        treeToolbar.setPadding(dp(10), dp(6), dp(10), dp(6));

        TextView newProjBtn = AsciiUi.flatButton(
                ctx, "+ project", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11f, 8, 4, () -> promptText("new project", "project folder name…",
                        name -> sendTreeOp(makeTreeObj("CreateFolder", "parent", "", "name", name), "projects_tree_mut")));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.rightMargin = dp(6);
        newProjBtn.setLayoutParams(tbLp);
        treeToolbar.addView(newProjBtn);

        TextView newPageBtn = AsciiUi.flatButton(
                ctx, "+ page", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11f, 8, 4, () -> promptNewPage(""));
        newPageBtn.setLayoutParams(new LinearLayout.LayoutParams(tbLp));
        treeToolbar.addView(newPageBtn);

        View spacer = new View(ctx);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        treeToolbar.addView(spacer);

        archivedToggleBtn = AsciiUi.statefulButton(
                ctx, "archived", AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false,
                11f, 8, 4, this::toggleShowArchived);
        treeToolbar.addView(archivedToggleBtn);
        browseContainer.addView(treeToolbar);

        ScrollView browseScroll = new ScrollView(ctx);
        browseScroll.setBackgroundColor(AsciiUi.BG_TERM);
        browseScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        browseBody = new LinearLayout(ctx);
        browseBody.setOrientation(LinearLayout.VERTICAL);
        browseBody.setPadding(dp(10), dp(6), dp(10), dp(18));
        browseBody.addView(AsciiUi.monoText(ctx, "loading projects…", AsciiUi.FG_MUTED, 12.5f, false));
        browseScroll.addView(browseBody);
        browseContainer.addView(browseScroll);

        // ════════════════════ MODE 1: BOARD DETAIL ════════════════════
        boardDetailContainer = new LinearLayout(ctx);
        boardDetailContainer.setOrientation(LinearLayout.VERTICAL);
        boardDetailContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        boardDetailContainer.setVisibility(View.GONE);

        LinearLayout detailHdr = new LinearLayout(ctx);
        detailHdr.setOrientation(LinearLayout.HORIZONTAL);
        detailHdr.setGravity(Gravity.CENTER_VERTICAL);
        detailHdr.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView backBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::closeBoardDetail);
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
        boardDetailContainer.addView(detailHdr);
        boardDetailContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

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
        boardDetailContainer.addView(secScroll);
        boardDetailContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        ScrollView detailScroll = new ScrollView(ctx);
        detailScroll.setBackgroundColor(AsciiUi.BG_TERM);
        detailScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        detailBody = new LinearLayout(ctx);
        detailBody.setOrientation(LinearLayout.VERTICAL);
        detailBody.setPadding(dp(12), dp(10), dp(12), dp(16));
        detailScroll.addView(detailBody);
        boardDetailContainer.addView(detailScroll);

        boardDetailContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        HorizontalScrollView actScroll = new HorizontalScrollView(ctx);
        actScroll.setHorizontalScrollBarEnabled(false);
        actScroll.setBackgroundColor(AsciiUi.BG_TERM);
        actScroll.setPadding(dp(10), dp(7), dp(10), dp(7));
        detailActionBar = new LinearLayout(ctx);
        detailActionBar.setOrientation(LinearLayout.HORIZONTAL);
        actScroll.addView(detailActionBar);
        boardDetailContainer.addView(actScroll);

        // ════════════════════ MODE 2: MARKDOWN VIEWER & EDITOR ════════════════════
        fileContainer = new LinearLayout(ctx);
        fileContainer.setOrientation(LinearLayout.VERTICAL);
        fileContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fileContainer.setVisibility(View.GONE);

        LinearLayout fileHdr = new LinearLayout(ctx);
        fileHdr.setOrientation(LinearLayout.HORIZONTAL);
        fileHdr.setGravity(Gravity.CENTER_VERTICAL);
        fileHdr.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView fileBackBtn = AsciiUi.flatButton(
                ctx, "←", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                14f, 10, 5, this::onFileBackPressed);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.rightMargin = dp(8);
        fileBackBtn.setLayoutParams(fbLp);
        fileHdr.addView(fileBackBtn);

        LinearLayout fTitleCol = new LinearLayout(ctx);
        fTitleCol.setOrientation(LinearLayout.VERTICAL);
        fTitleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fileTitle = AsciiUi.monoText(ctx, "", AsciiUi.FG_GREEN, 13.5f, true);
        fileTitle.setSingleLine(true);
        filePathSub = AsciiUi.monoText(ctx, "", AsciiUi.FG_ACCENT, 11f, false);
        filePathSub.setSingleLine(true);
        fTitleCol.addView(fileTitle);
        fTitleCol.addView(filePathSub);
        fileHdr.addView(fTitleCol);

        rawToggleBtn = AsciiUi.statefulButton(
                ctx, "raw", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                11.5f, 9, 5, this::toggleFileRawMode);
        LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rtLp.leftMargin = dp(6);
        rawToggleBtn.setLayoutParams(rtLp);
        fileHdr.addView(rawToggleBtn);

        editToggleBtn = AsciiUi.statefulButton(
                ctx, "edit", AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, true,
                11.5f, 10, 5, this::toggleFileEditMode);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.leftMargin = dp(6);
        editToggleBtn.setLayoutParams(etLp);
        fileHdr.addView(editToggleBtn);

        fileContainer.addView(fileHdr);
        fileContainer.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        // Viewer body (Markdown rendered or raw)
        fileViewScroll = new ScrollView(ctx);
        fileViewScroll.setBackgroundColor(AsciiUi.BG_TERM);
        fileViewScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        fileRenderHost = new LinearLayout(ctx);
        fileRenderHost.setOrientation(LinearLayout.VERTICAL);
        fileRenderHost.setPadding(dp(14), dp(12), dp(14), dp(22));
        fileViewScroll.addView(fileRenderHost);
        fileContainer.addView(fileViewScroll);

        // Full-screen flat Markdown Editor
        fileEditorHost = new LinearLayout(ctx);
        fileEditorHost.setOrientation(LinearLayout.VERTICAL);
        fileEditorHost.setBackgroundColor(AsciiUi.BG_TERM);
        fileEditorHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        fileEditorHost.setVisibility(View.GONE);

        fileEditorInput = new EditText(ctx);
        fileEditorInput.setBackgroundColor(AsciiUi.BG_TERM);
        fileEditorInput.setTextColor(AsciiUi.FG_TEXT);
        fileEditorInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        fileEditorInput.setTypeface(Typeface.MONOSPACE);
        fileEditorInput.setGravity(Gravity.TOP | Gravity.START);
        fileEditorInput.setLineSpacing(0f, 1.3f);
        fileEditorInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        fileEditorInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fileEditorInput.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        fileEditorHost.addView(fileEditorInput);
        fileEditorHost.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        LinearLayout edBar = new LinearLayout(ctx);
        edBar.setOrientation(LinearLayout.HORIZONTAL);
        edBar.setPadding(dp(10), dp(7), dp(10), dp(7));

        TextView edCancel = AsciiUi.flatButton(
                ctx, "cancel", AsciiUi.FG_ACCENT, AsciiUi.FG_ACCENT, false,
                12.5f, 10, 8, () -> setFileEditing(false));
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ecLp.rightMargin = dp(8);
        edCancel.setLayoutParams(ecLp);
        edBar.addView(edCancel);

        TextView edSave = AsciiUi.flatButton(
                ctx, "save", AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, true,
                12.5f, 10, 8, this::saveEditedFile);
        edSave.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        edBar.addView(edSave);
        fileEditorHost.addView(edBar);
        fileContainer.addView(fileEditorHost);

        root.addView(browseContainer);
        root.addView(boardDetailContainer);
        root.addView(fileContainer);
    }

    View getView() {
        return root;
    }

    /** Handle Android back button/gesture cleanly within Projects hierarchy. */
    boolean handleBack() {
        if (uiMode == MODE_FILE_VIEW) {
            onFileBackPressed();
            return true;
        }
        if (uiMode == MODE_BOARD_DETAIL) {
            closeBoardDetail();
            return true;
        }
        return false;
    }

    private void setUiMode(int mode) {
        uiMode = mode;
        browseContainer.setVisibility(mode == MODE_BROWSE ? View.VISIBLE : View.GONE);
        boardDetailContainer.setVisibility(mode == MODE_BOARD_DETAIL ? View.VISIBLE : View.GONE);
        fileContainer.setVisibility(mode == MODE_FILE_VIEW ? View.VISIBLE : View.GONE);
    }

    void refreshCurrent() {
        if (uiMode == MODE_FILE_VIEW) {
            // Never clobber unsaved edits while user is typing in the editor
            if (!fileEditing && openFileDisplayRel != null) {
                requestReadFile(openFileDisplayRel);
            }
            return;
        }
        if (uiMode == MODE_BOARD_DETAIL && selectedBoardName != null) {
            requestBoardDetail(selectedBoardName);
            return;
        }
        requestTreeList();
        requestBoardsList();
    }

    // ------------------------------------------------------------------ Requests to primary s0ma

    void requestTreeList() {
        try {
            JSONObject inner = new JSONObject();
            inner.put("show_archived", showArchived);
            JSONObject op = new JSONObject();
            op.put("List", inner);
            sendTreeOp(op, "projects_tree_list");
        } catch (Exception ignored) {
        }
    }

    private void requestReadFile(String rel) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("rel", rel);
            JSONObject op = new JSONObject();
            op.put("Read", inner);
            sendTreeOp(op, "projects_tree_read");
        } catch (Exception ignored) {
        }
    }

    private void sendTreeOp(JSONObject op, String reqKind) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("op", op);
            JSONObject action = new JSONObject();
            action.put("ProjectTree", inner);
            host.sendAction(action, reqKind);
        } catch (Exception ignored) {
        }
    }

    void requestBoardsList() {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", JSONObject.NULL);
            JSONObject action = new JSONObject();
            action.put("ProjectsSnapshot", inner);
            host.sendAction(action, "projects_list");
        } catch (Exception ignored) {
        }
    }

    void requestBoardDetail(String boardName) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("board", boardName);
            JSONObject action = new JSONObject();
            action.put("ProjectsSnapshot", inner);
            host.sendAction(action, "projects_detail");
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ Response Handlers

    void handleTreeListJson(String rawJson) {
        try {
            JSONObject obj = new JSONObject(rawJson);
            lastTreeNodes = obj.optJSONArray("nodes");
            if (!treeInitialized && lastTreeNodes != null) {
                treeInitialized = true;
                // Auto-expand top-level projects on first load so the tree feels alive immediately
                for (int i = 0; i < lastTreeNodes.length(); i++) {
                    JSONObject n = lastTreeNodes.optJSONObject(i);
                    if (n != null && "project".equals(n.optString("kind", ""))) {
                        openFolders.add(n.optString("rel", ""));
                    }
                }
            }
            if (uiMode == MODE_BROWSE && activeTopIdx == 0) {
                renderTree();
            }
        } catch (Exception ignored) {
        }
    }

    void handleFileReadJson(String rawJson) {
        try {
            JSONObject obj = new JSONObject(rawJson);
            openFileRel = obj.optString("rel", openFileRel);
            openFileDisplayRel = obj.optString("display_rel", openFileRel);
            openFileName = obj.optString("name", openFileRel);
            openFileContent = obj.optString("content", "");
            openFileIsMarkdown = obj.optBoolean("is_markdown", true);
            openFileEditable = obj.optBoolean("editable", false);

            fileTitle.setText(openFileName);
            filePathSub.setText(openFileRel);
            rawToggleBtn.setVisibility(openFileIsMarkdown ? View.VISIBLE : View.GONE);
            editToggleBtn.setVisibility(openFileEditable ? View.VISIBLE : View.GONE);
            if (!fileEditing) {
                renderFileBody();
            }
        } catch (Exception ignored) {
        }
    }

    void handleBoardsListJson(String rawJson) {
        try {
            lastBoardsJson = new JSONObject(rawJson);
            updateTopTabCounts();
            if (uiMode == MODE_BROWSE && activeTopIdx > 0) {
                renderBoardsStageList();
            }
        } catch (Exception ignored) {
        }
    }

    void handleBoardDetailJson(String rawJson) {
        try {
            lastDetailJson = new JSONObject(rawJson);
            renderBoardDetail();
        } catch (Exception ignored) {
        }
    }

    void handleError(String reqKind, String err) {
        if ("projects_tree_read".equals(reqKind) && uiMode == MODE_FILE_VIEW) {
            fileRenderHost.removeAllViews();
            fileRenderHost.addView(AsciiUi.monoText(ctx, "error: " + err, AsciiUi.FG_RED, 13f, false));
        } else if (uiMode == MODE_BROWSE && lastTreeNodes == null && lastBoardsJson == null) {
            browseBody.removeAllViews();
            browseBody.addView(AsciiUi.monoText(
                    ctx,
                    "projects unavailable: " + err + "\n\nrestart workstation s0ma to enable directory tree & markdown editor.",
                    AsciiUi.FG_MUTED, 12.5f, false));
        } else {
            host.toast("error: " + err);
        }
    }

    // ------------------------------------------------------------------ Mode 0: Tree & Stage Browse

    private void toggleShowArchived() {
        showArchived = !showArchived;
        AsciiUi.styleFlatButton(ctx, archivedToggleBtn,
                showArchived ? AsciiUi.FG_GREEN : AsciiUi.FG_ACCENT,
                showArchived ? AsciiUi.FG_GREEN : AsciiUi.FG_ACCENT,
                showArchived);
        requestTreeList();
    }

    private void selectTopTab(int idx) {
        activeTopIdx = idx;
        for (int i = 0; i < topBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, topBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == idx);
        }
        treeToolbar.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        if (idx == 0) {
            renderTree();
            requestTreeList();
        } else {
            renderBoardsStageList();
            requestBoardsList();
        }
    }

    private void updateTopTabCounts() {
        if (lastBoardsJson == null) return;
        for (int i = 1; i < TOP_KEYS.length; i++) {
            JSONArray arr = lastBoardsJson.optJSONArray(TOP_KEYS[i]);
            int n = arr != null ? arr.length() : 0;
            topBtns[i].setText(n > 0 ? TOP_LABELS[i] + " " + n : TOP_LABELS[i]);
            AsciiUi.styleFlatButton(ctx, topBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == activeTopIdx);
        }
    }

    private boolean isVisibleInTree(String rel) {
        int slash = rel.indexOf('/');
        while (slash >= 0) {
            String ancestor = rel.substring(0, slash);
            if (!openFolders.contains(ancestor)) return false;
            slash = rel.indexOf('/', slash + 1);
        }
        return true;
    }

    private void renderTree() {
        browseBody.removeAllViews();
        if (lastTreeNodes == null) {
            browseBody.addView(AsciiUi.monoText(ctx, "loading directory tree…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }
        if (lastTreeNodes.length() == 0) {
            browseBody.addView(AsciiUi.monoText(
                    ctx,
                    "no projects yet.\n\ntap + project above to create one.",
                    AsciiUi.FG_MUTED, 13f, false));
            return;
        }

        for (int i = 0; i < lastTreeNodes.length(); i++) {
            JSONObject n = lastTreeNodes.optJSONObject(i);
            if (n == null) continue;
            final String rel = n.optString("rel", "");
            final String name = n.optString("name", "");
            final String kind = n.optString("kind", "file");
            int depth = n.optInt("depth", 0);
            final boolean archived = n.optBoolean("archived", false);
            boolean hasChildren = n.optBoolean("has_children", false);
            String mark = n.optString("mark", "");
            final String boardName = n.optString("board_name", "");
            final String boardStage = n.optString("board_stage", "working");
            final String expNameField = n.optString("exp_name", "");

            if (!isVisibleInTree(rel)) continue;

            boolean isFolder = "project".equals(kind) || "folder".equals(kind);
            boolean isExp = "exp".equals(kind) || (!isFolder && name.endsWith(".exp"));
            boolean isOpen = isFolder && openFolders.contains(rel);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(AsciiUi.BG_TERM);
            row.setPadding(dp(4 + Math.min(depth, 5) * 14), dp(9), dp(2), dp(9));
            row.setClickable(true);

            // Glyph + label
            StringBuilder lbl = new StringBuilder();
            int fg;
            boolean bold = false;
            if (isFolder) {
                lbl.append(hasChildren ? (isOpen ? "▾ " : "▸ ") : "· ");
                lbl.append(name).append("/");
                fg = archived ? AsciiUi.FG_MUTED : ("project".equals(kind) ? AsciiUi.FG_GREEN : AsciiUi.FG_WHITE);
                bold = "project".equals(kind);
            } else if ("board".equals(kind)) {
                if (!mark.isEmpty()) lbl.append(mark).append(" ");
                else lbl.append("[ ] ");
                lbl.append(boardName.isEmpty() ? name.replace(".board", "") : boardName);
                fg = archived ? AsciiUi.FG_MUTED : ("[!]".equals(mark) ? AsciiUi.FG_GREEN : AsciiUi.FG_TEXT);
                bold = "[!]".equals(mark);
            } else if (isExp) {
                String expDisplay = expNameField.isEmpty() ? name.replace(".exp", "") : expNameField;
                if (!mark.isEmpty()) lbl.append(mark).append(" ");
                else lbl.append("[*] ");
                lbl.append(expDisplay);
                fg = archived ? AsciiUi.FG_MUTED : AsciiUi.FG_GREEN;
                bold = !archived;
            } else if ("audit".equals(kind)) {
                lbl.append("[~] ").append(name.replace(".audit", ""));
                fg = AsciiUi.FG_MUTED;
            } else {
                lbl.append(name);
                fg = archived ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT;
            }

            TextView tv = AsciiUi.monoText(ctx, lbl.toString(), fg, 13.5f, bold);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setSingleLine(true);
            row.addView(tv);

            if (isFolder) {
                // Quick 'md' button right on folder row to open/edit its index.md
                TextView mdBtn = AsciiUi.flatButton(
                        ctx, "md", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                        10.5f, 7, 3, () -> openFile(rel, name + "/index.md"));
                row.addView(mdBtn);

                row.setOnClickListener(v -> {
                    if (hasChildren) {
                        if (openFolders.contains(rel)) openFolders.remove(rel);
                        else openFolders.add(rel);
                        renderTree();
                    } else {
                        openFile(rel, name + "/index.md");
                    }
                });
            } else if ("board".equals(kind)) {
                // Stage tag on the right + tap directly into full Board Detail View!
                String tag = "working".equals(boardStage) ? "board" : boardStage;
                TextView st = AsciiUi.monoText(ctx, tag, AsciiUi.FG_ACCENT, 11f, false);
                st.setPadding(dp(6), 0, dp(2), 0);
                row.addView(st);

                final String targetBoard = boardName.isEmpty() ? name.replace(".board", "") : boardName;
                row.setOnClickListener(v -> openBoardDetail(targetBoard, boardStage));
            } else if (isExp) {
                TextView st = AsciiUi.monoText(ctx, "exp", AsciiUi.FG_ACCENT, 11f, false);
                st.setPadding(dp(6), 0, dp(2), 0);
                row.addView(st);

                final String targetExp = expNameField.isEmpty() ? name.replace(".exp", "") : expNameField;
                row.setOnClickListener(v -> host.openExperiment(targetExp));
            } else {
                row.setOnClickListener(v -> openFile(rel, name));
            }

            row.setOnLongClickListener(v -> {
                showNodeMenu(rel, name, kind, archived, boardName, boardStage, expNameField);
                return true;
            });

            browseBody.addView(row);
        }
    }

    private void showNodeMenu(String rel, String name, String kind, boolean archived, String boardName, String boardStage, String expNameField) {
        Dialog dlg = new Dialog(ctx, android.R.style.Theme_Material_Dialog_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_TERM, AsciiUi.FG_GREEN));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        box.addView(AsciiUi.monoText(ctx, rel, AsciiUi.FG_GREEN, 13f, true));

        boolean isFolder = "project".equals(kind) || "folder".equals(kind);
        boolean isExp = "exp".equals(kind) || (!isFolder && name.endsWith(".exp"));
        if (isFolder) {
            Button bIdx = AsciiUi.dialogButton(ctx, "Open / Edit index.md", AsciiUi.FG_GREEN, true);
            bIdx.setOnClickListener(v -> { dlg.dismiss(); openFile(rel, name + "/index.md"); });
            box.addView(bIdx);

            Button bSub = AsciiUi.dialogButton(ctx, "New Subfolder", AsciiUi.FG_GREEN, false);
            bSub.setOnClickListener(v -> {
                dlg.dismiss();
                promptText("new folder in " + name, "folder name…",
                        fn -> {
                            openFolders.add(rel);
                            sendTreeOp(makeTreeObj("CreateFolder", "parent", rel, "name", fn), "projects_tree_mut");
                        });
            });
            box.addView(bSub);

            Button bPg = AsciiUi.dialogButton(ctx, "New Markdown Page", AsciiUi.FG_GREEN, false);
            bPg.setOnClickListener(v -> {
                dlg.dismiss();
                openFolders.add(rel);
                promptNewPage(rel);
            });
            box.addView(bPg);
        } else if ("board".equals(kind)) {
            final String targetBoard = boardName.isEmpty() ? name.replace(".board", "") : boardName;
            Button bOpen = AsciiUi.dialogButton(ctx, "Open Board", AsciiUi.FG_GREEN, true);
            bOpen.setOnClickListener(v -> { dlg.dismiss(); openBoardDetail(targetBoard, boardStage); });
            box.addView(bOpen);
        } else if (isExp) {
            final String targetExp = expNameField.isEmpty() ? name.replace(".exp", "") : expNameField;
            Button bOpen = AsciiUi.dialogButton(ctx, "Open Experiment", AsciiUi.FG_GREEN, true);
            bOpen.setOnClickListener(v -> { dlg.dismiss(); host.openExperiment(targetExp); });
            box.addView(bOpen);
        }

        Button bRen = AsciiUi.dialogButton(ctx, "Rename", AsciiUi.FG_GREEN, false);
        bRen.setOnClickListener(v -> {
            dlg.dismiss();
            promptText("rename " + name, "new name…",
                    nn -> sendTreeOp(makeTreeObj("Rename", "rel", rel, "name", nn), "projects_tree_mut"));
        });
        box.addView(bRen);

        Button bArch = AsciiUi.dialogButton(ctx, archived ? "Unarchive" : "Archive", AsciiUi.FG_ACCENT, false);
        bArch.setOnClickListener(v -> {
            dlg.dismiss();
            try {
                JSONObject inner = new JSONObject();
                inner.put("rel", rel);
                inner.put("on", !archived);
                JSONObject op = new JSONObject();
                op.put("Archive", inner);
                sendTreeOp(op, "projects_tree_mut");
            } catch (Exception ignored) {}
        });
        box.addView(bArch);

        Button bTrash = AsciiUi.dialogButton(ctx, "Move to Trash", AsciiUi.FG_RED, false);
        bTrash.setOnClickListener(v -> {
            dlg.dismiss();
            confirmAction("Move '" + rel + "' to trash?", () -> {
                try {
                    JSONObject inner = new JSONObject();
                    inner.put("rel", rel);
                    JSONObject op = new JSONObject();
                    op.put("Trash", inner);
                    sendTreeOp(op, "projects_tree_mut");
                } catch (Exception ignored) {}
            });
        });
        box.addView(bTrash);

        Button bClose = AsciiUi.dialogButton(ctx, "Cancel", AsciiUi.FG_ACCENT, false);
        bClose.setOnClickListener(v -> dlg.dismiss());
        box.addView(bClose);

        dlg.setContentView(box);
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void promptNewPage(String parentRel) {
        String title = parentRel.isEmpty() ? "new markdown page" : "new page in " + parentRel;
        promptText(title, "filename.md…", name ->
                sendTreeOp(makeTreeObj("CreatePage", "parent", parentRel, "name", name), "projects_tree_mut"));
    }

    private JSONObject makeTreeObj(String variant, String k1, String v1, String k2, String v2) {
        JSONObject op = new JSONObject();
        try {
            JSONObject inner = new JSONObject();
            inner.put(k1, v1);
            inner.put(k2, v2);
            op.put(variant, inner);
        } catch (Exception ignored) {}
        return op;
    }

    private void renderBoardsStageList() {
        browseBody.removeAllViews();
        if (lastBoardsJson == null) {
            browseBody.addView(AsciiUi.monoText(ctx, "loading boards…", AsciiUi.FG_MUTED, 12.5f, false));
            return;
        }
        String key = TOP_KEYS[activeTopIdx];
        JSONArray arr = lastBoardsJson.optJSONArray(key);
        if (arr == null || arr.length() == 0) {
            browseBody.addView(AsciiUi.monoText(ctx, "no boards in " + key, AsciiUi.FG_MUTED, 12.5f, false));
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
            row.setOnClickListener(v -> openBoardDetail(name, stage));

            LinearLayout topLine = new LinearLayout(ctx);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);

            TextView nameTv = AsciiUi.monoText(
                    ctx, waiting ? "[!] " + name : name,
                    waiting ? AsciiUi.FG_GREEN : AsciiUi.FG_WHITE, 14f, true);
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

            browseBody.addView(row);
            browseBody.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
        }
    }

    // ------------------------------------------------------------------ Mode 2: Markdown File Viewer & Editor

    private void openFile(String rel, String displayName) {
        openFileRel = rel;
        openFileDisplayRel = rel;
        openFileName = displayName;
        openFileContent = "";
        fileRawMode = false;
        setFileEditing(false);
        fileTitle.setText(displayName);
        filePathSub.setText(rel);
        fileRenderHost.removeAllViews();
        fileRenderHost.addView(AsciiUi.monoText(ctx, "reading " + displayName + "…", AsciiUi.FG_MUTED, 13f, false));
        AsciiUi.styleFlatButton(ctx, rawToggleBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false);
        setUiMode(MODE_FILE_VIEW);
        requestReadFile(rel);
    }

    private void onFileBackPressed() {
        if (fileEditing) {
            setFileEditing(false);
            return;
        }
        openFileRel = null;
        openFileDisplayRel = null;
        setUiMode(MODE_BROWSE);
        requestTreeList();
    }

    private void toggleFileRawMode() {
        if (fileEditing) return;
        fileRawMode = !fileRawMode;
        rawToggleBtn.setText(fileRawMode ? "md" : "raw");
        AsciiUi.styleFlatButton(ctx, rawToggleBtn, AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, fileRawMode);
        renderFileBody();
    }

    private void toggleFileEditMode() {
        if (!openFileEditable) return;
        setFileEditing(!fileEditing);
    }

    private void setFileEditing(boolean editing) {
        fileEditing = editing;
        fileViewScroll.setVisibility(editing ? View.GONE : View.VISIBLE);
        fileEditorHost.setVisibility(editing ? View.VISIBLE : View.GONE);
        rawToggleBtn.setVisibility(!editing && openFileIsMarkdown ? View.VISIBLE : View.GONE);
        editToggleBtn.setText(editing ? "view" : "edit");
        AsciiUi.styleFlatButton(ctx, editToggleBtn, AsciiUi.FG_GREEN, AsciiUi.FG_GREEN, !editing);
        if (editing) {
            fileEditorInput.setText(openFileContent);
            fileEditorInput.setSelection(openFileContent.length());
            fileEditorInput.requestFocus();
        } else {
            renderFileBody();
        }
    }

    private void saveEditedFile() {
        if (openFileRel == null) return;
        String updated = fileEditorInput.getText().toString();
        openFileContent = updated;
        try {
            JSONObject inner = new JSONObject();
            inner.put("rel", openFileRel);
            inner.put("content", updated);
            JSONObject op = new JSONObject();
            op.put("Write", inner);
            sendTreeOp(op, "projects_tree_mut");
            setFileEditing(false);
        } catch (Exception e) {
            host.toast("save error: " + e.getMessage());
        }
    }

    private void renderFileBody() {
        fileRenderHost.removeAllViews();
        if (openFileIsMarkdown && !fileRawMode) {
            MarkdownView.renderInto(ctx, fileRenderHost, openFileContent);
        } else {
            TextView rawTv = AsciiUi.monoText(
                    ctx,
                    openFileContent.isEmpty() ? "(empty)" : openFileContent,
                    openFileContent.isEmpty() ? AsciiUi.FG_MUTED : AsciiUi.FG_TEXT,
                    12.5f, false);
            rawTv.setLineSpacing(0f, 1.3f);
            rawTv.setTextIsSelectable(true);
            fileRenderHost.addView(rawTv);
        }
    }

    // ------------------------------------------------------------------ Mode 1: Board Detail View

    private void openBoardDetail(String name, String stage) {
        selectedBoardName = name;
        lastDetailJson = null;
        detailTitle.setText(name);
        detailSub.setText("loading…");
        detailBody.removeAllViews();
        detailBody.addView(AsciiUi.monoText(ctx, "loading board…", AsciiUi.FG_MUTED, 12.5f, false));
        detailActionBar.removeAllViews();

        if ("working".equals(stage)) activeSectionIdx = 1; // board
        else if ("verification".equals(stage)) activeSectionIdx = 3; // verify
        else activeSectionIdx = 0; // reports
        for (int i = 0; i < sectionBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, sectionBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == activeSectionIdx);
        }

        setUiMode(MODE_BOARD_DETAIL);
        requestBoardDetail(name);
    }

    private void closeBoardDetail() {
        selectedBoardName = null;
        lastDetailJson = null;
        setUiMode(MODE_BROWSE);
        requestTreeList();
        requestBoardsList();
    }

    private void selectSection(int idx) {
        activeSectionIdx = idx;
        for (int i = 0; i < sectionBtns.length; i++) {
            AsciiUi.styleFlatButton(ctx, sectionBtns[i], AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, i == idx);
        }
        renderBoardSectionBody();
    }

    private void renderBoardDetail() {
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

        JSONArray reports = flow != null ? flow.optJSONArray("reports") : null;
        JSONArray notes = lastDetailJson.optJSONArray("notes");
        JSONArray files = flow != null ? flow.optJSONArray("files") : null;
        sectionBtns[0].setText(reports != null && reports.length() > 0 ? "reports " + reports.length() : "reports");
        sectionBtns[2].setText(notes != null && notes.length() > 0 ? "notes " + notes.length() : "notes");
        sectionBtns[4].setText(files != null && files.length() > 0 ? "files " + files.length() : "files");

        renderBoardSectionBody();
        renderDetailActions(name, stage, status, flow);
    }

    private void renderBoardSectionBody() {
        detailBody.removeAllViews();
        if (lastDetailJson == null) return;

        JSONObject board = lastDetailJson.optJSONObject("board");
        JSONObject flow = lastDetailJson.optJSONObject("flow");
        String boardName = board != null ? board.optString("name", selectedBoardName) : selectedBoardName;

        switch (activeSectionIdx) {
            case 0: renderReportsSection(flow); break;
            case 1: renderBoardSection(boardName, board); break;
            case 2: renderNotesSection(boardName); break;
            case 3: renderVerifySection(flow); break;
            case 4: renderFilesSection(flow); break;
            default: break;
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
                    ctx, "round " + round + (at.isEmpty() ? "" : " · " + at),
                    AsciiUi.FG_GREEN, 12.5f, true);
            hdr.setPadding(0, i == 0 ? 0 : dp(12), 0, dp(6));
            detailBody.addView(hdr);

            LinearLayout mdHost = new LinearLayout(ctx);
            mdHost.setOrientation(LinearLayout.VERTICAL);
            MarkdownView.renderInto(ctx, mdHost, text);
            detailBody.addView(mdHost);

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

                row.addView(AsciiUi.flatButton(
                        ctx, "[-]", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                        11.5f, 7, 4, () -> sendUnhint(boardName, hid)));
                detailBody.addView(row);
            }
        }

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
                String glyph = "open".equals(st) ? "[ ]" : ("claimed".equals(st) ? "[*]" : ("explored".equals(st) ? "[+]" : "[-]"));
                int col = "open".equals(st) || "claimed".equals(st) ? AsciiUi.FG_TEXT : AsciiUi.FG_MUTED;
                TextView tv = AsciiUi.monoText(ctx, "  " + glyph + " " + dir, col, 12.5f, false);
                tv.setPadding(0, dp(3), 0, dp(3));
                tv.setLineSpacing(0f, 1.25f);
                tv.setTextIsSelectable(true);
                detailBody.addView(tv);
            }
        }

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

            row.addView(AsciiUi.flatButton(
                    ctx, "[-]", AsciiUi.FG_RED, AsciiUi.FG_RED, false,
                    11.5f, 7, 4, () -> sendProjectMove(boardName, makeMove("Unnote", "id", nid))));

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
        if (!verdict.isEmpty()) addLabeledText("verdict", verdict);
        if (!verification.isEmpty()) {
            detailBody.addView(sectionSubhead("reconciled verification"));
            LinearLayout mdHost = new LinearLayout(ctx);
            mdHost.setOrientation(LinearLayout.VERTICAL);
            MarkdownView.renderInto(ctx, mdHost, verification);
            detailBody.addView(mdHost);
        }
        if (!vState.isEmpty() || !vReport.isEmpty()) {
            detailBody.addView(sectionSubhead("independent verifier (" + (vState.isEmpty() ? "idle" : vState) + ")"));
            if (!vNote.isEmpty()) detailBody.addView(AsciiUi.monoText(ctx, vNote, AsciiUi.FG_MUTED, 12f, false));
            if (!vReport.isEmpty()) {
                LinearLayout mdHost = new LinearLayout(ctx);
                mdHost.setOrientation(LinearLayout.VERTICAL);
                MarkdownView.renderInto(ctx, mdHost, vReport);
                detailBody.addView(mdHost);
            }
        }
        if (!ownReport.isEmpty()) {
            detailBody.addView(sectionSubhead("agent check" + (ownVerdict.isEmpty() ? "" : " (" + ownVerdict + ")")));
            LinearLayout mdHost = new LinearLayout(ctx);
            mdHost.setOrientation(LinearLayout.VERTICAL);
            MarkdownView.renderInto(ctx, mdHost, ownReport);
            detailBody.addView(mdHost);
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

    // ------------------------------------------------------------------ Board Actions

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
