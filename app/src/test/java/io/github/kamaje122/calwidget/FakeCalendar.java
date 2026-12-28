package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Colors;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Instances;

import org.robolectric.Robolectric;
import org.robolectric.Shadows;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/** The phone's calendar, with nothing in it but what a test adds. */
public final class FakeCalendar extends ContentProvider {

    static final String ACCOUNT = "me@example.com";
    /** Google's colors for single events, by key. */
    static final int[] COLORS = {0, 0xFF7986CB, 0xFF33B679, 0xFF8E24AA, 0xFFE67C73, 0xFFF6BF26, 0xFFF4511E,
            0xFF039BE5, 0xFF616161, 0xFF3F51B5, 0xFF0B8043, 0xFFD50000};

    /** The columns of the events by id. */
    static final Map<Long, ContentValues> ROWS = new TreeMap<>();
    /** Whether there is a Google calendar that events can be written to. */
    private static boolean google;

    static void install(Application app) {
        ROWS.clear();
        google = false;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.POST_NOTIFICATIONS);
        Robolectric.setupContentProvider(FakeCalendar.class, CalendarContract.AUTHORITY);
    }

    static void installWithGoogle(Application app) {
        install(app);
        google = true;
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
        if (table.equals("instances")) {
            if (uri.toString().contains("/instances/when/")) {
                for (Long id : ROWS.keySet()) addRow(c, columns, event(id));
            }
        } else if (table.equals("events")) {
            for (Long id : ROWS.keySet()) if (asksFor(id, uri, where)) addRow(c, columns, event(id));
        } else if (table.equals("calendars") && google) {
            addRow(c, columns, calendar());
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

    /** One event by its address, or several with "column IN (1,2)". */
    private static boolean asksFor(long id, Uri uri, String where) {
        if (uri.getPathSegments().size() > 1) return uri.getLastPathSegment().equals(String.valueOf(id));
        if (where == null || !where.contains(" IN (")) return false;
        String value = where.startsWith(Events._ID + " ") ? String.valueOf(id)
                : ROWS.get(id).getAsString(where.substring(0, where.indexOf(' ')));
        return Arrays.asList(where.substring(where.indexOf('(') + 1, where.indexOf(')')).split(",")).contains(value);
    }

    private static ContentValues calendar() {
        ContentValues v = new ContentValues();
        v.put(Calendars._ID, 1);
        v.put(Calendars.CALENDAR_DISPLAY_NAME, "工作");
        if (google) {
            v.put(Calendars.ACCOUNT_NAME, ACCOUNT);
            v.put(Calendars.ACCOUNT_TYPE, "com.google");
            v.put(Calendars.CALENDAR_COLOR, 0xFF616161);
            v.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER);
            v.put(Calendars.VISIBLE, 1);
            v.put(Calendars.SYNC_EVENTS, 1);
        }
        return v;
    }

    private static ContentValues event(long id) {
        ContentValues v = calendar();
        v.putAll(ROWS.get(id));
        v.put(Events._ID, id);
        v.put(Events.CALENDAR_ID, 1);
        v.put(Instances.EVENT_ID, id);
        v.put(Instances.BEGIN, v.getAsLong(Events.DTSTART));
        v.put(Instances.END, v.getAsLong(Events.DTEND));
        if (v.getAsInteger(Events.ALL_DAY) == null) v.put(Events.ALL_DAY, 0);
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
        boolean exception = uri.getPathSegments().get(0).equals("exception");
        if (!google || !exception && !uri.equals(Events.CONTENT_URI)) return null;
        long id = ROWS.keySet().stream().mapToLong(Long::longValue).max().orElse(0L) + 1;
        ContentValues row = new ContentValues();
        if (exception) {
            // The rest comes from the series, and the end from the duration.
            row.putAll(ROWS.get(Long.parseLong(uri.getLastPathSegment())));
            row.remove(Events.RRULE);
            row.put(Events.ORIGINAL_ID, uri.getLastPathSegment());
        }
        row.putAll(values);
        ROWS.put(id, row);
        return Uri.withAppendedPath(Events.CONTENT_URI, String.valueOf(id));
    }

    @Override
    public int delete(Uri uri, String where, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] args) {
        if (!google || !uri.getPathSegments().get(0).equals("events") || uri.getPathSegments().size() < 2) return 0;
        ContentValues row = ROWS.get(Long.parseLong(uri.getLastPathSegment()));
        if (row == null) return 0;
        row.putAll(values);
        return 1;
    }
}
