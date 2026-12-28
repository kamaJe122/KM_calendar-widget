package io.github.kamaje122.calwidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Window;
import android.view.WindowManager;

import java.util.HashMap;
import java.util.Map;

/**
 * The frosted-glass look, from back to front: a soft wash of color, panes that let it shine through, colored
 * glass for the events, and sheets that blur what is behind them. Light comes from above: every pane has a
 * bright upper edge and a shadow below.
 */
final class Glass {

    /** How much of what is behind a pane still shows. */
    static final int THIN = 0;
    static final int REGULAR = 1;
    static final int THICK = 2;

    /** Nothing behind it can be blurred, so it lets nothing through. */
    static final int SOLID = 3;

    private static final int[] LIGHT_TOP = {0x9EFFFFFF, 0xC4FFFFFF, 0xD6FFFFFF, 0xFFFFFFFF};
    private static final int[] LIGHT_BOTTOM = {0x80FFFFFF, 0xA8FFFFFF, 0xBEFBF9F4, 0xFFFAF8F3};
    private static final int[] DARK_TOP = {0x24FFFFFF, 0x30FFFFFF, 0xC23A3B42, 0xFF34353B};
    private static final int[] DARK_BOTTOM = {0x16FFFFFF, 0x20FFFFFF, 0xBE2A2B31, 0xFF2A2B30};

    private Glass() {
    }

    // ------------------------------------------------------------------ Panes

    static final class Pane extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF body = new RectF();
        private final Path shape = new Path();
        private final float[] radii;
        private final boolean dark;
        private final int top;
        private final int bottom;
        private float shadow;
        private Shader fill;
        private Shader edge;

        private Pane(boolean dark, int top, int bottom, float[] radii) {
            this.dark = dark;
            this.top = top;
            this.bottom = bottom;
            this.radii = radii;
        }

        /** Floats above what is behind it. The shadow takes this much room inside the bounds. */
        Pane lifted(float shadowPx) {
            shadow = shadowPx;
            return this;
        }

