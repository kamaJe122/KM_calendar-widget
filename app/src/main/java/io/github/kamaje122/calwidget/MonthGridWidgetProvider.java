package io.github.kamaje122.calwidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Full-Month Grid Desktop Widget ("全月曆桌面小工具 · 最高支援 10×10"):
 * - Renders a crisp, density-aware full-month calendar grid matching Screenshot_20261129-085525.png
 *   (Gregorian + Lunar day headers, Today badge, stacked colored event pills, and ••• overflow dots)
 * - Dynamically adapts from compact 2×2 all the way up to 10×10 cells on any Android launcher
 * - Every widget instance (appWidgetId) has 100% independent display & calendar settings,
 *   accessible via desktop long-press -> Reconfigure (鉛筆/設定) OR optional header ⚙ button
 */
public class MonthGridWidgetProvider extends AppWidgetProvider {

    public static final int PROFILE_MONTH_DEFAULT = -2;

    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;
    public static final int THEME_MONO_LIGHT = 3;
    public static final int THEME_MONO_DARK = 4;

    public static final int FONT_SMALL = 0;
    public static final int FONT_NORMAL = 1;
    public static final int FONT_LARGE = 2;
    public static final int FONT_XLARGE = 3;

    public static final int DIM_PAST_DAYS = 0;     // 昨日往前降低飽和度
    public static final int DIM_OUTSIDE_MONTH = 1; // 參考圖經典樣式（非當月日期字體微淡）
    public static final int DIM_NONE = 2;          // 全部全彩

    public static final int TAP_DAY_OVERVIEW = 0;  // 開啟單日時間軸浮窗
    public static final int TAP_APP_MONTH = 1;     // 開啟 App 月視圖
    public static final int TAP_CREATE_EVENT = 2;  // 直接開啟新增行程

    private static final String PREFS = "calwidget_prefs";
    private static final String KEY_MG_INIT = "mg_init_";
    private static final String KEY_MG_THEME = "mg_theme";
    private static final String KEY_MG_ALPHA = "mg_alpha";
    private static final String KEY_MG_FONT = "mg_font";
    private static final String KEY_MG_MONDAY = "mg_monday";
    private static final String KEY_MG_LUNAR = "mg_lunar";
    private static final String KEY_MG_DIM = "mg_dim";
    private static final String KEY_MG_TAP = "mg_tap";
    private static final String KEY_MG_GEAR = "mg_gear";
    private static final String KEY_MG_OFFSET = "mg_offset_";
    private static final String KEY_MG_OFFSET_ON = "mg_offset_on_";

    private static final String ACTION_PREV_MONTH = "io.github.kamaje122.calwidget.MG_PREV_MONTH";
    private static final String ACTION_NEXT_MONTH = "io.github.kamaje122.calwidget.MG_NEXT_MONTH";
    private static final String ACTION_RESET_MONTH = "io.github.kamaje122.calwidget.MG_RESET_MONTH";

    // Caps single-widget ARGB_8888 bitmap safely around ~3.8 MB max even at 10x10 on QHD+/4K screens
    private static final long MAX_BITMAP_PIXELS = 950_000L;

    private static final String[] WEEKDAYS_SUN = {"日", "一", "二", "三", "四", "五", "六"};
    private static final String[] WEEKDAYS_MON = {"一", "二", "三", "四", "五", "六", "日"};

    private static final int[] ROW_IDS = {
            R.id.mg_row_0, R.id.mg_row_1, R.id.mg_row_2,
            R.id.mg_row_3, R.id.mg_row_4, R.id.mg_row_5
    };

