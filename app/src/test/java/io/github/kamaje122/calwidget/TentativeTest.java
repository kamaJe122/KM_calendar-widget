package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Application;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.CalendarContract.Events;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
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

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 「暫定」: events whose time is not settled, alone or as several candidates of one form. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class TentativeTest {

    private static final String PAGE = "22222222-2222-2222-2222-222222222222";
    private final LocalDate day = LocalDate.now().plusDays(1);
    private Application app;
    private Activity activity;
    private FakeNotion notion;
    private int changes;

    private final CalendarDialogs.Callbacks callbacks = new CalendarDialogs.Callbacks() {
        @Override
        public void onJumpToDateAndView(LocalDate date, int view) {
        }

        @Override
        public void onEventsMutated() {
            changes++;
        }

        @Override
        public void onRequestWritePermission() {
            throw new AssertionError("may write already");
        }
    };

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT);
    }

    @After
    public void tearDown() {
        UndoDelete.flush();
        waitFor(50);
        if (notion == null) return;
        NotionManager.clearAccount(app);
        notion.close();
    }

    // ===================== The mark =====================

    @Test
    public void knowsTheMarkHoweverItWasTyped() {
        for (String s : new String[]{"開會(暫定)", "開會（暫定）", "開會 (暫定)", "開會( 暫定 )", "(暫定)開會", "（暫定） 開會"}) {
            assertTrue(s, Tentative.has(s));
            assertEquals(s, "開會", Tentative.strip(s));
            assertEquals(s, "開會(暫定)", Tentative.add(s));
        }
        assertEquals("開會 二樓", Tentative.strip("開會 (暫定) 二樓"));
        for (String s : new String[]{"暫定開會", "開會", "(暫定版)開會", "", null}) assertFalse(Tentative.has(s));
        assertEquals("暫定開會", Tentative.strip("暫定開會"));
        assertEquals("", Tentative.strip("(暫定)"));
        assertEquals("開會\n(暫定)", Tentative.onOwnLine("開會(暫定)"));
        assertEquals("(暫定)開會", Tentative.onOwnLine("(暫定)開會"));
    }

    @Test
    public void onlyTimesOfOneFormBelongTogether() {
        for (int i = 1; i <= 4; i++) add(i, "拍攝(暫定)", "一號棚", i - 1, 14, 17);
        add(5, "剪輯", "", 0, 9, 10);
        group(3, 1, 2);
        assertEquals("1／3 2／3 3／3 - -", numbers(1, 2, 3, 4, 5));
        assertTrue("the same name, made on its own", event(4).tentative);
        assertFalse(event(5).tentative);
        // One of them is settled somewhere else.
        FakeCalendar.ROWS.get(2L).put(Events.TITLE, "拍攝");
        assertEquals("1／2 - 2／2 - -", numbers(1, 2, 3, 4, 5));
        FakeCalendar.ROWS.remove(3L);
        assertEquals("the last one left is an event like any other", "- - -", numbers(1, 2, 4));

        Features.set(app, Features.TENTATIVE, false);
        assertFalse(event(1).tentative);
    }

    // ===================== Several times in one form =====================

    @Test
    public void everythingIsTypedOnce_andEveryTimeHasIt() {
        start();
        add(1, "拍攝(暫定)", "別的地方", 5, 9, 10);
        View form = newEvent();
        type(form, "新增標題", "拍攝");
        type(form, "新增位置", "一號棚");
        type(form, "新增說明", "帶腳架");
        press(form, "暫定");
        more(form);
        more(form);
        more(form);
        press(form, "拿掉第 4 個時間");
        assertNotNull(text(form, "確定後才會響"));
        for (String field : new String[]{"車程時間", "鬧鐘", "重要行程", "只看頭尾", "全天"}) {
            assertNotNull(field, FrostedEventsTest.text(form, t -> t.startsWith(field)));
        }
        press(form, "儲存");
        until(() -> FakeCalendar.ROWS.size() == 4 && changes > 0);
        for (int i = 0; i < 3; i++) {
            ContentValues row = FakeCalendar.ROWS.get(2L + i);
            assertEquals("拍攝(暫定)", row.getAsString(Events.TITLE));
            assertEquals("一號棚", row.getAsString(Events.EVENT_LOCATION));
            assertEquals("帶腳架", row.getAsString(Events.DESCRIPTION));
            assertEquals(at(i, 14), (long) row.getAsLong(Events.DTSTART));
            assertEquals(at(i, 15), (long) row.getAsLong(Events.DTEND));
        }
        assertEquals("1／3 2／3 3／3 -", numbers(2, 3, 4, 1));
        assertTrue("Google does not ring for any of them", FakeCalendar.REMINDERS.isEmpty());
        assertEquals(Collections.singletonList(10), Tentative.held(app, "G:3"));
    }

    @Test
    public void aSingleTimeWorksAsWell() {
        start();
        View form = newEvent();
        type(form, "新增標題", "開會");
        press(form, "暫定");
        press(form, "儲存");
        until(() -> changes > 0);
        assertEquals("開會(暫定)", title(1));
        assertEquals("-", numbers(1));
        assertTrue(FakeCalendar.REMINDERS.isEmpty());
        assertEquals(Collections.singletonList(10), Tentative.held(app, "G:1"));
    }

    @Test
    public void theMarkCanBeTypedInsteadOfUsingTheSwitch() {
        start();
        View form = newEvent();
        type(form, "新增標題", "開會（暫定）");
        assertNotNull(text(form, "＋ 再加一個時間"));
        assertNull("not twice", text(form, "(暫定)"));
        press(form, "暫定");
        assertEquals("switched off again", "開會", field(form, "新增標題").getText().toString());
        assertNull(text(form, "＋ 再加一個時間"));
        press(form, "暫定");
        assertNotNull(text(form, "(暫定)"));
        press(form, "儲存");
        until(() -> changes > 0);
        assertEquals("開會(暫定)", title(1));
    }

    @Test
    public void twoEqualTimesAreNotSaved() {
        start();
        TentativeBox.Slot[] time = {new TentativeBox.Slot(day.atTime(14, 0), day.atTime(15, 0))};
        TentativeBox[] shown = new TentativeBox[1];
        TentativeBox box = shown[0] = new TentativeBox(activity, AppTheme.of(activity), false, true,
                Collections.emptyList(), form(time, shown));
        box.refresh();
        activity.setContentView(box.view);
        more(box.view);
        assertFalse(box.hasTwins(false));
        assertEquals(day.plusDays(1).atTime(14, 0), box.added().get(0).start);
        box.added().get(0).startOn(day);
        assertTrue(box.hasTwins(false));
        box.added().get(0).startAt(java.time.LocalTime.of(23, 30));
        assertEquals("past midnight", day.plusDays(1).atTime(0, 30), box.added().get(0).end);
        assertFalse(box.hasTwins(false));
        box.added().get(0).endAt(java.time.LocalTime.of(23, 0));
        assertEquals(day.plusDays(1).atTime(23, 0), box.added().get(0).end);
        box.added().get(0).endOn(day.minusDays(3), false);
        assertEquals("never before it begins", day.plusDays(1).atTime(0, 30), box.added().get(0).end);
        for (int i = 0; i < 20; i++) {
            if (text(box.view, "＋ 再加一個時間") != null) more(box.view);
        }
        assertEquals(Tentative.MAX_CANDIDATES, box.added().size() + 1);
    }

    // ===================== Settling =====================

    @Test
    public void takesOnlyItsOwnGroupAway() {
        start();
        for (int i = 1; i <= 5; i++) add(i, "拍攝(暫定)", "一號棚", i - 1, 14, 17);
        FakeCalendar.ROWS.get(2L).put(Events.DESCRIPTION, "帶腳架");
        FakeCalendar.ROWS.get(2L).put(Events.EVENT_COLOR, 0xFF33B679);
        add(6, "吃飯(暫定)", "", 1, 18, 19);
        group(1, 2, 3);
        group(4, 5);
        for (long id = 1; id <= 6; id++) Tentative.hold(app, "G:" + id, Arrays.asList(10, 60));
        TravelTime way = new TravelTime(35, "家", 0, 15);
        TravelTime.set(app, "G:2", way, "一號棚");
        View form = open(2);
        assertNotNull(text(form, "同一組的 " + shortDay(0) + "、" + shortDay(2)));
        press(form, "就選這個時間");
        until(() -> title(2).equals("拍攝"));
        assertEquals("gone from the screen at once", "2 4 5 6", shown());
        assertEquals("but not deleted yet", 6, FakeCalendar.ROWS.size());
        assertEquals("已變成正式行程，另外 2 個已刪除", message());
        ContentValues row = FakeCalendar.ROWS.get(2L);
        assertEquals("一號棚", row.getAsString(Events.EVENT_LOCATION));
        assertEquals("帶腳架", row.getAsString(Events.DESCRIPTION));
        assertEquals(at(1, 14), (long) row.getAsLong(Events.DTSTART));
        assertEquals(at(1, 17), (long) row.getAsLong(Events.DTEND));
        assertEquals(way, event(2).way);
        assertFalse(event(2).tentative);
        assertEquals("rings from now on", Arrays.asList(10, 60), FakeCalendar.REMINDERS.get(2L));

        later();
        until(() -> FakeCalendar.ROWS.size() == 4);
        assertEquals("[2, 4, 5, 6]", FakeCalendar.ROWS.keySet().toString());
        assertEquals("another group and a single one", "- 1／2 2／2 -", numbers(2, 4, 5, 6));
        assertEquals("拍攝(暫定)", title(4));
        assertEquals("吃飯(暫定)", title(6));
        assertEquals("", Tentative.groupOf(app, "G:2"));
        assertEquals("only the settled one", "[2]", FakeCalendar.REMINDERS.keySet().toString());
    }

    @Test
    public void canBeTakenBack() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "拍攝(暫定)", "一號棚", i - 1, 14, 17);
        group(1, 2, 3);
        for (long id = 1; id <= 3; id++) Tentative.hold(app, "G:" + id, Collections.singletonList(30));
        press(open(1), "就選這個時間");
        until(() -> title(1).equals("拍攝") && FakeCalendar.REMINDERS.containsKey(1L));
        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        until(() -> title(1).equals("拍攝(暫定)") && FakeCalendar.REMINDERS.isEmpty());
        later();
        waitFor(50);
        assertEquals("1／3 2／3 3／3", numbers(1, 2, 3));
        assertEquals(Collections.singletonList(30), Tentative.held(app, "G:1"));
    }

    @Test
    public void changesInTheFormAreSavedWithIt() {
        start();
        add(1, "拍攝(暫定)", "一號棚", 0, 14, 17);
        add(2, "拍攝(暫定)", "一號棚", 1, 14, 17);
        group(1, 2);
        View form = open(1);
        type(form, "新增位置", "二號棚");
        press(form, "就選這個時間");
        confirmClash();
        until(() -> title(1).equals("拍攝"));
        assertEquals("二號棚", FakeCalendar.ROWS.get(1L).getAsString(Events.EVENT_LOCATION));
        later();
        until(() -> FakeCalendar.ROWS.size() == 1);
    }

    @Test
    public void oneTapSettlesASingleOne() {
        start();
        add(1, "吃飯（暫定）", "巷口", 0, 12, 13);
        add(2, "吃飯(暫定)", "", 1, 12, 13);
        TentativeActions.settleNow(activity, event(1), () -> {
            throw new AssertionError("nothing to ask");
        }, callbacks);
        until(() -> title(1).equals("吃飯"));
        until(() -> changes > 0);
        assertEquals("已變成正式行程", message());
        assertEquals("巷口", FakeCalendar.ROWS.get(1L).getAsString(Events.EVENT_LOCATION));
        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        until(() -> title(1).equals("吃飯（暫定）"));
        TentativeActions.settleNow(activity, event(1), () -> {
        }, callbacks);
        until(() -> title(1).equals("吃飯"));
        later();
        waitFor(50);
        assertEquals("the other one is not touched", "吃飯(暫定)", title(2));
        assertEquals(2, FakeCalendar.ROWS.size());
    }

    @Test
    public void oneOfSeveralIsOpenedFirst() {
        start();
        add(1, "拍攝(暫定)", "", 0, 14, 17);
        add(2, "拍攝(暫定)", "", 1, 14, 17);
        group(1, 2);
        boolean[] opened = {false};
        TentativeActions.settleNow(activity, event(1), () -> opened[0] = true, callbacks);
        waitFor(50);
        assertTrue(opened[0]);
        assertEquals(0, FakeCalendar.WRITES.get());
    }

    @Test
    public void switchedOffForOne_theOthersStay() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "拍攝(暫定)", "", i - 1, 14, 17);
        group(1, 2, 3);
        Tentative.hold(app, "G:1", Collections.singletonList(30));
        Tentative.hold(app, "G:2", Collections.singletonList(30));
        View form = open(1);
        press(form, "暫定");
        assertNotNull(text(form, "只有這一個變成正式行程，其他候選會留著"));
        assertNull(text(form, "就選這個時間"));
        press(form, "儲存");
        until(() -> title(1).equals("拍攝"));
        later();
        waitFor(50);
        assertEquals("- 1／2 2／2", numbers(1, 2, 3));
        assertEquals(Collections.singletonList(30), FakeCalendar.REMINDERS.get(1L));
        assertNull(FakeCalendar.REMINDERS.get(2L));
    }

    // ===================== Settling several at once =====================

    @Test
    public void severalAreSettledAtOnce_theRestGoes() {
        start();
        for (int i = 1; i <= 5; i++) add(i, "健身(暫定)", "健身房", i - 1, 18, 19);
        FakeCalendar.ROWS.get(3L).put(Events.DESCRIPTION, "帶毛巾");
        group(1, 2, 3, 4);
        for (long id = 1; id <= 5; id++) Tentative.hold(app, "G:" + id, Collections.singletonList(30));
        View form = open(2);
        assertNotNull(text(form, "就選這個時間"));
        tick(form, 1);
        tick(form, 3);
        assertNotNull(text(form, shortDay(0) + "、" + shortDay(1) + "、" + shortDay(2)));
        assertNotNull(text(form, "同一組的 " + shortDay(3)));
        press(form, "確定這 3 個時間");
        until(() -> changes > 0);
        assertEquals("3 個已變成正式行程，另外 1 個已刪除", message());
        assertEquals("gone from the screen at once", "1 2 3 5", shown());
        assertEquals("but not deleted yet", 5, FakeCalendar.ROWS.size());
        for (long id = 1; id <= 3; id++) {
            assertEquals("健身", title(id));
            assertEquals(at((int) id - 1, 18), (long) FakeCalendar.ROWS.get(id).getAsLong(Events.DTSTART));
            assertEquals("rings from now on", Collections.singletonList(30), FakeCalendar.REMINDERS.get(id));
        }
        assertEquals("帶毛巾", FakeCalendar.ROWS.get(3L).getAsString(Events.DESCRIPTION));

        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        until(() -> title(3).equals("健身(暫定)") && FakeCalendar.REMINDERS.isEmpty());
        later();
        waitFor(50);
        assertEquals("1／4 2／4 3／4 4／4 -", numbers(1, 2, 3, 4, 5));
        assertEquals(Collections.singletonList(30), Tentative.held(app, "G:3"));

        form = open(2);
        tick(form, 1);
        tick(form, 3);
        press(form, "確定這 3 個時間");
        until(() -> title(3).equals("健身"));
        until(() -> message().startsWith("3 個"));
        later();
        until(() -> FakeCalendar.ROWS.size() == 4);
        assertEquals("[1, 2, 3, 5]", FakeCalendar.ROWS.keySet().toString());
        assertEquals("健身(暫定)", title(5));
        for (long id = 1; id <= 3; id++) assertEquals("", Tentative.groupOf(app, "G:" + id));
    }

    @Test
    public void oneIsMovedFirst_thenAllAreSettled() {
        start();
        for (int i = 1; i <= 4; i++) add(i, "健身(暫定)", "健身房", i - 1, 18, 19);
        group(1, 2, 3, 4);
        View form = open(1);
        type(form, "健身房", "二樓");
        clock(row(form, 4), "開始時間 18:00", 20, 30);
        assertNotNull(FrostedEventsTest.text(form, t -> t.startsWith("原本是 ") && t.endsWith("18:00–19:00")));
        for (int i = 2; i <= 4; i++) tick(form, i);
        assertNotNull(text(form, "沒有"));
        press(form, "確定這 4 個時間");
        confirmClash();
        until(() -> changes > 0);
        assertEquals("4 個已變成正式行程", message());
        later();
        waitFor(50);
        assertEquals("nothing is deleted", "[1, 2, 3, 4]", FakeCalendar.ROWS.keySet().toString());
        for (long id = 1; id <= 4; id++) {
            ContentValues row = FakeCalendar.ROWS.get(id);
            assertEquals("健身", title(id));
            assertEquals("二樓", row.getAsString(Events.EVENT_LOCATION));
            long begin = at((int) id - 1, 18) + (id == 4 ? 150 * 60_000L : 0L);
            assertEquals(begin, (long) row.getAsLong(Events.DTSTART));
            assertEquals(begin + 3_600_000L, (long) row.getAsLong(Events.DTEND));
            assertEquals("-", numbers(id));
        }
    }

    @Test
    public void theOneThatIsOpenCanBeTheOneThatGoes() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3);
        View form = open(3);
        tick(form, 3);
        assertNotNull(text(form, "先勾選要留下的時間"));
        press(form, "先勾選要留下的時間");
        waitFor(50);
        assertEquals("nothing to do", 0, FakeCalendar.WRITES.get());
        tick(form, 1);
        assertNotNull(text(form, "確定勾選的時間"));
        tick(form, 2);
        press(form, "確定這 2 個時間");
        until(() -> changes > 0);
        assertEquals("2 個已變成正式行程，另外 1 個已刪除", message());
        later();
        until(() -> FakeCalendar.ROWS.size() == 2);
        assertEquals("健身 健身", title(1) + " " + title(2));
    }

    @Test
    public void savingAloneDoesNotSettle_andAsksWhenSomethingIsTicked() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3);
        View form = open(1);
        clock(row(form, 3), "結束時間 19:00", 20, 0);
        press(form, "儲存");
        until(() -> FakeCalendar.ROWS.get(3L).getAsLong(Events.DTEND) == at(2, 20));
        assertEquals("1／3 2／3 3／3", numbers(1, 2, 3));

        waitFor(50);
        changes = 0;
        form = open(1);
        tick(form, 2);
        press(form, "儲存");
        android.app.AlertDialog ask = (android.app.AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals("確定這 2 個時間", ask.getButton(Dialog.BUTTON_POSITIVE).getText().toString());
        ask.getButton(Dialog.BUTTON_NEGATIVE).performClick();
        until(() -> changes > 0);
        waitFor(50);
        assertEquals("1／3 2／3 3／3", numbers(1, 2, 3));

        form = open(1);
        tick(form, 2);
        press(form, "儲存");
        ((android.app.AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_POSITIVE).performClick();
        until(() -> title(1).equals("健身") && title(2).equals("健身"));
        until(() -> message().startsWith("2 個"));
    }

    @Test
    public void aTimeThatWasJustAddedCanStayAsWell() {
        start();
        add(1, "健身(暫定)", "健身房", 0, 18, 19);
        add(2, "健身(暫定)", "健身房", 1, 18, 19);
        group(1, 2);
        Tentative.hold(app, "G:1", Collections.singletonList(30));
        View form = open(1);
        more(form);
        tick(form, 3);
        press(form, "確定這 2 個時間");
        confirmClash();
        until(() -> changes > 0 && message().startsWith("2 個"));
        assertEquals("2 個已變成正式行程，另外 1 個已刪除", message());
        assertEquals("健身", title(3));
        assertEquals("健身房", FakeCalendar.ROWS.get(3L).getAsString(Events.EVENT_LOCATION));
        assertEquals(at(2, 18), (long) FakeCalendar.ROWS.get(3L).getAsLong(Events.DTSTART));
        assertEquals(Collections.singletonList(30), FakeCalendar.REMINDERS.get(3L));
        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        until(() -> title(3).equals("健身(暫定)") && title(1).equals("健身(暫定)"));
        waitFor(50);
        assertEquals("one more candidate", "1／3 2／3 3／3", numbers(1, 2, 3));
    }

    @Test
    public void nothingIsDeletedWhenOneCouldNotBeSettled() {
        start();
        for (int i = 1; i <= 4; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3, 4);
        View form = open(1);
        tick(form, 2);
        tick(form, 3);
        FakeCalendar.ROWS.remove(3L); // on another device
        press(form, "確定這 3 個時間");
        until(() -> changes > 0);
        View said = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        assertNotNull(FrostedEventsTest.text(said, t -> t.startsWith("沒有勾選的時間先留著")));
        later();
        waitFor(50);
        assertEquals("[1, 2, 4]", FakeCalendar.ROWS.keySet().toString());
        assertEquals("健身 健身 健身(暫定)", title(1) + " " + title(2) + " " + title(4));
    }

    @Test
    public void oneMoreTimeIsPickedBeforeItIsAdded() {
        start();
        for (int i = 1; i <= 2; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2);
        View form = open(1);
        Dialog sheet = ShadowDialog.getLatestDialog();

        // Changed one's mind, at the calendar or at the clock.
        press(form, "＋ 再加一個時間");
        android.app.DatePickerDialog days = (android.app.DatePickerDialog) ShadowDialog.getLatestDialog();
        assertEquals("the day after the last one", day.plusDays(2), LocalDate.of(days.getDatePicker().getYear(),
                days.getDatePicker().getMonth() + 1, days.getDatePicker().getDayOfMonth()));
        days.getButton(Dialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertFalse(days.isShowing());
        press(form, "＋ 再加一個時間");
        ok();
        ((android.app.AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertNull("nothing was added", find(form, "拿掉第 3 個時間"));

        press(form, "＋ 再加一個時間");
        days = (android.app.DatePickerDialog) ShadowDialog.getLatestDialog();
        LocalDate wanted = day.plusDays(9);
        days.updateDate(wanted.getYear(), wanted.getMonthValue() - 1, wanted.getDayOfMonth());
        ok();
        android.app.TimePickerDialog clock = (android.app.TimePickerDialog) ShadowDialog.getLatestDialog();
        clock.updateTime(20, 30);
        ok();
        View row = row(form, 3);
        assertNotNull(text(row, CalendarDialogs.formatSheetDate(wanted)));
        assertNotNull(text(row, "20:30"));
        assertNotNull("as long as the others", text(row, "21:30"));

        // The same one again is not added twice.
        press(form, "＋ 再加一個時間");
        ((android.app.DatePickerDialog) ShadowDialog.getLatestDialog())
                .updateDate(wanted.getYear(), wanted.getMonthValue() - 1, wanted.getDayOfMonth());
        ok();
        ok();
        assertNull(find(form, "拿掉第 4 個時間"));
        assertTrue(sheet.isShowing());

        press(form, "儲存");
        confirmClash();
        until(() -> FakeCalendar.ROWS.size() == 3);
        assertEquals("1／3 2／3", numbers(1, 2));
    }

    // ===================== Deleting one of them =====================

    @Test
    public void oneTimeIsDeletedRightInTheList() {
        start();
        for (int i = 1; i <= 4; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3, 4);
        View form = open(1);
        tick(form, 3);
        press(form, "刪除第 3 個時間");
        assertEquals("gone at once", "1 2 4", shown());
        assertNull(find(form, "刪除第 4 個時間"));
        assertNotNull("no longer one that stays", text(form, "就選這個時間"));
        assertEquals("已刪除 " + shortDay(2) + " 18:00", message());
        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        assertEquals("1 2 3 4", shown());
        assertTrue("and its tick", box(form, 3).isChecked());
        later();
        assertEquals(4, FakeCalendar.ROWS.size());

        // Two in a row, without waiting for the first one.
        press(form, "刪除第 4 個時間");
        press(form, "刪除第 2 個時間");
        later();
        until(() -> FakeCalendar.ROWS.size() == 2);
        assertEquals("[1, 3]", FakeCalendar.ROWS.keySet().toString());
        assertEquals("1／2 2／2", numbers(1, 3));

        // What is left can still be settled in the same form.
        changes = 0;
        press(form, "確定這 2 個時間");
        until(() -> changes > 0 && message().startsWith("2 個"));
        assertEquals("2 個已變成正式行程", message());
    }

    @Test
    public void theOpenOneIsDeletedLikeWithTheBin() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3);
        press(open(2), "刪除第 2 個時間");
        android.app.AlertDialog ask = (android.app.AlertDialog) ShadowDialog.getLatestDialog();
        ask.getButton(Dialog.BUTTON_POSITIVE).performClick();
        idle();
        later();
        until(() -> FakeCalendar.ROWS.size() == 2);
        assertEquals("1／2 2／2", numbers(1, 3));
    }

    @Test
    public void withoutUndoItIsAskedFirst() {
        start();
        Features.set(app, Features.UNDO_DELETE, false);
        for (int i = 1; i <= 3; i++) add(i, "健身(暫定)", "", i - 1, 18, 19);
        group(1, 2, 3);
        View form = open(1);
        press(form, "刪除第 3 個時間");
        assertEquals(3, FakeCalendar.ROWS.size());
        assertNotNull(find(form, "刪除第 3 個時間"));
        ((android.app.AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_POSITIVE).performClick();
        until(() -> FakeCalendar.ROWS.size() == 2);
        assertNull(find(form, "刪除第 3 個時間"));
    }

    /** Equal times that got there twice must not keep the form from being used. */
    @Test
    public void equalTimesCanBeCleanedUp() {
        start();
        for (int i = 1; i <= 3; i++) add(i, "健身(暫定)", "", i == 3 ? 1 : i - 1, 18, 19);
        group(1, 2, 3);
        View form = open(1);
        type(form, "新增位置", "二樓");
        press(form, "儲存");
        confirmClash();
        assertEquals("", String.valueOf(FakeCalendar.ROWS.get(1L).getAsString(Events.EVENT_LOCATION)));
        press(form, "刪除第 3 個時間");
        press(form, "儲存");
        confirmClash();
        until(() -> "二樓".equals(FakeCalendar.ROWS.get(1L).getAsString(Events.EVENT_LOCATION)));
        later();
        until(() -> FakeCalendar.ROWS.size() == 2);
    }

    // ===================== Changing candidates =====================

    @Test
    public void timesCanBeAddedLater() {
        start();
        add(1, "拍攝", "一號棚", 0, 14, 17);
        FakeCalendar.ROWS.get(1L).put(Events.DESCRIPTION, "帶腳架");
        FakeCalendar.REMINDERS.put(1L, new ArrayList<>(Arrays.asList(5, 45)));
        ImportantEvents.set(app, "G:1", true, false);
        View form = open(1);
        press(form, "暫定");
        assertNull("nothing to settle yet", text(form, "確定這個時間"));
        more(form);
        press(form, "儲存");
        until(() -> FakeCalendar.ROWS.size() == 2 && Tentative.siblings(app, "G:1").size() == 1);
        assertEquals("拍攝(暫定)", title(1));
        ContentValues row = FakeCalendar.ROWS.get(2L);
        assertEquals("拍攝(暫定)", row.getAsString(Events.TITLE));
        assertEquals("一號棚", row.getAsString(Events.EVENT_LOCATION));
        assertEquals("帶腳架", row.getAsString(Events.DESCRIPTION));
        assertEquals(at(1, 14), (long) row.getAsLong(Events.DTSTART));
        until(() -> ImportantEvents.isOn(app, event(2), null));
        assertEquals("1／2 2／2", numbers(1, 2));
        assertTrue(FakeCalendar.REMINDERS.isEmpty());
        assertEquals(Arrays.asList(5, 45), Tentative.held(app, "G:1"));
        assertEquals(Arrays.asList(5, 45), Tentative.held(app, "G:2"));
    }

    @Test
    public void aChangeOfOneIsAChangeOfAll_butTheirTimes() {
        start();
        for (int i = 1; i <= 4; i++) add(i, "拍攝(暫定)", "一號棚", i - 1, 14, 17);
        FakeCalendar.ROWS.get(2L).put(Events.DESCRIPTION, "二號說明");
        group(1, 2, 3);
        View form = open(1);
        type(form, "拍攝", "外拍");
        type(form, "一號棚", "海邊");
        press(form, "重要行程");
        press(form, "儲存");
        confirmClash();
        until(() -> title(3).equals("外拍(暫定)"));
        for (long id = 1; id <= 3; id++) {
            assertEquals("外拍(暫定)", title(id));
            assertEquals("海邊", FakeCalendar.ROWS.get(id).getAsString(Events.EVENT_LOCATION));
            assertEquals(at((int) id - 1, 14), (long) FakeCalendar.ROWS.get(id).getAsLong(Events.DTSTART));
            assertTrue(ImportantEvents.isOn(app, event(id), null));
        }
        assertEquals("not touched, so it stays", "二號說明", FakeCalendar.ROWS.get(2L).getAsString(Events.DESCRIPTION));
        assertEquals("not one of them", "拍攝(暫定)", title(4));
        assertFalse(ImportantEvents.isOn(app, event(4), null));
    }

    @Test
    public void allDayCountsForAll() {
        start();
        add(1, "拍攝(暫定)", "", 0, 14, 17);
        add(2, "拍攝(暫定)", "", 2, 9, 10);
        group(1, 2);
        View form = open(1);
        press(form, "全天");
        press(form, "儲存");
        until(() -> Integer.valueOf(1).equals(FakeCalendar.ROWS.get(2L).getAsInteger(Events.ALL_DAY)));
        assertEquals(day.plusDays(2).toEpochDay() * 86_400_000L, (long) FakeCalendar.ROWS.get(2L).getAsLong(Events.DTSTART));
    }

    // ===================== Quiet until it is settled =====================

    @Test
    public void nothingRingsBeforeItIsSettled() {
        long begin = System.currentTimeMillis() / 60_000 * 60_000 + 3 * 3_600_000L;
        FakeCalendar.add(1, "拍攝(暫定)", "", begin, begin + 3_600_000L);
        FakeCalendar.REMINDERS.put(1L, new ArrayList<>(Collections.singletonList(30)));
        TravelTime.set(app, "G:1", new TravelTime(60, "家", 0, 15), "");
        EventAlarmManager.set(app, "G:1", true, false);
        EventReminderManager.evaluateAndScheduleSync(app);
        assertFalse("" + alarms(), alarms().stream().anyMatch(at -> at > begin - 5_400_000L && at <= begin));
        FakeCalendar.ROWS.get(1L).put(Events.TITLE, "拍攝");
        EventReminderManager.evaluateAndScheduleSync(app);
        assertTrue("" + alarms(), alarms().contains(begin - 75 * 60_000L));
        assertTrue("the alarm clock", alarms().contains(begin));
    }

    @Test
    public void remindersComeBackWhereverTheMarkWasTakenOut() {
        add(1, "開會(暫定)", "", 0, 14, 15);
        add(2, "吃飯(暫定)", "", 0, 18, 19);
        Tentative.hold(app, "G:1", Arrays.asList(10, 60));
        Tentative.hold(app, "G:2", Collections.singletonList(5));
        Tentative.hold(app, "G:3", Collections.singletonList(5));
        FakeCalendar.ROWS.get(1L).put(Events.TITLE, "開會"); // in Google's own app
        EventReminderManager.evaluateAndScheduleSync(app);
        assertEquals("{1=[10, 60]}", FakeCalendar.REMINDERS.toString());
        assertNull(Tentative.held(app, "G:1"));
        assertNull("deleted elsewhere", Tentative.held(app, "G:3"));
        Features.set(app, Features.TENTATIVE, false);
        EventReminderManager.evaluateAndScheduleSync(app);
        assertEquals("the feature is off", Collections.singletonList(5), FakeCalendar.REMINDERS.get(2L));
    }

    // ===================== On the calendar =====================

    @Test
    public void isStriped_andCanBeSettledRightThere() throws Exception {
        add(1, "吃飯(暫定)", "巷口", 0, 12, 14);
        add(2, "拍攝(暫定)", "", 0, 16, 18);
        add(3, "拍攝(暫定)", "", 1, 16, 18);
        group(2, 3);
        for (boolean single : new boolean[]{true, false}) AppPrefs.setTimelineViewport(app, single, 60f, 11 * 60);
        List<String> done = new ArrayList<>();
        MultiDayTimelineView.Listener listener = new MultiDayTimelineView.Listener() {
            @Override
            public void onEventClicked(CalendarEvent event) {
                done.add("open " + event.eventId);
            }

            @Override
            public void onSettleClicked(CalendarEvent event) {
                done.add("settle " + event.eventId);
            }

            @Override
            public void onEmptySlotClicked(LocalDate date, int minute) {
            }

            @Override
            public void onDayHeaderClicked(LocalDate date) {
            }

            @Override
            public void onSwipePeriod(int days) {
            }
        };
        for (int columns : new int[]{1, 3}) {
            MultiDayTimelineView view = new MultiDayTimelineView(app);
            view.setListener(listener);
            view.measure(View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, 411, 800);
            view.setData(day, columns, AppTheme.of(app), events());
            idle();
            view.draw(new Canvas(Bitmap.createBitmap(411, 800, Bitmap.Config.ARGB_8888)));
            RectF alone = rect(block(view, 1), "settleRect");
            assertFalse(columns + " columns", alone.isEmpty());
            assertTrue("inside the event", rect(block(view, 1), "hitRect").contains(alone));
            assertTrue("one of several has a number instead", rect(block(view, 2), "settleRect").isEmpty());
            done.clear();
            tap(view, alone.centerX(), alone.centerY());
            tap(view, rect(block(view, 1), "hitRect").left + 12f, rect(block(view, 1), "hitRect").top + 12f);
            assertEquals("[settle 1, open 1]", done.toString());
        }
    }

    @Test
    public void theAgendaHasTheButton() {
        start();
        add(1, "吃飯(暫定)", "巷口", 0, 12, 14);
        add(2, "拍攝(暫定)", "一號棚", 0, 16, 18);
        add(3, "拍攝(暫定)", "一號棚", 1, 16, 18);
        add(4, "剪輯", "", 0, 9, 10);
        group(2, 3);
        ScheduleAgendaView view = new ScheduleAgendaView(activity);
        activity.setContentView(view);
        List<String> done = new ArrayList<>();
        view.setListener(new ScheduleAgendaView.Listener() {
            @Override
            public void onEventClicked(CalendarEvent event) {
                done.add("open " + event.eventId);
            }

            @Override
            public void onSettleClicked(CalendarEvent event) {
                done.add("settle " + event.eventId);
            }

            @Override
            public void onEmptyDayClicked(LocalDate date) {
            }
        });
        view.setData(day, day.plusDays(3), day, false, AppTheme.of(app),
                CalendarDataRepository.groupEventsByEpochDay(events(), day.toEpochDay(), day.toEpochDay() + 3));
        idle();
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 4000);
        assertNotNull(FrostedEventsTest.text(view, t -> t.contains("候選 1／2")));
        assertNotNull(FrostedEventsTest.text(view, t -> t.contains("候選 2／2")));
        press(view, "✓ 確定");
        press(view, "✓ 就選這個");
        assertEquals("[settle 1, settle 2]", done.toString());
    }

    @Test
    public void theWidgetHasStripesAndTheNumber() {
        add(1, "吃飯(暫定)", "", 0, 12, 14);
        add(2, "拍攝(暫定)", "一號棚", 0, 16, 18);
        add(3, "拍攝(暫定)", "一號棚", 1, 16, 18);
        add(4, "剪輯", "", 0, 20, 21);
        group(2, 3);
        RemoteViews.RemoteCollectionItems list = CalendarWidgetProvider.buildAgenda(app, 1, day, LocalDate.now(),
                ZoneId.systemDefault(), day, 200f);
        assertEquals("12:00–14:00", widgetTime(list.getItemView(0).apply(app, new FrameLayout(app))));
        View used = list.getItemView(1).apply(app, new FrameLayout(app));
        assertEquals("16:00–18:00 · 1／2 · 一號棚", widgetTime(used));
        assertEquals(R.drawable.event_bar_hold, bar(used));
        list.getItemView(2).reapply(app, used);
        assertEquals("a row used again", "20:00–21:00", widgetTime(used));
        assertFalse(bar(used) == R.drawable.event_bar_hold);
    }

    // ===================== Notion =====================

    @Test
    public void worksInNotionToo() throws Exception {
        String other = "33333333-3333-3333-3333-333333333333";
        openNotion(other);
        assertTrue("typed in Notion", page(PAGE).tentative);

        View form = open(page(PAGE));
        waitFor(150);
        more(form);
        press(form, "儲存");
        until(() -> notion.pages.size() == 3 && Tentative.siblings(app, EventAlarmManager.notionKey(PAGE)).size() == 1);
        CalendarEvent second = page(FakeNotion.NEW_PAGE);
        assertEquals("開拍(暫定)", second.title);
        assertEquals("一號棚", second.location);
        assertEquals(page(PAGE).beginMillis + 86_400_000L, second.beginMillis);
        assertEquals(2, second.holdIndex);
        assertEquals(0, page(other).holdCount);

        changes = 0;
        form = open(second);
        waitFor(150);
        press(form, "就選這個時間");
        until(() -> page(FakeNotion.NEW_PAGE).title.equals("開拍"));
        until(() -> changes > 0);
        assertTrue("not deleted yet", notion.pages.containsKey(PAGE));
        later();
        until(() -> !notion.pages.containsKey(PAGE));
        assertEquals("開拍(暫定)", page(other).title);
        assertEquals("一號棚", page(FakeNotion.NEW_PAGE).location);
    }

    @Test
    public void severalPagesAreSettledAtOnce() throws Exception {
        String second = "33333333-3333-3333-3333-333333333333";
        String third = "44444444-4444-4444-4444-444444444444";
        openNotion(second);
        notion.addPage(third, "開拍(暫定)", day.plusDays(6).atTime(14, 0).atZone(ZoneId.systemDefault())
                .toOffsetDateTime().toString(), false);
        notion.icons.put(second, "🎬");
        sync();
        String group = Tentative.newGroup();
        for (String id : new String[]{PAGE, second, third}) Tentative.join(app, EventAlarmManager.notionKey(id), group);
        long before = page(second).beginMillis;
        View form = open(page(PAGE));
        waitFor(150);
        clock(row(form, 2), "開始時間 14:00", 16, 0);
        tick(form, 2);
        press(form, "確定這 2 個時間");
        confirmClash();
        until(() -> changes > 0 && message().startsWith("2 個"));
        assertEquals("2 個已變成正式行程，另外 1 個已刪除", message());
        assertEquals("開拍", notion.title(PAGE));
        assertEquals("the icon stays out of it", "開拍", notion.title(second));
        assertEquals(before + 2 * 3_600_000L, page(second).beginMillis);
        assertTrue(notion.pages.containsKey(third));
        later();
        until(() -> !notion.pages.containsKey(third));
        assertEquals(0, page(second).holdCount);
    }

    /** Notion takes seconds for each page; the form stays until all are there. */
    @Test
    public void slowPagesAreNotAddedTwice() throws Exception {
        openNotion("33333333-3333-3333-3333-333333333333");
        add(1, "別的事", "", 1, 13, 18); // so that it is asked before saving
        View form = open(page(PAGE));
        Dialog sheet = ShadowDialog.getLatestDialog();
        waitFor(150);
        for (int i = 0; i < 3; i++) more(form);
        notion.adding = new java.util.concurrent.CountDownLatch(1);
        View save = text(form, "儲存");
        save.performClick();
        save.performClick(); // impatient
        idle();
        int asked = 0;
        for (Dialog d : ShadowDialog.getShownDialogs()) {
            if (!(d instanceof android.app.AlertDialog) || !d.isShowing()) continue;
            asked++;
            android.widget.Button yes = ((android.app.AlertDialog) d).getButton(Dialog.BUTTON_POSITIVE);
            yes.performClick();
            yes.performClick();
        }
        waitFor(100);
        assertEquals("one question", 1, asked);
        assertTrue("still there", sheet.isShowing());
        assertNotNull(text(form, "0/3"));
        assertNotNull(text(form, "儲存中 0/3"));

        // Closed all the same, and the same times are filled in again.
        press(form, "關閉");
        assertFalse(sheet.isShowing());
        form = open(page(PAGE));
        waitFor(150);
        for (int i = 0; i < 4; i++) more(form);
        press(form, "拿掉第 3 個時間");
        press(form, "儲存");
        confirmClash();
        notion.adding.countDown();
        until(() -> Tentative.siblings(app, EventAlarmManager.notionKey(PAGE)).size() == 4);
        waitFor(300);
        List<String> starts = new ArrayList<>();
        for (CalendarEvent ev : Tentative.siblings(app, EventAlarmManager.notionKey(PAGE))) {
            starts.add(TentativeBox.brief(ev));
        }
        assertEquals(Arrays.asList(shortDay(1) + " 14:00", shortDay(2) + " 14:00", shortDay(3) + " 14:00",
                shortDay(4) + " 14:00"), starts);

        // One page goes to the bin of Notion.
        form = open(page(PAGE));
        waitFor(150);
        press(form, "刪除第 5 個時間");
        assertEquals(6, notion.pages.size());
        later();
        until(() -> notion.pages.size() == 5);
        assertEquals(3, Tentative.siblings(app, EventAlarmManager.notionKey(PAGE)).size());
    }

    /** The calendar shows the icon of a page in front of its title. */
    @Test
    public void theIconOfAPageStaysOutOfItsTitle() throws Exception {
        String other = "33333333-3333-3333-3333-333333333333";
        openNotion(other);
        for (String id : new String[]{PAGE, other}) notion.icons.put(id, "🎬");
        sync();
        assertEquals("🎬 開拍(暫定)", page(PAGE).title);
        TentativeActions.settleNow(activity, page(PAGE), () -> {
            throw new AssertionError("nothing to ask");
        }, callbacks);
        until(() -> changes > 0);
        assertEquals("開拍", notion.title(PAGE));
        assertEquals("🎬 開拍", page(PAGE).title);
        press(ShadowDialog.getLatestDialog().getWindow().getDecorView(), "復原");
        until(() -> page(PAGE).tentative);
        assertEquals("開拍(暫定)", notion.title(PAGE));

        // In the form, before Notion has answered with the columns of the page.
        View form = open(page(other));
        press(form, "確定這個時間");
        until(() -> !page(other).tentative);
        assertEquals("開拍", notion.title(other));
    }

    // ===================== Helpers =====================

    /** Two pages with the same name and the mark, four days apart. */
    private void openNotion(String other) throws Exception {
        notion = new FakeNotion();
        notion.columns.put("eeee", new String[]{"地點", "rich_text"});
        NotionManager.saveToken(app, "ntn_test");
        notion.addPage(PAGE, "開拍(暫定)", day.atTime(14, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), false);
        notion.pages.get(PAGE).put("eeee", new JSONObject().put("rich_text", new JSONArray().put(new JSONObject()
                .put("type", "text").put("plain_text", "一號棚")
                .put("text", new JSONObject().put("content", "一號棚")))));
        notion.addPage(other, "開拍(暫定)", day.plusDays(4).atTime(14, 0).atZone(ZoneId.systemDefault())
                .toOffsetDateTime().toString(), false);
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace("測試", Collections.singletonList(
                new NotionManager.NotionSource("list", FakeNotion.DATABASE, FakeNotion.DATABASE, "", "calendar",
                        "拍攝", "拍攝", "", FakeNotion.DATE, "拍攝日", "date", "", "", 0, false)),
                new ArrayList<>(), new ArrayList<>(), ""));
        sync();
        start();
    }

    private void start() {
        activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        waitFor(50);
    }

    private long at(int days, int hour) {
        return day.plusDays(days).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private void add(long id, String title, String place, int days, int from, int to) {
        FakeCalendar.add(id, title, place, at(days, from), at(days, to));
        FakeCalendar.ROWS.get(id).put(Events.DESCRIPTION, "");
    }

    private void group(long... ids) {
        String group = Tentative.newGroup();
        for (long id : ids) Tentative.join(app, EventAlarmManager.systemKey(id), group);
    }

    private static String title(long id) {
        return FakeCalendar.ROWS.get(id).getAsString(Events.TITLE);
    }

    private List<CalendarEvent> events() {
        return CalendarDataRepository.loadEventsInRange(app, day.minusDays(1), day.plusDays(9), new HashSet<>());
    }

    private CalendarEvent event(long id) {
        for (CalendarEvent ev : events()) if (!ev.isNotion() && ev.eventId == id) return ev;
        throw new AssertionError("no event " + id);
    }

    private CalendarEvent page(String id) {
        for (CalendarEvent ev : events()) {
            if (ev.isNotion() && id.equals(NotionManager.formatUuid(ev.notionPageId))) return ev;
        }
        throw new AssertionError("no page " + id);
    }

    private String shown() {
        List<String> out = new ArrayList<>();
        for (CalendarEvent ev : events()) out.add(String.valueOf(ev.eventId));
        Collections.sort(out);
        return String.join(" ", out);
    }

    private String numbers(long... ids) {
        List<String> out = new ArrayList<>();
        for (long id : ids) {
            CalendarEvent ev = event(id);
            out.add(ev.holdCount == 0 ? "-" : Tentative.number(ev.holdIndex, ev.holdCount));
        }
        return String.join(" ", out);
    }

    private String shortDay(int days) {
        LocalDate d = day.plusDays(days);
        return d.getMonthValue() + "月" + d.getDayOfMonth() + "日";
    }

    private List<Long> alarms() {
        List<Long> out = new ArrayList<>();
        Shadows.shadowOf((AlarmManager) app.getSystemService(Context.ALARM_SERVICE)).getScheduledAlarms()
                .forEach(a -> out.add(a.getTriggerAtMs()));
        return out;
    }

    private View newEvent() {
        CalendarDialogs.showEventEditorDialog(activity, null, day, 14 * 60, AppTheme.of(activity), callbacks);
        waitFor(50);
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    private View open(long id) {
        return open(event(id));
    }

    private View open(CalendarEvent ev) {
        CalendarDialogs.showEventDetailDialog(activity, ev, AppTheme.of(activity), callbacks);
        waitFor(50);
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    /** What the bar at the bottom says. */
    private static String message() {
        View bar = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        View said = FrostedEventsTest.text(bar, t -> t.contains("已變成") || t.startsWith("已刪除"));
        return said == null ? "" : ((TextView) said).getText().toString();
    }

    /** The box of the candidate with this number. */
    private static CheckBox box(View form, int number) {
        View v = FrostedEventsTest.find(form, x -> x instanceof CheckBox && x.isShown()
                && ("留下第 " + number + " 個時間").contentEquals(String.valueOf(x.getContentDescription())));
        assertNotNull("candidate " + number, v);
        return (CheckBox) v;
    }

    private static View find(View form, String description) {
        return FrostedEventsTest.find(form, x -> x.isShown()
                && description.contentEquals(String.valueOf(x.getContentDescription())));
    }

    private static View row(View form, int number) {
        return (View) box(form, number).getParent();
    }

    private static void tick(View form, int number) {
        box(form, number).performClick();
        idle();
    }

    /** Taps a time and sets the clock that comes up. */
    /** One more time, just as the calendar and the clock suggest it. */
    private static void more(View form) {
        press(form, "＋ 再加一個時間");
        ok();
        if (ShadowDialog.getLatestDialog() instanceof android.app.TimePickerDialog
                && ShadowDialog.getLatestDialog().isShowing()) ok();
    }

    private static void ok() {
        ((android.app.AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    private static void clock(View row, String label, int hour, int minute) {
        press(row, label);
        android.app.TimePickerDialog clock = (android.app.TimePickerDialog) ShadowDialog.getLatestDialog();
        clock.updateTime(hour, minute);
        clock.getButton(Dialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    /** The days in between hold other events; that is asked before saving. */
    private void confirmClash() {
        idle();
        Dialog d = ShadowDialog.getLatestDialog();
        if (d instanceof android.app.AlertDialog && d.isShowing()) {
            ((android.app.AlertDialog) d).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        }
        idle();
    }

    private static TextView text(View root, String wanted) {
        return (TextView) FrostedEventsTest.text(root, wanted::equals);
    }

    private static EditText field(View root, String hintOrText) {
        View v = FrostedEventsTest.find(root, x -> x instanceof EditText && x.isShown()
                && (hintOrText.contentEquals(String.valueOf(((EditText) x).getHint()))
                || hintOrText.contentEquals(((EditText) x).getText())));
        assertNotNull(hintOrText, v);
        return (EditText) v;
    }

    private static void type(View root, String hintOrText, String text) {
        field(root, hintOrText).setText(text);
        idle();
    }

    /** Something with this text or description. */
    private static void press(View root, String label) {
        View v = FrostedEventsTest.find(root, x -> x.isShown() && x.hasOnClickListeners()
                && (label.contentEquals(String.valueOf(x.getContentDescription()))
                || x instanceof TextView && label.contentEquals(((TextView) x).getText())));
        if (v == null) {
            v = FrostedEventsTest.find(root, x -> x instanceof android.widget.Switch && x.isShown()
                    && (label.contentEquals(String.valueOf(x.getContentDescription()))
                    || label.contentEquals(((TextView) x).getText())));
        }
        assertNotNull(label, v);
        v.performClick();
        idle();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    /** The bar with 復原 goes away. */
    private static void later() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(UndoDelete.WAIT_MS + 100));
    }

    private static void waitFor(int millis) {
        long end = System.currentTimeMillis() + millis;
        until(() -> System.currentTimeMillis() >= end);
    }

    private static void until(BooleanSupplier done) {
        for (int i = 0; i < 500; i++) {
            idle();
            if (done.getAsBoolean()) return;
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        throw new AssertionError("took too long: " + FakeCalendar.ROWS);
    }

    private void sync() {
        boolean[] synced = {false};
        NotionManager.refreshEventsOnlyAsync(app, 0L, new NotionManager.SyncCallback() {
            @Override
            public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                synced[0] = true;
            }

            @Override
            public void onError(String errorMessage) {
                throw new AssertionError(errorMessage);
            }
        });
        until(() -> synced[0]);
    }

    private static String widgetTime(View row) {
        return ((TextView) row.findViewById(R.id.item_time)).getText().toString();
    }

    private static int bar(View row) {
        android.widget.ImageView bar = row.findViewById(R.id.item_bar);
        return Shadows.shadowOf(bar.getDrawable()).getCreatedFromResId();
    }

    private static Object block(MultiDayTimelineView view, long id) throws Exception {
        Field blocks = MultiDayTimelineView.class.getDeclaredField("timedBlocks");
        blocks.setAccessible(true);
        for (Object b : (List<?>) blocks.get(view)) {
            Field event = b.getClass().getDeclaredField("event");
            event.setAccessible(true);
            if (((CalendarEvent) event.get(b)).eventId == id) return b;
        }
        throw new AssertionError("no block " + id);
    }

    private static RectF rect(Object block, String name) throws Exception {
        Field f = block.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (RectF) f.get(block);
    }

    private static void tap(View view, float x, float y) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(now, now + 20, action, x, y, 0);
            view.dispatchTouchEvent(e);
            e.recycle();
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
    }

    private static TentativeBox.Form form(TentativeBox.Slot[] time, TentativeBox[] shown) {
        return new TentativeBox.Form() {
            @Override
            public TentativeBox.Slot time() {
                return time[0];
            }

            @Override
            public void pick(int what) {
            }

            @Override
            public boolean allDay() {
                return false;
            }

            @Override
            public boolean takesMoreTimes() {
                return true;
            }

            @Override
            public int color() {
                return 0xFF1F6B57;
            }

            @Override
            public void changed() {
                shown[0].refresh();
            }

            @Override
            public void settle() {
            }

            @Override
            public void deleteOpen() {
            }

            @Override
            public void delete(CalendarEvent other, Runnable gone, Runnable back) {
            }
        };
    }
}
