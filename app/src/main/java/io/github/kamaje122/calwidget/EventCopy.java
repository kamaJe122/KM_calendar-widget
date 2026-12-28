package io.github.kamaje122.calwidget;

import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.RemoteException;
import android.provider.CalendarContract.Attendees;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Reminders;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The event that a new one is a copy of. The editor only shows the usual fields; everything else the event has
 * is taken from here when the copy is saved, so that nothing is lost on the way.
 */
final class EventCopy {

    private static final String PREFS = "km_event_copies";
    private static final long KEEP_MS = 3L * 86_400_000L;

    /** The page of a Notion event, otherwise "". */
    String pageId = "";
    /** Where the phone keeps the photos and files of the event. */
    String filesKey = "";
    int files;
    /** What could not be copied, in words for the user; filled in while the copy is created. */
    final Set<String> left = Collections.synchronizedSet(new LinkedHashSet<>());

    // ---- Google and other calendars of the phone
    /** Null for a Notion event. */
    CalendarDataRepository.SystemEventMeta meta;
    /** The description with its formatting, and how the editor showed it. */
    private String description = "";
    private String shownDescription = "";
    String meetingLink = "";
    /** Columns that the editor has no field for. */
    private final ContentValues row = new ContentValues();
    private final List<int[]> reminders = new ArrayList<>(); // minutes, method
    final List<ContentValues> guests = new ArrayList<>();
    /** The guests are only invited when the user says so. */
    boolean invite;
    /** How the event repeats, from the copied day on; null when it does not. */
    Repeat repeat;
    private String exdate = "";
    private long begin;

    static EventCopy ofNotion(Context context, String pageId) {
        EventCopy c = new EventCopy();
        c.pageId = pageId == null ? "" : pageId;
        c.keepFiles(context, EventAlarmManager.notionKey(c.pageId));
        return c;
    }

    /** @param shownDescription the description as the editor shows it before anything is typed */
    static EventCopy ofSystem(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta,
                              String shownDescription) {
        EventCopy c = new EventCopy();
        c.description = ev.description;
        c.shownDescription = shownDescription.trim();
        c.begin = ev.allDay ? ev.startEpochDay * 86_400_000L : ev.beginMillis;
        c.keepFiles(context, Attachments.keyOf(ev, meta));
        c.meta = meta;
        if (meta == null) return c;
        c.meetingLink = MeetingLinks.remembered(context, meta.eventId);
        ContentResolver cr = context.getContentResolver();
        try {
            c.readRow(cr);
            c.readReminders(cr);
            c.readGuests(cr);
            if (meta.hasRecurrenceRule() && !meta.isException()) c.readRepeat(context, ev);
        } catch (RuntimeException e) {
            c.left.add("一部分設定（手機的日曆沒有回應）");
        }
        return c;
    }

    private void keepFiles(Context context, String key) {
        filesKey = key;
        files = Attachments.load(context, key).size();
    }

    // ===================== Reading =====================

    private void readRow(ContentResolver cr) {
        String[] numbers = {Events.AVAILABILITY, Events.ACCESS_LEVEL, Events.STATUS, Events.GUESTS_CAN_MODIFY,
                Events.GUESTS_CAN_INVITE_OTHERS, Events.GUESTS_CAN_SEE_GUESTS};
        try (Cursor c = cr.query(ContentUris.withAppendedId(Events.CONTENT_URI, meta.eventId), numbers,
                null, null, null)) {
            if (c == null || !c.moveToFirst()) return;
            for (int i = 0; i < numbers.length; i++) {
                if (!c.isNull(i)) row.put(numbers[i], c.getInt(i));
            }
        }
        Integer status = row.getAsInteger(Events.STATUS);
        if (status != null && status == Events.STATUS_CANCELED) row.remove(Events.STATUS);
    }

    private void readReminders(ContentResolver cr) {
        try (Cursor c = cr.query(Reminders.CONTENT_URI, new String[]{Reminders.MINUTES, Reminders.METHOD},
                Reminders.EVENT_ID + " = ?", new String[]{String.valueOf(meta.eventId)}, null)) {
            while (c != null && c.moveToNext()) {
                int minutes = c.getInt(0);
                reminders.add(new int[]{minutes < 0 ? 10 : minutes, // as the editor shows it
                        c.isNull(1) ? Reminders.METHOD_ALERT : c.getInt(1)});
            }
        }
    }

    private void readGuests(ContentResolver cr) {
        String owner = owner(cr, meta.calendarId);
        try (Cursor c = cr.query(Attendees.CONTENT_URI, new String[]{Attendees.ATTENDEE_EMAIL,
                        Attendees.ATTENDEE_NAME, Attendees.ATTENDEE_TYPE},
                Attendees.EVENT_ID + " = ?", new String[]{String.valueOf(meta.eventId)}, null)) {
            while (c != null && c.moveToNext()) {
                String email = c.getString(0);
                if (TextUtils.isEmpty(email) || email.equalsIgnoreCase(owner)
                        || email.equalsIgnoreCase(meta.accountName)) continue;
                ContentValues guest = new ContentValues();
                guest.put(Attendees.ATTENDEE_EMAIL, email);
                if (!TextUtils.isEmpty(c.getString(1))) guest.put(Attendees.ATTENDEE_NAME, c.getString(1));
                guest.put(Attendees.ATTENDEE_TYPE, c.isNull(2) ? Attendees.TYPE_REQUIRED : c.getInt(2));
                guest.put(Attendees.ATTENDEE_RELATIONSHIP, Attendees.RELATIONSHIP_ATTENDEE);
                guest.put(Attendees.ATTENDEE_STATUS, Attendees.ATTENDEE_STATUS_INVITED);
                guests.add(guest);
            }
        }
    }

