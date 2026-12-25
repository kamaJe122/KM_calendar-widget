package io.github.kamaje122.calwidget;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads and writes tables (.csv), such as a roster from a company or an export for a spreadsheet. */
final class SheetFile {

    private static final int TITLE = 0;
    private static final int DATE = 1;
    private static final int START = 2;
    private static final int END = 3;
    private static final int END_DATE = 4;
    private static final int PLACE = 5;
    private static final int NOTE = 6;
    private static final int COLUMNS = 7;

    /** In this order, so that "End Date" is not taken for a date and "開始時間" not for a day. */
    private static final int[] HEAD_KIND = {END_DATE, START, END, DATE, PLACE, NOTE, TITLE};
    private static final String[][] HEAD = {
            {"結束日", "迄日", "end date", "到期日"},
            {"開始時間", "start time", "上班時間", "報到", "起飛", "開始", "起", "from"},
            {"結束時間", "end time", "下班時間", "報離", "抵達", "結束", "迄", "訖", "to"},
            {"日期", "date", "day", "開始日", "日"},
            {"地點", "地址", "location", "place", "教室", "場地"},
            {"說明", "備註", "description", "note", "memo", "內容"},
            {"標題", "主題", "名稱", "班別", "航班", "任務", "課程", "科目", "活動", "行程", "事項",
                    "subject", "title", "summary", "event", "shift", "duty", "flight"}};

    private static final Pattern DAY = Pattern.compile("(?:(\\d{2,4})[/年.-])?(\\d{1,2})[/月.-](\\d{1,2})日?");
    private static final Pattern PLAIN_DAY = Pattern.compile("(20\\d{2})(\\d{2})(\\d{2})");
    private static final Pattern CLOCK = Pattern.compile("(上午|下午|AM|PM)?\\s*(\\d{1,2})[:：](\\d{2})(?:[:：]\\d{2})?\\s*(AM|PM)?",
            Pattern.CASE_INSENSITIVE);

    private SheetFile() {
    }

    // ===================== Reading =====================

    /** @param templates shifts whose times are used when the table only has their names */
    static List<EventWriter.Draft> read(String text, LocalDate today, List<EventTemplates.Template> templates) {
        List<List<String>> rows = rows(text);
        List<EventWriter.Draft> out = new ArrayList<>();
        if (rows.isEmpty()) return out;
        int[] at = new int[COLUMNS];
        int first = 0;
        // Titles of the whole table may stand above the header.
        for (int i = 0; i < Math.min(10, rows.size()); i++) {
            int[] found = header(rows.get(i));
            if (found != null) {
                at = found;
                first = i + 1;
                break;
            }
        }
        if (first == 0) at = guess(rows, today);
        if (at == null) return out;
        LocalDate last = null;
        for (List<String> row : rows.subList(first, rows.size())) {
            if (out.size() >= IcsFile.MAX_EVENTS) break;
            LocalDate day = day(cell(row, at[DATE]), today);
            if (day == null) day = cell(row, at[DATE]).isEmpty() ? last : null; // merged cells leave gaps
            last = day;
            String title = cell(row, at[TITLE]);
            if (day == null || title.isEmpty() && cell(row, at[START]).isEmpty()) continue;
            LocalTime start = clock(cell(row, at[START]), false);
            // "09:00-18:00" in one cell
            LocalTime end = clock(at[END] >= 0 && at[END] != at[START] ? cell(row, at[END]) : cell(row, at[START]), at[END] < 0 || at[END] == at[START]);
            LocalDate endDay = day(cell(row, at[END_DATE]), today);
            EventWriter.Draft d = new EventWriter.Draft();
            d.title = title.isEmpty() ? "（沒有標題）" : title;
            d.location = cell(row, at[PLACE]);
            d.description = cell(row, at[NOTE]);
            if (start == null) {
                EventWriter.Draft shift = shift(templates, title, day);
                if (shift != null) {
                    d.allDay = shift.allDay;
                    d.start = shift.start;
                    d.end = shift.end;
                    d.color = shift.color;
                    d.reminders.addAll(shift.reminders);
                    d.alarmLead = shift.alarmLead;
                    if (d.location.isEmpty()) d.location = shift.location;
                } else {
                    d.allDay = true;
                    d.start = day.atStartOfDay();
                    d.end = (endDay != null && endDay.isAfter(day) ? endDay : day).atStartOfDay();
                }
            } else {
                d.start = day.atTime(start);
                LocalDateTime e = end == null ? d.start.plusHours(1) : (endDay != null ? endDay : day).atTime(end);
                d.end = e.isAfter(d.start) ? e : e.plusDays(1);
                if (!d.end.isAfter(d.start)) d.end = d.start.plusHours(1);
            }
            out.add(d);
        }
        out.sort((a, b) -> a.start.compareTo(b.start));
        return out;
    }

