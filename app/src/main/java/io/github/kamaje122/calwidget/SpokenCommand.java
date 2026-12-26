package io.github.kamaje122.calwidget;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A spoken sentence about events that are already there: 「明天有什麼行程」「刪除週五的聚餐」「把會議改到四點」.
 * Works by rules on the phone itself. It only says what is meant; nothing is changed here.
 */
final class SpokenCommand {

    static final int ASK = 0;
    static final int DELETE = 1;
    static final int CHANGE = 2;

    static final int ANY = 0;
    /** The next one from now on, the last one that is over, the first and the last of what was asked for. */
    static final int NEXT = 1;
    static final int PREVIOUS = 2;
    static final int EARLIEST = 3;
    static final int LATEST = 4;

    /** Which events are meant. */
    static final class Query {
        /** Null when no day was said. */
        LocalDate from;
        LocalDate to;
        /** The days in words, such as 下週. */
        String days = "";
        /** Minutes after midnight; both 3:00 and 15:00 when neither was said. */
        final List<Integer> times = new ArrayList<>();
        /** The end of a span of time, or -1. */
        int until = -1;
        /** Part of the day in minutes after midnight, or -1. */
        int hourFrom = -1;
        int hourTo = -1;
        String period = "";
        String words = "";
        String calendar = "";
        int pick = ANY;
        /** 所有, 全部. */
        boolean all;
        /** 每週三的…: the whole series is meant. */
        boolean series;
        final Set<Integer> weekdays = new HashSet<>();
        /** 還有什麼: only what is not over yet. */
        boolean rest;
        /** 有沒有空. */
        boolean free;

        boolean isEmpty() {
            return from == null && !hasTime() && words.isEmpty() && calendar.isEmpty() && pick == ANY;
        }

        boolean hasTime() {
            return !times.isEmpty() || hourFrom >= 0;
        }
    }

    /** What an event looks like once the change is made. */
    static final class After {
        boolean allDay;
        /** For an all-day event only the dates count, and {@code end} is its last day. */
        LocalDateTime start;
        LocalDateTime end;
        String title = "";
        String location = "";
        /** Null when nothing was said about them. */
        List<Integer> reminders;
        boolean moved;
        String note = "";
        /** Why it cannot be done, or "". */
        String problem = "";
    }

    static final class Found {
        final List<CalendarEvent> list = new ArrayList<>();
        /** No event has these words; the ones here only come close. */
        boolean loose;
        /** Each of several names that were said has its events here: 聚餐和會議. */
        boolean several;
        /** Nothing like it: these are simply the other events of those days. */
        boolean others;
        /** Repeating events have more dates than the few that are listed. */
        boolean moreDates;
        /** No calendar has the name that was said. */
        boolean noCalendar;
    }

    int kind;
    Query query = new Query();
    /** False when the sentence may just as well be a new event; then it only counts if there is such an event. */
    boolean sure;
    /** Why nothing can be done yet, or "". */
    String problem = "";

    // ---- What to change
    private LocalDate day;
    private LocalDate lastDay;
    private int weeks;
    private int months;
    /** The month that was named without a day: the first of it. */
    private LocalDate month;
    private boolean nextDay;
    private boolean bareWeekday;
    private boolean bareDay;
    private SpokenEvents.Clock clock;
    private SpokenEvents.Clock endClock;
    private String period = "";
    private Integer length;
    private int longer;
    private int shift;
    private int shiftMonths;
    private boolean wholeDay;
    private String title;
    private String place;
    private List<Integer> reminders;

    private static final char GAP = SpokenEvents.GAP;
    private static final String STOPS = SpokenEvents.STOPS;
    private static final String NUM = SpokenEvents.NUM;
    private static final String WEEK = SpokenEvents.WEEK;
    private static final String DAY = SpokenEvents.DAY;

    private static final Pattern POLITE = Pattern.compile("^(?:你好|請問一?下?|請|麻煩你?|幫我|幫忙|替我|可不可以|能不能|可以|我想要?(?=[把刪取改查看知找延提])|我要(?=[把刪取改查看知找延])"
            + "|(?:想)?知道|告訴我|跟我說|不好意思|哈囉|嗨|嘿|欸|[，,\\s])+");
    private static final Pattern NOT = Pattern.compile("(?:不要|別|不用|不必|還沒|沒有|不能|不可以)(?:再|先|被)?(?:刪|取消|移除|改|延[後長期]|提[早前])");
    /** Clearly something new, or a reminder to do something. */
    private static final Pattern CREATE = Pattern.compile("提醒我|通知我|叫我|叫醒我|記得|(?:幫我|請)(?:安排|排|加|記|訂)|存[到在]|[放加寫記]到|^(?:新增|建立|加入)");
    private static final String VAGUE = "[今明後去]?年[底初中]|[春夏秋冬][天季]|[過年]+後?|改天|別天|其他天|他天|之後|以後|晚點|有空(?:的時候)?|再說|其他時間|別的時間";
    /** At the start this orders something new, or it is part of a name: 訂閱, 加班, 記帳. */
    private static final Pattern MAY_CREATE = Pattern.compile("^(?:安排|排|加|記|訂|新增|建立|加入)");
    private static final Pattern NOUN = Pattern.compile("行程|活動|會議|約會|行事曆|日曆|事件");

    private static final String DUR = "(?:" + SpokenEvents.AHEAD + "|" + NUM + "\\s*個月)";
    private static final Pattern SHIFT = Pattern.compile("(.+?)\\s*(往後延|往後移|往後挪|往後|延後|順延|延遲|延長|加長|縮短|延|晚|往前移|往前挪|往前|提早|提前|早)\\s*(個?)("
            + DUR + ")\\s*(?:開始|舉行|再開)?(?:好了|吧|就好)?$");
    private static final Pattern SHIFT_FIRST = Pattern.compile("^(延後|順延|延長|縮短|提早|提前)(?!" + DUR + ")(.+?)(" + DUR + ")$");
    private static final Pattern SHIFT_OPEN = Pattern.compile("(.+?)(延後|順延|提早|提前|延期|延長|縮短|改期|改時間)(?:一下|好了|吧)?$");
    private static final Pattern MOVE = Pattern.compile("(.+?)\\s*(改名叫?成?為?|改叫做?|(?:更改|變更|修改|調整|改|調|換)[成為到至]|改期[到至在]?|改在|改去|改約"
            + "|(?:往後|往前)?[移挪][到至]|往[後前]延?到|順?延後?[到至]|延期[到至]?|提[早前][到至]|延長[到至]|設[成為]|設定[成為]|改)\\s*(.+)");
    private static final Pattern FIELD = Pattern.compile("(?:的)?\\s*(地點|地址|位置|標題|名稱|名字|提醒時間|提醒|結束時間|開始時間|時間|日期)\\s*(?:也|就|都|幫我)*$");
    private static final Pattern FIELD_FIRST = Pattern.compile("^(?:然後|還有|並且|而且|另外|也)*\\s*(?:把|將)?(地點|地址|位置|標題|名稱|名字|提醒時間|提醒|結束時間|開始時間|時間|日期)\\s*"
            + "(?:也|就|都)?(?:改成|改到|改為|改在|改|換成|換到|設成|是|在|到|為|叫做?)?\\s*(.+)$");
    private static final Pattern NO_BELL = Pattern.compile("^取消(.+?)的?(?:提醒|通知)$|^(?:把|將)(.+?)的?(?:提醒|通知)(?:取消|關掉|關閉|刪掉|刪除|拿掉)掉?$");
    private static final Pattern BELL = Pattern.compile("^(?:把|將)?(.+?)的?(?:改成?|改為|設成|設定)?((?:提前|提早|前).+(?:提醒|通知)我?)$");

