package io.github.kamaje122.calwidget;

import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Reads and writes .ics calendar files (RFC 5545). A repeating event is read as single events. */
final class IcsFile {

    static final int MAX_EVENTS = 1000;
    private static final int MAX_REPEATS = 370;
    private static final List<String> DAYS = Arrays.asList("MO", "TU", "WE", "TH", "FR", "SA", "SU");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US);

    private static final class Line {
        final String name;
        final Map<String, String> params = new HashMap<>();
        final String value;

        Line(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    private IcsFile() {
    }

    // ===================== Reading =====================

    static boolean looksRight(String text) {
        return text.contains("BEGIN:VCALENDAR") || text.contains("BEGIN:VEVENT");
    }

    /** @param zone the phone's time zone, which all times are turned into */
    static List<EventWriter.Draft> read(String text, ZoneId zone) {
        List<EventWriter.Draft> out = new ArrayList<>();
        List<List<Line>> events = events(text);
        // One changed or cancelled day of a series is an entry of its own; the series must leave that day out.
        Map<String, Set<LocalDateTime>> replaced = new HashMap<>();
        for (List<Line> ev : events) {
            Line id = first(ev, "RECURRENCE-ID");
            if (id != null) {
                replaced.computeIfAbsent(value(ev, "UID"), k -> new HashSet<>()).add(time(id, zone));
            }
        }
        for (List<Line> ev : events) {
            if (out.size() >= MAX_EVENTS) break;
            if ("CANCELLED".equalsIgnoreCase(value(ev, "STATUS"))) continue;
            Line s = first(ev, "DTSTART");
            LocalDateTime start = s == null ? null : time(s, zone);
            if (start == null) continue;
            EventWriter.Draft d = new EventWriter.Draft();
            d.title = unescape(value(ev, "SUMMARY")).trim();
            if (d.title.isEmpty()) d.title = "（沒有標題）";
            d.location = unescape(value(ev, "LOCATION")).trim();
            d.description = unescape(value(ev, "DESCRIPTION")).trim();
            d.allDay = s.value.trim().length() == 8;
            d.start = start;
            d.end = end(ev, d, zone);
            d.reminders.addAll(reminders(ev));
            String rule = value(ev, "RRULE");
            if (rule.isEmpty() || first(ev, "RECURRENCE-ID") != null) {
                out.add(d);
                continue;
            }
            Set<LocalDateTime> skip = new HashSet<>(
                    replaced.getOrDefault(value(ev, "UID"), new HashSet<>()));
            for (Line x : ev) {
                if (!"EXDATE".equals(x.name)) continue;
                for (String one : x.value.split(",")) {
                    Line l = new Line(x.name, one);
                    l.params.putAll(x.params);
                    skip.add(time(l, zone));
                }
            }
            // The rule counts days where the event was made: in another time zone they can be other weekdays.
            ZoneId own = d.allDay ? zone : zoneOf(s, zone);
            LocalDateTime ownStart = d.allDay ? start
                    : start.atZone(zone).withZoneSameInstant(own).toLocalDateTime();
            Duration length = Duration.between(d.start, d.end);
            for (LocalDate day : repeat(rule, ownStart, own)) {
                LocalDateTime at = d.allDay ? day.atStartOfDay()
                        : day.atTime(ownStart.toLocalTime()).atZone(own).withZoneSameInstant(zone).toLocalDateTime();
                if (skip.contains(at)) continue;
                if (out.size() >= MAX_EVENTS) break;
                EventWriter.Draft copy = new EventWriter.Draft();
                copy.title = d.title;
                copy.location = d.location;
                copy.description = d.description;
                copy.allDay = d.allDay;
                copy.reminders.addAll(d.reminders);
                copy.start = at;
                copy.end = at.plus(length);
                out.add(copy);
            }
        }
        out.sort((a, b) -> a.start.compareTo(b.start));
        return out;
    }

    private static List<List<Line>> events(String text) {
        List<List<Line>> out = new ArrayList<>();
        List<Line> now = null;
        int inner = 0;
        for (String raw : text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("\n[ \t]", "").split("\n")) {
            String upper = raw.trim().toUpperCase(Locale.ROOT);
            if (upper.equals("BEGIN:VEVENT")) {
                now = new ArrayList<>();
                inner = 0;
            } else if (now == null) {
                continue;
            } else if (upper.equals("END:VEVENT")) {
                out.add(now);
                now = null;
            } else if (upper.startsWith("BEGIN:")) {
                inner++;
            } else if (upper.startsWith("END:")) {
                inner--;
            } else {
                Line l = line(raw);
                // Of the parts inside an event only the time of an alarm matters.
                if (l != null && (inner == 0 || "TRIGGER".equals(l.name))) now.add(l);
            }
        }
        return out;
    }

    private static Line line(String raw) {
        boolean quoted = false;
        int colon = -1;
        List<Integer> semis = new ArrayList<>();
        for (int i = 0; i < raw.length() && colon < 0; i++) {
            char c = raw.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (!quoted && c == ':') colon = i;
            else if (!quoted && c == ';') semis.add(i);
        }
        if (colon < 0) return null;
        semis.add(colon);
        Line l = new Line(raw.substring(0, semis.get(0)).trim().toUpperCase(Locale.ROOT), raw.substring(colon + 1));
        for (int i = 0; i + 1 < semis.size(); i++) {
            String p = raw.substring(semis.get(i) + 1, semis.get(i + 1));
            int eq = p.indexOf('=');
            if (eq > 0) l.params.put(p.substring(0, eq).toUpperCase(Locale.ROOT), p.substring(eq + 1).replace("\"", ""));
        }
        return l;
    }

    private static Line first(List<Line> ev, String name) {
        for (Line l : ev) if (l.name.equals(name)) return l;
        return null;
    }

    private static String value(List<Line> ev, String name) {
        Line l = first(ev, name);
        return l == null ? "" : l.value;
    }

    private static ZoneId zoneOf(Line l, ZoneId phone) {
        if (l.value.trim().endsWith("Z")) return ZoneOffset.UTC;
        String id = l.params.get("TZID");
        if (id == null) return phone;
        if (id.equals("Taipei Standard Time")) return ZoneId.of("Asia/Taipei"); // Outlook's own name
        try {
            return ZoneId.of(id);
        } catch (RuntimeException e) {
            return phone;
        }
    }

    /** The moment in the phone's time zone; null when it cannot be read. */
    private static LocalDateTime time(Line l, ZoneId zone) {
        String v = l.value.trim();
        try {
            LocalDate day = LocalDate.parse(v.substring(0, 8), DateTimeFormatter.BASIC_ISO_DATE);
            if (v.length() < 15) return day.atStartOfDay();
            LocalTime t = LocalTime.of(Integer.parseInt(v.substring(9, 11)), Integer.parseInt(v.substring(11, 13)));
            return day.atTime(t).atZone(zoneOf(l, zone)).withZoneSameInstant(zone).toLocalDateTime();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static LocalDateTime end(List<Line> ev, EventWriter.Draft d, ZoneId zone) {
        Line e = first(ev, "DTEND");
        LocalDateTime end = e == null ? null : time(e, zone);
        if (end == null) {
            try {
                String dur = value(ev, "DURATION");
                // java.time has no weeks in a Duration.
                end = dur.isEmpty() ? null : dur.contains("W")
                        ? d.start.plusWeeks(Integer.parseInt(dur.replaceAll("\\D", ""))) : d.start.plus(Duration.parse(dur));
            } catch (RuntimeException ignored) {
            }
        }
        if (d.allDay) {
            // The file names the day after the last one.
            LocalDateTime last = end == null ? d.start : end.minusDays(1);
            return last.isBefore(d.start) ? d.start : last;
        }
        return end == null || !end.isAfter(d.start) ? d.start.plusHours(1) : end;
    }

    private static List<Integer> reminders(List<Line> ev) {
        List<Integer> out = new ArrayList<>();
        for (Line l : ev) {
            if (!"TRIGGER".equals(l.name) || !l.value.trim().startsWith("-P") || l.params.containsKey("RELATED")
                    && "END".equalsIgnoreCase(l.params.get("RELATED"))) continue;
            try {
                String v = l.value.trim().substring(1);
                int m = v.contains("W") ? Integer.parseInt(v.replaceAll("\\D", "")) * 10080
                        : (int) Duration.parse(v).toMinutes();
                if (!out.contains(m) && out.size() < 5) out.add(m);
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    /** The days of a rule. Endless ones stop after two years; at most {@link #MAX_REPEATS} days. */
    static List<LocalDate> repeat(String rrule, LocalDateTime start, ZoneId zone) {
        Map<String, String> p = new HashMap<>();
        for (String part : rrule.trim().toUpperCase(Locale.ROOT).split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) p.put(part.substring(0, eq), part.substring(eq + 1));
        }
        LocalDate first = start.toLocalDate();
        LocalDate until = first.plusYears(2);
        int count = Integer.MAX_VALUE;
        int every = 1;
        try {
            if (p.containsKey("COUNT")) count = Integer.parseInt(p.get("COUNT"));
            if (p.containsKey("INTERVAL")) every = Math.max(1, Integer.parseInt(p.get("INTERVAL")));
            String u = p.get("UNTIL");
            if (u != null) {
                LocalDate day = LocalDate.parse(u.substring(0, 8), DateTimeFormatter.BASIC_ISO_DATE);
                if (u.endsWith("Z")) {
                    LocalDateTime t = LocalDateTime.parse(u.substring(0, 15), STAMP)
                            .atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime();
                    // The last one counts only if it begins no later than this moment.
                    day = start.toLocalTime().isAfter(t.toLocalTime()) ? t.toLocalDate().minusDays(1) : t.toLocalDate();
                }
                until = day;
            }
        } catch (RuntimeException ignored) {
        }
        List<LocalDate> out = new ArrayList<>();
        for (long step = 0; step < 4000 && out.size() < Math.min(count, MAX_REPEATS); step++) {
            TreeSet<LocalDate> round = new TreeSet<>();
            LocalDate base = days(p, first, step * every, round);
            if (base.isAfter(until)) break;
            for (LocalDate d : round) {
                if (d.isBefore(first) || d.isAfter(until) || out.size() >= Math.min(count, MAX_REPEATS)) continue;
                out.add(d);
            }
        }
        if (out.isEmpty()) out.add(first);
        return out;
    }

    /** Fills in the days of one round and returns the day that round begins on. */
    private static LocalDate days(Map<String, String> p, LocalDate first, long n, Set<LocalDate> out) {
        String byDay = p.getOrDefault("BYDAY", "");
        switch (p.getOrDefault("FREQ", "")) {
            case "DAILY":
                LocalDate day = first.plusDays(n);
                if (byDay.isEmpty() || byDay.contains(DAYS.get(day.getDayOfWeek().getValue() - 1))) out.add(day);
                return day;
            case "WEEKLY":
                DayOfWeek weekStart = DayOfWeek.of(Math.max(0, DAYS.indexOf(p.getOrDefault("WKST", "MO"))) + 1);
                LocalDate week = first.with(TemporalAdjusters.previousOrSame(weekStart)).plusWeeks(n);
                if (byDay.isEmpty()) out.add(first.plusWeeks(n));
                for (String code : byDay.split(",")) {
                    int i = DAYS.indexOf(code);
                    if (i >= 0) out.add(week.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(i + 1))));
                }
                return week;
            case "MONTHLY":
                YearMonth month = YearMonth.from(first).plusMonths(n);
                inMonth(p, first, month, out);
                return month.atDay(1);
            case "YEARLY":
                YearMonth of = YearMonth.from(first).plusYears(n);
                String byMonth = p.getOrDefault("BYMONTH", String.valueOf(first.getMonthValue()));
                for (String m : byMonth.split(",")) inMonth(p, first, of.withMonth(Integer.parseInt(m)), out);
                return of.atDay(1).withDayOfYear(1);
            default:
                if (n == 0) out.add(first);
                return n == 0 ? first : LocalDate.MAX;
        }
    }

    private static void inMonth(Map<String, String> p, LocalDate first, YearMonth month, Set<LocalDate> out) {
        String byDay = p.getOrDefault("BYDAY", "");
        if (!byDay.isEmpty()) {
            List<LocalDate> all = new ArrayList<>();
            for (String code : byDay.split(",")) {
                int i = DAYS.indexOf(code.substring(Math.max(0, code.length() - 2)));
                if (i < 0) continue;
                String nth = code.substring(0, code.length() - 2);
                DayOfWeek dow = DayOfWeek.of(i + 1);
                if (!nth.isEmpty()) {
                    all.add(month.atDay(1).with(TemporalAdjusters.dayOfWeekInMonth(Integer.parseInt(nth), dow)));
                } else {
                    for (LocalDate d = month.atDay(1).with(TemporalAdjusters.nextOrSame(dow));
                         YearMonth.from(d).equals(month); d = d.plusWeeks(1)) all.add(d);
                }
            }
            all.removeIf(d -> !YearMonth.from(d).equals(month));
            all.sort(null);
            String pos = p.get("BYSETPOS");
            if (pos == null) {
                out.addAll(all);
            } else {
                for (String s : pos.split(",")) {
                    int i = Integer.parseInt(s);
                    int at = i < 0 ? all.size() + i : i - 1;
                    if (at >= 0 && at < all.size()) out.add(all.get(at));
                }
            }
            return;
        }
        for (String s : p.getOrDefault("BYMONTHDAY", String.valueOf(first.getDayOfMonth())).split(",")) {
            int d = Integer.parseInt(s);
            if (d < 0) d = month.lengthOfMonth() + d + 1;
            if (d >= 1 && d <= month.lengthOfMonth()) out.add(month.atDay(d));
        }
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(n == 'n' || n == 'N' ? '\n' : n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ===================== Writing =====================

    static String write(List<CalendarEvent> events, boolean withNotes, java.util.function.Function<CalendarEvent, String> note) {
        StringBuilder sb = new StringBuilder();
        put(sb, "BEGIN:VCALENDAR");
        put(sb, "VERSION:2.0");
        put(sb, "PRODID:-//KM Calendar//ZH-TW");
        put(sb, "CALSCALE:GREGORIAN");
        String stamp = utc(System.currentTimeMillis());
        for (CalendarEvent ev : events) {
            put(sb, "BEGIN:VEVENT");
            put(sb, "UID:" + (ev.isNotion() ? "n" + ev.notionPageId : "g" + ev.eventId) + "-"
                    + (ev.allDay ? ev.startEpochDay : ev.beginMillis) + "@km-calendar");
            put(sb, "DTSTAMP:" + stamp);
            if (ev.allDay) {
                put(sb, "DTSTART;VALUE=DATE:" + LocalDate.ofEpochDay(ev.startEpochDay).format(DateTimeFormatter.BASIC_ISO_DATE));
                put(sb, "DTEND;VALUE=DATE:" + LocalDate.ofEpochDay(ev.endEpochDay + 1).format(DateTimeFormatter.BASIC_ISO_DATE));
            } else {
                put(sb, "DTSTART:" + utc(ev.beginMillis));
                put(sb, "DTEND:" + utc(Math.max(ev.beginMillis, ev.endMillis)));
            }
            put(sb, "SUMMARY:" + escape(ev.title));
            if (!ev.location.trim().isEmpty()) put(sb, "LOCATION:" + escape(ev.location.trim()));
            String text = withNotes ? note.apply(ev).trim() : "";
            if (!text.isEmpty()) put(sb, "DESCRIPTION:" + escape(text));
            put(sb, "END:VEVENT");
        }
        put(sb, "END:VCALENDAR");
        return sb.toString();
    }

    private static String utc(long millis) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC).format(STAMP) + "Z";
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n");
    }

    /** A line may be 75 bytes long; the rest goes on the next line after a space. */
    private static void put(StringBuilder sb, String line) {
        int bytes = 0;
        for (int i = 0; i < line.length(); ) {
            int cp = line.codePointAt(i);
            String c = new String(Character.toChars(cp));
            int n = c.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > 74) {
                sb.append("\r\n ");
                bytes = 1;
            }
            sb.append(c);
            bytes += n;
            i += c.length();
        }
        sb.append("\r\n");
    }
}
