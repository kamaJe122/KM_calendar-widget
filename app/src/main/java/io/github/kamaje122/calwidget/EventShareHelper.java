package io.github.kamaje122.calwidget;

import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.text.Html;
import android.text.TextUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds shareable links / plain text for one event. Read-only: never writes to any calendar source. */
final class EventShareHelper {

    /** What is currently shown in the editor, independent of the event's source. */
    static final class Snapshot {
        String title = "";
        String location = "";
        String description = "";
        boolean allDay;
        /** False when the source has no end time, so none is invented in the shared text. */
        boolean showEnd = true;
        LocalDate startDate;
        LocalDate endDate;
        LocalTime startTime;
        LocalTime endTime;
    }

    private static final String[] DOW = {"一", "二", "三", "四", "五", "六", "日"};
    private static final DateTimeFormatter UTC_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US);
    private static final int MAX_LINK_DETAILS = 800;

    private EventShareHelper() {
    }

    private static final Pattern ANCHOR = Pattern.compile(
            "<a\\s[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    static String buildPlainText(Snapshot s) {
        return buildPlainText(s, true, true);
    }

    static String buildPlainText(Snapshot s, boolean withNote, boolean withPlace) {
        StringBuilder sb = new StringBuilder(displayTitle(s));
        sb.append("\n時間：").append(formatWhen(s));
        String loc = clean(s.location);
        if (withPlace && !loc.isEmpty()) sb.append("\n地點：").append(loc);
        String desc = withNote ? stripHtml(s.description) : "";
        if (!desc.isEmpty()) {
            sb.append("\n說明：").append(desc.indexOf('\n') >= 0 ? "\n" : "").append(desc);
        }
        return sb.toString();
    }

    static String formatWhen(Snapshot s) {
        boolean sameDay = !s.endDate.isAfter(s.startDate);
        String start = formatDate(s.startDate, true);
        String end = sameDay ? "" : formatDate(s.endDate, s.endDate.getYear() != s.startDate.getYear());
        if (s.allDay) {
            return start + (sameDay ? "" : " – " + end) + "全天";
        }
        start += formatTime(s.startTime);
        if (!s.showEnd) return start;
        return start + " – " + (sameDay ? "" : end) + formatTime(s.endTime);
    }

    /** Google Calendar "add this event" link: anyone can open it, no access to the source is needed. */
    static String buildAddToCalendarLink(Snapshot s, ZoneId zone) {
        String dates;
        if (s.allDay) {
            LocalDate endExclusive = (s.endDate.isBefore(s.startDate) ? s.startDate : s.endDate).plusDays(1);
            dates = s.startDate.format(DateTimeFormatter.BASIC_ISO_DATE)
                    + "/" + endExclusive.format(DateTimeFormatter.BASIC_ISO_DATE);
        } else {
            dates = utcStamp(s.startDate.atTime(s.startTime), zone)
                    + "/" + utcStamp(s.endDate.atTime(s.endTime), zone);
        }
        StringBuilder sb = new StringBuilder("https://calendar.google.com/calendar/render?action=TEMPLATE")
                .append("&text=").append(Uri.encode(displayTitle(s)))
                .append("&dates=").append(dates);
        String loc = clean(s.location);
        if (!loc.isEmpty()) sb.append("&location=").append(Uri.encode(loc));
        String desc = stripHtml(s.description);
        if (!desc.isEmpty()) {
            if (desc.length() > MAX_LINK_DETAILS) {
                int cut = Character.isHighSurrogate(desc.charAt(MAX_LINK_DETAILS - 1))
                        ? MAX_LINK_DETAILS - 1 : MAX_LINK_DETAILS;
                desc = desc.substring(0, cut) + "…";
            }
            sb.append("&details=").append(Uri.encode(desc));
        }
        return sb.toString();
    }

    static String notionPageLink(CalendarEvent ev) {
        if (!TextUtils.isEmpty(ev.notionUrl)) return ev.notionUrl;
        return TextUtils.isEmpty(ev.notionPageId)
                ? "" : "https://www.notion.so/" + ev.notionPageId.replace("-", "");
    }

    /** Link to the original Google event, or "" when it has no cloud id yet / is not a Google event. */
    static String googleEventLink(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        if (meta == null || !"com.google".equals(meta.accountType) || TextUtils.isEmpty(meta.syncId)) return "";
        String owner = "";
        try (Cursor c = context.getContentResolver().query(
                ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, meta.calendarId),
                new String[]{CalendarContract.Calendars.OWNER_ACCOUNT}, null, null, null)) {
            if (c != null && c.moveToFirst()) owner = clean(c.getString(0));
        } catch (RuntimeException ignored) {
        }
        if (!owner.contains("@")) return "";
        String eventId = meta.syncId;
        boolean seriesMaster = !TextUtils.isEmpty(meta.rrule) || !TextUtils.isEmpty(meta.rdate);
        if (seriesMaster) {
            eventId += "_" + (ev.allDay
                    ? LocalDate.ofEpochDay(ev.startEpochDay).format(DateTimeFormatter.BASIC_ISO_DATE)
                    : Instant.ofEpochMilli(ev.beginMillis).atOffset(ZoneOffset.UTC).format(UTC_STAMP));
        }
        return buildGoogleEventLink(eventId, owner);
    }

    static String buildGoogleEventLink(String cloudEventId, String cloudCalendarId) {
        // Same shortened suffixes Google uses in its own htmlLink values.
        String cal = cloudCalendarId
                .replaceFirst("@group\\.v\\.calendar\\.google\\.com$", "@v")
                .replaceFirst("@group\\.calendar\\.google\\.com$", "@g")
                .replaceFirst("@import\\.calendar\\.google\\.com$", "@i")
                .replaceFirst("@gmail\\.com$", "@m");
        return "https://www.google.com/calendar/event?eid=" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString((cloudEventId + " " + cal).getBytes(StandardCharsets.UTF_8));
    }

    static Intent buildShareIntent(String title, String text) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
                .putExtra(Intent.EXTRA_SUBJECT, title)
                .putExtra(Intent.EXTRA_TITLE, title);
        return Intent.createChooser(send, "分享行程");
    }

    static String displayTitle(Snapshot s) {
        String t = clean(s.title);
        return t.isEmpty() ? "（無標題）" : t;
    }

    private static String utcStamp(LocalDateTime local, ZoneId zone) {
        return local.atZone(zone).withZoneSameInstant(ZoneOffset.UTC).format(UTC_STAMP);
    }

    private static String formatDate(LocalDate d, boolean withYear) {
        return (withYear ? d.getYear() + "年" : "") + d.getMonthValue() + "月" + d.getDayOfMonth() + "日（週"
                + DOW[d.getDayOfWeek().getValue() - 1] + "）";
    }

    private static String formatTime(LocalTime t) {
        return String.format(Locale.US, "%02d:%02d", t.getHour(), t.getMinute());
    }

    /** Plain text for storing elsewhere: like {@link #stripHtml}, but keeps the address behind each link. */
    static String toPlainText(String raw) {
        if (raw == null) return "";
        Matcher m = ANCHOR.matcher(raw);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String url = m.group(1);
            String label = m.group(2);
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    label.trim().isEmpty() || label.contains(url) ? url : label + " " + url));
        }
        return stripHtml(m.appendTail(sb).toString());
    }

    /** Google stores rich descriptions as HTML; shared text should not contain raw tags. */
    private static String stripHtml(String raw) {
        String s = clean(raw);
        if (!s.matches("(?is).*(</?(a|b|i|u|p|br|ul|ol|li|div|span|strong|em|h[1-6])(\\s[^>]*)?/?>).*")) return s;
        return Html.fromHtml(s.replace("\n", "<br>"), Html.FROM_HTML_MODE_COMPACT).toString().trim();
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }
}
