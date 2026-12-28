package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.CalendarContract;

import org.robolectric.Robolectric;
import org.robolectric.Shadows;

import java.util.ArrayList;
import java.util.List;

/** The phone's calendar, with nothing in it but what a test adds. */
public final class FakeCalendar extends ContentProvider {

    private static final class Row {
        long id;
        String title;
        String place;
        long begin;
        long end;
    }

    private static final List<Row> ROWS = new ArrayList<>();

    static void install(Application app) {
        ROWS.clear();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.POST_NOTIFICATIONS);
        Robolectric.setupContentProvider(FakeCalendar.class, CalendarContract.AUTHORITY);
    }

    static CalendarEvent add(long id, String title, String place, long begin, long end) {
        Row r = new Row();
        r.id = id;
        r.title = title;
        r.place = place;
        r.begin = begin;
        r.end = end;
        ROWS.add(r);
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
        if (!uri.toString().contains("/instances/when/")) return c;
        for (Row r : ROWS) {
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                switch (columns[i]) {
                    case CalendarContract.Instances.EVENT_ID: row[i] = r.id; break;
                    case CalendarContract.Instances.TITLE: row[i] = r.title; break;
                    case CalendarContract.Instances.EVENT_LOCATION: row[i] = r.place; break;
                    case CalendarContract.Instances.BEGIN: row[i] = r.begin; break;
                    case CalendarContract.Instances.END: row[i] = r.end; break;
                    case CalendarContract.Instances.CALENDAR_DISPLAY_NAME: row[i] = "工作"; break;
                    case CalendarContract.Instances.ALL_DAY: row[i] = 0; break;
                    case CalendarContract.Instances.CALENDAR_ID: row[i] = 1; break;
                    default: row[i] = null;
                }
            }
            c.addRow(row);
        }
        return c;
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
        return null;
    }

    @Override
    public int delete(Uri uri, String where, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] args) {
        return 0;
    }
}
