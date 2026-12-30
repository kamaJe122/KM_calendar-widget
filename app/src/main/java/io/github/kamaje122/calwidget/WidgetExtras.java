package io.github.kamaje122.calwidget;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What the user can add on top of the agenda of a 5×2 widget: today in big letters, a countdown to the next event,
 * the time in another city, and one line for each member of the family. Everything is off until it is switched on.
 */
final class WidgetExtras {

    /** All settings of one widget. */
    static final class Setup {
        boolean big;
        boolean countdown;
        /** Only count down to events with this word in the title; empty = any event. */
        String countdownWord = "";
        /** A time zone id, or "" for no second clock. */
        String city = "";
        /** Names or words, one line for each. */
        List<String> people = new ArrayList<>();
    }

    static final String[][] CITIES = {
            {"東京", "Asia/Tokyo"}, {"首爾", "Asia/Seoul"}, {"香港", "Asia/Hong_Kong"}, {"新加坡", "Asia/Singapore"},
            {"曼谷", "Asia/Bangkok"}, {"杜拜", "Asia/Dubai"}, {"伊斯坦堡", "Europe/Istanbul"}, {"巴黎", "Europe/Paris"},
            {"倫敦", "Europe/London"}, {"紐約", "America/New_York"}, {"芝加哥", "America/Chicago"},
            {"洛杉磯", "America/Los_Angeles"}, {"溫哥華", "America/Vancouver"}, {"雪梨", "Australia/Sydney"},
            {"奧克蘭", "Pacific/Auckland"}, {"台北", "Asia/Taipei"}};

    private static final String PREFS = "km_widget_extras";
    private static final String[] WEEK = {"週一", "週二", "週三", "週四", "週五", "週六", "週日"};
    private static final long COUNTDOWN_AHEAD_MS = 48L * 3_600_000L;

    private WidgetExtras() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Setup load(Context context, int widgetId) {
        SharedPreferences sp = sp(context);
        Setup s = new Setup();
        s.big = sp.getBoolean("big_" + widgetId, false);
        s.countdown = sp.getBoolean("countdown_" + widgetId, false);
        s.countdownWord = sp.getString("word_" + widgetId, "");
        s.city = sp.getString("city_" + widgetId, "");
        s.people = split(sp.getString("people_" + widgetId, ""));
        return s;
    }

    static void save(Context context, int widgetId, Setup s) {
        sp(context).edit().putBoolean("big_" + widgetId, s.big).putBoolean("countdown_" + widgetId, s.countdown)
                .putString("word_" + widgetId, s.countdownWord).putString("city_" + widgetId, s.city)
                .putString("people_" + widgetId, String.join("、", s.people)).apply();
    }

    static void forget(Context context, int widgetId) {
        sp(context).edit().remove("big_" + widgetId).remove("countdown_" + widgetId).remove("word_" + widgetId)
                .remove("city_" + widgetId).remove("people_" + widgetId).apply();
    }

    static void copy(Context context, int from, int to) {
        if (from != to) save(context, to, load(context, from));
    }

    static List<String> split(String names) {
        List<String> out = new ArrayList<>();
        for (String n : names.split("[、,，;；\\n]+")) {
            String t = n.trim();
            if (!t.isEmpty() && !out.contains(t) && out.size() < 6) out.add(t);
        }
        return out;
    }

    static String cityName(String zone) {
        for (String[] c : CITIES) if (c[1].equals(zone)) return c[0];
        return ZoneId.of(zone).getDisplayName(TextStyle.SHORT, Locale.TAIWAN);
    }

    // ===================== On the widget =====================

    /** @param besideAdd whether they begin at the very top, where the add button is */
    static void apply(Context context, RemoteViews views, int widgetId, LocalDate selected, LocalDate today,
                      ZoneId zone, PendingIntent openDay, boolean besideAdd) {
        Setup s = load(context, widgetId);
        views.setViewVisibility(R.id.extra_big, s.big ? View.VISIBLE : View.GONE);
        if (s.big) {
            List<CalendarWidgetProvider.Event> day =
                    CalendarWidgetProvider.loadEvents(context, widgetId, selected, zone, false);
            views.setTextViewText(R.id.extra_big, bigLine(context, day, selected, today, zone));
            views.setOnClickPendingIntent(R.id.extra_big, openDay);
        }
        CalendarWidgetProvider.Event next = s.countdown ? next(context, widgetId, s.countdownWord, today, zone) : null;
        views.setViewVisibility(R.id.extra_countdown, next == null ? View.GONE : View.VISIBLE);
        if (next != null) {
            long now = System.currentTimeMillis();
            views.setTextViewText(R.id.extra_countdown_title, TitleRules.shown(next.badge, next.title) + " 還有");
            views.setChronometer(R.id.extra_countdown_time,
                    SystemClock.elapsedRealtime() + next.begin - now, null, true);
            views.setChronometerCountDown(R.id.extra_countdown_time, true);
            views.setColor(R.id.extra_countdown_time, "setTextColor",
                    AppPrefs.isMonochromeMode(context) ? R.color.text_primary : R.color.accent);
            views.setOnClickPendingIntent(R.id.extra_countdown, openDay);
        }
        views.setViewVisibility(R.id.extra_clocks, s.city.isEmpty() ? View.GONE : View.VISIBLE);
        if (!s.city.isEmpty()) {
            views.setTextViewText(R.id.extra_clock_here_name, "這裡");
            views.setTextViewText(R.id.extra_clock_there_name, cityName(s.city));
            views.setString(R.id.extra_clock_there, "setTimeZone", s.city);
        }
        float density = context.getResources().getDisplayMetrics().density;
        boolean first = besideAdd;
        for (int[] line : new int[][]{{R.id.extra_big, s.big ? 1 : 0}, {R.id.extra_countdown, next == null ? 0 : 1},
                {R.id.extra_clocks, s.city.isEmpty() ? 0 : 1}}) {
            views.setViewPadding(line[0], 0, 0, first && line[1] == 1 ? Math.round(28 * density) : 0,
                    Math.round(5 * density));
            if (line[1] == 1) first = false;
        }
    }

