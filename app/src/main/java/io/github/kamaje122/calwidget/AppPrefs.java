package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Stores preferences for the KM Calendar main app (independent from per-widget settings).
 */
public final class AppPrefs {

    private static final String PREFS_NAME = "km_calendar_app";

    public static final int VIEW_SCHEDULE = 0; // 時間表
    public static final int VIEW_DAY_1 = 1;    // 天
    public static final int VIEW_DAY_3 = 2;    // 3 天
    public static final int VIEW_WEEK = 3;     // 週
    public static final int VIEW_MONTH = 4;    // 月

    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    /** Notification source scope modes. */
    public static final int NOTIF_MODE_ALL = 0;         // Google／系統行事曆 ＋ Notion
    public static final int NOTIF_MODE_NOTION_ONLY = 1; // 僅通知 Notion 行程
    public static final int NOTIF_MODE_OFF = 2;         // 關閉通知

    /** Places other than the five views that can show the Notion status icon. */
    static final int STATUS_ICON_IN_SEARCH = 5;
    static final int STATUS_ICON_IN_EDITOR = 6;

    private static final String PREFIX_STATUS_ICON = "statusIcon_";
    private static final String KEY_VIEW_MODE = "viewMode";
    private static final String KEY_THEME_MODE = "themeMode";
    private static final String KEY_START_MONDAY = "startMonday";
    private static final String KEY_MONTH_DIM = "monthDim";
    private static final String KEY_APP_HIDDEN_CALS = "appHiddenCalendars";
    private static final String KEY_HOUR_HEIGHT_DP = "hourHeightDp_v2";
    private static final String KEY_DAY_HOUR_HEIGHT_DP = "dayHourHeightDp";
    private static final String KEY_DAY_TOP_MINUTE = "dayTopMinute";
    private static final String KEY_MULTI_TOP_MINUTE = "multiDayTopMinute";

    private static final String KEY_NOTIF_MODE = "notifMode";
    private static final String KEY_NOTION_DEFAULT_REMINDER_MIN = "notionDefaultReminderMin";
    private static final String KEY_SNOOZE_MINUTES = "snoozeMinutes";
    private static final String KEY_ASKED_POST_NOTIF = "askedPostNotif";
    private static final String PREFIX_NOTION_REMINDERS = "notionRem_";
    private static final String KEY_EVENT_DRAG_HOLD_MS = "eventDragHoldMs";

    /** Default hold duration (ms) before an event enters drag-to-reschedule mode (0 = disabled). */
    public static final int DEFAULT_EVENT_DRAG_HOLD_MS = 500;

    private AppPrefs() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Whether the Notion status icon is shown in a VIEW_* view or a STATUS_ICON_IN_* place. */
    static boolean isStatusIconShown(Context context, int place) {
        return sp(context).getBoolean(PREFIX_STATUS_ICON + place, true);
    }

    static void setStatusIconShown(Context context, int place, boolean shown) {
        sp(context).edit().putBoolean(PREFIX_STATUS_ICON + place, shown).apply();
    }

    public static int getViewMode(Context context) {
        int m = sp(context).getInt(KEY_VIEW_MODE, VIEW_MONTH);
        return (m < VIEW_SCHEDULE || m > VIEW_MONTH) ? VIEW_MONTH : m;
    }

    public static void setViewMode(Context context, int mode) {
        sp(context).edit().putInt(KEY_VIEW_MODE, mode).apply();
    }

    public static int getThemeMode(Context context) {
        int t = sp(context).getInt(KEY_THEME_MODE, THEME_SYSTEM);
        return (t < THEME_SYSTEM || t > THEME_DARK) ? THEME_SYSTEM : t;
    }

    public static void setThemeMode(Context context, int themeMode) {
        sp(context).edit().putInt(KEY_THEME_MODE, themeMode).apply();
    }

    public static boolean isStartWeekOnMonday(Context context) {
        // Default false (Sunday first, matching Google Calendar screenshots)
        return sp(context).getBoolean(KEY_START_MONDAY, false);
    }

