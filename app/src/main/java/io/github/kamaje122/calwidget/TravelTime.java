package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 車程時間: how long the way to an event takes, and how long before leaving to say so.
 * Kept on this phone, except that a Notion event can have the minutes in a column of its own.
 */
final class TravelTime {

    private static final String PREFS = "km_travel";
    private static final String KEY_EVENT = "e_";
    /** The last travel time used for an address, offered again for the next event there. */
    private static final String KEY_PLACE = "p_";
    private static final String KEY_EARLY = "early";
    private static final String NO_REMINDER = "-";
    static final int MAX = 12 * 60;
    static final int MAX_REMINDERS = 2;

    /** Switched off here, also when the Notion page has a travel time. */
    static final TravelTime OFF = new TravelTime(0, "", 0);

    final int travel;
    /** Where the way was looked up from; empty when the user filled in the minutes. */
    final String from;
    /** How it was looked up, an index in {@link Routes#MODES}. */
    final int mode;
    /** Minutes before leaving at which to remind, the longest first; empty for no reminder. Never written to. */
    final int[] early;

    TravelTime(int travel, String from, int mode, int... early) {
        this.travel = Math.max(0, Math.min(MAX, travel));
        this.from = from;
        this.mode = from.isEmpty() ? 0 : Math.max(0, Math.min(Routes.MODES.length - 1, mode));
        this.early = Arrays.stream(early).map(m -> -Math.max(0, Math.min(MAX, m))).distinct().sorted()
                .limit(MAX_REMINDERS).map(m -> -m).toArray();
    }

    /** False when the user filled in the minutes, or Notion has them. */
    boolean isLookedUp() {
        return !from.isEmpty();
    }

    long leaveAt(long beginMillis) {
        return beginMillis - travel * 60_000L;
    }

    /** "開車 35 分", or "車程 30 分" when nobody knows how. */
    String name() {
        return (isLookedUp() ? Routes.MODE_NAMES[mode] : "車程") + " " + minutes(travel);
    }

    /** "13:25 出發 · 開車 35 分" */
    String describe(long beginMillis, ZoneId zone) {
        return describe(beginMillis, beginMillis, zone);
    }

    /** The same for somebody who looks at the day of {@code seenAt}. */
    String describe(long seenAt, long beginMillis, ZoneId zone) {
        return clock(leaveAt(beginMillis), seenAt, zone) + " 出發 · " + name();
    }

    /** "13:25 出發 · 35 分", next to an icon that says how. */
    String describeShort(long beginMillis, ZoneId zone) {
        return leaveText(beginMillis, zone) + " 出發 · " + minutes(travel);
    }

    /** "13:25", or "前一天 23:45" */
    private String leaveText(long beginMillis, ZoneId zone) {
        return clock(leaveAt(beginMillis), beginMillis, zone);
    }

    static String clock(long at, long beginMillis, ZoneId zone) {
        boolean sameDay = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
                .equals(java.time.Instant.ofEpochMilli(beginMillis).atZone(zone).toLocalDate());
        return (sameDay ? "" : "前一天 ") + CalendarEvent.formatHm(at, zone);
    }

    /** "13:25 出發 · 13:10 提醒" */
    String times(long beginMillis, ZoneId zone) {
        StringBuilder sb = new StringBuilder();
        for (int m : early) {
            sb.append(sb.length() == 0 ? "" : "、").append(clock(leaveAt(beginMillis) - m * 60_000L, beginMillis, zone));
        }
        return leaveText(beginMillis, zone) + " 出發 · " + (sb.length() == 0 ? "不提醒" : sb + " 提醒");
    }

    static String minutes(int m) {
        return m >= 60 ? m / 60 + " 小時" + (m % 60 == 0 ? "" : " " + m % 60 + " 分") : m + " 分";
    }

    // ---- How it is kept: "minutes,reminders", and ",mode,from" when it was looked up

    private String write() {
        return travel + "," + write(early) + (from.isEmpty() ? "" : "," + mode + "," + from);
    }

    private static String write(int[] early) {
        if (early.length == 0) return NO_REMINDER;
        StringBuilder sb = new StringBuilder();
        for (int m : early) sb.append(sb.length() == 0 ? "" : "+").append(m);
        return sb.toString();
    }

    private static int[] readEarly(String s) {
        return s.equals(NO_REMINDER) ? new int[0]
                : Arrays.stream(s.split("\\+")).mapToInt(Integer::parseInt).toArray();
    }

