package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Looper;
import android.provider.CalendarContract;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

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
import org.robolectric.shadows.ShadowAppWidgetManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Slow work stays off the thread that draws the screen, and the drawer still shows everything that is new. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp", instrumentedPackages = "io.github.kamaje122.calwidget")
public class SmoothTest {

    private static final String[] NAMES = {"工作", "家庭", "健身", "社團"};
    private Application app;
    private ActivityController<MainActivity> controller;
    private MainActivity main;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        for (int i = 1; i < NAMES.length; i++) FakeCalendar.addCalendar(i + 1, NAMES[i], FakeCalendar.ACCOUNT);
        FakeCalendar.add(7, "開會", "", System.currentTimeMillis(), System.currentTimeMillis() + 3_600_000L);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        main = controller.get();
        settle();
    }

    @After
    public void tearDown() {
        controller.pause().stop().destroy();
        settle();
        NotionManager.clearAccount(app);
    }

    /** Lets the other threads and what they post come to an end. */
    private static void settle() {
        try {
            for (int i = 0; i < 40; i++) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
                Thread.sleep(5);
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static View find(View in, String text) {
        if (in instanceof TextView && text.contentEquals(((TextView) in).getText())) return in;
        if (!(in instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) in).getChildCount(); i++) {
            View found = find(((ViewGroup) in).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private View text(String text) {
        return find(main.getWindow().getDecorView(), text);
    }

    /** The row of a calendar in the drawer. */
    private ViewGroup row(String calendar) {
        return (ViewGroup) text(calendar).getParent().getParent();
    }

    private CheckBox box(String calendar) {
        ViewGroup row = row(calendar);
        return (CheckBox) row.getChildAt(row.getChildCount() - 1);
    }

    private List<String> namesFromTop() {
        ViewGroup list = (ViewGroup) row(NAMES[0]).getParent();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            for (String name : NAMES) if (find(list.getChildAt(i), name) != null) out.add(name);
        }
        return out;
    }

    @Test
    public void nothingIsReadOnTheScreenThread() {
        ShadowAppWidgetManager widgets = Shadows.shadowOf(AppWidgetManager.getInstance(app));
        int month = widgets.createWidget(MonthGridWidgetProvider.class, R.layout.widget_month_grid);
        View before = widgets.getViewFor(month);
        FakeCalendar.READ_ON_SCREEN_THREAD.clear();

        app.getContentResolver().notifyChange(CalendarContract.CONTENT_URI, null);
        for (int i = 0; i < 2; i++) {
            app.sendBroadcast(new Intent(Intent.ACTION_PROVIDER_CHANGED).setPackage(app.getPackageName()));
            new MonthGridWidgetProvider().onReceive(app, new Intent(Intent.ACTION_PROVIDER_CHANGED));
            new CalendarWidgetProvider().onReceive(app, new Intent(Intent.ACTION_PROVIDER_CHANGED));
        }
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        settle();
        controller.pause();
        controller.resume();
        settle();
        for (String view : new String[]{"3 天", "天", "時間表", "週", "月"}) {
            text(view).performClick();
            settle();
        }
        assertEquals(List.of(), FakeCalendar.READ_ON_SCREEN_THREAD);
        assertNotNull(before);
        assertNotNull("the widget was still drawn", widgets.getViewFor(month).findViewById(R.id.mg_row_0));
    }

    @Test
    public void rowsStayWhenNothingChanged_andOnlyTheChangedOneIsNew() {
        View work = row("工作");
        View family = row("家庭");
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        controller.pause();
        controller.resume();
        settle();
        assertSame(work, row("工作"));

        FakeCalendar.addCalendar(2, "家人", FakeCalendar.ACCOUNT);
        AppPrefs.setCalendarColor(app, 3, 0xFFD50000);
        View sport = row("健身");
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        settle();
        assertSame(work, row("工作"));
        assertNull(text("家庭"));
        assertNotSame(family, row("家人"));
        assertNotSame("another color", sport, row("健身"));
    }

    @Test
    public void ticksFromElsewhereArrive_andOwnTicksKeepTheRow() {
        View work = row("工作");
        assertTrue(box("工作").isChecked());
        box("工作").setChecked(false);
        assertTrue(AppPrefs.getAppHiddenCalendars(app).contains("1"));
        settle();
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        settle();
        assertSame(work, row("工作"));
        assertFalse(box("工作").isChecked());

        AppPrefs.setAppCalendarHidden(app, "1", false); // in the settings
        controller.pause();
        controller.resume();
        settle();
        assertTrue(box("工作").isChecked());
        assertTrue(box("家庭").isChecked());
    }

    @Test
    public void theDrawerIsCompleteWhenItOpens() {
        ActivityController<MainActivity> second = Robolectric.buildActivity(MainActivity.class).create().start().resume();
        main = second.get(); // nothing that was put off has run yet
        SlideDrawerLayout drawer = (SlideDrawerLayout) ((ViewGroup) main.findViewById(android.R.id.content)).getChildAt(0);
        drawer.openDrawer();
        assertEquals(Arrays.asList(NAMES), namesFromTop());
        settle();
        assertTrue(drawer.isDrawerInView());
        assertEquals(Arrays.asList(NAMES), namesFromTop());
        second.pause().stop().destroy();
    }

    @Test
    public void anOrderFromElsewhereArrives_andAnOldReadDoesNotUndoIt() {
        List<String> turned = List.of("4", "3", "2", "1");
        ReorderableCalendarList.Content old = ReorderableCalendarList.read(app);
        android.widget.LinearLayout box = new android.widget.LinearLayout(main);
        ReorderableCalendarList.Live list = ReorderableCalendarList.live(main, box, null, AppTheme.of(main), null);
        AppPrefs.setCalendarOrder(app, turned);
        assertFalse(list.show(old, () -> { }));
        assertEquals(turned, AppPrefs.getCalendarOrder(app));
        assertTrue(list.show(ReorderableCalendarList.read(app), () -> { }));
        int steps = 0;
        while (list.step()) steps++;
        assertEquals(4, steps);

        CalendarSyncEngine.notifyExternalCloudPullApplied();
        settle();
        assertEquals(List.of("社團", "健身", "家庭", "工作"), namesFromTop());
        assertEquals(turned, AppPrefs.getCalendarOrder(app));
    }

    @Test
    public void aGroupFoldsAndTicksWithoutTouchingTheOthers() {
        NotionManager.saveToken(app, "ntn_test");
        List<NotionManager.NotionSource> sources = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            sources.add(new NotionManager.NotionSource("list" + i, FakeNotion.DATABASE, FakeNotion.DATABASE, "v" + i,
                    "calendar", "清單" + i, "清單" + i, "", FakeNotion.DATE, "日期", "date", "", "", i, false));
        }
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace(
                "測試", sources, new ArrayList<>(), new ArrayList<>(), ""));
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        settle();
        View work = row("工作");
        ArrayList<View> found = new ArrayList<>();
        ((View) work.getParent()).findViewsWithText(found, "清單0", View.FIND_VIEWS_WITH_TEXT);
        String first = ((TextView) found.get(1)).getText().toString(); // the first one is the title of the group
        assertNotNull(text(first));

        text("▾ 收合").performClick();
        assertNull(text(first));
        assertSame(work, row("工作"));
        text("▸ 展開").performClick();
        assertNotNull(text(first));
        assertEquals(5 + 3, ((ViewGroup) work.getParent()).getChildCount());

        ViewGroup header = (ViewGroup) text("▾ 收合").getParent();
        CheckBox all = (CheckBox) header.getChildAt(header.getChildCount() - 1);
        assertTrue(all.isChecked());
        all.performClick();
        assertTrue(AppPrefs.getAppHiddenCalendars(app).containsAll(List.of("list0", "list1", "list2")));
        assertFalse(box(first).isChecked());
        assertSame(work, row("工作"));
        settle();
        assertFalse(box(first).isChecked());
    }
}
