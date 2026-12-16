package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * Material 3 color palettes for Light, Dark, and Pure Monochrome (Black & White) modes,
 * plus contrast-aware text color helpers for event pills.
 */
public final class AppTheme {

    public static final class Palette {
        public final boolean isDark;
        public final boolean isMonochrome;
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

        Palette(boolean isDark, boolean isMonochrome, int bgAppBar, int bgCanvas, int bgCell, int bgCellOutsideMonth,
                int gridBorder, int textPrimary, int textSecondary, int textDim,
                int todayFill, int todayText, int selectedStroke, int nowIndicator,
                int fabBg, int fabIcon, int drawerBg, int drawerActivePill, int drawerActiveText,
                int divider, int cardElevated, int chipBg) {
            this.isDark = isDark;
            this.isMonochrome = isMonochrome;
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
            0xFFEDEFF3, // bgAppBar
            0xFFE6E9EF, // bgCanvas
            0xFFFFFFFF, // bgCell
            0xFFF6F7FA, // bgCellOutsideMonth
            0xFFDCE0E8, // gridBorder
            0xFF1F1F1F, // textPrimary
            0xFF5F6368, // textSecondary
            0xFF9AA0A6, // textDim
            0xFF1B1B1F, // todayFill
            0xFFFFFFFF, // todayText
            0xFF1A73E8, // selectedStroke
            0xFF1B1B1F, // nowIndicator
            0xFF2D3135, // fabBg
            0xFFFFFFFF, // fabIcon
            0xFFF4F6FA, // drawerBg
            0xFF42454A, // drawerActivePill
            0xFFFFFFFF, // drawerActiveText
            0xFFDADCE0, // divider
            0xFFFFFFFF, // cardElevated
            0xFFE2E6EE  // chipBg
    );

    private static final Palette DARK = new Palette(
            true,
            false,
            0xFF14171F, // bgAppBar
            0xFF0E1117, // bgCanvas
            0xFF1B202B, // bgCell
            0xFF151922, // bgCellOutsideMonth
            0xFF282F3E, // gridBorder
            0xFFE8EAED, // textPrimary
            0xFF9AA0A6, // textSecondary
            0xFF5F6672, // textDim
            0xFFA8C7FA, // todayFill
            0xFF062E6F, // todayText
            0xFF8AB4F8, // selectedStroke
            0xFFE8EAED, // nowIndicator
            0xFF334155, // fabBg
            0xFFFFFFFF, // fabIcon
            0xFF181C26, // drawerBg
            0xFF334155, // drawerActivePill
            0xFFE8EAED, // drawerActiveText
            0xFF2A3140, // divider
            0xFF212735, // cardElevated
            0xFF262D3D  // chipBg
    );

    // Pure Black & White Minimalist Palettes (zero chromatic saturation anywhere!)
    private static final Palette MONO_LIGHT = new Palette(
            false,
            true,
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
        return of(resolveIsDark(context), AppPrefs.isMonochromeMode(context));
    }

    public static Palette of(boolean isDark, boolean isMonochrome) {
        if (isMonochrome) {
            return isDark ? MONO_DARK : MONO_LIGHT;
        }
        return isDark ? DARK : LIGHT;
    }

    /** Explicit Light/Dark Activity theme so system widgets never invert against in-app theme. */
    public static int activityTheme(Context context) {
        return resolveIsDark(context)
                ? R.style.Theme_KMCalendar_Dark_NoActionBar
                : R.style.Theme_KMCalendar_Light_NoActionBar;
    }

    /** Explicit Light/Dark AlertDialog / Picker theme matching the active palette. */
    public static int dialogTheme(Palette palette) {
        boolean dark = palette != null && palette.isDark;
        return dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    public static int dialogTheme(Context context) {
        return resolveIsDark(context)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    /**
     * Resolves an event or calendar swatch color for display, converting any color to pure
     * high-contrast Black/White when Monochrome Mode is active.
     */
    public static int displayEventColor(int rawColor, Palette palette) {
        if (palette != null && palette.isMonochrome) {
            return palette.isDark ? 0xFFEDEDED : 0xFF141414;
        }
        return normalizePillColor(rawColor);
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

        int bg = palette != null ? palette.bgCellOutsideMonth : 0xFFF6F7FA;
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
