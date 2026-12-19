package gr.pcvmobile.ui;

import android.content.Context;
import android.graphics.Canvas;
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

    // palette for signed tables (fuel %, trims): lean/negative -> neutral -> rich/positive
    private static final int NEG = 0xFF2563EB, NEUTRAL = 0xFFF1F2F4, POS = 0xFFE4572E;
    // palette for target AFR: rich (low) -> lean (high)
    private static final int AFR_RICH = 0xFFE4572E, AFR_MID = 0xFFF1F2F4, AFR_LEAN = 0xFF0EA5E9;

    private PcvMap.Table table;
    private PcvMap.Table compare; // optional: highlight cells that differ from this
    private boolean[] blank;
    private boolean readOnly;
    /** Drag select: a finger drag selects a block straight away (no long-press); the page does not scroll from the table. */
    private boolean dragSelect;
    private final Paint cell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headBg = new Paint();
    private final Paint sel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint live = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        text.setTextSize(12 * density);
        text.setTypeface(Ui.MEDIUM);
        head.setTextAlign(Paint.Align.CENTER);
        head.setTextSize(11 * density);
        head.setTypeface(Ui.MEDIUM);
        head.setColor(Ui.MUTED);
        headBg.setColor(Ui.SURFACE);
        sel.setStyle(Paint.Style.STROKE);
        sel.setStrokeWidth(2.5f * density);
        sel.setColor(Ui.ACCENT);
        selFill.setColor(Ui.ACCENT & 0x00FFFFFF | 0x22000000);
        live.setStyle(Paint.Style.STROKE);
        live.setStrokeWidth(3f * density);
        live.setColor(0xFF111418);
        dot.setColor(0xFFF59E0B);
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

    /** Optional: cells to draw empty (row * cols + col), e.g. where a result has no data. */
    public void setBlank(boolean[] b) {
        blank = b;
        invalidate();
    }

    public void setDragSelect(boolean on) { dragSelect = on; }

    public boolean dragSelect() { return dragSelect; }

    /** A view-only table: no selection, touches go to the parent (e.g. to scroll). */
    public void setReadOnly(boolean ro) {
        readOnly = ro;
        invalidate();
    }

    public PcvMap.Table table() { return table; }

    /** Live operating point, as fractional row/column indexes (-1 = hide). */
    public void setLive(float row, float col) {
        liveRow = row;
        liveCol = col;
        invalidate();
    }

    private float headerW() { return 50 * density; }

    private float headerH() { return 28 * density; }

    private float cellH() { return 30 * density; }

    private float gap() { return 2 * density; }

    private float cellW() {
        if (table == null) return 1;
        return (getWidth() - headerW()) / table.cols();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int rows = table == null ? 0 : table.rows();
        setMeasuredDimension(width, (int) (headerH() + rows * cellH() + 4 * density));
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
        if (readOnly) return false;
        if (dragSelect && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            int[] rc = hit(e.getX(), e.getY());
            if (rc != null) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                anchorR = rc[0];
                anchorC = rc[1];
                select(rc[0], rc[1], rc[0], rc[1]);
            }
        }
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
        if (table == null) return;
        float hw = headerW(), hh = headerH(), cw = cellW(), ch = cellH(), g = gap();
        float radius = 5 * density;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int r = 0; r < table.rows(); r++)
            for (int c = 0; c < table.cols(); c++) {
                double v = table.value(r, c);
                if (table.kind() == PcvMap.Kind.TARGET_AFR && v == 0) continue;
                if (isBlank(r, c)) continue;
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        if (lo > hi) { lo = table.minValue(); hi = table.maxValue(); }
        float ty = (text.descent() + text.ascent()) / 2;
        float hy = (head.descent() + head.ascent()) / 2;
        for (int c = 0; c < table.cols(); c++) {
            cv.drawText(table.x.label(c), hw + c * cw + cw / 2, hh / 2 - hy, head);
        }
        RectF rect = new RectF();
        for (int r = 0; r < table.rows(); r++) {
            float y = hh + r * ch;
            cv.drawText(table.y.label(r), hw / 2, y + ch / 2 - hy, head);
            for (int c = 0; c < table.cols(); c++) {
                double v = table.value(r, c);
                float x = hw + c * cw;
                rect.set(x + g / 2, y + g / 2, x + cw - g / 2, y + ch - g / 2);
                if (isBlank(r, c)) {
                    cell.setColor(Ui.SURFACE2);
                    cv.drawRoundRect(rect, radius, radius, cell);
                    continue;
                }
                int fill = colour(v, lo, hi);
                cell.setColor(fill);
                cv.drawRoundRect(rect, radius, radius, cell);
                boolean changed = compare != null && compare.raw(r, c) != table.raw(r, c);
                text.setColor(luminance(fill) > 0.5 ? 0xFF16191D : 0xFFFFFFFF);
                text.setFakeBoldText(changed);
                cv.drawText(table.format(v), x + cw / 2, y + ch / 2 - ty, text);
                if (changed) {
                    dot.setStyle(Paint.Style.STROKE);
                    dot.setStrokeWidth(1.8f * density);
                    cv.drawRoundRect(rect, radius, radius, dot);
                    dot.setStyle(Paint.Style.FILL);
                    cv.drawCircle(rect.right - 4 * density, rect.top + 4 * density, 2.4f * density, dot);
                }
            }
        }
        if (readOnly) return;
        rect.set(hw + selC0 * cw, hh + selR0 * ch, hw + (selC1 + 1) * cw, hh + (selR1 + 1) * ch);
        cv.drawRoundRect(rect, radius, radius, selFill);
        cv.drawRoundRect(rect, radius, radius, sel);
        if (liveRow >= 0 && liveCol >= 0) {
            int r = Math.round(liveRow), c = Math.round(liveCol);
            rect.set(hw + c * cw, hh + r * ch, hw + (c + 1) * cw, hh + (r + 1) * ch);
            cv.drawRoundRect(rect, radius, radius, live);
        }
    }

    private static double luminance(int c) {
        return (0.299 * ((c >> 16) & 255) + 0.587 * ((c >> 8) & 255) + 0.114 * (c & 255)) / 255;
    }

    private boolean isBlank(int r, int c) {
        int q = r * table.cols() + c;
        return blank != null && q < blank.length && blank[q];
    }

    private int colour(double v, double lo, double hi) {
        if (table.kind() == PcvMap.Kind.TARGET_AFR) {
            if (v == 0) return Ui.SURFACE2;
            double t = hi > lo ? (v - lo) / (hi - lo) : 0.5;
            return t < 0.5 ? Ui.lerp(AFR_RICH, AFR_MID, t / 0.5) : Ui.lerp(AFR_MID, AFR_LEAN, (t - 0.5) / 0.5);
        }
        if (table.kind() == PcvMap.Kind.FUEL || table.kind() == PcvMap.Kind.TRIM || table.kind() == PcvMap.Kind.IGNITION) {
            double span = Math.max(Math.max(Math.abs(lo), Math.abs(hi)), 1);
            double t = v / span;
            return t < 0 ? Ui.lerp(NEUTRAL, NEG, -t) : Ui.lerp(NEUTRAL, POS, t);
        }
        double t = hi > lo ? (v - lo) / (hi - lo) : 0.5;
        return Ui.lerp(NEUTRAL, Ui.ACCENT, t);
    }
}
