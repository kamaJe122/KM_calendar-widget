package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The gaps between events, as something to send to a client or to compare with somebody else's gaps. */
final class FreeTime {

    static final class Span {
        final long begin;
        final long end;

        Span(long begin, long end) {
            this.begin = begin;
            this.end = end;
        }

        long minutes() {
            return (end - begin) / 60_000L;
        }
    }

    /** What the user last asked for; kept on the phone. */
    static final class Wish {
        int days = 7;
        /** Minutes after midnight. */
        int from = 9 * 60;
        int to = 18 * 60;
        int length = 60;
        int gap;
        boolean weekends = true;
        boolean allDayBusy;
        /** Calendars that do not count. */
        Set<String> ignored = new HashSet<>();
    }

    private static final String PREFS = "km_free_time";
    private static final String[] WEEK = {"一", "二", "三", "四", "五", "六", "日"};
    private static final Pattern DATE = Pattern.compile("(?:(\\d{4})[/年.-])?(\\d{1,2})[/月.-](\\d{1,2})日?");
    private static final Pattern RANGE = Pattern.compile(
            "(\\d{1,2})[:：](\\d{2})\\s*(?:–|—|-|－|~|～|→|到|至)\\s*(\\d{1,2})[:：](\\d{2})");

    private FreeTime() {
    }

    static Wish wish(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Wish w = new Wish();
        w.days = sp.getInt("days", w.days);
        w.from = sp.getInt("from", w.from);
        w.to = sp.getInt("to", w.to);
        w.length = sp.getInt("length", w.length);
        w.gap = sp.getInt("gap", w.gap);
        w.weekends = sp.getBoolean("weekends", w.weekends);
        w.allDayBusy = sp.getBoolean("allDayBusy", w.allDayBusy);
        w.ignored = new HashSet<>(sp.getStringSet("ignored", AppPrefs.getAppHiddenCalendars(context)));
        return w;
    }

