package io.github.kamaje122.calwidget;

import android.content.Intent;
import android.text.TextUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Locale;

/**
 * Unified calendar event model covering both Android CalendarContract instances
 * (Google Calendar, Exchange, local calendars) and Notion database/view entries.
 */
public final class CalendarEvent {

    public static final String EXTRA_HAS_EVENT = "km_has_event";
    public static final String EXTRA_EVENT_ID = "km_event_id";
    public static final String EXTRA_NOTION_PAGE_ID = "km_notion_page_id";
    public static final String EXTRA_SOURCE_KEY = "km_source_key";
    public static final String EXTRA_TITLE = "km_title";
    public static final String EXTRA_LOCATION = "km_location";
    private static final String EXTRA_MAP_TARGET = "km_map_target";
    private static final String EXTRA_TRAVEL = "km_travel_minutes";
    public static final String EXTRA_DESCRIPTION = "km_description";
    public static final String EXTRA_CALENDAR_NAME = "km_calendar_name";
    public static final String EXTRA_ACCOUNT_NAME = "km_account_name";
    public static final String EXTRA_STATUS_LABEL = "km_status_label";
    private static final String EXTRA_STATUS_STAGE = "km_status_stage";
    public static final String EXTRA_NOTION_URL = "km_notion_url";
    public static final String EXTRA_COLOR = "km_color";
    private static final String EXTRA_BADGE = "km_color_badge";
    private static final String EXTRA_RULED_COLOR = "km_color_ruled";
    public static final String EXTRA_CALENDAR_COLOR = "km_calendar_color";
    public static final String EXTRA_ALL_DAY = "km_all_day";
    public static final String EXTRA_START_EPOCH_DAY = "km_start_epoch_day";
    public static final String EXTRA_END_EPOCH_DAY = "km_end_epoch_day";
    public static final String EXTRA_BEGIN_MILLIS = "km_begin_millis";
    public static final String EXTRA_END_MILLIS = "km_end_millis";
    public static final String EXTRA_HAS_EXPLICIT_END = "km_has_explicit_end";

    public long eventId = -1L;
    public String notionPageId = "";
    public String sourceKey = "";
    public String orderKey = "";
    public String title = "";
    public String location = "";
    /** What to look up in Google Maps when it is more exact than {@link #location}, otherwise "". */
    public String mapTarget = "";
    public String description = "";
    public String calendarName = "";
    public String accountName = "";
    public String statusLabel = "";
    /** One of the {@link StatusStage} constants; only Notion events with a status have one. */
    public int statusStage = StatusStage.NONE;
    public String notionUrl = "";
    public int color = 0xFF4285F4;
    /** Color of the calendar / Notion database this event belongs to; 0 = unknown. */
    public int calendarColor = 0;
    public boolean allDay;
    public long startEpochDay;
    public long endEpochDay;
    public long beginMillis;
    public long endMillis;
    public boolean hasExplicitEnd = true;
    public int calendarSortRank = Integer.MAX_VALUE;
    /** Travel time from the event's Notion column, in minutes; 0 when there is none. */
    int travelMinutes;
    /** Icon that a title rule puts in front of the title, or "". */
    String badge = "";
    /** {@link #color} comes from a title rule; the event itself has the color of its calendar. */
    boolean ruledColor;
    /** Only the first and the last hour concern the user; see {@link EndsOnly}. */
    boolean endsOnly;
    /** The time is not settled; see {@link Tentative}. */
    boolean tentative;
    /** Which of how many candidate times this is, from 1; 0 for an event that stands alone. */
    int holdIndex;
    int holdCount;
    /** The way to this event, or null; see {@link TravelTime#apply}. */
    TravelTime way;
    /** Linked page ids by relation column; null for Google events. */
    org.json.JSONObject links;
    /** From the amount column of a Notion page; NaN when there is none. */
    double amount = Double.NaN;

    /** The title with the icon of a title rule. Only for showing, never for saving. */
    String shownTitle() {
        return TitleRules.shown(badge, title);
    }

    /** The color of the event itself, without title rules. */
    int ownColor() {
        return ruledColor ? calendarColor : color;
    }

    public boolean isNotion() {
        return !TextUtils.isEmpty(notionPageId)
                || !TextUtils.isEmpty(notionUrl)
                || (sourceKey != null && sourceKey.startsWith("notion:"));
    }

