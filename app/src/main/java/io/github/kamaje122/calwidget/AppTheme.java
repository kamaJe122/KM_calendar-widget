package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;

/**
 * Warm ivory / clay color palettes for Light, Dark, and Pure Monochrome (Black & White) modes,
 * plus contrast-aware text color helpers for event pills.
 */
public final class AppTheme {

    public static final class Palette {
        public final boolean isDark;
        public final boolean isMonochrome;
        /** Frosted glass: see {@link Glass}. */
        public final boolean isGlass;
        /** The phone can blur what is behind a dialog right now. */
        public final boolean canBlurBehind;
        public final int bgAppBar;
        public final int bgCanvas;
        public final int bgCell;
        public final int bgCellOutsideMonth;
        public final int gridBorder;
        public final int textPrimary;
        public final int textSecondary;
        public final int textDim;
        public final int todayFill;
        public final int todayText;
        public final int selectedStroke;
        public final int nowIndicator;
        public final int fabBg;
        public final int fabIcon;
        public final int drawerBg;
        public final int drawerActivePill;
        public final int drawerActiveText;
        public final int divider;
        public final int cardElevated;
        public final int chipBg;

        Palette(boolean isDark, boolean isMonochrome, boolean isGlass, boolean canBlurBehind, int bgAppBar, int bgCanvas, int bgCell, int bgCellOutsideMonth,
                int gridBorder, int textPrimary, int textSecondary, int textDim,
                int todayFill, int todayText, int selectedStroke, int nowIndicator,
                int fabBg, int fabIcon, int drawerBg, int drawerActivePill, int drawerActiveText,
                int divider, int cardElevated, int chipBg) {
            this.isDark = isDark;
            this.isMonochrome = isMonochrome;
            this.isGlass = isGlass;
            this.canBlurBehind = canBlurBehind;
            this.bgAppBar = bgAppBar;
            this.bgCanvas = bgCanvas;
            this.bgCell = bgCell;
            this.bgCellOutsideMonth = bgCellOutsideMonth;
            this.gridBorder = gridBorder;
            this.textPrimary = textPrimary;
            this.textSecondary = textSecondary;
            this.textDim = textDim;
            this.todayFill = todayFill;
            this.todayText = todayText;
            this.selectedStroke = selectedStroke;
            this.nowIndicator = nowIndicator;
            this.fabBg = fabBg;
            this.fabIcon = fabIcon;
            this.drawerBg = drawerBg;
            this.drawerActivePill = drawerActivePill;
            this.drawerActiveText = drawerActiveText;
            this.divider = divider;
            this.cardElevated = cardElevated;
            this.chipBg = chipBg;
        }
    }

    private static final Palette LIGHT = new Palette(
            false,
            false,
            false,
            false,
            0xFFFAF9F5, // bgAppBar
            0xFFF0EEE6, // bgCanvas
            0xFFFFFFFF, // bgCell
            0xFFF6F5EF, // bgCellOutsideMonth
            0xFFE3E0D5, // gridBorder
            0xFF1F1E1D, // textPrimary
            0xFF63615B, // textSecondary
            0xFF8F8D84, // textDim
            0xFFB85535, // todayFill
            0xFFFFFFFF, // todayText
            0xFFB85535, // selectedStroke
            0xFFD97757, // nowIndicator
            0xFFD97757, // fabBg
            0xFFFFFFFF, // fabIcon
            0xFFF5F4ED, // drawerBg
            0xFF3D3D3A, // drawerActivePill
            0xFFFAF9F5, // drawerActiveText
            0xFFE3E0D5, // divider
            0xFFFFFFFF, // cardElevated
            0xFFEEECE2  // chipBg
    );

    private static final Palette DARK = new Palette(
            true,
            false,
            false,
            false,
            0xFF262624, // bgAppBar
            0xFF1F1E1D, // bgCanvas
            0xFF30302E, // bgCell
            0xFF282826, // bgCellOutsideMonth
            0xFF3E3E3A, // gridBorder
            0xFFF5F4EE, // textPrimary
            0xFFB7B5A9, // textSecondary
            0xFF7F7D75, // textDim
            0xFFD97757, // todayFill
            0xFF1F1E1D, // todayText
            0xFFE08B6D, // selectedStroke
            0xFFD97757, // nowIndicator
            0xFFD97757, // fabBg
            0xFFFFFFFF, // fabIcon
            0xFF1F1E1D, // drawerBg
            0xFFE8E6DC, // drawerActivePill
            0xFF1F1E1D, // drawerActiveText
            0xFF3E3E3A, // divider
            0xFF30302E, // cardElevated
            0xFF3A3A37  // chipBg
    );

