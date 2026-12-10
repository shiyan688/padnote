package com.padnote.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** One paper-space renderer for the live note, selection capture and PDF. */
final class PaperFigureView extends View {
    interface Listener { void onChange(PaperFigure updated); default void onEdit(PaperFigure current) { } }

    private static final float WIDTH = 400, LEFT = 46, RIGHT = 372;
    private static final float GRAPH_TOP = 84, BASELINE = 196, SLIDER = 235;
    private static final float FIRST_ROW = 70, ROW = 37;
    private static final int FUNCTION_SAMPLE_COUNT = 240;
    private static final int INK = 0xff182e37, SUB = 0xff425d66, GRID = 0xffc8d9d6;
    private static final int TEAL = 0xff00695f, LIGHT = 0x557bcab2, ORANGE = 0xffad4d20;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DecimalFormat number = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.getDefault()));
    private PaperFigure saved, figure;
    private Listener listener;
    private boolean interactive, sliderGesture, editGesture;
    private int branchPressed = -1;
    private float downX, downY;

    PaperFigureView(Context context) { super(context); }

    void bind(PaperFigure value, boolean enabled, Listener change) {
        saved = figure = value;
        interactive = enabled;
        listener = change;
        resetGesture();
        setFocusable(enabled);
        setImportantForAccessibility(enabled ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        describe();
        invalidate();
    }

    private static Paint labelPaint(float size) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(size);
        return p;
    }

    private static int lines(Paint p, String value) {
        return layoutLines(null, p, value, 0);
    }

    /** Line breaks follow the measured typeface, including text without spaces. */
    private static int layoutLines(Canvas canvas, Paint p, String value, float y) {
        int count = 0;
        for (String paragraph : value.split("\\n", -1)) {
            int start = 0;
            do {
                int take = p.breakText(paragraph, start, paragraph.length(), true, 340, null);
                int end = Math.min(paragraph.length(), start + Math.max(1, take));
                if (end < paragraph.length() && end > start && Character.isHighSurrogate(paragraph.charAt(end - 1))) end--;
                if (end < paragraph.length()) {
                    int space = paragraph.lastIndexOf(' ', end);
                    if (space > start + take / 2) end = space;
                }
                if (canvas != null) canvas.drawText(paragraph, start, end, 30, y + count * 16, p);
                count++;
                start = end;
                while (start < paragraph.length() && paragraph.charAt(start) == ' ') start++;
            } while (start < paragraph.length());
        }
        return count;
    }

    static float heightForWidth(PaperFigure f, float width) {
        return width * designHeight(f) / WIDTH;
    }

    private static float designHeight(PaperFigure f) {
        if ("quadratic".equals(f.type)) return 258;
        if ("function".equals(f.type)) return 278;
        Paint p = labelPaint(13);
        int maxLines = 2;
        for (PaperFigure.Branch b : f.branches) {
            maxLines = Math.max(maxLines, lines(p, b.condition) + lines(p, b.explanation));
        }
        return FIRST_ROW + f.branches.size() * ROW + 35 + maxLines * 16;
    }

    private float scale() {
        return scaleForSize(figure, getWidth(), getHeight());
    }

    static float scaleForSize(PaperFigure figure, float width, float height) {
        return Math.max(0.001f, Math.min(width / WIDTH, height / designHeight(figure)));
    }

    private void style(int color, float size, boolean bold) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setTextSize(size);
    }

    private void caption(Canvas c, String value, float x, float y, float max) {
        int count = paint.breakText(value, true, max, null);
        if (count < value.length()) {
            count = paint.breakText(value, true, max - paint.measureText("…"), null);
            value = value.substring(0, count) + "…";
        }
        c.drawText(value, x, y, paint);
    }

    private void line(Canvas c, float x1, float y1, float x2, float y2, int color, float weight) {
        paint.setColor(color);
        paint.setStrokeWidth(weight);
        c.drawLine(x1, y1, x2, y2, paint);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (figure == null) return;
        canvas.save();
        canvas.scale(scale(), scale());
        float height = designHeight(figure);
        style(0x0839a47d, 12, false);
        canvas.drawRoundRect(1, 1, WIDTH - 1, height - 1, 14, 14, paint);
        paint.setColor(GRID);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        canvas.drawRoundRect(1, 1, WIDTH - 1, height - 1, 14, 14, paint);
        style(INK, 17, true);
        caption(canvas, figure.title, 19, 28, WIDTH - 38);
        if ("quadratic".equals(figure.type)) drawGraph(canvas); else if ("function".equals(figure.type)) drawFunction(canvas); else drawBranches(canvas);
        canvas.restore();
    }

    // Fixed, round grid values let the reader compare successive slider positions.
    private static double gridSpacing(double target) {
        double magnitude = Math.pow(10, Math.floor(Math.log10(target)));
        double unit = target / magnitude;
        double step = unit <= 1 ? 1 : unit <= 2 ? 2 : unit <= 5 ? 5 : 10;
        return step * magnitude;
    }

    private void drawGraph(Canvas c) {
        double a = figure.a;
        double span = figure.max - figure.min;
        double tickX = gridSpacing(span * 1.3 / 6);
        double low = Math.floor((figure.min - span * .15) / tickX) * tickX;
        double high = Math.ceil((figure.max + span * .15) / tickX) * tickX;
        int ticksX = (int)Math.round((high - low) / tickX);
        double tickY = gridSpacing(span * span * .36 / 3);
        double yMax = 3 * tickY;
        style(TEAL, 14, true);
        c.drawText("y = (x " + (a < 0 ? "+ " : "− ") + number.format(Math.abs(a)) + ")²", 19, 54, paint);
        style(SUB, 13, false);
        String vertex = getResources().getString(R.string.figure_vertex, number.format(a));
        caption(c, vertex, 202, 54, 185);
        for (int i = 0; i <= 3; i++) {
            float y = BASELINE - (BASELINE - GRAPH_TOP) * i / 3f;
            line(c, LEFT, y, RIGHT, y, GRID, 1);
            style(SUB, 10, false);
            caption(c, number.format(tickY * i), 5, y + 3, LEFT - 7);
        }
        for (int i = 0; i <= ticksX; i++) {
            float x = LEFT + (RIGHT - LEFT) * i / ticksX;
            line(c, x, GRAPH_TOP, x, BASELINE, GRID, 1);
            style(SUB, 10, false);
            c.drawText(number.format(low + tickX * i), x - 8, BASELINE + 14, paint);
        }
        if (low <= 0 && high >= 0) {
            float zero = LEFT + (float)(-low / (high - low)) * (RIGHT - LEFT);
            line(c, zero, GRAPH_TOP, zero, BASELINE, SUB, 1.2f);
        }
        line(c, LEFT, BASELINE, RIGHT, BASELINE, SUB, 1.2f);
        c.save();
        c.clipRect(LEFT, GRAPH_TOP, RIGHT, BASELINE + 1);
        Path curve = new Path();
        for (int i = 0; i <= 200; i++) {
            double x = low + (high - low) * i / 200;
            float px = LEFT + (RIGHT - LEFT) * i / 200;
            float py = BASELINE - (float)((x - a) * (x - a) / yMax) * (BASELINE - GRAPH_TOP);
            if (i == 0) curve.moveTo(px, py); else curve.lineTo(px, py);
        }
        paint.setColor(TEAL);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.7f);
        c.drawPath(curve, paint);
        c.restore();
        style(ORANGE, 13, true);
        c.drawCircle(LEFT + (float)((a - low) / (high - low)) * (RIGHT - LEFT), BASELINE, 4, paint);
        float thumb = LEFT + (float)((a - figure.min) / span) * (RIGHT - LEFT);
        c.drawText("a", 20, SLIDER + 4, paint);
        line(c, LEFT, SLIDER, RIGHT, SLIDER, GRID, 5);
        line(c, LEFT, SLIDER, thumb, SLIDER, TEAL, 5);
        paint.setColor(TEAL);
        c.drawCircle(thumb, SLIDER, 9, paint);
    }

    private void drawFunction(Canvas c) {
        style(TEAL, 14, true);
        caption(c, "y = " + figure.expression, 19, 54, WIDTH - 38);

        SafeFunction function = SafeFunction.parse(figure.expression);
        double yLimit = adaptiveYLimit(sampledMagnitudes(figure, function));
        drawFunctionGrid(c, yLimit);
        drawFunctionCurve(c, function, yLimit);
        drawFunctionXAxisLabels(c);
        if (interactive) {
            style(TEAL, 11, true);
            caption(c, getResources().getString(R.string.figure_edit_formula), WIDTH - 118, 270, 104);
        }
    }

    private static double[] sampledMagnitudes(PaperFigure figure, SafeFunction function) {
        double[] magnitudes = new double[FUNCTION_SAMPLE_COUNT + 1];
        int validCount = 0;
        for (int sample = 0; sample <= FUNCTION_SAMPLE_COUNT; sample++) {
            double x = xAt(figure, sample);
            double y = function.at(x);
            if (Double.isFinite(y)) magnitudes[validCount++] = Math.abs(y);
        }
        java.util.Arrays.sort(magnitudes, 0, validCount);
        return java.util.Arrays.copyOf(magnitudes, validCount);
    }

    private static double xAt(PaperFigure figure, int sample) {
        return figure.min + (figure.max - figure.min) * sample / FUNCTION_SAMPLE_COUNT;
    }

    private static double adaptiveYLimit(double[] sortedMagnitudes) {
        int percentileIndex = Math.max(0, (int) (sortedMagnitudes.length * .95) - 1);
        double percentile = sortedMagnitudes.length == 0 ? 2 : sortedMagnitudes[percentileIndex];
        return Math.max(2, percentile * 1.12);
    }

    static android.graphics.PointF functionPoint(PaperFigure figure, double x) {
        SafeFunction function = SafeFunction.parse(figure.expression);
        double yLimit = adaptiveYLimit(sampledMagnitudes(figure, function));
        return functionPoint(x, function.at(x), figure.min, figure.max, yLimit);
    }

    private static android.graphics.PointF functionPoint(double x, double y,
                                                        double xMin, double xMax,
                                                        double yLimit) {
        return new android.graphics.PointF(functionScreenX(x, xMin, xMax),
                functionScreenY(y, yLimit));
    }

    private static float functionScreenX(double x, double xMin, double xMax) {
        return LEFT + (RIGHT - LEFT) * (float) ((x - xMin) / (xMax - xMin));
    }

    private static float functionScreenY(double y, double yLimit) {
        return BASELINE
                - (float) ((y + yLimit) / (2 * yLimit)) * (BASELINE - GRAPH_TOP);
    }

    private void drawFunctionGrid(Canvas canvas, double yLimit) {
        for (int tick = 0; tick <= 4; tick++) {
            float y = GRAPH_TOP + (BASELINE - GRAPH_TOP) * tick / 4f;
            line(canvas, LEFT, y, RIGHT, y, GRID, 1);
            style(SUB, 9, false);
            double tickValue = yLimit * (1 - tick / 2.0);
            caption(canvas, number.format(tickValue), 3, y + 3, LEFT - 6);
        }
        for (int tick = 0; tick <= 8; tick++) {
            float x = LEFT + (RIGHT - LEFT) * tick / 8f;
            line(canvas, x, GRAPH_TOP, x, BASELINE, GRID, 1);
        }
        line(canvas, LEFT, BASELINE, RIGHT, BASELINE, SUB, 1.2f);
    }

    private void drawFunctionCurve(Canvas canvas, SafeFunction function, double yLimit) {
        canvas.save();
        canvas.clipRect(LEFT, GRAPH_TOP, RIGHT, BASELINE);
        Path curve = new Path();
        boolean hasCurrentSegment = false;
        double previousY = Double.NaN;
        for (int sample = 0; sample <= FUNCTION_SAMPLE_COUNT; sample++) {
            double x = xAt(figure, sample);
            double y = function.at(x);
            boolean outsidePlot = !Double.isFinite(y) || Math.abs(y) > yLimit;
            boolean jump = Double.isFinite(previousY)
                    && Double.isFinite(y) && Math.abs(y - previousY) > yLimit * .55;
            if (outsidePlot || jump) {
                hasCurrentSegment = false;
                previousY = y;
                continue;
            }

            float screenX = functionScreenX(x, figure.min, figure.max);
            float screenY = functionScreenY(y, yLimit);
            if (hasCurrentSegment) curve.lineTo(screenX, screenY);
            else curve.moveTo(screenX, screenY);
            hasCurrentSegment = true;
            previousY = y;
        }

        paint.setColor(TEAL);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.7f);
        canvas.drawPath(curve, paint);
        canvas.restore();
    }

    private void drawFunctionXAxisLabels(Canvas canvas) {
        style(SUB, 10, false);
        canvas.drawText(number.format(figure.min), LEFT - 5, BASELINE + 14, paint);
        canvas.drawText(number.format((figure.min + figure.max) / 2),
                (LEFT + RIGHT) / 2 - 3, BASELINE + 14, paint);
        canvas.drawText(number.format(figure.max), RIGHT - 18, BASELINE + 14, paint);
    }

    private void drawBranches(Canvas c) {
        style(SUB, 12, false);
        c.drawText(getResources().getString(R.string.figure_choose), 20, 49, paint);
        float last = FIRST_ROW + ROW * (figure.branches.size() - 1);
        line(c, 27, FIRST_ROW, 27, last, GRID, 2);
        PaperFigure.Branch selected = null;
        for (int i = 0; i < figure.branches.size(); i++) {
            PaperFigure.Branch b = figure.branches.get(i);
            boolean active = b.id.equals(figure.selected);
            float y = FIRST_ROW + i * ROW;
            line(c, 27, y, 47, y, active ? TEAL : GRID, 2);
            c.drawCircle(27, y, active ? 4 : 3, paint);
            style(active ? LIGHT : 0x154d8875, 13, false);
            c.drawRoundRect(47, y - 14, RIGHT, y + 14, 7, 7, paint);
            style(active ? TEAL : INK, 13, active);
            caption(c, b.label, 60, y + 5, RIGHT - 67);
            if (active) selected = b;
        }
        if (selected == null) return;
        float y = last + ROW + 6;
        style(0x1e578571, 13, false);
        c.drawRoundRect(18, y - 13, WIDTH - 18, designHeight(figure) - 12, 8, 8, paint);
        style(TEAL, 13, false);
        int rows = layoutLines(c, paint, selected.condition, y + 6);
        style(INK, 13, false);
        layoutLines(c, paint, selected.explanation, y + 12 + rows * 16);
    }

    private int hitBranch(float x, float y) {
        if (x < 47 || x > RIGHT) return -1;
        int i = Math.round((y - FIRST_ROW) / ROW);
        return i >= 0 && i < figure.branches.size() && Math.abs(y - FIRST_ROW - i * ROW) <= 15 ? i : -1;
    }

    boolean isControlAt(float viewX, float viewY) {
        if (figure == null || !interactive) return false;
        float x = viewX / scale(), y = viewY / scale();
        if ("function".equals(figure.type)) return x >= WIDTH-130 && y >= 250 && y <= 278;
        if ("quadratic".equals(figure.type)) return x >= LEFT - 12 && x <= RIGHT + 12 && Math.abs(y - SLIDER) <= 18;
        return hitBranch(x, y) >= 0;
    }

    private void resetGesture() { sliderGesture = false; editGesture=false; branchPressed = -1; }
    private void cancelGesture() {
        figure = saved;
        resetGesture();
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!interactive || figure == null) return false;
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || !isControlAt(x, y)) return false;
            downX = x;
            downY = y;
            editGesture="function".equals(figure.type); sliderGesture = "quadratic".equals(figure.type);
            branchPressed = sliderGesture ? -1 : hitBranch(x / scale(), y / scale());
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 1) {
            cancelGesture();
            return true;
        }
        if(editGesture && action==MotionEvent.ACTION_UP){resetGesture();if(listener!=null)listener.onEdit(figure);return true;}
        if (sliderGesture && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            double ratio = Math.max(0, Math.min(1, (x / scale() - LEFT) / (RIGHT - LEFT)));
            double value = figure.min + Math.round(ratio * (figure.max - figure.min) / figure.step) * figure.step;
            value = ratio >= 1 ? figure.max : Math.min(figure.max, Math.max(figure.min, value));
            figure = figure.withA(value);
            invalidate();
            if (action == MotionEvent.ACTION_UP) finishChange();
            return true;
        }
        if (branchPressed >= 0 && action == MotionEvent.ACTION_UP) {
            if (hitBranch(x / scale(), y / scale()) == branchPressed &&
                    Math.hypot(x - downX, y - downY) <= ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                figure = figure.withSelected(figure.branches.get(branchPressed).id);
                finishChange();
            } else cancelGesture();
        }
        return true;
    }

    private void finishChange() {
        boolean changed = !figure.toBlock().equals(saved.toBlock());
        saved = figure;
        resetGesture();
        describe();
        invalidate();
        performClick();
        if (changed && listener != null) listener.onChange(figure);
    }

    private void describe() {
        if (figure == null) return;
        String detail = "";
        if ("quadratic".equals(figure.type)) detail = getResources().getString(R.string.figure_vertex, number.format(figure.a));
        else for (PaperFigure.Branch b : figure.branches) if (b.id.equals(figure.selected)) detail = b.label + ". " + b.condition + ". " + b.explanation;
        setContentDescription(figure.title + ". " + detail);
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (!interactive || figure == null) return;
        info.setScrollable(true);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if ("quadratic".equals(figure.type)) {
            info.setClassName("android.widget.SeekBar");
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, (float)figure.min,
                    (float)figure.max, (float)figure.a));
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (interactive && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            moveSelection(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        int direction = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        if (!interactive || direction == 0) return super.onKeyDown(code, event);
        moveSelection(direction);
        return true;
    }

    private void moveSelection(int direction) {
        if ("quadratic".equals(figure.type)) {
            figure = figure.withA(Math.max(figure.min, Math.min(figure.max, figure.a + direction * figure.step)));
        } else {
            int index = -1;
            for (int i = 0; i < figure.branches.size(); i++) if (figure.branches.get(i).id.equals(figure.selected)) index = i;
            index = Math.max(0, Math.min(figure.branches.size() - 1, index + direction));
            figure = figure.withSelected(figure.branches.get(index).id);
        }
        finishChange();
    }
}
