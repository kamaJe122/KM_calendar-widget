package io.github.kamaje122.calwidget;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** How an event repeats: what the user picks, the RRULE it becomes, and the rule in plain words. */
final class Repeat {

    static final int NONE = 0;
    static final int DAILY = 1;
    static final int WEEKLY = 2;
    static final int MONTHLY = 3;
    static final int YEARLY = 4;

    /** How many separate events are created at most when the dates cannot be one series. */
    static final int MAX_COPIES = 60;

    private static final String[] FREQ = {"", "DAILY", "WEEKLY", "MONTHLY", "YEARLY"};
    private static final String[] DAY_CODES = {"MO", "TU", "WE", "TH", "FR", "SA", "SU"};
    private static final String DAY_NAMES = "一二三四五六日";

    int freq = NONE;
    int interval = 1;
    /** 1 = Monday … 7 = Sunday; only for weekly rules. Empty means the weekday of the start. */
    final TreeSet<Integer> weekdays = new TreeSet<>();
    /** Monthly on "the second Tuesday" instead of on the same day number. */
    boolean monthlyByWeekday;
    LocalDate until;
    int count;
    /** Move a date that falls on a day off to the next work day. */
    boolean skipDaysOff;

    /** The rule as it was read, with what cannot be picked here; "" for a rule that was picked here. */
    String raw = "";
    /** False when the fields above only come close to {@link #raw}. */
    boolean exact = true;
    private LocalDate rawStart;
    private boolean rawAllDay;

    /** For changing it: what is picked then replaces {@link #raw}. */
    Repeat copy() {
        Repeat r = new Repeat();
        r.freq = freq;
        r.interval = interval;
        r.weekdays.addAll(weekdays);
        r.monthlyByWeekday = monthlyByWeekday;
        r.until = until;
        r.count = count;
        r.skipDaysOff = skipDaysOff;
        return r;
    }

    /** Reads a rule, also one that was made in Google Calendar; null when it is not understood at all. */
    static Repeat parse(String rrule, LocalDate start, boolean allDay, ZoneId zone) {
        Map<String, String> p = parts(rrule);
        Repeat r = new Repeat();
        r.freq = java.util.Arrays.asList(FREQ).indexOf(p.getOrDefault("FREQ", "-"));
        if (r.freq <= NONE) return null;
        r.raw = rrule.trim().replaceFirst("(?i)^RRULE:", "");
        r.rawStart = start;
        r.rawAllDay = allDay;
        r.interval = Math.max(1, number(p.get("INTERVAL"), 1));
        r.count = Math.max(0, number(p.get("COUNT"), 0));
        r.until = r.count > 0 ? null : untilOf(p.get("UNTIL"), zone);
        String byDay = p.getOrDefault("BYDAY", "");
        String monthDay = p.getOrDefault("BYMONTHDAY", String.valueOf(start.getDayOfMonth()));
        r.exact = !p.containsKey("BYSETPOS") && monthDay.equals(String.valueOf(start.getDayOfMonth()));
        if (r.freq == WEEKLY) {
            for (String code : byDay.split(",")) if (dayOf(code) > 0) r.weekdays.add(dayOf(code));
            if (!r.weekdays.isEmpty() && !r.weekdays.contains(start.getDayOfWeek().getValue())) {
                r.weekdays.clear(); // made in another time zone, where it is another day
                r.exact = false;
            }
        } else if (r.freq == MONTHLY && !byDay.isEmpty()) {
            r.monthlyByWeekday = byDay.replace("+", "").equals(
                    nthOf(start) + DAY_CODES[start.getDayOfWeek().getValue() - 1]);
            r.exact &= r.monthlyByWeekday;
        } else if (!byDay.isEmpty() || number(p.get("BYMONTH"), start.getMonthValue()) != start.getMonthValue()) {
            r.exact = false;
        }
        return r;
    }

    /** How many times it takes place before this day. */
    int countBefore(LocalDate day) {
        int n = 0;
        for (LocalDate d : dates(rawStart, count)) if (d.isBefore(day)) n++;
        return n;
    }

    /** {@link #raw} for a series that begins this many times later; "" when not even two are left. */
    String withoutFirst(int times) {
        return count == 0 ? raw : count - times < 2 ? ""
                : raw.replaceFirst("(?i)COUNT=\\s*\\d+", "COUNT=" + (count - times));
    }

    boolean hasEnd() {
        return until != null || count > 0;
    }

    // ===================== Dates =====================

    /** The first day the rule covers, on or after {@code start}. */
    LocalDate firstDate(LocalDate start) {
        if (freq != WEEKLY || weekdays.isEmpty()) return start;
        LocalDate d = start;
        while (!weekdays.contains(d.getDayOfWeek().getValue())) d = d.plusDays(1);
        return d;
    }