    /**
     * Which days are faded in the month view of the app, one of {@code MonthGridWidgetProvider.DIM_…}.
     * It starts out like the month widget on the home screen and is on its own from then on.
     */
    static int getMonthDimMode(Context context) {
        if (!sp(context).contains(KEY_MONTH_DIM)) {
            int[] widgets = MonthGridWidgetProvider.getActiveWidgetIds(context);
            setMonthDimMode(context, widgets.length > 0 ? MonthGridWidgetProvider.getDimMode(context, widgets[0])
                    : MonthGridWidgetProvider.DIM_PAST_DAYS);
        }
        return sp(context).getInt(KEY_MONTH_DIM, MonthGridWidgetProvider.DIM_PAST_DAYS);
    }

    static void setMonthDimMode(Context context, int mode) {
        sp(context).edit().putInt(KEY_MONTH_DIM, mode).apply();
    }

    public static void setStartWeekOnMonday(Context context, boolean startMonday) {
        sp(context).edit().putBoolean(KEY_START_MONDAY, startMonday).apply();
    }

    public static DayOfWeek getFirstDayOfWeek(Context context) {
        return isStartWeekOnMonday(context) ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY;
    }

    public static Set<String> getAppHiddenCalendars(Context context) {
        return new HashSet<>(sp(context).getStringSet(KEY_APP_HIDDEN_CALS, Collections.emptySet()));
    }

    public static void setAppCalendarHidden(Context context, String key, boolean hidden) {
        Set<String> set = getAppHiddenCalendars(context);
        if (hidden) {
            set.add(key);
        } else {
            set.remove(key);
        }
        sp(context).edit().putStringSet(KEY_APP_HIDDEN_CALS, set).apply();
    }

    public static void setAppCalendarKeysHidden(
            Context context, java.util.Collection<String> keys, boolean hidden) {
        if (keys == null || keys.isEmpty()) return;
        Set<String> set = getAppHiddenCalendars(context);
        if (hidden) {
            set.addAll(keys);
        } else {
            set.removeAll(keys);
        }
        sp(context).edit().putStringSet(KEY_APP_HIDDEN_CALS, set).apply();
    }

    /**
     * Timeline zoom: <= 0f when in full 00:00–24:00 fit mode (default), or explicit zoomed dp (..140f).
     * The single-day view (full screen and pop-up) is remembered separately from the 3-day / week view.
     */
    public static float getHourHeightDp(Context context, boolean singleDay) {
        float shared = sp(context).getFloat(KEY_HOUR_HEIGHT_DP, -1f);
        float v = singleDay ? sp(context).getFloat(KEY_DAY_HOUR_HEIGHT_DP, shared) : shared;
        if (v <= 0f) return -1f;
        return Math.min(140f, v);
    }

    /** Minute of the day last shown at the top of the timeline. */
    public static float getTimelineTopMinute(Context context, boolean singleDay) {
        float v = sp(context).getFloat(singleDay ? KEY_DAY_TOP_MINUTE : KEY_MULTI_TOP_MINUTE, 0f);
        return Math.max(0f, Math.min(1440f, v));
    }

    public static void setTimelineViewport(
            Context context, boolean singleDay, float hourHeightDp, float topMinute) {
        sp(context).edit()
                .putFloat(singleDay ? KEY_DAY_HOUR_HEIGHT_DP : KEY_HOUR_HEIGHT_DP,
                        hourHeightDp <= 0f ? -1f : Math.min(140f, hourHeightDp))
                .putFloat(singleDay ? KEY_DAY_TOP_MINUTE : KEY_MULTI_TOP_MINUTE, topMinute)
                .apply();
    }

    // ===================== Event Notification Preferences =====================

    public static int getNotifMode(Context context) {
        int m = sp(context).getInt(KEY_NOTIF_MODE, NOTIF_MODE_ALL);
        return (m < NOTIF_MODE_ALL || m > NOTIF_MODE_OFF) ? NOTIF_MODE_ALL : m;
    }

    public static void setNotifMode(Context context, int mode) {
        sp(context).edit().putInt(KEY_NOTIF_MODE, mode).apply();
    }

    /** Default reminder offset for timed Notion events in minutes (default 10; -1 = disabled). */
    public static int getNotionDefaultReminderMinutes(Context context) {
        return sp(context).getInt(KEY_NOTION_DEFAULT_REMINDER_MIN, 10);
    }

    public static void setNotionDefaultReminderMinutes(Context context, int minutes) {
        sp(context).edit().putInt(KEY_NOTION_DEFAULT_REMINDER_MIN, minutes).apply();
    }

    static boolean wasAlarmPermissionAsked(Context context) {
        return sp(context).getBoolean("alarmPermissionAsked", false);
    }