    private static String owner(ContentResolver cr, long calendarId) {
        try (Cursor c = cr.query(ContentUris.withAppendedId(Calendars.CONTENT_URI, calendarId),
                new String[]{Calendars.OWNER_ACCOUNT}, null, null, null)) {
            return c != null && c.moveToFirst() && c.getString(0) != null ? c.getString(0) : "";
        }
    }

    private void readRepeat(Context context, CalendarEvent ev) {
        ZoneId zone = ev.allDay ? ZoneOffset.UTC : ZoneId.systemDefault();
        LocalDate first = Instant.ofEpochMilli(meta.dtStart).atZone(zone).toLocalDate();
        LocalDate day = LocalDate.ofEpochDay(ev.startEpochDay);
        Repeat whole = Repeat.parse(meta.rrule, first, ev.allDay, zone);
        if (whole == null) return;
        int before = whole.count == 0 ? 0 : whole.exact ? whole.countBefore(day)
                : CalendarDataRepository.countInstancesBefore(context, meta.eventId, meta.dtStart, begin);
        String rule = whole.withoutFirst(before);
        repeat = rule.isEmpty() ? null : Repeat.parse(rule, day, ev.allDay, zone);
        if (repeat == null) return;
        // Days that were taken out of the series stay out.
        StringBuilder out = new StringBuilder(meta.exdate);
        for (long id : CalendarDataRepository.detachedExceptionIds(context.getContentResolver(), meta, " >= ?", begin)) {
            CalendarDataRepository.SystemEventMeta other = CalendarDataRepository.inspectSystemEvent(context, id);
            if (other == null || !isCanceled(context.getContentResolver(), id)) continue;
            out.append(out.length() == 0 ? "" : ",").append(CalendarDataRepository.exdateStamp(
                    other.originalInstanceTime, other.originalAllDay));
        }
        exdate = out.toString();
    }

