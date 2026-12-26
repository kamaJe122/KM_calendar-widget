package io.github.kamaje122.calwidget;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a spoken Chinese sentence into events. Works by rules on the phone itself, without a network.
 * Whatever had to be assumed is put into {@link Item#note}, for the user to see before anything is saved.
 */
final class SpokenEvents {

    static final class Item {
        String title = "";
        String location = "";
        String description = "";
        boolean allDay;
        /** For an all-day event only the dates count, and {@code end} is its last day. */
        LocalDateTime start;
        LocalDateTime end;
        Repeat repeat = new Repeat();
        /** Null when nothing was said about it; empty for "no reminder". */
        List<Integer> reminders;
        /** What was assumed, in plain words; may be empty. */
        String note = "";
    }

    /** The events, in the order they were said. Empty when no day and no time was heard. */
    final List<Item> items = new ArrayList<>();
    /** The calendar that was named, as it was said; may be empty. */
    String calendar = "";
    /** Why there are no events, or "". */
    String problem = "";

    private static final int MAX_ITEMS = 10;
    private static final int MAX_TITLE = 60;
    /** Stands where something was taken out, so that words on both sides are not read as one. */
    static final char GAP = '\u0001';

    // ===================== Words =====================

    /** 0–99, or a number in digits. */
    static final String NUM = "(?:\\d{1,4}|[二三四五六七八九]?十[一二三四五六七八九]?|廿[一二三四五六七八九]?"
            + "|[零〇一二兩三四五六七八九])";
    static final String PERIOD = "凌晨|清晨|早晨|一早|早上|上午|中午|下午|午後|傍晚|晚上|晚間|夜裡|半夜|深夜|午夜"
            + "|今早|明早|今晚|明晚";
    private static final String HOUR = "(?:\\d{1,2}|二十[一二三四]?|十[一二三四五六七八九]?|[零〇一二兩三四五六七八九])";
    private static final Pattern CLOCK = Pattern.compile("(?i)(?:(" + PERIOD + "|[ap]\\.?m\\.?)\\s*的?\\s*)?(?:"
            + "(\\d{1,2})\\s*(?::\\s*(\\d{2})(?!\\d)|(?=[ap]\\.?m\\b))"
            + "|(" + HOUR + ")\\s*[點時](?![心段間候式])\\s*(半|整|[一二兩三123]\\s*刻"
            + "|" + NUM + "\\s*分(?!鐘)|[零〇][一二三四五六七八九]\\s*分?"
            + "|[二三四五]?十[一二三四五六七八九]?+(?![個人位天次])|[0-5]\\d(?![\\d個人位天次]))?"
            + ")\\s*([ap]\\.?m\\b\\.?)?");
    private static final Pattern PERIOD_ONLY = Pattern.compile("(" + PERIOD + ")(?![茶覺場餐飯班])");

    static final String WEEK = "(?:週|星期|禮拜)";
    static final String DAY = "[一二三四五六日天]";
    /** One more weekday right after another, as in 每週一三五, but not 週五一起 or 週三三點. */
    private static final String MORE_DAY = "[一二三四五六日](?![起定個點時月號天些樣直共位人次半下張台家杯本條樓十百千\\d])";
    private static final Pattern DATE = Pattern.compile("(大後天|後天|隔天|隔日|翌日|明天|明日|今天|今日|昨天|昨日|前天)"
            + "|(" + NUM + ")\\s*(天|個?" + WEEK + "|個月)\\s*[之以]?後"
            + "|(下下|下|這|本|上)?個?" + WEEK + "(?:\\s*的\\s*" + WEEK + ")?(六\\s*日(?![本期記子常])|" + DAY + "|末)"
            + "|(?:(\\d{4}|明|今|後)\\s*[年/-]\\s*)?(" + NUM + ")\\s*[月/-]\\s*(" + NUM + ")(?!\\d|\\s*[個次])\\s*[日號]?"
            + "|(下個?月|這個?月|本月)?\\s*的?\\s*(" + NUM + ")\\s*(?:號(?![線樓門館店球房室]|出口|公車)|日(?![本記文語劇式遊]))"
            + "|(下個?|這個?|本|" + NUM + ")?月底");

    /** Name, month, day, and 1 when that is a day of the lunar calendar. */
    private static final Object[][] FESTIVALS = {
            {"元旦", 1, 1, 0}, {"白色情人節", 3, 14, 0}, {"七夕", 7, 7, 1}, {"情人節", 2, 14, 0}, {"婦女節", 3, 8, 0},
            {"愚人節", 4, 1, 0}, {"兒童節", 4, 4, 0}, {"勞動節", 5, 1, 0}, {"父親節", 8, 8, 0}, {"教師節", 9, 28, 0},
            {"國慶", 10, 10, 0}, {"雙十節", 10, 10, 0}, {"萬聖節", 10, 31, 0}, {"平安夜", 12, 24, 0}, {"聖誕夜", 12, 24, 0},
            {"聖誕節", 12, 25, 0}, {"跨年", 12, 31, 0}, {"除夕", 1, 0, 1}, {"小年夜", 1, -1, 1}, {"春節", 1, 1, 1},
            {"元宵", 1, 15, 1}, {"端午", 5, 5, 1}, {"中元", 7, 15, 1}, {"中秋", 8, 15, 1}, {"重陽", 9, 9, 1}};
    private static final Pattern LUNAR = Pattern.compile("(?:農曆|陰曆)\\s*(?:的\\s*)?(正|臘|" + NUM + ")\\s*月\\s*初?(" + NUM + ")\\s*[日號]?"
            + "|(?:(?:農曆|過年|大年)\\s*|(?<![國高中a-zA-Z]))初([一二三四五六七八九])(?![學班生級次步中新])");
    private static final Pattern NTH_WEEKDAY = Pattern.compile("(?:(下下|下|這|本)個?月\\s*的?\\s*|(" + NUM + ")\\s*月\\s*的?\\s*)?"
            + "(第\\s*[一二三四1-4]|最後一?)\\s*個?\\s*" + WEEK + "(" + DAY + ")");
    /** A week or month without the day in it. */
    private static final Pattern VAGUE = Pattern.compile("(下下|下)個?(?:" + WEEK + "|(月))(?!\\s*的?\\s*(?:" + DAY + "|末|底|第|" + WEEK
            + "|" + NUM + "\\s*[號日]))");
    private static final Pattern UNKNOWN = Pattern.compile("年底|年初|月初|月中|清明|冬至|過年|母親節");

    private static final String EVERY = "每\\s*(隔\\s*)?(?:(" + NUM + ")\\s*)?個?";
    private static final Pattern REPEAT = Pattern.compile("天天|每一天|每個?(?=早上|晚上|中午|下午)"
            + "|(?:每個?)?(?:平日|工作日(?![曆誌])|上班日)|每半年|每一?季"
            + "|" + EVERY + "(?:(天|日)"
            + "|" + WEEK + "\\s*的?\\s*(?:" + WEEK + ")?(末|" + DAY + "\\s*[到至~-]\\s*" + WEEK + "?" + DAY
            + "|" + DAY + "(?:\\s*(?:[、,和跟與及]\\s*(?:每個?)?" + WEEK + "?\\s*)?(?:每個?)?" + WEEK + "?" + MORE_DAY + ")*)?"
            + "|月\\s*的?\\s*(?:(" + NUM + ")\\s*[號日]|(第\\s*[一二三四1-4]|最後一?)\\s*個?\\s*" + WEEK + "(" + DAY + "))?"
            + "|年\\s*的?)");

    private static final String HOURS = "(?:小時|鐘頭)";
    static final String LENGTH = "(?:" + NUM + "\\s*個?\\s*半?\\s*" + HOURS + "\\s*半?(?:\\s*又?\\s*" + NUM + "\\s*分鐘?)?"
            + "|半\\s*個?\\s*" + HOURS + "|" + NUM + "\\s*分鐘)";
    static final String AHEAD = "(?:" + LENGTH + "|" + NUM + "\\s*分|" + NUM + "\\s*天|" + NUM + "\\s*個?" + WEEK + ")";
    private static final String MORE_AHEAD = "(?:\\s*(?:[、,和跟與及]|還有)\\s*" + AHEAD + ")*";
    private static final String REMIND = "(?:再|先|要|就|請|都|也|各)*(?:提醒|通知|叫)(?:我|一下|一次)*";
    private static final Pattern NO_REMINDER = Pattern.compile("(?:不用|不要|不必|不需要?|別)(?:再|先)?(?:提醒|通知)我?");
    private static final Pattern REMIND_AT = Pattern.compile(
            "(當天|前一天|前\\s*" + NUM + "\\s*天)\\s*(" + CLOCK.pattern().replace("(?i)", "") + ")\\s*" + REMIND);
    private static final Pattern REMIND_AHEAD = Pattern.compile("(?:提前|提早|事先|前)\\s*(" + AHEAD
            + MORE_AHEAD + ")\\s*(?:" + REMIND + "|(?=[，,。；;！!？?\\n\u0001]|$))"
            + "|(" + AHEAD + MORE_AHEAD + ")\\s*[之以]?前\\s*" + REMIND
            + "|" + REMIND + "\\s*(" + AHEAD + MORE_AHEAD + ")\\s*[之以]?前");
    private static final Pattern LATER = Pattern.compile("(?:再?過\\s*)?(" + LENGTH + ")\\s*[之以]?後|再?過\\s*(" + LENGTH + ")");
    private static final Pattern LASTS = Pattern.compile("(?<!提前|提早|早|晚|前)(?:(?<=會)開|長度|大概|大約|約|總共|一共|共|為期|持續|預計|需要|花)?\\s*(?<![零一二兩三四五六七八九十\\d])(" + LENGTH + ")(?:左右)?");
    private static final Pattern LASTS_DAYS = Pattern.compile("(?<![第每前])(" + NUM + ")\\s*天(?!\\s*[之以]?[後前內份期])");
    private static final Pattern TIMES = Pattern.compile("(?:總共|一共|共|上|重複)?\\s*(?<!第)(" + NUM + ")\\s*[次堂](?!元)");
    static final Pattern ALL_DAY = Pattern.compile("一?整天|全天|一天到晚");

    /** Right after a time: 三點前, but not 三點前往. */
    private static final Pattern BY_THEN = Pattern.compile("(?<=" + GAP + ")\\s*[之以]?前(?![往進同任男女])");
    private static final Pattern DAYS_ON_END = Pattern.compile("(?:一連|連續|連)\\s*(" + NUM + ")\\s*天");

    static final String STOPS = "，,。；;！!？?\\n";
    private static final String TO = "(?:一直)?[到至~–—-]";
    static final Pattern ENDS_WITH_TO = Pattern.compile(TO + "\\s*$");
    private static final Pattern LINK = Pattern.compile("\\s*[、,和跟與及]\\s*(?:還有\\s*)?");
    private static final Pattern NEXT_ONE = Pattern.compile("然後|接著|再來|另外|還有|以及");

    private static final Pattern CALENDAR = Pattern.compile("(?:請)?(?:幫我)?(?:(?:新增|安排|放|加|存|記|寫|排|用)\\s*(?:到|在|進|入)*|在|到)\\s*"
            + "[「『]?([^" + STOPS + GAP + "「」『』到在存放加增]{0,20}?)[」』]?\\s*的?\\s*(?:這個)?(?:日曆|行事曆|資料庫)(?:上面|裡面|上|裡|內|中)?"
            + "\\s*(?:新增|安排|加入|建立)?");
    private static final Pattern NAMED = Pattern.compile("(?:標題|名稱|名字)\\s*(?:是|叫做?|為|:)?\\s*([^" + STOPS + GAP + "]+)");
    private static final Pattern NOTED = Pattern.compile("備註\\s*(?:是|寫|為|:)?\\s*([^" + STOPS + "]+)");
    private static final Pattern PLACED = Pattern.compile("(?:地點|地址|位置)\\s*(?:是|在|為|:)?\\s*([^" + STOPS + GAP + "]+)");

    static final String VERB = "(?:開會|會議|集合|碰面|運動|健身|面試|彩排|演出|表演|參加|討論|報到|回診|復健|出席|舉行|舉辦|進行|主持"
            + "|直播|活動|工作|露營|烤肉|慶生|求婚|結婚|跨年|體檢|約會|比賽|考試|錄影|錄音|"
            + "[開吃喝見上拍錄剪看聽打練聚聊約買領拿接搭做辦玩唱跑游讀考教洗修等排住過談畫寫簽交送有])";
    static final String PLACE_END = "(?:車站|公司|大學|高中|國中|國小|中心|百貨|咖啡|線上|"
            + "(?:會議|教)?室\\s*[A-Za-z0-9]{1,3}|[站店館院所廳校園棚廟寺場局港區村鎮鄉市縣町巷樓室家]|[路街巷弄段]\\s*[\\d一二三四五六七八九十之-]+\\s*號(?:\\s*[\\d一二三四五六七八九十]+\\s*樓)?)"
            + "(?:門口|對面|旁邊|附近|裡面|裡)?";
    private static final String IN_PLACE = "[^" + STOPS + GAP + "\\s跟和與]";
    private static final Pattern PLACE = Pattern.compile("(?<![正現還存實])在\\s*(" + IN_PLACE + "{0,20}?" + PLACE_END + ")"
            + "(?=$|[" + STOPS + GAP + "\\s跟和與]|的?" + VERB + ")");
    private static final Pattern PLACE_BEFORE_VERB = Pattern.compile("(?<![正現還存實])在\\s*(?!" + VERB + ")("
            + IN_PLACE + "{2,15}?)(?=的?" + VERB + "|[" + STOPS + GAP + "\\s]|$)");
    /** Going somewhere: the words stay in the title, the place is filled in as well. */
    private static final Pattern GOING = Pattern.compile("(?:去|到)\\s*(" + IN_PLACE + "{1,18}?" + PLACE_END + ")"
            + "(?=$|[" + STOPS + GAP + "\\s跟和與]|" + VERB + ")");

    // ===================== What was said about the time =====================

    static final class Clock {
        String period = "";
        int hour;
        int minute;
        boolean leadingZero;
    }

    static final int T_REPEAT = 0;
    static final int T_DATE = 1;
    static final int T_CLOCK = 2;
    static final int T_PERIOD = 3;
    /** Nothing that can be used, only {@code note}. */
    static final int T_REMARK = 4;

    static final class Token {
        int type;
        int from;
        int to;
        LocalDate date;
        /** A festival: its name stays in the title. */
        boolean festival;
        boolean lunar;
        /** Only a week or a month was named. */
        boolean vague;
        /** 隔天: counted from the day before it in the sentence. */
        boolean nextDay;
        /** What had to be assumed about the day. */
        String note = "";
        /** Said as nothing but a weekday, which may only explain a date next to it. */
        boolean bareWeekday;
        /** Said as nothing but the number of the day, as in 五號. */
        boolean bareDay;
        boolean weekend;
        Repeat repeat;
        Clock clock;
        String period = "";
    }

    /** One event while the sentence is being read. */
    private static final class Part {
        /** The day was only named as a weekday, such as 週六. */
        boolean weekday;
        int from;
        int to;
        final List<LocalDate> dates = new ArrayList<>();
        LocalDate endDate;
        boolean weekend;
        Repeat repeat;
        Clock clock;
        Clock endClock;
        String period = "";
        /** "From Monday to Friday at nine": the time counts for each of the days. */
        boolean eachDay;
        /** The day comes from the name of a festival, and gives way to a real date. */
        boolean festival;
        boolean lunar;
        final List<String> notes = new ArrayList<>();

        boolean hasDay() {
            return !dates.isEmpty() || repeat != null;
        }

        boolean hasTime() {
            return clock != null || !period.isEmpty();
        }
    }

    /** Finds the next date with this lunar month and day, or null. */
    interface Lunar {
        LocalDate next(int month, int day, LocalDate from);
    }

    private final LocalDateTime now;
    private final LocalDate today;
    private final Lunar lunar;

    SpokenEvents(LocalDateTime now, Lunar lunar) {
        this.now = now;
        this.lunar = lunar;
        this.today = now.toLocalDate();
    }

    static SpokenEvents parse(String sentence, LocalDateTime now, Lunar lunar) {
        SpokenEvents out = new SpokenEvents(now, lunar);
        out.read(normalize(sentence == null ? "" : sentence));
        return out;
    }

    private void read(String s) {
        if (s.trim().isEmpty()) {
            problem = "請說或輸入要排的行程";
            return;
        }
        if (Pattern.compile("每個?月\\s*的?\\s*(?:月?底|最後一天)").matcher(s).find()) {
            problem = "還不能排「每個月底」，請改說一個日期，例如「每個月二十八號」";
            return;
        }
        StringBuilder text = new StringBuilder(s);
        Matcher cal = CALENDAR.matcher(text);
        if (cal.find()) {
            calendar = cal.group(1).trim();
            blank(text, cal.start(), cal.end());
        }
        // "Remind me at eight the evening before" has a time in it that is not the event's own.
        List<Object[]> remindAt = new ArrayList<>();
        Matcher at = REMIND_AT.matcher(text);
        while (at.find()) {
            Matcher c = CLOCK.matcher(at.group(2));
            if (!c.find()) continue;
            Integer days = at.group(1).equals("當天") ? Integer.valueOf(0) : at.group(1).equals("前一天") ? Integer.valueOf(1)
                    : number(at.group(1).replaceAll("[前天\\s]", ""));
            Clock clock = clockOf(c, text, at.start(2));
            if (days == null || clock == null) continue;
            remindAt.add(new Object[]{at.start(), days, clock});
            blank(text, at.start(), at.end());
        }

        List<Part> parts = split(text, tokens(text));
        LocalDateTime before = null;
        LocalDate day = null;
        Repeat again = null;
        for (Part p : parts) {
            if (!p.hasDay() && p.hasTime() && again != null) p.repeat = again.copy();
            String words = text.substring(p.from, p.to);
            List<Object[]> own = new ArrayList<>();
            for (Object[] r : remindAt) if ((int) r[0] >= p.from && (int) r[0] < p.to) own.add(r);
            List<Item> found = resolve(p, new StringBuilder(words), own, day, before);
            if (found.isEmpty()) {
                if (problem.isEmpty()) problem = String.join("；", p.notes);
                continue;
            }
            before = found.get(0).allDay ? null : found.get(0).start;
            again = p.repeat;
            day = p.repeat == null ? found.get(0).start.toLocalDate() : null;
            items.addAll(found);
        }
        while (items.size() > MAX_ITEMS) items.remove(items.size() - 1);
        // "At three and at five, take the pills": the name was only said once.
        for (int i = items.size() - 2; i >= 0; i--) {
            Item a = items.get(i);
            Item b = items.get(i + 1);
            if (!a.title.isEmpty()) continue;
            a.title = b.title;
            if (a.location.isEmpty()) a.location = b.location;
        }
        Matcher unknown = UNKNOWN.matcher(s);
        if (!items.isEmpty()) problem = "";
        else if (problem.isEmpty()) problem = unknown.find() ? "不知道「" + unknown.group() + "」是哪一天，請改說日期，例如「三月五號」"
                : "聽不出是哪一天、幾點，請在上面補上，例如「明天下午三點」";
    }

    /** The words of a sentence without a day or a time, as a title to start from. */
    static String titleOnly(String sentence) {
        return new SpokenEvents(LocalDateTime.now(), null).title(new StringBuilder(normalize(sentence)), new Item());
    }

    // ===================== Finding days and times =====================

    List<Token> tokens(CharSequence s) {
        List<Token> out = new ArrayList<>();
        Matcher repeat = REPEAT.matcher(s);
        Matcher date = DATE.matcher(s);
        Matcher clock = CLOCK.matcher(s);
        Matcher period = PERIOD_ONLY.matcher(s);
        for (Matcher m : new Matcher[]{repeat, date, clock, period}) m.useTransparentBounds(true);
        for (int i = 0; i < s.length(); ) {
            Token t = null;
            if (repeat.region(i, s.length()).lookingAt()) t = repeatOf(repeat);
            if (t == null && clock.region(i, s.length()).lookingAt()) {
                Clock c = clockOf(clock, s, i);
                if (c != null) {
                    t = new Token();
                    t.type = T_CLOCK;
                    t.clock = c;
                    t.to = clock.end();
                }
            }
            if (t == null) t = specialDay(s, i);
            if (t == null && date.region(i, s.length()).lookingAt()) {
                t = dateOf(date, s, i > 0 && "路街巷弄段之-".indexOf(s.charAt(i - 1)) >= 0);
            }
            if (t == null && period.region(i, s.length()).lookingAt()) {
                t = new Token();
                t.type = T_PERIOD;
                t.period = period.group(1);
                t.to = period.end();
            }
            if (t == null) {
                i++;
                // Not in the middle of a number.
                while (i < s.length() && Character.isDigit(s.charAt(i)) && Character.isDigit(s.charAt(i - 1))) i++;
                continue;
            }
            t.from = i;
            out.add(t);
            i = Math.max(i + 1, t.to);
        }
        return out;
    }

    /** Festivals, lunar dates, "the first Monday of next month", and weeks or months without a day. */
    private Token specialDay(CharSequence s, int at) {
        Token t = new Token();
        t.type = T_DATE;
        Matcher m = LUNAR.matcher(s).useTransparentBounds(true).region(at, s.length());
        if (m.lookingAt()) {
            Integer month = m.group(1) == null ? Integer.valueOf(1) : m.group(1).equals("正") ? Integer.valueOf(1)
                    : m.group(1).equals("臘") ? Integer.valueOf(12) : number(m.group(1));
            Integer day = number(m.group(2) != null ? m.group(2) : m.group(3));
            t.date = month == null || day == null || lunar == null ? null : lunar.next(month, day, today);
            if (t.date == null) return null;
            t.to = m.end();
            t.lunar = true;
            t.note = "農曆 " + month + "/" + day + " 是 " + shortDate(t.date);
            return t;
        }
        m = NTH_WEEKDAY.matcher(s).useTransparentBounds(true).region(at, s.length());
        if (m.lookingAt()) {
            int nth = m.group(3).startsWith("最後") ? -1 : number(m.group(3).replaceAll("[第\\s]", ""));
            DayOfWeek dow = DayOfWeek.of(weekday(m.group(4).charAt(0)));
            LocalDate mo = today.withDayOfMonth(1);
            Integer named = m.group(2) == null ? null : number(m.group(2));
            if (named != null && (named < 1 || named > 12)) return null;
            if (named != null) mo = mo.withMonth(named).plusYears(named < today.getMonthValue() ? 1 : 0);
            if (m.group(1) != null) mo = mo.plusMonths(m.group(1).equals("下下") ? 2 : m.group(1).equals("下") ? 1 : 0);
            t.date = inMonth(mo, nth, dow);
            if (m.group(1) == null && named == null && t.date.isBefore(today)) t.date = inMonth(mo.plusMonths(1), nth, dow);
            t.to = m.end();
            return t;
        }
        m = VAGUE.matcher(s).region(at, s.length());
        if (m.lookingAt()) {
            int n = m.group(1).equals("下下") ? 2 : 1;
            t.date = m.group(2) != null ? today.withDayOfMonth(1).plusMonths(n)
                    : today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(n);
            t.to = m.end();
            t.vague = true;
            t.note = "沒說「" + m.group() + "」的哪一天，先排在 " + shortDate(t.date);
            return t;
        }
        for (Object[] f : FESTIVALS) {
            String name = (String) f[0];
            if (at + name.length() > s.length() || !name.contentEquals(s.subSequence(at, at + name.length()))) continue;
            int month = (int) f[1];
            int day = (int) f[2];
            if ((int) f[3] == 1) {
                // New Year's Eve is the day before the first day, whatever its own number is.
                LocalDate d = lunar == null ? null : lunar.next(month, Math.max(1, day), today.plusDays(Math.max(0, 1 - day)));
                if (d == null) return null;
                t.date = d.plusDays(Math.min(0, day - 1));
                t.lunar = true;
            } else {
                t.date = LocalDate.of(today.getYear(), month, day);
                if (t.date.isBefore(today)) t.date = t.date.plusYears(1);
            }
            t.festival = true;
            t.to = at + name.length();
            t.note = name + "是 " + shortDate(t.date);
            return t;
        }
        return null;
    }

    private static LocalDate inMonth(LocalDate month, int nth, DayOfWeek dow) {
        return month.with(nth < 0 ? TemporalAdjusters.lastInMonth(dow) : TemporalAdjusters.dayOfWeekInMonth(nth, dow));
    }

    private String shortDate(LocalDate d) {
        return (d.getYear() == today.getYear() ? "" : d.getYear() + "/") + d.getMonthValue() + "/" + d.getDayOfMonth();
    }

    private List<Part> split(StringBuilder s, List<Token> tokens) {
        List<Part> parts = new ArrayList<>();
        Part cur = new Part();
        parts.add(cur);
        Token last = null;
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.type == T_REMARK) {
                cur.notes.add(t.note);
                blank(s, t.from, t.to);
                continue;
            }
            int gapFrom = last == null ? cur.from : last.to;
            String gap = s.substring(gapFrom, t.from);
            boolean next = last != null && gap.trim().replace("的", "").isEmpty();
            Matcher to = ENDS_WITH_TO.matcher(gap);
            boolean until = to.find();
            boolean used = false;

            if (t.festival) {
                boolean fresh = !cur.hasDay() && !cur.period.startsWith("今") && !cur.period.startsWith("明");
                boolean yearly = cur.repeat != null && cur.repeat.freq == Repeat.YEARLY && cur.dates.isEmpty();
                // "Tomorrow, buy Christmas presents": only words, unless a new clause begins with it.
                if (!fresh && !yearly && !gap.matches(".*[" + STOPS + "]\\s*")) continue;
            } else if (t.type == T_DATE && cur.festival && !cur.hasTime() && cur.repeat == null && !until) {
                cur.dates.clear(); // a real date counts for more
                cur.notes.clear();
                cur.festival = false;
                cur.lunar = false;
            }

            if (until && t.type == T_CLOCK && cur.clock != null && cur.endClock == null) {
                cur.endClock = t.clock;
                used = true;
            } else if (until && t.type == T_DATE && cur.repeat != null) {
                cur.repeat.until = t.date;
                used = true;
            } else if (until && t.type == T_DATE && cur.hasDay() && cur.endDate == null && !(cur.clock != null
                    && cur.endClock != null)) {
                cur.endDate = after(t, cur.dates.get(0));
                used = true;
            } else if (next && t.type == T_CLOCK && last.type == T_DATE && cur.endDate != null && cur.clock != null
                    && cur.endClock == null) {
                cur.endClock = t.clock; // Friday at eight to Sunday at five
                used = true;
            } else if (until && t.type == T_DATE && cur.clock != null && cur.endClock == null && i + 1 < tokens.size()
                    && tokens.get(i + 1).type == T_CLOCK) {
                cur.endDate = after(t, cur.dates.isEmpty() ? today : cur.dates.get(0));
                used = true;
            } else if (t.type == T_REPEAT && t.repeat.freq == Repeat.DAILY && t.repeat.interval == 1 && cur.endDate != null
                    && cur.repeat == null && cur.clock == null) {
                used = true; // from Monday to Friday, every day at nine
            } else if (t.type == T_REPEAT && t.date == null && cur.repeat == null && cur.dates.size() == 1 && cur.endDate == null
                    && (t.repeat.freq == Repeat.YEARLY || gap.replace(String.valueOf(GAP), "").trim().matches("(?:開始|起)?[,，、]?"))) {
                cur.repeat = t.repeat; // from tomorrow on, every day; on May 20, every year
                if (last.vague) cur.notes.clear();
                if (gap.trim().length() < 4) blank(s, gapFrom, t.from);
                used = true;
            } else if (t.type == T_DATE && last != null && last.type == T_DATE && !cur.dates.isEmpty() && cur.endDate == null
                    && cur.repeat == null) {
                if (LINK.matcher(gap).matches() || t.bareWeekday && last.bareWeekday && gap.trim().isEmpty()) {
                    cur.dates.add(after(t, cur.dates.get(0)));
                    used = true;
                } else if (t.bareWeekday && !last.bareWeekday && gap.trim().replaceAll("[（(]", "").isEmpty()) {
                    used = true; // 3/5 (Friday)
                }
            }
            if (used) {
                if (!t.note.isEmpty()) cur.notes.add(t.note);
                if (until) blank(s, gapFrom + to.start(), t.from);
                if (!t.festival) blank(s, t.from, t.to);
                if (t.type != T_REPEAT) last = t;
                continue;
            }

            // "Prepare the day after tomorrow's report by tomorrow at three": that day is part of the name.
            if (t.type == T_DATE && !cur.hasDay() && s.indexOf("的", t.to) == t.to && i + 1 < tokens.size()) {
                Token n = tokens.get(i + 1);
                if (n.type == T_DATE && s.indexOf("的", n.to) != n.to && n.from > t.to + 1
                        && !ENDS_WITH_TO.matcher(s.substring(t.to, n.from)).find()) continue;
            }
            boolean dayTwice = (t.type == T_DATE || t.type == T_REPEAT) && cur.hasDay();
            if (dayTwice && t.type == T_DATE && s.indexOf("的", t.to) == t.to && (i + 1 == tokens.size()
                    || tokens.get(i + 1).type != T_CLOCK && tokens.get(i + 1).from > t.to + 1)) continue;
            boolean timeTwice = t.type == T_CLOCK && (cur.clock != null || !cur.period.isEmpty() && !t.clock.period.isEmpty())
                    || t.type == T_PERIOD && cur.hasTime();
            // A date that names the first of a repeat, as in 每年三月五號.
            boolean firstOfRepeat = t.type == T_DATE && cur.repeat != null && cur.dates.isEmpty();
            // "A meeting at three, and the day after tomorrow a trip": a day after words that already have a time,
            // with more words behind it, begins something new.
            boolean nextDay = (t.type == T_DATE || t.type == T_REPEAT) && !cur.hasDay() && cur.hasTime()
                    && (parts.size() > 1 || gap.matches("(?s).*(?:[" + STOPS + "]|" + NEXT_ONE.pattern() + ")\\s*"))
                    && hasWords(gap) && hasWords(s.substring(t.to));
            if (dayTwice && !firstOfRepeat || timeTwice || nextDay) {
                int cut = cutBetween(s, cur, gapFrom, t.from);
                cur.to = cut;
                cur = new Part();
                cur.from = cut;
                parts.add(cur);
            }
            switch (t.type) {
                case T_REPEAT:
                    cur.repeat = t.repeat;
                    if (t.date != null) cur.dates.add(t.date);
                    break;
                case T_DATE:
                    cur.dates.add(t.date);
                    cur.weekend = t.weekend;
                    cur.weekday = t.bareWeekday;
                    cur.festival = t.festival;
                    cur.lunar = t.lunar;
                    break;
                case T_CLOCK:
                    cur.clock = t.clock;
                    cur.eachDay = cur.endDate != null;
                    break;
                default:
                    cur.period = t.period;
            }
            if (!t.note.isEmpty() && !(t.vague && cur.repeat != null)) cur.notes.add(t.note);
            if (!t.festival) blank(s, t.from, t.to);
            last = t;
        }
        cur.to = s.length();
        return parts;
    }

    /** Whether there is a name for an event in it, and not only a place or a reminder. */
    private boolean hasWords(String s) {
        StringBuilder words = new StringBuilder(s);
        reminders(words);
        return !title(words, new Item()).isEmpty();
    }

    private static boolean hasWordsNext(CharSequence s, int at) {
        return at < s.length() && s.charAt(at) != GAP && !Character.isWhitespace(s.charAt(at)) && STOPS.indexOf(s.charAt(at)) < 0;
    }

    /** Where the words of one event end and those of the next begin. */
    private int cutBetween(StringBuilder s, Part cur, int from, int to) {
        int stop = -1;
        for (int i = from; i < to; i++) if (STOPS.indexOf(s.charAt(i)) >= 0) stop = i;
        if (stop >= 0 && hasWords(s.substring(cur.from, stop))) return stop + 1;
        Matcher m = NEXT_ONE.matcher(s.substring(from, to));
        int cut = to;
        while (m.find()) cut = from + m.start();
        return cut;
    }

    /** An end that was said without its month or week lies after the start. */
    static LocalDate after(Token t, LocalDate start) {
        LocalDate d = t.date;
        if (t.nextDay) return start.plusDays(1);
        if (!d.isBefore(start)) return d;
        if (t.bareWeekday) return start.with(TemporalAdjusters.nextOrSame(d.getDayOfWeek()));
        LocalDate later = d.plusMonths(1);
        return later.isBefore(start) ? d.plusYears(1) : d.getDayOfMonth() == later.getDayOfMonth()
                && ChronoUnit.DAYS.between(start, later) < 31 ? later : d.plusYears(1);
    }

    private Token dateOf(Matcher m, CharSequence s, boolean inAddress) {
        Token t = new Token();
        t.type = T_DATE;
        t.to = m.end();
        try {
            if (m.group(1) != null) {
                String w = m.group(1);
                t.nextDay = w.startsWith("隔") || w.equals("翌日");
                t.date = today.plusDays(w.equals("大後天") ? 3 : w.equals("後天") ? 2 : w.startsWith("明") || w.startsWith("隔") || w.equals("翌日") ? 1
                        : w.startsWith("昨") ? -1 : w.equals("前天") ? -2 : 0);
            } else if (m.group(2) != null) {
                Integer n = number(m.group(2));
                if (n == null) return null;
                t.date = m.group(3).equals("天") ? today.plusDays(n) : m.group(3).equals("個月")
                        ? today.plusMonths(n) : today.plusWeeks(n);
            } else if (m.group(5) != null) {
                String which = m.group(4);
                t.weekend = m.group(5).equals("末") || m.group(5).length() > 1;
                DayOfWeek dow = t.weekend ? DayOfWeek.SATURDAY : DayOfWeek.of(weekday(m.group(5).charAt(0)));
                t.bareWeekday = which == null && !t.weekend;
                LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                t.date = which == null ? today.with(TemporalAdjusters.nextOrSame(dow))
                        : monday.plusWeeks(which.equals("下下") ? 2 : which.equals("下") ? 1 : which.equals("上") ? -1 : 0)
                        .with(TemporalAdjusters.nextOrSame(dow));
                if (t.weekend && which == null && today.getDayOfWeek() == DayOfWeek.SUNDAY) t.date = today;
            } else if (m.group(7) != null) {
                // 3-5 may be anything; only 2027-3-5 is a date.
                if (m.group(6) == null && s.subSequence(m.end(7), m.start(8)).toString().contains("-")) return null;
                Integer month = number(m.group(7));
                Integer day = number(m.group(8));
                if (month == null || day == null) return null;
                String y = m.group(6);
                int year = y == null || y.equals("今") ? today.getYear() : y.equals("明") ? today.getYear() + 1
                        : y.equals("後") ? today.getYear() + 2 : Integer.parseInt(y);
                if (y == null && (month < today.getMonthValue() - 1 || month == today.getMonthValue() - 1
                        && day < today.getDayOfMonth())) year++; // more than a month ago: next year is meant
                t.date = LocalDate.of(year, month, day);
            } else if (m.group(10) != null) {
                Integer day = number(m.group(10));
                if (day == null || day < 1 || day > 31 || inAddress) return null;
                String which = m.group(9);
                t.bareDay = which == null;
                LocalDate first = today.withDayOfMonth(1).plusMonths(which != null && which.startsWith("下") ? 1 : 0);
                if (which != null) {
                    t.date = first.withDayOfMonth(day);
                } else {
                    // The next month that has such a day.
                    for (int i = 0; t.date == null; i++) {
                        LocalDate mo = first.plusMonths(i);
                        if (day <= mo.lengthOfMonth() && !mo.withDayOfMonth(day).isBefore(today)) t.date = mo.withDayOfMonth(day);
                    }
                }
            } else {
                String which = m.group(11);
                LocalDate mo = today;
                if (which != null && which.startsWith("下")) {
                    mo = today.plusMonths(1);
                } else if (which != null && !which.startsWith("這") && !which.equals("本")) {
                    Integer month = number(which);
                    if (month == null) return null;
                    mo = LocalDate.of(today.getYear(), month, 1);
                    if (month < today.getMonthValue()) mo = mo.plusYears(1);
                }
                t.date = mo.with(TemporalAdjusters.lastDayOfMonth());
            }
        } catch (DateTimeException e) {
            t.type = T_REMARK;
            t.note = "沒有「" + m.group().trim() + "」這一天，請確認日期";
        }
        return t;
    }

    private Token repeatOf(Matcher m) {
        Token t = new Token();
        t.type = T_REPEAT;
        t.to = m.end();
        Repeat r = new Repeat();
        t.repeat = r;
        String all = m.group();
        Integer n = m.group(2) == null ? Integer.valueOf(1) : number(m.group(2));
        if (n == null || n < 1) return null;
        r.interval = m.group(1) != null ? n + 1 : n; // 每隔一天 is every other day
        if (all.contains("半年") || all.contains("季")) {
            r.freq = Repeat.MONTHLY;
            r.interval = all.contains("季") ? 3 : 6;
        } else if (all.contains("平日") || all.contains("工作日") || all.contains("上班日")) {
            r.freq = Repeat.WEEKLY;
            for (int d = 1; d <= 5; d++) r.weekdays.add(d);
        } else if (all.equals("天天") || all.equals("每一天") || all.equals("每") || all.equals("每個") || m.group(3) != null) {
            r.freq = Repeat.DAILY;
        } else if (all.contains("週") || all.contains("星期") || all.contains("禮拜")) {
            boolean monthly = m.group(6) != null;
            if (monthly) {
                r.freq = Repeat.MONTHLY;
                r.monthlyByWeekday = true;
                int nth = m.group(6).startsWith("最後") ? -1 : number(m.group(6).replaceAll("[第\\s]", ""));
                t.date = nthWeekday(nth, DayOfWeek.of(weekday(m.group(7).charAt(0))));
                return t;
            }
            r.freq = Repeat.WEEKLY;
            String days = m.group(4);
            if (days == null) return t;
            if (days.equals("末")) {
                r.weekdays.add(6);
                r.weekdays.add(7);
                return t;
            }
            List<Integer> list = new ArrayList<>();
            for (char c : days.toCharArray()) if ("一二三四五六日天".indexOf(c) >= 0) list.add(weekday(c));
            if (days.matches(".*[到至~-].*") && list.size() == 2) {
                for (int d = list.get(0), i = 0; i < 7; i++, d = d % 7 + 1) {
                    r.weekdays.add(d);
                    if (d == list.get(1)) break;
                }
            } else {
                r.weekdays.addAll(list);
            }
        } else if (all.contains("月")) {
            r.freq = Repeat.MONTHLY;
            if (m.group(5) != null) {
                Integer day = number(m.group(5));
                if (day == null || day < 1 || day > 31) return null;
                LocalDate mo = today.withDayOfMonth(1);
                while (day > mo.lengthOfMonth() || mo.withDayOfMonth(day).isBefore(today)) mo = mo.plusMonths(1);
                t.date = mo.withDayOfMonth(day);
            }
        } else {
            r.freq = Repeat.YEARLY;
        }
        return t;
    }

    private LocalDate nthWeekday(int nth, DayOfWeek dow) {
        for (LocalDate mo = today.withDayOfMonth(1); ; mo = mo.plusMonths(1)) {
            LocalDate d = inMonth(mo, nth, dow);
            // The rule is read back from the date, and only a fifth one counts as "the last".
            if (!d.isBefore(today) && Repeat.nthOf(d) == nth) return d;
        }
    }

    private static Clock clockOf(Matcher m, CharSequence s, int at) {
        Clock c = new Clock();
        String half = m.group(6) != null ? m.group(6) : m.group(1);
        c.period = half == null ? "" : half.toLowerCase(Locale.ROOT).replace(".", "");
        // 早一點, 有一點: not one o'clock
        if (c.period.isEmpty() && "一".equals(m.group(4)) && at > 0 && "早晚快慢多有差".indexOf(s.charAt(at - 1)) >= 0) return null;
        String h = m.group(2) != null ? m.group(2) : m.group(4);
        c.leadingZero = h.length() == 2 && h.startsWith("0");
        Integer hour = number(h);
        String min = m.group(3) != null ? m.group(3) : m.group(5);
        Integer minute;
        if (min == null || min.equals("整")) {
            minute = 0;
        } else if (min.equals("半")) {
            minute = 30;
        } else if (min.endsWith("刻")) {
            Integer q = number(min.replaceAll("[刻\\s]", ""));
            minute = q == null ? null : Integer.valueOf(q * 15);
        } else {
            minute = number(min.replaceAll("[分\\s]", "").replaceFirst("^[零〇](?=.)", ""));
        }
        if (hour == null || minute == null || hour > 24 || minute > 59 || hour == 24 && minute > 0) return null;
        c.hour = hour;
        c.minute = minute;
        return c;
    }

    // ===================== From words to an event =====================

    private List<Item> resolve(Part p, StringBuilder words, List<Object[]> remindAt, LocalDate lastDay, LocalDateTime before) {
        Item it = new Item();
        List<String> notes = p.notes;
        List<Integer> ahead = reminders(words);

        LocalDateTime later = null;
        if (p.clock == null && p.period.isEmpty()) {
            Matcher m = LATER.matcher(words);
            if (m.find()) {
                Integer min = minutes(m.group(1) != null ? m.group(1) : m.group(2));
                if (min != null) {
                    later = now.plusMinutes(min);
                    if (later.getSecond() > 0 || later.getNano() > 0) later = later.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
                    blank(words, m.start(), m.end());
                }
            }
        }
        boolean wholeDay = false;
        Matcher all = ALL_DAY.matcher(words);
        if (all.find()) {
            wholeDay = true;
            blank(words, all.start(), all.end());
        }
        Repeat repeat = p.repeat == null ? new Repeat() : p.repeat;
        if (p.lunar && repeat.freq != Repeat.NONE) {
            repeat = new Repeat();
            notes.add("農曆每年的日期不同，先只排這一次");
        }
        if (!p.hasDay() && !p.hasTime() && later == null && !wholeDay) return new ArrayList<>();

        if (repeat.freq != Repeat.NONE) {
            Matcher m = TIMES.matcher(words);
            Integer n = m.find() ? number(m.group(1)) : null;
            if (n != null && n > 1 && repeat.until == null) {
                repeat.count = n;
                blank(words, m.start(), m.end());
            }
        }
        Matcher onEnd = DAYS_ON_END.matcher(words);
        if (repeat.freq == Repeat.NONE && p.hasTime() && onEnd.find()) {
            Integer n = number(onEnd.group(1));
            if (n != null && n > 1) {
                repeat.freq = Repeat.DAILY;
                repeat.count = n;
                blank(words, onEnd.start(), onEnd.end());
            }
        }
        Integer length = null;
        Matcher lasts = LASTS.matcher(words);
        if ((p.hasTime() || later != null) && p.endClock == null && lasts.find()) {
            length = minutes(lasts.group(1));
            if (length != null) blank(words, lasts.start(), lasts.end());
        }
        Matcher nights = LASTS_DAYS.matcher(words);
        Integer days = !p.hasTime() && later == null && p.endDate == null && nights.find() ? number(nights.group(1)) : null;
        Matcher by = BY_THEN.matcher(words);
        if (p.clock != null && p.endClock == null && by.find()) {
            blank(words, by.start(), by.end());
            notes.add("說的是「之前」，先當成開始時間");
        }
        // 出差三天 is 出差, but 請三天假 stays as it is.
        if (days != null && days > 1 && !hasWordsNext(words, nights.end())) blank(words, nights.start(), nights.end());
        Matcher unknown = UNKNOWN.matcher(words);
        if (p.dates.isEmpty() && unknown.find()) notes.add("不知道「" + unknown.group() + "」是哪一天，請確認日期");
        it.title = title(words, it);

        // ---- Which day
        LocalDate date = !p.dates.isEmpty() ? p.dates.get(0) : lastDay != null && repeat.freq == Repeat.NONE ? lastDay : today;
        boolean dayGiven = !p.dates.isEmpty();
        if (p.weekend && p.hasTime()) notes.add("「週末」先排在" + Repeat.weekday(date.getDayOfWeek().getValue()));

        // ---- What time
        if (later != null) {
            it.start = later;
            it.end = later.plusMinutes(length == null ? 60 : length);
        } else if (p.hasTime()) {
            int at;
            if (p.clock == null) {
                at = usual(p.period) * 60;
                if (p.period.startsWith("明") && !dayGiven) date = today.plusDays(1);
                int hour = now.getHour() + 1;
                if (date.equals(today) && hour * 60 > at && hour <= lastHour(p.period)) at = hour * 60;
                notes.add("沒說幾點，先排在 " + LocalTime.of(at / 60, 0));
            } else {
                Clock c = p.clock;
                String period = c.period.isEmpty() ? p.period : c.period;
                if (!dayGiven && repeat.freq == Repeat.NONE) {
                    if (period.startsWith("明")) date = today.plusDays(1);
                    if (period.startsWith("今")) date = today;
                }
                if (!period.isEmpty()) {
                    at = minuteOfDay(c, period);
                } else {
                    at = c.hour * 60 + c.minute;
                    boolean unclear = c.hour >= 1 && c.hour <= 11 && !c.leadingZero;
                    if (unclear && !dayGiven && before != null && before.toLocalDate().equals(date)) {
                        // Things are told in order: ten, then two.
                        int prev = before.getHour() * 60 + before.getMinute();
                        if (at <= prev && at + 720 > prev) at += 720;
                    } else if (unclear) {
                        boolean pm = c.hour <= 6;
                        if (it.title.matches(".*(?:晚餐|晚飯|宵夜|消夜|晚會).*")) pm = c.hour >= 5;
                        else if (it.title.matches(".*(?:早餐|早飯|起床|晨).*")) pm = false;
                        else notes.add(pm ? "沒說上午或下午，先排在下午" : "");
                        if (!pm && date.equals(today) && !date.atStartOfDay().plusMinutes(at).isAfter(now)
                                && repeat.freq == Repeat.NONE && date.atStartOfDay().plusMinutes(at + 720).isAfter(now)) {
                            pm = true;
                            notes.add("早上已經過了，先排在晚上");
                        } else if (!pm) {
                            notes.add("沒說早上或晚上，先排在早上");
                        }
                        if (pm) at += 720;
                    }
                }
            }
            LocalDateTime start = date.atStartOfDay().plusMinutes(at);
            if (repeat.freq == Repeat.NONE && !p.eachDay && !start.isAfter(now)) {
                if (!dayGiven && lastDay == null && !p.period.startsWith("今")
                        && (p.clock == null || !p.clock.period.startsWith("今"))) {
                    start = start.plusDays(1);
                    date = date.plusDays(1);
                    notes.add("今天這個時間已經過了，排到明天");
                } else if (p.weekday && date.equals(today) && p.endDate == null) {
                    start = start.plusWeeks(1);
                    date = date.plusWeeks(1);
                    notes.add("今天這個時間已經過了，排到下週");
                } else {
                    notes.add("這個時間已經過了");
                }
            }
            it.start = start;
            if (p.endClock != null) {
                it.end = endOf(p, start, date);
            } else {
                it.end = start.plusMinutes(length == null ? 60 : length);
            }
        } else {
            it.allDay = true;
            it.start = date.atStartOfDay();
            LocalDate end = p.endDate != null ? p.endDate : days != null && days > 1 && days <= 60 ? date.plusDays(days - 1)
                    : p.weekend && date.getDayOfWeek() == DayOfWeek.SATURDAY ? date.plusDays(1) : date;
            it.end = (end.isBefore(date) ? date : end).atStartOfDay();
            if (it.end.toLocalDate().isBefore(today) && repeat.freq == Repeat.NONE) notes.add("這一天已經過了");
        }

        // ---- Again and again
        if (p.eachDay && p.endClock == null || p.eachDay && p.endDate != null) {
            repeat = new Repeat();
            repeat.freq = Repeat.DAILY;
            repeat.until = p.endDate;
        }
        it.repeat = repeat;
        if (repeat.freq != Repeat.NONE) {
            LocalDate first = repeat.firstDate(it.start.toLocalDate());
            if (!it.allDay && !p.eachDay && first.equals(today) && !it.start.isAfter(now)) {
                first = repeat.freq == Repeat.DAILY || repeat.freq == Repeat.WEEKLY ? repeat.firstDate(today.plusDays(1)) : first;
            }
            long shift = ChronoUnit.DAYS.between(it.start.toLocalDate(), first);
            it.start = it.start.plusDays(shift);
            it.end = it.end.plusDays(shift);
            if (repeat.until != null && repeat.until.isBefore(first)) repeat.until = repeat.until.plusYears(1);
        }

        // ---- Reminders
        for (Object[] r : remindAt) {
            Clock c = (Clock) r[2];
            int at = c.period.isEmpty() ? c.hour * 60 + c.minute : minuteOfDay(c, c.period);
            long min = ChronoUnit.MINUTES.between(it.start.toLocalDate().minusDays((int) r[1]).atStartOfDay().plusMinutes(at), it.start);
            if (min < 0) continue;
            if (ahead == null) ahead = new ArrayList<>();
            ahead.add((int) min);
        }
        it.reminders = ahead;
        notes.removeIf(String::isEmpty);
        it.note = String.join("；", notes);

        List<Item> out = new ArrayList<>();
        out.add(it);
        int last = p.dates.size() - 1;
        if (it.allDay && last > 0 && p.endDate == null && repeat.freq == Repeat.NONE
                && ChronoUnit.DAYS.between(p.dates.get(0), p.dates.get(last)) == last) {
            it.end = p.dates.get(last).atStartOfDay(); // whole days in a row are one event
            return out;
        }
        for (int i = 1; i <= last; i++) {
            long shift = ChronoUnit.DAYS.between(p.dates.get(0), p.dates.get(i));
            Item more = new Item();
            more.title = it.title;
            more.location = it.location;
            more.description = it.description;
            more.allDay = it.allDay;
            more.start = it.start.plusDays(shift);
            more.end = it.end.plusDays(shift);
            more.reminders = it.reminders;
            more.note = it.note;
            out.add(more);
        }
        return out;
    }

    private static LocalDateTime endOf(Part p, LocalDateTime start, LocalDate date) {
        Clock c = p.endClock;
        boolean otherDay = p.endDate != null && !p.eachDay;
        LocalDate day = otherDay ? p.endDate : date;
        int at = c.hour * 60 + c.minute;
        if (!c.period.isEmpty()) {
            at = minuteOfDay(c, c.period);
        } else if (otherDay) {
            if (c.hour >= 1 && c.hour <= 6 && !c.leadingZero) at += 720;
        } else {
            int from = (int) ChronoUnit.MINUTES.between(date.atStartOfDay(), start);
            if (c.hour == 12 && from >= 18 * 60) at = 1440;
            if (at <= from && c.hour < 12 && at + 720 > from) at += 720;
        }
        LocalDateTime end = day.atStartOfDay().plusMinutes(at);
        while (!end.isAfter(start)) end = end.plusDays(1);
        return end;
    }

    /** Minutes after midnight of the day that was said; more than 1440 when it is really the next day. */
    static int minuteOfDay(Clock c, String period) {
        int hour = c.hour;
        switch (period) {
            case "晚上":
            case "晚間":
            case "夜裡":
            case "今晚":
            case "明晚":
                if (hour == 0 || hour == 12) hour = 24;
                else if (hour <= 4) hour += 24;
                else if (hour < 12) hour += 12;
                break;
            case "半夜":
            case "深夜":
            case "午夜":
                if (hour == 0 || hour == 12) hour = 24;
                else if (hour >= 5 && hour < 12) hour += 12;
                break;
            case "下午":
            case "午後":
            case "傍晚":
            case "pm":
                if (hour >= 1 && hour < 12) hour += 12;
                break;
            case "中午":
                if (hour >= 1 && hour <= 4) hour += 12;
                break;
            case "上午":
            case "早上":
                break;
            default:
                if (hour == 12) hour = 0;
        }
        return hour * 60 + c.minute;
    }

    /** The hour meant when only the part of the day was said. */
    static int usual(String period) {
        switch (period) {
            case "凌晨":
                return 5;
            case "清晨":
            case "早晨":
                return 7;
            case "中午":
                return 12;
            case "下午":
            case "午後":
                return 14;
            case "傍晚":
                return 18;
            case "晚上":
            case "晚間":
            case "夜裡":
            case "今晚":
            case "明晚":
                return 19;
            case "半夜":
            case "深夜":
            case "午夜":
                return 23;
            default:
                return 9;
        }
    }

    /** Until when something in that part of the day can still begin. */
    private static int lastHour(String period) {
        switch (period) {
            case "下午":
            case "午後":
                return 17;
            case "傍晚":
                return 18;
            case "晚上":
            case "晚間":
            case "夜裡":
            case "今晚":
            case "半夜":
            case "深夜":
                return 23;
            case "中午":
                return 13;
            default:
                return 11;
        }
    }

    /** Takes the reminders out of {@code s}; null when none was mentioned. */
    static List<Integer> reminders(StringBuilder s) {
        Matcher no = NO_REMINDER.matcher(s);
        if (no.find()) {
            blank(s, no.start(), no.end());
            return new ArrayList<>();
        }
        List<Integer> out = null;
        Matcher m = REMIND_AHEAD.matcher(s);
        while (m.find()) {
            String list = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            Matcher one = Pattern.compile(AHEAD).matcher(list);
            while (one.find()) {
                Integer min = minutes(one.group());
                if (min == null || min < 1) continue;
                if (out == null) out = new ArrayList<>();
                if (!out.contains(min)) out.add(min);
            }
            blank(s, m.start(), m.end());
        }
        return out;
    }

    /** Minutes in 兩個半小時, 四十分鐘, 三天 and the like. */
    static Integer minutes(String s) {
        String t = s.replaceAll("\\s", "");
        if (t.matches("半個?" + HOURS)) return 30;
        Matcher d = Pattern.compile("^(" + NUM + ")(天|個?" + WEEK + ")$").matcher(t);
        if (d.find()) {
            Integer n = number(d.group(1));
            return n == null ? null : Integer.valueOf(n * (d.group(2).equals("天") ? 1440 : 10080));
        }
        Matcher h = Pattern.compile("^(" + NUM + ")個?(半)?" + HOURS + "(半)?").matcher(t);
        int total = 0;
        if (h.find()) {
            Integer n = number(h.group(1));
            if (n == null) return null;
            total = n * 60 + (h.group(2) != null || h.group(3) != null ? 30 : 0);
            t = t.substring(h.end());
        }
        Matcher m = Pattern.compile("(" + NUM + ")分").matcher(t);
        if (m.find()) {
            Integer n = number(m.group(1));
            if (n == null) return null;
            total += n;
        }
        return total > 0 ? Integer.valueOf(total) : null;
    }

    // ===================== Name and place =====================

    /** Also fills in the place and the note of {@code it}. */
    private String title(StringBuilder s, Item it) {
        Matcher m = NOTED.matcher(s);
        if (m.find()) {
            it.description = clean(m.group(1));
            blank(s, m.start(), m.end());
        }
        m = PLACED.matcher(s);
        if (m.find()) {
            it.location = clean(m.group(1));
            blank(s, m.start(), m.end());
        }
        m = NAMED.matcher(s);
        if (m.find()) return cut(clean(m.group(1)));
        for (Pattern p : new Pattern[]{PLACE, PLACE_BEFORE_VERB}) {
            m = p.matcher(s);
            if (it.location.isEmpty() && m.find()) {
                it.location = clean(m.group(1));
                blank(s, m.start(), m.end());
            }
        }
        m = GOING.matcher(s);
        if (it.location.isEmpty() && m.find()) it.location = clean(m.group(1));

        String t = s.toString()
                .replaceAll("(?:請|麻煩)?(?:你|您)?(?:幫我)?(?:新增|建立|安排|加入|設定|排|加|記)\\s*(?:一?[個筆場])?\\s*(?:新的?)?\\s*(?:行程|行事曆|事件)", "" + GAP)
                .replaceAll("(?:請|麻煩)?(?:你|您)?(?:再?幫|替|給)我(?:記(?:一下|下來?|錄一下)?(?![得者錄帳])|新增|安排|建立|設定|加入|排(?![練演球骨毒隊])|加(?![班油值]))?|^\\s*(?:請(?=[幫替給在把新安排提記你您])|麻煩你?)", "" + GAP)
                .replaceAll("^[\\s" + GAP + "]*(?:新增|建立|安排|加入|設定)(?=[\\s" + GAP + "])", "" + GAP)
                .replaceAll("(?:記得)?(?:叫醒我|叫我|提醒我|通知我|提醒一下)(?:要|該|記得)?|記得(?:要|該)?", "" + GAP)
                .replaceAll("(?:從|自)(?=[\\s" + GAP + "])", "" + GAP)
                .replaceAll("等一下|待會兒?|等會兒?", "" + GAP)
                .replaceAll("[（(][一二三四五六日\\s" + GAP + "]*[)）]", "" + GAP);
        String title = "";
        List<String> rest = new ArrayList<>();
        for (String piece : t.split("[" + STOPS + "]")) {
            String c = clean(piece);
            if (c.isEmpty()) continue;
            if (title.isEmpty()) title = c;
            else rest.add(c);
        }
        if (it.description.isEmpty()) it.description = String.join("，", rest);
        return cut(title);
    }

    static String cut(String s) {
        return s.length() > MAX_TITLE ? s.substring(0, MAX_TITLE) : s;
    }

    /** Closes the gaps and drops the little words left over around them. */
    static String clean(String s) {
        String t = s.replaceAll("[" + GAP + "\\s]*" + GAP + "[" + GAP + "\\s]*", "" + GAP)
                .replaceAll("(?<=[A-Za-z0-9])" + GAP + "(?=[A-Za-z0-9])", " ")
                // 有個會議 next to a time: 有 only linked the two
                .replaceAll("(^|" + GAP + ")(?:我|們|要|會(?=去|到|在|有)|想|得(?!獎)|需要|就(?![醫診業讀職])|是|的|在|於|各(?![位種組])|都(?![市會更])|開始|然後|接著|再來|另外|還有|以及|有一?[個場])+(?=.)", "$1")
                .replaceAll("(?:的|在|於|和|跟|與|及|、|到|從|時候|開始|然後|接著|再來|另外|還有|以及|要|都|各)+(?=" + GAP + "|$)", "")
                .replace("" + GAP, "").replaceAll("\\s+", " ").trim();
        return t.replaceAll("^[、,:\\s]+|[、,:\\s]+$", "").replaceAll("(?<=.)(?:的行程|這個行程)$", "");
    }

    // ===================== Small things =====================

    static void blank(StringBuilder s, int from, int to) {
        for (int i = from; i < to; i++) s.setCharAt(i, GAP);
    }

    private static int weekday(char c) {
        return Math.min(7, "一二三四五六日天".indexOf(c) + 1);
    }

    static Integer number(String s) {
        String t = s.trim().replace('兩', '二').replace('〇', '零').replace("廿", "二十");
        if (t.matches("\\d{1,4}")) return Integer.parseInt(t);
        String digits = "零一二三四五六七八九";
        int ten = t.indexOf('十');
        if (ten < 0) return t.length() == 1 && digits.indexOf(t.charAt(0)) >= 0 ? digits.indexOf(t.charAt(0)) : null;
        int tens = ten == 0 ? 1 : digits.indexOf(t.charAt(ten - 1));
        int ones = ten == t.length() - 1 ? 0 : digits.indexOf(t.charAt(t.length() - 1));
        return tens < 0 || ones < 0 || t.length() > 3 ? null : Integer.valueOf(tens * 10 + ones);
    }

    /** Full-width signs, and the simplified or variant characters that change what is understood. */
    private static final String VARIANTS = "：︰～〜點点设钟后两时号个礼周裏里间會会提醒台臺";
    private static final String STANDARD = "::~~點點設鐘後兩時號個禮週裡里間會會提醒台台";

    /** One form for characters that are written in several ways. */
    static char same(char c) {
        int i = VARIANTS.indexOf(c);
        return c >= '０' && c <= '９' ? (char) (c - '０' + '0') : c == '\u3000' ? ' ' : i >= 0 ? STANDARD.charAt(i) : c;
    }

    static String normalize(String s) {
        s = s.replaceAll("(?i)\\btomorrow\\b", "明天").replaceAll("(?i)\\btoday\\b", "今天");
        StringBuilder out = new StringBuilder();
        for (char c : s.toCharArray()) out.append(c == '\r' || c == GAP ? ' ' : same(c));
        return out.toString().replace("每晚", "每天晚上").replace("每早", "每天早上").replace("小时", "小時")
                // 三到五點 is 三點到五點
                .replaceAll("(?:(?<=" + WEEK + DAY + ")|(?<![週期拜月/點時:\\d一二三四五六七八九十零〇-]))(" + HOUR + ")(?=\\s*[到至~-]\\s*"
                        + HOUR + "\\s*點)", "$1點");
    }
}