    static void save(Context context, Wish w) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("days", w.days).putInt("from", w.from).putInt("to", w.to).putInt("length", w.length)
                .putInt("gap", w.gap).putBoolean("weekends", w.weekends).putBoolean("allDayBusy", w.allDayBusy)
                .putStringSet("ignored", w.ignored).apply();
    }

    static List<Span> find(Context context, Wish w, LocalDate first) {
        // One day more on each side: a night shift may reach into the first morning.
        List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                context, first.minusDays(1), first.plusDays(w.days), w.ignored);
        return find(events, w, first, ZoneId.systemDefault(), System.currentTimeMillis());
    }

    static List<Span> find(List<CalendarEvent> events, Wish w, LocalDate first, ZoneId zone, long now) {
        List<Span> out = new ArrayList<>();
        long quarter = 15 * 60_000L;
        long earliest = (now + quarter - 1) / quarter * quarter;
        for (int i = 0; i < w.days; i++) {
            LocalDate day = first.plusDays(i);
            if (!w.weekends && (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY)) {
                continue;
            }
            long open = day.atStartOfDay().plusMinutes(w.from).atZone(zone).toInstant().toEpochMilli();
            long close = day.atStartOfDay().plusMinutes(w.to > w.from ? w.to : w.to + 1440)
                    .atZone(zone).toInstant().toEpochMilli();
            List<Span> busy = new ArrayList<>();
            boolean off = false;
            for (CalendarEvent ev : events) {
                if (ev.allDay) {
                    off |= w.allDayBusy && ev.occursOn(day.toEpochDay());
                } else {
                    for (long[] part : EndsOnly.parts(ev)) {
                        busy.add(new Span(part[0] - w.gap * 60_000L,
                                Math.max(part[0], part[1]) + w.gap * 60_000L));
                    }
                }
            }
            if (off) continue;
            busy.sort(Comparator.comparingLong(s -> s.begin));
            long at = Math.max(open, earliest);
            for (Span b : busy) {
                if (b.begin >= close) break;
                if (b.end <= at) continue;
                add(out, at, Math.min(b.begin, close), w.length);
                at = Math.max(at, b.end);
            }
            add(out, at, close, w.length);
        }
        return out;
    }

    private static void add(List<Span> out, long begin, long end, int minutes) {
        if (end - begin >= minutes * 60_000L) out.add(new Span(begin, end));
    }

    /** The time both are free. */
    static List<Span> common(List<Span> mine, List<Span> theirs, int minutes) {
        List<Span> out = new ArrayList<>();
        for (Span a : mine) {
            for (Span b : theirs) add(out, Math.max(a.begin, b.begin), Math.min(a.end, b.end), minutes);
        }
        out.sort(Comparator.comparingLong(s -> s.begin));
        return out;
    }

    /** One line for each day: 12/28（一）10:00–12:00、14:00–18:00. {@link #parse} reads it back. */
    static String text(List<Span> spans, ZoneId zone) {
        StringBuilder sb = new StringBuilder();
        LocalDate last = null;
        for (Span s : spans) {
            LocalDate day = day(s, zone);
            if (!day.equals(last)) {
                sb.append(sb.length() == 0 ? "" : "\n").append(dayLabel(day)).append(' ');
            } else {
                sb.append("、");
            }
            sb.append(times(s, zone));
            last = day;
        }
        return sb.toString();
    }

    static LocalDate day(Span s, ZoneId zone) {
        return Instant.ofEpochMilli(s.begin).atZone(zone).toLocalDate();
    }

    static String dayLabel(LocalDate day) {
        return day.getMonthValue() + "/" + day.getDayOfMonth() + "（" + WEEK[day.getDayOfWeek().getValue() - 1] + "）";
    }

    static String times(Span s, ZoneId zone) {
        String end = CalendarEvent.formatHm(s.end, zone);
        return CalendarEvent.formatHm(s.begin, zone) + "–" + ("00:00".equals(end) ? "24:00" : end);
    }

    /** Free times somebody sent, in the format of {@link #text} or close to it. */
    static List<Span> parse(String text, LocalDate today, ZoneId zone) {
        List<Span> out = new ArrayList<>();
        LocalDate day = null;
        for (String line : text.split("[\\r\\n]+")) {
            // A line may hold several dates, so each range belongs to the last date before it.
            Matcher r = RANGE.matcher(line);
            int seen = 0;
            boolean any = false;
            while (r.find()) {
                any = true;
                LocalDate d = dateIn(line.substring(seen, r.start()), today);
                if (d != null) day = d;
                seen = r.end();
                if (day == null) continue;
                int from = Integer.parseInt(r.group(1)) * 60 + Integer.parseInt(r.group(2));
                int to = Integer.parseInt(r.group(3)) * 60 + Integer.parseInt(r.group(4));
                if (from >= 1440 || to > 1440) continue;
                if (to <= from) to += 1440;
                out.add(new Span(day.atStartOfDay().plusMinutes(from).atZone(zone).toInstant().toEpochMilli(),
                        day.atStartOfDay().plusMinutes(to).atZone(zone).toInstant().toEpochMilli()));
            }
            if (!any) {
                LocalDate d = dateIn(line, today);
                if (d != null) day = d;
            }
        }
        return out;
    }

    private static LocalDate dateIn(String s, LocalDate today) {
        Matcher m = DATE.matcher(s);
        LocalDate found = null;
        while (m.find()) {
            try {
                if (m.group(1) != null) {
                    found = LocalDate.of(Integer.parseInt(m.group(1)),
                            Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
                } else {
                    LocalDate d = LocalDate.of(today.getYear(),
                            Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
                    // "1/3" written in December means next January.
                    found = ChronoUnit.DAYS.between(d, today) > 180 ? d.plusYears(1) : d;
                }
            } catch (DateTimeException ignored) {
            }
        }
        return found;
    }

    /** Where an appointment of this length can begin inside a gap. */
    static List<LocalTime> starts(Span s, int length, ZoneId zone) {
        List<LocalTime> out = new ArrayList<>();
        int step = length >= 60 ? 60 : 30;
        for (long t = s.begin; t + length * 60_000L <= s.end && out.size() < 12; t += step * 60_000L) {
            out.add(Instant.ofEpochMilli(t).atZone(zone).toLocalTime());
        }
        return out;
    }
}
