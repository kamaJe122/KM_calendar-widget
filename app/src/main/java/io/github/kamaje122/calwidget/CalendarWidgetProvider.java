package io.github.kamaje122.calwidget;

import android.Manifest;
import android.accounts.Account;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.TextUtils;
import android.util.Log;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.time.temporal.JulianFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class CalendarWidgetProvider extends AppWidgetProvider {

    public static final int PROFILE_DEFAULT = 0;

    static final String ACTION_SELECT = "io.github.kamaje122.calwidget.SELECT";
    static final String ACTION_TODAY = "io.github.kamaje122.calwidget.TODAY";
    static final String ACTION_MONTH = "io.github.kamaje122.calwidget.MONTH";
    static final String ACTION_RESET = "io.github.kamaje122.calwidget.RESET";
    static final String ACTION_TICK = "io.github.kamaje122.calwidget.TICK";

    private static final String PREFS = "widget";
    private static final String KEY_DAYS = "daysToShow";
    private static final String KEY_SHOW_ALL_DAY = "showAllDay";
    private static final String KEY_STATUS_ICON = "showStatusIcon";
    private static final String KEY_AGENDA_ONLY = "agendaOnly";
    private static final String KEY_HIDDEN_CALENDARS = "hiddenCalendars";
    private static final String KEY_LAST_SYNC = "lastSyncRequest";
    private static final String KEY_SELECTED = "selectedEpochDay";
    /** Month shown in the grid (year * 12 + month - 1) while the user is browsing with the arrows. */
    private static final String KEY_MONTH = "shownMonth";
    private static final String KEY_TOUCHED_AT = "touchedAtMillis";
    /** The first day of the list as it was last sent to the launcher; none = show the list from its top again. */
    private static final String KEY_TOP_DAY = "topEpochDay";
    /** Widgets are never told that the user left, so go back to today this long after the last tap. */
    static final long BROWSE_TIMEOUT_MS = 60_000L;
    private static final String KEY_INIT_PREFIX = "init_";
    private static final String KEY_NAME_PREFIX = "name_";
    private static final String KEY_AGENDA_PROVIDER_PREFIX = "ag_provider_";

    static final int MAX_DAYS = 14;
    static final long SYNC_ON_TOUCH_MS = 20_000L;
    static final long SYNC_BACKGROUND_MS = 1_500_000L;

    private static final String[] WEEKDAYS = new String[]{
            "週一", "週二", "週三", "週四", "週五", "週六", "週日"
    };

    private static final int[] WEEK_IDS = new int[]{
            R.id.w0, R.id.w1, R.id.w2, R.id.w3, R.id.w4, R.id.w5
    };

    private static final int[] DAY_IDS = new int[]{
            R.id.d0, R.id.d1, R.id.d2, R.id.d3, R.id.d4, R.id.d5, R.id.d6,
            R.id.d7, R.id.d8, R.id.d9, R.id.d10, R.id.d11, R.id.d12, R.id.d13,
            R.id.d14, R.id.d15, R.id.d16, R.id.d17, R.id.d18, R.id.d19, R.id.d20,
            R.id.d21, R.id.d22, R.id.d23, R.id.d24, R.id.d25, R.id.d26, R.id.d27,
            R.id.d28, R.id.d29, R.id.d30, R.id.d31, R.id.d32, R.id.d33, R.id.d34,
            R.id.d35, R.id.d36, R.id.d37, R.id.d38, R.id.d39, R.id.d40, R.id.d41
    };

    /** In the order of {@link Routes#MODES}, with the lines of {@link LineIconView}. */
    private static final int[] WAY_ICONS = {
            R.drawable.ic_way_car, R.drawable.ic_way_scooter, R.drawable.ic_way_transit, R.drawable.ic_way_walk};

    public static final class Event {
        long eventId = -1L;
        String notionPageId = "";
        String sourceKey = "";
        String orderKey = "";
        String notionUrl = "";
        String title = "";
        String subtitle = "";
        String location = "";
        String description = "";
        String calendarName = "";
        String accountName = "";
        String statusLabel = "";
        int statusStage = StatusStage.NONE;
        long begin;
        long end;
        long startEpochDay;
        long endEpochDay;
        boolean allDay;
        int calendarColor = 0;
        boolean hasExplicitEnd = true;
        int color;
        /** See {@link CalendarEvent}. */
        String badge = "";
        boolean ruledColor;
        int travelMinutes;
        TravelTime way;
        boolean tentative;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (ACTION_SELECT.equals(action) && intent.getData() != null) {
            List<String> segs = intent.getData().getPathSegments();
            try {
                if (segs.size() >= 2) {
                    int widgetId = Integer.parseInt(segs.get(0));
                    long epochDay = Long.parseLong(segs.get(1));
                    prefs(context).edit()
                            .putLong(scopedKey(KEY_SELECTED, widgetId), epochDay)
                            .remove(scopedKey(KEY_MONTH, widgetId))
                            .remove(scopedKey(KEY_TOP_DAY, widgetId))
                            .apply();
                    markTouched(context, widgetId);
                    updateWidget(context, widgetId);
                } else if (segs.size() == 1) {
                    long epochDay = Long.parseLong(segs.get(0));
                    prefs(context).edit()
                            .putLong(KEY_SELECTED, epochDay)
                            .remove(KEY_MONTH)
                            .apply();
                    markTouched(context, PROFILE_DEFAULT);
                    updateAllNow(context);
                }
            } catch (NumberFormatException ignored) {
            }
            syncWithAsyncGuard(this, context, SYNC_ON_TOUCH_MS);
            return;
        }

        if (ACTION_MONTH.equals(action) && intent.getData() != null) {
            List<String> segs = intent.getData().getPathSegments();
            try {
                int widgetId = Integer.parseInt(segs.get(0));
                int delta = Integer.parseInt(segs.get(1));
                LocalDate selected = selectedDay(context, widgetId, LocalDate.now());
                int month = shownMonth(context, widgetId, selected) + delta;
                prefs(context).edit()
                        .putLong(scopedKey(KEY_SELECTED, widgetId), selected.toEpochDay())
                        .putInt(scopedKey(KEY_MONTH, widgetId), month)
                        .apply();
                markTouched(context, widgetId);
                updateWidget(context, widgetId);
            } catch (NumberFormatException | IndexOutOfBoundsException ignored) {
            }
            return;
        }

        if (ACTION_RESET.equals(action) && intent.getData() != null) {
            try {
                int widgetId = Integer.parseInt(String.valueOf(intent.getData().getLastPathSegment()));
                if (!isBrowsing(context, widgetId)) {
                    clearBrowsing(context, widgetId);
                    updateWidget(context, widgetId);
                }
            } catch (NumberFormatException ignored) {
            }
            return;
        }

        if (ACTION_TODAY.equals(action)) {
            int widgetId = PROFILE_DEFAULT;
            if (intent.getData() != null && intent.getData().getLastPathSegment() != null) {
                try {
                    widgetId = Integer.parseInt(intent.getData().getLastPathSegment());
                } catch (NumberFormatException ignored) {
                }
            }
            if (widgetId > 0) {
                clearBrowsing(context, widgetId);
                prefs(context).edit().remove(scopedKey(KEY_TOP_DAY, widgetId)).apply();
                updateWidget(context, widgetId);
            } else {
                clearBrowsing(context, PROFILE_DEFAULT);
                updateAllNow(context);
            }
            syncWithAsyncGuard(this, context, SYNC_ON_TOUCH_MS);
            return;
        }

        if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)
                || AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED.equals(action)) {
            super.onReceive(context, intent);
            return;
        }

        if (action != null
                && !AppWidgetManager.ACTION_APPWIDGET_DELETED.equals(action)
                && !AppWidgetManager.ACTION_APPWIDGET_DISABLED.equals(action)
                && !AppWidgetManager.ACTION_APPWIDGET_ENABLED.equals(action)) {
            if (ACTION_TICK.equals(action) && syncWithAsyncGuard(this, context, SYNC_BACKGROUND_MS)) {
                updateAllSoon(context, null); // that sync keeps the app awake
            } else {
                updateAllSoon(context, goAsync());
            }
            return;
        }

        super.onReceive(context, intent);
    }

    /** @return whether it took the {@link BroadcastReceiver#goAsync()} of the receiver */
    private static boolean syncWithAsyncGuard(BroadcastReceiver receiver, Context context, long minIntervalMs) {
        requestSystemSync(context, minIntervalMs);
        if (!NotionManager.hasToken(context)) return false;

        long now = System.currentTimeMillis();
        long notionInterval = Math.max(minIntervalMs, 30_000L);
        if (now - NotionManager.getLastSyncMillis(context) < notionInterval) return false;

        final BroadcastReceiver.PendingResult pendingResult = receiver.goAsync();
        final AtomicBoolean finished = new AtomicBoolean(false);
        final Runnable finishOnce = () -> {
            if (finished.compareAndSet(false, true)) {
                try {
                    pendingResult.finish();
                } catch (Exception ignored) {
                }
            }
        };
        new Handler(Looper.getMainLooper()).postDelayed(finishOnce, 7_000L);
        NotionManager.refreshEventsOnlyAsync(context, notionInterval, new NotionManager.SyncCallback() {
            @Override
            public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                finishOnce.run();
            }

            @Override
            public void onError(String errorMessage) {
                finishOnce.run();
            }
        });
        return true;
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        requestSync(context, SYNC_BACKGROUND_MS);
        for (int id : appWidgetIds) {
            ensureWidgetInitialized(context, id);
            appWidgetManager.updateAppWidget(id, buildViews(context, id));
        }
        scheduleNextTick(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        ensureWidgetInitialized(context, appWidgetId);
        appWidgetManager.updateAppWidget(appWidgetId, buildViews(context, appWidgetId));
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        SharedPreferences.Editor ed = prefs(context).edit();
        for (int id : appWidgetIds) {
            if (id <= 0) continue;
            WidgetExtras.forget(context, id);
            ed.remove(KEY_INIT_PREFIX + id)
                    .remove(KEY_NAME_PREFIX + id)
                    .remove(KEY_AGENDA_PROVIDER_PREFIX + id)
                    .remove(scopedKey(KEY_DAYS, id))
                    .remove(scopedKey(KEY_SHOW_ALL_DAY, id))
                    .remove(scopedKey(KEY_STATUS_ICON, id))
                    .remove(scopedKey(KEY_AGENDA_ONLY, id))
                    .remove(scopedKey(KEY_HIDDEN_CALENDARS, id))
                    .remove(scopedKey(KEY_SELECTED, id))
                    .remove(scopedKey(KEY_MONTH, id))
                    .remove(scopedKey(KEY_TOUCHED_AT, id))
                    .remove(scopedKey(KEY_TOP_DAY, id));
        }
        ed.apply();
    }

    @Override
    public void onDisabled(Context context) {
        if (getAllActiveWidgetIds(context).length > 0) return;
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am != null) {
            am.cancel(tickIntent(context));
        }
    }

    static boolean isMarkedAsAgendaProvider(Context context, int profileId) {
        return profileId > 0 && prefs(context).getBoolean(KEY_AGENDA_PROVIDER_PREFIX + profileId, false);
    }

    public static int[] getActiveWidgetIds(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return new int[0];
        ComponentName cn = new ComponentName(context, CalendarWidgetProvider.class);
        int[] ids = mgr.getAppWidgetIds(cn);
        return ids != null ? ids : new int[0];
    }

    public static int[] getAllActiveWidgetIds(Context context) {
        int[] monthIds = MonthGridWidgetProvider.getActiveWidgetIds(context);
        int[] agendaIds = AgendaWidgetProvider.getActiveWidgetIds(context);
        int[] listIds = getActiveWidgetIds(context);
        int total = monthIds.length + agendaIds.length + listIds.length;
        if (total == 0) return new int[0];
        int[] merged = new int[total];
        int pos = 0;
        System.arraycopy(monthIds, 0, merged, pos, monthIds.length);
        pos += monthIds.length;
        System.arraycopy(agendaIds, 0, merged, pos, agendaIds.length);
        pos += agendaIds.length;
        System.arraycopy(listIds, 0, merged, pos, listIds.length);
        return merged;
    }

    public static void ensureWidgetInitialized(Context context, int appWidgetId) {
        if (appWidgetId <= 0) return;
        SharedPreferences sp = prefs(context);
        boolean isMonth = MonthGridWidgetProvider.isMonthGridWidget(context, appWidgetId);
        boolean isAgendaProvider = !isMonth && AgendaWidgetProvider.isAgendaProviderWidget(context, appWidgetId);
        if (isAgendaProvider && !sp.getBoolean(KEY_AGENDA_PROVIDER_PREFIX + appWidgetId, false)) {
            sp.edit().putBoolean(KEY_AGENDA_PROVIDER_PREFIX + appWidgetId, true).apply();
        }
        if (sp.contains(KEY_INIT_PREFIX + appWidgetId)) return;

        int defProfile = isMonth
                ? MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT
                : (isAgendaProvider ? AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT : PROFILE_DEFAULT);
        int defDays = daysToShow(context, defProfile);
        boolean defAllDay = showAllDay(context, defProfile);
        Set<String> defHidden;
        if ((isMonth || isAgendaProvider) && !sp.contains(scopedKey(KEY_HIDDEN_CALENDARS, defProfile))) {
            defHidden = AppPrefs.getAppHiddenCalendars(context);
        } else {
            defHidden = hiddenCalendars(context, defProfile);
        }

        if (!isMonth) WidgetExtras.copy(context, defProfile, appWidgetId);
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean(KEY_INIT_PREFIX + appWidgetId, true)
                .putInt(scopedKey(KEY_DAYS, appWidgetId), defDays)
                .putBoolean(scopedKey(KEY_SHOW_ALL_DAY, appWidgetId), defAllDay)
                .putBoolean(scopedKey(KEY_STATUS_ICON, appWidgetId), showStatusIcon(context, defProfile))
                .putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, appWidgetId), defHidden);
        if (!isMonth) {
            ed.putBoolean(scopedKey(KEY_AGENDA_ONLY, appWidgetId), isAgendaOnly(context, defProfile));
        }
        ed.apply();
    }

    public static String getWidgetName(Context context, int profileId) {
        if (profileId == MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT) {
            return "預設樣式（全月曆）";
        }
        if (profileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT) {
            return "預設樣式（純行程清單）";
        }
        if (profileId <= 0) {
            return "預設樣式（5×2 清單）";
        }
        boolean isMonth = MonthGridWidgetProvider.isMonthGridWidget(context, profileId);
        String custom = prefs(context).getString(KEY_NAME_PREFIX + profileId, "").trim();
        if (!custom.isEmpty()) {
            return custom + " (#" + profileId + ")";
        }
        if (isMonth) return "全月曆小工具 #" + profileId;
        if (isAgendaOnly(context, profileId)) return "純行程清單 #" + profileId;
        return "5×2 清單小工具 #" + profileId;
    }

    public static String getRawWidgetNickname(Context context, int profileId) {
        if (profileId <= 0) return "";
        return prefs(context).getString(KEY_NAME_PREFIX + profileId, "").trim();
    }

    public static void setWidgetNickname(Context context, int profileId, String nickname) {
        if (profileId <= 0) return;
        prefs(context).edit().putString(KEY_NAME_PREFIX + profileId, nickname == null ? "" : nickname.trim()).apply();
    }

    public static void copyProfileToAllWidgets(Context context, int sourceProfileId) {
        int days = daysToShow(context, sourceProfileId);
        boolean allDay = showAllDay(context, sourceProfileId);
        boolean statusIcon = showStatusIcon(context, sourceProfileId);
        Set<String> hidden = hiddenCalendars(context, sourceProfileId);

        SharedPreferences.Editor ed = prefs(context).edit();
        ed.putInt(KEY_DAYS, days)
                .putBoolean(KEY_SHOW_ALL_DAY, allDay)
                .putBoolean(KEY_STATUS_ICON, statusIcon)
                .putBoolean(scopedKey(KEY_STATUS_ICON, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT), statusIcon)
                .putStringSet(KEY_HIDDEN_CALENDARS, new HashSet<>(hidden))
                .putBoolean(scopedKey(KEY_SHOW_ALL_DAY, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT), allDay)
                .putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT),
                        new HashSet<>(hidden))
                .putInt(scopedKey(KEY_DAYS, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT), days)
                .putBoolean(scopedKey(KEY_SHOW_ALL_DAY, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT), allDay)
                .putBoolean(scopedKey(KEY_STATUS_ICON, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT), statusIcon)
                .putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT),
                        new HashSet<>(hidden));

        for (int id : getAllActiveWidgetIds(context)) {
            ed.putBoolean(KEY_INIT_PREFIX + id, true)
                    .putInt(scopedKey(KEY_DAYS, id), days)
                    .putBoolean(scopedKey(KEY_SHOW_ALL_DAY, id), allDay)
                    .putBoolean(scopedKey(KEY_STATUS_ICON, id), statusIcon)
                    .putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, id), new HashSet<>(hidden));
        }
        ed.apply();

        if (MonthGridWidgetProvider.isMonthGridWidget(context, sourceProfileId)) {
            MonthGridWidgetProvider.copyMonthDisplaySettingsToAll(context, sourceProfileId);
        } else {
            WidgetExtras.copy(context, sourceProfileId, PROFILE_DEFAULT);
            WidgetExtras.copy(context, sourceProfileId, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT);
            for (int id : getActiveWidgetIds(context)) WidgetExtras.copy(context, sourceProfileId, id);
            for (int id : AgendaWidgetProvider.getActiveWidgetIds(context)) WidgetExtras.copy(context, sourceProfileId, id);
        }
        updateAll(context);
    }

    /**
     * Returns true ONLY if the main Calendar App, every active widget (5x2, Agenda-Only, and Full-Month),
     * AND the default profiles all hide this calendar key.
     */
    public static boolean isHiddenInAllProfiles(Context context, String calendarKey) {
        if (!AppPrefs.getAppHiddenCalendars(context).contains(calendarKey)) {
            return false;
        }
        if (ShortcutProfileManager.isVisibleInAnyShortcut(context, calendarKey)) {
            return false;
        }
        if (!hiddenCalendars(context, PROFILE_DEFAULT).contains(calendarKey)) {
            return false;
        }
        if (prefs(context).contains(scopedKey(KEY_HIDDEN_CALENDARS, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT))
                && !hiddenCalendars(context, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT).contains(calendarKey)) {
            return false;
        }
        if (prefs(context).contains(scopedKey(KEY_HIDDEN_CALENDARS, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT))
                && !hiddenCalendars(context, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT).contains(calendarKey)) {
            return false;
        }
        for (int id : getAllActiveWidgetIds(context)) {
            ensureWidgetInitialized(context, id);
            if (!hiddenCalendars(context, id).contains(calendarKey)) {
                return false;
            }
        }
        return true;
    }

    static void updateWidget(Context context, int appWidgetId) {
        if (appWidgetId == MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT) {
            MonthGridWidgetProvider.updateAll(context);
            return;
        }
        if (appWidgetId <= 0) {
            updateAll(context);
            return;
        }
        if (MonthGridWidgetProvider.isMonthGridWidget(context, appWidgetId)) {
            MonthGridWidgetProvider.updateWidget(context, appWidgetId);
            scheduleNextTick(context);
            return;
        }
        ensureWidgetInitialized(context, appWidgetId);
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        mgr.updateAppWidget(appWidgetId, buildViews(context, appWidgetId));
        scheduleNextTick(context);
    }

    /** Reading the events and painting the pictures of the month takes too long for the thread of the screen. */
    private static final ScheduledExecutorService WIDGET_IO = Executors.newSingleThreadScheduledExecutor();
    /** Several requests often come together, such as the one of the app and the two broadcasts for one change. */
    private static final long TOGETHER_MS = 60L;
    /** Broadcasts that end once the widgets are up to date, so that Android does not stop the app before. */
    private static final List<BroadcastReceiver.PendingResult> BROADCASTS = new ArrayList<>();
    private static boolean updateAsked;

    /** Brings every widget up to date; on the main thread it only asks for it and returns at once. */
    static void updateAll(Context context) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            updateAllSoon(context, null);
        } else {
            try {
                synchronized (WIDGET_IO) { // or an update that read earlier could be the last to arrive
                    updateAllNow(context);
                }
            } catch (RuntimeException e) {
                Log.w("KMWidget", "Widgets not updated", e); // no reason to close the app
            }
        }
    }

    /** @param broadcast from {@link BroadcastReceiver#goAsync()}, or null */
    static void updateAllSoon(Context context, BroadcastReceiver.PendingResult broadcast) {
        final Context app = context.getApplicationContext();
        synchronized (BROADCASTS) {
            if (broadcast != null) BROADCASTS.add(broadcast);
            if (updateAsked) return;
            updateAsked = true;
        }
        WIDGET_IO.schedule(() -> {
            List<BroadcastReceiver.PendingResult> waiting;
            synchronized (BROADCASTS) {
                updateAsked = false; // what is asked for from here on may not be in this update any more
                waiting = new ArrayList<>(BROADCASTS);
                BROADCASTS.clear();
            }
            try {
                synchronized (WIDGET_IO) {
                    updateAllNow(app);
                }
            } catch (RuntimeException e) {
                Log.w("KMWidget", "Widgets not updated", e);
            } finally {
                for (BroadcastReceiver.PendingResult b : waiting) b.finish();
            }
        }, TOGETHER_MS, TimeUnit.MILLISECONDS);
    }

    private static void updateAllNow(Context context) {
        EventReminderManager.scheduleAsync(context);
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = getActiveWidgetIds(context);
        int[] agendaIds = AgendaWidgetProvider.getActiveWidgetIds(context);
        for (int id : ids) {
            ensureWidgetInitialized(context, id);
            mgr.updateAppWidget(id, buildViews(context, id));
        }
        for (int id : agendaIds) {
            ensureWidgetInitialized(context, id);
            mgr.updateAppWidget(id, buildViews(context, id));
        }
        MonthGridWidgetProvider.updateAll(context);
        if (ids.length > 0 || agendaIds.length > 0 || MonthGridWidgetProvider.getActiveWidgetIds(context).length > 0) {
            scheduleNextTick(context);
        }
    }

    static void requestSync(Context context, long minIntervalMs) {
        requestSystemSync(context, minIntervalMs);
        if (NotionManager.hasToken(context)) {
            NotionManager.refreshEventsOnlyAsync(context, Math.max(minIntervalMs, 30_000L), null);
        }
    }

    private static void requestSystemSync(Context context, long minIntervalMs) {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = prefs(context).getLong(KEY_LAST_SYNC, 0L);
        if (now >= last && (now - last) < minIntervalMs) {
            return;
        }
        prefs(context).edit().putLong(KEY_LAST_SYNC, now).apply();
        CalendarSyncEngine.requestAllExpeditedPull(context);
    }

    static boolean isAgendaOnly(Context context, int profileId) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        boolean defaultVal = profileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT
                || AgendaWidgetProvider.isAgendaProviderWidget(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_AGENDA_ONLY, profileId), defaultVal);
    }

    static void setAgendaOnly(Context context, int profileId, boolean agendaOnly) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_AGENDA_ONLY, profileId), agendaOnly).apply();
    }

    static int daysToShow(Context context, int profileId) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        int defaultDays = (profileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT
                || AgendaWidgetProvider.isAgendaProviderWidget(context, profileId)) ? 14 : 1;
        int val = prefs(context).getInt(scopedKey(KEY_DAYS, profileId), defaultDays);
        return Math.max(1, Math.min(MAX_DAYS, val));
    }

    static void setDaysToShow(Context context, int profileId, int days) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        prefs(context).edit()
                .putInt(scopedKey(KEY_DAYS, profileId), Math.max(1, Math.min(MAX_DAYS, days)))
                .apply();
    }

    static boolean showAllDay(Context context, int profileId) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_SHOW_ALL_DAY, profileId), true);
    }

    static void setShowAllDay(Context context, int profileId, boolean show) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_SHOW_ALL_DAY, profileId), show).apply();
    }

    /** Whether this widget shows the Notion status icon in front of event titles. */
    static boolean showStatusIcon(Context context, int profileId) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        return prefs(context).getBoolean(scopedKey(KEY_STATUS_ICON, profileId), true);
    }

    static void setShowStatusIcon(Context context, int profileId, boolean show) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        prefs(context).edit().putBoolean(scopedKey(KEY_STATUS_ICON, profileId), show).apply();
    }

    static Set<String> hiddenCalendars(Context context, int profileId) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        if (profileId == MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT
                && !prefs(context).contains(scopedKey(KEY_HIDDEN_CALENDARS, profileId))) {
            return AppPrefs.getAppHiddenCalendars(context);
        }
        if (profileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT
                && !prefs(context).contains(scopedKey(KEY_HIDDEN_CALENDARS, profileId))) {
            return hiddenCalendars(context, PROFILE_DEFAULT);
        }
        return new HashSet<>(prefs(context).getStringSet(
                scopedKey(KEY_HIDDEN_CALENDARS, profileId), Collections.emptySet()));
    }

    static void setCalendarHidden(Context context, int profileId, long calendarId, boolean hidden) {
        setCalendarKeyHidden(context, profileId, String.valueOf(calendarId), hidden);
    }

    static void setCalendarKeyHidden(Context context, int profileId, String key, boolean hidden) {
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        Set<String> set = hiddenCalendars(context, profileId);
        if (hidden) {
            set.add(key);
        } else {
            set.remove(key);
        }
        prefs(context).edit().putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, profileId), set).apply();
    }

    static void setCalendarKeysHidden(
            Context context, int profileId, java.util.Collection<String> keys, boolean hidden) {
        if (keys == null || keys.isEmpty()) return;
        if (profileId > 0) ensureWidgetInitialized(context, profileId);
        Set<String> set = hiddenCalendars(context, profileId);
        if (hidden) {
            set.addAll(keys);
        } else {
            set.removeAll(keys);
        }
        prefs(context).edit().putStringSet(scopedKey(KEY_HIDDEN_CALENDARS, profileId), set).apply();
    }

    private static String scopedKey(String base, int profileId) {
        if (profileId == MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT) {
            return base + "_mg_def";
        }
        if (profileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT) {
            return base + "_ag_def";
        }
        return profileId > 0 ? (base + "_" + profileId) : base;
    }

    private static RemoteViews buildViews(Context context, int appWidgetId) {
        List<SizeF> sizes = widgetSizes(context, appWidgetId);
        // The launcher leaves the list where it was scrolled to, which is no good once it begins with another day.
        String topKey = scopedKey(KEY_TOP_DAY, appWidgetId);
        LocalDate nowDay = LocalDate.now();
        long top = isAgendaOnly(context, appWidgetId)
                ? nowDay.toEpochDay()
                : selectedDay(context, appWidgetId, nowDay).toEpochDay();
        boolean toTop = prefs(context).getLong(topKey, Long.MIN_VALUE) != top;
        if (toTop) prefs(context).edit().putLong(topKey, top).apply();
        if (sizes.size() == 1) return buildViews(context, appWidgetId, sizes.get(0), toTop);
        // Portrait and landscape differ, and the launcher picks the matching one by itself.
        Map<SizeF, RemoteViews> bySize = new LinkedHashMap<>();
        for (SizeF size : sizes) {
            bySize.put(size, buildViews(context, appWidgetId, size, toTop));
        }
        return new RemoteViews(bySize);
    }

    /** Sizes in dp this widget can be shown at; never empty. */
    @SuppressWarnings("deprecation")
    static List<SizeF> widgetSizes(Context context, int appWidgetId) {
        List<SizeF> out = new ArrayList<>();
        Bundle o = appWidgetId > 0
                ? AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId) : null;
        if (o != null) {
            List<SizeF> given = o.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (given != null) {
                for (SizeF size : given) {
                    if (size.getWidth() > 0f && size.getHeight() > 0f && !out.contains(size) && out.size() < 4) {
                        out.add(size);
                    }
                }
            }
            int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
            int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
            if (out.isEmpty() && w > 0 && h > 0) out.add(new SizeF(w, h));
        }
        if (out.isEmpty()) out.add(new SizeF(390f, 180f));
        return out;
    }

    /**
     * Side in dp of the square month panel. It fills the height of the card, stays wide enough for eight
     * readable columns, and leaves at least half of the width to the agenda whenever that is possible.
     */
    static float monthPanelSide(SizeF widget) {
        float innerW = widget.getWidth() - 20f;
        float innerH = widget.getHeight() - 20f;
        float max = Math.max(136f, innerW * 0.48f);
        float side = Math.max(136f, Math.min(innerH, max));
        return Math.min(side, innerW * 0.55f);
    }

    private static RemoteViews buildViews(Context context, int appWidgetId, SizeF size, boolean toTop) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        boolean agendaOnly = isAgendaOnly(context, appWidgetId);
        LocalDate selected = agendaOnly ? today : selectedDay(context, appWidgetId, today);
        LocalDate monthStart;
        boolean selectedShown;
        if (agendaOnly) {
            monthStart = today.withDayOfMonth(1);
            selectedShown = true;
        } else {
            int shown = shownMonth(context, appWidgetId, selected);
            monthStart = LocalDate.of(Math.floorDiv(shown, 12), Math.floorMod(shown, 12) + 1, 1);
            selectedShown = monthStart.equals(selected.withDayOfMonth(1));
        }
        boolean mono = AppPrefs.isMonochromeMode(context);

        RemoteViews views = new RemoteViews(context.getPackageName(),
                agendaOnly ? R.layout.widget_agenda_only : R.layout.widget_calendar);
        views.setInt(android.R.id.background, "setBackgroundResource",
                mono ? R.drawable.widget_bg_mono : R.drawable.widget_bg);
        views.setImageViewResource(R.id.add, mono ? R.drawable.fab_plus_mono : R.drawable.fab_plus);
        views.setInt(R.id.add, "setBackgroundResource", mono ? R.drawable.fab_edge_mono : R.drawable.fab_edge);

        float headerW;
        if (agendaOnly) {
            headerW = Math.max(80f, size.getWidth() - 22f - 28f);
        } else {
            float side = monthPanelSide(size);
            views.setViewLayoutWidth(R.id.month_panel, side, TypedValue.COMPLEX_UNIT_DIP);
            // The card's 10dp top margin is part of the panel.
            float panelH = Math.min(side, size.getHeight() - 20f);
            views.setViewLayoutHeight(R.id.month_panel, panelH + 10f, TypedValue.COMPLEX_UNIT_DIP);
            views.setViewVisibility(R.id.week_title, side >= 155f ? View.VISIBLE : View.GONE);
            // Header 25dp, then seven rows: shrink the numbers on low widgets instead of cutting them off.
            float dayText = Math.max(6f, Math.min(12f, (panelH - 25f) / 7f * 0.84f));
            views.setTextViewText(R.id.month_title, context.getString(R.string.month_title, monthStart.getMonthValue()));
            views.setColor(R.id.month_title, "setTextColor", mono ? R.color.text_primary : R.color.accent);
            views.setTextViewText(R.id.week_title, selectedShown
                    ? context.getString(R.string.week_title, weekNumber(selected))
                    : context.getString(R.string.year_title, monthStart.getYear()));
            views.setOnClickPendingIntent(R.id.month_prev, monthIntent(context, appWidgetId, -1));
            views.setOnClickPendingIntent(R.id.month_next, monthIntent(context, appWidgetId, 1));

            Intent todayIntent = new Intent(context, CalendarWidgetProvider.class)
                    .setAction(ACTION_TODAY)
                    .setData(Uri.parse("calwidget://today/" + appWidgetId));
            views.setOnClickPendingIntent(R.id.month_header, broadcast(context, todayIntent));

            LocalDate gridStart = monthStart
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));

            for (int row = 0; row < 6; row++) {
                views.setTextViewTextSize(WEEK_IDS[row], TypedValue.COMPLEX_UNIT_DIP, Math.min(9f, dayText));
                views.setTextViewText(WEEK_IDS[row], String.valueOf(weekNumber(gridStart.plusDays(row * 7L))));
            }

            for (int i = 0; i < 42; i++) {
                LocalDate d = gridStart.plusDays(i);
                int cellId = DAY_IDS[i];
                views.setTextViewTextSize(cellId, TypedValue.COMPLEX_UNIT_DIP, dayText);
                views.setTextViewText(cellId, String.valueOf(d.getDayOfMonth()));

                int textColorRes;
                if (d.equals(selected)) {
                    textColorRes = mono ? R.color.widget_bg : R.color.on_accent;
                    views.setInt(cellId, "setBackgroundResource",
                            mono ? R.drawable.day_selected_mono : R.drawable.day_selected);
                } else {
                    views.setInt(cellId, "setBackgroundResource", 0);
                    if (d.equals(today)) {
                        textColorRes = mono ? R.color.text_primary : R.color.accent;
                    } else if (d.getMonth() == monthStart.getMonth()) {
                        textColorRes = R.color.text_primary;
                    } else {
                        textColorRes = R.color.text_dim;
                    }
                }
                views.setColor(cellId, "setTextColor", textColorRes);

                Intent selIntent = new Intent(context, CalendarWidgetProvider.class)
                        .setAction(ACTION_SELECT)
                        .setData(Uri.parse("calwidget://select/" + appWidgetId + "/" + d.toEpochDay()));
                views.setOnClickPendingIntent(cellId, broadcast(context, selIntent));
            }
            headerW = size.getWidth() - 20f - side - 12f - 28f;
        }

        views.setTextViewText(R.id.weekday_title, WEEKDAYS[selected.getDayOfWeek().getValue() - 1]);
        views.setTextViewText(R.id.day_title, selectedShown
                ? context.getString(R.string.day_title, selected.getDayOfMonth())
                : context.getString(R.string.month_day_title, selected.getMonthValue(), selected.getDayOfMonth()));
        views.setColor(R.id.day_title, "setTextColor", mono ? R.color.text_primary : R.color.accent);
        float headerText = dateSize(headerW, !selectedShown);
        views.setTextViewTextSize(R.id.weekday_title, TypedValue.COMPLEX_UNIT_DIP, headerText);
        views.setTextViewTextSize(R.id.day_title, TypedValue.COMPLEX_UNIT_DIP, headerText);

        int reqBase = appWidgetId * 16;
        Intent openDayApp = new Intent(context, MainActivity.class)
                .setData(Uri.parse("calwidget://appday/" + appWidgetId + "/" + selected.toEpochDay()))
                .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, selected.toEpochDay());
        PendingIntent openDayIntent = activity(context, reqBase + 1, openDayApp);

        boolean hasCalPerm = context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasNotion = NotionManager.hasToken(context);

        if (hasCalPerm || hasNotion) {
            views.setViewVisibility(R.id.empty, View.GONE);
            views.setViewVisibility(R.id.agenda_list, View.VISIBLE);
            // Widgets are never told how far a list was scrolled. With several days in it, a date above the list
            // would be wrong as soon as it moves, so there every date is a row of the list.
            boolean severalDays = daysToShow(context, appWidgetId) > 1;
            views.setViewVisibility(R.id.day_header, severalDays ? View.GONE : View.VISIBLE);
            views.setOnClickPendingIntent(R.id.day_header, openDayIntent);
            WidgetExtras.apply(context, views, appWidgetId, selected, today, zone, openDayIntent, severalDays);
            views.setRemoteAdapter(R.id.agenda_list,
                    buildAgenda(context, appWidgetId, selected, today, zone, monthStart, headerW));
            if (toTop) views.setScrollPosition(R.id.agenda_list, 0);

            Intent tpl = new Intent(context, OpenActivity.class)
                    .setData(Uri.parse("calwidget://open/" + appWidgetId));
            PendingIntent piTpl = PendingIntent.getActivity(
                    context, reqBase + 4, tpl, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            views.setPendingIntentTemplate(R.id.agenda_list, piTpl);
        } else {
            views.setViewVisibility(R.id.agenda_list, View.GONE);
            views.setViewVisibility(R.id.empty, View.VISIBLE);
            views.setViewVisibility(R.id.day_header, View.VISIBLE);
            views.setTextViewText(R.id.empty, context.getString(R.string.need_permission));
            Intent cfgIntent = new Intent(context, WidgetConfigActivity.class)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
            PendingIntent openCfg = activity(context, reqBase + 2, cfgIntent);
            views.setOnClickPendingIntent(R.id.agenda, openCfg);
            views.setOnClickPendingIntent(R.id.day_header, openCfg);
            views.setOnClickPendingIntent(R.id.empty, openCfg);
        }

        Intent createInApp = new Intent(context, MainActivity.class)
                .setData(Uri.parse("calwidget://appadd/" + appWidgetId + "/" + selected.toEpochDay()))
                .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, selected.toEpochDay())
                .putExtra(MainActivity.EXTRA_OPEN_CREATE_EVENT, true);
        views.setOnClickPendingIntent(R.id.add, activity(context, reqBase + 3, createInApp));

        return views;
    }

    /**
     * Size of a date in dp. On narrow widgets it shrinks to fit next to the add button instead of being cut off.
     *
     * @param width what there is for it
     */
    private static float dateSize(float width, boolean withMonth) {
        return Math.max(8f, Math.min(18f, 18f * width / (withMonth ? 122f : 80f)));
    }

    /**
     * @param month     the one next to the list; days of other months are shown with theirs
     * @param dateWidth what there is for a date, in dp
     */
    static RemoteViews.RemoteCollectionItems buildAgenda(Context context, int appWidgetId, LocalDate startDay,
            LocalDate today, ZoneId zone, LocalDate month, float dateWidth) {
        String pkg = context.getPackageName();
        RemoteViews.RemoteCollectionItems.Builder builder = new RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(false)
                .setViewTypeCount(3);

        int days = daysToShow(context, appWidgetId);
        boolean statusIcon = showStatusIcon(context, appWidgetId);
        long itemId = 0L;
        boolean mono = AppPrefs.isMonochromeMode(context);
        boolean sysDark = AppTheme.resolveIsDark(context);

        float density = context.getResources().getDisplayMetrics().density;
        for (int offset = 0; offset < days; offset++) {
            LocalDate day = startDay.plusDays(offset);
            long dayMillis = day.atStartOfDay(zone).toInstant().toEpochMilli();
            Intent dayFill = new Intent()
                    .putExtra(OpenActivity.EXTRA_EPOCH_DAY, day.toEpochDay())
                    .putExtra(OpenActivity.EXTRA_DAY_MILLIS, dayMillis);

            if (days > 1) {
                boolean ownMonth = !day.withDayOfMonth(1).equals(month.withDayOfMonth(1));
                RemoteViews dayHeader = new RemoteViews(pkg, R.layout.widget_day_item);
                dayHeader.setTextViewText(R.id.item_weekday, WEEKDAYS[day.getDayOfWeek().getValue() - 1]);
                dayHeader.setTextViewText(R.id.item_day, ownMonth
                        ? context.getString(R.string.month_day_title, day.getMonthValue(), day.getDayOfMonth())
                        : context.getString(R.string.day_title, day.getDayOfMonth()));
                dayHeader.setColor(R.id.item_day, "setTextColor", mono ? R.color.text_primary : R.color.accent);
                for (int id : new int[]{R.id.item_weekday, R.id.item_day}) {
                    dayHeader.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, dateSize(dateWidth, ownMonth));
                }
                // The first one stands as high as the name of the month on the left.
                dayHeader.setViewPadding(R.id.item_root, 0, offset == 0 ? 0 : Math.round(4 * density),
                        0, Math.round(6 * density));
                dayHeader.setOnClickFillInIntent(R.id.item_root, dayFill);
                builder.addItem(itemId++, dayHeader);
            }
            if (offset == 0) {
                for (RemoteViews person
                        : WidgetExtras.people(context, appWidgetId, startDay, today, zone, mono, sysDark)) {
                    builder.addItem(itemId++, person);
                }
            }

            boolean isToday = day.equals(today);
            List<Event> events = loadEvents(context, appWidgetId, day, zone, isToday);
            if (events.isEmpty()) {
                RemoteViews emptyItem = new RemoteViews(pkg, R.layout.widget_empty_item);
                emptyItem.setTextViewText(R.id.item_root,
                        context.getString(isToday ? R.string.no_more_events : R.string.no_events));
                emptyItem.setOnClickFillInIntent(R.id.item_root, dayFill);
                builder.addItem(itemId++, emptyItem);
            } else {
                TravelTime.applyToWidget(context, events);
                for (Event ev : events) {
                    RemoteViews row = eventRow(context);
                    int barColor = mono
                            ? (sysDark ? 0xFFFFFFFF : 0xFF111111)
                            : (ev.color | 0xFF000000);
                    FrostedColor.bar(row, R.id.item_bar, barColor, ev.tentative);
                    row.setTextViewText(R.id.item_title, TitleRules.shown(ev.badge, ev.title));
                    if (statusIcon && ev.statusStage != StatusStage.NONE) {
                        row.setImageViewResource(R.id.item_status, StatusStage.drawableRes(ev.statusStage));
                        row.setViewVisibility(R.id.item_status, View.VISIBLE);
                    }
                    row.setTextViewText(R.id.item_time, ev.subtitle);
                    if (ev.way != null && ev.startEpochDay == day.toEpochDay()) {
                        int wayColor = mono ? R.color.text_primary : R.color.accent;
                        row.setViewVisibility(R.id.item_way_line, View.VISIBLE);
                        row.setImageViewResource(R.id.item_way_icon, WAY_ICONS[ev.way.mode]);
                        row.setColor(R.id.item_way_icon, "setColorFilter", wayColor);
                        row.setTextViewText(R.id.item_way, ev.way.describeShort(ev.begin, zone));
                        row.setContentDescription(R.id.item_way, ev.way.describe(ev.begin, zone));
                        row.setColor(R.id.item_way, "setTextColor", wayColor);
                    }

                    CalendarEvent ce = new CalendarEvent();
                    ce.eventId = ev.eventId;
                    ce.notionPageId = ev.notionPageId == null ? "" : ev.notionPageId;
                    ce.sourceKey = ev.sourceKey == null ? "" : ev.sourceKey;
                    ce.title = ev.title == null ? "" : ev.title;
                    ce.location = ev.location == null ? "" : ev.location;
                    ce.description = ev.description == null ? "" : ev.description;
                    ce.calendarName = ev.calendarName == null ? "" : ev.calendarName;
                    ce.accountName = ev.accountName == null ? "" : ev.accountName;
                    ce.statusLabel = ev.statusLabel == null ? "" : ev.statusLabel;
                    ce.statusStage = ev.statusStage;
                    ce.notionUrl = ev.notionUrl == null ? "" : ev.notionUrl;
                    ce.color = ev.color | 0xFF000000;
                    ce.calendarColor = ev.calendarColor;
                    ce.badge = ev.badge;
                    ce.ruledColor = ev.ruledColor;
                    if (ce.hasOwnColor() && !mono) {
                        row.setViewVisibility(R.id.item_calendar_bar, View.VISIBLE);
                        FrostedColor.bar(row, R.id.item_calendar_bar, ev.calendarColor | 0xFF000000, false);
                    }
                    ce.allDay = ev.allDay;
                    ce.startEpochDay = ev.startEpochDay != 0 ? ev.startEpochDay : day.toEpochDay();
                    ce.endEpochDay = ev.endEpochDay != 0 ? ev.endEpochDay : ce.startEpochDay;
                    ce.beginMillis = ev.begin;
                    ce.endMillis = ev.end;
                    ce.hasExplicitEnd = ev.hasExplicitEnd;
                    ce.travelMinutes = ev.travelMinutes;

                    Intent fill = new Intent().putExtra(OpenActivity.EXTRA_EPOCH_DAY, day.toEpochDay());
                    ce.writeToIntent(fill);
                    row.setOnClickFillInIntent(R.id.item_root, fill);
                    if (statusIcon && ev.statusStage != StatusStage.NONE && !ce.notionPageId.isEmpty()) {
                        row.setViewVisibility(R.id.item_status_tap, View.VISIBLE);
                        row.setOnClickFillInIntent(R.id.item_status_tap,
                                new Intent(fill).putExtra(OpenActivity.EXTRA_PICK_STATUS, true));
                    }
                    builder.addItem(itemId++, row);
                }
            }
        }
        return builder.build();
    }

    /**
     * A row for one event without any of the parts that only some events have. They are hidden here again because
     * the list fills rows that it has used for another event before.
     */
    static RemoteViews eventRow(Context context) {
        RemoteViews row = new RemoteViews(context.getPackageName(), R.layout.widget_event_item);
        for (int part : new int[]{
                R.id.item_calendar_bar, R.id.item_status, R.id.item_status_tap, R.id.item_way_line}) {
            row.setViewVisibility(part, View.GONE);
        }
        return row;
    }

    static int weekNumber(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
                .plusDays(4)
                .get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
    }

    private static LocalDate selectedDay(Context context, int appWidgetId, LocalDate today) {
        String key = scopedKey(KEY_SELECTED, appWidgetId);
        return isBrowsing(context, appWidgetId)
                ? LocalDate.ofEpochDay(prefs(context).getLong(key, today.toEpochDay()))
                : today;
    }

    private static int shownMonth(Context context, int appWidgetId, LocalDate selected) {
        int own = selected.getYear() * 12 + selected.getMonthValue() - 1;
        return isBrowsing(context, appWidgetId)
                ? prefs(context).getInt(scopedKey(KEY_MONTH, appWidgetId), own)
                : own;
    }

    /** True while the user is looking at another day or month, until a minute after the last tap. */
    private static boolean isBrowsing(Context context, int appWidgetId) {
        long age = System.currentTimeMillis()
                - prefs(context).getLong(scopedKey(KEY_TOUCHED_AT, appWidgetId), 0L);
        return age >= 0L && age < BROWSE_TIMEOUT_MS;
    }

    private static void clearBrowsing(Context context, int appWidgetId) {
        prefs(context).edit()
                .remove(scopedKey(KEY_SELECTED, appWidgetId))
                .remove(scopedKey(KEY_MONTH, appWidgetId))
                .remove(scopedKey(KEY_TOUCHED_AT, appWidgetId))
                .apply();
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am != null) am.cancel(resetIntent(context, appWidgetId));
    }

    /** Restarts the countdown back to today. With the screen off it runs at the next wake-up. */
    private static void markTouched(Context context, int appWidgetId) {
        long now = System.currentTimeMillis();
        prefs(context).edit().putLong(scopedKey(KEY_TOUCHED_AT, appWidgetId), now).apply();
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent reset = resetIntent(context, appWidgetId);
        long at = now + BROWSE_TIMEOUT_MS + 200L;
        if (am.canScheduleExactAlarms()) {
            am.setExact(AlarmManager.RTC, at, reset);
        } else {
            am.set(AlarmManager.RTC, at, reset);
        }
    }

    private static PendingIntent resetIntent(Context context, int appWidgetId) {
        return broadcast(context, new Intent(context, CalendarWidgetProvider.class)
                .setAction(ACTION_RESET)
                .setData(Uri.parse("calwidget://reset/" + appWidgetId)));
    }

    private static PendingIntent monthIntent(Context context, int appWidgetId, int delta) {
        return broadcast(context, new Intent(context, CalendarWidgetProvider.class)
                .setAction(ACTION_MONTH)
                .setData(Uri.parse("calwidget://month/" + appWidgetId + "/" + delta)));
    }

    static List<Event> loadEvents(
            Context context, int appWidgetId, LocalDate day, ZoneId zone, boolean filterEndedToday) {
        List<Event> list = new ArrayList<>();
        long dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli();
        long dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        long julianDay = day.getLong(JulianFields.JULIAN_DAY);
        long julian1970 = LocalDate.ofEpochDay(0).getLong(JulianFields.JULIAN_DAY);
        long nowMillis = System.currentTimeMillis();
        boolean includeAllDay = showAllDay(context, appWidgetId);
        Set<String> hidden = AppPrefs.withUnlisted(context, hiddenCalendars(context, appWidgetId));

        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED) {
            CalendarDataRepository.healUnexpandedRecurringEvents(context);
            Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(builder, dayStart - 86_400_000L);
            ContentUris.appendId(builder, dayEnd + 86_400_000L);

            String[] proj = new String[]{
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.START_DAY,
                    CalendarContract.Instances.END_DAY,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.DISPLAY_COLOR,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                    CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.DESCRIPTION,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Instances.EVENT_COLOR,
                    CalendarContract.Instances.CALENDAR_COLOR
            };

            try (Cursor c = context.getContentResolver().query(
                    builder.build(),
                    proj,
                    CalendarContract.Instances.VISIBLE + " = 1",
                    null,
                    CalendarContract.Instances.BEGIN + " ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        if (c.getInt(9) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) {
                            continue;
                        }
                        long calId = c.getLong(10);
                        String calKey = String.valueOf(calId);
                        if (hidden.contains(calKey)) {
                            continue;
                        }

                        Event ev = new Event();
                        ev.eventId = c.getLong(0);
                        ev.sourceKey = calKey;
                        ev.orderKey = calKey;
                        ev.begin = c.getLong(2);
                        ev.end = c.getLong(3);
                        ev.allDay = c.getInt(4) != 0;

                        if (ev.allDay) {
                            if (!includeAllDay) continue;
                            long sJul = c.getLong(5);
                            long eJul = c.getLong(6);
                            if (sJul > julianDay || eJul < julianDay) continue;
                            ev.startEpochDay = sJul - julian1970;
                            ev.endEpochDay = Math.max(ev.startEpochDay, eJul - julian1970);
                        } else {
                            boolean startsToday = ev.begin >= dayStart && ev.begin < dayEnd;
                            boolean spansToday = ev.begin < dayStart && ev.end > dayStart;
                            if (!startsToday && !spansToday) continue;
                            if (filterEndedToday && ev.end <= nowMillis && ev.end > ev.begin) continue;
                            ev.startEpochDay = Instant.ofEpochMilli(ev.begin).atZone(zone).toLocalDate().toEpochDay();
                            long adjEnd = ev.end > ev.begin ? (ev.end - 1L) : ev.begin;
                            ev.endEpochDay = Math.max(ev.startEpochDay,
                                    Instant.ofEpochMilli(adjEnd).atZone(zone).toLocalDate().toEpochDay());
                        }

                        String rawTitle = c.getString(1);
                        ev.title = TextUtils.isEmpty(rawTitle) ? context.getString(R.string.untitled) : rawTitle;
                        ev.calendarColor = AppPrefs.resolveCalendarColor(context, calId, c.getInt(15));
                        ev.color = c.isNull(14) ? ev.calendarColor : c.getInt(8);
                        ev.location = c.getString(7) == null ? "" : c.getString(7);
                        ev.description = c.getString(11) == null ? "" : c.getString(11);
                        ev.calendarName = c.getString(12) == null ? "" : c.getString(12);
                        ev.accountName = c.getString(13) == null ? "" : c.getString(13);

                        String onDay = timeOnDay(context, ev, day.toEpochDay(), zone);
                        String timePart = !onDay.isEmpty() ? onDay : ev.allDay
                                ? context.getString(R.string.all_day)
                                : (hm(ev.begin, zone) + "–" + hm(ev.end, zone));
                        if (!TextUtils.isEmpty(ev.location)) {
                            ev.subtitle = timePart + " · " + ev.location.trim();
                        } else {
                            ev.subtitle = timePart;
                        }
                        list.add(ev);
                    }
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
            }
        }

        // Merge cached Notion Calendar events scoped to this specific widget's checklist & all-day setting
        list.addAll(NotionManager.loadEventsForDay(
                context, day, zone, filterEndedToday, includeAllDay, hidden));

        final java.util.Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        list.sort((a, b) -> {
            if (a.allDay != b.allDay) {
                return a.allDay ? -1 : 1;
            }
            if (a.allDay && !rankMap.isEmpty()) {
                Integer raObj = a.sourceKey != null ? rankMap.get(a.sourceKey) : null;
                if (raObj == null && !TextUtils.isEmpty(a.orderKey)) raObj = rankMap.get(a.orderKey);
                Integer rbObj = b.sourceKey != null ? rankMap.get(b.sourceKey) : null;
                if (rbObj == null && !TextUtils.isEmpty(b.orderKey)) rbObj = rankMap.get(b.orderKey);
                int ra = raObj != null ? raObj : Integer.MAX_VALUE;
                int rb = rbObj != null ? rbObj : Integer.MAX_VALUE;
                if (ra != rb) return Integer.compare(ra, rb);
            }
            return Long.compare(a.begin, b.begin);
        });
        FrostedEvents.applyToWidget(context, list);
        TitleRules.applyToWidget(context, list);
        EndsOnly.applyToWidget(context, list, zone);
        Tentative.applyToWidget(context, list);
        return list;
    }

    /** What to write for one day of an event that covers several; empty for all others. */
    static String timeOnDay(Context context, Event ev, long epochDay, ZoneId zone) {
        if (!Features.on(context, Features.DAY_COUNT)) return "";
        CalendarEvent ce = new CalendarEvent();
        ce.allDay = ev.allDay;
        ce.startEpochDay = ev.startEpochDay;
        ce.endEpochDay = ev.endEpochDay;
        ce.beginMillis = ev.begin;
        ce.endMillis = ev.end;
        ce.hasExplicitEnd = ev.hasExplicitEnd;
        return ce.timeOnDay(epochDay, zone);
    }

    static String hm(long millis, ZoneId zone) {
        LocalTime lt = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime();
        return String.format(Locale.US, "%02d:%02d", lt.getHour(), lt.getMinute());
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static PendingIntent broadcast(Context context, Intent intent) {
        return PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent activity(Context context, int requestCode, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent tickIntent(Context context) {
        return broadcast(context, new Intent(context, CalendarWidgetProvider.class).setAction(ACTION_TICK));
    }

    private static void scheduleNextTick(Context context) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        long nextHourMillis = ZonedDateTime.now()
                .withMinute(0).withSecond(0).withNano(0)
                .plusHours(1)
                .toInstant()
                .toEpochMilli() + 1000L;
        // A count-down has to move on to the following event the moment one begins.
        long next = WidgetExtras.nextChange(context, getActiveWidgetIds(context));
        if (next < nextHourMillis && am.canScheduleExactAlarms()) {
            am.setExact(AlarmManager.RTC, next + 500L, tickIntent(context));
        } else {
            am.set(AlarmManager.RTC, Math.min(next + 500L, nextHourMillis), tickIntent(context));
        }
    }
}
