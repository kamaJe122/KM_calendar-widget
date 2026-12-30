package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Adds up hours, numbers and money of events: shifts, lessons, trips, jobs. */
final class Stats {

    /** One bar: everything with the same title, word, calendar, place or linked Notion page. */
    static final class Group {
        final String name;
        /** For a linked Notion page its id, otherwise the name. */
        final String key;
        int count;
        long minutes;
        double money;
        final Set<Long> days = new HashSet<>();
        final List<CalendarEvent> events = new ArrayList<>();

        Group(String key, String name) {
            this.key = key;
            this.name = name;
        }

        void add(CalendarEvent ev) {
            count++;
            minutes += Stats.minutes(ev);
            money += Stats.money(ev);
            days.add(ev.startEpochDay);
            events.add(ev);
        }
    }

    static final int PER_HOUR = 1;
    static final int PER_TIME = 2;

    /** What the user wants to know about one group: how much it pays, and how many hours a month are allowed. */
    static final class Terms {
        double rate;
        int unit = PER_HOUR;
        int monthlyHours;

        double pay(Group g) {
            return rate * (unit == PER_TIME ? g.count : g.minutes / 60.0);
        }
    }

    static final String BY_TITLE = "title";
    static final String BY_WORD = "word";
    static final String BY_CALENDAR = "calendar";
    static final String BY_PLACE = "place";
    /** Followed by the name of a relation column. */
    static final String BY_LINK = "link:";

    static final int DAY = 0;
    static final int WEEK = 1;
    static final int MONTH = 2;
    static final int YEAR = 3;

    private static final String PREFS = "km_stats";
    private static final String KEY_TERMS = "terms_";
    private static final Pattern MONEY = Pattern.compile(
            "(?:NT\\$|TWD|\\$|＄)\\s*(\\d[\\d,]*(?:\\.\\d+)?)|(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?:元|塊錢|塊)");
    private static final Pattern WORDS = Pattern.compile("[\\s\\p{Punct}　、，。：；！？（）【】「」『』｜～—–·・＋]+");

    private Stats() {
    }

    static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ===================== Range =====================

    /** First and last day of the day, week, month or year around a date. */
    static LocalDate[] range(int period, LocalDate at, boolean mondayFirst) {
        switch (period) {
            case DAY:
                return new LocalDate[]{at, at};
            case WEEK:
                LocalDate first = at.with(TemporalAdjusters.previousOrSame(
                        mondayFirst ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY));
                return new LocalDate[]{first, first.plusDays(6)};
            case YEAR:
                return new LocalDate[]{at.withDayOfYear(1), at.withDayOfYear(at.lengthOfYear())};
            default:
                return new LocalDate[]{at.withDayOfMonth(1), at.withDayOfMonth(at.lengthOfMonth())};
        }
    }

    static LocalDate move(int period, LocalDate at, int by) {
        return period == DAY ? at.plusDays(by) : period == WEEK ? at.plusWeeks(by)
                : period == YEAR ? at.plusYears(by) : at.plusMonths(by);
    }

    static String label(int period, LocalDate at, boolean mondayFirst) {
        LocalDate[] r = range(period, at, mondayFirst);
        switch (period) {
            case DAY:
                return FreeTime.dayLabel(at);
            case WEEK:
                return r[0].getMonthValue() + "/" + r[0].getDayOfMonth() + "–"
                        + r[1].getMonthValue() + "/" + r[1].getDayOfMonth();
            case YEAR:
                return at.getYear() + " 年";
            default:
                return at.getYear() + " 年 " + at.getMonthValue() + " 月";
        }
    }

    /** Events that begin in the range. A night shift counts for the day it starts on, an unsettled time not at all. */
    static List<CalendarEvent> events(Context context, LocalDate first, LocalDate last, String filter) {
        List<CalendarEvent> out = CalendarDataRepository.loadEventsInRange(
                context, first, last, AppPrefs.getAppHiddenCalendars(context));
        String q = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        out.removeIf(ev -> ev.tentative || ev.startEpochDay < first.toEpochDay() || ev.startEpochDay > last.toEpochDay()
                || !q.isEmpty() && !CalendarDataRepository.matches(ev, q));
        return out;
    }