    /** The address, place name or link to open for this event, or "". */
    String addressToOpen() {
        return (TextUtils.isEmpty(mapTarget) ? nonNull(location) : mapTarget).trim();
    }

    /** True when this event was given a color different from its calendar's. */
    public boolean hasOwnColor() {
        return calendarColor != 0 && (calendarColor | 0xFF000000) != (color | 0xFF000000);
    }

    public boolean isMultiDay() {
        return endEpochDay > startEpochDay;
    }

    /** A timed event shorter than a day that runs past midnight, such as a night shift. */
    public boolean crossesMidnight() {
        return !allDay && isMultiDay() && endMillis - beginMillis < 86_400_000L;
    }

    public boolean occursOn(long epochDay) {
        return epochDay >= startEpochDay && epochDay <= endEpochDay;
    }

    public String formatTimeRange(ZoneId zone) {
        if (allDay) {
            if (endEpochDay > startEpochDay) {
                LocalDate s = LocalDate.ofEpochDay(startEpochDay);
                LocalDate e = LocalDate.ofEpochDay(endEpochDay);
                return String.format(Locale.TAIWAN, "全天 · %d/%d – %d/%d",
                        s.getMonthValue(), s.getDayOfMonth(), e.getMonthValue(), e.getDayOfMonth());
            }
            return "全天";
        }
        String startHm = formatHm(beginMillis, zone);
        if (!hasExplicitEnd || endMillis <= beginMillis) {
            return startHm;
        }
        if (crossesMidnight()) return startHm + " – 隔天 " + formatHm(endMillis, zone);
        if (isMultiDay()) {
            return shortDate(startEpochDay) + " " + startHm + " – "
                    + shortDate(Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDate().toEpochDay())
                    + " " + formatHm(endMillis, zone);
        }
        return startHm + " – " + formatHm(endMillis, zone);
    }

    /** The time as lists show it. */
    private String listTime(ZoneId zone) {
        return EndsOnly.isSplit(this) && (!isMultiDay() || crossesMidnight())
                ? EndsOnly.timeText(this, zone) : formatTimeRange(zone);
    }

    private static String shortDate(long epochDay) {
        LocalDate d = LocalDate.ofEpochDay(epochDay);
        return d.getMonthValue() + "/" + d.getDayOfMonth();
    }

    /**
     * What the time means on one day of an event that covers several, such as "到 18:00 · 第 3 天，共 3 天".
     * Empty for an event of a single day.
     */
    String timeOnDay(long epochDay, ZoneId zone) {
        if (!isMultiDay()) return "";
        if (crossesMidnight()) {
            return epochDay <= startEpochDay ? listTime(zone)
                    : "到 " + formatHm(endMillis, zone) + "（前一天 " + formatHm(beginMillis, zone) + " 開始）";
        }
        String count = "第 " + (epochDay - startEpochDay + 1L) + " 天，共 " + (endEpochDay - startEpochDay + 1L) + " 天";
        if (allDay) return count;
        String part = epochDay <= startEpochDay ? formatHm(beginMillis, zone) + " 開始"
                : epochDay < endEpochDay ? "整天"
                : "到 " + (endMillis == LocalDate.ofEpochDay(endEpochDay + 1L).atStartOfDay(zone)
                .toInstant().toEpochMilli() ? "24:00" : formatHm(endMillis, zone));
        return part + " · " + count;
    }

    public String formatAgendaSubtitle(ZoneId zone) {
        return agendaSubtitle(allDay ? "" : listTime(zone));
    }

    /** The subtitle in the list of one particular day. */
    String formatAgendaSubtitle(ZoneId zone, long epochDay) {
        String time = timeOnDay(epochDay, zone);
        return time.isEmpty() ? formatAgendaSubtitle(zone) : agendaSubtitle(time);
    }

    /** Only the time, for the list of one particular day. */
    String agendaTime(ZoneId zone, long epochDay) {
        String time = timeOnDay(epochDay, zone);
        return !time.isEmpty() ? time : listTime(zone);
    }

    private String agendaSubtitle(String time) {
        StringBuilder sb = new StringBuilder(time);
        if (!TextUtils.isEmpty(location)) {
            if (sb.length() > 0) sb.append(" 於");
            sb.append(location.trim());
        }
        if (isNotion() && !TextUtils.isEmpty(statusLabel)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(statusLabel);
        }
        return sb.toString();
    }