    private static final Pattern REMOVE = Pattern.compile("刪(?!除線)(?:除掉?|掉|了)?|移除掉?|拿掉|清掉|清空");
    private static final Pattern CANCEL = Pattern.compile("取消掉?|不(?:用|要|想|能|會)?再?(?:去|開|上|辦|參加|約)了$|不辦了$|沒了$|不(?:用|要|想|能)?去(?=.+了$)");

    private static final String GENERIC = "(?:行程|活動|事情|事件|事|安排|計畫|節目|約|東西|行事曆|日曆|什麼|會排|排)";
    private static final Pattern FREE = Pattern.compile("有沒有空|有沒有時間|有空嗎|有時間嗎|(?:很|會很?)?忙不忙|(?:會)?很?忙嗎|有空檔嗎?|的?空檔(?:有哪些)?|(?:什麼時候|何時|哪一?天|幾點)(?:會|是|比較|才)?(?:有空|沒事|有時間)|有空的(?:時間|時段)|是空的嗎|有事嗎|有沒有事");
    private static final Pattern ASKING = Pattern.compile("還?有(?:什麼|哪些|哪幾個?|幾個|多少個?|啥)|(?:還)?有沒有|是?(?:在)?(?:什麼時候|何時|哪一?天|哪個時候|幾月幾[號日]|幾月幾|幾[號日]|" + WEEK + "幾|幾點(?:鐘|幾分)?)(?:開始|結束|到)?"
            + "|是?[在去到]哪裡?(?!些|一|個|天)|哪裡|是什麼|[要該](?:做|幹)(?:什麼|嘛|麼|啥)|要幹嘛|(?:安?排|約|做)了(?:什麼|哪些|啥)|多久|幾次|多少次|幾個|多少個?(?=行程|活動|會議)|有?哪些|還剩(?:什麼|哪些)?");
    /** Asking somebody, or finding something out, is an event of its own: 問他什麼時候有空. */
    private static final Pattern GOVERNED = Pattern.compile("(?:(?:問|告訴|通知|回覆|回報|請教)[^" + STOPS + "]{0,6}|(?:討論|決定|確認|研究|思考|商量|規劃|選|挑|看|想|查|聊|談|講|說|教|猜|了解)(?:一下|看看|好)?)\\s*$");
    private static final Pattern LOOK = Pattern.compile("^(?:查詢|查一下|查看|查找|搜尋|搜索|找一下|找出|列出|顯示|看一下|看看|念一下|唸一下|念出|唸出|打開|查|找|看)");

    private static final Pattern RANGE_WEEK = Pattern.compile("(下下|上上|下|上|這|本)一?個?" + WEEK + "(?!\\s*的?\\s*(?:" + DAY + "|末|" + WEEK + "))");
    private static final Pattern RANGE_MONTH = Pattern.compile("(下下|下|上|這|本)個?月(?!\\s*的?\\s*(?:" + NUM + "\\s*[號日]|底|第|最後))");
    private static final Pattern RANGE_NAMED = Pattern.compile("(明年|去年|今年)?(?<![\\d一二三四五六七八九十個幾])(\\d{1,2}|十[一二]?|[一二三四五六七八九])月(?:份|整個月)?(?!\\s*的?\\s*(?:" + NUM + "|底|第|最後))");
    private static final Pattern RANGE_YEAR = Pattern.compile("(今年|明年|去年)(?!\\s*的?\\s*" + NUM + "\\s*月)");
    private static final Pattern RANGE_AHEAD = Pattern.compile("(過去|前|最近|接下來|未來|往後|之後|這)\\s*的?\\s*(?:這)?(" + NUM + "|幾)\\s*(天|個?" + WEEK + "|個月)(?:之?內|裡面?)?|(" + NUM + ")\\s*(天|個?" + WEEK + "|個月)之?內");
    private static final Pattern RANGE_SOON = Pattern.compile("最近|近期|接下來|之後|這陣子");
    private static final Pattern PICK_NEXT = Pattern.compile("(?:接下來的?)?下一?[個場次堂筆節](?!月|" + WEEK + ")|接下來的?(?:第?一個|是什麼)");
    private static final Pattern PICK_PREVIOUS = Pattern.compile("上一?[個場次堂筆節](?!月|" + WEEK + ")|(?:最近|最後)一次");
    private static final Pattern PICK_FIRST = Pattern.compile("第一[個場堂筆節]|最早的?");
    private static final Pattern PICK_LAST = Pattern.compile("最後一?[個場堂筆節]|最晚的?");
    private static final Pattern NAMED_CALENDAR = Pattern.compile("([^" + STOPS + GAP + "\\s的]{1,12}?)的?(?:日曆|行事曆|資料庫)(?:上面|裡面|上|裡|內|中)?");

    private final LocalDateTime now;
    private final LocalDate today;
    private final SpokenEvents reader;

    private SpokenCommand(LocalDateTime now, SpokenEvents.Lunar lunar) {
        this.now = now;
        this.today = now.toLocalDate();
        this.reader = new SpokenEvents(now, lunar);
    }

    /** @return null when the sentence is about something new */
    static SpokenCommand parse(String sentence, LocalDateTime now, SpokenEvents.Lunar lunar) {
        String s = plain(sentence);
        String t = POLITE.matcher(s).replaceFirst("");
        if (t.isEmpty()) return null;
        // 可以幫我刪掉明天的會議嗎 is no question, but 明天的會議取消了嗎 is one.
        boolean asked = t.matches("(?s).*(?:了嗎|了沒|了沒有)$");
        String order = t.replaceAll("(?:好不好|可不可以|可以嗎|好嗎|行嗎|嗎|吧|謝謝你?|[，,\\s])+$", "");
        if (!asked && !order.isEmpty() && !NOT.matcher(order).find()) {
            SpokenCommand c = new SpokenCommand(now, lunar);
            if (c.readChange(order)) return c.unlessNew(order);
            c = new SpokenCommand(now, lunar);
            if (c.readDelete(order)) return c;
        }
        SpokenCommand c = new SpokenCommand(now, lunar);
        return c.readAsk(t) ? c.unlessNew(t) : null;
    }

    /** 訂閱影音是什麼時候 only counts when there is such an event. */
    private SpokenCommand unlessNew(String t) {
        if (!MAY_CREATE.matcher(t).find()) return this;
        sure = false;
        return query.words.isEmpty() || !problem.isEmpty() ? null : this;
    }

    private static String plain(String sentence) {
        String s = SpokenEvents.normalize(sentence == null ? "" : sentence);
        StringBuilder out = new StringBuilder();
        String from = "删么几吗没将后边号会吧。";
        String to = "刪麼幾嗎沒將後邊號會吧，";
        for (char c : s.toCharArray()) {
            int i = from.indexOf(c);
            out.append(i >= 0 ? to.charAt(i) : "「」『』\"".indexOf(c) >= 0 ? ' ' : c == '\n' ? '，' : c);
        }
        return out.toString().replace("哪裏", "哪裡").replace("那裡", "哪裡").replace("甚麼", "什麼")
                .replaceAll("[" + STOPS + ".~\\s]+$", "").trim();
    }

    // ===================== Asking =====================

