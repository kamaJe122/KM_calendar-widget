package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Events whose reminder stays until 「知道了」 is tapped, and comes back every morning until then.
 * Kept on this phone only.
 */
final class ImportantEvents {

    /** How long an event that nobody confirmed keeps coming back. */
    static final int NAG_DAYS = 14;
    static final int NAG_HOUR = 9;

    private static final String PREFS = "km_important";
    private static final String KEY_ON = "on_";
    /** The day it was marked: what happened before that is not brought up again. */
    private static final String KEY_SINCE = "since_";
    private static final String KEY_ACK = "ack_";
    private static final long KEEP_ACK_MS = 90L * 86_400_000L;

    private ImportantEvents() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void set(Context context, String key, boolean on, boolean partOfSeries) {
        SharedPreferences.Editor e = sp(context).edit();
        if (on || partOfSeries) {
            e.putBoolean(KEY_ON + key, on);
        } else {
            e.remove(KEY_ON + key);
        }
        if (!on) {
            e.remove(KEY_SINCE + key);
        } else if (!sp(context).contains(KEY_SINCE + key)) {
            e.putLong(KEY_SINCE + key, LocalDate.now().toEpochDay());
        }
        e.apply();
    }

    /** A changed occurrence follows its series until it is set by itself. */
    static boolean isOn(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        SharedPreferences sp = sp(context);
        String key = KEY_ON + RecentEdits.keyOf(ev);
        if (!sp.contains(key) && meta != null && meta.originalId > 0L) {
            key = KEY_ON + EventAlarmManager.systemKey(meta.originalId);
        }
        return sp.getBoolean(key, false);
    }

    /**
     * Every important event, including the changed occurrences of an important series,
     * with the day it was marked.
     */
    static Map<String, Long> all(Context context) {
        Map<String, Long> on = new HashMap<>();
        List<String> series = new ArrayList<>();
        Map<String, ?> all = sp(context).getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (!e.getKey().startsWith(KEY_ON) || !Boolean.TRUE.equals(e.getValue())) continue;
            String key = e.getKey().substring(KEY_ON.length());
            on.put(key, since(all, key));
            if (key.startsWith("G:")) series.add(key.substring(2));
        }
        for (Map.Entry<String, String> e : EventAlarmManager.loadExceptionIds(context, series).entrySet()) {
            if (!all.containsKey(KEY_ON + "G:" + e.getKey())) {
                on.put("G:" + e.getKey(), since(all, "G:" + e.getValue()));
            }
        }
        return on;
    }

    private static long since(Map<String, ?> all, String key) {
        Object day = all.get(KEY_SINCE + key);
        return day instanceof Long ? (Long) day : 0L;
    }

    private static String ackKey(CalendarEvent ev) {
        return KEY_ACK + RecentEdits.keyOf(ev) + "@" + (ev.allDay ? ev.startEpochDay : ev.beginMillis);
    }

    /** When 「知道了」 was last tapped for this occurrence; 0 = never. A later reminder counts again. */
    static long acknowledgedAt(Context context, CalendarEvent ev) {
        return sp(context).getLong(ackKey(ev), 0L);
    }

    static void acknowledge(Context context, CalendarEvent ev) {
        long now = System.currentTimeMillis();
        SharedPreferences sp = sp(context);
        SharedPreferences.Editor e = sp.edit().putLong(ackKey(ev), now);
        for (Map.Entry<String, ?> old : sp.getAll().entrySet()) {
            if (old.getKey().startsWith(KEY_ACK) && old.getValue() instanceof Long
                    && (Long) old.getValue() < now - KEEP_ACK_MS) {
                e.remove(old.getKey());
            }
        }
        e.apply();
    }
}
