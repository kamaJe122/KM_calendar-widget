package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.text.TextUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-event alarm clock: remembers which events ring and arms the next one with
 * {@link AlarmManager#setAlarmClock}. The on/off state lives only on this device and is never
 * written to Google Calendar or Notion.
 */
final class EventAlarmManager {

    /** Excluded from backup (see data_extraction_rules.xml): event ids differ between devices. */
    static final String PREFS = "km_event_alarms";

    static final String ACTION_FIRE = "io.github.kamaje122.calwidget.ACTION_FIRE_EVENT_ALARM";
    static final String ACTION_FIRE_SNOOZED = "io.github.kamaje122.calwidget.ACTION_FIRE_SNOOZED_ALARM";
    static final String EXTRA_TRIGGER_AT = "km_alarm_trigger_at";
    static final String EXTRA_TITLES = "km_alarm_titles";
    static final String EXTRA_DETAILS = "km_alarm_details";

    static final int REQ_PERMISSION = 931;

    private static final String KEY_STATE = "on_";
    /** Minutes before the start at which the alarm rings; missing = at the start. */
    private static final String KEY_LEAD = "lead_";
    static final int MAX_LEAD_MINUTES = 24 * 60;
    private static final String KEY_ARMED_AT = "armedAt";
    private static final String KEY_HANDLED_AT = "handledAt";

    private static final int REQ_FIRE = 930_001;
    private static final int REQ_SNOOZE = 930_002;
    private static final int REQ_SHOW = 930_003;

    private static final int LOOKAHEAD_DAYS = 14;
    /** An armed alarm that was missed (phone off, app updating) still rings within this window. */
    private static final long LATE_GRACE_MS = 10L * 60_000L;
    private static final long MINUTE_MS = 60_000L;

    /** The titles and the one-line time / place of everything ringing together. */
    static final class Ring {
        final ArrayList<String> titles = new ArrayList<>();
        final ArrayList<String> details = new ArrayList<>();

        void add(Context context, Due due) {
            titles.add(TextUtils.isEmpty(due.ev.title)
                    ? context.getString(R.string.untitled) : due.ev.title.trim());
            String when = due.ev.formatAgendaSubtitle(java.time.ZoneId.systemDefault());
            details.add(due.lead == 0 ? when : leadLabel(due.lead).substring(2) + "後開始 · " + when);
        }

        Intent writeTo(Intent intent) {
            return intent.putStringArrayListExtra(EXTRA_TITLES, titles)
                    .putStringArrayListExtra(EXTRA_DETAILS, details);
        }

        static Ring from(Intent intent) {
            Ring r = new Ring();
            ArrayList<String> t = intent.getStringArrayListExtra(EXTRA_TITLES);
            ArrayList<String> d = intent.getStringArrayListExtra(EXTRA_DETAILS);
            if (t == null) return r;
            r.titles.addAll(t);
            for (int i = 0; i < t.size(); i++) {
                r.details.add(d != null && i < d.size() && d.get(i) != null ? d.get(i) : "");
            }
            return r;
        }
    }

    /** One occurrence that rings, and how long before its start. */
    private static final class Due {
        final CalendarEvent ev;
        final int lead;
        final long at;

        Due(CalendarEvent ev, int lead) {
            this.ev = ev;
            this.lead = lead;
            this.at = ev.beginMillis - lead * MINUTE_MS;
        }
    }

    private EventAlarmManager() {
    }

    // ===================== On / off state =====================

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String systemKey(long eventId) {
        return "G:" + eventId;
    }

    static String notionKey(String pageId) {
        return "N:" + pageId;
    }

    private static String keyOf(CalendarEvent ev) {
        if (!TextUtils.isEmpty(ev.notionPageId)) return notionKey(ev.notionPageId);
        return !ev.isNotion() && ev.eventId >= 0L ? systemKey(ev.eventId) : "";
    }

    /** True when the event has a stable id the alarm can be remembered by. */
    static boolean canHaveAlarm(CalendarEvent ev) {
        return ev != null && !keyOf(ev).isEmpty();
    }

    static boolean isOn(Context context, String key) {
        return sp(context).getBoolean(KEY_STATE + key, false);
    }

    /** A changed occurrence of a repeating event follows its series until it is set by itself. */
    static boolean isOn(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        String key = keyOf(ev);
        if (key.isEmpty()) return false;
        SharedPreferences sp = sp(context);
        if (sp.contains(KEY_STATE + key) || meta == null || meta.originalId <= 0L) {
            return sp.getBoolean(KEY_STATE + key, false);
        }
        return isOn(context, systemKey(meta.originalId));
    }

    /**
     * @param partOfSeries keep an explicit "off", so that one occurrence can stay silent while the
     *                     rest of its series rings
     */
    static void set(Context context, String key, boolean on, boolean partOfSeries) {
        SharedPreferences.Editor e = sp(context).edit();
        if (on || partOfSeries) {
            e.putBoolean(KEY_STATE + key, on);
        } else {
            e.remove(KEY_STATE + key);
        }
        e.apply();
    }

    static void clear(Context context, CalendarEvent ev) {
        sp(context).edit().remove(KEY_STATE + keyOf(ev)).remove(KEY_LEAD + keyOf(ev)).apply();
        ImportantEvents.set(context, keyOf(ev), false, false);
        EndsOnly.set(context, keyOf(ev), false, false);
        if (!ev.isNotion()) FrostedEvents.set(context, ev.eventId, 0, "", false);
        TravelTime.set(context, keyOf(ev), null, "");
        Tentative.forget(context, keyOf(ev));
        Attachments.removeAll(context, keyOf(ev));
    }

    static void setLead(Context context, String key, int minutes) {
        SharedPreferences.Editor e = sp(context).edit();
        if (minutes > 0) {
            e.putInt(KEY_LEAD + key, Math.min(MAX_LEAD_MINUTES, minutes));
        } else {
            e.remove(KEY_LEAD + key);
        }
        e.apply();
    }

    static int lead(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        SharedPreferences sp = sp(context);
        String key = keyOf(ev);
        if (!sp.contains(KEY_STATE + key) && meta != null && meta.originalId > 0L) {
            key = systemKey(meta.originalId);
        }
        return sp.getInt(KEY_LEAD + key, 0);
    }

    /** 「前 2 小時」, or 「開始時」 for 0. */
    static String leadLabel(int minutes) {
        if (minutes <= 0) return "開始時";
        int h = minutes / 60;
        int m = minutes % 60;
        return "前" + (h > 0 ? " " + h + " 小時" : "") + (m > 0 ? " " + m + " 分" : "");
    }

    static boolean hasAny(Context context) {
        for (Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            if (e.getKey().startsWith(KEY_STATE) && Boolean.TRUE.equals(e.getValue())) return true;
        }
        return false;
    }

    /** Timed events in the window whose alarm is on, including inherited series occurrences. */
    private static List<Due> loadAlarmEvents(Context context, LocalDate from, LocalDate to) {
        // Calendars only switched off in the view still ring; those hidden from the list do not.
        return keepAlarmEvents(context,
                CalendarDataRepository.loadEventsInRange(context, from, to, new HashSet<>()));
    }

    private static List<Due> keepAlarmEvents(Context context, List<CalendarEvent> events) {
        SharedPreferences sp = sp(context);
        Set<String> on = new HashSet<>();
        Set<String> explicit = new HashSet<>();
        List<String> seriesIds = new ArrayList<>();
        for (Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            if (!e.getKey().startsWith(KEY_STATE)) continue;
            String key = e.getKey().substring(KEY_STATE.length());
            explicit.add(key);
            if (!Boolean.TRUE.equals(e.getValue())) continue;
            on.add(key);
            if (key.startsWith("G:")) seriesIds.add(key.substring(2));
        }
        List<Due> out = new ArrayList<>();
        if (on.isEmpty()) return out;
        Map<String, String> follows = new java.util.HashMap<>();
        for (Map.Entry<String, String> e : loadExceptionIds(context, seriesIds).entrySet()) {
            String key = "G:" + e.getKey();
            if (explicit.contains(key)) continue;
            on.add(key);
            follows.put(key, "G:" + e.getValue());
        }
        for (CalendarEvent ev : events) {
            String key = keyOf(ev);
            if (!ev.allDay && !ev.tentative && on.contains(key)) {
                out.add(new Due(ev, sp.getInt(KEY_LEAD + follows.getOrDefault(key, key), 0)));
            }
        }
        return out;
    }

    /** Changed occurrences of the given series: their event id, and the id of the series. */
    static Map<String, String> loadExceptionIds(Context context, List<String> seriesIds) {
        Map<String, String> out = new java.util.HashMap<>();
        if (seriesIds.isEmpty() || !CalendarDataRepository.hasReadPermission(context)) return out;
        // The ids come from our own prefs and are all digits.
        String where = CalendarContract.Events.ORIGINAL_ID + " IN (" + TextUtils.join(",", seriesIds) + ")";
        try (Cursor c = context.getContentResolver().query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID, CalendarContract.Events.ORIGINAL_ID},
                where, null, null)) {
            while (c != null && c.moveToNext()) out.put(c.getString(0), c.getString(1));
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    // ===================== Scheduling =====================

    /** Arms the next alarm. Called whenever reminders are rescheduled, i.e. on every data change. */
    static synchronized void scheduleSync(Context context) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        SharedPreferences sp = sp(context);
        long armedAt = sp.getLong(KEY_ARMED_AT, 0L);
        if (!hasAny(context)) {
            if (armedAt != 0L) disarm(context, am);
            return;
        }

        long now = System.currentTimeMillis();
        long handledAt = sp.getLong(KEY_HANDLED_AT, 0L);
        LocalDate today = LocalDate.now();
        List<Due> events =
                loadAlarmEvents(context, today.minusDays(1), today.plusDays(LOOKAHEAD_DAYS));
        long next = Long.MAX_VALUE;
        for (Due due : events) {
            if (sameMinute(due.at, handledAt)) continue;
            boolean stillDue = due.at == armedAt && due.at > now - LATE_GRACE_MS;
            if (due.at > now || stillDue) next = Math.min(next, due.at);
        }
        if (next == Long.MAX_VALUE) {
            disarm(context, am);
            return;
        }
        Ring ring = new Ring();
        for (Due due : events) {
            if (sameMinute(due.at, next)) ring.add(context, due);
        }
        Intent fire = ring.writeTo(new Intent(context, EventAlarmReceiver.class)
                .setAction(ACTION_FIRE)
                .putExtra(EXTRA_TRIGGER_AT, next));
        sp.edit().putLong(KEY_ARMED_AT, next).apply();
        arm(context, am, next, PendingIntent.getBroadcast(context, REQ_FIRE, fire,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    }

    private static boolean sameMinute(long a, long b) {
        return Math.floorDiv(a, MINUTE_MS) == Math.floorDiv(b, MINUTE_MS);
    }

    private static void arm(Context context, AlarmManager am, long at, PendingIntent pi) {
        // Tapping the system's "next alarm" entry opens the calendar; it must not fire the alarm.
        PendingIntent show = PendingIntent.getActivity(context, REQ_SHOW,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    private static void disarm(Context context, AlarmManager am) {
        PendingIntent pi = PendingIntent.getBroadcast(context, REQ_FIRE,
                new Intent(context, EventAlarmReceiver.class).setAction(ACTION_FIRE),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) am.cancel(pi);
        sp(context).edit().remove(KEY_ARMED_AT).apply();
    }

    static void markHandled(Context context, long triggerAt) {
        sp(context).edit().putLong(KEY_HANDLED_AT, triggerAt).apply();
    }

    /**
     * Re-reads the calendar when the alarm goes off, so a moved or deleted event stays silent.
     * Null when the day reads as completely empty, which more likely means the lookup failed.
     */
    static Ring resolveDue(Context context, long triggerAt) {
        Ring ring = new Ring();
        LocalDate day = java.time.Instant.ofEpochMilli(triggerAt)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        List<CalendarEvent> events =
                CalendarDataRepository.loadEventsInRange(context, day, day.plusDays(1), new HashSet<>());
        if (events.isEmpty()) return null;
        for (Due due : keepAlarmEvents(context, events)) {
            if (sameMinute(due.at, triggerAt)) ring.add(context, due);
        }
        return ring;
    }

    static void snooze(Context context, Ring ring, int minutes) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null || ring.titles.isEmpty()) return;
        Intent fire = ring.writeTo(new Intent(context, EventAlarmReceiver.class)
                .setAction(ACTION_FIRE_SNOOZED));
        arm(context, am, System.currentTimeMillis() + minutes * MINUTE_MS,
                PendingIntent.getBroadcast(context, REQ_SNOOZE, fire,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    }

    // ===================== Permissions =====================

    static boolean canShowFullScreen(Context context) {
        if (Build.VERSION.SDK_INT < 34) return true;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        return nm != null && nm.canUseFullScreenIntent();
    }

    /** Asks for whatever is missing to show the stop button; true when nothing is missing. */
    static boolean ensurePermissions(Activity activity) {
        if (!EventReminderManager.canPostNotifications(activity)) {
            if (Build.VERSION.SDK_INT >= 33
                    && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                    && !AppPrefs.wasAlarmPermissionAsked(activity)) {
                AppPrefs.setAlarmPermissionAsked(activity);
                activity.requestPermissions(
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMISSION);
            } else {
                askInSettings(activity, "請允許通知",
                        "沒有通知權限時，鬧鐘響了會看不到「停止」按鈕。",
                        new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
            }
            return false;
        }
        if (!canShowFullScreen(activity)) {
            askInSettings(activity, "請允許全螢幕通知",
                    "允許後，鎖定畫面時鬧鐘才會自動亮起並顯示「停止」按鈕。",
                    new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:" + activity.getPackageName())));
            return false;
        }
        return true;
    }

    private static void askInSettings(Activity activity, String title, String message, Intent settings) {
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("前往設定", (d, w) -> {
                    try {
                        activity.startActivity(settings);
                    } catch (ActivityNotFoundException ignored) {
                    }
                })
                .setNegativeButton("稍後再說", null)
                .show();
    }
}
