package io.github.kamaje122.calwidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.Arrays;

/** Bars that move with the loudness of the voice. */
final class VoiceWaveView extends View {

    private final float[] levels = new float[17];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    VoiceWaveView(Context context, int color) {
        super(context);
        paint.setColor(color);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    void push(float level) {
        System.arraycopy(levels, 1, levels, 0, levels.length - 1);
        levels[levels.length - 1] = level;
        invalidate();
    }

    void reset() {
        Arrays.fill(levels, 0f);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float bar = 4f * getResources().getDisplayMetrics().density;
        paint.setStrokeWidth(bar);
        float step = bar * 2.4f;
        float x = (getWidth() - step * (levels.length - 1)) / 2f;
        for (float level : levels) {
            float half = (getHeight() - bar) / 2f * (0.06f + 0.94f * level);
            canvas.drawLine(x, getHeight() / 2f - half, x, getHeight() / 2f + half, paint);
            x += step;
        }
    }
}