    static void setAlarmPermissionAsked(Context context) {
        sp(context).edit().putBoolean("alarmPermissionAsked", true).apply();
    }

    /** Snooze duration in minutes when tapping 「延後」 on a notification (default 10). */
    public static int getSnoozeMinutes(Context context) {
        int m = sp(context).getInt(KEY_SNOOZE_MINUTES, 10);
        return Math.max(1, Math.min(1440, m));
    }

    public static void setSnoozeMinutes(Context context, int minutes) {
        sp(context).edit().putInt(KEY_SNOOZE_MINUTES, Math.max(1, Math.min(1440, minutes))).apply();
    }

    public static boolean hasAskedPostNotifications(Context context) {
        return sp(context).getBoolean(KEY_ASKED_POST_NOTIF, false);
    }

    public static void setAskedPostNotifications(Context context, boolean asked) {
        sp(context).edit().putBoolean(KEY_ASKED_POST_NOTIF, asked).apply();
    }

    private static String normNotionId(String pageId) {
        return pageId == null ? "" : pageId.replace("-", "").trim().toLowerCase(Locale.ROOT);
    }

    public static boolean hasCustomNotionReminders(Context context, String notionPageId) {
        String id = normNotionId(notionPageId);
        return !id.isEmpty() && sp(context).contains(PREFIX_NOTION_REMINDERS + id);
    }

