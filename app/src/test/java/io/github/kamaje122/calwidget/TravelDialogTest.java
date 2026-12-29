package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** The page for 車程時間 and its row in the editor. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class TravelDialogTest {

    private static final String HOME = "台中市西區 1 號";

    private final LocalDate day = LocalDate.now().plusDays(1);
    private final List<TravelTime> picked = new ArrayList<>();
    private Application app;
    private Activity activity;
    private FakeMaps maps;
    private View dialog;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        maps = new FakeMaps();
        maps.byMode.put("DRIVE", 35 * 60);
        maps.byMode.put("TWO_WHEELER", 30 * 60);
        maps.byMode.put("TRANSIT", 55 * 60);
        maps.byMode.put("WALK", 165 * 60);
        GoogleMaps.setKey(app, FakeMaps.KEY);
        GoogleMaps.setHome(app, HOME);
        activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
    }

    @After
    public void tearDown() {
        maps.close();
    }

    @Test
    public void looksUpOnlyTheUsualWay_andTheOthersWhenTapped() throws Exception {
        open(null, "一號棚 a");
        assertEquals("35 分", minutes("開車"));
        for (String other : new String[]{"機車", "大眾運輸", "走路"}) assertEquals("點一下查", minutes(other));
        assertEquals("選分鐘", minutes("自己填"));
        assertEquals(1, GoogleMaps.askedToday(app));
        assertEquals("from the usual place", HOME, maps.last().getJSONObject("origin").getString("address"));
        assertTrue(row("開車").isSelected());
        assertEquals("13:10 提醒，13:25 出發，14:00 開始，", times());
        click("走路");
        settle();
        assertEquals("2 小時 45 分", minutes("走路"));
        click("機車");
        assertFalse("nothing is known yet", button().isEnabled());
        settle();
        assertEquals("13:15 提醒，13:30 出發，14:00 開始，", times());
        assertEquals("點一下查", minutes("大眾運輸"));
        click("開車");
        click("機車");
        settle();
        assertEquals("what is known is not asked again", 3, GoogleMaps.askedToday(app));
        done();
        assertEquals(new TravelTime(30, HOME, 1, 15), picked.get(0));

        open(null, "一號棚 b");
        assertTrue("the same way next time", row("機車").isSelected());
        assertEquals("30 分", minutes("機車"));
        assertEquals("點一下查", minutes("開車"));
        assertEquals(4, GoogleMaps.askedToday(app));
    }

    @Test
    public void remindsAtMostTwice() throws Exception {
        open(null, "二號棚");
        click("提早 30 分");
        assertEquals("12:55 提醒，13:10 提醒，13:25 出發，14:00 開始，", times());
        click("出發時");
        assertEquals("the oldest one goes", "12:55 提醒，13:25 提醒＋出發，14:00 開始，", times());
        done();
        assertArrayEquals(new int[]{30, 0}, picked.get(0).early);
        open(null, "二號棚");
        click("出發時");
        click("提早 30 分");
        assertEquals("13:25 出發，14:00 開始，", times());
        done();
        assertEquals("none at all is fine", 0, picked.get(1).early.length);
        assertArrayEquals("but only for this event", new int[]{30, 0}, TravelTime.usualReminders(app));
    }

    @Test
    public void comesFromTheEventBefore() throws Exception {
        add(5, "開會", "南屯會議室", 9, 10);
        add(6, "剪輯", "北屯工作室", 11, 13);
        add(8, "晚餐", "餐廳", 18, 19);
        open(null, "三號棚");
        assertTrue(card("上一個行程").isSelected());
        assertNotNull(find("剪輯"));
        assertEquals("北屯工作室", maps.last().getJSONObject("origin").getString("address"));
        click("平常的出發地");
        settle();
        assertEquals(HOME, maps.last().getJSONObject("origin").getString("address"));
        done();
        assertEquals(HOME, picked.get(0).from);

        FakeCalendar.ROWS.remove(6L);
        open(null, "三號棚");
        assertTrue("four hours at home in between", card("平常的出發地").isSelected());
        assertTrue(card("上一個行程").isEnabled());
        open(picked.get(0), "三號棚");
        assertTrue("stays as it was set", card("平常的出發地").isSelected());
    }

    @Test
    public void anotherPlaceIsTyped() throws Exception {
        open(null, "四號棚");
        click("其他地點");
        settle();
        assertFalse("nothing is known yet", button().isEnabled());
        assertEquals("還不知道要多久", times());
        assertFalse("never minutes nobody chose", row("自己填").isSelected());
        EditText field = (EditText) find(v -> v instanceof EditText && v.isShown());
        field.setText("高鐵台中站");
        click("查車程");
        settle();
        assertEquals("高鐵台中站", maps.last().getJSONObject("origin").getString("address"));
        assertTrue(button().isEnabled());
        field.setText("高鐵台北站");
        assertFalse("found for another place", button().isEnabled());
        click("查車程");
        settle();
        done();
        assertEquals("高鐵台北站", picked.get(0).from);
        assertEquals("the usual place stays", HOME, GoogleMaps.home(app));
    }

    @Test
    public void theUsualPlaceIsAskedForOnlyOnce() throws Exception {
        GoogleMaps.setHome(app, "");
        open(null, "五號棚");
        assertEquals(0, maps.questions.size());
        assertNotNull(find("填一次平常從哪裡出發，之後會自動帶入。"));
        assertEquals("－", minutes("開車"));
        click("機車");
        settle();
        assertEquals("nowhere to start from", 0, maps.questions.size());
        assertTrue(row("機車").isSelected());
        ((EditText) find(v -> v instanceof EditText && v.isShown())).setText("台中市北區 2 號");
        click("查車程");
        settle();
        assertEquals("台中市北區 2 號", GoogleMaps.home(app));
        assertEquals("30 分", minutes("機車"));
        assertNull(find(v -> v instanceof EditText && v.isShown()));
        done();
        assertEquals("台中市北區 2 號", picked.get(0).from);
    }

    @Test
    public void minutesCanBeFilledIn() {
        open(null, "六號棚");
        click("自己填");
        click("1.5 時");
        assertEquals("1 小時 30 分", minutes("自己填"));
        ((View) find(v -> "增加車程".contentEquals(String.valueOf(v.getContentDescription())))).performClick();
        assertEquals("12:10 提醒，12:25 出發，14:00 開始，", times());
        done();
        assertEquals(new TravelTime(95, "", 0, 15), picked.get(0));
        assertEquals("車程 1 小時 35 分", picked.get(0).name());
        open(picked.get(0), "六號棚");
        assertTrue(row("自己填").isSelected());
        done();
        assertSame("nothing changed", picked.get(0), picked.get(1));
    }

    @Test
    public void aWayThatDoesNotExistLeavesTheOthers() {
        maps.byMode.put("TRANSIT", 0);
        open(null, "七號棚");
        click("大眾運輸");
        settle();
        assertEquals("查不到", minutes("大眾運輸"));
        assertNotNull("the reason is there as well", note("大眾運輸：Google 地圖找不到這條路"));
        assertTrue("back to the one that is known", row("開車").isSelected());
        maps.byMode.put("TRANSIT", 55 * 60);
        click("大眾運輸");
        settle();
        assertEquals("tapped once more", "55 分", minutes("大眾運輸"));
        assertNull(note("找不到這條路"));
        click("提早 5 分");
        done();
        assertEquals(2, picked.get(0).mode);

        maps.byMode.clear();
        maps.seconds = 0;
        open(null, "八號棚");
        assertTrue(row("自己填").isSelected());
        assertNotNull(find("用 Google 地圖看要多久"));
        assertNotNull(note("也可以自己填分鐘"));
        assertTrue(button().isEnabled());
        assertEquals("the others can still be tried", "點一下查", minutes("走路"));
        click("走路");
        settle();
        assertNotNull("said once for both", note("大眾運輸、走路：Google 地圖找不到這條路"));
    }

    @Test
    public void whatWasFoundBeforeStaysWhenNobodyAnswers() {
        TravelTime old = new TravelTime(42, HOME, 0, 10);
        MapsMcp.endpoint = "http://127.0.0.1:1/mcp";
        open(old, "九號棚");
        assertEquals("42 分", minutes("開車"));
        assertEquals("13:08 提醒，13:18 出發，14:00 開始，", times());
        done();
        assertSame(old, picked.get(0));
    }

    @Test
    public void theSwitchTakesItOff() {
        open(null, "十號棚");
        flip();
        assertNotNull(find("關閉：行事曆上不顯示車程，也不提醒出門。"));
        assertNull(find("開車"));
        done();
        assertEquals("a new event just stays without", 0, picked.size());

        open(new TravelTime(20, "", 0, 15), "十號棚");
        flip();
        done();
        assertSame(TravelTime.OFF, picked.get(0));

        open(TravelTime.OFF, "十號棚");
        assertNull(find("開車"));
        flip();
        settle();
        assertEquals("35 分", minutes("開車"));
    }

    @Test
    public void withoutAKeyTheMinutesAreFilledIn() {
        GoogleMaps.setKey(app, "");
        open(null, "十一號棚");
        assertNull(find("開車"));
        assertNull(find("從哪裡出發"));
        assertNotNull(find("用 Google 地圖看要多久"));
        click("15 分");
        done();
        assertEquals(new TravelTime(15, "", 0, 15), picked.get(0));
        open(null, "十一號棚");
        click("自動查車程…");
        settle();
        assertNotSame(dialog, ShadowDialog.getLatestDialog().getWindow().getDecorView());
        assertEquals(0, maps.questions.size());
    }

    // ---- In the editor

    @Test
    public void theEditorHasARow_andSavesIt() {
        add(7, "拍攝", "十二號棚", 14, 17);
        View editor = edit(7);
        assertEquals("無", value(editor));
        tapRow(editor);
        settle();
        dialog = top();
        assertEquals("35 分", minutes("開車"));
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals("35 分", value(editor));
        assertNotNull(FrostedEventsTest.text(editor, t -> t.equals("13:25 出發 · 13:10 提醒")));
        click(editor, "儲存");
        settle();
        CalendarEvent saved = load(7);
        assertEquals(new TravelTime(35, HOME, 0, 15), saved.way);

        editor = edit(7);
        assertEquals("35 分", value(editor));
        click(editor, "全天");
        idle();
        assertFalse("not for a whole day", FrostedEventsTest.text(editor, t -> t.equals("車程時間")).isShown());
    }

    @Test
    public void theRowGoesWithTheFeature() {
        add(7, "拍攝", "十三號棚", 14, 17);
        Features.set(app, Features.TRAVEL, false);
        View editor = edit(7);
        View title = FrostedEventsTest.text(editor, t -> t.equals("車程時間"));
        assertTrue(title == null || !title.isShown());
    }

    // ---- Helpers

    private void add(long id, String title, String place, int from, int to) {
        FakeCalendar.add(id, title, place, at(from), at(to));
    }

    private long at(int hour) {
        return day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private CalendarEvent load(long id) {
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(app, day, day, new HashSet<>())) {
            if (ev.eventId == id) return ev;
        }
        throw new AssertionError("no event " + id);
    }

    /** For an event at 14:00. */
    private void open(TravelTime current, String place) {
        TravelDialog.show(activity, AppTheme.of(activity), current, place, place, at(14), null, "", 0xFF0B8043,
                picked::add);
        dialog = top();
        settle();
    }

    private View edit(long id) {
        CalendarDialogs.showEventDetailDialog(activity, load(id), AppTheme.of(activity),
                new CalendarDialogs.Callbacks() {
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
        settle();
        return top();
    }

    private static View top() {
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    private static ViewGroup rowOf(View editor) {
        View title = FrostedEventsTest.text(editor, t -> t.equals("車程時間"));
        assertNotNull(title);
        assertTrue(title.isShown());
        return (ViewGroup) title.getParent().getParent();
    }

    private static String value(View editor) {
        return ((TextView) rowOf(editor).getChildAt(1)).getText().toString();
    }

    private static void tapRow(View editor) {
        View v = rowOf(editor);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        v.performClick();
    }

    /** Until all questions are answered, on whatever thread. */
    private void settle() {
        BooleanSupplier waiting = () -> dialog != null && find(v -> v instanceof TextView && v.isShown()
                && "正在問 Google 地圖…".contentEquals(((TextView) v).getText())) != null;
        for (int i = 0; i < 12 || i < 400 && waiting.getAsBoolean(); i++) {
            idle();
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        idle();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private View find(java.util.function.Predicate<View> wanted) {
        return FrostedEventsTest.find(dialog, wanted);
    }

    private View note(String part) {
        return find(v -> v instanceof TextView && v.isShown() && ((TextView) v).getText().toString().contains(part));
    }

    private View find(String text) {
        return find(v -> v instanceof TextView && v.isShown() && text.contentEquals(((TextView) v).getText()));
    }

    private void click(String text) {
        click(dialog, text);
    }

    private void click(View in, String text) {
        View v = FrostedEventsTest.find(in, x -> x instanceof TextView && x.isShown()
                && text.contentEquals(((TextView) x).getText()));
        assertNotNull(text, v);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        v.performClick();
    }

    private ViewGroup row(String mode) {
        View name = find(mode);
        assertNotNull(mode, name);
        return (ViewGroup) name.getParent();
    }

    private View card(String source) {
        return row(source);
    }

    private String minutes(String mode) {
        return ((TextView) row(mode).getChildAt(3)).getText().toString();
    }

    private String times() {
        View line = find(v -> v.getClass().getSimpleName().equals("Times"));
        return line.getContentDescription().toString();
    }

    private View button() {
        return ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE);
    }

    private void done() {
        button().performClick();
        idle();
    }

    private void flip() {
        ((Switch) find(v -> v instanceof Switch)).performClick();
    }
}
