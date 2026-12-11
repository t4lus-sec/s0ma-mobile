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
 * Pure flat monochrome phosphor terminal design system:
 * - Single flat #0C0C0C canvas everywhere (zero cards, zero depth, zero orange).
 * - #00FF00 phosphor green, #008F11 accent hairlines, #D4E6D4 readable body,
 *   #5FAFFF operator prompt, and #FF4444 strictly for errors/deny/stop.
 * - Flat 1dp outline buttons that hard-invert (#00FF00 fill / #0C0C0C text).
 */
final class AsciiUi {

    static final int BG_TERM = Color.parseColor("#0C0C0C");
    static final int BG_INSET = Color.parseColor("#141414");

    static final int FG_GREEN = Color.parseColor("#00FF00");
    static final int FG_ACCENT = Color.parseColor("#008F11");
    static final int FG_TEXT = Color.parseColor("#D4E6D4");
    static final int FG_WHITE = Color.parseColor("#FFFFFF");
    static final int FG_MUTED = Color.parseColor("#6A856A");
    static final int FG_BLUE = Color.parseColor("#5FAFFF");
    static final int FG_RED = Color.parseColor("#FF4444");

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

    /**
     * Mobile portrait edition of the OG `Alt+O` Eurorack Signal Patchbay
     * (33-column exact grid so it fits cleanly on any phone without wrapping).
     */
    static SpannableStringBuilder buildOverviewPatchbay(
            String target,
            String clientHost,
            boolean clientExec,
            boolean vmAccess,
            boolean busy,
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
        boolean cAct = "client".equals(tgt);
        boolean hAct = "host".equals(tgt);
        boolean vAct = "vm".equals(tgt);
        boolean hasClient = clientHost != null && !clientHost.isEmpty();

        int cCol = cAct ? FG_GREEN : (hasClient ? FG_TEXT : FG_MUTED);
        int hCol = hAct ? FG_GREEN : FG_TEXT;
        int vCol = vAct ? FG_GREEN : (vmAccess ? FG_TEXT : FG_RED);

        String cLabel = cAct ? "● CLI" : (hasClient ? "○ CLI" : "· CLI");
        String hLabel = hAct ? "● HOST" : "○ HOST";
        String vLabel = !vmAccess ? "× VM" : (vAct ? "● VM" : "○ VM");

        // Row 0: Top Bezel (33 cols exact)
        appendSpan(s, "╔═[", FG_ACCENT, false);
        appendSpan(s, "⊕", FG_GREEN, true);
        appendSpan(s, "]═══ ", FG_ACCENT, false);
        appendSpan(s, "SIGNAL PATCHBAY", FG_GREEN, true);
        appendSpan(s, " ═══[", FG_ACCENT, false);
        appendSpan(s, "⊕", FG_GREEN, true);
        appendSpan(s, "]═╗\n", FG_ACCENT, false);

        // Row 1: Module tops (33 cols exact: 4 + 7 + 2 + 8 + 2 + 6 + 4)
        appendSpan(s, "║   ", FG_ACCENT, false);
        appendSpan(s, "┌─────┐", cAct ? FG_GREEN : FG_ACCENT, cAct);
        appendSpan(s, "  ", FG_ACCENT, false);
        appendSpan(s, "┌──────┐", hAct ? FG_GREEN : FG_ACCENT, hAct);
        appendSpan(s, "  ", FG_ACCENT, false);
        appendSpan(s, "┌────┐", vAct ? FG_GREEN : FG_ACCENT, vAct);
        appendSpan(s, "   ║\n", FG_ACCENT, false);

        // Row 2: Module bodies + patch cables (33 cols exact)
        appendSpan(s, "║   ", FG_ACCENT, false);
        appendSpan(s, "│", cAct ? FG_GREEN : FG_ACCENT, cAct);
        appendSpan(s, padCenter(cLabel, 5), cCol, cAct);
        appendSpan(s, hasClient ? "├" : "│", cAct ? FG_GREEN : FG_ACCENT, cAct);
        appendSpan(s, hasClient ? (clientExec ? "══" : "──") : "  ", cAct ? FG_GREEN : FG_ACCENT, cAct);
        appendSpan(s, hasClient ? "┤" : "│", hAct ? FG_GREEN : FG_ACCENT, hAct);
        appendSpan(s, padCenter(hLabel, 6), hCol, hAct);
        appendSpan(s, vmAccess ? "├" : "│", hAct ? FG_GREEN : FG_ACCENT, hAct);
        appendSpan(s, vmAccess ? (vAct ? "══" : "──") : "××", vAct ? FG_GREEN : (vmAccess ? FG_ACCENT : FG_RED), vAct);
        appendSpan(s, vmAccess ? "┤" : "│", vAct ? FG_GREEN : FG_ACCENT, vAct);
        appendSpan(s, padCenter(vLabel, 4), vCol, vAct);
        appendSpan(s, "│", vAct ? FG_GREEN : FG_ACCENT, vAct);
        appendSpan(s, "   ║\n", FG_ACCENT, false);

        // Row 3: Module bottoms with HOST stem at col 16 (33 cols exact)
        appendSpan(s, "║   ", FG_ACCENT, false);
        appendSpan(s, "└─────┘", cAct ? FG_GREEN : FG_ACCENT, cAct);
        appendSpan(s, "  ", FG_ACCENT, false);
        appendSpan(s, "└──┬───┘", hAct ? FG_GREEN : FG_ACCENT, hAct);
        appendSpan(s, "  ", FG_ACCENT, false);
        appendSpan(s, "└────┘", vAct ? FG_GREEN : FG_ACCENT, vAct);
        appendSpan(s, "   ║\n", FG_ACCENT, false);

        // Row 4: Chamber Divider with ┼ directly under HOST ┬ at col 16 (33 cols exact)
        appendSpan(s, "╟───────────────┼───────────────╢\n", FG_ACCENT, false);

        // Row 5: CDP Browser (15 inner) | VU Context Bar (15 inner)
        String br = (browserAccess == null || browserAccess.isEmpty()) ? "off" : browserAccess.toLowerCase();
        String brGlyph = "full".equals(br) ? "●" : ("read".equals(br) ? "◐" : "○");
        int brCol = "off".equals(br) ? FG_MUTED : FG_GREEN;

        String bar;
        String pctStr;
        if (ctxWindow > 0) {
            int pct = (int) Math.min(100, Math.round((ctxUsed * 100.0) / ctxWindow));
            bar = blockBar(pct, 8);
            pctStr = String.format("%3d%%", pct);
        } else {
            bar = "░░░░░░░░";
            pctStr = " --%";
        }

        appendSpan(s, "║ ", FG_ACCENT, false);
        appendSpan(s, "CDP ", FG_TEXT, true);
        appendSpan(s, padRight(brGlyph + " " + br, 10), brCol, !"off".equals(br));
        appendSpan(s, "│ ", FG_ACCENT, false);
        appendSpan(s, "CTX ", FG_TEXT, true);
        appendSpan(s, bar, FG_GREEN, false);
        appendSpan(s, "  ║\n", FG_ACCENT, false);

        // Row 6: Active state (15 inner) | Token counts (15 inner)
        String stText = busy ? "● active" : "○ idle";
        String tokText = ctxWindow > 0
                ? shortTokens(ctxUsed) + "/" + shortTokens(ctxWindow) + " " + pctStr.trim()
                : "measuring";
        appendSpan(s, "║ ", FG_ACCENT, false);
        appendSpan(s, padRight(stText, 14), busy ? FG_GREEN : FG_MUTED, busy);
        appendSpan(s, "│ ", FG_ACCENT, false);
        appendSpan(s, padRight(tokText, 14), FG_MUTED, false);
        appendSpan(s, "║\n", FG_ACCENT, false);

        // Row 7: Lower Bus Divider (33 cols exact)
        appendSpan(s, "╟───────────────┴───────────────╢\n", FG_ACCENT, false);

        // Row 8: Hardware Toggle LED Bank (33 cols exact)
        String thinkShort = (reasoning == null ? "auto" : reasoning.replace("forced ", "")).trim();
        if (thinkShort.length() > 6) thinkShort = thinkShort.substring(0, 6);
        appendSpan(s, "║ ", FG_ACCENT, false);
        appendSpan(s, "LP ", FG_MUTED, false);
        appendSpan(s, looping ? "●" : "○", looping ? FG_GREEN : FG_MUTED, looping);
        appendSpan(s, " │ ", FG_ACCENT, false);
        appendSpan(s, "AP ", FG_MUTED, false);
        appendSpan(s, approvalOn ? "●" : "○", approvalOn ? FG_GREEN : FG_MUTED, approvalOn);
        appendSpan(s, " │ ", FG_ACCENT, false);
        appendSpan(s, "VC ", FG_MUTED, false);
        appendSpan(s, voiceOn ? "●" : "○", voiceOn ? FG_GREEN : FG_MUTED, voiceOn);
        appendSpan(s, " │ ", FG_ACCENT, false);
        appendSpan(s, padRight("MCP " + mcpOk + "/" + mcpTotal, 9), mcpOk > 0 ? FG_GREEN : FG_MUTED, false);
        appendSpan(s, "║\n", FG_ACCENT, false);

        // Row 9: Bottom Bezel with Rack Screws (33 cols exact)
        appendSpan(s, "╚═[", FG_ACCENT, false);
        appendSpan(s, "⊕", FG_GREEN, true);
        appendSpan(s, "]═════ ", FG_ACCENT, false);
        appendSpan(s, padCenter("MODE:" + thinkShort.toUpperCase(), 11), FG_TEXT, false);
        appendSpan(s, " ═════[", FG_ACCENT, false);
        appendSpan(s, "⊕", FG_GREEN, true);
        appendSpan(s, "]═╝", FG_ACCENT, false);

        return s;
    }
}
