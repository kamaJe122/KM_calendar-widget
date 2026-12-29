package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.os.Looper;
import android.view.View;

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
import org.robolectric.shadows.ShadowDialog;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/** Copying an event of a Notion database, from the button to the new page. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class CopyNotionTest {

    private static final String PAGE = "22222222-2222-2222-2222-222222222222";
    private static final String PLACE = "一號棚";
    private static final String PLACE_COLUMN = "eeee";
    private static final TravelTime WAY = new TravelTime(35, "家", 0, 15);

    private final LocalDate day = LocalDate.now().plusDays(1);
    private Application app;
    private Activity activity;
    private FakeNotion notion;
    private int changes;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        NotionManager.saveToken(app, "ntn_test");
        notion = new FakeNotion();
        notion.columns.put(PLACE_COLUMN, new String[]{"地點", "rich_text"});
        notion.addPage(PAGE, "開拍", day.atTime(14, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), false);
        notion.pages.get(PAGE).put(PLACE_COLUMN, new JSONObject().put("rich_text", new JSONArray().put(new JSONObject()
                .put("type", "text").put("plain_text", PLACE)
                .put("text", new JSONObject().put("content", PLACE)))));
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace("測試", Collections.singletonList(
                new NotionManager.NotionSource("list", FakeNotion.DATABASE, FakeNotion.DATABASE, "", "calendar",
                        "拍攝", "拍攝", "", FakeNotion.DATE, "拍攝日", "date", "", "", 0, false)),
                new ArrayList<>(), new ArrayList<>(), ""));
        sync();
        activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
    }

    @After
    public void tearDown() {
        NotionManager.clearAccount(app);
        notion.close();
    }

    @Test
    public void copiesAnEvent() throws Exception {
        saveCopy(copy());
        until(() -> changes == 1);
        assertCopied(FakeNotion.NEW_PAGE, null);
    }

    @Test
    public void copiesAnEventWithATravelTime() throws Exception {
        TravelTime.set(app, EventAlarmManager.notionKey(PAGE), WAY, PLACE);
        saveCopy(copy());
        until(() -> changes == 1);
        assertCopied(FakeNotion.NEW_PAGE, WAY);
        assertEquals("still known for the next event there", 35, TravelTime.lastTimeTo(app, PLACE));
    }

    @Test
    public void aTravelTimeThatNotionHasIsCopiedToo() throws Exception {
        notion.columns.put("ffff", new String[]{"車程", "number"});
        notion.pages.get(PAGE).put("ffff", new JSONObject().put("number", 40));
        sync();
        saveCopy(copy());
        until(() -> changes == 1);
        assertCopied(FakeNotion.NEW_PAGE, new TravelTime(40, "", 0, 0));
    }

    @Test
    public void copiesAgainWhileTheFirstOneIsStillBeingAdded() throws Exception {
        TravelTime.set(app, EventAlarmManager.notionKey(PAGE), WAY, PLACE);
        CountDownLatch answer = new CountDownLatch(1);
        notion.adding = answer;
        Dialog first = copy();
        saveCopy(first);
        until(() -> notion.count("POST /pages") == 1);
        Dialog second = copy(); // the answer comes in while this one is open
        answer.countDown();
        until(() -> changes == 1);
        assertFalse(first.isShowing());
        assertTrue(second.isShowing());
        saveCopy(second);
        until(() -> changes == 2);
        assertCopied(FakeNotion.NEW_PAGE, WAY);
        assertCopied(FakeNotion.NEW_PAGE.substring(0, 35) + "2", WAY);
    }

    // ---- Helpers

    private void assertCopied(String pageId, TravelTime way) {
        CalendarEvent ev = event(pageId);
        assertEquals("開拍", ev.title);
        assertEquals(PLACE, ev.location);
        assertEquals(event(PAGE).beginMillis, ev.beginMillis);
        assertEquals(way, ev.way);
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

    /** Opens the event and presses 複製. */
    private Dialog copy() {
        View editor = open();
        waitFor(100);
        press(editor, "複製整個行程");
        Dialog copy = ShadowDialog.getLatestDialog();
        waitFor(100);
        return copy;
    }

    private void saveCopy(Dialog copy) {
        View save = FrostedEventsTest.text(copy.getWindow().getDecorView(), t -> t.equals("儲存"));
        assertNotNull(save);
        save.performClick();
        idle();
        // It is at the same time as the original.
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    }

    private View open() {
        CalendarDialogs.showEventDetailDialog(activity, event(PAGE), AppTheme.of(activity),
                new CalendarDialogs.Callbacks() {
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
                });
        idle();
        return ShadowDialog.getLatestDialog().getWindow().getDecorView();
    }

    private CalendarEvent event(String pageId) {
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(app, day, day, new HashSet<>())) {
            if (ev.isNotion() && pageId.equals(NotionManager.formatUuid(ev.notionPageId))) return ev;
        }
        throw new AssertionError("no event " + pageId);
    }

    private static void press(View root, String description) {
        View v = FrostedEventsTest.find(root, x -> description.contentEquals(String.valueOf(x.getContentDescription())));
        assertNotNull(description, v);
        v.performClick();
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