    private static EventWriter.Draft shift(List<EventTemplates.Template> templates, String title, LocalDate day) {
        for (EventTemplates.Template t : templates) {
            if (t.slot == 0 && title.equalsIgnoreCase(t.name)) return t.on(day).get(0);
        }
        return null;
    }

    private static int[] header(List<String> row) {
        int[] at = empty();
        boolean[] used = new boolean[row.size()];
        for (int k = 0; k < HEAD.length; k++) {
            search:
            for (String word : HEAD[k]) {
                for (int c = 0; c < row.size(); c++) {
                    String name = row.get(c).trim().toLowerCase(Locale.ROOT);
                    // One-letter words must be the whole name.
                    if (used[c] || !(word.length() < 3 && word.codePointAt(0) < 128 || word.length() == 1
                            ? name.equals(word) : name.contains(word))) continue;
                    if (DAY.matcher(name).find()) continue;
                    at[HEAD_KIND[k]] = c;
                    used[c] = true;
                    break search;
                }
            }
        }
        // "Start Date" and "開始日期" are the day, not the time.
        if (at[START] >= 0 && row.get(at[START]).toLowerCase(Locale.ROOT).matches(".*(date|日期|日$).*")) {
            if (at[DATE] < 0) at[DATE] = at[START];
            at[START] = -1;
        }
        return at[DATE] >= 0 && (at[TITLE] >= 0 || at[START] >= 0) ? at : null;
    }

    private static int[] empty() {
        int[] at = new int[COLUMNS];
        java.util.Arrays.fill(at, -1);
        return at;
    }

    /** Without a header: the first cell that is a date, the times after it, and the first other text. */
    private static int[] guess(List<List<String>> rows, LocalDate today) {
        for (List<String> row : rows.subList(0, Math.min(10, rows.size()))) {
            int[] at = empty();
            for (int c = 0; c < row.size(); c++) {
                String v = row.get(c).trim();
                if (v.isEmpty()) continue;
                boolean time = CLOCK.matcher(v).find();
                if (at[DATE] < 0 && !time && day(v, today) != null) at[DATE] = c;
                else if (time && at[START] < 0) at[START] = c;
                else if (time && at[END] < 0) at[END] = c;
                else if (at[TITLE] < 0 && !v.matches("[週周星期一二三四五六日天（）()\\d.]+")) at[TITLE] = c;
                else if (at[TITLE] >= 0 && at[PLACE] < 0 && !v.matches("[週周星期一二三四五六日天（）()\\d.]+")) at[PLACE] = c;
            }
            if (at[DATE] >= 0 && at[TITLE] >= 0) return at;
        }
        return null;
    }

    private static String cell(List<String> row, int c) {
        return c < 0 || c >= row.size() ? "" : row.get(c).trim();
    }

