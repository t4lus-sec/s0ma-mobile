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
 * 100% ASCII / CRT Cyberdeck styling primitives:
 * zero rounded Material corners (0dp everywhere), 1dp crisp phosphor borders,
 * monospace typography, box-drawing meters, and ANSI stripping for native text.
 */
final class AsciiUi {

    static final int BG_DARK = Color.parseColor("#080D14");
    static final int BG_PANEL = Color.parseColor("#0B121C");
    static final int BG_HEADER = Color.parseColor("#0E1826");
    static final int BG_CODE = Color.parseColor("#060A10");
    static final int BG_ACTIVE = Color.parseColor("#113326");
    static final int BG_WARN = Color.parseColor("#2A1717");
    static final int BG_AMBER = Color.parseColor("#262010");

    static final int BORDER_DIM = Color.parseColor("#1E3245");
    static final int BORDER_MID = Color.parseColor("#2E4D63");

    static final int FG_MAIN = Color.parseColor("#D8E6E3");
    static final int FG_DIM = Color.parseColor("#758D99");
    static final int FG_GREEN = Color.parseColor("#33FF33");
    static final int FG_TEAL = Color.parseColor("#40E0D0");
    static final int FG_BLUE = Color.parseColor("#5FAFFF");
    static final int FG_AMBER = Color.parseColor("#F0B44C");
    static final int FG_RED = Color.parseColor("#FF5C5C");

    private static final Pattern ANSI_CSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern ANSI_OSC = Pattern.compile("\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)");
    private static final Pattern ANSI_ESC = Pattern.compile("\\u001B[@-Z\\\\-_]");

    private AsciiUi() {}

    static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    /** Crisp 0dp square ASCII frame with 1dp phosphor border. */
    static GradientDrawable box(Context ctx, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(0f);
        d.setStroke(dp(ctx, 1), stroke);
        return d;
    }

    /** Crisp 0dp square frame with thicker 2dp accent border (approvals / active). */
    static GradientDrawable boxThick(Context ctx, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(0f);
        d.setStroke(dp(ctx, 2), stroke);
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

    static TextView asciiButton(
            Context ctx,
            String label,
            int fg,
            int fill,
            int border,
            float sp,
            int padH,
            int padV,
            Runnable onClick
    ) {
        TextView tv = monoText(ctx, label, fg, sp, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV));
        tv.setBackground(box(ctx, fill, border));
        tv.setClickable(true);
        tv.setOnClickListener(v -> {
            v.setAlpha(0.55f);
            v.postDelayed(() -> v.setAlpha(1.0f), 90);
            if (onClick != null) onClick.run();
        });
        return tv;
    }

    static Button asciiDialogButton(Context ctx, String label, int fill, int fg) {
        Button b = new Button(ctx);
        b.setText("[ " + label + " ]");
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(box(ctx, fill, fg == FG_DIM ? BORDER_DIM : fg));
        b.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        b.setLayoutParams(lp);
        return b;
    }

    /** Strip ANSI escape sequences while keeping readable UTF-8 text and newlines. */
    static String stripAnsi(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = ANSI_OSC.matcher(raw).replaceAll("");
        s = ANSI_CSI.matcher(s).replaceAll("");
        s = ANSI_ESC.matcher(s).replaceAll("");
        return s.replace("\r\n", "\n").replace("\r", "");
    }

    /** Render a 10-cell ASCII block bar: e.g. ▓▓▓▓▓▓░░░░. */
    static String blockBar(int pct, int width) {
        int clamped = Math.max(0, Math.min(100, pct));
        int filled = Math.round((clamped / 100.0f) * width);
        StringBuilder sb = new StringBuilder(width);
        for (int i = 0; i < width; i++) {
            sb.append(i < filled ? '▓' : '░');
        }
        return sb.toString();
    }

    /** Format compact token count like 412k or 850k. */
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
     * Build the live ASCII Eurorack Signal Patchbay faceplate for the [⊞ DECK] tab.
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
        String cNode = "client".equals(tgt) ? "▓CLIENT▓" : (clientHost != null && !clientHost.isEmpty() ? "[CLIENT]" : "·client·");
        String hNode = "host".equals(tgt) ? "▓HOST▓" : "[HOST]";
        String vNode = "vm".equals(tgt) ? "▓VM▓" : "[VM]";

        String link1 = (clientHost != null && !clientHost.isEmpty()) ? (clientExec ? "══" : "··") : "  ";
        String routeLine = "  " + cNode + link1 + hNode + "══" + vNode;

        String ctxLine;
        if (ctxWindow > 0) {
            int pct = (int) Math.min(100, Math.round((ctxUsed * 100.0) / ctxWindow));
            ctxLine = String.format("  CTX %s %3d%%  %s/%s",
                    blockBar(pct, 10), pct, shortTokens(ctxUsed), shortTokens(ctxWindow));
        } else {
            ctxLine = "  CTX ░░░░░░░░░░  --%  (measuring)";
        }

        String tgtLabel = tgt.toUpperCase();
        if ("client".equals(tgt) && clientHost != null && !clientHost.isEmpty()) {
            tgtLabel += " (" + clientHost + ")";
        }
        String stateLabel = busy ? "◉ ACTIVE" : "● IDLE";
        String brLabel = (browserAccess == null || browserAccess.isEmpty()) ? "OFF" : browserAccess.toUpperCase();
        String apLabel = approvalOn ? "GUARD:ON" : "GUARD:OFF";

        return "╔═[⊕]══ SIGNAL PATCHBAY ══[⊕]═╗\n"
                + routeLine + "\n"
                + "  ROUTE : " + tgtLabel + "\n"
                + ctxLine + "\n"
                + "  STATE : " + stateLabel + "  " + apLabel + "\n"
                + "  WEB   : " + brLabel + "\n"
                + "╚═════════════════════════════╝";
    }
}
