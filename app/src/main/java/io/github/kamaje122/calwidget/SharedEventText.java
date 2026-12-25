package io.github.kamaje122.calwidget;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the name, time and place out of text shared from LINE, a browser and the like. */
final class SharedEventText {

    String title = "";
    String location = "";
    String description = "";
    /** Null when the text names no day and no time. */
    LocalDateTime start;
    LocalDateTime end;
    boolean allDay;

    private static final Pattern FULL_DATE = Pattern.compile(
            "(?<!\\d)(20\\d{2}|1[0-2]\\d)\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern MONTH_DAY = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s*月\\s*(\\d{1,2})(?!\\d)|(?<![\\d/])(\\d{1,2})/(\\d{1,2})(?![\\d/])");
    private static final Pattern RELATIVE = Pattern.compile("大後天|後天|明[天晚早]|今[天晚早]");
    private static final Pattern WEEKDAY = Pattern.compile("(下下|下|這|本)?個?(?:週|周|星期|禮拜)([一二三四五六日天])");
    private static final String TIME = "(?:(上午|早上|凌晨|中午|下午|傍晚|晚上|晚|早)\\s*)?(?<!\\d)(\\d{1,2})"
            + "(?:\\s*[:：]\\s*(\\d{2})(?!\\d)|\\s*[點点]\\s*(?:(半|\\d{1,2})\\s*分?)?|(?=\\s*(?:am|pm)))\\s*(am|pm)?";
    private static final Pattern TIMES = Pattern.compile(
            "(?i)" + TIME + "(?:\\s*(?:-|–|—|~|～|到|至)\\s*" + TIME + ")?");
    private static final Pattern PLACE = Pattern.compile(
            "(?im)^\\W*(?:集合)?(?:地點|地址|場地|位置|location|venue|place|address)\\s*[:：]\\s*(\\S.*)$");
    private static final Pattern LABEL = Pattern.compile("^(?:標題|活動名稱|活動|主題|title|event)\\s*[:：]\\s*",
            Pattern.CASE_INSENSITIVE);

    static SharedEventText parse(String subject, String text, LocalDate today) {
        SharedEventText out = new SharedEventText();
        String raw = text == null ? "" : text.trim();
        String plain = raw.replaceAll("(?i)https?://\\S+", " ");

        Matcher place = PLACE.matcher(raw);
        if (place.find()) {
            out.location = place.group(1).trim();
        } else {
            for (String url : EventLinks.urls(raw)) {
                if (MapLinks.opensMap(url)) {
                    out.location = url;
                    break;
                }
            }
        }

        LocalDate day = findDay(plain, today);
        Matcher t = TIMES.matcher(plain);
        int from = -1;
        while (from < 0 && t.find()) from = minutes(t, 0, 0);
        if (from >= 0) {
            LocalDateTime midnight = (day != null ? day : today).atStartOfDay();
            int to = t.group(7) == null ? from + 60 : minutes(t, 5, from);
            out.start = midnight.plusMinutes(from);
            out.end = midnight.plusMinutes(to < 0 ? from + 60 : to);
        } else if (day != null) {
            out.allDay = true;
            out.start = day.atStartOfDay();
            out.end = out.start;
        }

        out.title = titleFrom(subject, plain);
        out.description = raw.equals(out.title) ? "" : raw;
        return out;
    }

    private static String titleFrom(String subject, String plain) {
        String first = "";
        for (String line : ((subject == null ? "" : subject.trim()) + "\n" + plain).split("\\r?\\n")) {
            String s = LABEL.matcher(line.trim()).replaceFirst("").replaceAll("\\s+", " ").trim();
            if (s.isEmpty() || PLACE.matcher(s).find()) continue;
            if (first.isEmpty()) first = s;
            // A line that only says when is a poor name for the event.
            String rest = s;
            for (Pattern p : new Pattern[]{TIMES, FULL_DATE, MONTH_DAY, RELATIVE, WEEKDAY}) {
                rest = p.matcher(rest).replaceAll("");
            }
            if (rest.replaceAll("日期|時間|民國|[(（][一二三四五六日][)）]|[日號()（）\\s\\p{Punct}：～–—]", "").isEmpty()) continue;
            return s.length() > 60 ? s.substring(0, 60) : s;
        }
        return first.length() > 60 ? first.substring(0, 60) : first;
    }

    private static LocalDate findDay(String s, LocalDate today) {
        try {
            Matcher m = FULL_DATE.matcher(s);
            if (m.find()) {
                int year = Integer.parseInt(m.group(1));
                return LocalDate.of(year < 1000 ? year + 1911 : year,
                        Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            }
            m = MONTH_DAY.matcher(s);
            if (m.find()) {
                boolean words = m.group(1) != null;
                LocalDate d = LocalDate.of(today.getYear(), Integer.parseInt(m.group(words ? 1 : 3)),
                        Integer.parseInt(m.group(words ? 2 : 4)));
                return d.isBefore(today.minusDays(30)) ? d.plusYears(1) : d;
            }
        } catch (RuntimeException notADate) {
            return null;
        }
        Matcher m = RELATIVE.matcher(s);
        if (m.find()) {
            String word = m.group();
            return today.plusDays(word.equals("大後天") ? 3 : word.equals("後天") ? 2 : word.startsWith("明") ? 1 : 0);
        }
        m = WEEKDAY.matcher(s);
        if (!m.find()) return null;
        DayOfWeek dow = DayOfWeek.of(Math.min(7, "一二三四五六日天".indexOf(m.group(2)) + 1));
        if (m.group(1) == null) return today.with(TemporalAdjusters.nextOrSame(dow));
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        int weeks = m.group(1).equals("下下") ? 2 : m.group(1).equals("下") ? 1 : 0;
        return monday.plusWeeks(weeks).with(TemporalAdjusters.nextOrSame(dow));
    }

    /** Minutes after midnight of the time in groups {@code g+1…g+5}; after {@code start} when that is given. */
    private static int minutes(Matcher m, int g, int start) {
        String part = m.group(g + 1) == null ? "" : m.group(g + 1);
        String half = m.group(g + 5) == null ? "" : m.group(g + 5).toLowerCase(Locale.ROOT);
        int hour = Integer.parseInt(m.group(g + 2));
        String min = m.group(g + 3) != null ? m.group(g + 3) : m.group(g + 4);
        int minute = min == null ? 0 : min.equals("半") ? 30 : Integer.parseInt(min);
        if (hour > 24 || minute > 59) return -1;
        boolean night = part.startsWith("晚");
        boolean pm = night || part.equals("下午") || part.equals("傍晚") || half.equals("pm")
                || part.equals("中午") && hour < 11;
        if (pm && hour < 12) hour += 12;
        else if (night && hour == 12) hour = 24;
        else if ((half.equals("am") || part.equals("凌晨")) && hour == 12) hour = 0;
        int at = hour * 60 + minute;
        if (g > 0) {
            if (at <= start && part.isEmpty() && half.isEmpty() && hour < 12 && at + 720 > start) at += 720;
            if (at <= start) at += 1440;
        }
        return at;
    }
}
