package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Colors;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Instances;
import android.provider.CalendarContract.Reminders;

import org.robolectric.Robolectric;
import org.robolectric.Shadows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/** The phone's calendar, with nothing in it but what a test adds. */
public final class FakeCalendar extends ContentProvider {

    static final String ACCOUNT = "me@example.com";
    /** Google's colors for single events, by key. */
    static final int[] COLORS = {0, 0xFF7986CB, 0xFF33B679, 0xFF8E24AA, 0xFFE67C73, 0xFFF6BF26, 0xFFF4511E,
            0xFF039BE5, 0xFF616161, 0xFF3F51B5, 0xFF0B8043, 0xFFD50000};

    /** The columns of the events by id. */
    static final Map<Long, ContentValues> ROWS = new TreeMap<>();
    /** The tables that were read on the thread that draws the screen. */
    static final List<String> READ_ON_SCREEN_THREAD = Collections.synchronizedList(new ArrayList<>());
    /** The minutes of the reminders by event. */
    static final Map<Long, List<Integer>> REMINDERS = new TreeMap<>();
    /** How often an event was written. */
    static final AtomicInteger WRITES = new AtomicInteger();
    /** Whether there is a Google calendar that events can be written to. */
    private static boolean google;
    /** Name and account of the calendars after the first one, by id. */
    private static final Map<Long, String[]> OTHERS = new TreeMap<>();