    public static List<Integer> getCustomNotionReminders(Context context, String notionPageId) {
        String id = normNotionId(notionPageId);
        if (id.isEmpty()) return Collections.emptyList();
        String raw = sp(context).getString(PREFIX_NOTION_REMINDERS + id, null);
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<Integer> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            try {
                int m = Integer.parseInt(part.trim());
                if (m >= 0 && !out.contains(m)) out.add(m);
            } catch (NumberFormatException ignored) {
            }
        }
        Collections.sort(out);
        return out;
    }

    /** The longest lead time, in minutes, that any Notion event can be reminded with. */
    static int longestNotionReminder(Context context) {
        int longest = Math.max(0, getNotionDefaultReminderMinutes(context));
        for (Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            if (!e.getKey().startsWith(PREFIX_NOTION_REMINDERS)) continue;
            for (Integer m : getCustomNotionReminders(
                    context, e.getKey().substring(PREFIX_NOTION_REMINDERS.length()))) {
                longest = Math.max(longest, m);
            }
        }
        return longest;
    }

    public static void setCustomNotionReminders(Context context, String notionPageId, List<Integer> minutes) {
        String id = normNotionId(notionPageId);
        if (id.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        if (minutes != null) {
            List<Integer> sorted = new ArrayList<>();
            for (Integer m : minutes) {
                if (m != null && m >= 0 && !sorted.contains(m)) sorted.add(m);
            }
            Collections.sort(sorted);
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(sorted.get(i));
            }
        }
        sp(context).edit().putString(PREFIX_NOTION_REMINDERS + id, sb.toString()).apply();
    }

    private static final String PREFIX_NOTION_COLOR = "notionEvtColor_";

    /** Resolves effective reminder offsets (minutes before start) for a Notion event. */
    public static List<Integer> getEffectiveNotionReminders(Context context, CalendarEvent ev) {
        if (ev == null) return Collections.emptyList();
        if (!TextUtils.isEmpty(ev.notionPageId) && hasCustomNotionReminders(context, ev.notionPageId)) {
            return getCustomNotionReminders(context, ev.notionPageId);
        }
        if (ev.allDay) {
            return Collections.emptyList();
        }
        int defMin = getNotionDefaultReminderMinutes(context);
        if (defMin < 0) return Collections.emptyList();
        List<Integer> single = new ArrayList<>(1);
        single.add(defMin);
        return single;
    }

    // ===================== Per-Event Notion Custom Color Overrides =====================

    public static boolean hasCustomNotionEventColor(Context context, String notionPageId) {
        String id = normNotionId(notionPageId);
        return !id.isEmpty() && sp(context).contains(PREFIX_NOTION_COLOR + id);
    }

    public static int getCustomNotionEventColor(Context context, String notionPageId, int fallbackColor) {
        String id = normNotionId(notionPageId);
        if (id.isEmpty()) return fallbackColor;
        SharedPreferences prefs = sp(context);
        String key = PREFIX_NOTION_COLOR + id;
        return prefs.contains(key) ? (prefs.getInt(key, fallbackColor) | 0xFF000000) : fallbackColor;
    }

    public static void setCustomNotionEventColor(Context context, String notionPageId, int argbColor) {
        String id = normNotionId(notionPageId);
        if (id.isEmpty()) return;
        sp(context).edit().putInt(PREFIX_NOTION_COLOR + id, argbColor | 0xFF000000).apply();
    }

    public static void clearCustomNotionEventColor(Context context, String notionPageId) {
        String id = normNotionId(notionPageId);
        if (id.isEmpty()) return;
        sp(context).edit().remove(PREFIX_NOTION_COLOR + id).apply();
    }

    public static int resolveNotionEventColor(Context context, String notionPageId, int sourceDefaultColor) {
        return getCustomNotionEventColor(context, notionPageId, sourceDefaultColor);
    }

    // ===================== Event Long-Press Drag-to-Reschedule Delay =====================

    /**
     * Hold duration in milliseconds required to start dragging an event on the timeline.
     * Returns 0 when disabled, otherwise clamped to [150, 3000]. Default is 500 ms (0.5s).
     */
    public static int getEventDragHoldMs(Context context) {
        int raw = sp(context).getInt(KEY_EVENT_DRAG_HOLD_MS, DEFAULT_EVENT_DRAG_HOLD_MS);
        if (raw <= 0) return 0;
        return Math.max(150, Math.min(3000, raw));
    }

    public static void setEventDragHoldMs(Context context, int delayMs) {
        int normalized = (delayMs <= 0) ? 0 : Math.max(150, Math.min(3000, delayMs));
        sp(context).edit().putInt(KEY_EVENT_DRAG_HOLD_MS, normalized).apply();
    }

    public static String formatDragHoldLabel(int delayMs) {
        if (delayMs <= 0) return "已關閉";
        if (delayMs % 100 == 0) {
            return String.format(Locale.US, "%.1f 秒", delayMs / 1000f);
        }
        return String.format(Locale.US, "%.2f 秒", delayMs / 1000f);
    }

    // ===================== Global Monochrome (Pure Black & White) Mode =====================

    private static final String KEY_MONOCHROME_MODE = "monochromeMode";

    public static boolean isMonochromeMode(Context context) {
        return sp(context).getBoolean(KEY_MONOCHROME_MODE, false);
    }

    public static void setMonochromeMode(Context context, boolean mono) {
        sp(context).edit().putBoolean(KEY_MONOCHROME_MODE, mono).apply();
    }

    private static final String KEY_GLASS_LOOK = "glassLook";

    /** Frosted panes with shadows. Black-and-white mode goes first. */
    public static boolean isGlassLook(Context context) {
        return sp(context).getBoolean(KEY_GLASS_LOOK, true);
    }

    public static void setGlassLook(Context context, boolean glass) {
        sp(context).edit().putBoolean(KEY_GLASS_LOOK, glass).apply();
    }

    // ===================== Custom Calendar List Drag-Sort Order =====================

    private static final String KEY_CALENDAR_ORDER = "calendarSortOrder";

    public static List<String> getCalendarOrder(Context context) {
        String raw = sp(context).getString(KEY_CALENDAR_ORDER, "");
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        String[] parts = raw.split("\n");
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty() && !out.contains(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    public static void setCalendarOrder(Context context, List<String> orderedKeys) {
        StringBuilder sb = new StringBuilder();
        if (orderedKeys != null) {
            Set<String> seen = new HashSet<>();
            for (String k : orderedKeys) {
                if (k == null) continue;
                String t = k.trim();
                if (!t.isEmpty() && seen.add(t)) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(t);
                }
            }
        }
        sp(context).edit().putString(KEY_CALENDAR_ORDER, sb.toString()).apply();
    }

    public static java.util.Map<String, Integer> getCalendarOrderRankMap(Context context) {
        List<String> list = getCalendarOrder(context);
        if (list.isEmpty()) return Collections.emptyMap();
        java.util.Map<String, Integer> map = new java.util.HashMap<>(list.size() * 2);
        for (int i = 0; i < list.size(); i++) {
            map.put(list.get(i), i);
        }
        return map;
    }

    // ===================== Default Calendar for New Events =====================

    private static final String KEY_DEFAULT_CREATE_CALENDAR = "defaultCreateCalendarKey";

    /** Calendar id or Notion source key preselected for new events; "" = first one in the list. */
    public static String getDefaultCreateCalendar(Context context) {
        String key = sp(context).getString(KEY_DEFAULT_CREATE_CALENDAR, "");
        return key == null ? "" : key;
    }

    public static void setDefaultCreateCalendar(Context context, String key) {
        sp(context).edit().putString(KEY_DEFAULT_CREATE_CALENDAR, key == null ? "" : key).apply();
    }

    // ===================== Per-Calendar Color (Google / system calendars) =====================

    private static final String PREFIX_CALENDAR_COLOR = "calendarColor_";

    public static boolean hasCalendarColor(Context context, long calendarId) {
        return sp(context).contains(PREFIX_CALENDAR_COLOR + calendarId);
    }

    /** The color chosen in this app, else the calendar's own. Never written back to the calendar source. */
    public static int resolveCalendarColor(Context context, long calendarId, int sourceColor) {
        return sp(context).getInt(PREFIX_CALENDAR_COLOR + calendarId, sourceColor) | 0xFF000000;
    }

    public static void setCalendarColor(Context context, long calendarId, int color) {
        sp(context).edit().putInt(PREFIX_CALENDAR_COLOR + calendarId, color | 0xFF000000).apply();
    }

    public static void clearCalendarColor(Context context, long calendarId) {
        sp(context).edit().remove(PREFIX_CALENDAR_COLOR + calendarId).apply();
    }

    // ===================== Calendars Removed From the Calendar List =====================

    private static final String KEY_UNLISTED_CALENDARS = "unlistedCalendars";

    /**
     * Calendars removed from every in-app list. This is a layer above the per-target checkboxes:
     * their events are not displayed either, but the checkboxes keep their state for when it returns.
     */
    public static Set<String> getUnlistedCalendars(Context context) {
        return new HashSet<>(sp(context).getStringSet(KEY_UNLISTED_CALENDARS, Collections.emptySet()));
    }

    public static void setUnlistedCalendars(Context context, Set<String> keys) {
        sp(context).edit().putStringSet(KEY_UNLISTED_CALENDARS, new HashSet<>(keys)).apply();
    }

    /** Hidden set to use when displaying events: checkbox state plus unlisted calendars. */
    public static Set<String> withUnlisted(Context context, Set<String> hidden) {
        Set<String> all = getUnlistedCalendars(context);
        if (hidden != null) all.addAll(hidden);
        return all;
    }

    // ===================== Notion Database Group Detach & Collapse State =====================

    private static final String KEY_NOTION_DETACHED_SOURCES = "notionDetachedSources";
    private static final String KEY_NOTION_COLLAPSED_GROUPS = "notionCollapsedGroups";

    public static Set<String> getDetachedNotionSources(Context context) {
        return new HashSet<>(sp(context).getStringSet(
                KEY_NOTION_DETACHED_SOURCES, Collections.emptySet()));
    }

    public static void setDetachedNotionSources(Context context, Set<String> sourceKeys) {
        Set<String> clean = (sourceKeys == null) ? Collections.emptySet() : new HashSet<>(sourceKeys);
        sp(context).edit().putStringSet(KEY_NOTION_DETACHED_SOURCES, clean).apply();
    }

    public static void setNotionSourceDetached(Context context, String sourceKey, boolean detached) {
        if (TextUtils.isEmpty(sourceKey)) return;
        Set<String> set = getDetachedNotionSources(context);
        if (detached) {
            set.add(sourceKey);
        } else {
            set.remove(sourceKey);
        }
        sp(context).edit().putStringSet(KEY_NOTION_DETACHED_SOURCES, set).apply();
    }

    public static Set<String> getCollapsedNotionGroups(Context context) {
        return new HashSet<>(sp(context).getStringSet(
                KEY_NOTION_COLLAPSED_GROUPS, Collections.emptySet()));
    }

    public static void setNotionGroupCollapsed(Context context, String groupKey, boolean collapsed) {
        if (TextUtils.isEmpty(groupKey)) return;
        Set<String> set = getCollapsedNotionGroups(context);
        if (collapsed) {
            set.add(groupKey);
        } else {
            set.remove(groupKey);
        }
        sp(context).edit().putStringSet(KEY_NOTION_COLLAPSED_GROUPS, set).apply();
    }
}
