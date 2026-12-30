package io.github.kamaje122.calwidget;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.LineBackgroundSpan;

/**
 * What is not a fixed event: slanting stripes in a light tint of the event's color. For the way to an event, and
 * for events whose time is not settled ({@link Tentative}).
 */
final class WayStrip {

    private static final int[] ICONS = {
            LineIconView.CAR, LineIconView.SCOOTER, LineIconView.TRANSIT, LineIconView.WALK};
    private static final Path[] SHAPES = new Path[ICONS.length];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path edge = new Path();
    private final RectF rect = new RectF();
    private DashPathEffect dashes;

    WayStrip() {
        line.setStyle(Paint.Style.STROKE);
    }

    /** One of the icons of {@link LineIconView}. Minutes filled in by hand are shown with a car. */
    static int icon(TravelTime t) {
        return ICONS[t.mode];
    }

    /**
     * The color, moved towards {@code strong} until it can be read on {@code ground}.
     *
     * @param contrast 4.5 for text, less for lines
     */
    static int readable(int color, int ground, int strong, double contrast) {
        double behind = Color.luminance(ground);
        int out = color;
        for (int i = 1; i <= 10; i++) {
            double l = Color.luminance(out);
            if ((Math.max(l, behind) + 0.05) / (Math.min(l, behind) + 0.05) >= contrast) return out;
            out = AppTheme.blend(strong, color, i / 10f);
        }
        return out;
    }

    /** Behind the stripes and behind the text on them. */
    private static int tint(int color, AppTheme.Palette palette) {
        return AppTheme.blend(color, palette.bgCell, palette.isDark ? 0.18f : 0.10f);
    }

    private static int lineColor(int eventColor, AppTheme.Palette palette) {
        return readable(eventColor, palette.bgCell, palette.textPrimary, 1.8);
    }

    static int textColor(int eventColor, AppTheme.Palette palette) {
        int color = lineColor(eventColor, palette);
        // A little darker than the event itself, as small letters look lighter than an area.
        return readable(AppTheme.blend(palette.textPrimary, color, 0.35f), tint(color, palette), palette.textPrimary, 5.5);
    }

    /**
     * @param eventColor the color in which the event is shown
     * @param open       the lower edge touches the event, or midnight, and gets no line
     */
    void draw(Canvas canvas, float left, float top, float right, float bottom, float radius, boolean open,
              int eventColor, AppTheme.Palette palette, float density) {
        draw(canvas, left, top, right, bottom, radius, radius, open, eventColor, palette, density);
    }

    private void draw(Canvas canvas, float left, float top, float right, float bottom, float leftRadius, float radius,
                      boolean open, int eventColor, AppTheme.Palette palette, float density) {
        int color = lineColor(eventColor, palette);
        rect.set(left, top, right, bottom);
        float r = Math.min(radius, (bottom - top) * 0.5f);
        edge.reset();
        if (open) {
            edge.moveTo(left, bottom);
            edge.lineTo(left, top + r);
            edge.quadTo(left, top, left + r, top);
            edge.lineTo(right - r, top);
            edge.quadTo(right, top, right, top + r);
            edge.lineTo(right, bottom);
        } else {
            float l = Math.min(leftRadius, r);
            edge.addRoundRect(rect, new float[]{l, l, r, r, r, r, l, l}, Path.Direction.CW);
        }
        fill.setColor(tint(color, palette));
        canvas.drawPath(edge, fill);
        canvas.save();
        canvas.clipPath(edge);
        line.setPathEffect(null);
        line.setStrokeCap(Paint.Cap.BUTT);
        line.setStrokeWidth(2.6f * density);
        line.setColor(AppTheme.blend(color, palette.bgCell, palette.isDark ? 0.42f : 0.28f));
        float h = bottom - top;
        float step = 11f * density;
        // Lined up with the grid, so that strips next to each other match.
        for (float x = (float) Math.floor((left - h) / step) * step; x < right + h; x += step) {
            canvas.drawLine(x, bottom, x + h, top, line);
        }
        canvas.restore();
        if (dashes == null) dashes = new DashPathEffect(new float[]{3.4f * density, 2.4f * density}, 0f);
        line.setPathEffect(dashes);
        line.setStrokeWidth(Math.max(1f, 1.1f * density));
        line.setColor(color);
        canvas.drawPath(edge, line);
        line.setPathEffect(null);
    }

