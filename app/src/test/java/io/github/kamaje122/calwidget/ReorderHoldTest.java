package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.List;

/** A calendar is only moved after a long press; a finger that just passes by scrolls the list. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class ReorderHoldTest {

    /** Where the finger goes down: the grip, and the name of the calendar. */
    private static final int GRIP = 18;
    private static final int NAME = 120;
    private Application app;
    private ActivityController<Activity> controller;
    private Activity activity;
    private ScrollView scroll;
    private LinearLayout list;
    private int ticked;
    private long downAt;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        for (int i = 2; i <= 30; i++) FakeCalendar.addCalendar(i, "日曆 " + i, FakeCalendar.ACCOUNT);
        controller = Robolectric.buildActivity(Activity.class).setup();
        activity = controller.get();
        scroll = new ScrollView(activity);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        activity.setContentView(scroll);
        ReorderableCalendarList.populate(activity, list, scroll, AppTheme.of(activity), new Ticks());
        wait(100);
        assertTrue("the list can be scrolled", scroll.canScrollVertically(1));
    }

    @After
    public void tearDown() {
        controller.pause().stop().destroy();
    }

    @Test
    public void aSwipeOverTheGripOnlyScrolls() {
        List<String> before = order();
        swipe(GRIP, 0);
        assertEquals(before, order());
        assertTrue("scrolled", scroll.getScrollY() > 0);
    }

    @Test
    public void aShortRestIsNotEnough() {
        List<String> before = order();
        for (int x : new int[]{GRIP, NAME}) {
            scroll.scrollTo(0, 0);
            swipe(x, 450);
            assertEquals("at " + x, before, order());
            assertTrue("scrolled at " + x, scroll.getScrollY() > 0);
        }
    }

    @Test
    public void afterALongPressTheRowMoves() {
        for (int x : new int[]{GRIP, NAME}) {
            String moved = order().get(6);
            swipe(x, 550);
            assertEquals("at " + x, moved, order().get(4));
            assertEquals("the list stays", 0, scroll.getScrollY());
        }
    }

    @Test
    public void aFingerThatTremblesStillCountsAsResting() {
        String moved = order().get(6);
        float y = middleOf(6);
        touch(MotionEvent.ACTION_DOWN, GRIP, y);
        wait(200);
        touch(MotionEvent.ACTION_MOVE, GRIP, y + dp(4));
        wait(350);
        moveUpTwoRows(GRIP, y);
        assertEquals(moved, order().get(4));
    }

    @Test
    public void aTapStillTicks() {
        float y = middleOf(6);
        touch(MotionEvent.ACTION_DOWN, NAME, y);
        wait(80);
        touch(MotionEvent.ACTION_UP, NAME, y);
        wait(500);
        assertEquals(1, ticked);
    }

    // ---- Helpers

    private final class Ticks implements ReorderableCalendarList.Callbacks {
        @Override public boolean isRowChecked(ReorderableCalendarList.CalendarRow row) { return true; }
        @Override public void onRowCheckedChanged(ReorderableCalendarList.CalendarRow row, boolean on) { ticked++; }
        @Override public void onGroupCheckedChanged(List<ReorderableCalendarList.CalendarRow> rows, boolean on) { }
        @Override public void onOrderChanged() { }
        @Override public void onCalendarColorClick(ReorderableCalendarList.CalendarRow row) { }
        @Override public void onNotionGroupColorClick(
                String key, String title, List<ReorderableCalendarList.CalendarRow> rows) { }
        @Override public void onNotionRemoveClick(ReorderableCalendarList.CalendarRow row) { }
    }

    private List<String> order() {
        return AppPrefs.getCalendarOrder(app);
    }

    private float dp(float v) {
        return v * activity.getResources().getDisplayMetrics().density;
    }

    private static void wait(int ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private float middleOf(int row) {
        View v = list.getChildAt(row);
        return v.getTop() + v.getHeight() / 2f - scroll.getScrollY();
    }

    /** The finger rests on the seventh row and then goes up by two rows. */
    private void swipe(int x, int restMs) {
        float y = middleOf(6);
        touch(MotionEvent.ACTION_DOWN, x, y);
        wait(restMs);
        moveUpTwoRows(x, y);
    }

    private void moveUpTwoRows(int x, float from) {
        float way = 1.1f * (list.getChildAt(4).getTop() - list.getChildAt(6).getTop()); // past its middle
        for (int i = 1; i <= 10; i++) {
            wait(16);
            touch(MotionEvent.ACTION_MOVE, x, from + way * i / 10f);
        }
        wait(100); // resting before it is lifted: no fling
        touch(MotionEvent.ACTION_MOVE, x, from + way);
        touch(MotionEvent.ACTION_UP, x, from + way);
        wait(1000);
    }

    private void touch(int action, int xDp, float y) {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) downAt = now;
        MotionEvent e = MotionEvent.obtain(downAt, now, action, dp(xDp), y, 0);
        scroll.dispatchTouchEvent(e);
        e.recycle();
    }
}
