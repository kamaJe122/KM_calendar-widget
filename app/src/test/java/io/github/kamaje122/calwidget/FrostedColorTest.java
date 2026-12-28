package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Gold and its partners, white and black: colors for lists and events that look like frosted glass. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp-420dpi")
public class FrostedColorTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT);
    }

    private static List<CalendarDataRepository.EventColorOption> frosted() {
        return CalendarDataRepository.frostedChoices();
    }

    @Test
    public void tappingGoldGivesGold() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        int[] picked = {0};
        ColorPicker.show(activity, AppTheme.of(app), "顏色", 0xFFD50000, true, c -> picked[0] = c);
        View gold = find(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "金色");
        assertNotNull(gold);
        gold.performClick();
        assertEquals(FrostedColor.GOLD, picked[0]);
        assertFalse(ShadowDialog.getLatestDialog().isShowing());
    }

    private static View find(View v, String description) {
        if (description.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                View found = find(((ViewGroup) v).getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    public void onlyTheseColorsAreFrosted() {
        for (CalendarDataRepository.EventColorOption o : frosted()) {
            assertEquals(o.name, o.color, AppTheme.displayEventColor(o.color, AppTheme.of(app)));
            assertTrue(o.name, tones(o.color) > 10);
        }
        for (CalendarDataRepository.EventColorOption o : CalendarDataRepository.calendarColorChoices()) {
            assertFalse(o.name, FrostedColor.is(o.color));
            assertEquals(o.name, 1, tones(o.color));
        }
        AppPrefs.setMonochromeMode(app, true);
        assertEquals(1, tones(FrostedColor.GOLD));
    }

    private int tones(int color) {
        Bitmap b = block(color, AppTheme.of(app), 0xFFFFFFFF);
        Set<Integer> seen = new HashSet<>();
        for (int y = 40; y < 160; y++) seen.add(b.getPixel(150, y));
        return seen.size();
    }

    private static Bitmap block(int color, AppTheme.Palette p, int behind) {
        Bitmap b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(behind);
        FrostedColor.block(canvas, new RectF(20, 20, 280, 180), 12f, color, AppTheme.displayEventColor(color, p), p,
                false, 2.6f, new Paint(Paint.ANTI_ALIAS_FLAG));
        return b;
    }

    /** White on a white day, black on a black one: also when it is in the past, and as a small patch. */
    @Test
    public void whiteAndBlackStandOut() {
        for (int mode : new int[]{AppPrefs.THEME_LIGHT, AppPrefs.THEME_DARK}) {
            AppPrefs.setThemeMode(app, mode);
            AppTheme.Palette p = AppTheme.of(app);
            for (int color : new int[]{FrostedColor.WHITE, FrostedColor.BLACK}) {
                for (int behind : new int[]{p.bgCell, p.bgCanvas, p.bgCellOutsideMonth}) {
                    String what = CalendarDataRepository.colorName(color) + (p.isDark ? " 深色 " : " 淺色 ");
                    assertTrue(what, edge(block(color, p, behind), behind) > 1.5);

                    Bitmap past = paper(behind);
                    FrostedColor.block(new Canvas(past), new RectF(20, 20, 280, 180), 12f, color,
                            AppTheme.pastPillColor(color, p), p, true, 2.6f, new Paint(Paint.ANTI_ALIAS_FLAG));
                    assertTrue(what + "過去", edge(past, behind) > 1.5);

                    Bitmap patch = paper(behind);
                    GradientDrawable shape = CalendarDialogs.roundedBg(color, 12);
                    shape.setBounds(20, 20, 280, 180);
                    shape.draw(new Canvas(patch));
                    assertTrue(what + "色塊", edge(patch, behind) > 1.5);
                }
            }
        }
    }

    private static Bitmap paper(int color) {
        Bitmap b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888);
        b.eraseColor(color);
        return b;
    }

    /** How clearly the left edge can be seen. */
    private static double edge(Bitmap b, int behind) {
        double best = 1;
        for (int x = 18; x < 26; x++) best = Math.max(best, contrast(behind, b.getPixel(x, 100)));
        return best;
    }

    @Test
    public void googleGetsGraphiteForWhiteAndBlack() {
        for (int color : new int[]{FrostedColor.WHITE, FrostedColor.BLACK}) {
            assertEquals("石墨灰", CalendarDataRepository.googleColorName(FrostedColor.googleKey(color)));
        }
    }

    /** The light on the glass must not swallow the text of an event. */
    @Test
    public void textCanBeReadOnEveryFrostedColor() {
        StringBuilder bad = new StringBuilder();
        for (int mode : new int[]{AppPrefs.THEME_LIGHT, AppPrefs.THEME_DARK}) {
            AppPrefs.setThemeMode(app, mode);
            AppTheme.Palette p = AppTheme.of(app);
            for (CalendarDataRepository.EventColorOption o : frosted()) {
                int text = AppTheme.textColorOnPill(AppTheme.displayEventColor(o.color, p));
                Bitmap b = block(o.color, p, p.bgCell);
                double worst = 21;
                for (int x = 30; x < 270; x += 12) {
                    for (int y = 28; y < 172; y += 6) worst = Math.min(worst, contrast(text, b.getPixel(x, y)));
                }
                if (worst < 3.5) bad.append(String.format("%s %s %.2f\n", p.isDark ? "深色" : "淺色", o.name, worst));
            }
        }
        assertEquals("", bad.toString());
    }

    /** From 1 (cannot be told apart) to 21 (black on white). */
    private static double contrast(int a, int b) {
        double la = Color.luminance(a);
        double lb = Color.luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }
}
