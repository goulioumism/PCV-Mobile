package gr.pcvmobile.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.Locale;

/** 240° arc gauge with value, unit, optional target marker and red zone. */
final class GaugeView extends View {
    private final String label;
    private final String unit;
    private final double min, max;
    private final int decimals;
    private double redFrom = Double.NaN;
    private double value = Double.NaN;
    private double target = Double.NaN;
    private String valueText;

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint red = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final float d;
    private int colour = Ui.ACCENT;

    GaugeView(Context c, String label, String unit, double min, double max, int decimals) {
        super(c);
        this.label = label;
        this.unit = unit;
        this.min = min;
        this.max = max;
        this.decimals = decimals;
        d = c.getResources().getDisplayMetrics().density;
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);
        track.setStrokeWidth(10 * d);
        track.setColor(Ui.SURFACE2);
        arc.set(track);
        red.set(track);
        red.setStrokeCap(Paint.Cap.BUTT);
        red.setColor(0x55F87171);
        marker.setStyle(Paint.Style.STROKE);
        marker.setStrokeWidth(3 * d);
        marker.setStrokeCap(Paint.Cap.ROUND);
        marker.setColor(Ui.AMBER);
        big.setColor(Ui.TEXT);
        big.setTextAlign(Paint.Align.CENTER);
        big.setTypeface(Ui.CONDENSED);
        small.setColor(Ui.MUTED);
        small.setTextAlign(Paint.Align.CENTER);
        small.setTypeface(Ui.MEDIUM);
        small.setLetterSpacing(0.08f);
    }

    void setRedZone(double from) { redFrom = from; invalidate(); }

    void setColour(int c) { colour = c; invalidate(); }

    /** NaN clears the value. */
    void setValue(double v, String text) {
        value = v;
        valueText = text;
        invalidate();
    }

    void setTarget(double t) {
        target = t;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, (int) (width * 0.88f));
    }

    private float sweep(double v) {
        return (float) (240 * Math.max(0, Math.min(1, (v - min) / (max - min))));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), pad = 10 * d;
        float size = Math.min(w - 2 * pad, getHeight() * 1.1f);
        float cx = w / 2, cy = pad + size / 2;
        oval.set(cx - size / 2 + pad, cy - size / 2 + pad, cx + size / 2 - pad, cy + size / 2 - pad);
        c.drawArc(oval, 150, 240, false, track);
        if (!Double.isNaN(redFrom)) c.drawArc(oval, 150 + sweep(redFrom), 240 - sweep(redFrom), false, red);
        if (!Double.isNaN(value)) {
            arc.setColor(!Double.isNaN(redFrom) && value >= redFrom ? Ui.RED : colour);
            c.drawArc(oval, 150, Math.max(0.5f, sweep(value)), false, arc);
        }
        if (!Double.isNaN(target) && target > 0) {
            double a = Math.toRadians(150 + sweep(target));
            float r = oval.width() / 2;
            c.drawLine(cx + (float) Math.cos(a) * (r - 12 * d), cy + (float) Math.sin(a) * (r - 12 * d),
                    cx + (float) Math.cos(a) * (r + 8 * d), cy + (float) Math.sin(a) * (r + 8 * d), marker);
        }
        big.setTextSize(size * 0.2f);
        String t = Double.isNaN(value) ? "–" : valueText != null ? valueText : String.format(Locale.US, "%." + decimals + "f", value);
        c.drawText(t, cx, cy + size * 0.07f, big);
        small.setTextSize(11 * d);
        c.drawText(label.toUpperCase(Locale.ROOT), cx, cy - size * 0.17f, small);
        if (!unit.isEmpty()) c.drawText(unit, cx, cy + size * 0.2f, small);
        if (!Double.isNaN(target) && target > 0) {
            small.setColor(Ui.AMBER);
            c.drawText(String.format(Locale.US, "TARGET %.1f", target), cx, cy + size * 0.33f, small);
            small.setColor(Ui.MUTED);
        }
    }
}
