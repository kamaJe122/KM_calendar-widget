package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Gold and the frosted-glass look. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp-420dpi")
public class GlassLookTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT);
    }

    private static List<CalendarDataRepository.EventColorOption> everyColor() {
        List<CalendarDataRepository.EventColorOption> all = new ArrayList<>(CalendarDataRepository.goldChoices());
        all.addAll(CalendarDataRepository.goldPartnerChoices());
        all.addAll(CalendarDataRepository.calendarColorChoices());
        return all;
    }

    @Test
    public void theLookCanBeSwitchedOffAndBlackAndWhiteGoesFirst() {
        assertTrue(AppTheme.of(app).isGlass);
        AppPrefs.setMonochromeMode(app, true);
        assertFalse(AppTheme.of(app).isGlass);
        assertTrue(AppTheme.of(app).isMonochrome);
        AppPrefs.setMonochromeMode(app, false);
        AppPrefs.setGlassLook(app, false);
        assertEquals(AppTheme.of(false, false), AppTheme.of(app));
        assertEquals(AppTheme.of(true, false), AppTheme.ofWidget(app, true, false));
    }

    @Test
    public void everyColorIsOfferedOnce() {
        Set<Integer> colors = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (CalendarDataRepository.EventColorOption o : everyColor()) {
            assertTrue(o.name, colors.add(o.color));
            assertTrue(o.name, names.add(o.name));
        }
    }

    @Test
    public void tappingGoldGivesGold() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        int[] picked = {0};
        ColorPicker.show(activity, AppTheme.of(app), "顏色", 0xFFD50000, true, c -> picked[0] = c);
        View gold = find(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "金色");
        assertNotNull(gold);
        gold.performClick();
        assertEquals(Gold.GOLD, picked[0]);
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
    public void goldKeepsItsColorAndName() {
        for (boolean glass : new boolean[]{true, false}) {
            AppPrefs.setGlassLook(app, glass);
            assertEquals(Gold.GOLD, AppTheme.displayEventColor(Gold.GOLD, AppTheme.of(app)));
        }
        assertEquals("玫瑰金", CalendarDataRepository.colorName(0xFFD9A08B));
        assertNull(Gold.metal(0xFFF6BF26));
        // Google has no gold: an event that goes there gets the closest color it does have.
        assertEquals("香蕉黃", CalendarDataRepository.nearestColorName(Gold.GOLD));
    }

    @Test
    public void goldShinesAlsoWithoutTheGlassLook() {
        AppPrefs.setGlassLook(app, false);
        assertTrue(tones(Gold.GOLD) > 10);
        assertEquals(1, tones(0xFF039BE5));
        AppPrefs.setMonochromeMode(app, true);
        assertEquals(1, tones(Gold.GOLD));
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
        Glass.block(canvas, new RectF(20, 20, 280, 180), 12f, color, AppTheme.displayEventColor(color, p), p,
                false, 2.6f, new Paint(Paint.ANTI_ALIAS_FLAG));
        return b;
    }

    /** The shine and what is behind the glass must not swallow the title at the top of a block. */
    @Test
    public void titlesCanBeReadOnEveryColor() {
        StringBuilder bad = new StringBuilder();
        for (int mode : new int[]{AppPrefs.THEME_LIGHT, AppPrefs.THEME_DARK}) {
            AppPrefs.setThemeMode(app, mode);
            AppTheme.Palette p = AppTheme.of(app);
            assertTrue(p.isGlass);
            for (CalendarDataRepository.EventColorOption o : everyColor()) {
                int text = AppTheme.textColorOnPill(AppTheme.displayEventColor(o.color, p));
                Bitmap b = block(o.color, p, p.isDark ? 0xFF14151A : 0xFFFFFFFF);
                double worst = 21;
                for (int x = 30; x < 270; x += 12) {
                    for (int y = 28; y < 172; y += 6) worst = Math.min(worst, Glass.contrast(text, b.getPixel(x, y)));
                }
                if (worst < 3) bad.append(String.format("%s %s %.2f\n", p.isDark ? "深色" : "淺色", o.name, worst));
            }
        }
        assertEquals("", bad.toString());
    }
}
