package gr.pcvmobile.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import gr.pcvmobile.map.PcvMap;

/**
 * Grid editor for one map table. Rows follow the y axis (RPM), columns the x
 * axis (TPS). Tap selects a cell; long-press then drag selects a block.
 * The cell the engine is currently running in is outlined while live data flows.
 */
public final class TableView extends View {

    public interface Listener {
        void onSelectionChanged();
    }

    private PcvMap.Table table;
    private PcvMap.Table compare; // optional: show difference against this
    private final Paint cell = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint();
    private final Paint sel = new Paint();
    private final Paint live = new Paint();
    private final float density;
    private final GestureDetector gestures;
    private boolean dragging;
    private Listener listener;

    public int selR0 = 0, selC0 = 0, selR1 = 0, selC1 = 0;
    private int anchorR, anchorC;
    private float liveRow = -1, liveCol = -1;

    public TableView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(11 * density);
        text.setColor(Color.BLACK);
        head.setTextAlign(Paint.Align.CENTER);
        head.setTextSize(11 * density);
        head.setColor(0xFFB0BEC5);
        line.setColor(0xFF263238);
        line.setStrokeWidth(1);
        sel.setStyle(Paint.Style.STROKE);
        sel.setStrokeWidth(3 * density);
        sel.setColor(0xFF00E5FF);
        live.setStyle(Paint.Style.STROKE);
        live.setStrokeWidth(3 * density);
        live.setColor(0xFFFFEB3B);
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) { return true; }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                int[] rc = hit(e.getX(), e.getY());
                if (rc != null) {
                    anchorR = rc[0];
                    anchorC = rc[1];
                    select(rc[0], rc[1], rc[0], rc[1]);
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                int[] rc = hit(e.getX(), e.getY());
                if (rc == null) return;
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                anchorR = rc[0];
                anchorC = rc[1];
                select(rc[0], rc[1], rc[0], rc[1]);
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            }
        });
    }

    public void setListener(Listener l) { listener = l; }

    public void setTable(PcvMap.Table t) {
        table = t;
        selR0 = selC0 = selR1 = selC1 = 0;
        requestLayout();
        invalidate();
    }

    public void setCompare(PcvMap.Table t) {
        compare = t;
        invalidate();
    }

    public PcvMap.Table table() { return table; }

    /** Live operating point, as fractional row/column indexes (-1 = hide). */
    public void setLive(float row, float col) {
        liveRow = row;
        liveCol = col;
        invalidate();
    }

    private float headerW() { return 46 * density; }

    private float headerH() { return 24 * density; }

    private float cellH() { return 26 * density; }

    private float cellW() {
        if (table == null) return 1;
        return (getWidth() - headerW()) / table.cols();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int rows = table == null ? 0 : table.rows();
        setMeasuredDimension(width, (int) (headerH() + rows * cellH() + 2));
    }

    private int[] hit(float x, float y) {
        if (table == null) return null;
        int c = (int) ((x - headerW()) / cellW());
        int r = (int) ((y - headerH()) / cellH());
        if (x < headerW() || y < headerH() || c < 0 || r < 0 || c >= table.cols() || r >= table.rows()) return null;
        return new int[]{r, c};
    }

    private void select(int r0, int c0, int r1, int c1) {
        selR0 = Math.min(r0, r1);
        selR1 = Math.max(r0, r1);
        selC0 = Math.min(c0, c1);
        selC1 = Math.max(c0, c1);
        invalidate();
        if (listener != null) listener.onSelectionChanged();
    }

    public void selectAll() {
        if (table != null) select(0, 0, table.rows() - 1, table.cols() - 1);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        gestures.onTouchEvent(e);
        if (dragging) {
            if (e.getAction() == MotionEvent.ACTION_MOVE) {
                int[] rc = hit(Math.max(headerW() + 1, Math.min(getWidth() - 1, e.getX())), Math.max(headerH() + 1, e.getY()));
                if (rc != null) select(anchorR, anchorC, rc[0], rc[1]);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(false);
            }
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas cv) {
        cv.drawColor(0xFF101418);
        if (table == null) return;
        float hw = headerW(), hh = headerH(), cw = cellW(), ch = cellH();
        double min = table.minValue(), max = table.maxValue();
        // colour range: use the table's actual spread so small differences show
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int r = 0; r < table.rows(); r++)
            for (int c = 0; c < table.cols(); c++) {
                double v = table.value(r, c);
                if (table.kind() == PcvMap.Kind.TARGET_AFR && v == 0) continue;
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        if (lo > hi) { lo = min; hi = max; }
        float ty = (text.descent() + text.ascent()) / 2;
        for (int c = 0; c < table.cols(); c++) {
            cv.drawText(table.x.label(c), hw + c * cw + cw / 2, hh / 2 - ty, head);
        }
        RectF rect = new RectF();
        for (int r = 0; r < table.rows(); r++) {
            float y = hh + r * ch;
            cv.drawText(table.y.label(r), hw / 2, y + ch / 2 - ty, head);
            for (int c = 0; c < table.cols(); c++) {
                double v = table.value(r, c);
                float x = hw + c * cw;
                rect.set(x, y, x + cw, y + ch);
                boolean changed = compare != null && compare.raw(r, c) != table.raw(r, c);
                cell.setColor(colour(v, lo, hi));
                cv.drawRect(rect, cell);
                text.setFakeBoldText(changed);
                text.setColor(changed ? 0xFFD50000 : Color.BLACK);
                cv.drawText(table.format(v), x + cw / 2, y + ch / 2 - ty, text);
            }
        }
        for (int c = 0; c <= table.cols(); c++) cv.drawLine(hw + c * cw, hh, hw + c * cw, hh + table.rows() * ch, line);
        for (int r = 0; r <= table.rows(); r++) cv.drawLine(hw, hh + r * ch, hw + table.cols() * cw, hh + r * ch, line);
        rect.set(hw + selC0 * cw, hh + selR0 * ch, hw + (selC1 + 1) * cw, hh + (selR1 + 1) * ch);
        cv.drawRect(rect, sel);
        if (liveRow >= 0 && liveCol >= 0) {
            int r = Math.round(liveRow), c = Math.round(liveCol);
            rect.set(hw + c * cw, hh + r * ch, hw + (c + 1) * cw, hh + (r + 1) * ch);
            cv.drawRect(rect, live);
        }
    }

    private int colour(double v, double lo, double hi) {
        if (table.kind() == PcvMap.Kind.TARGET_AFR && v == 0) return 0xFF455A64;
        double t;
        if (table.kind() == PcvMap.Kind.FUEL || table.kind() == PcvMap.Kind.TRIM) {
            double span = Math.max(Math.abs(lo), Math.abs(hi));
            if (span < 1) span = 1;
            t = 0.5 + 0.5 * (v / span);
        } else {
            t = hi > lo ? (v - lo) / (hi - lo) : 0.5;
        }
        t = Math.max(0, Math.min(1, t));
        // blue (lean / low) -> white -> red (rich / high)
        int r, g, b;
        if (t < 0.5) {
            double k = t / 0.5;
            r = (int) (100 + 155 * k);
            g = (int) (160 + 95 * k);
            b = 255;
        } else {
            double k = (t - 0.5) / 0.5;
            r = 255;
            g = (int) (255 - 140 * k);
            b = (int) (255 - 175 * k);
        }
        return Color.rgb(r, g, b);
    }
}