    public static String formatHm(long millis, ZoneId zone) {
        LocalTime lt = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime();
        return String.format(Locale.US, "%02d:%02d", lt.getHour(), lt.getMinute());
    }

    public void writeToIntent(Intent intent) {
        intent.putExtra(EXTRA_HAS_EVENT, true)
                .putExtra(EXTRA_EVENT_ID, eventId)
                .putExtra(EXTRA_NOTION_PAGE_ID, notionPageId)
                .putExtra(EXTRA_SOURCE_KEY, sourceKey)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_LOCATION, location)
                .putExtra(EXTRA_MAP_TARGET, mapTarget)
                .putExtra(EXTRA_TRAVEL, travelMinutes)
                .putExtra(EXTRA_DESCRIPTION, description)
                .putExtra(EXTRA_CALENDAR_NAME, calendarName)
                .putExtra(EXTRA_ACCOUNT_NAME, accountName)
                .putExtra(EXTRA_STATUS_LABEL, statusLabel)
                .putExtra(EXTRA_STATUS_STAGE, statusStage)
                .putExtra(EXTRA_NOTION_URL, notionUrl)
                .putExtra(EXTRA_COLOR, color)
                .putExtra(EXTRA_BADGE, badge)
                .putExtra(EXTRA_RULED_COLOR, ruledColor)
                .putExtra(EXTRA_CALENDAR_COLOR, calendarColor)
                .putExtra(EXTRA_ALL_DAY, allDay)
                .putExtra(EXTRA_START_EPOCH_DAY, startEpochDay)
                .putExtra(EXTRA_END_EPOCH_DAY, endEpochDay)
                .putExtra(EXTRA_BEGIN_MILLIS, beginMillis)
                .putExtra(EXTRA_END_MILLIS, endMillis)
                .putExtra(EXTRA_HAS_EXPLICIT_END, hasExplicitEnd);
    }

    public static CalendarEvent fromIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_HAS_EVENT, false)) {
            return null;
        }
        CalendarEvent ev = new CalendarEvent();
        ev.eventId = intent.getLongExtra(EXTRA_EVENT_ID, -1L);
        ev.notionPageId = nonNull(intent.getStringExtra(EXTRA_NOTION_PAGE_ID));
        ev.sourceKey = nonNull(intent.getStringExtra(EXTRA_SOURCE_KEY));
        ev.title = nonNull(intent.getStringExtra(EXTRA_TITLE));
        ev.location = nonNull(intent.getStringExtra(EXTRA_LOCATION));
        ev.mapTarget = nonNull(intent.getStringExtra(EXTRA_MAP_TARGET));
        ev.travelMinutes = intent.getIntExtra(EXTRA_TRAVEL, 0);
        ev.description = nonNull(intent.getStringExtra(EXTRA_DESCRIPTION));
        ev.calendarName = nonNull(intent.getStringExtra(EXTRA_CALENDAR_NAME));
        ev.accountName = nonNull(intent.getStringExtra(EXTRA_ACCOUNT_NAME));
        ev.statusLabel = nonNull(intent.getStringExtra(EXTRA_STATUS_LABEL));
        ev.statusStage = intent.getIntExtra(EXTRA_STATUS_STAGE, StatusStage.NONE);
        ev.notionUrl = nonNull(intent.getStringExtra(EXTRA_NOTION_URL));
        ev.color = intent.getIntExtra(EXTRA_COLOR, 0xFF4285F4);
        ev.badge = nonNull(intent.getStringExtra(EXTRA_BADGE));
        ev.ruledColor = intent.getBooleanExtra(EXTRA_RULED_COLOR, false);
        ev.calendarColor = intent.getIntExtra(EXTRA_CALENDAR_COLOR, 0);
        ev.allDay = intent.getBooleanExtra(EXTRA_ALL_DAY, false);
        ev.startEpochDay = intent.getLongExtra(EXTRA_START_EPOCH_DAY, LocalDate.now().toEpochDay());
        ev.endEpochDay = intent.getLongExtra(EXTRA_END_EPOCH_DAY, ev.startEpochDay);
        ev.beginMillis = intent.getLongExtra(EXTRA_BEGIN_MILLIS, 0L);
        ev.endMillis = intent.getLongExtra(EXTRA_END_MILLIS, 0L);
        ev.hasExplicitEnd = intent.getBooleanExtra(EXTRA_HAS_EXPLICIT_END, true);
        return ev;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
