package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/** Answers that arrive when the screen that asked is gone must not take the whole app down. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class OpenCloseTest {

    private static final String PAGE = "22222222-2222-2222-2222-222222222222";
    private final LocalDate day = LocalDate.now().plusDays(1);
    private Application app;
    private FakeNotion notion;
    private ActivityController<? extends Activity> screen;
    /** What went wrong away from the thread of the screen, which ends an app just the same. */
    private final List<Throwable> behind = Collections.synchronizedList(new ArrayList<>());
    private Thread.UncaughtExceptionHandler before;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> behind.add(e));
        FakeCalendar.installWithGoogle(app);
        notion = new FakeNotion();
        notion.addPage(PAGE, "開拍", day.atTime(14, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), false);
        NotionManager.saveToken(app, "ntn_test");
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace("測試", Collections.singletonList(
                new NotionManager.NotionSource("list", FakeNotion.DATABASE, FakeNotion.DATABASE, "", "calendar",
                        "拍攝", "拍攝", "", FakeNotion.DATE, "拍攝日", "date", "", "", 0, false)),
                new ArrayList<>(), new ArrayList<>(), ""));
    }

    @After
    public void tearDown() {
        notion.offline = false;
        notion.adding.countDown();
        notion.changing.countDown();
        UndoDelete.flush();
        waitFor(100);
        NotionManager.clearAccount(app);
        notion.close();
        Thread.setDefaultUncaughtExceptionHandler(before);
        for (Throwable e : behind) throw new AssertionError(e);
    }

    @Test
    public void closedWhileNotionAnswers() {
        for (int i = 0; i < 3; i++) {
            CountDownLatch answer = new CountDownLatch(1);
            notion.duringQuery = () -> await(answer);
            forgetLastSync();
            int asked = queries();
            open();
            until(() -> queries() > asked);
            close();
            answer.countDown();
            waitFor(150);
        }
    }

    @Test
    public void closedRightAfterDeleting() throws Exception {
        open();
        until(() -> page() != null);
        UndoDelete.flush();
        CalendarDialogs.showEventDetailDialog(screen.get(), page(), AppTheme.of(app), callbacks());
        idle();
        press(sheet(), "刪除");
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_POSITIVE).performClick();
        idle();
        close();
        until(() -> !notion.pages.containsKey(PAGE));
        waitFor(150);
    }

    @Test
    public void closedWhileSaving() throws Exception {
        for (boolean fails : new boolean[]{false, true}) {
            open();
            until(() -> page() != null);
            CalendarDialogs.showEventDetailDialog(screen.get(), page(), AppTheme.of(app), callbacks());
            waitFor(150);
            View form = sheet();
            ((EditText) FrostedEventsTest.find(form, v -> v instanceof EditText
                    && ((EditText) v).getText().toString().contains("開拍"))).setText(fails ? "開拍三" : "開拍二");
            notion.offline = fails;
            notion.changing = new CountDownLatch(1);
            press(form, "儲存");
            Dialog ask = ShadowDialog.getLatestDialog();
            if (ask instanceof AlertDialog && ask.isShowing()) {
                ((AlertDialog) ask).getButton(Dialog.BUTTON_POSITIVE).performClick();
                idle();
            }
            close();
            int dialogs = ShadowDialog.getShownDialogs().size();
            notion.changing.countDown();
            waitFor(300);
            assertEquals("nothing can be shown on a closed screen", dialogs, ShadowDialog.getShownDialogs().size());
            assertEquals("開拍二", notion.title(PAGE));
            String said = ShadowToast.getTextOfLatestToast();
            assertTrue("but the user hears of it: " + said, said.startsWith(fails ? "寫入 Notion 失敗" : "✅ 已儲存"));
        }
    }

    @Test
    public void closedWhileTimesAreAdded() throws Exception {
        notion.addPage(PAGE, "開拍(暫定)", day.atTime(14, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), false);
        open();
        until(() -> page() != null && page().tentative);
        CalendarDialogs.showEventDetailDialog(screen.get(), page(), AppTheme.of(app), callbacks());
        waitFor(150);
        View form = sheet();
        for (int i = 0; i < 2; i++) {
            press(form, "＋ 再加一個時間");
            for (int k = 0; k < 2; k++) {
                ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(Dialog.BUTTON_POSITIVE).performClick();
                idle();
            }
        }
        notion.adding = new CountDownLatch(1);
        press(form, "儲存");
        waitFor(100);
        close();
        notion.adding.countDown();
        until(() -> notion.pages.size() == 3);
        waitFor(300);
        assertEquals("all of them arrive", 2, Tentative.siblings(app, EventAlarmManager.notionKey(PAGE)).size());
    }

    /** Opened from a widget, by its event or its ＋, and closed again at any moment. */
    @Test
    public void openedAndClosedInQuickSuccession() {
        open();
        until(() -> page() != null);
        CalendarEvent ev = page();
        close();
        for (int i = 0; i < 24; i++) {
            forgetLastSync();
            AppPrefs.setViewMode(app, AppPrefs.VIEW_SCHEDULE + i % 5);
            Intent from = new Intent(app, MainActivity.class);
            if (i % 3 == 1) ev.writeToIntent(from);
            if (i % 3 == 2) from.putExtra(MainActivity.EXTRA_OPEN_CREATE_EVENT, true);
            if (i % 4 == 3) {
                screen = Robolectric.buildActivity(WidgetConfigActivity.class).setup();
            } else {
                screen = Robolectric.buildActivity(MainActivity.class, from).setup();
            }
            if (i % 2 == 0) idle();
            if (i % 5 == 0) waitFor(20);
            int dialogs = i % 2 == 0 ? -1 : ShadowDialog.getShownDialogs().size();
            close();
            waitFor(i % 7 == 0 ? 60 : 5);
            if (dialogs >= 0) assertEquals("not on a closed screen", dialogs, ShadowDialog.getShownDialogs().size());
        }
        waitFor(300);
    }

    // ===================== Helpers =====================

    private void open() {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
    }

    /** Like the phone does it: windows that are still open go with the screen. */
    private void close() {
        screen.pause().stop();
        screen.destroy();
        for (Dialog d : ShadowDialog.getShownDialogs()) {
            if (!d.isShowing()) continue;
            View v = d.getWindow().getDecorView();
            if (v.getParent() != null) d.getWindow().getWindowManager().removeViewImmediate(v);
        }
    }

    private CalendarDialogs.Callbacks callbacks() throws Exception {
        java.lang.reflect.Field f = MainActivity.class.getDeclaredField("dialogCallbacks");
        f.setAccessible(true);
        return (CalendarDialogs.Callbacks) f.get(screen.get());
    }

    private CalendarEvent page() {
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(app, day, day, Collections.emptySet())) {
            if (PAGE.equals(ev.notionPageId)) return ev;
        }
        return null;
    }

    private void forgetLastSync() {
        app.getSharedPreferences("notion_prefs", 0).edit().putLong("last_sync_ms", 0L).commit();
    }

    private int queries() {
        return notion.count("POST /data_sources/" + FakeNotion.DATABASE + "/query");
    }

    private static View sheet() {
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    private static void press(View in, String label) {
        View v = FrostedEventsTest.find(in, x -> x.isShown() && (label.contentEquals(String.valueOf(x.getContentDescription()))
                || x instanceof TextView && label.contentEquals(((TextView) x).getText())));
        assertNotNull(label, v);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        v.performClick();
        idle();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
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
        throw new AssertionError("took too long");
    }
}
