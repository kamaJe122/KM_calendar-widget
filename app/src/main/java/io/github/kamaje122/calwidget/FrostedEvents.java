package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.CalendarContract;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Google only takes its own 11 colors for a single event. One in a {@link FrostedColor} gets the closest of them
 * there, and this phone remembers which color was meant. That no longer counts once Google has another color for it.
 */
final class FrostedEvents {

    private static final String PREFS = "km_frosted_events";
    /** For a changed occurrence that does not follow its series. */
    private static final String NONE = "";

    private FrostedEvents() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** @return whether anything changed */
    static boolean set(Context context, long eventId, int color, String googleKey, boolean partOfSeries) {
        SharedPreferences sp = sp(context);
        String id = String.valueOf(eventId);
        String mark = FrostedColor.is(color) && !TextUtils.isEmpty(googleKey) ? googleKey + ":" + color
                : partOfSeries && !sp.getAll().isEmpty() ? NONE : null;
        if (TextUtils.equals(mark, sp.getString(id, null))) return false;
        sp.edit().putString(id, mark).apply(); // null removes it
        return true;
    }

    /**
     * After an event was changed.
     *
     * @param resultId the row that now holds it
     * @param colors   what was chosen, or null when the color was left alone
     */
    static boolean follow(Context context, CalendarDataRepository.SystemEventMeta meta, int scope, long resultId,
                          CalendarDataRepository.EventColorSelection colors) {
        if (colors == null) {
            return resultId != meta.eventId && FrostedColor.is(meta.eventColor)
                    && set(context, resultId, meta.eventColor, meta.eventColorKey, true);
        }
        int color = colors.isCustom ? colors.color : 0;
        boolean changed = set(context, resultId, color, colors.colorKey, meta.recurring);
        if (scope == CalendarDataRepository.EDIT_SCOPE_ALL && resultId != meta.eventId) {
            changed |= set(context, meta.eventId, color, colors.colorKey, true);
        }
        return changed;
    }

    /** The frosted color of one event, or 0. A changed occurrence follows its series until it is set by itself. */
    static int colorOf(Context context, long eventId, long seriesId, String googleKey) {
        SharedPreferences sp = sp(context);
        String mark = sp.getString(String.valueOf(eventId), null);
        if (mark == null && seriesId > 0L) mark = sp.getString(String.valueOf(seriesId), null);
        return colorIn(mark, googleKey);
    }

    private static int colorIn(String mark, String googleKey) {
        if (TextUtils.isEmpty(mark) || TextUtils.isEmpty(googleKey) || !mark.startsWith(googleKey + ":")) return 0;
        return Integer.parseInt(mark.substring(googleKey.length() + 1));
    }

    /** The events that are frosted right now: their id and the color. */
    private static Map<Long, Integer> all(Context context) {
        Map<String, String> marks = new HashMap<>();
        for (Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            marks.put(e.getKey(), String.valueOf(e.getValue()));
        }
        if (marks.isEmpty() || !CalendarDataRepository.hasReadPermission(context)) return Collections.emptyMap();
        for (Map.Entry<String, String> e : EventAlarmManager.loadExceptionIds(
                context, new ArrayList<>(marks.keySet())).entrySet()) {
            marks.putIfAbsent(e.getKey(), marks.get(e.getValue()));
        }
        Map<Long, Integer> out = new HashMap<>();
        // The ids come from our own prefs and from the calendar, and are all digits.
        String where = CalendarContract.Events._ID + " IN (" + TextUtils.join(",", marks.keySet()) + ")";
        try (Cursor c = context.getContentResolver().query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID, CalendarContract.Events.EVENT_COLOR_KEY},
                where, null, null)) {
            while (c != null && c.moveToNext()) {
                int color = colorIn(marks.get(c.getString(0)), c.getString(1));
                if (color != 0) out.put(c.getLong(0), color);
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    static void apply(Context context, List<CalendarEvent> events) {
        Map<Long, Integer> all = all(context);
        if (all.isEmpty()) return;
        for (CalendarEvent ev : events) {
            Integer color = ev.isNotion() ? null : all.get(ev.eventId);
            if (color != null) ev.color = color;
        }
    }

    static void applyToWidget(Context context, List<CalendarWidgetProvider.Event> events) {
        Map<Long, Integer> all = all(context);
        if (all.isEmpty()) return;
        for (CalendarWidgetProvider.Event ev : events) {
            Integer color = TextUtils.isEmpty(ev.notionPageId) ? all.get(ev.eventId) : null;
            if (color != null) ev.color = color;
        }
    }
}
