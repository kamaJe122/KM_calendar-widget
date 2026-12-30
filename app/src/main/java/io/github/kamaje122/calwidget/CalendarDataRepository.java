package io.github.kamaje122.calwidget;

import android.Manifest;
import android.accounts.Account;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.text.TextUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.JulianFields;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Unified repository querying & mutating Android CalendarContract (Google Calendars, local calendars)
 * and NotionManager cached databases across arbitrary date ranges.
 */
public final class CalendarDataRepository {

    private static final long JULIAN_EPOCH_1970 =
            LocalDate.ofEpochDay(0).getLong(JulianFields.JULIAN_DAY);

    public static final class SystemCalendarItem {
        public final long id;
        public final String displayName;
        public final String accountName;
        public final String accountType;
        public final int color;
        public final boolean synced;
        public final boolean writable;

        SystemCalendarItem(long id, String displayName, String accountName, String accountType,
                           int color, boolean synced, boolean writable) {
            this.id = id;
            this.displayName = displayName;
            this.accountName = accountName;
            this.accountType = accountType;
            this.color = color;
            this.synced = synced;
            this.writable = writable;
        }
    }

    /** Google Calendar style recurring edit scopes. */
    public static final int EDIT_SCOPE_SINGLE = 0;             // 只修改這一次活動
    public static final int EDIT_SCOPE_THIS_AND_FOLLOWING = 1; // 這個和後續活動
    public static final int EDIT_SCOPE_ALL = 2;                // 所有活動

    /** A selectable per-event color swatch (from CalendarContract.Colors or built-in Google-matched palette). */
    public static final class EventColorOption {
        /** Non-empty for synced provider color table entries (e.g. Google "1".."11"); "" for local/Notion ARGB. */
        public final String colorKey;
        public final int color;
        public final String name;

        public EventColorOption(String colorKey, int color, String name) {
            this.colorKey = colorKey == null ? "" : colorKey;
            this.color = AppTheme.normalizePillColor(color);
            this.name = name == null ? "" : name;
        }
    }

    /** Chosen per-event color state when saving an event (either follow calendar default or custom color). */
    public static final class EventColorSelection {
        public final boolean isCustom;
        public final String colorKey;
        public final int color;

        private EventColorSelection(boolean isCustom, String colorKey, int color) {
            this.isCustom = isCustom;
            this.colorKey = colorKey == null ? "" : colorKey;
            this.color = color | 0xFF000000;
        }

        public static EventColorSelection calendarDefault() {
            return new EventColorSelection(false, "", 0);
        }

        public static EventColorSelection custom(String colorKey, int color) {
            return new EventColorSelection(true, colorKey, color);
        }
    }

    // Standard Google Calendar 11 Event Colors in visual spectrum order
    private static final String[] GOOGLE_SPECTRUM_KEYS = {
            "11", "4", "6", "5", "2", "10", "7", "9", "1", "3", "8"
    };
    private static final int[] DEFAULT_EVENT_COLORS = {
            0xFFD50000, // 11 番茄紅 Tomato
            0xFFE67C73, // 4  紅鶴粉 Flamingo
            0xFFF4511E, // 6  柑橘橙 Tangerine
            0xFFF6BF26, // 5  香蕉黃 Banana
            0xFF33B679, // 2  鼠尾草綠 Sage
            0xFF0B8043, // 10 羅勒綠 Basil
            0xFF039BE5, // 7  孔雀藍 Peacock
            0xFF3F51B5, // 9  藍莓藍 Blueberry
            0xFF7986CB, // 1  薰衣草紫 Lavender
            0xFF8E24AA, // 3  葡萄紫 Grape
            0xFF616161  // 8  石墨灰 Graphite
    };
    private static final String[] DEFAULT_EVENT_COLOR_NAMES = {
            "番茄紅", "紅鶴粉", "柑橘橙", "香蕉黃", "鼠尾草綠", "羅勒綠",
            "孔雀藍", "藍莓藍", "薰衣草紫", "葡萄紫", "石墨灰"
    };

    public static final class SystemEventMeta {
        public final long eventId;
        public final long calendarId;
        public final String accountName;
        public final String accountType;
        public final boolean writable;
        /** True when the row is a recurring series OR a detached exception of one. */
        public final boolean recurring;

        public String syncId = "";
        public String rrule = "";
        public String rdate = "";
        public String exdate = "";
        public String duration = "";
        public long originalId = -1L;
        public String originalSyncId = "";
        public long originalInstanceTime = 0L;
        public boolean originalAllDay;
        public long dtStart;
        public long dtEnd;
        public boolean allDay;
        public String timezone = "";
        public int availability = -1;
        public int accessLevel = -1;
        public String calendarName = "";
        public int calendarColor = 0xFF4285F4;
        public boolean hasCustomColor = false;
        public String eventColorKey = "";
        public int eventColor = 0;

        SystemEventMeta(long eventId, long calendarId, String accountName, String accountType,
                        boolean writable, boolean recurring) {
            this.eventId = eventId;
            this.calendarId = calendarId;
            this.accountName = accountName;
            this.accountType = accountType;
            this.writable = writable;
            this.recurring = recurring;
        }

        public boolean hasRecurrenceRule() {
            return !TextUtils.isEmpty(rrule);
        }

        public boolean isException() {
            return originalId > 0L || !TextUtils.isEmpty(originalSyncId);
        }

        /** Human readable recurrence summary such as 「每週」. */
        public String recurrenceLabel() {
            ZoneId zone = allDay ? java.time.ZoneOffset.UTC : ZoneId.systemDefault();
            return Repeat.describe(rrule, Instant.ofEpochMilli(dtStart).atZone(zone).toLocalDate(), zone);
        }
    }

    private static volatile boolean sRecurringInstancesHealed = false;

    private CalendarDataRepository() {
    }

    public static boolean hasReadPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasWritePermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Loads valid per-event colors for the given calendar account from `CalendarContract.Colors`
     * (`TYPE_EVENT`, e.g. Google's 11 synced event colors), or falls back to the 11 built-in
     * Google-Calendar-matched colors (with `colorKey = ""`) for local calendars / Notion databases.
     */
    public static List<EventColorOption> loadEventColorOptions(
            Context context, String accountName, String accountType) {
        if (!TextUtils.isEmpty(accountName) && !TextUtils.isEmpty(accountType)
                && !CalendarContract.ACCOUNT_TYPE_LOCAL.equals(accountType)
                && hasReadPermission(context)) {
            Map<String, Integer> byKey = new java.util.LinkedHashMap<>();
            String[] proj = {
                    CalendarContract.Colors.COLOR_KEY,
                    CalendarContract.Colors.COLOR
            };
            String sel = CalendarContract.Colors.ACCOUNT_NAME + " = ? AND "
                    + CalendarContract.Colors.ACCOUNT_TYPE + " = ? AND "
                    + CalendarContract.Colors.COLOR_TYPE + " = ?";
            String[] args = {
                    accountName,
                    accountType,
                    String.valueOf(CalendarContract.Colors.TYPE_EVENT)
            };
            try (Cursor c = context.getContentResolver().query(
                    CalendarContract.Colors.CONTENT_URI, proj, sel, args, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String key = c.getString(0);
                        if (!TextUtils.isEmpty(key) && !c.isNull(1)) {
                            byKey.put(key.trim(), c.getInt(1));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }

            if (!byKey.isEmpty()) {
                List<EventColorOption> ordered = new ArrayList<>();
                Set<String> added = new HashSet<>();
                for (int i = 0; i < GOOGLE_SPECTRUM_KEYS.length; i++) {
                    String gk = GOOGLE_SPECTRUM_KEYS[i];
                    Integer col = byKey.get(gk);
                    if (col != null) {
                        ordered.add(new EventColorOption(gk, col, DEFAULT_EVENT_COLOR_NAMES[i]));
                        added.add(gk);
                    }
                }
                for (Map.Entry<String, Integer> e : byKey.entrySet()) {
                    if (added.add(e.getKey())) {
                        ordered.add(new EventColorOption(
                                e.getKey(), e.getValue(), nearestColorName(e.getValue())));
                    }
                }
                for (EventColorOption o : frostedChoices()) {
                    String key = FrostedColor.googleKey(o.color);
                    ordered.add(new EventColorOption(byKey.containsKey(key) ? key : "", o.color, o.name));
                }
                return ordered;
            }
        }

        List<EventColorOption> fallback = plainEventColors();
        fallback.addAll(frostedChoices());
        return fallback;
    }

    /** The colors for templates and title rules. */
    static List<EventColorOption> plainEventColors() {
        List<EventColorOption> out = new ArrayList<>(DEFAULT_EVENT_COLORS.length);
        for (int i = 0; i < DEFAULT_EVENT_COLORS.length; i++) {
            out.add(new EventColorOption("", DEFAULT_EVENT_COLORS[i], DEFAULT_EVENT_COLOR_NAMES[i]));
        }
        return out;
    }

    /** Gold, colors that go well with it, white and black. */
    static List<EventColorOption> frostedChoices() {
        List<EventColorOption> out = new ArrayList<>();
        for (int c : FrostedColor.ALL) out.add(new EventColorOption("", c, FrostedColor.name(c)));
        return out;
    }

    /** The option that a chosen color belongs to, or null. A frosted color shares its key with a color of Google. */
    static EventColorOption findColor(List<EventColorOption> options, String key, int color, String name) {
        if (FrostedColor.is(color)) {
            for (EventColorOption o : options) if (o.color == (color | 0xFF000000)) return o;
        }
        if (!TextUtils.isEmpty(key)) {
            for (EventColorOption o : options) if (key.equals(o.colorKey)) return o;
        }
        String wanted = TextUtils.isEmpty(name) ? nearestColorName(color) : name;
        for (EventColorOption o : options) {
            if (o.color == (color | 0xFF000000) || wanted.equals(o.name)) return o;
        }
        return null;
    }

    static String colorName(int argb) {
        String frosted = FrostedColor.name(argb);
        return frosted != null ? frosted : nearestColorName(argb);
    }

    /** What Google calls one of its event colors. */
    static String googleColorName(String key) {
        return DEFAULT_EVENT_COLOR_NAMES[Math.max(0, Arrays.asList(GOOGLE_SPECTRUM_KEYS).indexOf(key))];
    }

    /** The other built-in swatches: the event palette, then the Notion colors it does not contain. */
    public static List<EventColorOption> calendarColorChoices() {
        List<EventColorOption> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < DEFAULT_EVENT_COLORS.length; i++) {
            if (seen.add(DEFAULT_EVENT_COLORS[i])) {
                out.add(new EventColorOption("", DEFAULT_EVENT_COLORS[i], DEFAULT_EVENT_COLOR_NAMES[i]));
            }
        }
        for (int i = 0; i < NotionManager.NOTION_PALETTE.length; i++) {
            if (seen.add(NotionManager.NOTION_PALETTE[i])) {
                out.add(new EventColorOption("", NotionManager.NOTION_PALETTE[i],
                        NotionManager.NOTION_PALETTE_NAMES[i]));
            }
        }
        return out;
    }

    public static String nearestColorName(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        int bestIdx = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < DEFAULT_EVENT_COLORS.length; i++) {
            int cr = (DEFAULT_EVENT_COLORS[i] >> 16) & 0xFF;
            int cg = (DEFAULT_EVENT_COLORS[i] >> 8) & 0xFF;
            int cb = DEFAULT_EVENT_COLORS[i] & 0xFF;
            int dist = (r - cr) * (r - cr) + (g - cg) * (g - cg) + (b - cb) * (b - cb);
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
            }
        }
        return DEFAULT_EVENT_COLOR_NAMES[bestIdx];
    }

