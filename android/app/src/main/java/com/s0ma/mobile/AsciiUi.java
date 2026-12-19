package com.s0ma.mobile;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.regex.Pattern;

/**
 * Exact s0ma TUI design system (Ubuntu Ptyxis "Breath" Dark + src/style.rs + src/terminal.rs):
 * - Single flat #080D14 Breath navy-charcoal canvas everywhere (#101720 inset).
 * - #1ABC9C Breath cyan-teal primary chrome (tabs, cursor, headings, buttons, code),
 *   #16A085 deep teal hairlines/borders, #40E0D0 bright teal WARN/attention,
 *   #33FF33 CRT phosphor green (s0ma>, markdown #, [*], [+]), #5FAFFF operator you>,
 *   #3DAEE9 links, #DCE6EC readable body, #7F8C8D muted, and #EE5454 errors/deny/stop.
 * - Flat 1dp outline buttons that hard-invert.
 */
final class AsciiUi {

    static final int BG_TERM   = Color.parseColor("#080D14");
    static final int BG_INSET  = Color.parseColor("#101720");

    static final int FG_TEAL   = Color.parseColor("#1ABC9C");
    static final int FG_ACCENT = Color.parseColor("#16A085");
    static final int FG_WARN   = Color.parseColor("#40E0D0");
    static final int FG_GREEN  = Color.parseColor("#33FF33");
    static final int FG_TEXT   = Color.parseColor("#DCE6EC");
    static final int FG_WHITE  = Color.parseColor("#FFFFFF");
    static final int FG_MUTED  = Color.parseColor("#7F8C8D");
    static final int FG_BLUE   = Color.parseColor("#5FAFFF");
    static final int FG_LINK   = Color.parseColor("#3DAEE9");
    static final int FG_RED    = Color.parseColor("#EE5454");

    private static final Pattern ANSI_CSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern ANSI_OSC = Pattern.compile("\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)");
    private static final Pattern ANSI_ESC = Pattern.compile("\\u001B[@-Z\\\\-_]");

    private AsciiUi() {}

    static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    static GradientDrawable outline(Context ctx, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(0f);
        d.setStroke(dp(ctx, 1), stroke);
        return d;
    }