    private boolean readAsk(String t) {
        if (CREATE.matcher(t).find() || t.contains("現在幾點")) return false;
        kind = ASK;
        // Days are taken out first, so that 討論明天去哪裡 is seen as one thing.
        String s = t.replaceAll("(?:呢|呀|啊|啦|喔|哦)$", "");
        String bare = withoutTime(s);
        Matcher free = FREE.matcher(s);
        Matcher look = LOOK.matcher(s);
        boolean looked = look.find();
        boolean yesNo = s.endsWith("嗎") || s.endsWith("了沒");
        Matcher word = ASKING.matcher(bare);
        boolean asking = word.find();
        if (looked && look.group().length() == 1 && !NOUN.matcher(s).find()) looked = false; // 看牙醫, 找小美
        if (free.find()) {
            if (GOVERNED.matcher(withoutTime(s.substring(0, free.start()))).find()) return false;
            query = read(blank(s, free.start(), free.end()));
            query.free = true;
            sure = true;
            if (query.from == null) soon(query);
            return true;
        }
        if (asking && GOVERNED.matcher(looked ? LOOK.matcher(bare).replaceFirst("") : bare.substring(0, word.start())).find()
                && !(looked && word.start() <= look.end())) return false;
        if (!asking && !yesNo && !looked) {
            // 明天的行程: nothing but days and 行程.
            if (!s.matches("(?s).*(?:行程|行事曆|日曆|的活動|的安排|的事情)$")) return false;
            query = read(s);
            if (!query.words.isEmpty() || query.isEmpty() && !s.matches("(?:我的)?(?:行程|行事曆|日曆)")) return false;
            sure = true;
            soon(query);
            return true;
        }
        if (looked) s = s.substring(look.end());
        s = s.replaceAll("(?:嗎|了沒|呢)$", "");
        boolean rest = s.contains("還有") || s.contains("還剩");
        // Every question word goes, 在哪裡 as well as 是什麼.
        Matcher m = ASKING.matcher(s);
        StringBuilder left = new StringBuilder(s);
        while (m.find()) for (int i = m.start(); i < m.end(); i++) left.setCharAt(i, GAP);
        query = read(left.toString());
        query.words = query.words.replaceAll("(?:地點|地址|位置|時間|日期|(?:被|已經)?(?:取消|改期|延期)了?)$", "").trim();
        query.words = edges(query.words);
        query.rest = rest;
        // 要排三點嗎 may be anything; a question word or 行程 makes it one.
        sure = asking || looked && (NOUN.matcher(s).find() || s.trim().isEmpty()) || yesNo;
        if (looked && !asking && !yesNo && !sure && query.words.isEmpty()) return false;
        if (query.from == null && query.words.isEmpty() && query.pick == ANY && query.calendar.isEmpty()) {
            if (query.hasTime()) days(query, today, today, "今天");
            else soon(query);
        }
        return true;
    }

    private void soon(Query q) {
        if (q.from == null && q.pick == ANY && q.words.isEmpty()) days(q, today, today.plusDays(6), "接下來 7 天");
    }

    // ===================== Deleting =====================

    private boolean readDelete(String t) {
        Matcher m = REMOVE.matcher(t);
        boolean remove = m.find();
        if (!remove) {
            m = CANCEL.matcher(t);
            if (!m.find()) return false;
        }
        kind = DELETE;
        String verb = m.group();
        String before = t.substring(0, m.start());
        String after = t.substring(m.end());
        boolean told = before.matches("(?s).*(?:把|將).*");
        boolean first = before.replaceAll("^(?:把|將|全部|都|\\s)+", "").trim().isEmpty();
        boolean last = after.replaceAll("[了吧掉都全部的\\s]", "").isEmpty();
        // 刪除新增課程: what comes after the verb is a name.
        String lead = told ? before.replaceFirst("(?s)(?:把|將).*$", "") : remove && first ? "" : before + after;
        if (CREATE.matcher(lead).find()) return false;
        String rest = before.replaceFirst("^.*(?:把|將)(?=.)", "") + GAP + after;
        if (!last && !first && !remove && !NOUN.matcher(rest).find()) sure = false;
        else {
            // 取消訂閱明天三點 may be something to do; 取消明天的聚餐 is not.
            sure = remove && (first || last) || last || NOUN.matcher(rest).find() || first && beginsWithTime(after);
        }
        if (rest.replaceAll("^[" + STOPS + GAP + "\\s]+|[" + STOPS + GAP + "\\s]+$", "").matches("(?s).*[" + STOPS + "].*")) {
            return false; // several things in one sentence
        }
        query = read(rest);
        if (MAY_CREATE.matcher(lead).find()) sure = false;
        if (query.isEmpty()) {
            if (!query.all && verb.startsWith("不")) return false;
            sure = true;
            problem = "要刪除哪一個？例如「刪除明天下午的會議」";
        }
        return true;
    }

    private boolean beginsWithTime(String s) {
        String t = s.trim();
        List<SpokenEvents.Token> tokens = reader.tokens(t);
        return !tokens.isEmpty() && tokens.get(0).from == 0 || RANGE_WEEK.matcher(t).lookingAt() || RANGE_MONTH.matcher(t).lookingAt();
    }

    // ===================== Changing =====================

    private boolean readChange(String t) {
        kind = CHANGE;
        Matcher m = NO_BELL.matcher(t);
        if (m.find()) {
            query = read(m.group(1) != null ? m.group(1) : m.group(2));
            reminders = new ArrayList<>();
            sure = true;
            return named();
        }
        // 不好意思，把…: what stands before 把 says nothing about the event.
        boolean told = t.matches("(?s)^(?:[^把將]{0,8}[，,])?(?:把|將(?!軍)).*");
        String s = told ? t.replaceFirst("(?s)^.*?(?:把|將)", "") : t;
        if (told && CREATE.matcher(t.substring(0, t.length() - s.length())).find()) return false;

        m = SHIFT.matcher(s);
        if (m.matches() && ok(m.group(1), told) && !m.group(1).matches(".*(?:改|移|挪|調)[成到為]?$")) {
            query = read(target(m.group(1)));
            if (!told && !points(m.group(1))) return false;
            return amount(m.group(2), m.group(4)) && named(told || NOUN.matcher(s).find());
        }
        m = SHIFT_FIRST.matcher(s);
        if (m.matches() && ok(m.group(2), told)) {
            query = read(target(m.group(2)));
            return points(m.group(2)) && amount(m.group(1), m.group(3)) && named(true);
        }
        m = MOVE.matcher(s);
        if (m.matches() && ok(m.group(1), told) && readTarget(m, told)) return true;
        m = s.matches(".*(?:提醒|通知)我?$") ? BELL.matcher(s) : null;
        if (m != null && m.find() && ok(m.group(1), told)) {
            StringBuilder left = new StringBuilder(m.group(2));
            reminders = SpokenEvents.reminders(left);
            boolean clean = SpokenEvents.clean(left.toString()).isEmpty();
            // 明天三點開會提前一小時提醒我 is a new event; without the time of day it may be an old one.
            if (clean && reminders != null && !reminders.isEmpty()
                    && (told || withoutClock(m.group(1)) && s.contains("的"))) {
                query = read(target(m.group(1)));
                return !query.words.isEmpty() && named(told);
            }
            reminders = null;
        }
        m = SHIFT_OPEN.matcher(s);
        if (m.matches() && ok(m.group(1), told) && (told || NOUN.matcher(m.group(1)).find())) {
            query = read(target(m.group(1)));
            problem = m.group(2).startsWith("改") ? "要改到什麼時候？例如「改到後天下午三點」"
                    : "要" + m.group(2).replace("延期", "延後") + "多久？例如「" + m.group(2).replace("延期", "延後") + "一小時」";
            return named(true);
        }
        return false;
    }

    private static boolean ok(String target, boolean told) {
        return told || !CREATE.matcher(target).find() && !target.trim().matches("(?s).*[" + STOPS + "].*");
    }

    private boolean withoutClock(String s) {
        for (SpokenEvents.Token t : reader.tokens(s)) if (t.type == SpokenEvents.T_CLOCK) return false;
        return true;
    }

    /** Whether the words name an event, and not only a day: 明天的會議, 三點的行程. */
    private boolean points(String s) {
        Query q = read(s);
        return !q.words.isEmpty() || !q.times.isEmpty() || q.pick != ANY || NOUN.matcher(s).find();
    }

    private static String target(String s) {
        return FIELD.matcher(s).replaceFirst("");
    }

    private boolean named() {
        return named(sure);
    }