    // Pure Black & White Minimalist Palettes (zero chromatic saturation anywhere!)
    private static final Palette MONO_LIGHT = new Palette(
            false,
            true,
            false,
            false,
            0xFFFFFFFF, // bgAppBar
            0xFFEDEDED, // bgCanvas
            0xFFFFFFFF, // bgCell
            0xFFF4F4F4, // bgCellOutsideMonth
            0xFFE0E0E0, // gridBorder
            0xFF000000, // textPrimary
            0xFF525252, // textSecondary
            0xFF969696, // textDim
            0xFF000000, // todayFill
            0xFFFFFFFF, // todayText
            0xFF000000, // selectedStroke
            0xFF000000, // nowIndicator
            0xFF000000, // fabBg
            0xFFFFFFFF, // fabIcon
            0xFFFFFFFF, // drawerBg
            0xFF000000, // drawerActivePill
            0xFFFFFFFF, // drawerActiveText
            0xFFE2E2E2, // divider
            0xFFFFFFFF, // cardElevated
            0xFFEDEDED  // chipBg
    );

    private static final Palette MONO_DARK = new Palette(
            true,
            true,
            false,
            false,
            0xFF000000, // bgAppBar
            0xFF000000, // bgCanvas
            0xFF0E0E0E, // bgCell
            0xFF060606, // bgCellOutsideMonth
            0xFF262626, // gridBorder
            0xFFFFFFFF, // textPrimary
            0xFFA3A3A3, // textSecondary
            0xFF595959, // textDim
            0xFFFFFFFF, // todayFill
            0xFF000000, // todayText
            0xFFFFFFFF, // selectedStroke
            0xFFFFFFFF, // nowIndicator
            0xFFFFFFFF, // fabBg
            0xFF000000, // fabIcon
            0xFF080808, // drawerBg
            0xFFFFFFFF, // drawerActivePill
            0xFF000000, // drawerActiveText
            0xFF242424, // divider
            0xFF121212, // cardElevated
            0xFF1F1F1F  // chipBg
    );

    private static final Palette[] GLASS = {
            glassLight(false), glassLight(true), glassDark(false), glassDark(true)};

    // What is seen through (lines, chips) is translucent; everything that may hold something else is not.
    private static Palette glassLight(boolean canBlurBehind) {
        return new Palette(
                false,
                false,
                true,
                canBlurBehind,
                0xFFF8F3E9, // bgAppBar
                0xFFF6F1E7, // bgCanvas
                0xFFFFFFFF, // bgCell
                0xFFF6F5EF, // bgCellOutsideMonth
                0x213D3625, // gridBorder
                0xFF1F1E1D, // textPrimary
                0xFF55534D, // textSecondary
                0xFF76746B, // textDim
                0xFFB85535, // todayFill
                0xFFFFFFFF, // todayText
                0xFFA84A2C, // selectedStroke
                0xFFD97757, // nowIndicator
                0xFFD2694A, // fabBg
                0xFFFFFFFF, // fabIcon
                0xFFF8F3E9, // drawerBg
                0xFF3D3D3A, // drawerActivePill
                0xFFFAF9F5, // drawerActiveText
                0x1F3D3625, // divider
                0xFFFBF9F4, // cardElevated
                0x173D3625  // chipBg
        );
    }

    private static Palette glassDark(boolean canBlurBehind) {
        return new Palette(
                true,
                false,
                true,
                canBlurBehind,
                0xFF17181D, // bgAppBar
                0xFF14151A, // bgCanvas
                0xFF2C2D33, // bgCell
                0xFF202127, // bgCellOutsideMonth
                0x26FFFFFF, // gridBorder
                0xFFF7F6F1, // textPrimary
                0xFFC6C4BA, // textSecondary
                0xFF98968D, // textDim
                0xFFD97757, // todayFill
                0xFF1F1E1D, // todayText
                0xFFF0A082, // selectedStroke
                0xFFE98864, // nowIndicator
                0xFFD2694A, // fabBg
                0xFFFFFFFF, // fabIcon
                0xFF1E1F25, // drawerBg
                0xFFE8E6DC, // drawerActivePill
                0xFF1F1E1D, // drawerActiveText
                0x26FFFFFF, // divider
                0xFF2C2D33, // cardElevated
                0x26FFFFFF  // chipBg
        );
    }

    private AppTheme() {
    }

    public static boolean resolveIsDark(Context context) {
        int mode = AppPrefs.getThemeMode(context);
        if (mode == AppPrefs.THEME_LIGHT) return false;
        if (mode == AppPrefs.THEME_DARK) return true;
        int nightFlags = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightFlags == Configuration.UI_MODE_NIGHT_YES;
    }