    // ===================== Adding up =====================

    /** An all-day event has no hours of its own. */
    static long minutes(CalendarEvent ev) {
        return ev.allDay || !ev.hasExplicitEnd ? 0 : Math.max(0, ev.endMillis - ev.beginMillis) / 60_000L;
    }

    /** The amount column of a Notion page, or else every "$1,200" and "350 元" in the title and the note. */
    static double money(CalendarEvent ev) {
        if (!Double.isNaN(ev.amount)) return ev.amount;
        return money(ev.title) + money(EventShareHelper.toPlainText(ev.description));
    }

    static double money(String text) {
        if (TextUtils.isEmpty(text)) return 0;
        double sum = 0;
        Matcher m = MONEY.matcher(text);
        while (m.find()) {
            try {
                sum += Double.parseDouble((m.group(1) != null ? m.group(1) : m.group(2)).replace(",", ""));
            } catch (NumberFormatException ignored) {
            }
        }
        return sum;
    }

    static Group total(List<CalendarEvent> events) {
        Group g = new Group("", "");
        for (CalendarEvent ev : events) g.add(ev);
        return g;
    }

    /** The most hours first; without hours, the most often first. */
    static List<Group> group(Context context, List<CalendarEvent> events, String by) {
        Map<String, Group> map = new LinkedHashMap<>();
        for (CalendarEvent ev : events) {
            for (Map.Entry<String, String> e : keys(context, ev, by).entrySet()) {
                map.computeIfAbsent(e.getKey(), k -> new Group(k, e.getValue())).add(ev);
            }
        }
        List<Group> out = new ArrayList<>(map.values());
        if (BY_WORD.equals(by)) {
            // A word that only one title has says no more than the title does.
            out.removeIf(g -> g.count < 2);
        }
        out.sort((a, b) -> a.minutes != b.minutes ? Long.compare(b.minutes, a.minutes)
                : a.count != b.count ? b.count - a.count : a.name.compareTo(b.name));
        return out;
    }

    private static Map<String, String> keys(Context context, CalendarEvent ev, String by) {
        if (by.startsWith(BY_LINK)) {
            Map<String, String> out = new LinkedHashMap<>();
            for (String id : linked(ev, by.substring(BY_LINK.length()))) {
                out.put(id, NotionLinks.remembered(context, id).shownTitle());
            }
            return out;
        }
        if (BY_WORD.equals(by)) {
            Map<String, String> out = new LinkedHashMap<>();
            for (String w : WORDS.split(ev.title)) {
                if (w.codePointCount(0, w.length()) >= 2 && w.matches(".*\\p{L}.*")) out.put(w, w);
            }
            return out;
        }
        String name = BY_CALENDAR.equals(by) ? ev.calendarName : BY_PLACE.equals(by)
                ? ev.location.trim().replaceAll("\\s+", " ") : ev.title.trim();
        return name.isEmpty() ? Collections.<String, String>emptyMap() : Collections.singletonMap(name, name);
    }

    static List<String> linked(CalendarEvent ev, String prop) {
        List<String> out = new ArrayList<>();
        org.json.JSONArray ids = ev.links == null ? null : ev.links.optJSONArray(prop);
        for (int i = 0; ids != null && i < ids.length(); i++) out.add(ids.optString(i));
        return out;
    }

    /** Every relation column that is used by one of these events. */
    static List<String> linkProps(Collection<CalendarEvent> events) {
        Set<String> out = new LinkedHashSet<>();
        for (CalendarEvent ev : events) {
            if (ev.links == null) continue;
            for (Iterator<String> it = ev.links.keys(); it.hasNext(); ) out.add(it.next());
        }
        return new ArrayList<>(out);
    }

