package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlarmManager;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.os.SystemClock;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** 車程時間: the way is looked up, and the traffic once more before it is time to leave. */
@RunWith(RobolectricTestRunner.class)
// Instrumented so that the test clock counts in the app as well.
@Config(sdk = 35, instrumentedPackages = "io.github.kamaje122.calwidget")
public class TravelLookupTest {

    private static final long MINUTE = 60_000L;
    /** Nobody answers here. */
    private static final String NOWHERE = "http://127.0.0.1:1/mcp";

    private Application app;
    private FakeMaps maps;
    private long now;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.install(app);
        // The app compares with the real date in places, so the test clock starts at the real time.
        goTo(java.time.Instant.now().toEpochMilli());
        now = clock();
        maps = new FakeMaps();
        GoogleMaps.setKey(app, " " + FakeMaps.KEY + "\n");
    }

    @After
    public void tearDown() {
        maps.close();
    }

    // ---- The question and the answer

    @Test
    public void asksForTrafficAtTheTimeOfLeaving() throws Exception {
        MapsMcp.Way way = GoogleMaps.way(app, "台中車站", "25.0339,121.5645(台北101)", 0, now + 120 * MINUTE, 30);
        assertEquals(25, way.minutes());
        assertEquals(12345, way.meters);
        JSONObject q = maps.last();
        assertEquals("台中車站", q.getJSONObject("origin").getString("address"));
        assertEquals(25.0339, q.getJSONObject("destination").getJSONObject("latLng").getDouble("latitude"), 0);
        assertEquals("DRIVE", q.getString("travelMode"));
        assertEquals("ROUTING_PREFERENCE_TRAFFIC_AWARE_OPTIMAL", q.getString("routingPreference"));
        assertEquals(now + 90 * MINUTE, java.time.Instant.parse(q.getString("departureTime")).toEpochMilli());
        assertFalse(q.has("arrivalTime"));
    }

    @Test
    public void transitArrivesInTimeAndWalkingKnowsNoTraffic() throws Exception {
        GoogleMaps.way(app, "a", "b", 2, now + 120 * MINUTE, 30);
        assertEquals("TRANSIT", maps.last().getString("travelMode"));
        assertTrue(maps.last().has("arrivalTime"));
        assertFalse(maps.last().has("departureTime"));
        assertFalse(maps.last().has("routingPreference"));
        GoogleMaps.way(app, "a", "b", 3, now + 120 * MINUTE, 30);
        assertEquals("WALK", maps.last().getString("travelMode"));
        assertFalse(maps.last().has("routingPreference"));
        GoogleMaps.way(app, "a", "b", 1, now - 5 * MINUTE, 30);
        assertEquals("TWO_WHEELER", maps.last().getString("travelMode"));
        assertFalse("a time that is over is refused", maps.last().has("departureTime"));
        assertEquals(3, GoogleMaps.askedToday(app));
    }

    @Test
    public void understandsEveryWayOfAnswering() throws Exception {
        String route = "{\"routes\":[{\"duration\":\"61.2s\",\"distanceMeters\":900}]}";
        assertEquals(2, MapsMcp.way(MapsMcp.unwrap(200,
                "{\"result\":{\"structuredContent\":" + route + ",\"content\":[]}}")).minutes());
        assertEquals(2, MapsMcp.way(MapsMcp.unwrap(200, "event: message\ndata: {\"result\":{\"content\":[{\"text\":"
                + JSONObject.quote(route) + "}]}}\n\n")).minutes());
        assertNull(MapsMcp.way(new JSONObject("{\"routes\":[]}")));
        assertEquals("ChIJabc", MapsMcp.placeId(new JSONObject("{\"entities\":[{\"place\":\"places/ChIJabc\"}]}")));
    }

    @Test
    public void saysWhatIsWrong() {
        GoogleMaps.setKey(app, "bad");
        assertTrue(problem("a", "b").contains("金鑰不對"));
        GoogleMaps.setKey(app, FakeMaps.KEY);
        maps.seconds = 0;
        assertTrue(problem("a", "b").contains("找不到這條路"));
        MapsMcp.endpoint = NOWHERE;
        assertTrue(problem("a", "b").contains("檢查網路"));
        assertTrue(unwrapProblem(429, "{\"error\":{\"message\":\"Quota exceeded\"}}").contains("次數用完"));
        assertTrue(unwrapProblem(403, "{\"error\":{\"message\":\"Permission denied\"}}").contains("不能用在"));
        assertTrue(unwrapProblem(502, "<html>").contains("暫時沒有回應"));
    }

    private String problem(String from, String to) {
        try {
            GoogleMaps.way(app, from, to, 0, now, 0);
            return "";
        } catch (MapsMcp.Failure e) {
            return e.getMessage();
        }
    }

    private static String unwrapProblem(int http, String body) {
        try {
            MapsMcp.unwrap(http, body);
            return "";
        } catch (MapsMcp.Failure e) {
            return e.getMessage();
        }
    }

    // ---- What is kept

    @Test
    public void keepsWhereTheWayStarts() {
        CalendarEvent ev = FakeCalendar.add(7, "拍攝", "台北101", now, now);
        TravelTime.set(app, "G:7", new TravelTime(35, "台中市, 西屯區, 1 號", 1, 0, 10), "台北101");
        TravelTime t = TravelTime.of(app, ev, (String) null);
        assertEquals(35, t.travel);
        assertArrayEquals(new int[]{10, 0}, t.early);
        assertEquals("台中市, 西屯區, 1 號", t.from);
        assertEquals(1, t.mode);
        TravelTime.set(app, "G:7", new TravelTime(35, "", 0, 10), "台北101");
        assertEquals("", TravelTime.of(app, ev, (String) null).from);
    }

    @Test
    public void understandsWhatOlderVersionsKept() {
        CalendarEvent ev = FakeCalendar.add(7, "拍攝", "台北101", now, now);
        android.content.SharedPreferences sp = app.getSharedPreferences("km_travel", 0);
        // Minutes, time to get ready, how and from where: the reminder stays where it was.
        sp.edit().putString("e_G:7", "35,10,1,台中市, 西屯區").commit();
        TravelTime t = TravelTime.of(app, ev, (String) null);
        assertEquals(new TravelTime(35, "台中市, 西屯區", 1, 10), t);
        assertEquals("機車 35 分", t.name());
        sp.edit().putString("e_G:7", "30,0").commit();
        assertEquals("one reminder when it is time to leave", new TravelTime(30, "", 0, 0),
                TravelTime.of(app, ev, (String) null));
        sp.edit().putString("e_G:7", "0,20").commit();
        assertEquals("only time to get ready", new TravelTime(20, "", 0, 0), TravelTime.of(app, ev, (String) null));
        sp.edit().putString("e_G:7", "0,0").commit();
        assertEquals(TravelTime.OFF, TravelTime.of(app, ev, (String) null));
    }

    @Test
    public void keepsUpToTwoRemindersOrNone() {
        CalendarEvent ev = FakeCalendar.add(7, "拍攝", "台北101", now, now);
        for (int[] early : new int[][]{{}, {0}, {15}, {60, 5}}) {
            TravelTime.set(app, "G:7", new TravelTime(35, "", 0, early), "");
            assertArrayEquals(early, TravelTime.of(app, ev, (String) null).early);
        }
        assertArrayEquals("the longest first, none twice", new int[]{30, 10},
                new TravelTime(35, "", 0, 10, 30, 10).early);
        TravelTime.rememberReminders(app, new int[]{60, 5});
        TravelTime.rememberReminders(app, new int[0]);
        assertArrayEquals(new int[]{60, 5}, TravelTime.usualReminders(app));
    }

    @Test
    public void theColumnInNotionCounts_unlessSwitchedOffHere() {
        CalendarEvent ev = FakeCalendar.add(7, "拍攝", "台北101", now, now);
        List<CalendarEvent> one = java.util.Collections.singletonList(ev);
        ev.travelMinutes = 40;
        TravelTime.apply(app, one);
        assertEquals("車程 40 分", ev.way.name());
        TravelTime.set(app, "G:7", new TravelTime(35, "台中", 0, 15, 5), "");
        TravelTime.apply(app, one);
        assertEquals("changed in Notion since", 40, ev.way.travel);
        assertArrayEquals(new int[]{15, 5}, ev.way.early);
        TravelTime.set(app, "G:7", TravelTime.OFF, "");
        TravelTime.apply(app, one);
        assertNull(ev.way);
        TravelTime.set(app, "G:7", null, "");
        TravelTime.apply(app, one);
        assertEquals(40, ev.way.travel);
        ev.way = null;
        Features.set(app, Features.TRAVEL, false);
        TravelTime.apply(app, one);
        assertNull("the whole feature is off", ev.way);
    }

    // ---- Few questions

    @Test
    public void whatIsKnownIsNotAskedAgain() throws Exception {
        for (int i = 0; i < 2; i++) assertEquals(25, recent("甲", 0).minutes());
        assertEquals(1, GoogleMaps.askedToday(app));
        recent("甲", 1);
        assertEquals("another way of getting there", 2, GoogleMaps.askedToday(app));
        maps.seconds = 0;
        for (int i = 0; i < 2; i++) {
            try {
                recent("丙", 0);
                throw new AssertionError("there is no way");
            } catch (MapsMcp.Failure e) {
                assertTrue(e.getMessage(), e.getMessage().contains("找不到這條路"));
            }
        }
        assertEquals("a failure is worth another try", 4, GoogleMaps.askedToday(app));
    }

    @Test
    public void aShortLinkIsLookedUpOnlyOnce() throws Exception {
        for (int mode = 0; mode < 3; mode++) recent("https://maps.app.goo.gl/abc" + now, mode);
        assertEquals("one for the link, three for the ways", 4, GoogleMaps.askedToday(app));
        assertEquals("ChIJabc", maps.last().getJSONObject("origin").getString("placeId"));
    }

    private MapsMcp.Way recent(String from, int mode) throws Exception {
        return GoogleMaps.recentWay(app, from, "乙" + now, mode, now + 120 * MINUTE, 30);
    }

    // ---- The reminders

    @Test
    public void remindsTwice() {
        long begin = now + 100 * MINUTE;
        FakeCalendar.add(7, "拍攝", "台北101", begin, begin + 60 * MINUTE);
        TravelTime.set(app, "G:7", new TravelTime(30, "", 0, 15, 0), "台北101");
        EventReminderManager.evaluateAndScheduleSync(app);
        assertEquals(begin - 45 * MINUTE, nextAlarm());
        goTo(begin - 45 * MINUTE);
        assertEquals("再 15 分鐘出門：拍攝", notifications().get(0).extras.getString(Notification.EXTRA_TITLE));
        String text = notifications().get(0).extras.getCharSequence(Notification.EXTRA_TEXT).toString();
        assertTrue(text, text.startsWith(hm(begin - 30 * MINUTE) + " 出發，車程 30 分，" + hm(begin) + " 開始"));
        assertFalse("nobody asked Google Maps", text.contains("Google Maps"));
        assertEquals(begin - 30 * MINUTE, nextAlarm());
        goTo(begin - 30 * MINUTE);
        List<String> titles = new ArrayList<>();
        for (Notification n : notifications()) titles.add(n.extras.getString(Notification.EXTRA_TITLE));
        assertTrue(titles.toString(), titles.contains("該出門了：拍攝"));
        int told = titles.size();
        goTo(begin - 29 * MINUTE);
        assertEquals("told only once", told, notifications().size());
    }

    @Test
    public void staysQuietWhenNoReminderIsWanted() {
        long begin = now + 100 * MINUTE;
        FakeCalendar.add(7, "拍攝", "台北101", begin, begin + 60 * MINUTE);
        TravelTime.set(app, "G:7", new TravelTime(30, "台中車站", 0), "台北101");
        for (int before = 100; before > 0; before -= 5) goTo(begin - before * MINUTE);
        assertEquals(0, notifications().size());
        assertEquals("nor is anything asked", 0, maps.questions.size());
    }

    // ---- The traffic before leaving

    @Test
    public void looksTwiceAndNeverLater() {
        long leave = now + 60 * MINUTE;
        assertEquals(leave - 45 * MINUTE, LeaveTraffic.nextCheck(leave, 0, now));
        long first = leave - 45 * MINUTE;
        assertEquals(0L, LeaveTraffic.nextCheck(leave, 0, first));
        assertEquals(leave - 20 * MINUTE, LeaveTraffic.nextCheck(leave, first, first + 1));
        long second = leave - 20 * MINUTE;
        assertEquals(0L, LeaveTraffic.nextCheck(leave, first, second));
        assertEquals(Long.MAX_VALUE, LeaveTraffic.nextCheck(leave, second, second + 1));
        assertEquals("only once when both are over", 0L, LeaveTraffic.nextCheck(leave, 0, leave - MINUTE));
        assertEquals(Long.MAX_VALUE, LeaveTraffic.nextCheck(leave, leave - MINUTE, leave - MINUTE + 1));
        assertEquals(Long.MAX_VALUE, LeaveTraffic.nextCheck(leave, 0, leave));

        assertEquals(leave, LeaveTraffic.leaveAt(leave, 30, null));
        assertEquals(leave, LeaveTraffic.leaveAt(leave, 30, new LeaveTraffic.Seen(first, 20)));
        assertEquals(leave - 15 * MINUTE, LeaveTraffic.leaveAt(leave, 30, new LeaveTraffic.Seen(first, 45)));
        assertEquals("not in the past", first, LeaveTraffic.leaveAt(leave, 30, new LeaveTraffic.Seen(first, 200)));
    }

    @Test
    public void aJamMakesTheReminderEarlier() throws Exception {
        long begin = now + 100 * MINUTE;
        FakeCalendar.add(7, "拍攝", "台北101", begin, begin + 60 * MINUTE);
        TravelTime.set(app, "G:7", new TravelTime(30, "台中車站", 0, 10), "台北101");
        EventReminderManager.evaluateAndScheduleSync(app);
        long leave = begin - 40 * MINUTE;
        assertEquals("the first look at the traffic", leave - 45 * MINUTE, nextAlarm());
        assertEquals(0, maps.questions.size());

        maps.seconds = 50 * 60;
        goTo(leave - 45 * MINUTE);
        assertEquals(1, maps.questions.size());
        assertEquals("20 minutes earlier", leave - 20 * MINUTE, nextAlarm());
        assertEquals(0, notifications().size());

        goTo(leave - 20 * MINUTE);
        Notification n = notifications().get(0);
        assertEquals("塞車，提早 20 分出門：拍攝", n.extras.getString(Notification.EXTRA_TITLE));
        String text = n.extras.getCharSequence(Notification.EXTRA_TEXT).toString();
        assertTrue(text, text.contains("現在路況要 50 分，平常 30 分。" + hm(begin - 50 * MINUTE) + " 出發"));
        assertTrue(text, text.contains("Google Maps"));

        goTo(leave);
        assertEquals("told only once", 1, notifications().size());
        assertTrue(maps.questions.size() <= 2);
    }

    @Test
    public void withoutAnAnswerThePlannedTimeCounts() {
        long begin = now + 100 * MINUTE;
        FakeCalendar.add(7, "拍攝", "台北101", begin, begin + 60 * MINUTE);
        TravelTime.set(app, "G:7", new TravelTime(30, "台中車站", 0, 10), "台北101");
        MapsMcp.endpoint = NOWHERE;
        long leave = begin - 40 * MINUTE;
        goTo(leave - 45 * MINUTE);
        assertEquals(leave - 20 * MINUTE, nextAlarm());
        goTo(leave - 20 * MINUTE);
        assertEquals(leave, nextAlarm());
        goTo(leave);
        String text = notifications().get(0).extras.getCharSequence(Notification.EXTRA_TEXT).toString();
        assertTrue(text, text.startsWith(hm(begin - 30 * MINUTE) + " 出發，開車 30 分，" + hm(begin) + " 開始"));
        assertTrue("where the minutes once came from", text.contains("Google Maps"));
    }

    @Test
    public void minutesFilledInByHandAreLeftAlone() {
        long begin = now + 100 * MINUTE;
        FakeCalendar.add(7, "拍攝", "台北101", begin, begin + 60 * MINUTE);
        TravelTime.set(app, "G:7", new TravelTime(30, "", 0, 10), "台北101");
        EventReminderManager.evaluateAndScheduleSync(app);
        assertEquals(begin - 40 * MINUTE, nextAlarm());
        goTo(begin - 40 * MINUTE);
        assertEquals(1, notifications().size());
        assertEquals(0, maps.questions.size());
    }

    private static String hm(long at) {
        return TravelTime.clock(at, at, java.time.ZoneId.systemDefault());
    }

    /** What the app takes for the time. This class itself still sees the real one. */
    private static long clock() {
        return SystemClock.uptimeMillis();
    }

    private void goTo(long at) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(at - clock()));
        EventReminderManager.evaluateAndScheduleSync(app);
    }

    /** When the phone wakes up next for a reminder; the refresh every three hours does not count. */
    private long nextAlarm() {
        long first = Long.MAX_VALUE;
        for (org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm a
                : Shadows.shadowOf(app.getSystemService(AlarmManager.class)).getScheduledAlarms()) {
            first = Math.min(first, a.getTriggerAtMs());
        }
        return first;
    }

    private List<Notification> notifications() {
        List<Notification> out = new ArrayList<>();
        for (Notification n : Shadows.shadowOf(app.getSystemService(NotificationManager.class)).getAllNotifications()) {
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) == 0) out.add(n);
        }
        return out;
    }
}