    private static boolean isCanceled(ContentResolver cr, long id) {
        try (Cursor c = cr.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), new String[]{Events.STATUS},
                null, null, null)) {
            return c != null && c.moveToFirst() && !c.isNull(0) && c.getInt(0) == Events.STATUS_CANCELED;
        }
    }

    // ===================== For the editor =====================

    /** Untouched text goes into the copy as it came, formatting included. */
    String descriptionFor(String typed) {
        return meta != null && typed.equals(shownDescription) ? description : typed;
    }

    /** What is copied along and has no field in the editor, one per line; "" when there is nothing. */
    String describe() {
        List<String> out = new ArrayList<>();
        if (!guests.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (ContentValues g : guests.subList(0, Math.min(4, guests.size()))) {
                String name = g.getAsString(Attendees.ATTENDEE_NAME);
                names.add(TextUtils.isEmpty(name) ? g.getAsString(Attendees.ATTENDEE_EMAIL) : name);
            }
            out.add("來賓 " + guests.size() + " 人：" + String.join("、", names) + (guests.size() > 4 ? "…" : "")
                    + "（儲存時會先問你要不要邀請）");
        }
        if (!meetingLink.isEmpty()) out.add("會議連結：" + MeetingLinks.serviceOf(meetingLink));
        if (files > 0) out.add("照片與檔案 " + files + " 個");
        return String.join("\n", out);
    }

    /** Whether the event shows as busy and who may see it, as the calendar has it. */
    static String busyAndAccess(CalendarDataRepository.SystemEventMeta meta) {
        int busy = meta == null ? -1 : meta.availability;
        int access = meta == null ? -1 : meta.accessLevel;
        return (busy == Events.AVAILABILITY_FREE ? "有空" : busy == Events.AVAILABILITY_TENTATIVE ? "暫定" : "忙碌")
                + " · " + (access == Events.ACCESS_PRIVATE ? "私人" : access == Events.ACCESS_PUBLIC ? "公開"
                : access == Events.ACCESS_CONFIDENTIAL ? "機密" : "預設瀏覽權限");
    }

    // ===================== Writing =====================

    /** Writes the event together with its reminders and guests, so that no sync can take it half finished. */
    Uri insert(Context context, ContentValues cv, List<Integer> wanted)
            throws RemoteException, OperationApplicationException {
        ContentValues all = new ContentValues(row);
        all.putAll(cv);
        boolean timed = !Integer.valueOf(1).equals(cv.getAsInteger(Events.ALL_DAY));
        if (meta != null && timed && !meta.allDay && !TextUtils.isEmpty(meta.timezone)) {
            all.put(Events.EVENT_TIMEZONE, meta.timezone);
        }
        String rule = cv.getAsString(Events.RRULE);
        if (!TextUtils.isEmpty(rule) && repeat != null && rule.equals(repeat.raw) && !exdate.isEmpty()
                && cv.getAsLong(Events.DTSTART) == begin) {
            all.put(Events.EXDATE, exdate);
        }
        boolean withGuests = invite && !guests.isEmpty();
        if (withGuests) all.put(Events.HAS_ATTENDEE_DATA, 1);

        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        ops.add(ContentProviderOperation.newInsert(Events.CONTENT_URI).withValues(all).build());
        for (int[] r : remindersFor(wanted)) {
            ops.add(ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValueBackReference(Reminders.EVENT_ID, 0)
                    .withValue(Reminders.MINUTES, r[0]).withValue(Reminders.METHOD, r[1]).build());
        }
        ContentResolver cr = context.getContentResolver();
        for (ContentValues g : withGuests ? withOrganizer(cr, cv.getAsLong(Events.CALENDAR_ID)) : guests.subList(0, 0)) {
            ops.add(ContentProviderOperation.newInsert(Attendees.CONTENT_URI).withValues(g)
                    .withValueBackReference(Attendees.EVENT_ID, 0).build());
        }
        ContentProviderResult[] done = cr.applyBatch(android.provider.CalendarContract.AUTHORITY, ops);
        return done.length == 0 ? null : done[0].uri;
    }

    /** The reminders chosen in the editor; one that was already there keeps its kind, such as an e-mail. */
    private List<int[]> remindersFor(List<Integer> wanted) {
        List<int[]> out = new ArrayList<>();
        for (int minutes : new LinkedHashSet<>(wanted)) {
            int before = out.size();
            for (int[] r : reminders) {
                if (r[0] == minutes) out.add(r);
            }
            if (out.size() == before && minutes >= 0) out.add(new int[]{minutes, Reminders.METHOD_ALERT});
        }
        return out;
    }

    private List<ContentValues> withOrganizer(ContentResolver cr, long calendarId) {
        List<ContentValues> out = new ArrayList<>();
        String owner = owner(cr, calendarId);
        if (owner.contains("@") && !owner.endsWith("calendar.google.com")) {
            ContentValues me = new ContentValues();
            me.put(Attendees.ATTENDEE_EMAIL, owner);
            me.put(Attendees.ATTENDEE_TYPE, Attendees.TYPE_REQUIRED);
            me.put(Attendees.ATTENDEE_RELATIONSHIP, Attendees.RELATIONSHIP_ORGANIZER);
            me.put(Attendees.ATTENDEE_STATUS, Attendees.ATTENDEE_STATUS_ACCEPTED);
            out.add(me);
        }
        for (ContentValues g : guests) {
            if (!owner.equalsIgnoreCase(g.getAsString(Attendees.ATTENDEE_EMAIL))) out.add(g);
        }
        return out;
    }

    /** What the phone keeps outside its calendar storage. Not for the main thread. */
    void finishRow(Context context, long newId, EventWriter.Draft d) {
        if (meta != null && !TextUtils.isEmpty(meta.syncId)) remember(context, newId);
        if (!meetingLink.isEmpty()) MeetingLinks.remember(context, newId, meetingLink);
        copyFiles(context, EventAlarmManager.systemKey(newId)
                + (d.rrule.isEmpty() ? "" : "@" + d.start.toLocalDate().toEpochDay()), false);
    }

    /** @param inNotion the copied page has the files that the original page has */
    void copyFiles(Context context, String to, boolean inNotion) {
        int missing = Attachments.copy(context, filesKey, to, inNotion && !pageId.isEmpty());
        if (missing > 0) left.add("手機裡的 " + missing + " 個檔案（空間不夠或讀不到）");
    }

    // ===================== For the direct connection to Google =====================

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The video call and the files from Google Drive only exist in Google's cloud; they are added on upload. */
    private void remember(Context context, long newId) {
        SharedPreferences sp = sp(context);
        SharedPreferences.Editor e = sp.edit();
        for (String key : sp.getAll().keySet()) {
            JSONObject old = waiting(context, Long.parseLong(key));
            if (old == null || System.currentTimeMillis() - old.optLong("at") > KEEP_MS) e.remove(key);
        }
        try {
            e.putString(String.valueOf(newId), new JSONObject().put("at", System.currentTimeMillis())
                    .put("calendar", meta.calendarId).put("event", meta.syncId).put("invite", invite).toString());
        } catch (JSONException ignored) {
        }
        e.commit(); // the upload may begin right after this
    }

    /** What a new row that is not in Google yet is a copy of, or null. */
    static JSONObject waiting(Context context, long rowId) {
        try {
            String s = sp(context).getString(String.valueOf(rowId), null);
            return s == null ? null : new JSONObject(s);
        } catch (JSONException e) {
            return null;
        }
    }

    static void uploaded(Context context, long rowId) {
        sp(context).edit().remove(String.valueOf(rowId)).apply();
    }
}
