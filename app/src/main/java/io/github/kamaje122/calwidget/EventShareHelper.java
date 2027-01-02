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
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds shareable links / plain text for one event (including multi-time tentative events). Read-only. */
final class EventShareHelper {

    /** One candidate time of a tentative event, with its optional source link (Notion page or Google event). */
    static final class Candidate {
        final LocalDate startDate;
        final LocalDate endDate;
        final LocalTime startTime;
        final LocalTime endTime;
        final boolean showEnd;
        String originLink;

        Candidate(LocalDate startDate, LocalDate endDate, LocalTime startTime, LocalTime endTime,
                  boolean showEnd, String originLink) {
            this.startDate = startDate;
            this.endDate = endDate;
            this.startTime = startTime;
            this.endTime = endTime;
            this.showEnd = showEnd;
            this.originLink = clean(originLink);
        }

        static Candidate of(TentativeBox.Slot slot, boolean showEnd, String originLink) {
            return new Candidate(slot.start.toLocalDate(), slot.end.toLocalDate(),
                    slot.start.toLocalTime(), slot.end.toLocalTime(), showEnd, originLink);
        }

        Snapshot asSnapshot(Snapshot base) {
            Snapshot s = new Snapshot();
            s.title = base.title;
            s.location = base.location;
            s.description = base.description;
            s.allDay = base.allDay;
            s.tentative = base.tentative;
            s.showEnd = showEnd;
            s.startDate = startDate;
            s.endDate = endDate;
            s.startTime = startTime;
            s.endTime = endTime;
            return s;
        }

        boolean sameTime(Candidate other, boolean allDay) {
            if (!startDate.equals(other.startDate) || !endDate.equals(other.endDate)) return false;
            if (allDay) return true;
            if (!startTime.equals(other.startTime) || showEnd != other.showEnd) return false;
            return !showEnd || endTime.equals(other.endTime);
        }

        static List<Candidate> sortAndDedupe(List<Candidate> raw, boolean allDay) {
            List<Candidate> sorted = new ArrayList<>(raw);
            sorted.sort(Comparator
                    .comparing((Candidate c) -> c.startDate)
                    .thenComparing(c -> allDay ? LocalTime.MIN : c.startTime)
                    .thenComparing(c -> c.endDate)
                    .thenComparing(c -> allDay || !c.showEnd ? LocalTime.MIN : c.endTime));
            List<Candidate> out = new ArrayList<>();
            for (Candidate c : sorted) {
                Candidate dup = null;
                for (Candidate prev : out) {
                    if (prev.sameTime(c, allDay)) {
                        dup = prev;
                        break;
                    }
                }
                if (dup == null) {
                    out.add(c);
                } else if (dup.originLink.isEmpty() && !c.originLink.isEmpty()) {
                    dup.originLink = c.originLink;
                }
            }
            return out;
        }
    }

    /** What is currently shown in the editor, independent of the event's source. */
    static final class Snapshot {
        String title = "";
        String location = "";
        String description = "";
        boolean allDay;
        boolean tentative;
        /** False when the source has no end time, so none is invented in the shared text. */
        boolean showEnd = true;
        LocalDate startDate;
        LocalDate endDate;
        LocalTime startTime;
        LocalTime endTime;
        /** Chronologically sorted candidate times when {@link #tentative} is true. */
        List<Candidate> candidates = new ArrayList<>();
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

    static List<Candidate> effectiveCandidates(Snapshot s, String fallbackOriginLink) {
        if (!s.candidates.isEmpty()) return s.candidates;
        return Collections.singletonList(new Candidate(
                s.startDate, s.endDate, s.startTime, s.endTime, s.showEnd, fallbackOriginLink));
    }

    private static boolean needsYearInCompactList(List<Candidate> list, ZoneId zone) {
        int curYear = LocalDate.now(zone).getYear();
        for (Candidate c : list) {
            if (c.startDate.getYear() != curYear || c.endDate.getYear() != curYear) return true;
        }
        return false;
    }

    /** Compact preview lines of all tentative candidates for the share dialog header. */
    static String buildCandidatePreviewLines(Snapshot s, ZoneId zone) {
        List<Candidate> list = effectiveCandidates(s, "");
        boolean showYear = needsYearInCompactList(list, zone);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("\n");
            if (list.size() > 1) sb.append(i + 1).append(". ");
            else sb.append("・");
            sb.append(formatCandidateWhen(list.get(i), s.allDay, showYear));
        }
        return sb.toString();
    }

    /** Ready-to-send confirmation / poll message asking recipients which tentative time works. */
    static String buildConfirmRequestText(Snapshot s, ZoneId zone) {
        List<Candidate> list = effectiveCandidates(s, "");
        boolean showYear = needsYearInCompactList(list, zone);
        StringBuilder sb = new StringBuilder("【待確認時間】").append(baseTitle(s));
        if (list.size() > 1) {
            sb.append("\n目前有以下 ").append(list.size()).append(" 個暫定時間，再請協助確認哪個時段方便：");
            for (int i = 0; i < list.size(); i++) {
                sb.append("\n").append(i + 1).append(". ")
                        .append(formatCandidateWhen(list.get(i), s.allDay, showYear));
            }
        } else {
            sb.append("\n想請您協助確認以下暫定時間是否方便：");
            sb.append("\n・").append(formatCandidateWhen(list.get(0), s.allDay, showYear));
        }
        String loc = clean(s.location);
        if (!loc.isEmpty()) sb.append("\n地點：").append(loc);
        return sb.toString();
    }