    static View hRule(Context ctx, int color) {
        View v = new View(ctx);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)));
        return v;
    }

    static TextView monoText(Context ctx, String text, int color, float sp, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL);
        return tv;
    }

    /** Flat terminal button with crisp hard-invert tap flash. */
    static TextView flatButton(
            Context ctx,
            String label,
            int fg,
            int border,
            boolean inverted,
            float sp,
            int padH,
            int padV,
            Runnable onClick
    ) {
        TextView tv = monoText(ctx, label, inverted ? BG_TERM : fg, sp, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV));
        tv.setBackground(outline(ctx, inverted ? fg : BG_TERM, inverted ? fg : border));
        tv.setClickable(true);
        tv.setOnClickListener(v -> {
            tv.setBackground(outline(ctx, inverted ? BG_TERM : fg, fg));
            tv.setTextColor(inverted ? fg : BG_TERM);
            v.postDelayed(() -> {
                tv.setBackground(outline(ctx, inverted ? fg : BG_TERM, inverted ? fg : border));
                tv.setTextColor(inverted ? BG_TERM : fg);
                if (onClick != null) onClick.run();
            }, 65);
        });
        return tv;
    }

    /** Flat button whose colors/invert state are managed dynamically via {@link #styleFlatButton}. */
    static TextView statefulButton(
            Context ctx,
            String label,
            int fg,
            int border,
            boolean inverted,
            float sp,
            int padH,
            int padV,
            Runnable onClick
    ) {
        TextView tv = monoText(ctx, label, inverted ? BG_TERM : fg, sp, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV));
        tv.setBackground(outline(ctx, inverted ? fg : BG_TERM, inverted ? fg : border));
        tv.setClickable(true);
        tv.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return tv;
    }

    static void styleFlatButton(Context ctx, TextView tv, int fg, int border, boolean inverted) {
        tv.setBackground(outline(ctx, inverted ? fg : BG_TERM, inverted ? fg : border));
        tv.setTextColor(inverted ? BG_TERM : fg);
    }

    static Button dialogButton(Context ctx, String label, int accent, boolean inverted) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(inverted ? BG_TERM : accent);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(outline(ctx, inverted ? accent : BG_TERM, accent));
        b.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        b.setLayoutParams(lp);
        return b;
    }

    static String stripAnsi(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = ANSI_OSC.matcher(raw).replaceAll("");
        s = ANSI_CSI.matcher(s).replaceAll("");
        s = ANSI_ESC.matcher(s).replaceAll("");
        return s.replace("\r\n", "\n").replace("\r", "");
    }

    static String blockBar(int pct, int width) {
        int clamped = Math.max(0, Math.min(100, pct));
        int filled = Math.round((clamped / 100.0f) * width);
        StringBuilder sb = new StringBuilder(width);
        for (int i = 0; i < width; i++) {
            sb.append(i < filled ? '▓' : '░');
        }
        return sb.toString();
    }

    static String shortTokens(long n) {
        if (n >= 1_000_000) {
            return String.format("%.2fM", n / 1_000_000.0);
        }
        if (n >= 1_000) {
            return String.format("%dk", Math.round(n / 1000.0));
        }
        return String.valueOf(n);
    }

    private static void appendSpan(SpannableStringBuilder ssb, String text, int color, boolean bold) {
        int start = ssb.length();
        ssb.append(text);
        ssb.setSpan(new ForegroundColorSpan(color), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) {
            ssb.setSpan(new StyleSpan(Typeface.BOLD), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static String padCenter(String s, int width) {
        if (s.length() >= width) return s.substring(0, width);
        int left = (width - s.length()) / 2;
        int right = width - s.length() - left;
        StringBuilder sb = new StringBuilder(width);
        for (int i = 0; i < left; i++) sb.append(' ');
        sb.append(s);
        for (int i = 0; i < right; i++) sb.append(' ');
        return sb.toString();
    }

    private static String padRight(String s, int width) {
        if (s.length() >= width) return s.substring(0, width);
        StringBuilder sb = new StringBuilder(width);
        sb.append(s);
        while (sb.length() < width) sb.append(' ');
        return sb.toString();
    }

    static int markColor(String mark) {
        if (mark == null) return FG_MUTED;
        switch (mark.trim()) {
            case "[*]":
            case "[+]":
                return FG_GREEN;
            case "[-]":
                return FG_RED;
            case "[!]":
                return FG_WARN;
            case "[?]":
            case "[~]":
            case "[ ]":
            default:
                return FG_MUTED;
        }
    }

    /**
     * Mobile portrait edition of the OG `Alt+O` Eurorack Signal Patchbay
     * (37-column exact grid using canonical s0ma marks and MACH labeling).
     */
    static SpannableStringBuilder buildOverviewPatchbay(
            String target,
            String clientHost,
            boolean clientExec,
            boolean vmAccess,
            boolean busy,
            boolean down,
            long ctxUsed,
            long ctxWindow,
            String browserAccess,
            boolean looping,
            boolean approvalOn,
            boolean voiceOn,
            int mcpOk,
            int mcpTotal,
            String reasoning
    ) {
        SpannableStringBuilder s = new SpannableStringBuilder();
        String tgt = (target == null || target.isEmpty()) ? "vm" : target.toLowerCase();
        boolean cAct = !down && "client".equals(tgt);
        boolean hAct = !down && "host".equals(tgt);
        boolean vAct = !down && "vm".equals(tgt) && vmAccess;
        boolean hasClient = clientHost != null && !clientHost.isEmpty();

        int cCol = down ? FG_RED : (cAct ? FG_GREEN : (hasClient ? FG_TEXT : FG_MUTED));
        int hCol = down ? FG_RED : (hAct ? FG_GREEN : FG_TEXT);
        int mCol = (down || !vmAccess) ? FG_RED : (vAct ? FG_GREEN : FG_TEXT);

        String cLabel = down ? "[-] CLI" : (cAct ? "[*] CLI" : "[ ] CLI");
        String hLabel = down ? "[-] HOST" : (hAct ? "[*] HOST" : "[ ] HOST");
        String mLabel = (down || !vmAccess) ? "[-] MACH" : (vAct ? "[*] MACH" : "[ ] MACH");

        int bezelCol = down ? FG_RED : FG_ACCENT;
        int jewelCol = down ? FG_RED : FG_WARN;

        // Row 0: Top Bezel (37 cols exact)
        appendSpan(s, "╔═[", bezelCol, false);
        appendSpan(s, "⊕", jewelCol, true);
        appendSpan(s, "]═════ ", bezelCol, false);
        appendSpan(s, "SIGNAL PATCHBAY", jewelCol, true);
        appendSpan(s, " ═════[", bezelCol, false);
        appendSpan(s, "⊕", jewelCol, true);
        appendSpan(s, "]═╗\n", bezelCol, false);

        // Row 1: Module tops (37 cols exact: 2 + 9 + 2 + 10 + 2 + 10 + 2)
        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, "┌───────┐", cAct ? FG_GREEN : bezelCol, cAct);
        appendSpan(s, "  ", bezelCol, false);
        appendSpan(s, "┌────────┐", hAct ? FG_GREEN : bezelCol, hAct);
        appendSpan(s, "  ", bezelCol, false);
        appendSpan(s, "┌────────┐", vAct ? FG_GREEN : ((down || !vmAccess) ? FG_RED : bezelCol), vAct);
        appendSpan(s, " ║\n", bezelCol, false);

        // Row 2: Module bodies + patch cables (37 cols exact)
        String cable1 = hasClient ? (down ? "--" : (clientExec ? "══" : "──")) : "  ";
        String cable2 = (down || !vmAccess) ? "--" : (vAct ? "══" : "──");
        int cable1Col = down ? FG_RED : (cAct ? FG_GREEN : FG_ACCENT);
        int cable2Col = (down || !vmAccess) ? FG_RED : (vAct ? FG_GREEN : FG_ACCENT);

        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, "│", cAct ? FG_GREEN : bezelCol, cAct);
        appendSpan(s, padCenter(cLabel, 7), cCol, cAct || down);
        appendSpan(s, hasClient ? "├" : "│", cAct ? FG_GREEN : bezelCol, cAct);
        appendSpan(s, cable1, cable1Col, cAct);
        appendSpan(s, hasClient ? "┤" : "│", hAct ? FG_GREEN : bezelCol, hAct);
        appendSpan(s, padCenter(hLabel, 8), hCol, hAct || down);
        appendSpan(s, vmAccess ? "├" : "│", hAct ? FG_GREEN : bezelCol, hAct);
        appendSpan(s, cable2, cable2Col, vAct);
        appendSpan(s, vmAccess ? "┤" : "│", vAct ? FG_GREEN : ((down || !vmAccess) ? FG_RED : bezelCol), vAct);
        appendSpan(s, padCenter(mLabel, 8), mCol, vAct || down || !vmAccess);
        appendSpan(s, "│", vAct ? FG_GREEN : ((down || !vmAccess) ? FG_RED : bezelCol), vAct);
        appendSpan(s, " ║\n", bezelCol, false);

        // Row 3: Module bottoms with HOST stem at col 18 (37 cols exact)
        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, "└───────┘", cAct ? FG_GREEN : bezelCol, cAct);
        appendSpan(s, "  ", bezelCol, false);
        appendSpan(s, "└────┬───┘", hAct ? FG_GREEN : bezelCol, hAct);
        appendSpan(s, "  ", bezelCol, false);
        appendSpan(s, "└────────┘", vAct ? FG_GREEN : ((down || !vmAccess) ? FG_RED : bezelCol), vAct);
        appendSpan(s, " ║\n", bezelCol, false);

        // Row 4: Chamber Divider with ┼ directly under HOST ┬ at col 18 (37 cols exact)
        appendSpan(s, "╟─────────────────┼─────────────────╢\n", bezelCol, false);

        // Row 5: CDP Browser (17 inner) | VU Context Bar (17 inner)
        String br = (browserAccess == null || browserAccess.isEmpty()) ? "off" : browserAccess.toLowerCase();
        String brMark = down ? "[-]" : ("full".equals(br) ? "[+]" : ("read".equals(br) ? "[~]" : "[ ]"));
        String brText = down ? "down" : br;
        int brCol = down ? FG_RED : ("off".equals(br) ? FG_MUTED : FG_GREEN);

        String bar;
        String pctStr;
        if (down) {
            bar = "──────────";
            pctStr = " --%";
        } else if (ctxWindow > 0) {
            int pct = (int) Math.min(100, Math.round((ctxUsed * 100.0) / ctxWindow));
            bar = blockBar(pct, 10);
            pctStr = String.format("%3d%%", pct);
        } else {
            bar = "░░░░░░░░░░";
            pctStr = " --%";
        }

        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, "CDP ", FG_TEXT, true);
        appendSpan(s, padRight(brMark + " " + brText, 12), brCol, down || !"off".equals(br));
        appendSpan(s, "│ ", bezelCol, false);
        appendSpan(s, "CTX ", FG_TEXT, true);
        appendSpan(s, bar, down ? FG_RED : FG_GREEN, false);
        appendSpan(s, "  ║\n", bezelCol, false);

        // Row 6: Active/Down state (17 inner) | Token counts (17 inner)
        String stText = down ? "[-] down" : (busy ? "[*] active" : "[ ] idle");
        int stCol = down ? FG_RED : (busy ? FG_GREEN : FG_MUTED);
        String tokText = down
                ? "[-] unavailable"
                : (ctxWindow > 0
                        ? shortTokens(ctxUsed) + "/" + shortTokens(ctxWindow) + " " + pctStr.trim()
                        : "measuring");
        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, padRight(stText, 16), stCol, down || busy);
        appendSpan(s, "│ ", bezelCol, false);
        appendSpan(s, padRight(tokText, 16), down ? FG_RED : FG_MUTED, false);
        appendSpan(s, "║\n", bezelCol, false);

        // Row 7: Lower Bus Divider (37 cols exact)
        appendSpan(s, "╟─────────────────┴─────────────────╢\n", bezelCol, false);

        // Row 8: Hardware Toggle Bank (37 cols exact: 1 + 1 + 5 + 3 + 5 + 3 + 5 + 3 + 10 + 1)
        String thinkShort = (reasoning == null ? "auto" : reasoning.replace("forced ", "")).trim();
        if (thinkShort.length() > 7) thinkShort = thinkShort.substring(0, 7);
        String lpMark = down ? "[-]" : (looping ? "[+]" : "[ ]");
        String apMark = down ? "[-]" : (approvalOn ? "[+]" : "[ ]");
        String vcMark = down ? "[-]" : (voiceOn ? "[+]" : "[ ]");
        appendSpan(s, "║ ", bezelCol, false);
        appendSpan(s, "LP", FG_MUTED, false);
        appendSpan(s, lpMark, down ? FG_RED : (looping ? FG_GREEN : FG_MUTED), !down && looping);
        appendSpan(s, " │ ", bezelCol, false);
        appendSpan(s, "AP", FG_MUTED, false);
        appendSpan(s, apMark, down ? FG_RED : (approvalOn ? FG_GREEN : FG_MUTED), !down && approvalOn);
        appendSpan(s, " │ ", bezelCol, false);
        appendSpan(s, "VC", FG_MUTED, false);
        appendSpan(s, vcMark, down ? FG_RED : (voiceOn ? FG_GREEN : FG_MUTED), !down && voiceOn);
        appendSpan(s, " │ ", bezelCol, false);
        appendSpan(s, padRight("MCP " + mcpOk + "/" + mcpTotal, 10), down ? FG_RED : (mcpOk > 0 ? FG_GREEN : FG_MUTED), false);
        appendSpan(s, "║\n", bezelCol, false);

        // Row 9: Bottom Bezel with Rack Screws (37 cols exact)
        appendSpan(s, "╚═[", bezelCol, false);
        appendSpan(s, "⊕", jewelCol, true);
        appendSpan(s, "]══════ ", bezelCol, false);
        appendSpan(s, padCenter("MODE:" + thinkShort.toUpperCase(), 13), FG_TEXT, false);
        appendSpan(s, " ══════[", bezelCol, false);
        appendSpan(s, "⊕", jewelCol, true);
        appendSpan(s, "]═╝", bezelCol, false);

        return s;
    }
}