    /** Before 3.39 the second number was the time to get ready. That much earlier the reminder still comes. */
    private static TravelTime read(String s) {
        String[] p = s.split(",", 4);
        int travel = Integer.parseInt(p[0]);
        int[] early = readEarly(p[1]);
        if (travel == 0) {
            // Only the time to get ready was filled in: that is when to leave.
            return early.length == 0 || early[0] == 0 ? OFF : new TravelTime(early[0], "", 0, 0);
        }
        return p.length < 4 ? new TravelTime(travel, "", 0, early)
                : new TravelTime(travel, p[3], Integer.parseInt(p[2]), early);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TravelTime && write().equals(((TravelTime) o).write());
    }

    @Override
    public int hashCode() {
        return write().hashCode();
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static TravelTime of(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        return of(context, ev, meta != null && meta.originalId > 0L ? String.valueOf(meta.originalId) : null);
    }

    /**
     * What was set here for the event, otherwise the travel time in its Notion page, otherwise null.
     *
     * @param seriesId the series a changed occurrence belongs to, or null
     */
    static TravelTime of(Context context, CalendarEvent ev, String seriesId) {
        String saved = sp(context).getString(KEY_EVENT + RecentEdits.keyOf(ev), null);
        if (saved == null && seriesId != null) saved = sp(context).getString(KEY_EVENT + "G:" + seriesId, null);
        int notion = Features.on(context, Features.TRAVEL_NOTION) ? ev.travelMinutes : 0;
        if (saved != null) {
            TravelTime t = read(saved);
            // Changed in Notion since: the newer way there counts, the reminders stay.
            return notion > 0 && notion != t.travel && t.travel > 0
                    ? new TravelTime(notion, t.from, t.mode, t.early) : t;
        }
        return notion > 0 ? new TravelTime(notion, "", 0, 0) : null;
    }

    /** Tells the events how long the way to them takes. */
    static void apply(Context context, List<CalendarEvent> events) {
        if (!Features.on(context, Features.TRAVEL)) return;
        Map<String, String> occurrences = null;
        boolean any = false;
        for (String k : sp(context).getAll().keySet()) any |= k.startsWith(KEY_EVENT);
        for (CalendarEvent ev : events) {
            if (ev.allDay || !any && ev.travelMinutes <= 0) continue;
            if (occurrences == null) occurrences = occurrences(context);
            TravelTime t = of(context, ev, occurrences.get(String.valueOf(ev.eventId)));
            ev.way = t != null && t.travel > 0 ? t : null;
        }
    }

    /** The same for the rows of the list widget. */
    static void applyToWidget(Context context, List<CalendarWidgetProvider.Event> events) {
        List<CalendarEvent> same = new java.util.ArrayList<>();
        for (CalendarWidgetProvider.Event w : events) {
            CalendarEvent ev = new CalendarEvent();
            ev.eventId = w.eventId;
            ev.notionPageId = w.notionPageId;
            ev.sourceKey = w.sourceKey;
            ev.allDay = w.allDay;
            ev.travelMinutes = w.travelMinutes;
            same.add(ev);
        }
        apply(context, same);
        for (int i = 0; i < same.size(); i++) events.get(i).way = same.get(i).way;
    }

    /** Changed occurrences of the series that have a travel time: event id to series id. */
    private static Map<String, String> occurrences(Context context) {
        List<String> series = new java.util.ArrayList<>();
        for (String k : sp(context).getAll().keySet()) {
            if (k.startsWith(KEY_EVENT + "G:")) series.add(k.substring(KEY_EVENT.length() + 2));
        }
        return EventAlarmManager.loadExceptionIds(context, series);
    }

    /** @param place null when it is not known, such as for a copy that keeps the one of the original */
    static void set(Context context, String key, TravelTime t, String place) {
        SharedPreferences.Editor e = sp(context).edit();
        if (t == null) e.remove(KEY_EVENT + key);
        else e.putString(KEY_EVENT + key, t.write());
        String where = place == null ? "" : Conflicts.normal(place);
        if (t != null && t.travel > 0 && !where.isEmpty()) e.putInt(KEY_PLACE + where, t.travel);
        e.apply();
    }

    /** Minutes to the place the last time, or 0. */
    static int lastTimeTo(Context context, String place) {
        String where = Conflicts.normal(place);
        return where.isEmpty() ? 0 : sp(context).getInt(KEY_PLACE + where, 0);
    }

    /** The reminders chosen last, offered for the next event. */
    static int[] usualReminders(Context context) {
        return readEarly(sp(context).getString(KEY_EARLY, "15"));
    }

    static void rememberReminders(Context context, int[] early) {
        // "Not at all" is a choice for one event, not for all that follow.
        if (early.length > 0) sp(context).edit().putString(KEY_EARLY, write(early)).apply();
    }
}