    static LocalDate day(String v, LocalDate today) {
        try {
            Matcher p = PLAIN_DAY.matcher(v);
            if (p.find()) {
                return LocalDate.of(Integer.parseInt(p.group(1)), Integer.parseInt(p.group(2)), Integer.parseInt(p.group(3)));
            }
            Matcher m = DAY.matcher(v);
            if (!m.find()) return null;
            int month = Integer.parseInt(m.group(2));
            int dom = Integer.parseInt(m.group(3));
            if (m.group(1) != null) {
                int year = Integer.parseInt(m.group(1));
                // 115/12/28 is a year of the Republic of China calendar.
                return LocalDate.of(year < 200 ? year + 1911 : year, month, dom);
            }
            LocalDate d = LocalDate.of(today.getYear(), month, dom);
            return ChronoUnit.DAYS.between(d, today) > 180 ? d.plusYears(1) : d;
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    /** @param second the second time in the cell instead of the first */
    private static LocalTime clock(String v, boolean second) {
        Matcher m = CLOCK.matcher(v);
        if (!m.find() || second && !m.find()) return null;
        int h = Integer.parseInt(m.group(2));
        int min = Integer.parseInt(m.group(3));
        String half = ((m.group(1) == null ? "" : m.group(1)) + (m.group(4) == null ? "" : m.group(4))).toUpperCase(Locale.ROOT);
        if ((half.contains("下午") || half.contains("PM")) && h < 12) h += 12;
        if ((half.contains("上午") || half.contains("AM")) && h == 12) h = 0;
        return h > 24 || min > 59 ? null : LocalTime.of(h % 24, min);
    }

    static List<List<String>> rows(String text) {
        String t = text.startsWith("\uFEFF") ? text.substring(1) : text;
        String head = t.substring(0, Math.min(2000, t.length()));
        char sep = ',';
        for (char c : new char[]{'\t', ';'}) {
            if (head.chars().filter(x -> x == c).count() > head.chars().filter(x -> x == ',').count()) sep = c;
        }
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i <= t.length(); i++) {
            char c = i < t.length() ? t.charAt(i) : '\n';
            if (quoted && i < t.length()) {
                if (c != '"') cell.append(c);
                else if (i + 1 < t.length() && t.charAt(i + 1) == '"') cell.append(t.charAt(i++));
                else quoted = false;
            } else if (c == '"' && cell.length() == 0) {
                quoted = true;
            } else if (c == sep || c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                if (c == '\n') {
                    if (row.stream().anyMatch(x -> !x.trim().isEmpty())) out.add(row);
                    row = new ArrayList<>();
                }
            } else if (c != '\r') {
                cell.append(c);
            }
        }
        return out;
    }

    // ===================== Writing =====================

    static String write(List<CalendarEvent> events, boolean withNotes, Function<CalendarEvent, String> note, ZoneId zone) {
        // Excel reads the file as UTF-8 only when it begins with this mark.
        StringBuilder sb = new StringBuilder("\uFEFF");
        line(sb, "日期", "星期", "開始", "結束日期", "結束", "小時", "標題", "地點", "日曆", "狀態",
                withNotes ? "金額" : null, withNotes ? "說明" : null);
        for (CalendarEvent ev : events) {
            LocalDate day = LocalDate.ofEpochDay(ev.startEpochDay);
            long min = Stats.minutes(ev);
            double money = Stats.money(ev);
            LocalDate last = LocalDate.ofEpochDay(ev.endEpochDay);
            line(sb, day.toString().replace('-', '/'), Repeat.weekday(day.getDayOfWeek().getValue()),
                    ev.allDay ? "" : CalendarEvent.formatHm(ev.beginMillis, zone), last.toString().replace('-', '/'),
                    ev.allDay || !ev.hasExplicitEnd ? "" : CalendarEvent.formatHm(ev.endMillis, zone),
                    min == 0 ? "" : String.format(Locale.US, "%.2f", min / 60.0),
                    ev.title, ev.location, ev.calendarName, ev.statusLabel,
                    !withNotes ? null : money == 0 ? "" : String.valueOf(Math.round(money)), withNotes ? note.apply(ev) : null);
        }
        return sb.toString();
    }

    private static void line(StringBuilder sb, String... cells) {
        boolean first = true;
        for (String c : cells) {
            if (c == null) continue;
            if (!first) sb.append(',');
            first = false;
            // A spreadsheet would run a text that begins like this as a formula.
            String v = c.matches("(?s)[=+@\\-].*") ? "'" + c : c;
            sb.append(v.matches("(?s).*[\",\r\n].*") ? "\"" + v.replace("\"", "\"\"") + "\"" : v);
        }
        sb.append("\r\n");
    }
}