    public static List<SystemCalendarItem> loadSystemCalendars(Context context) {
        if (!hasReadPermission(context)) return Collections.emptyList();
        List<SystemCalendarItem> out = new ArrayList<>();
        String[] proj = new String[]{
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.VISIBLE,
                CalendarContract.Calendars.SYNC_EVENTS,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        };
        String sort = CalendarContract.Calendars.ACCOUNT_NAME + " COLLATE NOCASE ASC, "
                + CalendarContract.Calendars.IS_PRIMARY + " DESC, "
                + CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " COLLATE NOCASE ASC";

        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI, proj, null, null, sort)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String acc = c.getString(2);
                    String type = c.getString(3);
                    int color = AppPrefs.resolveCalendarColor(context, id, c.getInt(4));
                    boolean synced = c.getInt(5) != 0 && c.getInt(6) != 0;
                    int access = c.getInt(7);
                    boolean writable = access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR;

                    out.add(new SystemCalendarItem(
                            id,
                            TextUtils.isEmpty(name) ? context.getString(R.string.untitled) : name,
                            acc == null ? "" : acc,
                            type == null ? "" : type,
                            color,
                            synced,
                            writable
                    ));
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    public static SystemEventMeta inspectSystemEvent(Context context, long eventId) {
        if (eventId < 0 || !hasReadPermission(context)) return null;
        Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId);
        String[] proj = new String[]{
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.RDATE,
                CalendarContract.Events.ORIGINAL_ID,
                CalendarContract.Events.ORIGINAL_SYNC_ID,
                CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
                CalendarContract.Events.ORIGINAL_ALL_DAY,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.EVENT_TIMEZONE,
                CalendarContract.Events.AVAILABILITY,
                CalendarContract.Events.ACCESS_LEVEL,
                CalendarContract.Events.CALENDAR_DISPLAY_NAME,
                CalendarContract.Events.CALENDAR_COLOR,
                CalendarContract.Events._SYNC_ID,
                CalendarContract.Events.EXDATE,
                CalendarContract.Events.DURATION,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.EVENT_COLOR_KEY,
                CalendarContract.Events.EVENT_COLOR
        };
        try (Cursor c = context.getContentResolver().query(uri, proj, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                long calId = c.getLong(0);
                String accName = nonNull(c.getString(1));
                String accType = nonNull(c.getString(2));
                int access = c.getInt(3);
                boolean writable = access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR;
                String rrule = nonNull(c.getString(4));
                String rdate = nonNull(c.getString(5));
                long origId = -1L;
                String origIdStr = c.getString(6);
                if (!TextUtils.isEmpty(origIdStr)) {
                    try {
                        origId = Long.parseLong(origIdStr.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
                String origSyncId = nonNull(c.getString(7));
                if (origId <= 0L && !origSyncId.isEmpty() && calId > 0L) {
                    origId = findMasterIdBySyncId(context, calId, origSyncId);
                }
                boolean recurring = !rrule.isEmpty() || !rdate.isEmpty() || origId > 0L || !origSyncId.isEmpty();
                SystemEventMeta m = new SystemEventMeta(eventId, calId, accName, accType, writable, recurring);
                m.rrule = rrule;
                m.rdate = rdate;
                m.originalId = origId;
                m.originalSyncId = origSyncId;
                m.originalInstanceTime = c.isNull(8) ? 0L : c.getLong(8);
                m.originalAllDay = !c.isNull(9) && c.getInt(9) != 0;
                m.dtStart = c.getLong(10);
                m.allDay = c.getInt(11) != 0;
                m.timezone = nonNull(c.getString(12));
                m.availability = c.isNull(13) ? -1 : c.getInt(13);
                m.accessLevel = c.isNull(14) ? -1 : c.getInt(14);
                m.calendarName = nonNull(c.getString(15));
                m.calendarColor = AppPrefs.resolveCalendarColor(context, calId, c.getInt(16));
                m.syncId = nonNull(c.getString(17));
                m.exdate = nonNull(c.getString(18));
                m.duration = nonNull(c.getString(19));
                m.dtEnd = c.isNull(20) ? 0L : c.getLong(20);
                m.eventColorKey = nonNull(c.getString(21)).trim();
                if (!c.isNull(22)) {
                    m.eventColor = AppTheme.normalizePillColor(c.getInt(22));
                    m.hasCustomColor = true;
                } else if (!m.eventColorKey.isEmpty()) {
                    m.hasCustomColor = true;
                }
                int frosted = FrostedEvents.colorOf(context, eventId, origId, m.eventColorKey);
                if (frosted != 0) m.eventColor = frosted;
                return m;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static long findMasterIdBySyncId(Context context, long calId, String syncId) {
        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                CalendarContract.Events.CALENDAR_ID + " = ? AND " + CalendarContract.Events._SYNC_ID + " = ?",
                new String[]{String.valueOf(calId), syncId}, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getLong(0);
            }
        } catch (RuntimeException ignored) {
        }
        return -1L;
    }

    /**
     * Self-heals active recurring events in CalendarContract.Events whose Instances rows were
     * dropped when CalendarProvider2 received a DTSTART update without RRULE in modValues
     * (which leaves at most a single row at DTSTART and zero expanded future occurrences).
     */
    public static void healUnexpandedRecurringEvents(Context context) {
        if (sRecurringInstancesHealed || !hasReadPermission(context) || !hasWritePermission(context)) {
            return;
        }
        sRecurringInstancesHealed = true;
        try {
            long nowMs = System.currentTimeMillis();
            long winStart = nowMs - 7L * 86_400_000L;
            long winEnd = nowMs + 400L * 86_400_000L;

            String sel = CalendarContract.Events.VISIBLE + " = 1 AND "
                    + CalendarContract.Events.DELETED + " = 0 AND "
                    + CalendarContract.Events.RRULE + " IS NOT NULL AND "
                    + CalendarContract.Events.RRULE + " != '' AND "
                    + CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= "
                    + CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR;
            String[] proj = new String[]{
                    CalendarContract.Events._ID,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.LAST_DATE,
                    CalendarContract.Events.RRULE,
                    CalendarContract.Events.RDATE,
                    CalendarContract.Events.STATUS,
                    CalendarContract.Events.DURATION
            };

            Map<Long, Long> candidateDtStart = new HashMap<>();
            Map<Long, String[]> candidateRules = new HashMap<>();
            ContentResolver cr = context.getContentResolver();
            try (Cursor ec = cr.query(CalendarContract.Events.CONTENT_URI, proj, sel, null, null)) {
                if (ec != null) {
                    while (ec.moveToNext()) {
                        if (!ec.isNull(5) && ec.getInt(5) == CalendarContract.Events.STATUS_CANCELED) {
                            continue;
                        }
                        long id = ec.getLong(0);
                        long dtStart = ec.getLong(1);
                        boolean hasLast = !ec.isNull(2);
                        long lastDate = hasLast ? ec.getLong(2) : -1L;
                        String rrule = nonNull(ec.getString(3));
                        String rdate = nonNull(ec.getString(4));
                        if (dtStart > nowMs + 30L * 86_400_000L) continue;
                        if (hasLast && lastDate > 0L) {
                            if (lastDate < nowMs - 7L * 86_400_000L) continue;
                            if (lastDate <= dtStart + 86_400_000L) continue;
                        }
                        String upper = rrule.toUpperCase(Locale.ROOT);
                        if (upper.contains("FREQ=YEARLY") && upper.contains("INTERVAL=")
                                && !upper.contains("INTERVAL=1;") && !upper.endsWith("INTERVAL=1")) {
                            continue;
                        }
                        candidateDtStart.put(id, dtStart);
                        candidateRules.put(id, new String[]{rrule, rdate, nonNull(ec.getString(6))});
                    }
                }
            }
            if (candidateDtStart.isEmpty()) return;

            Set<Long> healthySeriesIds = new HashSet<>();
            Uri.Builder ib = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(ib, winStart);
            ContentUris.appendId(ib, winEnd);
            try (Cursor ic = cr.query(ib.build(),
                    new String[]{
                            CalendarContract.Instances.EVENT_ID,
                            CalendarContract.Instances.BEGIN,
                            CalendarContract.Events.ORIGINAL_ID
                    },
                    null, null, null)) {
                if (ic != null) {
                    while (ic.moveToNext()) {
                        long evId = ic.getLong(0);
                        long begin = ic.getLong(1);
                        Long masterDt = candidateDtStart.get(evId);
                        if (masterDt != null && begin > masterDt + 3_600_000L) {
                            healthySeriesIds.add(evId);
                        }
                        if (!ic.isNull(2)) {
                            try {
                                long origId = Long.parseLong(ic.getString(2));
                                Long origDt = candidateDtStart.get(origId);
                                if (origDt != null && begin > origDt + 3_600_000L) {
                                    healthySeriesIds.add(origId);
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }

            boolean anyRepaired = false;
            for (Map.Entry<Long, Long> e : candidateDtStart.entrySet()) {
                long id = e.getKey();
                if (!healthySeriesIds.contains(id)) {
                    String[] rules = candidateRules.get(id);
                    ContentValues fix = new ContentValues();
                    if (!rules[2].isEmpty()) clearStaleDtEnd(fix);
                    fix.put(CalendarContract.Events.DTSTART, e.getValue());
                    fix.put(CalendarContract.Events.RRULE, rules[0]);
                    if (!rules[1].isEmpty()) {
                        fix.put(CalendarContract.Events.RDATE, rules[1]);
                    }
                    Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id);
                    if (cr.update(u, fix, null, null) > 0) {
                        anyRepaired = true;
                    }
                }
            }
            if (anyRepaired) {
                CalendarWidgetProvider.updateAll(context);
            }
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Loads all Google/System + Notion events overlapping [startDate, endDate] inclusive.
     */
    public static List<CalendarEvent> loadEventsInRange(
            Context context,
            LocalDate startDate,
            LocalDate endDate,
            Set<String> checkedOffCalendars) {

        final Set<String> hiddenCalendars = AppPrefs.withUnlisted(context, checkedOffCalendars);
        ZoneId zone = ZoneId.systemDefault();
        List<CalendarEvent> all = new ArrayList<>();
        long minEpochDay = startDate.toEpochDay();
        long maxEpochDay = endDate.toEpochDay();

        if (hasReadPermission(context)) {
            healUnexpandedRecurringEvents(context);
            long queryStartMs = startDate.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            long queryEndMs = endDate.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli();

            Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(builder, queryStartMs);
            ContentUris.appendId(builder, queryEndMs);

            String[] proj = new String[]{
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.START_DAY,
                    CalendarContract.Instances.END_DAY,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.DESCRIPTION,
                    CalendarContract.Instances.DISPLAY_COLOR,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                    CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Instances.EVENT_COLOR,
                    CalendarContract.Instances.CALENDAR_COLOR
            };

            try (Cursor c = context.getContentResolver().query(
                    builder.build(),
                    proj,
                    CalendarContract.Instances.VISIBLE + " = 1",
                    null,
                    CalendarContract.Instances.BEGIN + " ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        if (c.getInt(10) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) {
                            continue;
                        }
                        long calId = c.getLong(11);
                        String calKey = String.valueOf(calId);
                        if (hiddenCalendars.contains(calKey)) {
                            continue;
                        }

                        long begin = c.getLong(2);
                        long end = Math.max(begin, c.getLong(3));
                        boolean allDay = c.getInt(4) != 0;

                        long startEpoch;
                        long endEpoch;
                        if (allDay) {
                            long sJulian = c.getLong(5);
                            long eJulian = c.getLong(6);
                            startEpoch = sJulian - JULIAN_EPOCH_1970;
                            endEpoch = Math.max(startEpoch, eJulian - JULIAN_EPOCH_1970);
                        } else {
                            startEpoch = Instant.ofEpochMilli(begin).atZone(zone).toLocalDate().toEpochDay();
                            long adjEnd = end > begin ? (end - 1L) : begin;
                            endEpoch = Math.max(startEpoch,
                                    Instant.ofEpochMilli(adjEnd).atZone(zone).toLocalDate().toEpochDay());
                        }

                        if (endEpoch < minEpochDay || startEpoch > maxEpochDay) {
                            continue;
                        }

                        CalendarEvent ev = new CalendarEvent();
                        ev.eventId = c.getLong(0);
                        ev.sourceKey = calKey;
                        ev.orderKey = calKey;
                        String rawTitle = c.getString(1);
                        ev.title = TextUtils.isEmpty(rawTitle)
                                ? context.getString(R.string.untitled) : rawTitle;
                        ev.beginMillis = begin;
                        ev.endMillis = end;
                        ev.allDay = allDay;
                        ev.startEpochDay = startEpoch;
                        ev.endEpochDay = endEpoch;
                        ev.hasExplicitEnd = end > begin;
                        ev.location = nonNull(c.getString(7));
                        ev.description = nonNull(c.getString(8));
                        ev.calendarColor = AppPrefs.resolveCalendarColor(context, calId, c.getInt(15));
                        ev.color = c.isNull(14)
                                ? ev.calendarColor : AppTheme.normalizePillColor(c.getInt(9));
                        ev.calendarName = nonNull(c.getString(12));
                        ev.accountName = nonNull(c.getString(13));
                        all.add(ev);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        // Merge Notion events
        all.addAll(NotionManager.loadAppEventsInRange(context, startDate, endDate, hiddenCalendars));

        // Stamp custom calendar drag-sort rank onto each event (individual Notion sourceKey first, DB group fallback)
        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        if (!rankMap.isEmpty()) {
            for (CalendarEvent ev : all) {
                Integer r = ev.sourceKey != null ? rankMap.get(ev.sourceKey) : null;
                if (r == null && !TextUtils.isEmpty(ev.orderKey)) {
                    r = rankMap.get(ev.orderKey);
                }
                ev.calendarSortRank = (r != null) ? r : Integer.MAX_VALUE;
            }
        }

        UndoDelete.removeHidden(all);
        FrostedEvents.apply(context, all);
        TitleRules.apply(context, all);
        EndsOnly.apply(context, all);
        TravelTime.apply(context, all);
        Tentative.apply(context, all);
        sortEvents(all);
        return all;
    }

    public static Map<Long, List<CalendarEvent>> groupEventsByEpochDay(
            List<CalendarEvent> events, long minEpochDay, long maxEpochDay) {
        Map<Long, List<CalendarEvent>> map = new HashMap<>();
        for (CalendarEvent ev : events) {
            long s = Math.max(minEpochDay, ev.startEpochDay);
            long e = Math.min(maxEpochDay, ev.endEpochDay);
            for (long d = s; d <= e; d++) {
                map.computeIfAbsent(d, k -> new ArrayList<>()).add(ev);
            }
        }
        for (List<CalendarEvent> dayList : map.values()) {
            sortEvents(dayList);
        }
        return map;
    }

    /**
     * The rows of one week in a month grid: {@code [day][row]}, null where a row is empty that day.
     * With steady rows, an event of several days keeps the same row on all of them.
     */
    static CalendarEvent[][] weekRows(
            Map<Long, List<CalendarEvent>> byDay, long firstEpochDay, boolean steady) {
        CalendarEvent[][] out = new CalendarEvent[7][];
        if (!steady) {
            for (int d = 0; d < 7; d++) {
                List<CalendarEvent> list = byDay.get(firstEpochDay + d);
                out[d] = list == null ? new CalendarEvent[0] : list.toArray(new CalendarEvent[0]);
            }
            return out;
        }
        Set<CalendarEvent> distinct = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<CalendarEvent> week = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            for (CalendarEvent ev : byDay.getOrDefault(firstEpochDay + d, Collections.emptyList())) {
                if (distinct.add(ev)) week.add(ev);
            }
        }
        sortEvents(week);
        List<CalendarEvent[]> rows = new ArrayList<>();
        int[] used = new int[7];
        for (CalendarEvent ev : week) {
            int from = (int) Math.max(0L, ev.startEpochDay - firstEpochDay);
            int to = (int) Math.min(6L, ev.endEpochDay - firstEpochDay);
            int row = 0;
            for (; row < rows.size(); row++) {
                boolean free = true;
                for (int d = from; d <= to && free; d++) free = rows.get(row)[d] == null;
                if (free) break;
            }
            if (row == rows.size()) rows.add(new CalendarEvent[7]);
            for (int d = from; d <= to; d++) {
                rows.get(row)[d] = ev;
                used[d] = Math.max(used[d], row + 1);
            }
        }
        for (int d = 0; d < 7; d++) {
            out[d] = new CalendarEvent[used[d]];
            for (int row = 0; row < used[d]; row++) out[d][row] = rows.get(row)[d];
        }
        return out;
    }

    public static void sortEvents(List<CalendarEvent> list) {
        list.sort((a, b) -> {
            if (a.allDay != b.allDay) {
                return a.allDay ? -1 : 1;
            }
            if (a.allDay) {
                int rankCmp = Integer.compare(a.calendarSortRank, b.calendarSortRank);
                if (rankCmp != 0) return rankCmp;
                if (a.isMultiDay() != b.isMultiDay()) {
                    return a.isMultiDay() ? -1 : 1;
                }
                int startCmp = Long.compare(a.startEpochDay, b.startEpochDay);
                if (startCmp != 0) return startCmp;
            } else {
                if (a.isMultiDay() != b.isMultiDay()) {
                    return a.isMultiDay() ? -1 : 1;
                }
                int cmp = Long.compare(a.beginMillis, b.beginMillis);
                if (cmp != 0) return cmp;
                int rankCmp = Integer.compare(a.calendarSortRank, b.calendarSortRank);
                if (rankCmp != 0) return rankCmp;
            }
            return a.title.compareToIgnoreCase(b.title);
        });
    }

    /** Everything the search box looks through: from 2 years back to 3 years ahead. */
    static List<CalendarEvent> loadSearchPool(Context context, Set<String> hiddenCalendars) {
        LocalDate today = LocalDate.now();
        return loadEventsInRange(context, today.minusYears(2), today.plusYears(3), hiddenCalendars);
    }

    /** How often one repeating event may appear among the future results, and again among the past ones. */
    static final int SEARCH_REPEATS = 5;

    static final class SearchResult {
        final List<CalendarEvent> upcoming = new ArrayList<>();
        final List<CalendarEvent> past = new ArrayList<>();
        boolean repeatsCut;
    }

    /** @param q in lower case; empty matches everything */
    static boolean matches(CalendarEvent ev, String q) {
        return ev.title.toLowerCase(Locale.ROOT).contains(q)
                || ev.location.toLowerCase(Locale.ROOT).contains(q)
                || ev.description.toLowerCase(Locale.ROOT).contains(q)
                || ev.calendarName.toLowerCase(Locale.ROOT).contains(q)
                || ev.statusLabel.toLowerCase(Locale.ROOT).contains(q);
    }

    /** Matching events, nearest first in both directions. */
    static SearchResult search(List<CalendarEvent> pool, String rawQuery, long nowMillis) {
        SearchResult out = new SearchResult();
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        long today = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay();
        for (CalendarEvent ev : pool) {
            if (!matches(ev, q)) continue;
            boolean over = ev.allDay ? ev.endEpochDay < today : Math.max(ev.beginMillis, ev.endMillis) < nowMillis;
            (over ? out.past : out.upcoming).add(ev);
        }
        Comparator<CalendarEvent> byStart = Comparator.<CalendarEvent>comparingLong(ev -> ev.startEpochDay)
                .thenComparingLong(ev -> ev.allDay ? 0L : ev.beginMillis);
        out.upcoming.sort(byStart);
        out.past.sort(byStart.reversed());
        out.repeatsCut = keepNearestRepeats(out.upcoming) | keepNearestRepeats(out.past);
        return out;
    }

    private static boolean keepNearestRepeats(List<CalendarEvent> list) {
        Map<Long, Integer> seen = new HashMap<>();
        return list.removeIf(ev -> ev.eventId >= 0L && seen.merge(ev.eventId, 1, Integer::sum) > SEARCH_REPEATS);
    }

    public static long insertSystemEvent(
            Context context,
            long calendarId,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis) {
        return insertSystemEvent(context, calendarId, title, location, description,
                allDay, startDate, endDate, beginMillis, endMillis, null);
    }

    public static long insertSystemEvent(
            Context context,
            long calendarId,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis,
            EventColorSelection colorSelection) {
        long id = insertRow(context, calendarId, title, location, description, allDay, startDate, endDate,
                beginMillis, endMillis, colorSelection, "", null, null);
        if (id >= 0) finishInsert(context, calendarId);
        return id;
    }

    static void finishInsert(Context context, long calendarId) {
        CalendarSyncEngine.pushCalendarImmediate(context, calendarId);
        CalendarWidgetProvider.updateAll(context);
    }

    /**
     * Only writes to the phone's calendar storage; call {@link #finishInsert} once afterwards.
     *
     * @param copyOf    the event this one is a copy of, or null; its details are written along with the event
     * @param reminders for a copy only
     */
    static long insertRow(
            Context context,
            long calendarId,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis,
            EventColorSelection colorSelection,
            String rrule,
            EventCopy copyOf,
            List<Integer> reminders) {
        sLastWriteError = "";
        if (!hasWritePermission(context)) return -1L;
        try {
            ContentValues cv = new ContentValues();
            cv.put(CalendarContract.Events.CALENDAR_ID, calendarId);
            cv.put(CalendarContract.Events.TITLE, title);
            cv.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
            cv.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
            populateEventTimeValues(cv, allDay, startDate, endDate, beginMillis, endMillis);
            applyEventColorValues(cv, colorSelection, true);
            if (!TextUtils.isEmpty(rrule)) {
                // A series has a duration instead of an end.
                cv.put(CalendarContract.Events.RRULE, rrule);
                cv.put(CalendarContract.Events.DURATION,
                        computeDurationString(allDay, startDate, endDate, beginMillis, endMillis));
                cv.remove(CalendarContract.Events.DTEND);
            }
            long id = parseId(copyOf != null ? copyOf.insert(context, cv, reminders)
                    : context.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, cv));
            if (id >= 0L && colorSelection != null && colorSelection.isCustom) {
                FrostedEvents.set(context, id, colorSelection.color, colorSelection.colorKey, false);
            }
            return id;
        } catch (RuntimeException | android.os.RemoteException | android.content.OperationApplicationException e) {
            sLastWriteError = String.valueOf(e.getMessage());
            return -1L;
        }
    }

    /** Turns a single event into a series that begins with it. */
    static boolean makeRecurring(Context context, long eventId, long calendarId, String rrule, boolean allDay,
                                 LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis) {
        sLastWriteError = "";
        try {
            ContentValues cv = new ContentValues();
            populateEventTimeValues(cv, allDay, startDate, endDate, beginMillis, endMillis);
            cv.put(CalendarContract.Events.RRULE, rrule);
            cv.put(CalendarContract.Events.DURATION,
                    computeDurationString(allDay, startDate, endDate, beginMillis, endMillis));
            cv.putNull(CalendarContract.Events.DTEND);
            int n = context.getContentResolver().update(
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), cv, null, null);
            if (n > 0) finishInsert(context, calendarId);
            return n > 0;
        } catch (RuntimeException e) {
            sLastWriteError = String.valueOf(e.getMessage());
            return false;
        }
    }

    public static long updateSystemEvent(
            Context context,
            SystemEventMeta meta,
            int scope,
            long targetCalendarId,
            long instanceBeginMillis,
            boolean instanceAllDay,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis) {
        return updateSystemEvent(context, meta, scope, targetCalendarId, instanceBeginMillis, instanceAllDay,
                title, location, description, allDay, startDate, endDate, beginMillis, endMillis, null);
    }

    /**
     * Updates a system / Google Calendar event with Google-Calendar-style recurrence scopes and
     * optional per-event color override, immediately pushing expedited sync back to the account.
     */
    public static long updateSystemEvent(
            Context context,
            SystemEventMeta meta,
            int scope,
            long targetCalendarId,
            long instanceBeginMillis,
            boolean instanceAllDay,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis,
            EventColorSelection colorSelection) {
        long id = writeSystemEvent(context, meta, scope, targetCalendarId, instanceBeginMillis, instanceAllDay,
                title, location, description, allDay, startDate, endDate, beginMillis, endMillis, colorSelection);
        if (id >= 0L && FrostedEvents.follow(context, meta, scope, id, colorSelection)) {
            CalendarWidgetProvider.updateAll(context);
        }
        return id;
    }

    private static long writeSystemEvent(
            Context context,
            SystemEventMeta meta,
            int scope,
            long targetCalendarId,
            long instanceBeginMillis,
            boolean instanceAllDay,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis,
            EventColorSelection colorSelection) {
        sLastWriteError = "";
        if (meta == null || meta.eventId < 0 || !hasWritePermission(context)) return -1L;
        ContentResolver cr = context.getContentResolver();
        long syncCal = meta.calendarId > 0 ? meta.calendarId : targetCalendarId;
        try {
            boolean isSeries = meta.recurring && !meta.isException();
            SystemEventMeta series;
            long origInstance;
            boolean origAllDay;

            if (isSeries) {
                series = meta;
                origInstance = instanceBeginMillis;
                origAllDay = instanceAllDay;
            } else if (meta.isException() && scope != EDIT_SCOPE_SINGLE) {
                series = inspectSystemEvent(context, meta.originalId);
                if (series == null) {
                    boolean ok = plainUpdate(context, meta, -1L, title, location, description,
                            allDay, startDate, endDate, beginMillis, endMillis, colorSelection);
                    if (ok) finishMutation(context, syncCal);
                    return ok ? meta.eventId : -1L;
                }
                origInstance = meta.originalInstanceTime > 0 ? meta.originalInstanceTime : instanceBeginMillis;
                origAllDay = meta.originalAllDay;
            } else {
                // Plain single event, or an already-detached exception edited "only this one"
                long calTarget = meta.isException() ? -1L : targetCalendarId;
                boolean ok = plainUpdate(context, meta, calTarget, title, location, description,
                        allDay, startDate, endDate, beginMillis, endMillis, colorSelection);
                if (ok) finishMutation(context, calTarget > 0 ? calTarget : syncCal);
                return ok ? meta.eventId : -1L;
            }

            long resultId;
            if (scope == EDIT_SCOPE_SINGLE) {
                // The screen can still show the series for an occurrence that was changed a moment ago
                // (here or on another device). Change that row; a second one would show the event twice.
                SystemEventMeta changed = inspectSystemEvent(context,
                        findExistingExceptionId(cr, series, origInstance));
                if (changed != null) {
                    boolean ok = plainUpdate(context, changed, -1L, title, location, description,
                            allDay, startDate, endDate, beginMillis, endMillis, colorSelection);
                    if (ok) finishMutation(context, syncCal);
                    return ok ? changed.eventId : -1L;
                }
                ensureSeriesHasDuration(cr, series);
                ContentValues ex = new ContentValues();
                ex.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, origInstance);
                ex.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED);
                ex.put(CalendarContract.Events.TITLE, title);
                ex.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
                ex.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
                populateEventTimeValues(ex, allDay, startDate, endDate, beginMillis, endMillis);
                // Pass false for isInsert so resetting to calendar default overrides cloned master color!
                applyEventColorValues(ex, colorSelection, false);
                // CalendarProvider2.handleInsertException computes DTEND from DURATION before stripping DURATION!
                ex.put(CalendarContract.Events.DURATION,
                        computeDurationString(allDay, startDate, endDate, beginMillis, endMillis));
                // The provider fills DTEND and ORIGINAL_ALL_DAY itself, and rejects the whole insert
                // ("Exceptions can't overwrite dtend") when the caller sends either of them.
                ex.remove(CalendarContract.Events.DTEND);
                Uri exUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, series.eventId);
                Uri res = cr.insert(exUri, ex);
                resultId = parseId(res);
            } else if (scope == EDIT_SCOPE_THIS_AND_FOLLOWING
                    && origInstance > series.dtStart + 999L) {
                resultId = splitSeriesAndInsertFollowing(context, series, origInstance, origAllDay,
                        title, location, description, allDay, startDate, endDate, beginMillis, endMillis,
                        colorSelection);
                if (resultId >= 0) {
                    // Delete ALL detached exceptions belonging to the old series at or after the split point
                    deleteDetachedExceptionsAtOrAfter(cr, series, origInstance);
                }
            } else {
                // EDIT_SCOPE_ALL (or "this & following" on the very first occurrence == whole series)
                // An occurrence that was moved on its own must not drag the series to its own time
                // when only its text changed.
                boolean keepSeriesTime = meta.isException() && allDay == meta.allDay
                        && (allDay
                        ? startDate.toEpochDay() * 86_400_000L == meta.dtStart
                        && (endDate.toEpochDay() + 1L) * 86_400_000L == meta.dtEnd
                        : beginMillis == meta.dtStart && endMillis == meta.dtEnd);
                boolean ok = keepSeriesTime
                        ? updateSeriesText(context, series, title, location, description, colorSelection)
                        : updateWholeSeries(context, series, origInstance, origAllDay,
                        title, location, description, allDay, startDate, endDate, beginMillis, endMillis,
                        colorSelection);
                if (ok && meta.isException()) {
                    if (!keepSeriesTime) {
                        // The series now has an occurrence at this very time; keep the row linked to
                        // that one, or both would show up.
                        meta.originalAllDay = allDay;
                        meta.originalInstanceTime = allDay
                                ? startDate.toEpochDay() * 86_400_000L : beginMillis;
                    }
                    plainUpdate(context, meta, -1L, title, location, description,
                            allDay, startDate, endDate, beginMillis, endMillis, colorSelection);
                }
                resultId = ok ? series.eventId : -1L;
            }

            if (resultId >= 0) finishMutation(context, syncCal);
            return resultId;
        } catch (RuntimeException e) {
            sLastWriteError = describe(e);
        }
        return -1L;
    }

    /** Legacy convenience overload kept for callers that only know single vs. series. */
    public static boolean updateSystemEvent(
            Context context,
            long eventId,
            long targetCalendarId,
            long originalBeginMillis,
            boolean originalAllDay,
            boolean isRecurringSeries,
            boolean onlyThisInstance,
            String title,
            String location,
            String description,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis) {
        SystemEventMeta meta = inspectSystemEvent(context, eventId);
        if (meta == null) return false;
        int scope = onlyThisInstance ? EDIT_SCOPE_SINGLE : EDIT_SCOPE_ALL;
        return updateSystemEvent(context, meta, scope, targetCalendarId, originalBeginMillis, originalAllDay,
                title, location, description, allDay, startDate, endDate, beginMillis, endMillis, null) >= 0;
    }

    /** Why Android's calendar storage refused the last edit or deletion; empty when it gave no reason. */
    private static volatile String sLastWriteError = "";

    static String lastWriteError() {
        return sLastWriteError;
    }

    private static String describe(RuntimeException e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static void applyEventColorValues(
            ContentValues cv, EventColorSelection colorSel, boolean isBrandNewInsert) {
        if (colorSel == null) return;
        if (colorSel.isCustom) {
            if (!TextUtils.isEmpty(colorSel.colorKey)) {
                cv.put(CalendarContract.Events.EVENT_COLOR_KEY, colorSel.colorKey);
            } else if (!isBrandNewInsert) {
                cv.putNull(CalendarContract.Events.EVENT_COLOR_KEY);
            }
            // Google and other apps get a color that Google has; FrostedEvents remembers the one that was meant.
            int google = Arrays.asList(GOOGLE_SPECTRUM_KEYS).indexOf(colorSel.colorKey);
            cv.put(CalendarContract.Events.EVENT_COLOR, google >= 0 && FrostedColor.is(colorSel.color)
                    ? DEFAULT_EVENT_COLORS[google] : colorSel.color);
        } else if (!isBrandNewInsert) {
            cv.putNull(CalendarContract.Events.EVENT_COLOR_KEY);
            cv.putNull(CalendarContract.Events.EVENT_COLOR);
        }
    }

    private static boolean plainUpdate(
            Context context, SystemEventMeta meta, long targetCalendarId,
            String title, String location, String description,
            boolean allDay, LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis,
            EventColorSelection colorSelection) {
        ContentValues cv = new ContentValues();
        if (targetCalendarId > 0 && !meta.isException()) {
            cv.put(CalendarContract.Events.CALENDAR_ID, targetCalendarId);
        }
        cv.put(CalendarContract.Events.TITLE, title);
        cv.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
        cv.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
        populateEventTimeValues(cv, allDay, startDate, endDate, beginMillis, endMillis);
        cv.putNull(CalendarContract.Events.DURATION);
        applyEventColorValues(cv, colorSelection, false);
        if (meta.isException()) {
            // CalendarInstancesHelper.updateInstancesLocked inspects modValues directly to detect
            // recurrence exceptions; preserve linkage keys so Instances re-expands properly.
            if (meta.originalId > 0L) {
                cv.put(CalendarContract.Events.ORIGINAL_ID, meta.originalId);
            }
            if (!TextUtils.isEmpty(meta.originalSyncId)) {
                cv.put(CalendarContract.Events.ORIGINAL_SYNC_ID, meta.originalSyncId);
            }
            if (meta.originalInstanceTime > 0L) {
                cv.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, meta.originalInstanceTime);
                cv.put(CalendarContract.Events.ORIGINAL_ALL_DAY, meta.originalAllDay ? 1 : 0);
            }
        }
        Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, meta.eventId);
        return context.getContentResolver().update(uri, cv, null, null) > 0;
    }

    /** "所有活動" when only the text or colour changed: the series keeps its own dates and times. */
    private static boolean updateSeriesText(
            Context context, SystemEventMeta series, String title, String location, String description,
            EventColorSelection colorSelection) {
        ContentValues cv = new ContentValues();
        cv.put(CalendarContract.Events.TITLE, title);
        cv.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
        cv.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
        applyEventColorValues(cv, colorSelection, false);
        return context.getContentResolver().update(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId),
                cv, null, null) > 0;
    }

    /** "所有活動": shift the series' DTSTART by the same day offset / new time-of-day as the tapped instance. */
    private static boolean updateWholeSeries(
            Context context, SystemEventMeta series, long origInstance, boolean origAllDay,
            String title, String location, String description,
            boolean allDay, LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis,
            EventColorSelection colorSelection) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate origInstanceDate = toLocalDate(origInstance, origAllDay, zone);
        long dayShift = startDate.toEpochDay() - origInstanceDate.toEpochDay();
        LocalDate masterDate = toLocalDate(series.dtStart, series.allDay, zone).plusDays(dayShift);

        ContentValues cv = new ContentValues();
        cv.put(CalendarContract.Events.TITLE, title);
        cv.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
        cv.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
        putSeriesTiming(cv, allDay, masterDate, startDate, endDate, beginMillis, endMillis, zone);
        applyEventColorValues(cv, colorSelection, false);

        // CRITICAL: Android's CalendarInstancesHelper.updateInstancesLocked(modValues, ...) checks
        // modValues (not the DB row!) for RRULE/RDATE right after deleting existing Instances when
        // DTSTART is present. Always include RRULE/RDATE so Instances are immediately re-expanded!
        String rruleToWrite = dayShift != 0
                ? adjustSingleByDay(series.rrule, masterDate)
                : series.rrule;
        if (!TextUtils.isEmpty(rruleToWrite)) {
            cv.put(CalendarContract.Events.RRULE, rruleToWrite);
        }
        if (!TextUtils.isEmpty(series.rdate)) {
            cv.put(CalendarContract.Events.RDATE, series.rdate);
        }

        Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId);
        return context.getContentResolver().update(uri, cv, null, null) > 0;
    }

    /**
     * "這個和後續活動": RFC 5545 split — end the original series right before the tapped
     * occurrence (UNTIL) and insert a new series starting at the edited occurrence.
     */
    private static long splitSeriesAndInsertFollowing(
            Context context, SystemEventMeta series, long origInstance, boolean origAllDay,
            String title, String location, String description,
            boolean allDay, LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis,
            EventColorSelection colorSelection) {
        ContentResolver cr = context.getContentResolver();
        ZoneId zone = ZoneId.systemDefault();
        Map<String, String> parts = parseRRule(series.rrule);

        // 1. New "following" series
        Map<String, String> newParts = new java.util.LinkedHashMap<>(parts);
        if (parts.containsKey("COUNT")) {
            int total = 1;
            try {
                total = Integer.parseInt(parts.get("COUNT"));
            } catch (NumberFormatException ignored) {
            }
            int before = countInstancesBefore(context, series.eventId, series.dtStart, origInstance)
                    + detachedExceptionIds(cr, series, " < ?", origInstance).size();
            newParts.put("COUNT", String.valueOf(Math.max(1, total - before)));
        }
        String newRule = joinRRule(newParts);
        newRule = adjustSingleByDay(newRule, startDate);

        ContentValues nv = new ContentValues();
        nv.put(CalendarContract.Events.CALENDAR_ID, series.calendarId);
        nv.put(CalendarContract.Events.TITLE, title);
        nv.put(CalendarContract.Events.EVENT_LOCATION, location == null ? "" : location);
        nv.put(CalendarContract.Events.DESCRIPTION, description == null ? "" : description);
        nv.put(CalendarContract.Events.RRULE, newRule);
        putSeriesTiming(nv, allDay, startDate, startDate, endDate, beginMillis, endMillis, zone);
        applyEventColorValues(nv, colorSelection, true);
        if (series.availability >= 0) nv.put(CalendarContract.Events.AVAILABILITY, series.availability);
        if (series.accessLevel >= 0) nv.put(CalendarContract.Events.ACCESS_LEVEL, series.accessLevel);
        long newId = parseId(cr.insert(CalendarContract.Events.CONTENT_URI, nv));
        if (newId < 0) return -1L;

        // 2. Truncate the original series so it ends right before the tapped occurrence.
        // Include DTSTART so CalendarInstancesHelper.updateInstancesLocked re-expands Instances!
        Map<String, String> oldParts = new java.util.LinkedHashMap<>(parts);
        oldParts.remove("COUNT");
        oldParts.put("UNTIL", formatUntil(origInstance, origAllDay || series.allDay, zone));
        ContentValues ov = new ContentValues();
        ensureSeriesHasDuration(cr, series);
        clearStaleDtEnd(ov);
        ov.put(CalendarContract.Events.DTSTART, series.dtStart);
        ov.put(CalendarContract.Events.RRULE, joinRRule(oldParts));
        if (!TextUtils.isEmpty(series.rdate)) {
            ov.put(CalendarContract.Events.RDATE, series.rdate);
        }
        Uri oldUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId);
        if (cr.update(oldUri, ov, null, null) <= 0) {
            cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, newId), null, null);
            return -1L;
        }
        return newId;
    }

    private static void putSeriesTiming(
            ContentValues cv, boolean allDay, LocalDate seriesStartDate,
            LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis, ZoneId zone) {
        if (allDay) {
            long days = Math.max(1L, (endDate.toEpochDay() - startDate.toEpochDay()) + 1L);
            cv.put(CalendarContract.Events.ALL_DAY, 1);
            cv.put(CalendarContract.Events.DTSTART, seriesStartDate.toEpochDay() * 86_400_000L);
            cv.putNull(CalendarContract.Events.DTEND);
            cv.put(CalendarContract.Events.DURATION, "P" + days + "D");
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
        } else {
            java.time.LocalTime startTime = Instant.ofEpochMilli(beginMillis).atZone(zone).toLocalTime();
            long dtStart = seriesStartDate.atTime(startTime).atZone(zone).toInstant().toEpochMilli();
            long durSec = (validEnd(beginMillis, endMillis) - beginMillis) / 1000L;
            cv.put(CalendarContract.Events.ALL_DAY, 0);
            cv.put(CalendarContract.Events.DTSTART, dtStart);
            cv.putNull(CalendarContract.Events.DTEND);
            cv.put(CalendarContract.Events.DURATION, "P" + durSec + "S");
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        }
    }

    private static LocalDate toLocalDate(long millis, boolean allDayUtc, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(allDayUtc ? java.time.ZoneOffset.UTC : zone).toLocalDate();
    }

    private static String formatUntil(long origInstance, boolean allDay, ZoneId zone) {
        if (allDay) {
            LocalDate d = toLocalDate(origInstance, true, zone).minusDays(1);
            return d.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        }
        return java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US)
                .withZone(java.time.ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(origInstance - 1000L));
    }

    private static Map<String, String> parseRRule(String rrule) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        if (rrule == null) return out;
        String r = rrule.trim();
        if (r.toUpperCase(Locale.ROOT).startsWith("RRULE:")) r = r.substring(6);
        for (String p : r.split(";")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                out.put(p.substring(0, eq).trim().toUpperCase(Locale.ROOT), p.substring(eq + 1).trim());
            }
        }
        return out;
    }

    private static String joinRRule(Map<String, String> parts) {
        StringBuilder sb = new StringBuilder();
        // FREQ must come first for maximum compatibility
        if (parts.containsKey("FREQ")) sb.append("FREQ=").append(parts.get("FREQ"));
        for (Map.Entry<String, String> e : parts.entrySet()) {
            if ("FREQ".equals(e.getKey())) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** For simple weekly rules (single BYDAY), keep BYDAY aligned when the start weekday moves. */
    private static String adjustSingleByDay(String rrule, LocalDate newStart) {
        Map<String, String> parts = parseRRule(rrule);
        String byDay = parts.get("BYDAY");
        if (!"WEEKLY".equalsIgnoreCase(parts.get("FREQ")) || byDay == null
                || byDay.contains(",") || byDay.length() != 2) {
            return rrule;
        }
        String[] codes = {"MO", "TU", "WE", "TH", "FR", "SA", "SU"};
        parts.put("BYDAY", codes[newStart.getDayOfWeek().getValue() - 1]);
        return joinRRule(parts);
    }

    static int countInstancesBefore(Context context, long eventId, long fromMillis, long beforeMillis) {
        if (beforeMillis <= fromMillis) return 0;
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, fromMillis - 86_400_000L);
        ContentUris.appendId(b, beforeMillis - 1L);
        try (Cursor c = context.getContentResolver().query(b.build(),
                new String[]{CalendarContract.Instances.BEGIN},
                CalendarContract.Instances.EVENT_ID + " = ? AND " + CalendarContract.Instances.BEGIN + " < ?",
                new String[]{String.valueOf(eventId), String.valueOf(beforeMillis)}, null)) {
            return c == null ? 0 : c.getCount();
        } catch (RuntimeException ignored) {
        }
        return 0;
    }

    private static long parseId(Uri uri) {
        if (uri == null || uri.getLastPathSegment() == null) return -1L;
        try {
            return Long.parseLong(uri.getLastPathSegment());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /** What changes on an event that does not repeat; null and 0 leave a value as it is. */
    static final class Patch {
        String title;
        String location;
        String description;
        EventColorSelection color;
        long calendarId;
        TentativeBox.Slot time;
        /** Goes with {@link #time}. */
        boolean allDay;
    }

    /** Changes only what is given in one row and uploads it. */
    static boolean patchSystemEvent(Context context, long eventId, Patch p) {
        sLastWriteError = "";
        SystemEventMeta meta = hasWritePermission(context) ? inspectSystemEvent(context, eventId) : null;
        if (meta == null) return false;
        ContentValues cv = new ContentValues();
        if (p.title != null) cv.put(CalendarContract.Events.TITLE, p.title);
        if (p.location != null) cv.put(CalendarContract.Events.EVENT_LOCATION, p.location);
        if (p.description != null) cv.put(CalendarContract.Events.DESCRIPTION, p.description);
        if (p.calendarId > 0L) cv.put(CalendarContract.Events.CALENDAR_ID, p.calendarId);
        if (p.time != null) {
            ZoneId zone = ZoneId.systemDefault();
            populateEventTimeValues(cv, p.allDay, p.time.start.toLocalDate(), p.time.end.toLocalDate(),
                    p.time.start.atZone(zone).toInstant().toEpochMilli(),
                    p.time.end.atZone(zone).toInstant().toEpochMilli());
        }
        applyEventColorValues(cv, p.color, false);
        if (cv.size() == 0) return true;
        try {
            if (context.getContentResolver().update(ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI, eventId), cv, null, null) < 1) return false;
        } catch (RuntimeException e) {
            sLastWriteError = describe(e);
            return false;
        }
        if (p.color != null) FrostedEvents.follow(context, meta, EDIT_SCOPE_SINGLE, eventId, p.color);
        finishMutation(context, p.calendarId > 0L ? p.calendarId : meta.calendarId);
        return true;
    }

    private static void finishMutation(Context context, long calendarId) {
        CalendarSyncEngine.pushCalendarImmediate(context, calendarId);
        CalendarWidgetProvider.updateAll(context);
    }

    public static boolean deleteSystemEvent(Context context, long eventId) {
        if (eventId < 0 || !hasWritePermission(context)) return false;
        try {
            SystemEventMeta meta = inspectSystemEvent(context, eventId);
            if (meta != null && meta.isException()) {
                long origInst = meta.originalInstanceTime > 0 ? meta.originalInstanceTime : meta.dtStart;
                return deleteSystemEvent(context, meta, EDIT_SCOPE_SINGLE, origInst, meta.originalAllDay);
            }
            Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId);
            int rows = context.getContentResolver().delete(uri, null, null);
            if (rows > 0) {
                if (meta != null) {
                    CalendarSyncEngine.pushAccountImmediate(context, meta.accountName, meta.accountType);
                } else {
                    CalendarSyncEngine.requestAllExpeditedPull(context);
                }
                CalendarWidgetProvider.updateAll(context);
                return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /**
     * Deletes with Google Calendar recurrence scopes:
     * SINGLE cancels only the tapped occurrence, THIS_AND_FOLLOWING ends the series before it,
     * ALL deletes the whole series.
     */
    public static boolean deleteSystemEvent(
            Context context, SystemEventMeta meta, int scope, long instanceBeginMillis, boolean instanceAllDay) {
        sLastWriteError = "";
        if (meta == null || !hasWritePermission(context)) return false;
        if (!meta.recurring) return deleteSystemEvent(context, meta.eventId);
        ContentResolver cr = context.getContentResolver();
        try {
            SystemEventMeta series = meta.isException() ? inspectSystemEvent(context, meta.originalId) : meta;
            long origInstance = meta.isException() && meta.originalInstanceTime > 0
                    ? meta.originalInstanceTime : instanceBeginMillis;
            boolean origAllDay = meta.isException() ? meta.originalAllDay : instanceAllDay;
            boolean ok;
            if (scope == EDIT_SCOPE_SINGLE) {
                if (meta.isException()) {
                    ok = cancelDetachedExceptionRow(cr, meta, series, origInstance);
                } else {
                    long existingExId = findExistingExceptionId(cr, series, origInstance);
                    if (existingExId > 0) {
                        SystemEventMeta exMeta = inspectSystemEvent(context, existingExId);
                        ok = exMeta != null && cancelDetachedExceptionRow(cr, exMeta, series, origInstance);
                    } else {
                        ensureSeriesHasDuration(cr, series);
                        ContentValues ex = new ContentValues();
                        ex.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, origInstance);
                        // No ORIGINAL_ALL_DAY here: the provider sets it and rejects callers that do.
                        ex.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED);
                        Uri res = cr.insert(ContentUris.withAppendedId(
                                CalendarContract.Events.CONTENT_EXCEPTION_URI, meta.eventId), ex);
                        ok = parseId(res) > 0;
                        if (!ok) {
                            // Fallback for RDATE-only recurring events where CONTENT_EXCEPTION_URI returns -1
                            ok = appendExdateFallback(cr, series, origInstance, origAllDay);
                        }
                    }
                }
            } else if (series == null) {
                Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, meta.eventId);
                ok = cr.delete(uri, null, null) > 0;
            } else if (scope == EDIT_SCOPE_THIS_AND_FOLLOWING && origInstance > series.dtStart + 999L
                    && series.hasRecurrenceRule()) {
                Map<String, String> parts = parseRRule(series.rrule);
                parts.remove("COUNT");
                parts.put("UNTIL", formatUntil(origInstance, origAllDay || series.allDay, ZoneId.systemDefault()));
                ContentValues ov = new ContentValues();
                ensureSeriesHasDuration(cr, series);
                clearStaleDtEnd(ov);
                ov.put(CalendarContract.Events.DTSTART, series.dtStart);
                ov.put(CalendarContract.Events.RRULE, joinRRule(parts));
                if (!TextUtils.isEmpty(series.rdate)) {
                    ov.put(CalendarContract.Events.RDATE, series.rdate);
                }
                ok = cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId),
                        ov, null, null) > 0;
                if (ok) {
                    // CRITICAL: Also delete ALL detached exceptions at or after origInstance so no
                    // previously modified future occurrence stays alive on Google Calendar!
                    deleteDetachedExceptionsAtOrAfter(cr, series, origInstance);
                }
            } else {
                // EDIT_SCOPE_ALL: delete both the master series AND any detached child exception rows
                deleteDetachedExceptionsAtOrAfter(cr, series, Long.MIN_VALUE);
                ok = cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId),
                        null, null) > 0;
            }
            if (ok) {
                CalendarSyncEngine.pushAccountImmediate(context, meta.accountName, meta.accountType);
                CalendarWidgetProvider.updateAll(context);
            }
            return ok;
        } catch (RuntimeException e) {
            sLastWriteError = describe(e);
        }
        return false;
    }

    private static boolean cancelDetachedExceptionRow(
            ContentResolver cr, SystemEventMeta exMeta, SystemEventMeta series, long origInstance) {
        ContentValues cv = new ContentValues();
        cv.put(CalendarContract.Events.DTSTART, exMeta.dtStart);
        long origId = exMeta.originalId > 0L ? exMeta.originalId : (series != null ? series.eventId : -1L);
        if (origId > 0L) {
            cv.put(CalendarContract.Events.ORIGINAL_ID, origId);
        }
        String origSync = !TextUtils.isEmpty(exMeta.originalSyncId)
                ? exMeta.originalSyncId : (series != null ? series.syncId : "");
        if (!TextUtils.isEmpty(origSync)) {
            cv.put(CalendarContract.Events.ORIGINAL_SYNC_ID, origSync);
        }
        if (origInstance > 0L) {
            cv.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, origInstance);
        }
        cv.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED);
        return cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, exMeta.eventId),
                cv, null, null) > 0;
    }

    private static long findExistingExceptionId(
            ContentResolver cr, SystemEventMeta series, long origInstance) {
        if (series == null || origInstance <= 0L) return -1L;
        String sel;
        String[] args;
        if (!TextUtils.isEmpty(series.syncId)) {
            sel = "(" + CalendarContract.Events.ORIGINAL_ID + " = ? OR "
                    + CalendarContract.Events.ORIGINAL_SYNC_ID + " = ?) AND "
                    + CalendarContract.Events.ORIGINAL_INSTANCE_TIME + " = ? AND "
                    + CalendarContract.Events.DELETED + " = 0";
            args = new String[]{String.valueOf(series.eventId), series.syncId, String.valueOf(origInstance)};
        } else {
            sel = CalendarContract.Events.ORIGINAL_ID + " = ? AND "
                    + CalendarContract.Events.ORIGINAL_INSTANCE_TIME + " = ? AND "
                    + CalendarContract.Events.DELETED + " = 0";
            args = new String[]{String.valueOf(series.eventId), String.valueOf(origInstance)};
        }
        try (Cursor c = cr.query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID}, sel, args, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getLong(0);
            }
        } catch (RuntimeException ignored) {
        }
        return -1L;
    }

    /**
     * Deletes detached recurrence exception rows of `series` whose `ORIGINAL_INSTANCE_TIME >= minInstanceMs`
     * (pass `Long.MIN_VALUE` to delete ALL detached exceptions of the series).
     */
    private static void deleteDetachedExceptionsAtOrAfter(
            ContentResolver cr, SystemEventMeta series, long minInstanceMs) {
        if (series == null) return;
        List<Long> ids = minInstanceMs > Long.MIN_VALUE
                ? detachedExceptionIds(cr, series, " >= ?", minInstanceMs)
                : detachedExceptionIds(cr, series, null, 0L);
        for (Long id : ids) {
            try {
                cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Rows changed or cancelled on their own, optionally only those whose original time matches `timeTest`. */
    static List<Long> detachedExceptionIds(
            ContentResolver cr, SystemEventMeta series, String timeTest, long instanceMs) {
        StringBuilder sel = new StringBuilder();
        List<String> args = new ArrayList<>();
        if (!TextUtils.isEmpty(series.syncId)) {
            sel.append("(").append(CalendarContract.Events.ORIGINAL_ID).append(" = ? OR ")
                    .append(CalendarContract.Events.ORIGINAL_SYNC_ID).append(" = ?)");
            args.add(String.valueOf(series.eventId));
            args.add(series.syncId);
        } else {
            sel.append(CalendarContract.Events.ORIGINAL_ID).append(" = ?");
            args.add(String.valueOf(series.eventId));
        }
        sel.append(" AND ").append(CalendarContract.Events.DELETED).append(" = 0");
        if (timeTest != null) {
            sel.append(" AND ").append(CalendarContract.Events.ORIGINAL_INSTANCE_TIME).append(timeTest);
            args.add(String.valueOf(instanceMs));
        }
        List<Long> ids = new ArrayList<>();
        try (Cursor c = cr.query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                sel.toString(), args.toArray(new String[0]), null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    ids.add(c.getLong(0));
                }
            }
        } catch (RuntimeException ignored) {
        }
        return ids;
    }

    /**
     * Android rewrites DTEND of every recurring event to 0 when its time zone data is updated. A later
     * change of the rule then computes LAST_DATE = 0, and the whole series disappears from Instances.
     * A series is timed by DURATION, so its DTEND must always be empty.
     */
    private static void clearStaleDtEnd(ContentValues cv) {
        cv.putNull(CalendarContract.Events.DTEND);
    }

    /**
     * Ensures a recurring master event has a non-empty RFC-2445 `DURATION` column before inserting
     * into `CONTENT_EXCEPTION_URI` (otherwise AOSP `CalendarProvider2.handleInsertException` throws
     * NPE on `duration.parse(null)` and returns `-1`!).
     */
    private static void ensureSeriesHasDuration(ContentResolver cr, SystemEventMeta series) {
        if (series == null || !TextUtils.isEmpty(series.duration)) return;
        String repaired;
        if (series.allDay) {
            long days = series.dtEnd > series.dtStart
                    ? Math.max(1L, (series.dtEnd - series.dtStart) / 86_400_000L) : 1L;
            repaired = "P" + days + "D";
        } else {
            long sec = series.dtEnd > series.dtStart
                    ? (series.dtEnd - series.dtStart) / 1000L : 3600L;
            repaired = "P" + sec + "S";
        }
        ContentValues fix = new ContentValues();
        fix.put(CalendarContract.Events.DTSTART, series.dtStart);
        fix.putNull(CalendarContract.Events.DTEND);
        fix.put(CalendarContract.Events.DURATION, repaired);
        if (!TextUtils.isEmpty(series.rrule)) {
            fix.put(CalendarContract.Events.RRULE, series.rrule);
        }
        if (!TextUtils.isEmpty(series.rdate)) {
            fix.put(CalendarContract.Events.RDATE, series.rdate);
        }
        try {
            cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId),
                    fix, null, null);
            series.duration = repaired;
        } catch (RuntimeException ignored) {
        }
    }

    private static String computeDurationString(
            boolean allDay, LocalDate startDate, LocalDate endDate, long beginMillis, long endMillis) {
        if (allDay) {
            long days = Math.max(1L, (endDate.toEpochDay() - startDate.toEpochDay()) + 1L);
            return "P" + days + "D";
        }
        return "P" + (validEnd(beginMillis, endMillis) - beginMillis) / 1000L + "S";
    }

    /** The end as given, however short the event is; 15 minutes when there is no usable end. */
    private static long validEnd(long beginMillis, long endMillis) {
        return endMillis > beginMillis ? endMillis : beginMillis + 900_000L;
    }

    static String exdateStamp(long origInstance, boolean origAllDay) {
        return origAllDay
                ? toLocalDate(origInstance, true, ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + "T000000Z"
                : java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US)
                .withZone(java.time.ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(origInstance));
    }

    private static boolean appendExdateFallback(
            ContentResolver cr, SystemEventMeta series, long origInstance, boolean origAllDay) {
        if (series == null || origInstance <= 0L) return false;
        String stamp = exdateStamp(origInstance, origAllDay);
        String updated = TextUtils.isEmpty(series.exdate) ? stamp : (series.exdate + "," + stamp);
        ContentValues cv = new ContentValues();
        clearStaleDtEnd(cv);
        cv.put(CalendarContract.Events.DTSTART, series.dtStart);
        if (!TextUtils.isEmpty(series.rrule)) {
            cv.put(CalendarContract.Events.RRULE, series.rrule);
        }
        if (!TextUtils.isEmpty(series.rdate)) {
            cv.put(CalendarContract.Events.RDATE, series.rdate);
        }
        cv.put(CalendarContract.Events.EXDATE, updated);
        return cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, series.eventId),
                cv, null, null) > 0;
    }

    // ===================== Reminders (CalendarContract.Reminders) =====================

    /** Returns reminder offsets (minutes before start), sorted ascending. */
    public static List<Integer> loadEventReminders(Context context, long eventId) {
        List<Integer> out = new ArrayList<>();
        if (eventId < 0 || !hasReadPermission(context)) return out;
        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Reminders.CONTENT_URI,
                new String[]{CalendarContract.Reminders.MINUTES, CalendarContract.Reminders.METHOD},
                CalendarContract.Reminders.EVENT_ID + " = ?",
                new String[]{String.valueOf(eventId)}, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    int min = c.getInt(0);
                    if (min < 0) min = 10; // DEFAULT (-1) -> calendar default
                    if (!out.contains(min)) out.add(min);
                }
            }
        } catch (RuntimeException ignored) {
        }
        Collections.sort(out);
        return out;
    }

    /** Batch-loads reminder offsets (minutes before start) keyed by eventId in a single query. */
    /** The longest lead time, in minutes, of any reminder in the phone's calendars. */
    static int longestReminder(Context context) {
        if (!hasReadPermission(context)) return 0;
        try (Cursor c = context.getContentResolver().query(CalendarContract.Reminders.CONTENT_URI,
                new String[]{CalendarContract.Reminders.MINUTES}, null, null,
                CalendarContract.Reminders.MINUTES + " DESC")) {
            return c != null && c.moveToFirst() ? Math.max(0, c.getInt(0)) : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static Map<Long, List<Integer>> loadRemindersForEvents(Context context, Set<Long> eventIds) {
        Map<Long, List<Integer>> map = new HashMap<>();
        if (eventIds == null || eventIds.isEmpty() || !hasReadPermission(context)) return map;
        StringBuilder inClause = new StringBuilder();
        for (Long id : eventIds) {
            if (id == null || id < 0) continue;
            if (inClause.length() > 0) inClause.append(',');
            inClause.append(id);
        }
        if (inClause.length() == 0) return map;
        String sel = CalendarContract.Reminders.EVENT_ID + " IN (" + inClause + ")";
        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Reminders.CONTENT_URI,
                new String[]{
                        CalendarContract.Reminders.EVENT_ID,
                        CalendarContract.Reminders.MINUTES,
                        CalendarContract.Reminders.METHOD
                },
                sel, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    int method = c.isNull(2) ? CalendarContract.Reminders.METHOD_DEFAULT : c.getInt(2);
                    if (method != CalendarContract.Reminders.METHOD_DEFAULT
                            && method != CalendarContract.Reminders.METHOD_ALERT) {
                        continue; // skip email/SMS-only reminders
                    }
                    long eid = c.getLong(0);
                    int min = c.getInt(1);
                    if (min == -1) min = 10; // MINUTES_DEFAULT (-1) -> 10 min
                    List<Integer> list = map.computeIfAbsent(eid, k -> new ArrayList<>());
                    if (!list.contains(min)) list.add(min);
                }
            }
        } catch (RuntimeException ignored) {
        }
        return map;
    }

    /** Replaces all reminders of the event with popup alerts at the given offsets and pushes sync. */
    public static boolean saveEventReminders(Context context, long eventId, List<Integer> minutesBefore) {
        if (eventId < 0 || !hasWritePermission(context)) return false;
        ContentResolver cr = context.getContentResolver();
        try {
            cr.delete(CalendarContract.Reminders.CONTENT_URI,
                    CalendarContract.Reminders.EVENT_ID + " = ?", new String[]{String.valueOf(eventId)});
            if (minutesBefore != null) {
                for (Integer m : minutesBefore) {
                    if (m == null || m < 0) continue;
                    ContentValues cv = new ContentValues();
                    cv.put(CalendarContract.Reminders.EVENT_ID, eventId);
                    cv.put(CalendarContract.Reminders.MINUTES, m);
                    cv.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                    cr.insert(CalendarContract.Reminders.CONTENT_URI, cv);
                }
            }
            SystemEventMeta meta = inspectSystemEvent(context, eventId);
            if (meta != null) {
                CalendarSyncEngine.pushAccountImmediate(context, meta.accountName, meta.accountType);
            }
            return true;
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static void populateEventTimeValues(
            ContentValues cv,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            long beginMillis,
            long endMillis) {
        if (allDay) {
            long utcStart = startDate.toEpochDay() * 86_400_000L;
            long utcEnd = (Math.max(startDate.toEpochDay(), endDate.toEpochDay()) + 1L) * 86_400_000L;
            cv.put(CalendarContract.Events.ALL_DAY, 1);
            cv.put(CalendarContract.Events.DTSTART, utcStart);
            cv.put(CalendarContract.Events.DTEND, utcEnd);
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
        } else {
            cv.put(CalendarContract.Events.ALL_DAY, 0);
            cv.put(CalendarContract.Events.DTSTART, beginMillis);
            cv.put(CalendarContract.Events.DTEND, validEnd(beginMillis, endMillis));
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