    /** Minutes for each day of a week or month, each month of a year; the keys are the first days. */
    static TreeMap<LocalDate, Group> overTime(List<CalendarEvent> events, int period, LocalDate[] range) {
        TreeMap<LocalDate, Group> out = new TreeMap<>();
        for (LocalDate d = range[0]; !d.isAfter(range[1]); d = period == YEAR ? d.plusMonths(1) : d.plusDays(1)) {
            out.put(d, new Group(d.toString(), ""));
        }
        for (CalendarEvent ev : events) {
            Map.Entry<LocalDate, Group> e = out.floorEntry(LocalDate.ofEpochDay(ev.startEpochDay));
            if (e != null) e.getValue().add(ev);
        }
        return out;
    }

    static String hours(long minutes) {
        if (minutes == 0) return "0 小時";
        if (minutes < 60) return minutes + " 分";
        double h = minutes / 60.0;
        return (minutes % 60 == 0 ? String.valueOf(minutes / 60) : String.format(Locale.US, "%.1f", h)) + " 小時";
    }

    static String dollars(double amount) {
        return (Math.round(amount) < 0 ? "-$" : "$") + String.format(Locale.US, "%,d", Math.abs(Math.round(amount)));
    }

    // ===================== Pay and limits =====================

    static Terms terms(Context context, String by, String key) {
        Terms t = new Terms();
        String[] p = sp(context).getString(KEY_TERMS + by + "|" + key, "").split(",");
        if (p.length == 3) {
            t.rate = Double.parseDouble(p[0]);
            t.unit = Integer.parseInt(p[1]);
            t.monthlyHours = Integer.parseInt(p[2]);
        }
        return t;
    }

    static void setTerms(Context context, String by, String key, Terms t) {
        String k = KEY_TERMS + by + "|" + key;
        if (t.rate <= 0 && t.monthlyHours <= 0) sp(context).edit().remove(k).apply();
        else sp(context).edit().putString(k, t.rate + "," + t.unit + "," + t.monthlyHours).apply();
    }

    static double pay(Context context, String by, List<Group> groups) {
        double sum = 0;
        for (Group g : groups) sum += terms(context, by, g.key).pay(g);
        return sum;
    }

    /** Tells the user once when the planned hours of a month come near a limit, and once when they pass it. */
    static void checkLimits(Context context) {
        SharedPreferences sp = sp(context);
        LocalDate today = LocalDate.now();
        List<CalendarEvent> month = null;
        for (String k : sp.getAll().keySet()) {
            if (!k.startsWith(KEY_TERMS)) continue;
            int bar = k.indexOf('|');
            String by = k.substring(KEY_TERMS.length(), bar);
            String key = k.substring(bar + 1);
            int limit = terms(context, by, key).monthlyHours;
            if (limit <= 0) continue;
            if (month == null) {
                LocalDate[] r = range(MONTH, today, true);
                month = events(context, r[0], r[1], "");
            }
            for (Group g : group(context, month, by)) {
                if (!g.key.equals(key)) continue;
                int level = g.minutes >= limit * 60L ? 100 : g.minutes >= limit * 54L ? 90 : 0;
                String told = "told_" + by + "|" + key;
                String now = today.getYear() * 100 + today.getMonthValue() + ":" + level;
                String before = sp.getString(told, "");
                boolean sameMonth = before.startsWith(now.substring(0, 7));
                int last = sameMonth ? Integer.parseInt(before.substring(7)) : 0;
                if (level > last) {
                    EventReminderManager.postPlain(context, k.hashCode(),
                            (level == 100 ? "工時滿了：「" : "工時快滿了：「") + g.name + "」這個月排了 " + hours(g.minutes),
                            "你設的上限是 " + limit + " 小時。側邊欄 → 統計 可以看明細。");
                }
                if (level != last || !sameMonth) sp.edit().putString(told, now).apply();
            }
        }
    }
}
