package io.github.kamaje122.calwidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;
import java.util.function.IntConsumer;

/** One column for each day or month. A tap picks a column; the numbers are then written next to the chart. */
final class ColumnsView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final AppTheme.Palette palette;
    private final float[] values;
    private final List<String> labels;
    private final String maxLabel;
    private final IntConsumer onPick;
    private int picked = -1;
    private float max = 1f;

    /** @param labels written under the columns; an empty one is left out */
    ColumnsView(Context context, AppTheme.Palette palette, float[] values, List<String> labels, String maxLabel,
                IntConsumer onPick) {
        super(context);
        this.palette = palette;
        this.values = values;
        this.labels = labels;
        this.maxLabel = maxLabel;
        this.onPick = onPick;
        for (float v : values) max = Math.max(max, v);
        paint.setTextSize(CalendarDialogs.dp(context, 11));
    }

    void pick(int index) {
        picked = index;
        invalidate();
        onPick.accept(index);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), CalendarDialogs.dp(getContext(), 128));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float dp = getResources().getDisplayMetrics().density;
        float top = 18 * dp;
        float base = getHeight() - 18 * dp;
        float step = getWidth() / (float) values.length;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(palette.divider);
        canvas.drawRect(0, top, getWidth(), top + dp, paint);
        canvas.drawRect(0, base, getWidth(), base + dp, paint);
        paint.setColor(palette.textSecondary);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(maxLabel, 0, top - 5 * dp, paint);
        float width = Math.min(24 * dp, step - 2 * dp);
        float r = Math.min(4 * dp, width / 2);
        for (int i = 0; i < values.length; i++) {
            float cx = step * (i + 0.5f);
            if (values[i] > 0) {
                float h = Math.max(2 * dp, (base - top) * values[i] / max);
                Path bar = new Path();
                bar.addRoundRect(new RectF(cx - width / 2, base - h, cx + width / 2, base),
                        new float[]{r, r, r, r, 0, 0, 0, 0}, Path.Direction.CW);
                paint.setColor(palette.todayFill);
                paint.setAlpha(picked >= 0 && picked != i ? 110 : 255);
                canvas.drawPath(bar, paint);
                paint.setAlpha(255);
            }
            if (!labels.get(i).isEmpty()) {
                paint.setColor(i == picked ? palette.textPrimary : palette.textSecondary);
                paint.setTextAlign(Paint.Align.CENTER);
                float half = paint.measureText(labels.get(i)) / 2;
                canvas.drawText(labels.get(i), Math.max(half, Math.min(getWidth() - half, cx)),
                        getHeight() - 4 * dp, paint);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            int i = (int) (e.getX() / getWidth() * values.length);
            pick(Math.max(0, Math.min(values.length - 1, i)));
            performClick();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
