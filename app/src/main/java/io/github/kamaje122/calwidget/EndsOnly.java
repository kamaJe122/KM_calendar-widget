package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 「只看頭尾」: long events of which only the first and the last hour concern the user, such as setting up and
 * clearing away. The time between is not shown and counts as free. Kept on this phone only.
 */
final class EndsOnly {

    private static final String PREFS = "km_ends_only";
    static final long PART_MS = 3_600_000L;

    private EndsOnly() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void set(Context context, String key, boolean on, boolean partOfSeries) {
        SharedPreferences.Editor e = sp(context).edit();
        if (on || partOfSeries) {
            e.putBoolean(key, on);
        } else {
            e.remove(key);
        }
        e.apply();
    }

    /** A changed occurrence follows its series until it is set by itself. */
    static boolean isOn(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        SharedPreferences sp = sp(context);
        String key = RecentEdits.keyOf(ev);
        if (!sp.contains(key) && meta != null && meta.originalId > 0L) {
            key = EventAlarmManager.systemKey(meta.originalId);
        }
        return sp.getBoolean(key, false);
    }

    private static Set<String> all(Context context) {
        Set<String> on = new HashSet<>();
        if (!Features.on(context, Features.ENDS_ONLY)) return on;
        List<String> series = new ArrayList<>();
        Map<String, ?> all = sp(context).getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (!Boolean.TRUE.equals(e.getValue())) continue;
            on.add(e.getKey());
            if (e.getKey().startsWith("G:")) series.add(e.getKey().substring(2));
        }
        for (String id : EventAlarmManager.loadExceptionIds(context, series).keySet()) {
            if (!all.containsKey("G:" + id)) on.add("G:" + id);
        }
        return on;
    }

    static void apply(Context context, List<CalendarEvent> events) {
        Set<String> on = all(context);
        if (on.isEmpty()) return;
        for (CalendarEvent ev : events) ev.endsOnly = on.contains(RecentEdits.keyOf(ev));
    }

    /** The rows of the list widgets, whose text is already there. */
    static void applyToWidget(Context context, List<CalendarWidgetProvider.Event> events, ZoneId zone) {
        Set<String> on = all(context);
        if (on.isEmpty()) return;
        for (CalendarWidgetProvider.Event w : events) {
            CalendarEvent ev = new CalendarEvent();
            ev.eventId = w.eventId;
            ev.notionPageId = w.notionPageId;
            ev.sourceKey = w.sourceKey;
            ev.allDay = w.allDay;
            ev.startEpochDay = w.startEpochDay;
            ev.endEpochDay = w.endEpochDay;
            ev.hasExplicitEnd = w.hasExplicitEnd;
            ev.beginMillis = w.begin;
            ev.endMillis = w.end;
            ev.endsOnly = on.contains(RecentEdits.keyOf(ev));
            String whole = CalendarWidgetProvider.hm(w.begin, zone) + "–" + CalendarWidgetProvider.hm(w.end, zone);
            if (!w.allDay && isSplit(ev) && !ev.isMultiDay() && w.subtitle.startsWith(whole)) {
                w.subtitle = timeText(ev, zone) + w.subtitle.substring(whole.length());
            }
        }
    }

    /** False as well when the first and the last hour already cover the whole event. */
    static boolean isSplit(CalendarEvent ev) {
        return ev.endsOnly && !ev.allDay && ev.hasExplicitEnd && ev.endMillis - ev.beginMillis > 2 * PART_MS;
    }

    /** Begin and end of what is shown: the whole event, or its first and its last hour. */
    static List<long[]> parts(CalendarEvent ev) {
        if (!isSplit(ev)) return Collections.singletonList(new long[]{ev.beginMillis, ev.endMillis});
        List<long[]> out = new ArrayList<>();
        out.add(new long[]{ev.beginMillis, ev.beginMillis + PART_MS});
        out.add(new long[]{ev.endMillis - PART_MS, ev.endMillis});
        return out;
    }

    /** "09:00–10:00、17:00–18:00" */
    static String timeText(CalendarEvent ev, ZoneId zone) {
        StringBuilder sb = new StringBuilder();
        for (long[] p : parts(ev)) {
            if (sb.length() > 0) sb.append(ev.crossesMidnight() ? "、隔天 " : "、");
            sb.append(CalendarEvent.formatHm(p[0], zone)).append("–").append(CalendarEvent.formatHm(p[1], zone));
        }
        return sb.toString();
    }
}