    static String buildPlainText(Snapshot s) {
        return buildPlainText(s, true, true);
    }

    static String buildPlainText(Snapshot s, boolean withNote, boolean withPlace) {
        StringBuilder sb = new StringBuilder(displayTitle(s));
        if (s.tentative) {
            List<Candidate> list = effectiveCandidates(s, "");
            if (list.size() > 1) {
                sb.append("\n暫定時間（共 ").append(list.size()).append(" 個，待確認）：");
                for (int i = 0; i < list.size(); i++) {
                    sb.append("\n").append(i + 1).append(". ")
                            .append(formatCandidateWhen(list.get(i), s.allDay, true));
                }
            } else {
                sb.append("\n暫定時間（待確認）：")
                        .append(formatCandidateWhen(list.get(0), s.allDay, true));
            }
        } else {
            sb.append("\n時間：").append(formatWhen(s));
        }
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

    static String formatCandidateWhen(Candidate c, boolean allDay, boolean withStartYear) {
        boolean sameDay = !c.endDate.isAfter(c.startDate);
        String start = formatDate(c.startDate, withStartYear);
        String end = sameDay ? "" : formatDate(c.endDate, c.endDate.getYear() != c.startDate.getYear());
        if (allDay) {
            return start + (sameDay ? "" : " – " + end) + "全天";
        }
        start += formatTime(c.startTime);
        if (!c.showEnd) return start;
        return start + " – " + (sameDay ? "" : end) + formatTime(c.endTime);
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

    /** Single link for normal events; consolidated per-candidate links for tentative events. */
    static String buildAddToCalendarShareText(Snapshot s, ZoneId zone) {
        if (!s.tentative) return buildAddToCalendarLink(s, zone);
        List<Candidate> list = effectiveCandidates(s, "");
        if (list.size() == 1) {
            Candidate c = list.get(0);
            return "【待確認時間】" + displayTitle(s)
                    + "\n暫定時間：" + formatCandidateWhen(c, s.allDay, true)
                    + "\n一鍵加入 Google 日曆：\n" + buildAddToCalendarLink(c.asSnapshot(s), zone);
        }
        StringBuilder sb = new StringBuilder("【待確認時間】").append(displayTitle(s));
        sb.append("\n以下共有 ").append(list.size()).append(" 個暫定時間（待確認），可點選對應連結加入 Google 日曆：");
        String rawDesc = stripHtml(s.description);
        for (int i = 0; i < list.size(); i++) {
            Candidate c = list.get(i);
            Snapshot cs = c.asSnapshot(s);
            String tag = "暫定候選時間 " + Tentative.number(i + 1, list.size()) + "（待確認）";
            cs.description = rawDesc.isEmpty() ? tag : tag + "\n" + rawDesc;
            sb.append("\n\n").append(i + 1).append(". ")
                    .append(formatCandidateWhen(c, s.allDay, true))
                    .append("\n").append(buildAddToCalendarLink(cs, zone));
        }
        return sb.toString();
    }

    static boolean hasAnyOriginLink(Snapshot s, String fallbackOriginLink) {
        if (!TextUtils.isEmpty(fallbackOriginLink)) return true;
        for (Candidate c : s.candidates) {
            if (!c.originLink.isEmpty()) return true;
        }
        return false;
    }

    /** Single origin link for normal events; consolidated per-candidate origin links for tentative events. */
    static String buildOriginLinksShareText(Snapshot s, String fallbackOriginLink, boolean notion) {
        if (!s.tentative) return fallbackOriginLink;
        List<Candidate> list = effectiveCandidates(s, fallbackOriginLink);
        if (list.size() == 1) {
            String link = !list.get(0).originLink.isEmpty() ? list.get(0).originLink : fallbackOriginLink;
            return "【待確認時間】" + displayTitle(s)
                    + "\n暫定時間：" + formatCandidateWhen(list.get(0), s.allDay, true)
                    + "\n" + (notion ? "Notion 頁面連結：" : "Google 日曆活動連結：") + "\n" + link;
        }
        StringBuilder sb = new StringBuilder("【待確認時間】").append(displayTitle(s));
        sb.append("\n暫定時間與").append(notion ? " Notion 頁面" : " Google 活動")
                .append("連結（共 ").append(list.size()).append(" 個，待確認）：");
        for (int i = 0; i < list.size(); i++) {
            Candidate c = list.get(i);
            sb.append("\n\n").append(i + 1).append(". ")
                    .append(formatCandidateWhen(c, s.allDay, true))
                    .append("\n")
                    .append(!c.originLink.isEmpty() ? c.originLink : "（尚未儲存，儲存後即產生連結）");
        }
        return sb.toString();
    }

    static String originLink(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        if (ev == null) return "";
        if (ev.isNotion()) return notionPageLink(ev);
        CalendarDataRepository.SystemEventMeta m = meta != null ? meta
                : CalendarDataRepository.inspectSystemEvent(context, ev.eventId);
        return googleEventLink(context, ev, m);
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

    static String baseTitle(Snapshot s) {
        String t = Tentative.strip(clean(s.title));
        return t.isEmpty() ? "（無標題）" : t;
    }

    static String displayTitle(Snapshot s) {
        if (s.tentative) return Tentative.add(baseTitle(s));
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