    public static Palette of(Context context) {
        boolean mono = AppPrefs.isMonochromeMode(context);
        if (mono || !AppPrefs.isGlassLook(context)) return of(resolveIsDark(context), mono);
        return GLASS[(resolveIsDark(context) ? 2 : 0) + (Glass.canBlurBehind(context) ? 1 : 0)];
    }

    /** For the pictures in home screen widgets, which cannot blur anything. */
    static Palette ofWidget(Context context, boolean isDark, boolean isMonochrome) {
        return !isMonochrome && AppPrefs.isGlassLook(context) ? GLASS[isDark ? 2 : 0] : of(isDark, isMonochrome);
    }

    public static Palette of(boolean isDark, boolean isMonochrome) {
        if (isMonochrome) {
            return isDark ? MONO_DARK : MONO_LIGHT;
        }
        return isDark ? DARK : LIGHT;
    }

    /** Explicit Light/Dark Activity theme so system widgets never invert against in-app theme. */
    public static int activityTheme(Context context) {
        boolean dark = resolveIsDark(context);
        if (AppPrefs.isMonochromeMode(context)) {
            return dark
                    ? R.style.Theme_KMCalendar_Dark_NoActionBar_Mono
                    : R.style.Theme_KMCalendar_Light_NoActionBar_Mono;
        }
        return dark
                ? R.style.Theme_KMCalendar_Dark_NoActionBar
                : R.style.Theme_KMCalendar_Light_NoActionBar;
    }

    /** Explicit Light/Dark AlertDialog / Picker theme matching the active palette. */
    public static int dialogTheme(Palette palette) {
        if (palette != null && palette.isGlass) {
            if (palette.canBlurBehind) {
                return palette.isDark ? R.style.Theme_KMCalendar_Dialog_Dark_Blur
                        : R.style.Theme_KMCalendar_Dialog_Light_Blur;
            }
            return palette.isDark ? R.style.Theme_KMCalendar_Dialog_Dark_Pane
                    : R.style.Theme_KMCalendar_Dialog_Light_Pane;
        }
        return dialogTheme(palette != null && palette.isDark, palette != null && palette.isMonochrome);
    }

    public static int dialogTheme(Context context) {
        return dialogTheme(of(context));
    }

    private static int dialogTheme(boolean dark, boolean mono) {
        if (mono) {
            return dark ? R.style.Theme_KMCalendar_Dialog_Dark_Mono : R.style.Theme_KMCalendar_Dialog_Light_Mono;
        }
        return dark ? R.style.Theme_KMCalendar_Dialog_Dark : R.style.Theme_KMCalendar_Dialog_Light;
    }

    /** Book-style serif used only for large titles and dates; body text stays sans-serif. */
    public static Typeface titleTypeface() {
        return Typeface.create(Typeface.SERIF, Typeface.NORMAL);
    }

    /** Linear blend: {@code amount} of {@code over} on top of {@code base}. */
    public static int blend(int over, int base, float amount) {
        float k = 1f - amount;
        return Color.rgb(
                Math.round(Color.red(over) * amount + Color.red(base) * k),
                Math.round(Color.green(over) * amount + Color.green(base) * k),
                Math.round(Color.blue(over) * amount + Color.blue(base) * k));
    }

    public static int warningText(Palette palette) {
        if (palette.isMonochrome) return palette.textSecondary;
        return palette.isDark ? 0xFFE8B878 : 0xFF8A5316;
    }