    /** Icon and text on a quiet patch in the middle of the height; the text has to fit. */
    void label(Canvas canvas, int icon, CharSequence text, float left, float centerY, Paint letters, int eventColor,
               AppTheme.Palette palette, float density) {
        float size = letters.getTextSize();
        float pad = 4f * density;
        float width = labelWidth(text, letters, density);
        int color = textColor(eventColor, palette);
        rect.set(left, centerY - size * 0.66f, left + width, centerY + size * 0.66f);
        fill.setColor(tint(lineColor(eventColor, palette), palette));
        canvas.drawRoundRect(rect, 5f * density, 5f * density, fill);
        int at = 0;
        while (at < ICONS.length - 1 && ICONS[at] != icon) at++;
        if (SHAPES[at] == null) SHAPES[at] = LineIconView.shape(ICONS[at]);
        float scale = size * 1.2f / 24f;
        canvas.save();
        canvas.translate(left + pad, centerY - size * 0.6f);
        canvas.scale(scale, scale);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeWidth(2.3f);
        line.setColor(color);
        canvas.drawPath(SHAPES[at], line);
        canvas.restore();
        letters.setColor(color);
        Paint.FontMetrics fm = letters.getFontMetrics();
        canvas.drawText(text, 0, text.length(), left + pad + size * 1.2f + pad, centerY - (fm.ascent + fm.descent) * 0.5f,
                letters);
    }

    /** Behind text that stands on the stripes. */
    static int patchColor(int eventColor, AppTheme.Palette palette) {
        return tint(lineColor(eventColor, palette), palette);
    }

    /** The text with a quiet patch behind each of its lines, for text views and multi-line layouts. */
    static CharSequence onPatches(CharSequence text, int eventColor, AppTheme.Palette palette, float density) {
        SpannableString s = new SpannableString(text);
        s.setSpan(new Patch(patchColor(eventColor, palette), density), 0, s.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        return s;
    }

    /** One line of text on a quiet patch, in the color that belongs on it. */
    void text(Canvas canvas, CharSequence text, float left, float baseline, Paint letters, int eventColor,
              AppTheme.Palette palette, float density) {
        Paint.FontMetrics fm = letters.getFontMetrics();
        fill.setColor(patchColor(eventColor, palette));
        rect.set(left - 1.5f * density, baseline + fm.ascent * 0.98f,
                left + letters.measureText(text, 0, text.length()) + 1.5f * density, baseline + fm.descent * 0.9f);
        canvas.drawRoundRect(rect, 2.5f * density, 2.5f * density, fill);
        letters.setColor(textColor(eventColor, palette));
        canvas.drawText(text, 0, text.length(), left, baseline, letters);
    }

    /** 「1／3」 with its lower right corner at this point. Sets size and color of the letters. */
    void number(Canvas canvas, CalendarEvent ev, float right, float bottom, float size, Paint letters, int eventColor,
                AppTheme.Palette palette, float density) {
        String text = Tentative.number(ev.holdIndex, ev.holdCount);
        letters.setTextSize(size);
        float height = numberHeight(size);
        rect.set(right - numberWidth(ev, letters, density), bottom - height, right, bottom);
        int ground = textColor(eventColor, palette);
        fill.setColor(ground);
        canvas.drawRoundRect(rect, height * 0.5f, height * 0.5f, fill);
        letters.setColor(AppTheme.textColorOnPill(ground));
        Paint.FontMetrics fm = letters.getFontMetrics();
        canvas.drawText(text, rect.left + 5f * density, rect.centerY() - (fm.ascent + fm.descent) * 0.5f, letters);
    }

    static float numberHeight(float size) {
        return size * 1.5f;
    }

    static float numberWidth(CalendarEvent ev, Paint letters, float density) {
        return letters.measureText(Tentative.number(ev.holdIndex, ev.holdCount)) + 10f * density;
    }

    /** The stripes as the ground of a view. */
    static final class Ground extends Drawable {
        private final WayStrip strip = new WayStrip();
        private final int eventColor;
        private final AppTheme.Palette palette;
        private final float leftRadius;
        private final float radius;
        private final float density;

        Ground(int eventColor, AppTheme.Palette palette, float leftRadius, float radius, float density) {
            this.eventColor = eventColor;
            this.palette = palette;
            this.leftRadius = leftRadius;
            this.radius = radius;
            this.density = density;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float in = 0.6f * density;
            strip.draw(canvas, b.left + in, b.top + in, b.right - in, b.bottom - in, leftRadius, radius, false,
                    eventColor, palette, density);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class Patch implements LineBackgroundSpan {
        private final int color;
        private final float density;

        Patch(int color, float density) {
            this.color = color;
            this.density = density;
        }

        @Override
        public void drawBackground(Canvas canvas, Paint paint, int left, int right, int top, int baseline, int bottom,
                                   CharSequence text, int start, int end, int line) {
            float width = Layout.getDesiredWidth(text, start, end, (TextPaint) paint);
            if (width <= 0f) return;
            Paint.FontMetrics fm = paint.getFontMetrics();
            int before = paint.getColor();
            paint.setColor(color);
            canvas.drawRoundRect(left - 2f * density, baseline + fm.ascent, left + width + 2f * density,
                    baseline + fm.descent, 3f * density, 3f * density, paint);
            paint.setColor(before);
        }
    }

    static float labelWidth(CharSequence text, Paint letters, float density) {
        return letters.measureText(text, 0, text.length()) + letters.getTextSize() * 1.2f + 12f * density;
    }
}
