package com.s0ma.mobile;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.regex.Pattern;

/**
 * Pure flat terminal design system:
 * - Single flat #0C0C0C canvas everywhere (zero cards, zero elevation, zero depth).
 * - Crisp #00FF00 phosphor green & #008F11 accent hairline rules.
 * - Flat outline buttons that hard-invert (#00FF00 fill / #0C0C0C text) on press or active state.
 */
final class AsciiUi {

    // Core monochrome terminal palette
    static final int BG_TERM = Color.parseColor("#0C0C0C");
    static final int BG_INSET = Color.parseColor("#141414");

    static final int FG_GREEN = Color.parseColor("#00FF00");
    static final int FG_ACCENT = Color.parseColor("#008F11");
    static final int FG_TEXT = Color.parseColor("#D4E6D4");
    static final int FG_WHITE = Color.parseColor("#FFFFFF");
    static final int FG_MUTED = Color.parseColor("#6A856A");
    static final int FG_BLUE = Color.parseColor("#5FAFFF");
    static final int FG_AMBER = Color.parseColor("#FFAA00");
    static final int FG_RED = Color.parseColor("#FF4444");

    private static final Pattern ANSI_CSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern ANSI_OSC = Pattern.compile("\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)");
    private static final Pattern ANSI_ESC = Pattern.compile("\\u001B[@-Z\\\\-_]");

    private AsciiUi() {}

    static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    /** Flat 0dp outline box with 1dp hairline border. */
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

    /**
     * Flat terminal button: #0C0C0C background with 1dp border, flashing hard-inverted on tap.
     * Use {@link #statefulButton} when {@code onClick} itself restyles the button.
     */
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
            sb.append(i < filled ? '#' : '-');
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

    /**
     * Flat pure-ASCII terminal schematic (drawn directly onto #0C0C0C, no card chrome).
     */
    static String buildPatchbayAscii(
            String target,
            String clientHost,
            boolean clientExec,
            boolean busy,
            long ctxUsed,
            long ctxWindow,
            String browserAccess,
            boolean approvalOn
    ) {
        String tgt = (target == null || target.isEmpty()) ? "vm" : target.toLowerCase();
        String cNode = "client".equals(tgt) ? "*CLIENT*" : (clientHost != null && !clientHost.isEmpty() ? "[client]" : " client ");
        String hNode = "host".equals(tgt) ? "*HOST*" : "[host]";
        String vNode = "vm".equals(tgt) ? "*VM*" : "[vm]";

        String link1 = (clientHost != null && !clientHost.isEmpty()) ? (clientExec ? "===" : "...") : "   ";
        String routeLine = "  " + cNode + link1 + hNode + "===" + vNode;

        String ctxLine;
        if (ctxWindow > 0) {
            int pct = (int) Math.min(100, Math.round((ctxUsed * 100.0) / ctxWindow));
            ctxLine = String.format("  ctx     [%s] %3d%%  %s/%s",
                    blockBar(pct, 12), pct, shortTokens(ctxUsed), shortTokens(ctxWindow));
        } else {
            ctxLine = "  ctx     [------------]  --%  measuring";
        }

        String tgtLabel = tgt;
        if ("client".equals(tgt) && clientHost != null && !clientHost.isEmpty()) {
            tgtLabel += " (" + clientHost + ")";
        }
        String stateLabel = busy ? "active" : "idle";
        String brLabel = (browserAccess == null || browserAccess.isEmpty()) ? "off" : browserAccess.toLowerCase();
        String apLabel = approvalOn ? "approval:on" : "approval:off";

        return "> patchbay\n"
                + routeLine + "\n"
                + "  target  " + tgtLabel + "\n"
                + ctxLine + "\n"
                + "  state   " + stateLabel + " · " + apLabel + " · web:" + brLabel;
    }
}