    /** The first {@code max} dates, before any day off is skipped. */
    List<LocalDate> dates(LocalDate from, int max) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate start = firstDate(from);
        int limit = count > 0 ? Math.min(max, count) : max;
        for (int step = 0; out.size() < limit && step < 5000; step++) {
            List<LocalDate> round = new ArrayList<>();
            long n = (long) step * Math.max(1, interval);
            switch (freq) {
                case DAILY:
                    round.add(start.plusDays(n));
                    break;
                case WEEKLY:
                    // A week begins on Monday in the rule (WKST), whatever the calendar shows.
                    LocalDate monday = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(n);
                    for (int day : daysOf(start)) round.add(monday.plusDays(day - 1));
                    break;
                case MONTHLY:
                    YearMonth ym = YearMonth.from(start).plusMonths(n);
                    if (monthlyByWeekday) {
                        int nth = nthOf(start);
                        round.add(ym.atDay(1).with(nth < 0
                                ? TemporalAdjusters.lastInMonth(start.getDayOfWeek())
                                : TemporalAdjusters.dayOfWeekInMonth(nth, start.getDayOfWeek())));
                    } else if (start.getDayOfMonth() <= ym.lengthOfMonth()) {
                        round.add(ym.atDay(start.getDayOfMonth()));
                    }
                    break;
                case YEARLY:
                    LocalDate d = start.plusYears(n);
                    if (d.getDayOfMonth() == start.getDayOfMonth()) round.add(d);
                    break;
                default:
                    round.add(start);
            }
            for (LocalDate d : round) {
                if (d.isBefore(start)) continue;
                if (until != null && d.isAfter(until) || out.size() >= limit) return out;
                out.add(d);
            }
            if (freq == NONE) return out;
        }
        return out;
    }

    /** The dates events are created on: days off already moved, without doubles. */
    List<LocalDate> copyDates(LocalDate start) {
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d : dates(start, MAX_COPIES)) {
            LocalDate day = skipDaysOff ? Workdays.onOrAfter(d) : d;
            if (!out.contains(day)) out.add(day);
        }
        return out;
    }

    private TreeSet<Integer> daysOf(LocalDate start) {
        if (!weekdays.isEmpty()) return weekdays;
        TreeSet<Integer> only = new TreeSet<>();
        only.add(start.getDayOfWeek().getValue());
        return only;
    }

    /** 1–4, or -1 for a fifth one, which most months only have as "the last". */
    static int nthOf(LocalDate d) {
        int nth = (d.getDayOfMonth() - 1) / 7 + 1;
        return nth > 4 ? -1 : nth;
    }

    // ===================== RRULE =====================

    String toRRule(LocalDate startDate, boolean allDay, ZoneId zone) {
        if (freq == NONE) return "";
        if (!raw.isEmpty() && allDay == rawAllDay && (!exact || startDate.equals(rawStart))) return raw;
        LocalDate start = firstDate(startDate);
        StringBuilder sb = new StringBuilder("FREQ=").append(FREQ[freq]);
        if (until != null) {
            sb.append(";UNTIL=").append(allDay
                    ? until.format(DateTimeFormatter.BASIC_ISO_DATE)
                    : until.atTime(LocalTime.of(23, 59, 59)).atZone(zone).withZoneSameInstant(ZoneOffset.UTC)
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US)));
        } else if (count > 0) {
            sb.append(";COUNT=").append(count);
        }
        if (interval > 1) sb.append(";INTERVAL=").append(interval);
        if (freq == WEEKLY) {
            sb.append(";WKST=MO;BYDAY=");
            String sep = "";
            for (int day : daysOf(start)) {
                sb.append(sep).append(DAY_CODES[day - 1]);
                sep = ",";
            }
        } else if (freq == MONTHLY && monthlyByWeekday) {
            sb.append(";BYDAY=").append(nthOf(start)).append(DAY_CODES[start.getDayOfWeek().getValue() - 1]);
        }
        return sb.toString();
    }

    private static Map<String, String> parts(String rrule) {
        Map<String, String> out = new HashMap<>();
        String r = rrule == null ? "" : rrule.trim().toUpperCase(Locale.ROOT);
        if (r.startsWith("RRULE:")) r = r.substring(6);
        for (String p : r.split("[;\\s]+")) {
            int eq = p.indexOf('=');
            if (eq > 0) out.put(p.substring(0, eq), p.substring(eq + 1));
        }
        return out;
    }

    // ===================== In plain words =====================

    String describe(LocalDate start, boolean allDay, ZoneId zone) {
        if (freq == NONE) return "不重複";
        String s = describe(toRRule(start, allDay, zone), firstDate(start), zone);
        return skipDaysOff ? s + "，遇到假日順延到下一個上班日" : s;
    }

    /** Any rule, including those made in Google Calendar, e.g. 每 2 週的週二、週四，到 2027/1/15. */
    static String describe(String rrule, LocalDate start, ZoneId zone) {
        Map<String, String> p = parts(rrule);
        int every = number(p.get("INTERVAL"), 1);
        String byDay = p.getOrDefault("BYDAY", "");
        String s;
        switch (p.getOrDefault("FREQ", "")) {
            case "DAILY":
                s = every == 1 ? "每天" : "每 " + every + " 天";
                break;
            case "WEEKLY":
                String days = byDay.isEmpty() ? weekday(start.getDayOfWeek().getValue()) : weekdayList(byDay);
                if (days.equals("週一、週二、週三、週四、週五")) days = "平日（週一到週五）";
                if (days.equals("週一、週二、週三、週四、週五、週六、週日")) {
                    s = every == 1 ? "每天" : "每 " + every + " 週的每一天";
                } else {
                    s = every == 1 ? "每" + days : "每 " + every + " 週的" + days;
                }
                break;
            case "MONTHLY":
                s = (every == 1 ? "每月" : "每 " + every + " 個月的") + (byDay.isEmpty()
                        ? (every == 1 ? " " : "") + monthDays(p.get("BYMONTHDAY"), start)
                        : nthWeekdays(byDay, p.get("BYSETPOS")));
                break;
            case "YEARLY":
                s = every == 1 ? "每年" : "每 " + every + " 年";
                int month = number(p.get("BYMONTH"), start.getMonthValue());
                s += byDay.isEmpty() ? " " + month + "/" + number(p.get("BYMONTHDAY"), start.getDayOfMonth())
                        : " " + month + " 月" + nthWeekdays(byDay, p.get("BYSETPOS"));
                break;
            default:
                return "重複";
        }
        LocalDate end = untilOf(p.get("UNTIL"), zone);
        if (end != null) {
            s += "，到 " + end.getYear() + "/" + end.getMonthValue() + "/" + end.getDayOfMonth();
        } else if (p.containsKey("COUNT")) {
            s += "，共 " + p.get("COUNT") + " 次";
        }
        return s;
    }

    private static int number(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static LocalDate untilOf(String until, ZoneId zone) {
        if (until == null || until.length() < 8) return null;
        try {
            LocalDate d = LocalDate.parse(until.substring(0, 8), DateTimeFormatter.BASIC_ISO_DATE);
            if (until.length() < 16) return d;
            LocalTime t = LocalTime.parse(until.substring(9, 15), DateTimeFormatter.ofPattern("HHmmss", Locale.US));
            return d.atTime(t).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String weekday(int day) {
        return "週" + DAY_NAMES.charAt(day - 1);
    }

    private static int dayOf(String code) {
        for (int i = 0; i < DAY_CODES.length; i++) if (code.endsWith(DAY_CODES[i])) return i + 1;
        return 0;
    }

    private static String weekdayList(String byDay) {
        TreeSet<Integer> days = new TreeSet<>();
        for (String code : byDay.split(",")) if (dayOf(code) > 0) days.add(dayOf(code));
        List<String> names = new ArrayList<>();
        for (int d : days) names.add(weekday(d));
        return String.join("、", names);
    }

    private static String nthWeekdays(String byDay, String setPos) {
        List<String> names = new ArrayList<>();
        for (String code : byDay.split(",")) {
            int day = dayOf(code);
            if (day == 0) continue;
            int nth = number(code.substring(0, code.length() - 2).replace("+", ""), 0);
            names.add((nth == 0 ? "" : nthName(nth)) + weekday(day));
        }
        int pos = number(setPos, 0);
        String all = String.join("、", names);
        return pos == 0 ? all : nthName(pos) + (names.size() > 1 ? "（" + all + "）" : all);
    }

    private static String nthName(int nth) {
        return nth == -1 ? "最後一個" : nth < 0 ? "倒數第 " + -nth + " 個" : "第 " + nth + " 個";
    }

    private static String monthDays(String byMonthDay, LocalDate start) {
        if (byMonthDay == null) return start.getDayOfMonth() + " 日";
        List<String> names = new ArrayList<>();
        for (String s : byMonthDay.split(",")) {
            int d = number(s, 0);
            names.add(d == -1 ? "最後一天" : d < 0 ? "倒數第 " + -d + " 天" : d + " 日");
        }
        return String.join("、", names);
    }
}