    static void install(Application app) {
        ROWS.clear();
        OTHERS.clear();
        REMINDERS.clear();
        READ_ON_SCREEN_THREAD.clear();
        WRITES.set(0);
        google = false;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.POST_NOTIFICATIONS);
        Robolectric.setupContentProvider(FakeCalendar.class, CalendarContract.AUTHORITY);
    }

    static void installWithGoogle(Application app) {
        install(app);
        google = true;
    }

    /** The calendar of another Google account on this phone. */
    static void addCalendar(long id, String name, String account) {
        OTHERS.put(id, new String[]{name, account});
    }

    static CalendarEvent add(long id, String title, String place, long begin, long end) {
        ContentValues row = new ContentValues();
        row.put(Events.TITLE, title);
        row.put(Events.EVENT_LOCATION, place);
        row.put(Events.DTSTART, begin);
        row.put(Events.DTEND, end);
        ROWS.put(id, row);
        CalendarEvent ev = new CalendarEvent();
        ev.eventId = id;
        ev.title = title;
        ev.location = place;
        ev.beginMillis = begin;
        ev.endMillis = end;
        return ev;
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
        MatrixCursor c = new MatrixCursor(columns);
        String table = uri.getPathSegments().get(0);
        if (Looper.myLooper() == Looper.getMainLooper()) READ_ON_SCREEN_THREAD.add(table);
        if (table.equals("instances")) {
            if (uri.toString().contains("/instances/when/")) {
                for (Long id : ROWS.keySet()) addRow(c, columns, event(id));
            }
        } else if (table.equals("events")) {
            for (Long id : ROWS.keySet()) if (asksFor(id, uri, where, args)) addRow(c, columns, event(id));
        } else if (table.equals("reminders") && where != null) {
            String[] ids = args != null ? args
                    : where.substring(where.indexOf('(') + 1, where.indexOf(')')).split(",");
            for (String id : ids) {
                for (int minutes : REMINDERS.getOrDefault(Long.parseLong(id), Collections.emptyList())) {
                    ContentValues v = new ContentValues();
                    v.put(Reminders.EVENT_ID, Long.parseLong(id));
                    v.put(Reminders.MINUTES, minutes);
                    v.put(Reminders.METHOD, Reminders.METHOD_ALERT);
                    addRow(c, columns, v);
                }
            }
        } else if (table.equals("calendars") && google) {
            // None is read-only or left out of the sync.
            if (where != null && where.startsWith(Calendars.SYNC_EVENTS + " = 0")) return c;
            addRow(c, columns, calendar(1));
            for (Long id : OTHERS.keySet()) addRow(c, columns, calendar(id));
        } else if (table.equals("colors") && google && args != null && args[0].equals(ACCOUNT)) {
            for (int key = 1; key < COLORS.length; key++) {
                ContentValues v = new ContentValues();
                v.put(Colors.COLOR_KEY, String.valueOf(key));
                v.put(Colors.COLOR, COLORS[key]);
                addRow(c, columns, v);
            }
        }
        return c;
    }

    /** One event by its address, several with "column IN (1,2)", what is not uploaded yet, or one by Google's id. */
    private static boolean asksFor(long id, Uri uri, String where, String[] args) {
        if (where != null && where.startsWith(Events.DIRTY + " = 1")) {
            if (!Integer.valueOf(1).equals(ROWS.get(id).getAsInteger(Events.DIRTY))) return false;
            if (uri.getPathSegments().size() == 1) return true;
        }
        if (where != null && where.equals(Events.CALENDAR_ID + " = ? AND " + Events._SYNC_ID + " = ?")) {
            return args[0].equals(event(id).getAsString(Events.CALENDAR_ID))
                    && args[1].equals(ROWS.get(id).getAsString(Events._SYNC_ID));
        }
        if (uri.getPathSegments().size() > 1) return uri.getLastPathSegment().equals(String.valueOf(id));
        if (where == null || !where.contains(" IN (")) return false;
        String value = where.startsWith(Events._ID + " ") ? String.valueOf(id)
                : ROWS.get(id).getAsString(where.substring(0, where.indexOf(' ')));
        return Arrays.asList(where.substring(where.indexOf('(') + 1, where.indexOf(')')).split(",")).contains(value);
    }

    private static ContentValues calendar(long id) {
        String[] other = OTHERS.get(id);
        ContentValues v = new ContentValues();
        v.put(Calendars._ID, id);
        v.put(Calendars.CALENDAR_DISPLAY_NAME, other == null ? "工作" : other[0]);
        if (google) {
            v.put(Calendars.ACCOUNT_NAME, other == null ? ACCOUNT : other[1]);
            v.put(Calendars.OWNER_ACCOUNT, other == null ? ACCOUNT : other[1]);
            v.put(Calendars.ACCOUNT_TYPE, "com.google");
            v.put(Calendars.CALENDAR_COLOR, 0xFF616161);
            v.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER);
            v.put(Calendars.VISIBLE, 1);
            v.put(Calendars.SYNC_EVENTS, 1);
        }
        return v;
    }

    private static ContentValues event(long id) {
        Long calendar = ROWS.get(id).getAsLong(Events.CALENDAR_ID);
        ContentValues v = calendar(calendar == null ? 1 : calendar);
        v.put(Events.CALENDAR_ID, 1);
        v.putAll(ROWS.get(id));
        v.put(Events._ID, id);
        v.put(Instances.EVENT_ID, id);
        v.put(Instances.BEGIN, v.getAsLong(Events.DTSTART));
        v.put(Instances.END, v.getAsLong(Events.DTEND));
        if (v.getAsInteger(Events.ALL_DAY) == null) v.put(Events.ALL_DAY, 0);
        v.put(Events.DELETED, 0);
        Integer own = v.getAsInteger(Events.EVENT_COLOR);
        v.put(Instances.DISPLAY_COLOR, own != null ? own : v.getAsInteger(Calendars.CALENDAR_COLOR));
        return v;
    }

    private static void addRow(MatrixCursor c, String[] columns, ContentValues values) {
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) row[i] = values.get(columns[i]);
        c.addRow(row);
    }

    /** What another phone or Google's own page does: only the key arrives, and the color that belongs to it. */
    static void colorFromGoogle(long id, String key) {
        ROWS.get(id).put(Events.EVENT_COLOR_KEY, key);
        ROWS.get(id).put(Events.EVENT_COLOR, key == null ? null : COLORS[Integer.parseInt(key)]);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        if (google && uri.getPath().equals("/reminders")) {
            REMINDERS.computeIfAbsent(values.getAsLong(Reminders.EVENT_ID), id -> new ArrayList<>())
                    .add(values.getAsInteger(Reminders.MINUTES));
            return Uri.withAppendedPath(Reminders.CONTENT_URI, "1");
        }
        boolean exception = uri.getPathSegments().get(0).equals("exception");
        if (!google || !exception && !uri.getPath().equals("/events")) return null;
        long id = ROWS.keySet().stream().mapToLong(Long::longValue).max().orElse(0L) + 1;
        ContentValues row = new ContentValues();
        if (exception) {
            // The rest comes from the series, and the end from the duration.
            row.putAll(ROWS.get(Long.parseLong(uri.getLastPathSegment())));
            row.remove(Events.RRULE);
            row.put(Events.ORIGINAL_ID, uri.getLastPathSegment());
        }
        row.putAll(values);
        row.put(Events.DIRTY, isSync(uri) ? 0 : 1);
        ROWS.put(id, row);
        return Uri.withAppendedPath(Events.CONTENT_URI, String.valueOf(id));
    }

    @Override
    public int delete(Uri uri, String where, String[] args) {
        if (!google) return 0;
        if (uri.getPath().equals("/reminders") && args != null) {
            List<Integer> gone = REMINDERS.remove(Long.parseLong(args[0]));
            return gone == null ? 0 : gone.size();
        }
        if (!uri.getPathSegments().get(0).equals("events") || uri.getPathSegments().size() < 2) return 0;
        return ROWS.remove(Long.parseLong(uri.getLastPathSegment())) == null ? 0 : 1;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] args) {
        if (!google || !uri.getPathSegments().get(0).equals("events") || uri.getPathSegments().size() < 2) return 0;
        ContentValues row = ROWS.get(Long.parseLong(uri.getLastPathSegment()));
        if (row == null) return 0;
        if (isSync(uri)) {
            // The real one finds nothing for the wrong account.
            Object account = event(Long.parseLong(uri.getLastPathSegment())).get(Calendars.ACCOUNT_NAME);
            if (!uri.getQueryParameter(Calendars.ACCOUNT_NAME).equals(account)) return 0;
        } else {
            row.put(Events.DIRTY, 1);
        }
        row.putAll(values);
        WRITES.incrementAndGet();
        return 1;
    }

    /** Whether the change comes from Google, so that it does not have to go there. */
    private static boolean isSync(Uri uri) {
        return uri.getBooleanQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, false);
    }
}
