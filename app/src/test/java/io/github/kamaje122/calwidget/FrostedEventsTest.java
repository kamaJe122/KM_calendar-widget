package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.os.Looper;
import android.provider.CalendarContract.Events;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.function.Predicate;

/** A single event in gold: Google gets the closest color it has, this phone shows gold. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp-420dpi", instrumentedPackages = "io.github.kamaje122.calwidget")
public class FrostedEventsTest {

    private static final int GRAY = 0xFF616161; // the calendar
    private static final int CHAMPAGNE = 0xFFE3CDA4;
    private final LocalDate day = LocalDate.now().plusDays(2);
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
    }

    private long at(int hour) {
        return day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private List<CalendarDataRepository.EventColorOption> choices() {
        return CalendarDataRepository.loadEventColorOptions(app, FakeCalendar.ACCOUNT, "com.google");
    }

    private long create(int color) {
        return CalendarDataRepository.insertSystemEvent(app, 1, "拍攝", "", "", false, day, day, at(9), at(10),
                EventWriter.pickColor(choices(), color));
    }

    private boolean change(long id, int scope, int color) {
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(app, id);
        return CalendarDataRepository.updateSystemEvent(app, meta, scope, 1, at(9), false, "拍攝", "", "", false,
                day, day, at(9), at(10), EventWriter.pickColor(choices(), color)) >= 0;
    }

    /** The color on the screen; the list widget and the editor must agree. */
    private int shown(long id) {
        CalendarEvent ev = load(id);
        for (CalendarWidgetProvider.Event w : CalendarWidgetProvider.loadEvents(
                app, 1, day, ZoneId.systemDefault(), false)) {
            if (w.eventId == id) assertEquals("widget", ev.color, w.color);
        }
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(app, id);
        if (meta.hasCustomColor) assertEquals("editor", ev.color, meta.eventColor);
        else assertEquals("editor", ev.color, meta.calendarColor);
        return ev.color;
    }

    private CalendarEvent load(long id) {
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(app, day, day, new HashSet<>())) {
            if (ev.eventId == id) return ev;
        }
        throw new AssertionError("no event " + id);
    }

    private static String sent(long id) {
        String key = FakeCalendar.ROWS.get(id).getAsString(Events.EVENT_COLOR_KEY);
        Integer color = FakeCalendar.ROWS.get(id).getAsInteger(Events.EVENT_COLOR);
        assertEquals("the color belongs to the key", key == null ? null : (Integer) FakeCalendar.COLORS[
                Integer.parseInt(key)], color);
        return key;
    }

    @Test
    public void everyFrostedColorStaysOnThisPhone() {
        for (CalendarDataRepository.EventColorOption o : CalendarDataRepository.frostedChoices()) {
            long id = create(o.color);
            assertEquals(o.name, FrostedColor.googleKey(o.color), sent(id));
            assertEquals(o.name, o.color, shown(id));
        }
        assertEquals("other events stay as they are", FakeCalendar.COLORS[5], shown(create(FakeCalendar.COLORS[5])));
        assertEquals(GRAY, shown(create(0)));
    }

    @Test
    public void aColorChosenLaterReplacesGold() {
        long id = create(FrostedColor.GOLD);
        FakeCalendar.colorFromGoogle(id, "11");
        assertEquals("changed on another device", FakeCalendar.COLORS[11], shown(id));
        FakeCalendar.colorFromGoogle(id, null);
        assertEquals("taken away on another device", GRAY, shown(id));

        assertTrue(change(id, CalendarDataRepository.EDIT_SCOPE_SINGLE, FrostedColor.GOLD));
        assertEquals(FrostedColor.GOLD, shown(id));
        assertTrue(change(id, CalendarDataRepository.EDIT_SCOPE_SINGLE, CHAMPAGNE));
        assertEquals("same color for Google", CHAMPAGNE, shown(id));
        assertTrue(change(id, CalendarDataRepository.EDIT_SCOPE_SINGLE, FakeCalendar.COLORS[5]));
        assertEquals("the yellow that stood in for gold", FakeCalendar.COLORS[5], shown(id));
        assertTrue(change(id, CalendarDataRepository.EDIT_SCOPE_SINGLE, 0));
        assertEquals(GRAY, shown(id));
        assertNull(sent(id));
    }

    @Test
    public void draggingKeepsGold() {
        long id = create(FrostedColor.GOLD);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(app, id);
        assertEquals(id, CalendarDialogs.moveSystemEvent(activity, load(id), meta,
                CalendarDataRepository.EDIT_SCOPE_SINGLE, false, day, day, at(14), at(15)));
        assertEquals(at(14), load(id).beginMillis);
        assertEquals("5", sent(id));
        assertEquals(FrostedColor.GOLD, shown(id));
    }

    @Test
    public void changedOccurrencesFollowTheirSeries() {
        long series = create(FrostedColor.GOLD);
        FakeCalendar.ROWS.get(series).put(Events.RRULE, "FREQ=DAILY");
        FakeCalendar.add(50, "拍攝", "", at(11), at(12));
        FakeCalendar.ROWS.get(50L).put(Events.ORIGINAL_ID, String.valueOf(series));
        FakeCalendar.colorFromGoogle(50, "5");
        assertEquals("changed on another device", FrostedColor.GOLD, shown(50));
        assertTrue(change(50, CalendarDataRepository.EDIT_SCOPE_SINGLE, FakeCalendar.COLORS[5]));
        assertEquals(FakeCalendar.COLORS[5], shown(50));
        assertEquals(FrostedColor.GOLD, shown(series));

        // One occurrence of a series gets a row of its own.
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(app, series);
        long one = CalendarDataRepository.updateSystemEvent(app, meta, CalendarDataRepository.EDIT_SCOPE_SINGLE, 1,
                at(9), false, "拍攝", "", "", false, day, day, at(9), at(10), EventWriter.pickColor(choices(), CHAMPAGNE));
        assertTrue(one > 0 && one != series);
        assertEquals(CHAMPAGNE, shown(one));
        assertEquals(FrostedColor.GOLD, shown(series));

        assertTrue("from the changed one, for all", change(50, CalendarDataRepository.EDIT_SCOPE_ALL, 0xFF8C2F45));
        assertEquals(0xFF8C2F45, shown(50));
        assertEquals(0xFF8C2F45, shown(series));
    }

    @Test
    public void onlyEventsOfferGold() {
        for (CalendarDataRepository.EventColorOption o : CalendarDataRepository.plainEventColors()) {
            assertFalse(o.name, FrostedColor.is(o.color));
        }
        List<CalendarDataRepository.EventColorOption> google = choices();
        assertEquals(20, google.size());
        assertEquals("5", google.get(3).colorKey);
        assertEquals("a color of Google keeps its own option", google.get(3),
                CalendarDataRepository.findColor(google, "5", FakeCalendar.COLORS[5], ""));
        assertEquals(FrostedColor.GOLD, CalendarDataRepository.findColor(google, "5", FrostedColor.GOLD, "").color);
        // To a calendar without such keys and back again.
        List<CalendarDataRepository.EventColorOption> local = CalendarDataRepository.loadEventColorOptions(app, "", "");
        CalendarDataRepository.EventColorOption o = CalendarDataRepository.findColor(local, "5", CHAMPAGNE, "香檳金");
        assertEquals("香檳金", o.name);
        assertEquals("", o.colorKey);
    }

    @Test
    public void choosingGoldInTheEditor() {
        long id = create(0);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        View sheet = open(activity, id);
        assertNull("nothing to explain yet", text(sheet, t -> t.contains("Google 沒有這個顏色")));
        find(sheet, v -> "金色".contentEquals(String.valueOf(v.getContentDescription()))).performClick();
        assertNotNull(text(sheet, t -> t.startsWith("活動顏色：金色")));
        assertNotNull(text(sheet, t -> t.contains("在 Google 日曆上會是香蕉黃")));
        text(sheet, t -> t.equals("儲存")).performClick();
        idle();
        assertEquals("5", sent(id));
        assertEquals(FrostedColor.GOLD, shown(id));

        // The list behind the label has the same colors.
        sheet = open(activity, id);
        assertNotNull(text(sheet, t -> t.startsWith("活動顏色：金色")));
        text(sheet, t -> t.startsWith("活動顏色：")).performClick();
        idle();
        find(ShadowDialog.getLatestDialog().getWindow().getDecorView(),
                v -> "玫瑰金".contentEquals(String.valueOf(v.getContentDescription()))).performClick();
        assertNotNull(text(sheet, t -> t.startsWith("活動顏色：玫瑰金")));
        text(sheet, t -> t.equals("儲存")).performClick();
        idle();
        assertEquals("4", sent(id));
        assertEquals(0xFFD9A08B, shown(id));
    }

    private View open(Activity activity, long id) {
        CalendarDialogs.showEventDetailDialog(activity, load(id), AppTheme.of(activity), new CalendarDialogs.Callbacks() {
            @Override
            public void onJumpToDateAndView(LocalDate date, int view) {
            }

            @Override
            public void onEventsMutated() {
            }

            @Override
            public void onRequestWritePermission() {
                throw new AssertionError("may write already");
            }
        });
        idle();
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    static View text(View root, Predicate<String> wanted) {
        return find(root, v -> v instanceof TextView && v.getVisibility() == View.VISIBLE
                && wanted.test(((TextView) v).getText().toString()));
    }

    static View find(View v, Predicate<View> wanted) {
        if (wanted.test(v)) return v;
        for (int i = 0; v instanceof ViewGroup && i < ((ViewGroup) v).getChildCount(); i++) {
            View found = find(((ViewGroup) v).getChildAt(i), wanted);
            if (found != null) return found;
        }
        return null;
    }
}