    private boolean named(boolean isSure) {
        sure = isSure;
        if (query.isEmpty()) {
            sure = true;
            problem = "要改哪一個？例如「把明天的會議改到後天三點」";
        }
        return true;
    }

    private boolean amount(String verb, String text) {
        Integer n;
        Matcher m = Pattern.compile("(" + NUM + ")\\s*個月").matcher(text.trim());
        boolean back = verb.contains("前") || verb.contains("早");
        if (m.matches()) {
            n = SpokenEvents.number(m.group(1));
            if (n == null || n < 1) return false;
            shiftMonths = back ? -n : n;
            return !verb.matches("延長|加長|縮短");
        }
        n = SpokenEvents.minutes(text);
        if (n == null) {
            m = Pattern.compile("(" + NUM + ")\\s*分").matcher(text.trim());
            n = m.matches() ? SpokenEvents.number(m.group(1)) : null;
        }
        if (n == null || n < 1) return false;
        if (verb.matches("延長|加長")) longer = n;
        else if (verb.equals("縮短")) longer = -n;
        else shift = back ? -n : n;
        return true;
    }

    private boolean readTarget(Matcher move, boolean told) {
        String from = move.group(1);
        String verb = move.group(2);
        String to = move.group(3).trim();
        Matcher f = FIELD.matcher(from);
        String field = f.find() ? f.group(1) : "";
        String target = field.isEmpty() ? from : from.substring(0, f.start());
        if (verb.matches("改[名叫].*")) field = "標題";
        if (verb.startsWith("延長")) field = "結束時間";
        if (verb.matches("設.*") && field.isEmpty()) return false;
        if (!told && field.isEmpty() && !points(target)) return false;
        if (!told && !field.isEmpty() && target.trim().isEmpty() && verb.equals("改")) return false;

        String[] parts = field.equals("標題") || field.startsWith("名") ? new String[]{to} : to.split("[" + STOPS + "]");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty()) continue;
            Matcher more = FIELD_FIRST.matcher(p);
            if (more.matches()) {
                if (!value(more.group(1), verb, more.group(2), told)) return false;
            } else if (!value(i == 0 ? field : "", verb, p.replaceFirst("^(?:然後|還有|並且|而且|也|就)+", ""), told)) {
                return false;
            }
        }
        query = read(target);
        return named(told || !field.isEmpty() || NOUN.matcher(target).find());
    }

    /** Reads one thing the event is changed to. */
    private boolean value(String field, String verb, String text, boolean told) {
        String t = text.replaceAll("(?:就好|好了|吧|開始|舉行)$", "").trim();
        if (t.isEmpty()) return false;
        if (field.equals("標題") || field.startsWith("名")) {
            title = SpokenEvents.cut(t);
            return true;
        }
        if (field.startsWith("地") || field.equals("位置")) {
            place = t.replaceFirst("^在", "");
            return true;
        }
        StringBuilder s = new StringBuilder(t.replaceAll("^(?:同一?天|當天)的?", ""));
        if (field.startsWith("提醒")) {
            reminders = t.matches(".*(?:不|關|取消|沒有|無).*") ? new ArrayList<>() : ahead(t);
            if (reminders == null) problem = "要提前多久提醒？例如「提前一小時」";
            return true;
        }
        if (s.toString().contains("提醒") || s.toString().contains("通知")) {
            List<Integer> bells = SpokenEvents.reminders(s);
            if (bells != null) reminders = bells;
        }
        Matcher all = SpokenEvents.ALL_DAY.matcher(s);
        if (all.find()) {
            wholeDay = true;
            SpokenEvents.blank(s, all.start(), all.end());
        }
        if (!when(s, field)) return false;
        if (!problem.isEmpty()) return true;
        Matcher lasts = Pattern.compile("(?:長度|共|開|變成)?\\s*(" + SpokenEvents.LENGTH + ")(?!\\s*[之以]?[後前])").matcher(s);
        if (lasts.find()) {
            length = SpokenEvents.minutes(lasts.group(1));
            SpokenEvents.blank(s, lasts.start(), lasts.end());
        }
        boolean time = hasTime() || length != null || wholeDay || reminders != null;
        String left = SpokenEvents.clean(s.toString().replaceAll("結束|為止", "" + GAP)).replaceAll("^(?:的|成|到)+|(?:的時候|的時間|的)$", "").trim();
        if (left.isEmpty()) return time;
        if (left.matches(VAGUE)) {
            problem = "要改到哪一天、幾點？例如「改到後天下午三點」";
            return true;
        }
        String at = left.replaceFirst("^(?:在|到|去)", "");
        boolean said = !at.equals(left) || s.toString().matches("(?s).*在\\s*" + Pattern.quote(at) + ".*");
        boolean somewhere = at.matches(".{0,18}" + SpokenEvents.PLACE_END) && !at.matches("(?:" + SpokenEvents.VERB + "|[去回到跟和找]).*")
                || at.matches("視訊|遠端|遠距|實體|家裡|公司.{0,6}|線上.{0,4}");
        boolean toPlace = verb.matches(".*[到在去至]$|改約");
        if (time && !told && !said && !somewhere) return false;
        if (somewhere || said && toPlace || toPlace && !time) {
            if (!told && toPlace && !verb.startsWith("改") && !somewhere) return false;
            place = at;
        } else if (!time && verb.matches("改[成為]|換成|(?:更改|變更|修改)[成為]")) {
            title = SpokenEvents.cut(left);
        } else {
            return false;
        }
        return true;
    }

    private static List<Integer> ahead(String t) {
        StringBuilder s = new StringBuilder(t);
        List<Integer> out = SpokenEvents.reminders(s);
        if (out != null) return out;
        Matcher m = Pattern.compile(SpokenEvents.AHEAD).matcher(t);
        while (m.find()) {
            Integer n = SpokenEvents.minutes(m.group().replaceAll("分$", "分鐘"));
            if (n == null) continue;
            if (out == null) out = new ArrayList<>();
            out.add(n);
        }
        return out;
    }

    private boolean hasTime() {
        return day != null || lastDay != null || month != null || weeks != 0 || months != 0 || clock != null || endClock != null || !period.isEmpty();
    }

    /** The new day and time; takes them out of {@code s}. */
    private boolean when(StringBuilder s, String field) {
        List<SpokenEvents.Token> tokens = reader.tokens(s);
        SpokenEvents.Token last = null;
        String all = s.toString();
        for (SpokenEvents.Token t : tokens) {
            if (t.festival) continue;
            String gap = last == null ? all.substring(0, t.from) : all.substring(last.to, t.from);
            Matcher to = SpokenEvents.ENDS_WITH_TO.matcher(gap);
            boolean until = to.find() && last != null;
            if (t.type == SpokenEvents.T_REPEAT) {
                problem = "重複的方式不能用說的改，請點開行程修改";
                return true;
            }
            if (t.type == SpokenEvents.T_REMARK) {
                problem = t.note;
                return true;
            }
            if (t.type == SpokenEvents.T_DATE) {
                if (t.vague) {
                    if (day != null) return false;
                    boolean month = t.date.getDayOfMonth() == 1 && all.substring(t.from, t.to).contains("月");
                    int n = all.startsWith("下下", t.from) ? 2 : 1;
                    if (month) months = n;
                    else weeks = n;
                } else if (day == null) {
                    day = t.date;
                    nextDay = t.nextDay;
                    bareWeekday = t.bareWeekday;
                    bareDay = t.bareDay;
                    if (t.weekend) lastDay = null;
                } else if (until && lastDay == null) {
                    lastDay = SpokenEvents.after(t, day);
                } else if (!day.equals(t.date)) {
                    return false;
                }
            } else if (t.type == SpokenEvents.T_CLOCK) {
                if (clock == null && endClock == null && field.startsWith("結束")
                        || clock == null && endClock == null && all.substring(t.to).matches("\\s*(?:結束|為止).*")) endClock = t.clock;
                else if (clock == null && endClock == null) clock = t.clock;
                else if (until && endClock == null) endClock = t.clock;
                else return false;
            } else {
                if (!period.isEmpty() || clock != null) return false;
                period = t.period;
            }
            if (until) SpokenEvents.blank(s, last.to + to.start(), t.from);
            SpokenEvents.blank(s, t.from, t.to);
            last = t;
        }
        Matcher named = RANGE_NAMED.matcher(s);
        if (day == null && named.find()) {
            Query q = new Query();
            ranges(q, s);
            month = q.from;
        }
        return true;
    }

    /** What {@link #CHANGE} makes of an event. */
    After apply(LocalDateTime start, LocalDateTime end, boolean allDay, String oldTitle, String oldPlace) {
        After r = new After();
        r.title = title == null ? oldTitle : title;
        r.location = place == null ? oldPlace : place;
        r.reminders = reminders;
        r.allDay = allDay;
        List<String> notes = new ArrayList<>();
        LocalDateTime a = start;
        LocalDateTime b = end;
        if (!allDay && !b.isAfter(a)) b = a.plusMinutes(length == null && longer == 0 && endClock == null ? 0 : 60);
        long minutes = ChronoUnit.MINUTES.between(a, b);
        boolean spans = ChronoUnit.DAYS.between(a.toLocalDate(), b.toLocalDate()) > 0;

        if ((shift % 1440 != 0 || longer % 1440 != 0 || length != null || endClock != null && clock == null) && allDay) {
            r.problem = "「" + oldTitle + "」是全天行程，請說改到幾點，例如「改到下午三點」";
        }
        a = a.plusMonths(shiftMonths).plusMinutes(shift);

        // ---- Which day
        LocalDate old = a.toLocalDate();
        LocalDate d = newDay(old);
        String part = clock != null && !clock.period.isEmpty() ? clock.period : period;
        if (day == null && weeks == 0 && months == 0 && month == null) {
            if (part.startsWith("明")) d = today.plusDays(1);
            else if (part.startsWith("今")) d = today;
        }
        a = a.plusDays(ChronoUnit.DAYS.between(old, d));

        // ---- What time
        boolean whole = wholeDay || allDay && clock == null && period.isEmpty();
        if (whole) {
            long days = allDay || spans ? ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate()) : 0;
            a = d.atStartOfDay();
            b = lastDay != null ? lastDay.atStartOfDay() : a.plusDays(days + longer / 1440);
            r.allDay = true;
            if (b.isBefore(a)) r.problem = "「" + oldTitle + "」沒有那麼長，不能縮短這麼多";
        } else {
            r.allDay = false;
            if (allDay) minutes = 60;
            int was = allDay ? -1 : start.getHour() * 60 + start.getMinute();
            if (clock != null) {
                a = d.atStartOfDay().plusMinutes(minute(clock, part, was, notes));
            } else if (!period.isEmpty()) {
                int[] hours = hours(period);
                int at = was >= hours[0] && was < hours[1] ? was : SpokenEvents.usual(period) * 60;
                if (at != was) notes.add("沒說幾點，先排在 " + SpokenEvents.usual(period) + ":00");
                a = d.atStartOfDay().plusMinutes(at);
            }
            b = a.plusMinutes(length != null ? length : minutes + longer);
            if (endClock != null) b = endOf(a);
            else if (lastDay != null) b = lastDay.atTime(b.toLocalTime());
            if (longer < 0 && minutes + longer < 1) r.problem = "「" + oldTitle + "」沒有那麼長，不能縮短這麼多";
        }
        if (b.isBefore(a)) b = a;
        r.start = a;
        r.end = b;
        r.moved = r.allDay != allDay || !a.equals(start) || !b.equals(end);
        boolean over = r.allDay ? b.toLocalDate().isBefore(today) : !b.isAfter(now) && !a.isAfter(now);
        if (r.moved && over && r.problem.isEmpty()) notes.add("這個時間已經過了");
        if (!r.moved && r.reminders == null && r.title.equals(oldTitle) && r.location.equals(oldPlace) && r.problem.isEmpty()) {
            r.problem = "和現在一樣，沒有要改的地方";
        }
        r.note = String.join("；", notes);
        return r;
    }

    private LocalDate newDay(LocalDate old) {
        if (weeks != 0) {
            return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(weeks)
                    .with(TemporalAdjusters.nextOrSame(old.getDayOfWeek()));
        }
        if (months != 0 || month != null) {
            LocalDate m = month != null ? month : today.withDayOfMonth(1).plusMonths(months);
            return m.withDayOfMonth(Math.min(old.getDayOfMonth(), m.lengthOfMonth()));
        }
        if (day == null) return old;
        if (nextDay) return old.plusDays(1);
        if (bareWeekday) {
            // 把下週三的會議改到週五: the Friday of that week, as long as it is still to come.
            LocalDate same = old.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(day.getDayOfWeek()));
            if (!same.isBefore(today)) return same;
        }
        if (bareDay && day.getDayOfMonth() <= old.lengthOfMonth()) {
            LocalDate same = old.withDayOfMonth(day.getDayOfMonth());
            if (!same.isBefore(today)) return same;
        }
        return day;
    }

    /** Without 早上 or 晚上 the hour nearest to the old one is meant; {@code was} is -1 when there is none. */
    private static int minute(SpokenEvents.Clock c, String part, int was, List<String> notes) {
        if (!part.isEmpty()) return SpokenEvents.minuteOfDay(c, part);
        int at = c.hour * 60 + c.minute;
        if (c.leadingZero || c.hour == 0 || c.hour > 12) return at;
        int am = at % 720;
        int pm = am + 720;
        if (was < 0) {
            boolean later = c.hour <= 6 || c.hour == 12;
            if (c.hour != 12) notes.add("沒說早上或晚上，先排在" + (later ? "下午" : "早上"));
            return later ? pm : am;
        }
        int early = Math.abs(am - was) + (am < 360 && was >= 360 ? 720 : 0);
        return early < Math.abs(pm - was) ? am : pm;
    }

    private LocalDateTime endOf(LocalDateTime a) {
        LocalDateTime from = a.toLocalDate().atStartOfDay();
        int at = endClock.period.isEmpty() ? endClock.hour * 60 + endClock.minute : SpokenEvents.minuteOfDay(endClock, endClock.period);
        if (lastDay != null) return lastDay.atStartOfDay().plusMinutes(at);
        LocalDateTime b = from.plusMinutes(at);
        if (!b.isAfter(a) && endClock.period.isEmpty() && endClock.hour <= 12) b = b.plusHours(12);
        while (!b.isAfter(a)) b = b.plusHours(endClock.period.isEmpty() && endClock.hour <= 12 ? 12 : 24);
        return b;
    }

    // ===================== Which events =====================

    private Query read(String text) {
        Query q = new Query();
        StringBuilder s = new StringBuilder(text);
        Matcher m = PICK_NEXT.matcher(s);
        if (take(m, s)) q.pick = NEXT;
        m = PICK_PREVIOUS.matcher(s);
        if (q.pick == ANY && take(m, s)) q.pick = PREVIOUS;
        m = PICK_FIRST.matcher(s);
        if (q.pick == ANY && take(m, s)) q.pick = EARLIEST;
        m = PICK_LAST.matcher(s);
        if (q.pick == ANY && take(m, s)) q.pick = LATEST;
        m = Pattern.compile("所有的?|全部的?|(?<!首)都").matcher(s);
        while (m.find()) {
            q.all = true;
            SpokenEvents.blank(s, m.start(), m.end());
        }
        ranges(q, s);
        times(q, s);
        if (q.from == null && take(RANGE_SOON.matcher(s), s)) days(q, today, today.plusDays(6), "接下來 7 天");
        m = NAMED_CALENDAR.matcher(s);
        if (m.find()) {
            String name = words(m.group(1).replaceFirst("^.*[在到]", ""));
            if (!name.isEmpty()) {
                q.calendar = name;
                SpokenEvents.blank(s, m.start(), m.end());
            }
        }
        q.words = words(s.toString());
        return q;
    }

    private static boolean take(Matcher m, StringBuilder s) {
        if (!m.find()) return false;
        SpokenEvents.blank(s, m.start(), m.end());
        return true;
    }

    private static String blank(String s, int from, int to) {
        StringBuilder b = new StringBuilder(s);
        SpokenEvents.blank(b, from, to);
        return b.toString();
    }

    private String withoutTime(String s) {
        Query q = new Query();
        StringBuilder b = new StringBuilder(s);
        ranges(q, b);
        times(q, b);
        return b.toString().replace("" + GAP, "");
    }

    private static void days(Query q, LocalDate from, LocalDate to, String name) {
        q.from = from;
        q.to = to;
        q.days = name;
    }

    private void ranges(Query q, StringBuilder s) {
        Matcher m = RANGE_AHEAD.matcher(s);
        if (m.find()) {
            String unit = m.group(3) != null ? m.group(3) : m.group(5);
            String count = m.group(2) != null ? m.group(2) : m.group(4);
            Integer n = count.equals("幾") ? Integer.valueOf(7) : SpokenEvents.number(count);
            boolean back = "過去".equals(m.group(1)) || "前".equals(m.group(1));
            if (n != null && n > 0 && n < 400) {
                int sign = back ? -1 : 1;
                LocalDate far = unit.equals("天") ? today.plusDays(sign * (n - 1L)) : unit.contains("月")
                        ? today.plusMonths(sign * (long) n) : today.plusWeeks(sign * (long) n).minusDays(sign);
                String name = count.equals("幾") ? "接下來 7 天" : (back ? "過去 " : "接下來 ") + n + (unit.equals("天") ? " 天"
                        : unit.contains("月") ? " 個月" : " 週");
                if (count.equals("幾") && back) name = "過去 7 天";
                days(q, back ? far : today, back ? today : far, name);
                SpokenEvents.blank(s, m.start(), m.end());
                return;
            }
        }
        m = RANGE_WEEK.matcher(s);
        if (m.find()) {
            String w = m.group(1);
            LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(which(w));
            days(q, monday, monday.plusDays(6), (w.equals("本") ? "這" : w) + "週");
            SpokenEvents.blank(s, m.start(), m.end());
            return;
        }
        m = RANGE_MONTH.matcher(s);
        if (m.find()) {
            String w = m.group(1);
            LocalDate first = today.withDayOfMonth(1).plusMonths(which(w));
            days(q, first, first.with(TemporalAdjusters.lastDayOfMonth()), (w.equals("本") ? "這" : w) + "個月");
            SpokenEvents.blank(s, m.start(), m.end());
            return;
        }
        m = RANGE_NAMED.matcher(s);
        if (m.find()) {
            Integer n = SpokenEvents.number(m.group(2));
            if (n != null && n >= 1 && n <= 12) {
                LocalDate first = LocalDate.of(today.getYear(), n, 1);
                if (m.group(1) != null) first = first.plusYears(m.group(1).equals("明年") ? 1 : m.group(1).equals("去年") ? -1 : 0);
                else if (first.plusMonths(6).isBefore(today)) first = first.plusYears(1);
                days(q, first, first.with(TemporalAdjusters.lastDayOfMonth()),
                        (first.getYear() == today.getYear() ? "" : first.getYear() + " 年 ") + n + " 月");
                SpokenEvents.blank(s, m.start(), m.end());
                return;
            }
        }
        m = RANGE_YEAR.matcher(s);
        if (m.find()) {
            int year = today.getYear() + (m.group(1).equals("明年") ? 1 : m.group(1).equals("去年") ? -1 : 0);
            days(q, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), m.group(1));
            SpokenEvents.blank(s, m.start(), m.end());
        }
    }

    private static int which(String w) {
        return w.equals("下下") ? 2 : w.equals("下") ? 1 : w.equals("上") ? -1 : w.equals("上上") ? -2 : 0;
    }

    private void times(Query q, StringBuilder s) {
        String all = s.toString();
        SpokenEvents.Token last = null;
        SpokenEvents.Clock first = null;
        String part = "";
        for (SpokenEvents.Token t : reader.tokens(s)) {
            if (t.type == SpokenEvents.T_REMARK) continue;
            String gap = last == null ? "" : all.substring(last.to, t.from);
            Matcher to = SpokenEvents.ENDS_WITH_TO.matcher(gap);
            boolean until = last != null && to.find();
            if (t.type == SpokenEvents.T_REPEAT) {
                q.series = true;
                q.weekdays.addAll(t.repeat.weekdays);
            } else if (t.type == SpokenEvents.T_DATE) {
                if (t.festival && q.from != null) continue;
                if (t.vague) continue;
                if (q.from == null) {
                    days(q, t.date, t.weekend ? t.date.plusDays(t.date.getDayOfWeek() == DayOfWeek.SATURDAY ? 1 : 0) : t.date, "");
                    if (t.weekend) q.days = all.substring(t.from, t.to).trim();
                } else if (until || t.date.isAfter(q.from) && gap.matches("\\s*[、,和跟與及]?\\s*")) {
                    q.to = t.date.isBefore(q.from) ? q.from.with(TemporalAdjusters.nextOrSame(t.date.getDayOfWeek())) : t.date;
                    q.days = "";
                } else {
                    continue;
                }
            } else if (t.type == SpokenEvents.T_CLOCK) {
                if (first != null && !until) continue;
                String p = t.clock.period.isEmpty() ? part : t.clock.period;
                if (first == null) {
                    first = t.clock;
                    part = p;
                    if (p.isEmpty() && t.clock.hour >= 1 && t.clock.hour <= 12 && !t.clock.leadingZero) {
                        q.times.add(t.clock.hour % 12 * 60 + t.clock.minute);
                        q.times.add(t.clock.hour % 12 * 60 + t.clock.minute + 720);
                    } else {
                        q.times.add(p.isEmpty() ? t.clock.hour * 60 + t.clock.minute : SpokenEvents.minuteOfDay(t.clock, p));
                    }
                    nearDay(q, p);
                } else {
                    int at = p.isEmpty() ? t.clock.hour * 60 + t.clock.minute : SpokenEvents.minuteOfDay(t.clock, p);
                    int from = q.times.get(q.times.size() - 1);
                    if (q.times.size() == 2 && from % 720 < 7 * 60) q.times.remove(0);
                    else if (q.times.size() == 2) from = q.times.remove(1) - 720;
                    while (at <= from) at += 720;
                    q.until = at;
                }
            } else {
                if (q.hourFrom >= 0) continue;
                int[] h = hours(t.period);
                q.hourFrom = h[0];
                q.hourTo = h[1];
                q.period = t.period.replaceFirst("^[今明](?=[早晚])", "").replaceFirst("^早$", "早上").replaceFirst("^晚$", "晚上");
                part = t.period;
                nearDay(q, t.period);
            }
            if (until) SpokenEvents.blank(s, last.to + to.start(), t.from);
            SpokenEvents.blank(s, t.from, t.to);
            last = t;
        }
        if (!q.times.isEmpty()) q.hourFrom = q.hourTo = -1;
    }

    private void nearDay(Query q, String part) {
        if (q.from != null) return;
        if (part.startsWith("今")) days(q, today, today, "");
        if (part.startsWith("明")) days(q, today.plusDays(1), today.plusDays(1), "");
    }

    /** When something in that part of the day begins, in minutes after midnight. */
    private static int[] hours(String part) {
        switch (part) {
            case "凌晨":
                return new int[]{0, 360};
            case "清晨":
            case "早晨":
            case "一早":
                return new int[]{240, 600};
            case "中午":
                return new int[]{660, 840};
            case "下午":
            case "午後":
                return new int[]{720, 1080};
            case "傍晚":
                return new int[]{960, 1170};
            case "晚上":
            case "晚間":
            case "夜裡":
            case "今晚":
            case "明晚":
                return new int[]{1020, 1560};
            case "半夜":
            case "深夜":
            case "午夜":
                return new int[]{1320, 1740};
            default:
                return new int[]{240, 720};
        }
    }

    private static String words(String s) {
        String t = s.replaceAll("(?:請問|那一?[個場次堂筆]|這一?[個場次堂筆]|我們?(?!的)|我們?的|目前|原本的?|原來的?|本來的?|現在|一下|到底|還有?|總共|一共|(?:有關|相關)(?=的|$))", "" + GAP)
                .replaceAll("[" + STOPS + "、,:\\s]", "" + GAP);
        List<String> out = new ArrayList<>();
        for (String piece : t.split("" + GAP)) {
            String p = edges(piece);
            while (p.matches(".*(?:的行程|的活動|的事情?|行程|的安排|那天|當天|的時候|的時間)$")) {
                p = edges(p.replaceFirst("(?:的行程|的活動|的事情?|行程|的安排|那天|當天|的時候|的時間)$", ""));
            }
            if (p.isEmpty() || p.matches(GENERIC + "+")) continue;
            out.add(p);
        }
        if (out.size() > 1 && out.stream().anyMatch(p -> p.length() > 1)) out.removeIf(p -> p.length() == 1);
        return String.join(" ", out);
    }

    private static String edges(String s) {
        String t = s;
        for (String before = ""; !before.equals(t); ) {
            before = t;
            t = t.replaceFirst("^(?:把|將|的|要|會(?![議計客考])|是|有(?!氧)|在|於|跟|和|與|及|、|需要|得|去(?=" + SpokenEvents.VERB + "))+", "")
                    .replaceFirst("(?:的|了|嗎|呢|啊|是|在|於|有|要|會(?<!聚會|約會|開會|例會|週會|晨會|早會|晚會|月會|大會|宴會|茶會|年會|同學會|家長會|說明會|發表會|演唱會|音樂會|研討會|讀書會|座談會|工會|協會|都會|社會|機會|才會|討論會|董事會|股東會)|跟|和|與|及|、)$", "").trim();
        }
        return t;
    }

    // ===================== Finding them =====================

    /** The events that are meant, soonest first; for {@link #PREVIOUS} the latest first. */
    Found find(List<CalendarEvent> pool, ZoneId zone) {
        Found out = new Found();
        List<CalendarEvent> days = new ArrayList<>();
        String calendar = key(query.calendar);
        for (CalendarEvent ev : pool) if (onDays(ev, zone) && key(ev.calendarName).contains(calendar)) days.add(ev);
        if (days.isEmpty() && !calendar.isEmpty()) {
            out.noCalendar = true;
            for (CalendarEvent ev : pool) if (key(ev.calendarName).contains(calendar)) out.noCalendar = false;
        }
        days.sort(Comparator.<CalendarEvent>comparingLong(ev -> ev.startEpochDay)
                .thenComparing(ev -> !ev.allDay).thenComparingLong(ev -> ev.beginMillis));
        List<CalendarEvent> fits = new ArrayList<>();
        for (CalendarEvent ev : days) if (atTime(ev, zone, false)) fits.add(ev);
        if (kind == ASK && query.hasTime() || fits.isEmpty()) {
            fits.clear();
            for (CalendarEvent ev : days) if (atTime(ev, zone, true)) fits.add(ev);
        }

        // ---- By name: exactly as said, then as near as it gets
        List<CalendarEvent> named = new ArrayList<>();
        if (query.words.isEmpty()) {
            named.addAll(fits);
        } else {
            List<String[]> terms = terms(query.words);
            for (int tier = 0; tier < 3 && (named.isEmpty() || kind == ASK && tier < 2); tier++) {
                for (CalendarEvent ev : fits) if (!named.contains(ev) && has(ev, terms, tier)) named.add(ev);
            }
            if (named.isEmpty() && kind != CHANGE) {
                for (String one : query.words.split("(?<=.)[跟和與及、\\s](?=.)")) {
                    int before = named.size();
                    for (int tier = 0; tier < 3 && named.size() == before; tier++) {
                        for (CalendarEvent ev : fits) if (!named.contains(ev) && has(ev, terms(one), tier)) named.add(ev);
                    }
                    if (named.size() > before) continue;
                    named.clear();
                    break;
                }
                out.several = !named.isEmpty();
            }
            if (named.isEmpty()) {
                named.addAll(nearest(fits));
                out.loose = !named.isEmpty();
            }
            named.sort(Comparator.comparingInt(fits::indexOf));
        }
        if (named.isEmpty() && kind != ASK && query.from != null && !fits.isEmpty()
                && ChronoUnit.DAYS.between(query.from, query.to) < 7) {
            named.addAll(fits);
            out.others = true;
        }
        out.moreDates = pick(named, zone);
        out.list.addAll(named);
        return out;
    }

    /** @return true when dates of a repeating event were left out */
    private boolean pick(List<CalendarEvent> list, ZoneId zone) {
        long at = now.atZone(zone).toInstant().toEpochMilli();
        if (query.pick == PREVIOUS) {
            list.removeIf(ev -> !isOver(ev, zone));
            java.util.Collections.reverse(list);
            keep(list, 1);
            return false;
        }
        if (query.pick == NEXT) {
            list.removeIf(ev -> ev.allDay && query.words.isEmpty() ? true : ev.allDay ? isOver(ev, zone) : ev.beginMillis < at);
            keep(list, 1);
            return false;
        }
        if (query.pick == EARLIEST || query.pick == LATEST) {
            List<CalendarEvent> timed = new ArrayList<>(list);
            timed.removeIf(ev -> ev.allDay);
            if (!timed.isEmpty()) {
                list.clear();
                list.addAll(timed);
            }
            if (query.pick == LATEST) java.util.Collections.reverse(list);
            keep(list, 1);
            return false;
        }
        if (query.rest) list.removeIf(ev -> isOver(ev, zone));
        if (query.from != null) return false;

        // ---- No day was said: what is still to come, each series once, or else what was last
        List<CalendarEvent> coming = new ArrayList<>(list);
        coming.removeIf(ev -> isOver(ev, zone));
        boolean none = coming.isEmpty();
        if (none) {
            coming.addAll(list);
            java.util.Collections.reverse(coming);
        }
        if (kind != ASK && query.words.isEmpty() && query.hasTime() && !coming.isEmpty()) {
            long day = coming.get(0).startEpochDay; // 三點的會議: on the nearest day that has one
            coming.removeIf(ev -> ev.startEpochDay != day);
        }
        int often = kind == ASK ? 3 : 1;
        java.util.Map<Long, Integer> seen = new java.util.HashMap<>();
        boolean cut = coming.removeIf(ev -> ev.eventId >= 0L && seen.merge(ev.eventId, 1, Integer::sum) > often);
        list.clear();
        list.addAll(coming);
        if (none) keep(list, 3);
        return cut;
    }

    private static void keep(List<CalendarEvent> list, int n) {
        while (list.size() > n) list.remove(list.size() - 1);
    }

    boolean isOver(CalendarEvent ev, ZoneId zone) {
        return ev.allDay ? ev.endEpochDay < today.toEpochDay()
                : Math.max(ev.beginMillis, ev.endMillis) <= now.atZone(zone).toInstant().toEpochMilli();
    }

    private static long lastDay(CalendarEvent ev, ZoneId zone) {
        if (ev.allDay || ev.endMillis <= ev.beginMillis) return Math.max(ev.startEpochDay, ev.allDay ? ev.endEpochDay : 0);
        return Instant.ofEpochMilli(ev.endMillis - 1L).atZone(zone).toLocalDate().toEpochDay();
    }

    private boolean onDays(CalendarEvent ev, ZoneId zone) {
        if (!query.weekdays.isEmpty() && !query.weekdays.contains(LocalDate.ofEpochDay(ev.startEpochDay).getDayOfWeek().getValue())) {
            return false;
        }
        if (query.from == null) return true;
        // Late at night belongs to the evening before.
        boolean late = query.hourTo > 1440 || !query.times.isEmpty() && query.times.get(query.times.size() - 1) >= 1440;
        return ev.startEpochDay <= query.to.toEpochDay() + (late && !ev.allDay ? 1 : 0) && lastDay(ev, zone) >= query.from.toEpochDay();
    }

    /** @param cover also what began before and is still going on then */
    private boolean atTime(CalendarEvent ev, ZoneId zone, boolean cover) {
        if (!query.hasTime()) return true;
        if (ev.allDay) return cover && kind == ASK;
        LocalDateTime start = LocalDateTime.ofInstant(Instant.ofEpochMilli(ev.beginMillis), zone);
        LocalDateTime end = LocalDateTime.ofInstant(Instant.ofEpochMilli(Math.max(ev.beginMillis + 60_000L, ev.endMillis)), zone);
        long first = query.from == null ? ev.startEpochDay - 1 : Math.max(query.from.toEpochDay(), ev.startEpochDay - 1);
        long last = query.to == null ? ev.startEpochDay : Math.min(query.to.toEpochDay(), lastDay(ev, zone));
        for (long d = first; d <= Math.min(last, first + 40); d++) {
            LocalDateTime base = LocalDate.ofEpochDay(d).atStartOfDay();
            long a = ChronoUnit.MINUTES.between(base, start);
            long b = ChronoUnit.MINUTES.between(base, end);
            if (query.hourFrom >= 0) {
                if (cover ? a < query.hourTo && b > query.hourFrom : a >= query.hourFrom && a < query.hourTo) return true;
            } else {
                for (int t : query.times) {
                    if (query.until >= 0 && kind == ASK ? a < query.until && b > t : cover ? a <= t && b > t : a == t) return true;
                }
            }
        }
        return false;
    }

    // ---------- Words

    /** Letters and digits only, as names are compared. It runs over every event, so it has to be quick. */
    private static String key(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; s != null && i < s.length(); i++) {
            char c = SpokenEvents.same(s.charAt(i));
            if (Character.isLetterOrDigit(c)) out.append(Character.toLowerCase(c));
        }
        return out.toString();
    }

    /** Every word that has to be there, each with other ways to say it. */
    private static List<String[]> terms(String words) {
        List<String[]> out = new ArrayList<>();
        for (String w : words.split("[\\s的]|(?<=.)[跟和與](?=.)")) {
            String k = key(w);
            if (k.isEmpty()) continue;
            if (k.matches("會議|開會|會")) out.add(new String[]{"會議", "開會", "例會", "週會", "早會", "晨會", "月會", "meeting"});
            else if (k.matches("看?牙醫?|牙科")) out.add(new String[]{"看牙", "牙醫", "牙科"});
            else if (k.matches("剪頭?髮|理髮")) out.add(new String[]{"剪髮", "剪頭髮", "理髮", "髮廊"});
            else out.add(new String[]{k});
        }
        if (out.size() > 1) {
            List<String[]> longer = new ArrayList<>(out);
            longer.removeIf(t -> t.length == 1 && t[0].length() == 1);
            if (!longer.isEmpty()) return longer;
        }
        return out;
    }

    /** Tier 0 looks at the name, 1 at everything that was written down, 2 at the name of the calendar. */
    private static boolean has(CalendarEvent ev, List<String[]> terms, int tier) {
        String name = key(ev.title);
        String all = tier == 0 ? name : tier == 1 ? name + "\n" + key(ev.location) + "\n" + key(ev.description) + "\n" + key(ev.statusLabel)
                : name + "\n" + key(ev.calendarName);
        for (String[] ways : terms) {
            boolean found = false;
            for (String w : ways) {
                // A single character says little: 車 is not 搭車去台北.
                if (w.length() == 1 ? name.equals(w) : all.contains(w)) found = true;
            }
            if (!found) return false;
        }
        return !terms.isEmpty();
    }

    /** The ones whose name shares the longest piece with what was said, at least two characters and half of it. */
    private List<CalendarEvent> nearest(List<CalendarEvent> list) {
        String said = key(query.words);
        List<CalendarEvent> out = new ArrayList<>();
        int best = Math.max(2, (said.length() + 1) / 2);
        for (CalendarEvent ev : list) {
            int n = common(said, key(ev.title));
            if (n < best) continue;
            if (n > best) out.clear();
            best = n;
            out.add(ev);
        }
        return out;
    }

    private static int common(String a, String b) {
        int best = 0;
        int[] row = new int[b.length() + 1];
        for (int i = 1; i <= a.length(); i++) {
            for (int j = b.length(); j >= 1; j--) {
                row[j] = a.charAt(i - 1) == b.charAt(j - 1) ? row[j - 1] + 1 : 0;
                best = Math.max(best, row[j]);
            }
        }
        return best;
    }

    // ===================== In words =====================

    /** 明天下午, 下週, 12/30（三）; empty when no day and no time was said. */
    String when() {
        StringBuilder s = new StringBuilder();
        if (!query.days.isEmpty()) s.append(query.days);
        else if (query.from != null) {
            s.append(day(query.from));
            if (query.to.isAfter(query.from)) s.append("到").append(day(query.to));
        }
        if (!query.period.isEmpty()) s.append(query.period);
        if (!query.times.isEmpty()) {
            int t = query.times.get(query.times.size() - 1);
            if (query.times.size() == 2) s.append(s.length() == 0 ? "" : " ").append(t / 60 == 12 ? 12 : t / 60 - 12).append(t % 60 == 0 ? " 點" : ":" + two(t % 60));
            else s.append(" ").append(t / 60 % 24).append(":").append(two(t % 60));
            if (query.until >= 0) s.append("–").append(query.until / 60 % 24).append(":").append(two(query.until % 60));
        }
        return s.toString().trim();
    }

    private static String two(int n) {
        return n < 10 ? "0" + n : "" + n;
    }

    private String day(LocalDate d) {
        long away = ChronoUnit.DAYS.between(today, d);
        if (away >= -2 && away <= 2) return away == 0 ? "今天" : away == 1 ? "明天" : away == 2 ? "後天" : away == -1 ? "昨天" : "前天";
        return (d.getYear() == today.getYear() ? "" : d.getYear() + "/") + d.getMonthValue() + "/" + d.getDayOfMonth()
                + "（" + Repeat.weekday(d.getDayOfWeek().getValue()).replaceFirst("^週", "") + "）";
    }

    /** What was looked for: 明天下午的「看牙醫」. */
    String what() {
        String w = when();
        String name = !query.words.isEmpty() ? "「" + query.words + "」" : "行程";
        if (!query.calendar.isEmpty()) name = "「" + query.calendar + "」日曆的" + name;
        return w.isEmpty() ? name : w + "的" + name;
    }

    @Override
    public String toString() {
        return (kind == ASK ? "查詢" : kind == DELETE ? "刪除" : "修改") + (sure ? "" : "?") + " " + what() + (query.free ? " 空檔" : "")
                + (query.pick == ANY ? "" : " 第" + query.pick) + (query.all ? " 全部" : "") + (query.series ? " 系列" + query.weekdays : "")
                + (query.rest ? " 剩下" : "") + (query.from == null ? "" : " [" + query.from + "~" + query.to + "]")
                + (query.times.isEmpty() ? "" : " " + query.times) + (problem.isEmpty() ? "" : " ✗" + problem);
    }
}