        @Override
        protected void onBoundsChange(Rect b) {
            body.set(b.left + shadow, b.top + shadow * 0.5f, b.right - shadow, b.bottom - shadow * 1.5f);
            shape.reset();
            if (body.isEmpty()) return;
            shape.addRoundRect(body, radii, Path.Direction.CW);
            fill = new LinearGradient(0, body.top, 0, body.bottom, top, bottom, Shader.TileMode.CLAMP);
            edge = new LinearGradient(0, body.top, 0, body.bottom,
                    dark ? 0x59FFFFFF : 0xF2FFFFFF, dark ? 0x14FFFFFF : 0x30A89F8C, Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(Canvas canvas) {
            if (body.isEmpty()) return;
            if (shadow > 0f) {
                canvas.save();
                canvas.clipOutPath(shape); // it must not show through the pane
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF000000);
                paint.setShadowLayer(shadow, 0f, shadow * 0.45f, dark ? 0x80000000 : 0x2E3A2E1A);
                canvas.drawPath(shape, paint);
                paint.clearShadowLayer();
                canvas.restore();
            }
            paint.setColor(0xFF000000);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(fill);
            canvas.drawPath(shape, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f);
            paint.setShader(edge);
            canvas.save();
            canvas.clipPath(shape);
            canvas.drawPath(shape, paint);
            canvas.restore();
        }

        @Override
        public void getOutline(Outline outline) {
            if (body.isEmpty()) return;
            boolean even = true;
            for (float r : radii) even &= r == radii[0];
            if (even) {
                outline.setRoundRect(Math.round(body.left), Math.round(body.top),
                        Math.round(body.right), Math.round(body.bottom), radii[0]);
            } else {
                outline.setPath(shape);
            }
            outline.setAlpha(0f); // the system's own shadow would show through the pane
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

    static Pane pane(AppTheme.Palette palette, int thickness, float radiusPx) {
        float r = radiusPx;
        return pane(palette, thickness, new float[]{r, r, r, r, r, r, r, r});
    }

    static Pane pane(AppTheme.Palette palette, int thickness, float[] radiiPx) {
        return new Pane(palette.isDark, (palette.isDark ? DARK_TOP : LIGHT_TOP)[thickness],
                (palette.isDark ? DARK_BOTTOM : LIGHT_BOTTOM)[thickness], radiiPx);
    }

    /** A pane in the light of a color. */
    static Pane tinted(AppTheme.Palette palette, int color, float radiusPx) {
        float r = radiusPx;
        int c = color & 0x00FFFFFF;
        int light = AppTheme.blend(color, 0xFFFFFFFF, 0.14f) & 0x00FFFFFF;
        return new Pane(palette.isDark, palette.isDark ? c | 0x52000000 : light | 0xD6000000,
                palette.isDark ? c | 0x33000000 : light | 0xB0000000, new float[]{r, r, r, r, r, r, r, r});
    }

    /** A pane, or without the glass look the given flat color. */
    static Drawable card(AppTheme.Palette palette, int thickness, int plainColor, int radiusPx) {
        return palette.isGlass ? pane(palette, thickness, radiusPx) : CalendarDialogs.roundedBg(plainColor, radiusPx);
    }

    /** A sheet that floats in its own window. Goes with {@link #behind}. */
    static Drawable sheet(AppTheme.Palette palette, int radiusPx) {
        return card(palette, palette.canBlurBehind ? THICK : SOLID, palette.cardElevated, radiusPx);
    }

    /** What a dialog of the system holds: with the glass look the dialog itself is the pane. */
    static Drawable insideDialog(AppTheme.Palette palette, int radiusPx) {
        return palette.isGlass ? null : CalendarDialogs.roundedBg(palette.cardElevated, radiusPx);
    }

    /** Blurs or dims what is behind a sheet. */
    static void behind(Window window, AppTheme.Palette palette, float plainDim) {
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(palette.canBlurBehind ? plainDim * 0.45f : plainDim);
        if (!palette.canBlurBehind) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.setBlurBehindRadius(CalendarDialogs.dp(window.getContext(), 24));
        window.setAttributes(lp);
    }

    static boolean canBlurBehind(Context context) {
        WindowManager wm = context.getSystemService(WindowManager.class);
        return wm != null && wm.isCrossWindowBlurEnabled();
    }

    // ------------------------------------------------------------------ The wash of color behind everything

    static final class Backdrop extends Drawable {
        private static final int[] LIGHT = {0xFFFFD67A, 0xFFF6B79C, 0xFF9CC6F2, 0xFFCDBBF2};
        private static final int[] DARK = {0xFF8A6722, 0xFF7A3B2A, 0xFF1F4C86, 0xFF4E3477};
        /** Center x, center y and radius of each spot, as parts of the width and height. */
        private static final float[][] SPOTS = {
                {0.92f, 0.20f, 0.80f}, {0.02f, 0.42f, 0.75f}, {0.95f, 0.74f, 0.95f}, {0.10f, 0.96f, 0.85f}};

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Shader[] spots = new Shader[SPOTS.length];
        private final AppTheme.Palette palette;

        Backdrop(AppTheme.Palette palette) {
            this.palette = palette;
            paint.setDither(true);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            int[] colors = palette.isDark ? DARK : LIGHT;
            for (int i = 0; i < spots.length; i++) {
                int c = colors[i] & 0x00FFFFFF;
                spots[i] = new RadialGradient(b.left + b.width() * SPOTS[i][0], b.top + b.height() * SPOTS[i][1],
                        Math.max(1f, b.width() * SPOTS[i][2]),
                        new int[]{c | (palette.isDark ? 0xA0000000 : 0x9C000000),
                                c | (palette.isDark ? 0x48000000 : 0x46000000), c},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            paint.setShader(null);
            paint.setColor(palette.bgCanvas);
            canvas.drawRect(getBounds(), paint);
            for (Shader spot : spots) {
                if (spot == null) return;
                paint.setShader(spot);
                canvas.drawRect(getBounds(), paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    // ------------------------------------------------------------------ Colored glass and metal

    /** Shaders that are one unit high, stretched over each block when it is drawn. */
    private static final class Brush {
        final Matrix matrix = new Matrix();
        final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Shader shineShader = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{0x30FFFFFF, 0x0AFFFFFF, 0x00000000, 0x14000000},
                new float[]{0f, 0.45f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        final Shader edgeShader = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{0xA6FFFFFF, 0x33FFFFFF, 0x1FFFFFFF}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP);
        final Map<Integer, Shader> slanted = new HashMap<>();
        final Map<Integer, Shader> upright = new HashMap<>();

        Brush() {
            edge.setStyle(Paint.Style.STROKE);
        }

        Shader stretch(Shader unit, RectF r) {
            matrix.setScale(1f, r.height());
            matrix.postTranslate(0f, r.top);
            unit.setLocalMatrix(matrix);
            return unit;
        }

        /** The light falls at a slant; on a flat bar straight down, so that the parts of a long one match. */
        Shader metal(int color, RectF r) {
            boolean flat = r.height() < r.width() * 0.34f;
            Shader unit = (flat ? upright : slanted).computeIfAbsent(color | 0xFF000000, c -> new LinearGradient(
                    0f, 0f, flat ? 0f : 1f, 1f, Gold.metal(c), Gold.STOPS, Shader.TileMode.CLAMP));
            matrix.setScale(r.width(), r.height());
            matrix.postTranslate(r.left, r.top);
            unit.setLocalMatrix(matrix);
            return unit;
        }
    }

    private static final ThreadLocal<Brush> BRUSH = ThreadLocal.withInitial(Brush::new);

    /**
     * Paints an event. Without the glass look it is a flat block, and only gold shines.
     *
     * @param rawColor the color that was chosen
     * @param shown    the color it is shown in, also the one its text is made for
     * @param faded    for a day that is dimmed
     */
    static void block(Canvas canvas, RectF r, float radius, int rawColor, int shown, AppTheme.Palette palette,
                      boolean faded, float density, Paint paint) {
        boolean metal = !faded && !palette.isMonochrome && Gold.is(rawColor);
        if (!palette.isGlass && !metal) {
            paint.setColor(shown);
            canvas.drawRoundRect(r, radius, radius, paint);
            return;
        }
        Brush brush = BRUSH.get();
        if (palette.isGlass && !faded) {
            int under = AppTheme.blend(shown, 0xFF000000, palette.isDark ? 0.25f : 0.6f);
            paint.setShadowLayer(3.2f * density, 0f, 1.4f * density,
                    (under & 0x00FFFFFF) | (palette.isDark ? 0x99000000 : 0x5C000000));
        }
        if (metal) {
            paint.setColor(0xFF000000);
            paint.setShader(brush.metal(rawColor, r));
        } else {
            paint.setColor(faded ? shown : (shown & 0x00FFFFFF) | 0xEB000000);
        }
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.setShader(null);
        paint.clearShadowLayer();
        if (!palette.isGlass || faded) return;
        if (!metal) {
            brush.shine.setShader(brush.stretch(brush.shineShader, r));
            canvas.drawRoundRect(r, radius, radius, brush.shine);
        }
        float w = Math.max(1f, 0.9f * density);
        float half = w * 0.5f;
        brush.edge.setStrokeWidth(w);
        brush.edge.setShader(brush.stretch(brush.edgeShader, r));
        canvas.drawRoundRect(r.left + half, r.top + half, r.right - half, r.bottom - half,
                Math.max(0f, radius - half), Math.max(0f, radius - half), brush.edge);
    }

    /** The color a piece of glass gets: deep enough for the white text on it. */
    static int tone(int color) {
        int c = color;
        while (AppTheme.textColorOnPill(color) == 0xFFFFFFFF && contrast(0xFFFFFFFF, c) < 4.45) {
            c = AppTheme.blend(c, 0xFF000000, 0.96f);
        }
        return c;
    }

    /** From 1 (cannot be told apart) to 21 (black on white). */
    static double contrast(int a, int b) {
        double la = Color.luminance(a);
        double lb = Color.luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** A color in a list, shown the way the events of that color look. */
    static GradientDrawable swatch(int rawColor, AppTheme.Palette palette, int radiusPx) {
        int shown = AppTheme.displayEventColor(rawColor, palette); // stays the same number for gold
        GradientDrawable g = CalendarDialogs.roundedBg(shown, radiusPx);
        if (palette.isGlass && !Gold.is(rawColor)) {
            g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            g.setColors(new int[]{AppTheme.blend(0xFFFFFFFF, shown, 0.22f), shown});
        }
        return g;
    }

    /** Fills a shape with a color; gold gets its shine. */
    static void fill(GradientDrawable shape, int color) {
        int[] metal = Gold.metal(color);
        if (metal == null) {
            shape.setColor(color);
        } else {
            shape.setOrientation(GradientDrawable.Orientation.TL_BR);
            shape.setColors(metal, Gold.STOPS);
        }
    }

    /** The cell of a day in the month view. */
    static void tile(Canvas canvas, RectF r, float radius, AppTheme.Palette palette, boolean faded, float density,
                     Paint paint) {
        if (!faded) {
            paint.setShadowLayer(2.6f * density, 0f, 1.1f * density, palette.isDark ? 0x59000000 : 0x24463A22);
        }
        paint.setColor(palette.isDark ? (faded ? 0x12FFFFFF : 0x26FFFFFF) : (faded ? 0x66FFFFFF : 0xC4FFFFFF));
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.clearShadowLayer();
        Brush brush = BRUSH.get();
        float w = Math.max(1f, 0.8f * density);
        brush.edge.setStrokeWidth(w);
        brush.edge.setShader(brush.stretch(brush.edgeShader, r));
        canvas.drawRoundRect(r.left + w * 0.5f, r.top + w * 0.5f, r.right - w * 0.5f, r.bottom - w * 0.5f,
                radius, radius, brush.edge);
    }
}