    private static final int[] CELL_IDS = {
            R.id.mg_c0, R.id.mg_c1, R.id.mg_c2, R.id.mg_c3, R.id.mg_c4, R.id.mg_c5, R.id.mg_c6,
            R.id.mg_c7, R.id.mg_c8, R.id.mg_c9, R.id.mg_c10, R.id.mg_c11, R.id.mg_c12, R.id.mg_c13,
            R.id.mg_c14, R.id.mg_c15, R.id.mg_c16, R.id.mg_c17, R.id.mg_c18, R.id.mg_c19, R.id.mg_c20,
            R.id.mg_c21, R.id.mg_c22, R.id.mg_c23, R.id.mg_c24, R.id.mg_c25, R.id.mg_c26, R.id.mg_c27,
            R.id.mg_c28, R.id.mg_c29, R.id.mg_c30, R.id.mg_c31, R.id.mg_c32, R.id.mg_c33, R.id.mg_c34,
            R.id.mg_c35, R.id.mg_c36, R.id.mg_c37, R.id.mg_c38, R.id.mg_c39, R.id.mg_c40, R.id.mg_c41
    };

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        CalendarWidgetProvider.requestSync(context, CalendarWidgetProvider.SYNC_BACKGROUND_MS);
        if (appWidgetIds == null || appWidgetIds.length == 0) {
            updateAll(context);
            return;
        }
        for (int id : appWidgetIds) {
            updateWidget(context, id);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(
            Context context, AppWidgetManager appWidgetManager, int appWidgetId, Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions);
        updateWidget(context, appWidgetId);
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        super.onDeleted(context, appWidgetIds);
        if (appWidgetIds == null || appWidgetIds.length == 0) return;
        SharedPreferences.Editor ed = prefs(context).edit();
        for (int id : appWidgetIds) {
            ed.remove(KEY_MG_INIT + id)
                    .remove(scopedKey(KEY_MG_THEME, id))
                    .remove(scopedKey(KEY_MG_ALPHA, id))
                    .remove(scopedKey(KEY_MG_FONT, id))
                    .remove(scopedKey(KEY_MG_MONDAY, id))
                    .remove(scopedKey(KEY_MG_LUNAR, id))
                    .remove(scopedKey(KEY_MG_DIM, id))
                    .remove(scopedKey(KEY_MG_TAP, id))
                    .remove(scopedKey(KEY_MG_GEAR, id))
                    .remove(KEY_MG_OFFSET + id)
                    .remove(KEY_MG_OFFSET_ON + id);
        }
        ed.apply();
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent != null ? intent.getAction() : null;
        if (action == null) return;

        switch (action) {
            case ACTION_PREV_MONTH:
            case ACTION_NEXT_MONTH: {
                int wid = parseWidgetId(intent.getData());
                if (wid > 0) {
                    int delta = ACTION_NEXT_MONTH.equals(action) ? 1 : -1;
                    long todayEpoch = LocalDate.now(ZoneId.systemDefault()).toEpochDay();
                    int cur = getMonthOffset(context, wid, todayEpoch);
                    int next = Math.max(-120, Math.min(120, cur + delta));
                    prefs(context).edit()
                            .putInt(KEY_MG_OFFSET + wid, next)
                            .putLong(KEY_MG_OFFSET_ON + wid, todayEpoch)
                            .apply();
                    CalendarWidgetProvider.requestSync(context, CalendarWidgetProvider.SYNC_ON_TOUCH_MS);
                    updateWidget(context, wid);
                }
                break;
            }
            case ACTION_RESET_MONTH: {
                int wid = parseWidgetId(intent.getData());
                if (wid > 0) {
                    long todayEpoch = LocalDate.now(ZoneId.systemDefault()).toEpochDay();
                    prefs(context).edit()
                            .putInt(KEY_MG_OFFSET + wid, 0)
                            .putLong(KEY_MG_OFFSET_ON + wid, todayEpoch)
                            .apply();
                    CalendarWidgetProvider.requestSync(context, CalendarWidgetProvider.SYNC_ON_TOUCH_MS);
                    updateWidget(context, wid);
                }
                break;
            }
            case Intent.ACTION_MY_PACKAGE_REPLACED:
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_PROVIDER_CHANGED:
            case Intent.ACTION_TIME_CHANGED:
            case Intent.ACTION_TIMEZONE_CHANGED:
            case Intent.ACTION_DATE_CHANGED:
            case Intent.ACTION_LOCALE_CHANGED:
                updateAll(context);
                break;
        }
    }

    private static int parseWidgetId(Uri data) {
        if (data == null) return AppWidgetManager.INVALID_APPWIDGET_ID;
        List<String> segs = data.getPathSegments();
        if (segs == null || segs.isEmpty()) return AppWidgetManager.INVALID_APPWIDGET_ID;
        try {
            return Integer.parseInt(segs.get(0));
        } catch (NumberFormatException e) {
            return AppWidgetManager.INVALID_APPWIDGET_ID;
        }
    }

    public static int[] getActiveWidgetIds(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return new int[0];
        ComponentName cn = new ComponentName(context, MonthGridWidgetProvider.class);
        int[] ids = mgr.getAppWidgetIds(cn);
        return ids != null ? ids : new int[0];
    }