    /** Drops one leading decorative emoji ("📅 日曆排序" → "日曆排序"); emoji-only labels are kept. */
    public static String plainLabel(String label) {
        if (label == null || label.isEmpty()) return label;
        int cp = label.codePointAt(0);
        boolean decorative = cp >= 0x1F000
                || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF)
                || (cp >= 0x23E9 && cp <= 0x23FF);
        boolean stateMark = cp >= 0x2713 && cp <= 0x2718; // ✓ ✕ carry meaning
        if (!decorative || stateMark) return label;
        int i = Character.charCount(cp);
        while (i < label.length() && (label.charAt(i) == '\uFE0F' || label.charAt(i) == ' ')) i++;
        return i < label.length() ? label.substring(i) : label;
    }

    /**
     * Resolves an event or calendar swatch color for display, converting any color to pure
     * high-contrast Black/White when Monochrome Mode is active.
     */
    public static int displayEventColor(int rawColor, Palette palette) {
        if (palette != null && palette.isMonochrome) {
            return palette.isDark ? 0xFFEDEDED : 0xFF141414;
        }
        int color = normalizePillColor(rawColor);
        if (Gold.is(color)) return color;
        return palette != null && palette.isGlass ? Glass.tone(soften(color, 0.93f, 0.97f)) : soften(color, 0.80f, 0.93f);
    }

    /**
     * Display-only: eases neon calendar colors toward the warm palette while keeping each hue
     * recognizable. The stored / synced color value is never changed.
     */
    private static int soften(int color, float saturation, float ownHue) {
        int luma = Math.round(0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color));
        int calmer = blend(color, Color.rgb(luma, luma, luma), saturation);
        return blend(calmer, 0xFF8A6F5C, ownHue);
    }

    /**
     * For an event with its own color, paints its calendar's color as a stripe on the pill's left edge.
     * Call right after drawing the pill; returns the width the title has to move right (0 = no stripe).
     */
    static float drawCalendarStripe(android.graphics.Canvas canvas, android.graphics.RectF pill, float radius,
            CalendarEvent ev, Palette palette, boolean past, float density, android.graphics.Paint paint) {
        if (!ev.hasOwnColor() || palette.isMonochrome) return 0f;
        float stripe = Math.min(4f * density, pill.width() * 0.2f);
        float gap = Math.min(1.2f * density, stripe * 0.4f);
        int saved = paint.getColor();
        canvas.save();
        canvas.clipRect(pill.left, pill.top, pill.left + stripe + gap, pill.bottom);
        paint.setColor(palette.bgCanvas);
        canvas.drawRoundRect(pill, radius, radius, paint);
        canvas.clipRect(pill.left, pill.top, pill.left + stripe, pill.bottom);
        paint.setColor(past ? pastPillColor(ev.calendarColor, palette) : displayEventColor(ev.calendarColor, palette));
        canvas.drawRoundRect(pill, radius, radius, paint);
        canvas.restore();
        paint.setColor(saved);
        return stripe + gap;
    }

    /**
     * Picks dark text on bright/white pills and crisp white text on dark/black pills.
     */
    public static int textColorOnPill(int bgColor) {
        int r = Color.red(bgColor);
        int g = Color.green(bgColor);
        int b = Color.blue(bgColor);
        double lum = 0.299 * r + 0.587 * g + 0.114 * b;
        return lum >= 158.0 ? 0xFF111111 : 0xFFFFFFFF;
    }

    public static int subTextColorOnPill(int bgColor) {
        int main = textColorOnPill(bgColor);
        return main == 0xFF111111 ? 0xCC111111 : 0xEBFFFFFF;
    }

    public static int normalizePillColor(int rawColor) {
        return rawColor | 0xFF000000;
    }

    /**
     * Lowers chromatic saturation for past dates (yesterday and earlier), or uses pure neutral gray
     * in Monochrome Mode.
     */
    public static int pastPillColor(int rawColor, Palette palette) {
        if (palette != null && palette.isMonochrome) {
            return palette.isDark ? 0xFF2E2E2E : 0xFFDCDCDC;
        }
        int c = normalizePillColor(rawColor);
        int r = Color.red(c);
        int g = Color.green(c);
        int b = Color.blue(c);
        float lum = 0.299f * r + 0.587f * g + 0.114f * b;

        float chromaKeep = 0.44f;
        float grayMix = 1f - chromaKeep;
        float dr = r * chromaKeep + lum * grayMix;
        float dg = g * chromaKeep + lum * grayMix;
        float db = b * chromaKeep + lum * grayMix;

        int bg = palette != null ? palette.bgCellOutsideMonth : 0xFFF6F5EF;
        float cellKeep = (palette != null && palette.isDark) ? 0.80f : 0.84f;
        float cellMix = 1f - cellKeep;
        int outR = Math.round(dr * cellKeep + Color.red(bg) * cellMix);
        int outG = Math.round(dg * cellKeep + Color.green(bg) * cellMix);
        int outB = Math.round(db * cellKeep + Color.blue(bg) * cellMix);

        return Color.rgb(
                Math.max(0, Math.min(255, outR)),
                Math.max(0, Math.min(255, outG)),
                Math.max(0, Math.min(255, outB))
        );
    }

    public static int pastTextColorOnPill(int origBgColor) {
        int main = textColorOnPill(origBgColor);
        return main == 0xFF111111 ? 0xBF111111 : 0xEEFFFFFF;
    }

    public static int pastTextColorOnPill(int origBgColor, Palette palette) {
        if (palette != null && palette.isMonochrome) {
            return palette.isDark ? 0xFFA8A8A8 : 0xFF333333;
        }
        return pastTextColorOnPill(origBgColor);
    }
}
