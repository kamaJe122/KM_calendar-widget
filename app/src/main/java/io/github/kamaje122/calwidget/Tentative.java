package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.CalendarContract.Events;
import android.text.TextUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「暫定」: events whose time is not settled. The mark is a part of the title, so Google, Notion and other people
 * see it, too, and it can be typed anywhere. Several candidate times belong together only when they were filled in
 * together in one form: this phone remembers that, and an equal name never counts.
 */
final class Tentative {

    static final String MARK = "(暫定)";
    /** More than anybody can tell apart in a calendar. */
    static final int MAX_CANDIDATES = 10;

    private static final Pattern FIND = Pattern.compile("[\\s　]*[(（][\\s　]*暫定[\\s　]*[)）][\\s　]*");

    /** Excluded from backup (see data_extraction_rules.xml): event ids differ between devices. */
    private static final String PREFS = "km_tentative";
    private static final String KEY_GROUP = "g_";
    /** Reminders that are kept back until the time is settled, so that Google does not ring either. */
    private static final String KEY_HELD = "r_";

    private Tentative() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isOn(Context context) {
        return Features.on(context, Features.TENTATIVE);
    }

    // ===================== The mark in the title =====================

    static boolean has(String title) {
        return title != null && title.contains("暫定") && FIND.matcher(title).find();
    }

