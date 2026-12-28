package io.github.kamaje122.calwidget;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;

import java.util.HashMap;
import java.util.Map;

/**
 * Colors for lists and events that look like frosted glass: gold, and colors that go well with it. Light comes
 * from the upper left, the upper edge is bright, and the glass throws a soft shadow. Every other color stays flat.
 */
final class FrostedColor {

    static final int GOLD = 0xFFD4AF37;

    static final int[] GOLDS = {GOLD, 0xFFE3CDA4, 0xFFD9A08B, 0xFF8F6229};
    static final String[] GOLD_NAMES = {"金色", "香檳金", "玫瑰金", "古銅金"};

    static final int[] PARTNERS = {0xFF2C4F85, 0xFF1F6B57, 0xFF8C2F45};
    static final String[] PARTNER_NAMES = {"夜幕藍", "墨綠", "酒紅"};

    /** The closest colors that Google has for an event: golds first, then partners. */
    private static final String[] GOOGLE_KEYS = {"5", "5", "4", "6", "9", "10", "11"};

    /** From the lit corner to the far one: golds first, then partners. */
    private static final int[][] TONES = {
            {0xFFF5E3A6, 0xFFE3C566, 0xFFD4AF37, 0xFFC79F2C},
            {0xFFFAF1DF, 0xFFEEDFC2, 0xFFE3CDA4, 0xFFD8BF92},
            {0xFFF7DCD1, 0xFFE8BBAA, 0xFFD9A08B, 0xFFCF9480},
            {0xFFA67A3E, 0xFF996D31, 0xFF8F6229, 0xFF805622},
            {0xFF56759F, 0xFF3D6094, 0xFF2C4F85, 0xFF264678},
            {0xFF487F6E, 0xFF2E7661, 0xFF1F6B57, 0xFF1A5F4C},
            {0xFFA65468, 0xFF984055, 0xFF8C2F45, 0xFF7E293D},
    };
    private static final float[] STOPS = {0f, 0.32f, 0.72f, 1f};

    private FrostedColor() {
    }

    private static int indexOf(int color) {
        int opaque = color | 0xFF000000;
        for (int i = 0; i < GOLDS.length; i++) if (GOLDS[i] == opaque) return i;
        for (int i = 0; i < PARTNERS.length; i++) if (PARTNERS[i] == opaque) return GOLDS.length + i;
        return -1;
    }

    static boolean is(int color) {
        return indexOf(color) >= 0;
    }

    static boolean isGold(int color) {
        int i = indexOf(color);
        return i >= 0 && i < GOLDS.length;
    }

    /** What a color of this class is called, or null for every other color. */
    static String name(int color) {
        int i = indexOf(color);
        return i < 0 ? null : i < GOLDS.length ? GOLD_NAMES[i] : PARTNER_NAMES[i - GOLDS.length];
    }

    /** The color that Google gets for an event in this one, or "" for every other color. */
    static String googleKey(int color) {
        int i = indexOf(color);
        return i < 0 ? "" : GOOGLE_KEYS[i];
    }

    /** Fills a shape with a color. */
    static void fill(GradientDrawable shape, int color) {
        int i = indexOf(color);
        if (i < 0 || color >>> 24 != 0xFF) {
            shape.setColor(color);
        } else {
            shape.setOrientation(GradientDrawable.Orientation.TL_BR);
            shape.setColors(TONES[i], STOPS);
        }
    }

    /** Shaders that are one unit big, stretched over each block when it is drawn. */
    private static final class Brush {
        final Matrix matrix = new Matrix();
        final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Shader edgeShader = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{0xB3FFFFFF, 0x40FFFFFF, 0x26FFFFFF}, new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
        final Map<Integer, Shader> slanted = new HashMap<>();
        final Map<Integer, Shader> upright = new HashMap<>();

        Brush() {
            edge.setStyle(Paint.Style.STROKE);
        }

        Shader stretch(Shader unit, RectF r) {
            matrix.setScale(r.width(), r.height());
            matrix.postTranslate(r.left, r.top);
            unit.setLocalMatrix(matrix);
            return unit;
        }

        /** On a flat bar the light falls straight down, so that the parts of a long event match. */
        Shader glass(int index, RectF r) {
            boolean flat = r.height() < r.width() * 0.34f;
            return stretch((flat ? upright : slanted).computeIfAbsent(index, i -> new LinearGradient(
                    0f, 0f, flat ? 0f : 1f, 1f, TONES[i], STOPS, Shader.TileMode.CLAMP)), r);
        }
    }

    private static final ThreadLocal<Brush> BRUSH = ThreadLocal.withInitial(Brush::new);

    /**
     * Paints an event.
     *
     * @param rawColor the color that was chosen
     * @param shown    the flat color it is shown in when it is not frosted
     * @param faded    for a day that is dimmed
     */
    static void block(Canvas canvas, RectF r, float radius, int rawColor, int shown, AppTheme.Palette palette,
                      boolean faded, float density, Paint paint) {
        int index = faded || palette.isMonochrome ? -1 : indexOf(rawColor);
        paint.setColor(shown);
        if (index < 0) {
            canvas.drawRoundRect(r, radius, radius, paint);
            return;
        }
        Brush brush = BRUSH.get();
        int under = AppTheme.blend(shown, 0xFF000000, palette.isDark ? 0.2f : 0.45f);
        paint.setShadowLayer(3.4f * density, 0f, 1.6f * density,
                (under & 0x00FFFFFF) | (palette.isDark ? 0xB3000000 : 0x73000000));
        canvas.drawRoundRect(r, radius, radius, paint); // on its own: a shader would color the shadow, too
        paint.clearShadowLayer();
        paint.setShader(brush.glass(index, r));
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.setShader(null);
        float w = Math.max(1f, 0.9f * density);
        float half = w * 0.5f;
        float inner = Math.max(0f, radius - half);
        brush.edge.setStrokeWidth(w);
        brush.edge.setShader(brush.stretch(brush.edgeShader, r));
        canvas.drawRoundRect(r.left + half, r.top + half, r.right - half, r.bottom - half, inner, inner, brush.edge);
    }
}
