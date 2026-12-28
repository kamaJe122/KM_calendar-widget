package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.accounts.Account;
import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Events;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Two Google accounts on the phone, one of them linked directly. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW", instrumentedPackages = "io.github.kamaje122.calwidget")
public class DirectLinkTest implements GoogleCloudCalendarManager.Server {

    private static final String FRIEND = "friend@example.com";
    private static final long MINE = 1;
    private static final long THEIRS = 2;
    private Application app;
    /** What the linked account may do with the friend's calendar; null when it does not have it. */
    private volatile String role = "owner";
    private volatile boolean offline;
    private volatile JSONArray changedInGoogle = new JSONArray();
    private final List<String> asked = Collections.synchronizedList(new ArrayList<>());
    private volatile JSONObject sent;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        FakeCalendar.addCalendar(THEIRS, "朋友的日曆", FRIEND);
        GoogleCloudCalendarManager.MAY_EDIT.clear();
        GoogleCloudCalendarManager.testServer = this;
        link(FakeCalendar.ACCOUNT);
        ContentResolver.setMasterSyncAutomatically(false);
    }

    @After
    public void tearDown() {
        GoogleCloudCalendarManager.testServer = null;
    }

    private void link(String... emails) {
        SharedPreferences.Editor e =
                app.getSharedPreferences("google_cloud_cal_prefs", Context.MODE_PRIVATE).edit().clear();
        e.putStringSet("gms_authorized_emails", Set.of(emails));
        for (String email : emails) {
            e.putString("access_tok_" + email, "key of " + email).putLong("access_exp_" + email, Long.MAX_VALUE);
        }
        e.commit();
    }

    @Override
    public GoogleCloudCalendarManager.HttpResp answer(String token, String method, String path, String body)
            throws Exception {
        assertEquals("key of " + FakeCalendar.ACCOUNT, token);
        asked.add(method + " " + path);
        if (offline) throw new UnknownHostException("www.googleapis.com");
        if (path.startsWith("/users/me/calendarList/")) {
            return role == null ? new GoogleCloudCalendarManager.HttpResp(404, "", "Not Found")
                    : new GoogleCloudCalendarManager.HttpResp(200, "{\"accessRole\":\"" + role + "\"}", "");
        }
        if (method.equals("GET")) {
            boolean theirs = path.contains("friend");
            return new GoogleCloudCalendarManager.HttpResp(200, new JSONObject()
                    .put("items", theirs ? changedInGoogle : new JSONArray()).toString(), "");
        }
        sent = new JSONObject(body);
        return new GoogleCloudCalendarManager.HttpResp(200, "{\"id\":\"cloud\"}", "");
    }

    /** An event that is in Google already, renamed on this phone. */
    private void rename(long id, long calendar) {
        FakeCalendar.add(id, "休假", "", 0, 86_400_000L);
        FakeCalendar.ROWS.get(id).put(Events.CALENDAR_ID, calendar);
        FakeCalendar.ROWS.get(id).put(Events.ALL_DAY, 1);
        FakeCalendar.ROWS.get(id).put(Events._SYNC_ID, "cloud" + id);
        FakeCalendar.ROWS.get(id).put(Events.TITLE, "一起休假");
        FakeCalendar.ROWS.get(id).put(Events.DIRTY, 1);
    }

    private boolean waits(long id) {
        return FakeCalendar.ROWS.get(id).getAsInteger(Events.DIRTY) == 1;
    }

    private String banner() {
        return CalendarSyncEngine.syncOffMessage(app, CalendarSyncEngine.inspectDirtyQueue(app));
    }

    @Test
    public void myOwnCalendarGoesStraightToGoogle() {
        rename(7, MINE);
        assertEquals(0, GoogleCloudCalendarManager.flushDirtyEventsBlocking(app).remainingDirty);
        assertEquals(List.of("PATCH /calendars/me%40example.com/events/cloud7"), asked);
        assertTrue(sent.has("reminders"));
        assertFalse(waits(7));
    }

    @Test
    public void aCalendarOfAnotherAccountToo_whenThePhoneDoesNotSyncIt() throws JSONException {
        rename(7, THEIRS);
        rename(8, THEIRS);
        GoogleCloudCalendarManager.FlushResult r = GoogleCloudCalendarManager.flushDirtyEventsBlocking(app);
        assertEquals(List.of("GET /users/me/calendarList/friend%40example.com",
                "PATCH /calendars/friend%40example.com/events/cloud7",
                "PATCH /calendars/friend%40example.com/events/cloud8"), asked);
        assertEquals(2, r.uploadedOrUpdated);
        assertEquals("", r.lastError);
        assertEquals("一起休假", sent.getString("summary"));
        assertFalse("reminders belong to the other account", sent.has("reminders"));
        assertFalse(waits(7) || waits(8));
        assertEquals("cloud7", FakeCalendar.ROWS.get(7L).getAsString(Events._SYNC_ID));
    }

    @Test
    public void aCalendarThatICannotEditIsLeftAlone_andTheBannerNamesIt() {
        for (String r : new String[]{"reader", null}) {
            role = r;
            asked.clear();
            GoogleCloudCalendarManager.MAY_EDIT.clear();
            rename(7, THEIRS);
            assertEquals("", GoogleCloudCalendarManager.flushDirtyEventsBlocking(app).lastError);
            GoogleCloudCalendarManager.flushDirtyEventsBlocking(app);
            assertEquals("asked once", List.of("GET /users/me/calendarList/friend%40example.com"), asked);
            assertTrue(waits(7));
        }
        assertEquals("⚠️ 「朋友的日曆」還沒直連，手機的自動同步也關著（1 筆待上傳 · 點此處理）", banner());
        ContentResolver.setMasterSyncAutomatically(true);
        ContentResolver.setSyncAutomatically(new Account(FRIEND, "com.google"), CalendarContract.AUTHORITY, true);
        assertEquals("⚠️ 「朋友的日曆」還沒直連，手機也還沒傳上去（1 筆待上傳 · 點此處理）", banner());
        ContentResolver.setMasterSyncAutomatically(false);
        link();
        assertEquals("⚠️ Google 直連沒有開啟，手機的自動同步也關著（1 筆待上傳 · 點此處理）", banner());
        link(FRIEND);
        assertEquals("⚠️ 系統日曆自動同步已關閉（1 筆待上傳 · 點此一鍵開啟）", banner());
    }

    @Test
    public void withoutANetworkTheReasonIsKept() {
        offline = true;
        rename(7, THEIRS);
        assertTrue(GoogleCloudCalendarManager.flushDirtyEventsBlocking(app).lastError.startsWith("HTTP -1"));
        offline = false;
        assertEquals("", GoogleCloudCalendarManager.flushDirtyEventsBlocking(app).lastError);
        assertFalse(waits(7));
    }

    @Test
    public void thePhoneGoesFirst_whenItSyncsTheOtherAccount() throws InterruptedException {
        ContentResolver.setMasterSyncAutomatically(true);
        Account friend = new Account(FRIEND, "com.google");
        ContentResolver.setSyncAutomatically(friend, CalendarContract.AUTHORITY, true);
        rename(7, THEIRS);
        GoogleCloudCalendarManager.flushDirtyEventsBlocking(app);
        assertEquals(List.of(), asked);
        assertTrue(waits(7));

        CalendarSyncEngine.pushAccountImmediate(app, FRIEND, "com.google");
        int quarters = 0;
        for (; quarters < 40 && waits(7); quarters++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
            Thread.sleep(50); // the other thread
            ContentResolver.cancelSync(friend, CalendarContract.AUTHORITY); // Robolectric never ends one by itself
        }
        assertFalse(waits(7));
        assertTrue("after " + quarters, quarters >= 9);
    }

    @Test
    public void changesInGoogleArriveInTheOtherCalendar() throws JSONException {
        changedInGoogle.put(new JSONObject("{\"id\":\"new\",\"summary\":\"晚班\",\"start\":{\"date\":\"2030-01-05\"},"
                + "\"end\":{\"date\":\"2030-01-06\"}}"));
        assertEquals(1, GoogleCloudCalendarManager.pullRecentCloudChangesBlocking(app, false));
        ContentValues row = FakeCalendar.ROWS.values().iterator().next();
        assertEquals("晚班", row.getAsString(Events.TITLE));
        assertEquals(THEIRS, (long) row.getAsLong(Events.CALENDAR_ID));
    }

    @Test
    public void whatIsThereAlreadyIsNotWrittenAgain() throws JSONException {
        JSONObject shift = new JSONObject("{\"id\":\"new\",\"summary\":\"晚班\",\"colorId\":\"5\","
                + "\"start\":{\"dateTime\":\"2030-01-05T18:00:00+08:00\",\"timeZone\":\"Asia/Taipei\"},"
                + "\"end\":{\"dateTime\":\"2030-01-05T22:00:00+08:00\"}}");
        changedInGoogle.put(shift);
        assertEquals(1, GoogleCloudCalendarManager.pullRecentCloudChangesBlocking(app, false));
        assertEquals("the same again", 0, GoogleCloudCalendarManager.pullRecentCloudChangesBlocking(app, false));
        assertEquals(0, FakeCalendar.WRITES.get());

        shift.remove("colorId");
        shift.put("summary", "早班");
        assertEquals(1, GoogleCloudCalendarManager.pullRecentCloudChangesBlocking(app, false));
        ContentValues row = FakeCalendar.ROWS.values().iterator().next();
        assertEquals("早班", row.getAsString(Events.TITLE));
        assertNull(row.getAsString(Events.EVENT_COLOR_KEY));
        assertEquals(1, FakeCalendar.WRITES.get());
    }
}
