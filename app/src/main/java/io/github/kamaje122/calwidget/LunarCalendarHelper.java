package io.github.kamaje122.calwidget;

import android.icu.util.ChineseCalendar;
import android.icu.util.TimeZone;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fast, zero-dependency Traditional Chinese Lunar Calendar helper backed by Android ICU.
 * Uses UTC-noon epoch millis so ChineseCalendar converts Gregorian dates accurately
 * (e.g. 2026-11-26 -> "丙午年十月十八", 2026-11-01 -> "廿三").
 */
public final class LunarCalendarHelper {

    private static final String[] STEMS = {
            "甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸"
    };
    private static final String[] BRANCHES = {
            "子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥"
    };
    private static final String[] LUNAR_MONTHS = {
            "正月", "二月", "三月", "四月", "五月", "六月",
            "七月", "八月", "九月", "十月", "十一月", "臘月"
    };
    private static final String[] LUNAR_DAYS = {
            "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
            "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
            "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    };

    public static final class LunarInfo {
        public final String yearGanZhi; // e.g. "丙午年"
        public final String monthName;  // e.g. "十月" or "閏六月"
        public final String dayName;    // e.g. "十八", "初一"
        public final int dayOfMonth;

        LunarInfo(String yearGanZhi, String monthName, String dayName, int dayOfMonth) {
            this.yearGanZhi = yearGanZhi;
            this.monthName = monthName;
            this.dayName = dayName;
            this.dayOfMonth = dayOfMonth;
        }
    }

    /**
     * Months that begin a day off in Android's own lunar calendar (every month of 2026–2035 checked).
     * Each row: first day, last day, and a day of the same lunar month that Android does name correctly.
     */
    private static final LocalDate[][] CORRECTED = {
            {LocalDate.of(2027, 2, 6), LocalDate.of(2027, 3, 7), LocalDate.of(2027, 2, 20)},
            {LocalDate.of(2030, 1, 4), LocalDate.of(2030, 2, 2), LocalDate.of(2030, 1, 20)},
            {LocalDate.of(2030, 2, 3), LocalDate.of(2030, 3, 3), LocalDate.of(2030, 2, 20)},
    };

    private static final Map<Long, LunarInfo> CACHE = new ConcurrentHashMap<>(512);
    private static final ThreadLocal<ChineseCalendar> THREAD_CAL =
            ThreadLocal.withInitial(() -> new ChineseCalendar(TimeZone.GMT_ZONE, Locale.TAIWAN));

    private LunarCalendarHelper() {
    }

    public static LunarInfo of(LocalDate date) {
        long key = date.toEpochDay();
        LunarInfo cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        if (CACHE.size() > 2500) {
            CACHE.clear();
        }
        for (LocalDate[] month : CORRECTED) {
            if (date.isBefore(month[0]) || date.isAfter(month[1])) continue;
            LunarInfo named = fromAndroid(month[2]);
            int day = (int) (key - month[0].toEpochDay()) + 1;
            LunarInfo info = new LunarInfo(named.yearGanZhi, named.monthName, LUNAR_DAYS[day - 1], day);
            CACHE.put(key, info);
            return info;
        }
        LunarInfo info = fromAndroid(date);
        CACHE.put(key, info);
        return info;
    }

    private static LunarInfo fromAndroid(LocalDate date) {
        ChineseCalendar cc = THREAD_CAL.get();
        cc.clear();
        // IMPORTANT: Do NOT call cc.set(y, m, d) because ChineseCalendar interprets (y,m,d)
        // as Lunar fields! Setting epoch millis at 12:00 UTC converts from Gregorian accurately.
        long utcNoonMillis = date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli();
        cc.setTimeInMillis(utcNoonMillis);

        int cycleYear = cc.get(ChineseCalendar.YEAR); // 1..60 sexagenary cycle (e.g. 2026 -> 43 -> 丙午)
        int cycleIdx = Math.floorMod(cycleYear - 1, 60);
        String ganZhi = STEMS[cycleIdx % 10] + BRANCHES[cycleIdx % 12] + "年";

        int monthIdx = Math.max(0, Math.min(11, cc.get(ChineseCalendar.MONTH)));
        boolean isLeap = cc.get(ChineseCalendar.IS_LEAP_MONTH) == 1;
        String mName = (isLeap ? "閏" : "") + LUNAR_MONTHS[monthIdx];

        int dom = Math.max(1, Math.min(30, cc.get(ChineseCalendar.DAY_OF_MONTH)));
        String dName = LUNAR_DAYS[dom - 1];

        return new LunarInfo(ganZhi, mName, dName, dom);
    }

    /** Returns compact lunar day string such as "十八" or "初一". */
    public static String getDayShort(LocalDate date) {
        return of(date).dayName;
    }

    /**
     * Returns header subtitle like "丙午年九月 - 十月" or "丙午年十月" matching Google Calendar.
     */
    public static String getRangeHeaderSubtitle(LocalDate start, LocalDate end) {
        LunarInfo a = of(start);
        LunarInfo b = of(end);
        if (a.yearGanZhi.equals(b.yearGanZhi)) {
            if (a.monthName.equals(b.monthName)) {
                return a.yearGanZhi + a.monthName;
            }
            return a.yearGanZhi + a.monthName + " - " + b.monthName;
        }
        return a.yearGanZhi + a.monthName + " - " + b.yearGanZhi + b.monthName;
    }

    /** The next date, from {@code from} on, with this lunar month and day (leap months left out); null when there is none. */
    static LocalDate next(int month, int day, LocalDate from) {
        if (month < 1 || month > 12 || day < 1 || day > 30) return null;
        for (LocalDate d = from; d.isBefore(from.plusDays(800)); d = d.plusDays(1)) {
            LunarInfo i = of(d);
            if (i.dayOfMonth == day && i.monthName.equals(LUNAR_MONTHS[month - 1])) return d;
        }
        return null;
    }

    /** Returns full lunar date string such as "農曆丙午年十月十八". */
    public static String getFullDateLabel(LocalDate date) {
        LunarInfo i = of(date);
        return "農曆" + i.yearGanZhi + i.monthName + i.dayName;
    }
}
