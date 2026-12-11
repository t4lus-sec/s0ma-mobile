package com.s0ma.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Native flat-terminal Markdown renderer (#0C0C0C + #00FF00 / #008F11):
 * headings, bold/italic/code/links/strikethrough, bullet & checkbox lists,
 * blockquotes, horizontal rules, aligned monospace tables, and fenced code blocks with copy.
 */
final class MarkdownView {

    private MarkdownView() {}

    static void renderInto(Context ctx, LinearLayout container, String markdown) {
        container.removeAllViews();
        if (markdown == null || markdown.trim().isEmpty()) {
            container.addView(AsciiUi.monoText(ctx, "(empty)", AsciiUi.FG_MUTED, 13f, false));
            return;
        }

        String[] lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        int i = 0;
        StringBuilder para = new StringBuilder();

        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // Fenced code block ```lang
            if (trimmed.startsWith("```")) {
                flushParagraph(ctx, container, para);
                String lang = trimmed.substring(3).trim();
                if (lang.isEmpty()) lang = "code";
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                    i++;
                }
                if (i < lines.length) i++; // skip closing ```
                container.addView(makeCodeBlock(ctx, lang, code.toString()));
                continue;
            }

            // Blank line -> flush paragraph
            if (trimmed.isEmpty()) {
                flushParagraph(ctx, container, para);
                i++;
                continue;
            }

            // Horizontal rule
            if (isHorizontalRule(trimmed)) {
                flushParagraph(ctx, container, para);
                LinearLayout wrap = new LinearLayout(ctx);
                wrap.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
                wrap.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));
                container.addView(wrap);
                i++;
                continue;
            }

            // ATX Headings (# .. ####)
            if (trimmed.startsWith("#")) {
                int lvl = 0;
                while (lvl < trimmed.length() && lvl < 6 && trimmed.charAt(lvl) == '#') lvl++;
                if (lvl < trimmed.length() && trimmed.charAt(lvl) == ' ') {
                    flushParagraph(ctx, container, para);
                    String title = trimmed.substring(lvl + 1).trim();
                    container.addView(makeHeading(ctx, lvl, title));
                    i++;
                    continue;
                }
            }

            // Markdown table (| a | b | followed by | --- | --- |)
            if (trimmed.contains("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1].trim())) {
                flushParagraph(ctx, container, para);
                List<String[]> rows = new ArrayList<>();
                rows.add(splitTableRow(trimmed));
                i += 2; // skip header + separator
                while (i < lines.length && lines[i].trim().contains("|") && !lines[i].trim().isEmpty()) {
                    rows.add(splitTableRow(lines[i].trim()));
                    i++;
                }
                container.addView(makeTable(ctx, rows));
                continue;
            }

            // Blockquote (> ...)
            if (trimmed.startsWith(">")) {
                flushParagraph(ctx, container, para);
                StringBuilder q = new StringBuilder();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String ql = lines[i].trim().substring(1);
                    if (ql.startsWith(" ")) ql = ql.substring(1);
                    if (q.length() > 0) q.append('\n');
                    q.append(ql);
                    i++;
                }
                container.addView(makeBlockquote(ctx, q.toString()));
                continue;
            }

            // Bullet / task list / ordered list item
            if (isListItem(trimmed)) {
                flushParagraph(ctx, container, para);
                int indent = countLeadingSpaces(line) / 2;
                container.addView(makeListItem(ctx, trimmed, indent));
                i++;
                continue;
            }

            // Plain paragraph line
            if (para.length() > 0) para.append('\n');
            para.append(line);
            i++;
        }
        flushParagraph(ctx, container, para);
    }

    private static void flushParagraph(Context ctx, LinearLayout container, StringBuilder para) {
        if (para.length() == 0) return;
        String text = para.toString().trim();
        para.setLength(0);
        if (text.isEmpty()) return;

        TextView tv = new TextView(ctx);
        tv.setText(parseInline(text, AsciiUi.FG_TEXT));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(0f, 1.32f);
        tv.setTextIsSelectable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 8);
        tv.setLayoutParams(lp);
        container.addView(tv);
    }

    private static View makeHeading(Context ctx, int level, String text) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, level == 1 ? 4 : 10);
        lp.bottomMargin = dp(ctx, 6);
        wrap.setLayoutParams(lp);

        float sp = level == 1 ? 17f : (level == 2 ? 15f : 13.5f);
        int color = level <= 2 ? AsciiUi.FG_GREEN : AsciiUi.FG_WHITE;
        TextView tv = new TextView(ctx);
        tv.setText(parseInline(text, color));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setTextIsSelectable(true);
        wrap.addView(tv);

        if (level == 1) {
            View rule = AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1));
            rLp.topMargin = dp(ctx, 4);
            rule.setLayoutParams(rLp);
            wrap.addView(rule);
        }
        return wrap;
    }

    private static View makeListItem(Context ctx, String trimmed, int indent) {
        String bullet;
        int bulletColor = AsciiUi.FG_ACCENT;
        String body;

        if (trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ")
                || trimmed.startsWith("* [x] ") || trimmed.startsWith("* [X] ")) {
            bullet = "[x] ";
            bulletColor = AsciiUi.FG_GREEN;
            body = trimmed.substring(6);
        } else if (trimmed.startsWith("- [ ] ") || trimmed.startsWith("* [ ] ")) {
            bullet = "[ ] ";
            bulletColor = AsciiUi.FG_ACCENT;
            body = trimmed.substring(6);
        } else if ((trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ "))) {
            bullet = "• ";
            body = trimmed.substring(2);
        } else {
            int dot = trimmed.indexOf(". ");
            bullet = trimmed.substring(0, dot + 2);
            body = trimmed.substring(dot + 2);
        }

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        ssb.append(bullet);
        ssb.setSpan(new ForegroundColorSpan(bulletColor), 0, bullet.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new StyleSpan(Typeface.BOLD), 0, bullet.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.append(parseInline(body, AsciiUi.FG_TEXT));

        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(0f, 1.28f);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(ctx, 6 + Math.min(indent, 4) * 12), dp(ctx, 2), 0, dp(ctx, 3));
        return tv;
    }

    private static View makeBlockquote(Context ctx, String text) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 4);
        lp.bottomMargin = dp(ctx, 8);
        row.setLayoutParams(lp);

        View bar = new View(ctx);
        bar.setBackgroundColor(AsciiUi.FG_ACCENT);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                dp(ctx, 2), ViewGroup.LayoutParams.MATCH_PARENT);
        bLp.rightMargin = dp(ctx, 10);
        bar.setLayoutParams(bLp);
        row.addView(bar);

        TextView tv = new TextView(ctx);
        tv.setText(parseInline(text, AsciiUi.FG_MUTED));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(0f, 1.28f);
        tv.setTextIsSelectable(true);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);
        return row;
    }

    private static View makeCodeBlock(Context ctx, String lang, String code) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 4);
        lp.bottomMargin = dp(ctx, 10);
        box.setLayoutParams(lp);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 6), dp(ctx, 4));

        TextView lbl = AsciiUi.monoText(ctx, lang, AsciiUi.FG_ACCENT, 11f, true);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(lbl);

        final String copyPayload = code;
        hdr.addView(AsciiUi.flatButton(ctx, "copy", AsciiUi.FG_GREEN, AsciiUi.FG_ACCENT, false,
                10.5f, 8, 3, () -> {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("s0ma", copyPayload));
                        Toast.makeText(ctx, "copied code", Toast.LENGTH_SHORT).show();
                    }
                }));
        box.addView(hdr);
        box.addView(AsciiUi.hRule(ctx, AsciiUi.FG_ACCENT));

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(true);
        TextView codeTv = AsciiUi.monoText(ctx, code, AsciiUi.FG_GREEN, 12f, false);
        codeTv.setPadding(dp(ctx, 9), dp(ctx, 8), dp(ctx, 9), dp(ctx, 8));
        codeTv.setLineSpacing(0f, 1.24f);
        codeTv.setTextIsSelectable(true);
        hsv.addView(codeTv);
        box.addView(hsv);
        return box;
    }

    private static View makeTable(Context ctx, List<String[]> rows) {
        int cols = 0;
        for (String[] r : rows) cols = Math.max(cols, r.length);
        int[] widths = new int[cols];
        for (String[] r : rows) {
            for (int c = 0; c < r.length; c++) {
                widths[c] = Math.min(36, Math.max(widths[c], r[c].length()));
            }
        }

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        for (int r = 0; r < rows.size(); r++) {
            String[] row = rows.get(r);
            int lineStart = ssb.length();
            for (int c = 0; c < cols; c++) {
                if (c > 0) ssb.append(" │ ");
                String cell = c < row.length ? row[c] : "";
                if (cell.length() > 36) cell = cell.substring(0, 35) + "…";
                ssb.append(cell);
                for (int p = cell.length(); p < widths[c]; p++) ssb.append(' ');
            }
            if (r == 0) {
                ssb.setSpan(new ForegroundColorSpan(AsciiUi.FG_GREEN), lineStart, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD), lineStart, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.append('\n');
                int sepStart = ssb.length();
                for (int c = 0; c < cols; c++) {
                    if (c > 0) ssb.append("─┼─");
                    for (int p = 0; p < widths[c]; p++) ssb.append('─');
                }
                ssb.setSpan(new ForegroundColorSpan(AsciiUi.FG_ACCENT), sepStart, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                ssb.setSpan(new ForegroundColorSpan(AsciiUi.FG_TEXT), lineStart, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (r < rows.size() - 1) ssb.append('\n');
        }

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(true);
        hsv.setBackground(AsciiUi.outline(ctx, AsciiUi.BG_INSET, AsciiUi.FG_ACCENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 4);
        lp.bottomMargin = dp(ctx, 10);
        hsv.setLayoutParams(lp);

        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setLineSpacing(0f, 1.25f);
        tv.setPadding(dp(ctx, 9), dp(ctx, 7), dp(ctx, 9), dp(ctx, 7));
        tv.setTextIsSelectable(true);
        hsv.addView(tv);
        return hsv;
    }

    /** Parse inline markdown: `code`, **bold**, *italic*, ~~strike~~, [text](url). */
    private static SpannableStringBuilder parseInline(String src, int baseColor) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        int n = src.length();
        int i = 0;
        while (i < n) {
            char ch = src.charAt(i);
            // Inline code `...`
            if (ch == '`') {
                int end = src.indexOf('`', i + 1);
                if (end > i + 1) {
                    int s = out.length();
                    out.append(src.substring(i + 1, end));
                    out.setSpan(new ForegroundColorSpan(AsciiUi.FG_GREEN), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(AsciiUi.BG_INSET), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }
            // Bold **...**
            if (ch == '*' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("**", i + 2);
                if (end > i + 2) {
                    int s = out.length();
                    out.append(src.substring(i + 2, end));
                    out.setSpan(new StyleSpan(Typeface.BOLD), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(AsciiUi.FG_WHITE), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }
            // Strikethrough ~~...~~
            if (ch == '~' && i + 1 < n && src.charAt(i + 1) == '~') {
                int end = src.indexOf("~~", i + 2);
                if (end > i + 2) {
                    int s = out.length();
                    out.append(src.substring(i + 2, end));
                    out.setSpan(new StrikethroughSpan(), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(AsciiUi.FG_MUTED), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }
            // Italic *...*
            if (ch == '*' && (i + 1 < n && src.charAt(i + 1) != ' ')) {
                int end = src.indexOf('*', i + 1);
                if (end > i + 1) {
                    int s = out.length();
                    out.append(src.substring(i + 1, end));
                    out.setSpan(new StyleSpan(Typeface.ITALIC), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(baseColor), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }
            // Markdown link [label](url)
            if (ch == '[') {
                int closeB = src.indexOf("](", i + 1);
                if (closeB > i + 1) {
                    int closeP = src.indexOf(')', closeB + 2);
                    if (closeP > closeB + 2) {
                        int s = out.length();
                        out.append(src.substring(i + 1, closeB));
                        out.setSpan(new ForegroundColorSpan(AsciiUi.FG_GREEN), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new UnderlineSpan(), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = closeP + 1;
                        continue;
                    }
                }
            }
            int s = out.length();
            out.append(ch);
            out.setSpan(new ForegroundColorSpan(baseColor), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            i++;
        }
        return out;
    }

    private static boolean isHorizontalRule(String t) {
        if (t.length() < 3) return false;
        char c = t.charAt(0);
        if (c != '-' && c != '*' && c != '_') return false;
        int count = 0;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == c) count++;
            else if (ch != ' ') return false;
        }
        return count >= 3;
    }

    private static boolean isTableSeparator(String t) {
        if (!t.contains("-")) return false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch != '|' && ch != '-' && ch != ':' && ch != ' ') return false;
        }
        return true;
    }

    private static String[] splitTableRow(String line) {
        String s = line;
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
        String[] raw = s.split("\\|", -1);
        for (int i = 0; i < raw.length; i++) raw[i] = raw[i].trim();
        return raw;
    }

    private static boolean isListItem(String t) {
        if (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("+ ")) return true;
        int i = 0;
        while (i < t.length() && Character.isDigit(t.charAt(i))) i++;
        return i > 0 && i + 1 < t.length() && t.charAt(i) == '.' && t.charAt(i + 1) == ' ';
    }

    private static int countLeadingSpaces(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }

    private static int dp(Context ctx, int v) {
        return AsciiUi.dp(ctx, v);
    }
}
