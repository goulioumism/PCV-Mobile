package gr.pcvmobile.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small design system: colours, shapes, text styles and buttons, all built in code. */
final class Ui {
    private Ui() {}

    static final int BG = 0xFF0B0E13;
    static final int SURFACE = 0xFF141922;
    static final int SURFACE2 = 0xFF1C2330;
    static final int OUTLINE = 0xFF283142;
    static final int TEXT = 0xFFE8EDF4;
    static final int MUTED = 0xFF8A96A8;
    static final int ACCENT = 0xFF2DD4BF;
    static final int ACCENT_SOFT = 0x332DD4BF;
    static final int AMBER = 0xFFFBBF24;
    static final int AMBER_SOFT = 0x33FBBF24;
    static final int RED = 0xFFF87171;
    static final int GREEN = 0xFF4ADE80;
    static final int BLUE = 0xFF60A5FA;

    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface CONDENSED = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    static final Typeface MONO = Typeface.MONOSPACE;

    enum Style { PRIMARY, TONAL, OUTLINE, WARN, CHIP, CHIP_ON }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(int fill, float radiusPx, int stroke, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        if (strokePx > 0) g.setStroke(strokePx, stroke);
        return g;
    }

    static Drawable ripple(Drawable content, int rippleColour, float radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColour), content, shape(0xFFFFFFFF, radiusPx, 0, 0));
    }

    static TextView text(Context c, String s, float sp, int colour) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(colour);
        return t;
    }

    /** Small uppercase label, e.g. above a value. */
    static TextView caption(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.ROOT), 11, MUTED);
        t.setTypeface(MEDIUM);
        t.setLetterSpacing(0.08f);
        return t;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(shape(SURFACE, dp(c, 18), OUTLINE, 1));
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    static LinearLayout.LayoutParams margins(Context c, int w, int h, float weight, int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h, weight);
        lp.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return lp;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static Button button(Context c, String label, Style style, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTypeface(MEDIUM);
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        boolean chip = style == Style.CHIP || style == Style.CHIP_ON;
        b.setMinHeight(0);
        b.setMinimumHeight(dp(c, chip ? 34 : 40));
        b.setTextSize(chip ? 13 : 14);
        int ph = dp(c, chip ? 14 : 18), pv = dp(c, chip ? 6 : 9);
        b.setPadding(ph, pv, ph, pv);
        styleButton(b, style);
        return b;
    }

    static void styleButton(Button b, Style style) {
        Context c = b.getContext();
        float r = dp(c, 100);
        int fill, stroke = 0, strokeW = 0, txt;
        switch (style) {
            case PRIMARY: fill = ACCENT; txt = 0xFF04221F; break;
            case WARN: fill = AMBER; txt = 0xFF2A1D00; break;
            case OUTLINE: fill = 0x00000000; stroke = OUTLINE; strokeW = dp(c, 1); txt = TEXT; break;
            case CHIP_ON: fill = ACCENT_SOFT; stroke = ACCENT; strokeW = dp(c, 1); txt = ACCENT; break;
            case CHIP: fill = SURFACE2; stroke = OUTLINE; strokeW = dp(c, 1); txt = TEXT; break;
            case TONAL:
            default: fill = SURFACE2; txt = TEXT; break;
        }
        b.setBackground(ripple(shape(fill, r, stroke, strokeW), 0x33FFFFFF, r));
        b.setTextColor(txt);
    }

    static int lerp(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }
}
