package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.CalendarContract.Events;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

/** The striped piece in front of an event that has 車程時間. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class TravelStripTest {

    private final LocalDate day = LocalDate.now().plusDays(1);
    private final List<CalendarEvent> tapped = new ArrayList<>();
    private Application app;
    private MultiDayTimelineView view;
    private Bitmap drawn;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT);
    }

    @Test
    public void standsBeforeTheEvent_andCanBeTapped() throws Exception {
        add(1, "拍攝", 14, 17, 35);
        add(2, "剪輯", 11, 12, 0);
        show(1, 10);
        Object shoot = block("拍攝");
        assertEquals(13 * 60 + 25, number(shoot, "wayStart"), 0.1f);
        assertEquals(14 * 60, number(shoot, "startMin"), 0.1f);
        RectF strip = rect(shoot, "wayRect");
        RectF event = rect(shoot, "hitRect");
        assertEquals("ends where the event begins", event.top, strip.bottom, 2f);
        assertEquals("one event, one width", event.left, strip.left, 1f);
        assertEquals(event.right, strip.right, 1f);
        assertEquals("35 minutes of the 180 below", event.height() * 35 / 180, strip.height(), 3f);
        assertTrue(rect(block("剪輯"), "wayRect").isEmpty());

        tap(strip.centerX(), strip.centerY());
        assertEquals("拍攝", tapped.get(0).title);
        tap(strip.centerX(), strip.top - 20f);
        assertEquals("nothing above it", 1, tapped.size());
    }

    @Test
    public void isStripedInALighterTintOfTheEvent() throws Exception {
        add(1, "拍攝", 14, 17, 35);
        show(1, 10);
        RectF strip = rect(block("拍攝"), "wayRect");
        HashSet<Integer> colors = new HashSet<>();
        int y = Math.round(strip.top + strip.height() * 0.3f);
        for (int x = Math.round(strip.centerX()); x < strip.right - 12; x++) colors.add(drawn.getPixel(x, y));
        assertTrue("stripes, not one plain color: " + colors.size(), colors.size() >= 2);
        int event = drawn.getPixel(Math.round(strip.centerX()), Math.round(rect(block("拍攝"), "hitRect").centerY()));
        for (int c : colors) {
            assertNotEquals(event, c);
            assertTrue(Integer.toHexString(c), android.graphics.Color.luminance(c)
                    > android.graphics.Color.luminance(event));
        }
    }

    @Test
    public void takesItsRoomLikeTheEvent() throws Exception {
        add(1, "剪輯", 12, 14, 0);
        add(2, "拍攝", 14, 17, 35);
        show(1, 10);
        RectF edit = rect(block("剪輯"), "hitRect");
        RectF strip = rect(block("拍攝"), "wayRect");
        assertFalse("side by side: " + edit + " " + strip, RectF.intersects(edit, strip));
        TravelTime.set(app, "G:2", null, "");
        show(1, 10);
        edit = rect(block("剪輯"), "hitRect");
        assertEquals("one below the other without the way", edit.left, rect(block("拍攝"), "hitRect").left, 1f);
    }

    @Test
    public void goesOnAcrossMidnight() throws Exception {
        add(1, "早班", 24.25, 27, 35);
        show(2, 0);
        List<Object> all = blocks("早班");
        assertEquals("two days, two pieces", 2, all.size());
        Object evening = all.get(0);
        assertTrue(flag(evening, "wayOnly"));
        assertEquals(23 * 60 + 40, number(evening, "wayStart"), 0.1f);
        assertEquals(1440, number(evening, "startMin"), 0.1f);
        assertFalse(flag(all.get(1), "wayOnly"));
        assertEquals(0, number(all.get(1), "wayStart"), 0.1f);
        assertEquals(15, number(all.get(1), "startMin"), 0.1f);
    }

    @Test
    public void aVeryLongEventAboveTheHoursStillShowsTheWay() throws Exception {
        CalendarEvent ev = add(1, "出國拍攝", 9, 9 + 72, 45);
        show(1, 7);
        assertFalse("on the hours it is like any other", flag(block("出國拍攝"), "wayOnly"));
        assertEquals(8 * 60 + 15, number(block("出國拍攝"), "wayStart"), 0.1f);
        Features.set(app, Features.TIMED_ON_GRID, false);
        show(1, 7);
        Object way = block("出國拍攝");
        assertTrue(flag(way, "wayOnly"));
        assertEquals(8 * 60 + 15, number(way, "wayStart"), 0.1f);
        assertEquals(9 * 60, number(way, "startMin"), 0.1f);
        assertEquals(ev.eventId, ((CalendarEvent) field(way, "event")).eventId);
    }

    @Test
    public void saysAsMuchAsFits() throws Exception {
        add(1, "拍攝", 14, 17, 35);
        CalendarEvent ev = load(1);
        ZoneId zone = ZoneId.systemDefault();
        assertEquals("13:25 出發 · 開車 35 分", ev.way.describe(ev.beginMillis, zone));
        assertEquals("13:25 出發 · 13:10 提醒", ev.way.times(ev.beginMillis, zone));
        show(1, 10);
        assertEquals("13:25 出發 · 開車 35 分", text(block("拍攝"), 1000f, 90f));
        assertEquals("35 分", text(block("拍攝"), 100f, 90f));
        assertNull("too low for letters", text(block("拍攝"), 1000f, 8f));
        show(3, 10);
        assertEquals("35 分", text(block("拍攝"), 1000f, 90f));
        show(7, 10);
        assertNull(text(block("拍攝"), 1000f, 90f));

        add(2, "早班", 24.25, 27, 35);
        assertEquals("前一天 23:40 出發 · 開車 35 分", load(2).way.describe(load(2).beginMillis, zone));
        show(1, 10);
        assertEquals("on that very day", "23:40 出發 · 開車 35 分 · 早班", text(block("早班"), 1000f, 90f));
    }

    @Test
    public void theAgendaHasALineForIt_onTheDayItBegins() {
        add(1, "拍攝", 14, 17, 35);
        add(2, "剪輯", 11, 12, 0);
        ScheduleAgendaView agenda = new ScheduleAgendaView(app);
        List<CalendarEvent> all = all();
        agenda.setData(day, day.plusDays(3), day, false, AppTheme.of(app),
                CalendarDataRepository.groupEventsByEpochDay(all, day.toEpochDay(), day.toEpochDay() + 3));
        idle();
        agenda.measure(View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        agenda.layout(0, 0, 411, 800);
        assertNotNull(FrostedEventsTest.text(agenda, t -> t.contentEquals("13:25 出發 · 開車 35 分")));
        int[] lines = {0};
        FrostedEventsTest.find(agenda, v -> {
            if (v instanceof android.widget.TextView && ((android.widget.TextView) v).getText().toString()
                    .contains(" 出發 · ")) lines[0]++;
            return false;
        });
        assertEquals(1, lines[0]);
    }

    @Test
    public void nothingIsShownWhenTheFeatureIsOff() throws Exception {
        add(1, "拍攝", 14, 17, 35);
        Features.set(app, Features.TRAVEL, false);
        show(1, 10);
        assertTrue(rect(block("拍攝"), "wayRect").isEmpty());
        assertEquals(14 * 60, number(block("拍攝"), "wayStart"), 0.1f);
    }

    // ---- Helpers

    private CalendarEvent add(long id, String title, double from, double to, int travel) {
        long midnight = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        CalendarEvent ev = FakeCalendar.add(id, title, "", midnight + (long) (from * 3_600_000),
                midnight + (long) (to * 3_600_000));
        FakeCalendar.ROWS.get(id).put(Events.EVENT_COLOR, 0xFF0B8043);
        if (travel > 0) TravelTime.set(app, "G:" + id, new TravelTime(travel, "台中車站", 0, 15), "");
        return ev;
    }

    private List<CalendarEvent> all() {
        return CalendarDataRepository.loadEventsInRange(app, day, day.plusDays(3), new HashSet<>());
    }

    private CalendarEvent load(long id) {
        for (CalendarEvent ev : all()) if (ev.eventId == id) return ev;
        throw new AssertionError("no event " + id);
    }

    private void show(int days, int firstHour) {
        AppPrefs.setTimelineViewport(app, days == 1, 60f, firstHour * 60);
        view = new MultiDayTimelineView(app);
        view.setListener(new MultiDayTimelineView.Listener() {
            @Override
            public void onEventClicked(CalendarEvent event) {
                tapped.add(event);
            }

            @Override
            public void onDayHeaderClicked(LocalDate date) {
            }

            @Override
            public void onEmptySlotClicked(LocalDate date, int minute) {
            }

            @Override
            public void onSwipePeriod(int days) {
            }
        });
        view.measure(View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 411, 800);
        view.setData(day, days, AppTheme.of(app), all());
        idle();
        drawn = Bitmap.createBitmap(411, 800, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(drawn));
    }

    private void tap(float x, float y) {
        long at = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, y, 0);
        view.dispatchTouchEvent(down);
        MotionEvent up = MotionEvent.obtain(at, at + 40, MotionEvent.ACTION_UP, x, y, 0);
        view.dispatchTouchEvent(up);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    /** The first piece on the days that are shown. */
    private Object block(String title) throws Exception {
        return blocks(title).get(0);
    }

    /** By day. */
    private List<Object> blocks(String title) throws Exception {
        TreeMap<Integer, Object> found = new TreeMap<>();
        for (Object b : (List<?>) field(view, "timedBlocks")) {
            int col = (Integer) field(b, "col");
            if (col >= 0 && col < 7 && ((CalendarEvent) field(b, "event")).title.equals(title)) found.put(col, b);
        }
        return new ArrayList<>(found.values());
    }

    private String text(Object block, float width, float height) throws Exception {
        java.lang.reflect.Method m = MultiDayTimelineView.class.getDeclaredMethod("wayText", block.getClass(),
                float.class, float.class);
        m.setAccessible(true);
        return (String) m.invoke(view, block, width, height);
    }

    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static float number(Object o, String name) throws Exception {
        return (Float) field(o, name);
    }

    private static boolean flag(Object o, String name) throws Exception {
        return (Boolean) field(o, name);
    }

    private static RectF rect(Object o, String name) throws Exception {
        return (RectF) field(o, name);
    }
}