    /** 今天：夜哨 19:00. The shift or the all-day event of the day, otherwise its first event. */
    static String bigLine(Context context, List<CalendarWidgetProvider.Event> day, LocalDate selected,
                          LocalDate today, ZoneId zone) {
        String head = selected.equals(today) ? "今天" : selected.equals(today.plusDays(1)) ? "明天"
                : WEEK[selected.getDayOfWeek().getValue() - 1];
        CalendarWidgetProvider.Event main = null;
        List<EventTemplates.Template> shifts = EventTemplates.load(context);
        for (CalendarWidgetProvider.Event ev : day) {
            // What began yesterday is not today's shift.
            if (ev.startEpochDay != selected.toEpochDay() && !ev.allDay) continue;
            boolean shift = shifts.stream().anyMatch(t -> ev.title.trim().equalsIgnoreCase(t.eventTitle()));
            if (shift) {
                main = ev;
                break;
            }
            if (main == null || main.allDay && !ev.allDay && !isDayOff(main.title)) main = ev;
        }
        if (main == null) return head + "：沒有行程";
        return head + "：" + TitleRules.shown(main.badge, main.title)
                + (main.allDay ? "" : " " + CalendarWidgetProvider.hm(main.begin, zone));
    }

    private static boolean isDayOff(String title) {
        return Arrays.asList("OFF", "休", "休假", "休息", "放假").contains(title.trim().toUpperCase(Locale.ROOT));
    }

    static CalendarWidgetProvider.Event next(Context context, int widgetId, String word, LocalDate today, ZoneId zone) {
        long now = System.currentTimeMillis();
        String q = word.trim().toLowerCase(Locale.ROOT);
        CalendarWidgetProvider.Event best = null;
        for (int i = 0; i <= 2; i++) {
            for (CalendarWidgetProvider.Event ev :
                    CalendarWidgetProvider.loadEvents(context, widgetId, today.plusDays(i), zone, false)) {
                if (ev.allDay || ev.begin <= now || ev.begin - now > COUNTDOWN_AHEAD_MS
                        || !ev.title.toLowerCase(Locale.ROOT).contains(q)) continue;
                if (best == null || ev.begin < best.begin) best = ev;
            }
            if (best != null) return best;
        }
        return null;
    }

    /** The next event of one person on this day, or null when there is none left. */
    static CalendarWidgetProvider.Event nextOf(List<CalendarWidgetProvider.Event> day, String person, long now) {
        String p = person.toLowerCase(Locale.ROOT);
        CalendarWidgetProvider.Event allDay = null;
        for (CalendarWidgetProvider.Event ev : day) {
            if (!ev.title.toLowerCase(Locale.ROOT).contains(p)
                    && !(ev.calendarName != null && ev.calendarName.toLowerCase(Locale.ROOT).contains(p))) continue;
            if (ev.allDay) {
                if (allDay == null) allDay = ev;
            } else if (ev.end > now) {
                return ev;
            }
        }
        return allDay;
    }

    /** One row for each member of the family: what they still have on this day. */
    static List<RemoteViews> people(Context context, int widgetId, LocalDate selected, LocalDate today,
                                    ZoneId zone, boolean mono, boolean dark) {
        List<RemoteViews> out = new ArrayList<>();
        List<String> names = load(context, widgetId).people;
        if (names.isEmpty()) return out;
        List<CalendarWidgetProvider.Event> day =
                CalendarWidgetProvider.loadEvents(context, widgetId, selected, zone, false);
        for (String name : names) {
            CalendarWidgetProvider.Event ev = nextOf(day, name, selected.equals(today) ? System.currentTimeMillis() : 0L);
            RemoteViews row = CalendarWidgetProvider.eventRow(context);
            FrostedColor.bar(row, R.id.item_bar, mono ? (dark ? 0xFFFFFFFF : 0xFF111111)
                    : ev == null ? 0xFF9E9B93 : ev.color | 0xFF000000, ev != null && ev.tentative);
            String icon = ev == null || ev.badge.isEmpty() ? TitleRules.iconFor(context, name) : ev.badge;
            row.setTextViewText(R.id.item_title, TitleRules.shown(icon, name));
            row.setTextViewText(R.id.item_time, ev == null ? (selected.equals(today) ? "今天沒有行程了" : "沒有行程")
                    : (ev.allDay ? "全天" : CalendarWidgetProvider.hm(ev.begin, zone)) + "　" + ev.title);
            row.setOnClickFillInIntent(R.id.item_root, new Intent()
                    .putExtra(OpenActivity.EXTRA_EPOCH_DAY, selected.toEpochDay())
                    .putExtra(OpenActivity.EXTRA_DAY_MILLIS, selected.atStartOfDay(zone).toInstant().toEpochMilli()));
            out.add(row);
        }
        return out;
    }

    /** When a count-down reaches zero and has to move on to the following event; Long.MAX_VALUE if never. */
    static long nextChange(Context context, int[] widgetIds) {
        long soonest = Long.MAX_VALUE;
        ZoneId zone = ZoneId.systemDefault();
        for (int id : widgetIds) {
            Setup s = load(context, id);
            if (!s.countdown) continue;
            CalendarWidgetProvider.Event next = next(context, id, s.countdownWord, LocalDate.now(zone), zone);
            if (next != null) soonest = Math.min(soonest, next.begin);
        }
        return soonest;
    }
}