    public static boolean isMonthGridWidget(Context context, int profileId) {
        if (profileId == PROFILE_MONTH_DEFAULT) return true;
        if (profileId <= 0) return false;
        for (int id : getActiveWidgetIds(context)) {
            if (id == profileId) return true;
        }
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr != null && mgr.getAppWidgetInfo(profileId) != null
                && mgr.getAppWidgetInfo(profileId).provider != null) {
            return MonthGridWidgetProvider.class.getName()
                    .equals(mgr.getAppWidgetInfo(profileId).provider.getClassName());
        }
        return prefs(context).contains(KEY_MG_INIT + profileId);
    }

    public static void ensureInitialized(Context context, int profileId) {
        if (profileId <= 0) return;
        SharedPreferences sp = prefs(context);
        if (!sp.contains(KEY_MG_INIT + profileId)) {
            sp.edit()
                    .putBoolean(KEY_MG_INIT + profileId, true)
                    .putInt(scopedKey(KEY_MG_THEME, profileId), getThemeMode(context, PROFILE_MONTH_DEFAULT))
                    .putInt(scopedKey(KEY_MG_ALPHA, profileId), getBgAlphaPercent(context, PROFILE_MONTH_DEFAULT))
                    .putInt(scopedKey(KEY_MG_FONT, profileId), getFontScaleMode(context, PROFILE_MONTH_DEFAULT))
                    .putBoolean(scopedKey(KEY_MG_MONDAY, profileId), isStartOnMonday(context, PROFILE_MONTH_DEFAULT))
                    .putBoolean(scopedKey(KEY_MG_LUNAR, profileId), isShowLunar(context, PROFILE_MONTH_DEFAULT))
                    .putInt(scopedKey(KEY_MG_DIM, profileId), getDimMode(context, PROFILE_MONTH_DEFAULT))
                    .putInt(scopedKey(KEY_MG_TAP, profileId), getDayTapAction(context, PROFILE_MONTH_DEFAULT))
                    .putBoolean(scopedKey(KEY_MG_GEAR, profileId), isShowGearButton(context, PROFILE_MONTH_DEFAULT))
                    .apply();
        }
        CalendarWidgetProvider.ensureWidgetInitialized(context, profileId);
    }

    // ================= PER-WIDGET PREFERENCES =================

    private static String scopedKey(String base, int profileId) {
        if (profileId > 0) return base + "_" + profileId;
        return base + "_mg_def";
    }

    public static int getThemeMode(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int v = prefs(context).getInt(scopedKey(KEY_MG_THEME, profileId), THEME_SYSTEM);
        return (v >= THEME_SYSTEM && v <= THEME_MONO_DARK) ? v : THEME_SYSTEM;
    }

    public static void setThemeMode(Context context, int profileId, int mode) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int safe = (mode >= THEME_SYSTEM && mode <= THEME_MONO_DARK) ? mode : THEME_SYSTEM;
        prefs(context).edit().putInt(scopedKey(KEY_MG_THEME, profileId), safe).apply();
    }

    public static int getBgAlphaPercent(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int v = prefs(context).getInt(scopedKey(KEY_MG_ALPHA, profileId), 100);
        return Math.max(0, Math.min(100, v));
    }

    public static void setBgAlphaPercent(Context context, int profileId, int alphaPercent) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int safe = Math.max(0, Math.min(100, alphaPercent));
        prefs(context).edit().putInt(scopedKey(KEY_MG_ALPHA, profileId), safe).apply();
    }

    public static int getFontScaleMode(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int v = prefs(context).getInt(scopedKey(KEY_MG_FONT, profileId), FONT_NORMAL);
        return Math.max(FONT_SMALL, Math.min(FONT_XLARGE, v));
    }

    public static void setFontScaleMode(Context context, int profileId, int scaleMode) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int safe = Math.max(FONT_SMALL, Math.min(FONT_XLARGE, scaleMode));
        prefs(context).edit().putInt(scopedKey(KEY_MG_FONT, profileId), safe).apply();
    }

    public static float resolveFontScaleFactor(int scaleMode) {
        switch (scaleMode) {
            case FONT_SMALL:
                return 0.86f;
            case FONT_LARGE:
                return 1.15f;
            case FONT_XLARGE:
                return 1.30f;
            case FONT_NORMAL:
            default:
                return 1.00f;
        }
    }

    public static boolean isStartOnMonday(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_MG_MONDAY, profileId), false);
    }

    public static void setStartOnMonday(Context context, int profileId, boolean monday) {
        if (profileId > 0) ensureInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_MG_MONDAY, profileId), monday).apply();
    }

    public static boolean isShowLunar(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_MG_LUNAR, profileId), true);
    }

    public static void setShowLunar(Context context, int profileId, boolean show) {
        if (profileId > 0) ensureInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_MG_LUNAR, profileId), show).apply();
    }

    public static int getDimMode(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int v = prefs(context).getInt(scopedKey(KEY_MG_DIM, profileId), DIM_OUTSIDE_MONTH);
        return Math.max(DIM_PAST_DAYS, Math.min(DIM_NONE, v));
    }

    public static void setDimMode(Context context, int profileId, int dimMode) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int safe = Math.max(DIM_PAST_DAYS, Math.min(DIM_NONE, dimMode));
        prefs(context).edit().putInt(scopedKey(KEY_MG_DIM, profileId), safe).apply();
    }

    public static int getDayTapAction(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int v = prefs(context).getInt(scopedKey(KEY_MG_TAP, profileId), TAP_DAY_OVERVIEW);
        return Math.max(TAP_DAY_OVERVIEW, Math.min(TAP_CREATE_EVENT, v));
    }

    public static void setDayTapAction(Context context, int profileId, int tapAction) {
        if (profileId > 0) ensureInitialized(context, profileId);
        int safe = Math.max(TAP_DAY_OVERVIEW, Math.min(TAP_CREATE_EVENT, tapAction));
        prefs(context).edit().putInt(scopedKey(KEY_MG_TAP, profileId), safe).apply();
    }

    public static boolean isShowGearButton(Context context, int profileId) {
        if (profileId > 0) ensureInitialized(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_MG_GEAR, profileId), true);
    }

    public static void setShowGearButton(Context context, int profileId, boolean show) {
        if (profileId > 0) ensureInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_MG_GEAR, profileId), show).apply();
    }

    public static void copyMonthDisplaySettingsToAll(Context context, int sourceProfileId) {
        int theme = getThemeMode(context, sourceProfileId);
        int alpha = getBgAlphaPercent(context, sourceProfileId);
        int font = getFontScaleMode(context, sourceProfileId);
        boolean monday = isStartOnMonday(context, sourceProfileId);
        boolean lunar = isShowLunar(context, sourceProfileId);
        int dim = getDimMode(context, sourceProfileId);
        int tap = getDayTapAction(context, sourceProfileId);
        boolean gear = isShowGearButton(context, sourceProfileId);

        SharedPreferences.Editor ed = prefs(context).edit();
        int[] targets = getActiveWidgetIds(context);
        ed.putInt(scopedKey(KEY_MG_THEME, PROFILE_MONTH_DEFAULT), theme)
                .putInt(scopedKey(KEY_MG_ALPHA, PROFILE_MONTH_DEFAULT), alpha)
                .putInt(scopedKey(KEY_MG_FONT, PROFILE_MONTH_DEFAULT), font)
                .putBoolean(scopedKey(KEY_MG_MONDAY, PROFILE_MONTH_DEFAULT), monday)
                .putBoolean(scopedKey(KEY_MG_LUNAR, PROFILE_MONTH_DEFAULT), lunar)
                .putInt(scopedKey(KEY_MG_DIM, PROFILE_MONTH_DEFAULT), dim)
                .putInt(scopedKey(KEY_MG_TAP, PROFILE_MONTH_DEFAULT), tap)
                .putBoolean(scopedKey(KEY_MG_GEAR, PROFILE_MONTH_DEFAULT), gear);

        for (int id : targets) {
            ed.putBoolean(KEY_MG_INIT + id, true)
                    .putInt(scopedKey(KEY_MG_THEME, id), theme)
                    .putInt(scopedKey(KEY_MG_ALPHA, id), alpha)
                    .putInt(scopedKey(KEY_MG_FONT, id), font)
                    .putBoolean(scopedKey(KEY_MG_MONDAY, id), monday)
                    .putBoolean(scopedKey(KEY_MG_LUNAR, id), lunar)
                    .putInt(scopedKey(KEY_MG_DIM, id), dim)
                    .putInt(scopedKey(KEY_MG_TAP, id), tap)
                    .putBoolean(scopedKey(KEY_MG_GEAR, id), gear);
        }
        ed.apply();
    }

    private static int getMonthOffset(Context context, int appWidgetId, long todayEpoch) {
        SharedPreferences sp = prefs(context);
        long savedDay = sp.getLong(KEY_MG_OFFSET_ON + appWidgetId, -1L);
        if (savedDay != todayEpoch) {
            return 0;
        }
        return sp.getInt(KEY_MG_OFFSET + appWidgetId, 0);
    }

    // ================= UPDATE & RENDERING ENGINE =================

    public static void updateWidget(Context context, int appWidgetId) {
        if (appWidgetId <= 0) {
            updateAll(context);
            return;
        }
        ensureInitialized(context, appWidgetId);
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return;
        try {
            RemoteViews views = buildViews(context, mgr, appWidgetId);
            mgr.updateAppWidget(appWidgetId, views);
        } catch (RuntimeException ignored) {
        }
    }

    public static void updateAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return;
        int[] ids = getActiveWidgetIds(context);
        if (ids.length == 0) return;
        for (int id : ids) {
            ensureInitialized(context, id);
            try {
                mgr.updateAppWidget(id, buildViews(context, mgr, id));
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static boolean resolveIsDark(Context context, int themeMode) {
        if (themeMode == THEME_LIGHT || themeMode == THEME_MONO_LIGHT) return false;
        if (themeMode == THEME_DARK || themeMode == THEME_MONO_DARK) return true;
        int nightFlags = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightFlags == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean resolveIsMonochrome(Context context, int themeMode) {
        if (themeMode == THEME_MONO_LIGHT || themeMode == THEME_MONO_DARK) return true;
        return AppPrefs.isMonochromeMode(context);
    }

    private static RemoteViews buildViews(Context context, AppWidgetManager mgr, int appWidgetId) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        int monthOffset = getMonthOffset(context, appWidgetId, today.toEpochDay());
        YearMonth ym = YearMonth.from(today).plusMonths(monthOffset);

        int themeMode = getThemeMode(context, appWidgetId);
        boolean isDark = resolveIsDark(context, themeMode);
        boolean isMono = resolveIsMonochrome(context, themeMode);
        int alphaPct = getBgAlphaPercent(context, appWidgetId);
        int fontMode = getFontScaleMode(context, appWidgetId);
        float fontScale = resolveFontScaleFactor(fontMode);
        boolean startMonday = isStartOnMonday(context, appWidgetId);
        boolean showLunar = isShowLunar(context, appWidgetId);
        int dimMode = getDimMode(context, appWidgetId);
        int tapAction = getDayTapAction(context, appWidgetId);
        boolean showGear = isShowGearButton(context, appWidgetId);
        boolean includeAllDay = CalendarWidgetProvider.showAllDay(context, appWidgetId);
        Set<String> hidden = CalendarWidgetProvider.hiddenCalendars(context, appWidgetId);

        // Determine widget dimensions in dp from AppWidgetOptions (supports 2x2 up to 10x10+)
        Bundle opts = mgr.getAppWidgetOptions(appWidgetId);
        boolean landscape = context.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int widthDp = 340;
        int heightDp = 400;
        if (opts != null) {
            int minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            int maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0);
            int minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            int maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            int candW = landscape ? (maxW > 0 ? maxW : minW) : (minW > 0 ? minW : maxW);
            int candH = landscape ? (minH > 0 ? minH : maxH) : (maxH > 0 ? maxH : minH);
            if (candW > 0) widthDp = candW;
            if (candH > 0) heightDp = candH;
        }
        widthDp = Math.max(120, Math.min(2400, widthDp));
        heightDp = Math.max(120, Math.min(2800, heightDp));

        boolean compactHeader = heightDp < 210 || widthDp < 210;
        int headerDp = compactHeader ? 42 : 54;
        int gridHeightDp = Math.max(76, heightDp - headerDp);
        int weekdayDp = compactHeader
                ? 18
                : Math.round(Math.max(19f, Math.min(30f, 24f * Math.min(1.15f, fontScale))));

        // Compute Month Grid start date & dynamic 5-row vs 6-row layout (matching Screenshot_20261129-085525.png)
        DayOfWeek firstDow = startMonday ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY;
        LocalDate gridStart = ym.atDay(1).with(TemporalAdjusters.previousOrSame(firstDow));
        int rowCount = ym.atEndOfMonth().isBefore(gridStart.plusDays(35)) ? 5 : 6;
        LocalDate gridEnd = gridStart.plusDays(rowCount * 7L - 1L);

        // Load & filter events for this widget's independent calendar checklist
        List<CalendarEvent> rawEvents = CalendarDataRepository.loadEventsInRange(
                context, gridStart, gridEnd, hidden);
        List<CalendarEvent> filteredEvents;
        if (includeAllDay) {
            filteredEvents = rawEvents;
        } else {
            filteredEvents = new ArrayList<>(rawEvents.size());
            for (CalendarEvent ce : rawEvents) {
                if (!ce.allDay) filteredEvents.add(ce);
            }
        }
        Map<Long, List<CalendarEvent>> byDay = CalendarDataRepository.groupEventsByEpochDay(
                filteredEvents, gridStart.toEpochDay(), gridEnd.toEpochDay());

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_month_grid);

        // 1. Card Background Theme & Opacity
        int cardBgColor = isMono
                ? (isDark ? 0xFF0A0A0A : 0xFFFFFFFF)
                : (isDark ? 0xFF181C24 : 0xFFFFFFFF);
        int alpha255 = Math.round(alphaPct * 2.55f);
        int cardArgb = Color.argb(
                alpha255,
                Color.red(cardBgColor),
                Color.green(cardBgColor),
                Color.blue(cardBgColor));
        views.setInt(R.id.mg_card_bg, "setBackgroundColor", cardArgb);

        // 2. Sync Header & Weekday Spacer Exact Heights
        views.setViewLayoutHeight(R.id.mg_header_bar, headerDp, TypedValue.COMPLEX_UNIT_DIP);
        views.setViewLayoutHeight(R.id.mg_weekday_spacer, weekdayDp, TypedValue.COMPLEX_UNIT_DIP);

        int titleColor = isMono
                ? (isDark ? 0xFFFFFFFF : 0xFF000000)
                : (isDark ? 0xFFF3F4F6 : 0xFF111827);
        int subColor = isMono
                ? (isDark ? 0xFFA3A3A3 : 0xFF404040)
                : (isDark ? 0xFF9CA3AF : 0xFF1F2937);
        int gearColor = isMono
                ? (isDark ? 0xFFA3A3A3 : 0xFF666666)
                : (isDark ? 0xFF9CA3AF : 0xFF6B7280);
        int addBgColor = isMono
                ? (isDark ? 0xFFFFFFFF : 0xFF000000)
                : (isDark ? 0xFFE5E7EB : 0xFF0F0F12);
        int addIconColor = isMono
                ? (isDark ? 0xFF000000 : 0xFFFFFFFF)
                : (isDark ? 0xFF111827 : 0xFFFFFFFF);

        String mTitle = (ym.getYear() == today.getYear())
                ? (ym.getMonthValue() + "月")
                : (ym.getYear() + "年" + ym.getMonthValue() + "月");
        views.setTextViewText(R.id.mg_month_title, mTitle);
        views.setTextColor(R.id.mg_month_title, titleColor);
        views.setTextViewTextSize(R.id.mg_month_title, TypedValue.COMPLEX_UNIT_SP, compactHeader ? 16f : 19.5f);

        if (showLunar) {
            String lunarRange = LunarCalendarHelper.getRangeHeaderSubtitle(ym.atDay(1), ym.atEndOfMonth());
            if (monthOffset != 0) {
                lunarRange += " · 點此回本月";
            }
            views.setViewVisibility(R.id.mg_lunar_subtitle, View.VISIBLE);
            views.setTextViewText(R.id.mg_lunar_subtitle, lunarRange);
            views.setTextColor(R.id.mg_lunar_subtitle, subColor);
            views.setTextViewTextSize(R.id.mg_lunar_subtitle, TypedValue.COMPLEX_UNIT_SP, compactHeader ? 10f : 11.5f);
        } else if (monthOffset != 0) {
            views.setViewVisibility(R.id.mg_lunar_subtitle, View.VISIBLE);
            views.setTextViewText(R.id.mg_lunar_subtitle, "點此回到本月");
            views.setTextColor(R.id.mg_lunar_subtitle, subColor);
        } else {
            views.setViewVisibility(R.id.mg_lunar_subtitle, View.GONE);
        }

        views.setViewVisibility(R.id.mg_btn_settings, showGear ? View.VISIBLE : View.GONE);
        views.setInt(R.id.mg_btn_settings, "setColorFilter", gearColor);
        views.setInt(R.id.mg_btn_prev, "setColorFilter", titleColor);
        views.setInt(R.id.mg_btn_next, "setColorFilter", titleColor);
        views.setInt(R.id.mg_btn_add_bg, "setColorFilter", addBgColor);
        views.setInt(R.id.mg_btn_add_icon, "setColorFilter", addIconColor);

        // 3. Wire Header Click PendingIntents (unique Uri per appWidgetId so multiple widgets never collide!)
        int reqBase = 100_000 + appWidgetId * 64;

        if (monthOffset != 0) {
            Intent resetIntent = new Intent(context, MonthGridWidgetProvider.class)
                    .setAction(ACTION_RESET_MONTH)
                    .setData(Uri.parse("calwidget://mg_reset/" + appWidgetId));
            views.setOnClickPendingIntent(R.id.mg_title_box, broadcastPi(context, reqBase + 1, resetIntent));
        } else {
            Intent openMonthApp = new Intent(context, MainActivity.class)
                    .setData(Uri.parse("calwidget://mg_open_month/" + appWidgetId + "/" + today.toEpochDay()))
                    .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, today.toEpochDay())
                    .putExtra(MainActivity.EXTRA_FORCE_VIEW_MODE, AppPrefs.VIEW_MONTH);
            views.setOnClickPendingIntent(R.id.mg_title_box, activityPi(context, reqBase + 1, openMonthApp));
        }

        Intent cfgIntent = new Intent(context, WidgetConfigActivity.class)
                .setData(Uri.parse("calwidget://mg_cfg/" + appWidgetId))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        views.setOnClickPendingIntent(R.id.mg_btn_settings, activityPi(context, reqBase + 2, cfgIntent));

        Intent prevIntent = new Intent(context, MonthGridWidgetProvider.class)
                .setAction(ACTION_PREV_MONTH)
                .setData(Uri.parse("calwidget://mg_prev/" + appWidgetId));
        views.setOnClickPendingIntent(R.id.mg_btn_prev, broadcastPi(context, reqBase + 3, prevIntent));

        Intent nextIntent = new Intent(context, MonthGridWidgetProvider.class)
                .setAction(ACTION_NEXT_MONTH)
                .setData(Uri.parse("calwidget://mg_next/" + appWidgetId));
        views.setOnClickPendingIntent(R.id.mg_btn_next, broadcastPi(context, reqBase + 4, nextIntent));

        LocalDate defaultCreateDay = (monthOffset == 0) ? today : ym.atDay(1);
        Intent addIntent = new Intent(context, MainActivity.class)
                .setData(Uri.parse("calwidget://mg_add/" + appWidgetId + "/" + defaultCreateDay.toEpochDay()))
                .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, defaultCreateDay.toEpochDay())
                .putExtra(MainActivity.EXTRA_OPEN_CREATE_EVENT, true);
        views.setOnClickPendingIntent(R.id.mg_btn_add, activityPi(context, reqBase + 5, addIntent));

        // 4. Configure 5 vs 6 Interactive Day Hit Rows & Individual Cell PendingIntents
        views.setViewVisibility(R.id.mg_row_5, rowCount == 6 ? View.VISIBLE : View.GONE);
        int activeCells = rowCount * 7;
        for (int i = 0; i < activeCells; i++) {
            LocalDate cellDate = gridStart.plusDays(i);
            long epoch = cellDate.toEpochDay();
            Intent cellIntent = new Intent(context, MainActivity.class)
                    .setData(Uri.parse("calwidget://mg_day/" + appWidgetId + "/" + epoch + "/" + tapAction))
                    .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, epoch)
                    .putExtra(MainActivity.EXTRA_SOURCE_WIDGET_ID, appWidgetId);
            if (tapAction == TAP_CREATE_EVENT) {
                cellIntent.putExtra(MainActivity.EXTRA_OPEN_CREATE_EVENT, true);
            } else if (tapAction == TAP_APP_MONTH) {
                cellIntent.putExtra(MainActivity.EXTRA_FORCE_VIEW_MODE, AppPrefs.VIEW_MONTH);
            } else {
                cellIntent.putExtra(MainActivity.EXTRA_OPEN_DAY_OVERVIEW, true);
            }
            views.setOnClickPendingIntent(CELL_IDS[i], activityPi(context, reqBase + 10 + i, cellIntent));
        }

        // 5. Render Crisp High-DPI Month Grid Bitmap
        Bitmap bmp = renderGridBitmap(
                context,
                widthDp,
                gridHeightDp,
                weekdayDp,
                ym,
                today,
                gridStart,
                rowCount,
                startMonday,
                showLunar,
                isDark,
                isMono,
                alphaPct,
                fontScale,
                dimMode,
                byDay);
        views.setImageViewBitmap(R.id.mg_grid_image, bmp);

        return views;
    }

    private static Bitmap renderGridBitmap(
            Context context,
            int widthDp,
            int gridHeightDp,
            int weekdayDp,
            YearMonth ym,
            LocalDate today,
            LocalDate gridStart,
            int rowCount,
            boolean startMonday,
            boolean showLunar,
            boolean isDark,
            boolean isMono,
            int alphaPct,
            float fontScale,
            int dimMode,
            Map<Long, List<CalendarEvent>> eventsByDay) {

        float rawDensity = context.getResources().getDisplayMetrics().density;
        int wPx = Math.max(180, Math.round(widthDp * rawDensity));
        int hPx = Math.max(140, Math.round(gridHeightDp * rawDensity));
        float d = rawDensity;

        long totalPixels = (long) wPx * (long) hPx;
        if (totalPixels > MAX_BITMAP_PIXELS) {
            float scale = (float) Math.sqrt((double) MAX_BITMAP_PIXELS / (double) totalPixels);
            wPx = Math.max(180, Math.round(wPx * scale));
            hPx = Math.max(140, Math.round(hPx * scale));
            d = rawDensity * scale;
        }

        Bitmap bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);

        AppTheme.Palette refPalette = AppTheme.of(isDark, isMono);

        int gridLineColor = isMono
                ? (isDark ? 0xFF262626 : 0xFFE2E2E2)
                : (isDark ? 0xFF2A3140 : 0xFFE6E8EC);
        int textPrimary = isMono
                ? (isDark ? 0xFFFFFFFF : 0xFF000000)
                : (isDark ? 0xFFF3F4F6 : 0xFF111827);
        int textOutside = isMono
                ? (isDark ? 0xFF787878 : 0xFF6E6E6E)
                : (isDark ? 0xFF7B8393 : 0xFF6B7280);
        int textPastDim = isMono
                ? (isDark ? 0xFF5E5E5E : 0xFF999999)
                : (isDark ? 0xFF666E7D : 0xFF9AA0A6);
        int todayBadgeBg = isMono
                ? (isDark ? 0xFFFFFFFF : 0xFF000000)
                : (isDark ? 0xFFA8C7FA : 0xFF111111);
        int todayBadgeFg = isMono
                ? (isDark ? 0xFF000000 : 0xFFFFFFFF)
                : (isDark ? 0xFF062E6F : 0xFFFFFFFF);
        int overflowDotColor = isMono
                ? (isDark ? 0xFFA3A3A3 : 0xFF555555)
                : (isDark ? 0xFF9CA3AF : 0xFF5F6368);

        float weekdayPx = weekdayDp * d;
        float colW = wPx / 7f;
        float rowH = Math.max(1f, (hPx - weekdayPx) / (float) rowCount);

        Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setColor(gridLineColor);
        linePaint.setStrokeWidth(Math.max(1f, 0.85f * d));

        Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);

        TextPaint weekdayPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        weekdayPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        weekdayPaint.setTextAlign(Paint.Align.CENTER);
        weekdayPaint.setColor(textPrimary);
        float maxWkText = Math.min(weekdayPx * 0.68f, colW * 0.45f);
        weekdayPaint.setTextSize(Math.min(maxWkText, 14.5f * d * Math.min(1.15f, fontScale)));

        // Draw Weekday Labels ("日  一  二  三  四  五  六")
        String[] weekdays = startMonday ? WEEKDAYS_MON : WEEKDAYS_SUN;
        Paint.FontMetrics wkFm = weekdayPaint.getFontMetrics();
        float wkBaseline = (weekdayPx - wkFm.bottom - wkFm.top) * 0.5f;
        for (int c = 0; c < 7; c++) {
            canvas.drawText(weekdays[c], c * colW + colW * 0.5f, wkBaseline, weekdayPaint);
        }

        // Draw Vertical Hairlines (starting from top of weekday bar down to bottom, matching Screenshot_20261129-085525.png)
        for (int c = 1; c < 7; c++) {
            float x = Math.round(c * colW) + 0.5f;
            canvas.drawLine(x, 0f, x, hPx, linePaint);
        }

        // Draw Horizontal Hairlines (below weekday bar & between each week row)
        canvas.drawLine(0f, Math.round(weekdayPx) + 0.5f, wPx, Math.round(weekdayPx) + 0.5f, linePaint);
        for (int r = 1; r < rowCount; r++) {
            float y = Math.round(weekdayPx + r * rowH) + 0.5f;
            canvas.drawLine(0f, y, wPx, y, linePaint);
        }

        // Scale header & pill metrics cleanly for both small (2x2) and giant (10x10) widget sizes
        float cellScale = Math.min(1.25f, Math.max(0.72f, fontScale));
        if (rowH < 44f * d) {
            cellScale = Math.min(cellScale, Math.max(0.62f, rowH / (52f * d)));
        }

        TextPaint dayPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        dayPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        dayPaint.setTextSize(10.6f * d * cellScale);

        TextPaint todayNumPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        todayNumPaint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        todayNumPaint.setTextAlign(Paint.Align.CENTER);
        todayNumPaint.setTextSize(10.6f * d * cellScale);

        TextPaint pillTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        pillTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pillTextPaint.setTextSize(10.3f * d * cellScale);

        float dayHeaderH = Math.min(rowH * 0.44f, 21.0f * d * cellScale);
        float pillH = 15.6f * d * cellScale;
        float pillGap = 2.1f * d * Math.min(1.1f, cellScale);
        float pillRadius = 3.6f * d;

        boolean canFitLunar = showLunar && colW >= 37f * d;
        boolean compactLunarNoSpace = colW < 47f * d;

        RectF rect = new RectF();

        for (int r = 0; r < rowCount; r++) {
            float top = weekdayPx + r * rowH;
            float bottom = top + rowH;

            for (int c = 0; c < 7; c++) {
                LocalDate date = gridStart.plusDays(r * 7L + c);
                long epochDay = date.toEpochDay();
                boolean inMonth = date.getYear() == ym.getYear()
                        && date.getMonthValue() == ym.getMonthValue();
                boolean isToday = date.equals(today);
                boolean isPast = date.isBefore(today);

                float left = c * colW;
                float right = left + colW;
                float centerX = (left + right) * 0.5f;

                boolean desaturateCell = (dimMode == DIM_PAST_DAYS && isPast);
                if (desaturateCell && alphaPct > 15) {
                    int washAlpha = Math.round((isDark ? 38 : 13) * (alphaPct / 100f));
                    fillPaint.setColor(Color.argb(washAlpha, 0, 0, 0));
                    canvas.drawRect(left + 0.5f, top + 0.5f, right - 0.5f, bottom - 0.5f, fillPaint);
                }

                // 1. Day Header ("1 (廿三)", or Today "[29] (廿一)" matching Screenshot_20261129-085525.png!)
                String dayNum = String.valueOf(date.getDayOfMonth());
                String lunarSuffix = "";
                if (canFitLunar) {
                    lunarSuffix = (compactLunarNoSpace ? "(" : " (")
                            + LunarCalendarHelper.getDayShort(date) + ")";
                }

                Paint.FontMetrics dfm = dayPaint.getFontMetrics();
                float headerCenterY = top + dayHeaderH * 0.52f;
                float dayBaseline = headerCenterY - (dfm.top + dfm.bottom) * 0.5f;

                if (isToday) {
                    float numW = todayNumPaint.measureText(dayNum);
                    float badgeH = Math.min(dayHeaderH - 2f * d, 16.8f * d * cellScale);
                    float badgeW = Math.max(badgeH, numW + 7.2f * d * cellScale);
                    float lunarW = lunarSuffix.isEmpty() ? 0f : dayPaint.measureText(lunarSuffix);
                    float gapAfterBadge = lunarSuffix.isEmpty() ? 0f : 1.4f * d;
                    float totalW = badgeW + gapAfterBadge + lunarW;

                    if (totalW > colW - 2f * d && !lunarSuffix.isEmpty()) {
                        lunarSuffix = "";
                        totalW = badgeW;
                    }

                    float startX = centerX - totalW * 0.5f;
                    rect.set(startX, headerCenterY - badgeH * 0.5f,
                            startX + badgeW, headerCenterY + badgeH * 0.5f);
                    fillPaint.setColor(todayBadgeBg);
                    canvas.drawRoundRect(rect, badgeH * 0.5f, badgeH * 0.5f, fillPaint);

                    Paint.FontMetrics tfm = todayNumPaint.getFontMetrics();
                    float tBase = headerCenterY - (tfm.top + tfm.bottom) * 0.5f;
                    todayNumPaint.setColor(todayBadgeFg);
                    canvas.drawText(dayNum, startX + badgeW * 0.5f, tBase, todayNumPaint);

                    if (!lunarSuffix.isEmpty()) {
                        dayPaint.setTextAlign(Paint.Align.LEFT);
                        dayPaint.setColor(textPrimary);
                        canvas.drawText(lunarSuffix, startX + badgeW + gapAfterBadge, dayBaseline, dayPaint);
                    }
                } else {
                    String combined = dayNum + lunarSuffix;
                    if (dayPaint.measureText(combined) > colW - 2f * d) {
                        combined = dayNum;
                    }
                    dayPaint.setTextAlign(Paint.Align.CENTER);
                    if (dimMode == DIM_PAST_DAYS) {
                        dayPaint.setColor(isPast ? textPastDim : textPrimary);
                    } else if (dimMode == DIM_OUTSIDE_MONTH) {
                        dayPaint.setColor(inMonth ? textPrimary : textOutside);
                    } else {
                        dayPaint.setColor(textPrimary);
                    }
                    canvas.drawText(combined, centerX, dayBaseline, dayPaint);
                }

                // 2. Stacked Colored Event Pills + Smart ••• Overflow Indicator
                List<CalendarEvent> dayEvents = eventsByDay.get(epochDay);
                if (dayEvents == null || dayEvents.isEmpty()) continue;

                float pillsTop = top + dayHeaderH;
                float availH = (bottom - 2.0f * d) - pillsTop;
                if (availH < pillH * 0.75f) continue;

                int fullSlots = Math.max(1, (int) ((availH + pillGap) / (pillH + pillGap)));
                boolean hasOverflow = dayEvents.size() > fullSlots;
                int renderCount;
                if (!hasOverflow) {
                    renderCount = dayEvents.size();
                } else {
                    float usedByFull = fullSlots * pillH + Math.max(0, fullSlots - 1) * pillGap;
                    float dotsReserve = 7.4f * d * Math.min(1.1f, cellScale);
                    renderCount = (availH - usedByFull >= dotsReserve)
                            ? fullSlots
                            : Math.max(0, fullSlots - 1);
                }

                float yCursor = pillsTop;
                Paint.FontMetrics pfm = pillTextPaint.getFontMetrics();

                for (int i = 0; i < renderCount; i++) {
                    CalendarEvent ev = dayEvents.get(i);
                    boolean contLeft = c > 0 && ev.startEpochDay < epochDay;
                    boolean contRight = c < 6 && ev.endEpochDay > epochDay;

                    float pLeft = contLeft ? (left + 0.6f * d) : (left + 1.8f * d);
                    float pRight = contRight ? (right - 0.6f * d) : (right - 1.8f * d);
                    float actualH = Math.min(pillH, bottom - 1.5f * d - yCursor);
                    rect.set(pLeft, yCursor, pRight, yCursor + actualH);

                    int pillBg = desaturateCell
                            ? AppTheme.pastPillColor(ev.color, refPalette)
                            : AppTheme.displayEventColor(ev.color, refPalette);
                    fillPaint.setColor(pillBg);
                    canvas.drawRoundRect(rect, pillRadius, pillRadius, fillPaint);

                    if (pRight - pLeft > 8f * d && !TextUtils.isEmpty(ev.title)) {
                        int pillFg = desaturateCell
                                ? AppTheme.pastTextColorOnPill(ev.color, refPalette)
                                : AppTheme.textColorOnPill(pillBg);
                        pillTextPaint.setColor(pillFg);
                        float pBase = yCursor + (actualH - pfm.bottom - pfm.top) * 0.5f;

                        canvas.save();
                        canvas.clipRect(pLeft + 2.2f * d, yCursor, pRight - 1.6f * d, yCursor + actualH);
                        canvas.drawText(ev.title, pLeft + 2.5f * d, pBase, pillTextPaint);
                        canvas.restore();
                    }

                    yCursor += pillH + pillGap;
                }

                // Draw 3 crisp geometric dots "•••" at bottom-left when there are more events
                if (hasOverflow) {
                    float dotR = 1.55f * d * Math.min(1.1f, cellScale);
                    float dotY = Math.min(bottom - 4.0f * d, yCursor + 4.4f * d);
                    float dotStartX = left + 5.2f * d;
                    float dotSpacing = 4.8f * d * Math.min(1.1f, cellScale);
                    fillPaint.setColor(desaturateCell ? textPastDim : overflowDotColor);
                    for (int k = 0; k < 3; k++) {
                        canvas.drawCircle(dotStartX + k * dotSpacing, dotY, dotR, fillPaint);
                    }
                }
            }
        }

        return bmp;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static PendingIntent broadcastPi(Context context, int requestCode, Intent intent) {
        return PendingIntent.getBroadcast(
                context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent activityPi(Context context, int requestCode, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(
                context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