    /** The title once the time is settled. */
    static String strip(String title) {
        if (!has(title)) return title == null ? "" : title.trim();
        Matcher m = FIND.matcher(title);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String found = m.group();
            boolean spaced = !found.trim().equals(found) || found.startsWith("　") || found.endsWith("　");
            m.appendReplacement(out, spaced ? " " : "");
        }
        return m.appendTail(out).toString().trim();
    }

    static String add(String title) {
        return strip(title) + MARK;
    }

    /** For a narrow place: the mark goes on a line of its own instead of being torn apart. */
    static String onOwnLine(String title) {
        Matcher m = FIND.matcher(title);
        if (!m.find() || m.start() == 0) return title;
        return title.substring(0, m.start()) + "\n" + title.substring(m.start()).trim();
    }

    /** 「1／3」 */
    static String number(int index, int count) {
        return index + "／" + count;
    }

    // ===================== On the calendar =====================

    static void apply(Context context, List<CalendarEvent> events) {
        if (!isOn(context)) return;
        Set<String> marked = new HashSet<>();
        for (CalendarEvent ev : events) {
            ev.tentative = has(ev.title);
            if (ev.tentative) marked.add(RecentEdits.keyOf(ev));
        }
        Map<String, int[]> places = places(context, marked);
        if (places.isEmpty()) return;
        for (CalendarEvent ev : events) {
            int[] at = ev.tentative ? places.get(RecentEdits.keyOf(ev)) : null;
            if (at == null) continue;
            ev.holdIndex = at[0];
            ev.holdCount = at[1];
        }
    }

    /** The rows of the list widgets, whose text is already there. */
    static void applyToWidget(Context context, List<CalendarWidgetProvider.Event> events) {
        if (!isOn(context)) return;
        Set<String> marked = new HashSet<>();
        for (CalendarWidgetProvider.Event ev : events) {
            ev.tentative = has(ev.title);
            if (ev.tentative) marked.add(keyOf(ev));
        }
        Map<String, int[]> places = places(context, marked);
        for (CalendarWidgetProvider.Event ev : events) {
            int[] at = ev.tentative ? places.get(keyOf(ev)) : null;
            if (at == null) continue;
            int time = ev.subtitle.indexOf(" · ");
            if (time < 0) time = ev.subtitle.length();
            ev.subtitle = ev.subtitle.substring(0, time) + " · " + number(at[0], at[1]) + ev.subtitle.substring(time);
        }
    }

    private static String keyOf(CalendarWidgetProvider.Event ev) {
        return TextUtils.isEmpty(ev.notionPageId) ? EventAlarmManager.systemKey(ev.eventId)
                : EventAlarmManager.notionKey(ev.notionPageId);
    }

    /** Which candidate of how many each event is; events that stand alone are left out. */
    private static Map<String, int[]> places(Context context, Set<String> marked) {
        Map<String, int[]> out = new HashMap<>();
        if (marked.isEmpty()) return out;
        SharedPreferences sp = sp(context);
        Set<String> wanted = new HashSet<>();
        for (String key : marked) {
            String group = sp.getString(KEY_GROUP + key, "");
            if (!group.isEmpty()) wanted.add(group);
        }
        if (wanted.isEmpty()) return out;
        for (List<CalendarEvent> group : living(context, wanted).values()) {
            for (int i = 0; group.size() > 1 && i < group.size(); i++) {
                out.put(RecentEdits.keyOf(group.get(i)), new int[]{i + 1, group.size()});
            }
        }
        return out;
    }

    /** Every member that still exists and still has the mark, in the order of their times. */
    private static Map<String, List<CalendarEvent>> living(Context context, Set<String> groups) {
        Map<String, String> groupOf = new HashMap<>();
        for (Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            if (e.getKey().startsWith(KEY_GROUP) && groups.contains(String.valueOf(e.getValue()))) {
                groupOf.put(e.getKey().substring(KEY_GROUP.length()), String.valueOf(e.getValue()));
            }
        }
        List<CalendarEvent> members = load(context, groupOf.keySet());
        members.removeIf(ev -> !has(ev.title));
        UndoDelete.removeHidden(members);
        members.sort(Comparator.comparingLong(Tentative::order));
        Map<String, List<CalendarEvent>> out = new HashMap<>();
        for (CalendarEvent ev : members) {
            String group = groupOf.get(RecentEdits.keyOf(ev));
            if (group != null) out.computeIfAbsent(group, g -> new ArrayList<>()).add(ev);
        }
        return out;
    }

    private static long order(CalendarEvent ev) {
        return ev.allDay ? LocalDate.ofEpochDay(ev.startEpochDay).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli() : ev.beginMillis;
    }

    private static List<CalendarEvent> load(Context context, Collection<String> keys) {
        List<String> rows = new ArrayList<>();
        Set<String> pages = new HashSet<>();
        for (String key : keys) {
            if (key.startsWith("G:")) rows.add(key.substring(2));
            else pages.add(key.substring(2));
        }
        List<CalendarEvent> out = loadRows(context, rows);
        if (out == null) out = new ArrayList<>();
        if (!pages.isEmpty()) out.addAll(NotionManager.cachedEvents(context, pages));
        return out;
    }

    /** Null when the phone's calendar could not be read. */
    private static List<CalendarEvent> loadRows(Context context, List<String> ids) {
        List<CalendarEvent> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        if (!CalendarDataRepository.hasReadPermission(context)) return null;
        ZoneId zone = ZoneId.systemDefault();
        try (Cursor c = context.getContentResolver().query(Events.CONTENT_URI, new String[]{
                        Events._ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.ALL_DAY, Events.CALENDAR_ID,
                        Events.DELETED},
                Events._ID + " IN (" + String.join(",", ids) + ")", null, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                if (c.getInt(6) != 0) continue;
                CalendarEvent ev = new CalendarEvent();
                ev.eventId = c.getLong(0);
                ev.title = c.isNull(1) ? "" : c.getString(1);
                ev.beginMillis = c.getLong(2);
                ev.endMillis = Math.max(ev.beginMillis, c.getLong(3));
                ev.allDay = c.getInt(4) != 0;
                ev.sourceKey = String.valueOf(c.getLong(5));
                ev.orderKey = ev.sourceKey;
                ev.hasExplicitEnd = ev.endMillis > ev.beginMillis;
                long last = Math.max(ev.beginMillis, ev.endMillis - 1L);
                ev.startEpochDay = ev.allDay ? Math.floorDiv(ev.beginMillis, 86_400_000L) : epochDay(ev.beginMillis, zone);
                ev.endEpochDay = ev.allDay ? Math.floorDiv(last, 86_400_000L) : epochDay(last, zone);
                out.add(ev);
            }
        } catch (RuntimeException e) {
            return null;
        }
        return out;
    }

    private static long epochDay(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toEpochDay();
    }

    // ===================== Which candidates belong together =====================

    static String newGroup() {
        return UUID.randomUUID().toString();
    }

    /** "" for an event that stands alone. */
    static String groupOf(Context context, String key) {
        return sp(context).getString(KEY_GROUP + key, "");
    }

    static void join(Context context, String key, String group) {
        if (!group.isEmpty()) sp(context).edit().putString(KEY_GROUP + key, group).apply();
    }

    /** The other candidates of the same form. Reads the calendar when there are any. */
    static List<CalendarEvent> siblings(Context context, String key) {
        String group = groupOf(context, key);
        if (group.isEmpty() || !isOn(context)) return Collections.emptyList();
        List<CalendarEvent> out = new ArrayList<>(living(context, Collections.singleton(group))
                .getOrDefault(group, Collections.emptyList()));
        out.removeIf(ev -> RecentEdits.keyOf(ev).equals(key));
        return out;
    }

    /** The event is settled or gone. */
    static void forget(Context context, String key) {
        sp(context).edit().remove(KEY_GROUP + key).remove(KEY_HELD + key).apply();
    }

    static void leaveGroup(Context context, String key) {
        sp(context).edit().remove(KEY_GROUP + key).apply();
    }

    // ===================== Reminders of Google events =====================

    /** Whether the reminders of an event with this title wait on the phone instead of going to Google. */
    static boolean holdsReminders(Context context, String title, boolean repeats) {
        return !repeats && has(title) && isOn(context);
    }

    /** Null when nothing is kept back for this event. */
    static List<Integer> held(Context context, String key) {
        String saved = sp(context).getString(KEY_HELD + key, null);
        if (saved == null) return null;
        List<Integer> out = new ArrayList<>();
        for (String minutes : saved.split(",")) {
            if (!minutes.isEmpty()) out.add(Integer.parseInt(minutes));
        }
        return out;
    }

    /** @param minutes empty to keep nothing back */
    static void hold(Context context, String key, List<Integer> minutes) {
        SharedPreferences.Editor e = sp(context).edit();
        if (minutes.isEmpty()) e.remove(KEY_HELD + key);
        else e.putString(KEY_HELD + key, TextUtils.join(",", minutes));
        e.apply();
    }

    /** Takes the reminders out of Google's event and keeps them on the phone. */
    static void holdRows(Context context, long eventId, List<Integer> minutes) {
        hold(context, EventAlarmManager.systemKey(eventId), minutes);
        if (!CalendarDataRepository.loadEventReminders(context, eventId).isEmpty()) {
            CalendarDataRepository.saveEventReminders(context, eventId, Collections.emptyList());
        }
    }

    /**
     * Gives back the reminders of every event that is settled by now, wherever the mark was taken out.
     * Not for the main thread.
     */
    static void release(Context context) {
        List<String> ids = new ArrayList<>();
        for (String key : sp(context).getAll().keySet()) {
            if (key.startsWith(KEY_HELD + "G:")) ids.add(key.substring(KEY_HELD.length() + 2));
        }
        if (ids.isEmpty() || !CalendarDataRepository.hasWritePermission(context)) return;
        List<CalendarEvent> rows = loadRows(context, ids);
        if (rows == null) return;
        boolean on = isOn(context);
        for (CalendarEvent ev : rows) {
            ids.remove(String.valueOf(ev.eventId));
            if (!on || !has(ev.title)) releaseOne(context, ev.eventId);
        }
        for (String id : ids) forget(context, "G:" + id); // deleted
    }

    static void releaseOne(Context context, long eventId) {
        String key = EventAlarmManager.systemKey(eventId);
        List<Integer> minutes = held(context, key);
        if (minutes == null) return;
        if (CalendarDataRepository.saveEventReminders(context, eventId, minutes)) {
            hold(context, key, Collections.emptyList());
        }
    }
}
