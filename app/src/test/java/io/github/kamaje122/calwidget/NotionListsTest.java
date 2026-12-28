package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.view.View;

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
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Notion lists: columns that were renamed, lists that were just ticked, and lists of the same name. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, instrumentedPackages = "io.github.kamaje122.calwidget")
public class NotionListsTest {

    private static final String PAGE = "22222222-2222-2222-2222-222222222222";
    private static final String OTHER_PAGE = "33333333-3333-3333-3333-333333333333";
    private static final String NAME = "拍攝 · 行事曆";

    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate day = LocalDate.now().plusDays(3);
    private Application app;
    private FakeNotion notion;
    /** What the last change answered: "" when it worked, null while it is on its way. */
    private volatile String answer;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        NotionManager.saveToken(app, "ntn_test");
        notion = new FakeNotion();
        notion.views.put("v-open", FakeNotion.onlyDone(false));
        notion.views.put("v-done", FakeNotion.onlyDone(true));
        notion.addPage(PAGE, "開拍", at(18), false);
        notion.addPage(OTHER_PAGE, "殺青", at(20), true);
    }

    @After
    public void tearDown() {
        NotionManager.clearAccount(app);
        notion.close();
    }

    // ---- A column that was renamed in Notion

    @Test
    public void movesAnEventAfterItsDateColumnWasRenamed() throws Exception {
        save(open());
        sync();
        assertEquals(1, events("open").size());

        notion.rename(FakeNotion.DATE, "開工日");
        drag(schema(), 10);
        assertEquals("", answer);
        assertTrue(notion.start(PAGE), notion.start(PAGE).startsWith(day + "T10:00"));
        assertEquals("開工日", source("open").datePropName);
        assertEquals(at(10), at(events("open").get(0)));

        int before = notion.count("PATCH /pages/" + PAGE);
        drag(schema(), 11);
        assertEquals("", answer);
        assertEquals("the second time the name is right at once", before + 1, notion.count("PATCH /pages/" + PAGE));
    }

    @Test
    public void savesASheetThatWasOpenDuringTheRename() throws Exception {
        save(open());
        sync();
        NotionManager.NotionEditableSchema old = schema();
        notion.rename(FakeNotion.DATE, "開工日");
        notion.rename(FakeNotion.TITLE, "片名");
        change(old, "補拍", 9);
        assertEquals("", answer);
        assertTrue(notion.start(PAGE).startsWith(day + "T09:00"));
        assertTrue(notion.pages.get(PAGE).get(FakeNotion.TITLE).toString().contains("補拍"));
    }

    @Test
    public void aNewColumnWithTheOldNameIsLeftAlone() throws Exception {
        save(open());
        sync();
        NotionManager.NotionEditableSchema old = schema();
        notion.rename(FakeNotion.DATE, "開工日");
        notion.rename(FakeNotion.TITLE, "片名");
        notion.columns.put("dddd", new String[]{"拍攝日", "date"});
        change(old, "補拍", 9);
        assertEquals("", answer);
        assertTrue(notion.start(PAGE).startsWith(day + "T09:00"));
        assertFalse(notion.pages.get(PAGE).containsKey("dddd"));
    }

    @Test
    public void syncLearnsTheNewName() throws Exception {
        save(open());
        sync();
        notion.rename(FakeNotion.DATE, "開工日");
        sync();
        assertEquals("開工日", source("open").datePropName);
        assertEquals("", NotionManager.loadCache(app).diagnosticNote);
        assertEquals(1, events("open").size());
    }

    @Test
    public void dateColumnListTakesTheNewNameToo() throws Exception {
        NotionManager.NotionSource byColumn = new NotionManager.NotionSource("date", FakeNotion.DATABASE,
                FakeNotion.DATABASE, "", "date_prop", "拍攝 · [日期欄位] 拍攝日", "拍攝 (拍攝日)", "",
                FakeNotion.DATE, "拍攝日", "date", "", "", 0, false);
        save(byColumn);
        sync();
        notion.rename(FakeNotion.DATE, "開工日");
        sync();
        assertEquals("拍攝 · [日期欄位] 開工日", source("date").displayName);
        assertEquals("拍攝 (開工日)", source("date").shortLabel);
        assertEquals(2, events("date").size());
    }

    @Test
    public void secondDateColumnIsFoundByItsIdAsWell() throws Exception {
        notion.columns.put(FakeNotion.END, new String[]{"收工日", "date"});
        notion.pages.get(PAGE).put(FakeNotion.END, date(at(21)));
        NotionManager.NotionSource s = new NotionManager.NotionSource("open", FakeNotion.DATABASE,
                FakeNotion.DATABASE, "v-open", "calendar", NAME, NAME, "",
                FakeNotion.DATE, "拍攝日", "date", "收工日", "", 0, false);
        s.endDatePropId = FakeNotion.END;
        save(s);
        sync();
        notion.rename(FakeNotion.END, "結束");
        drag(schema(), 10);
        assertEquals("", answer);
        assertEquals("結束", source("open").endDatePropName);
        assertEquals(FakeNotion.END, source("open").endDatePropId);
        assertTrue(notion.pages.get(PAGE).get(FakeNotion.END).toString().contains(day + "T11:00"));
    }

    @Test
    public void saysWhichColumnIsGone() throws Exception {
        save(open());
        sync();
        NotionManager.NotionEditableSchema old = schema();
        notion.columns.remove(FakeNotion.DATE);
        drag(old, 10);
        assertTrue(answer, answer.contains("已經沒有「拍攝日」"));
        assertEquals("拍攝日", source("open").datePropName);
    }

    // ---- A list that was just ticked

    @Test
    public void readsOnlyTheListThatWasTicked() throws Exception {
        save(open(), view("done", "v-done", true));
        hideEverywhere("done");
        sync();
        assertEquals(1, events("open").size());
        assertEquals(0, events("done").size());

        AppPrefs.setAppCalendarHidden(app, "done", false);
        notion.asked.clear();
        assertEquals("1 ", tick("done"));
        assertEquals("殺青", events("done").get(0).title);
        assertEquals("the other list stays as it was", 1, events("open").size());
        assertEquals(0, notion.count("GET /views/v-open"));
        assertEquals(1, notion.count("POST /data_sources/" + FakeNotion.DATABASE + "/query"));
    }

    @Test
    public void takesTheFilterThatTheListHasNow() throws Exception {
        notion.views.put("v", FakeNotion.onlyDone(true));
        save(view("list", "v", false));
        assertEquals("1 ", tick("list"));
        assertEquals("殺青", events("list").get(0).title);
        assertTrue(source("list").resolvedFilterDetail().contains("已勾選"));
    }

    @Test
    public void keepsWhatWasThereWhenOffline() throws Exception {
        save(open());
        sync();
        notion.offline = true;
        String done = tick("open");
        assertTrue(done, done.contains("找不到 Notion"));
        assertEquals(1, events("open").size());
    }

    @Test
    public void aSyncThatBeganEarlierDoesNotTakeTheEventsAway() throws Exception {
        save(open(), view("done", "v-done", true));
        hideEverywhere("done");
        List<String> ticked = new ArrayList<>();
        notion.duringQuery = () -> {
            // The full sync has passed the hidden list by the time it is ticked.
            AppPrefs.setAppCalendarHidden(app, "done", false);
            NotionManager.syncListsAsync(app, Collections.singletonList("done"), null);
            until(() -> events("done").size() == 1);
            ticked.add("done");
        };
        NotionManager.CachedWorkspace before = NotionManager.loadCache(app);
        before.sources.sort((a, b) -> a.sourceKey.compareTo(b.sourceKey)); // "done" comes first
        NotionManager.saveCache(app, before);
        sync();
        assertEquals(1, ticked.size());
        assertEquals(1, events("open").size());
        assertEquals(1, events("done").size());
    }

    // ---- A color for one event

    @Test
    public void goldStaysWithAnEventFromNotion() throws Exception {
        save(open());
        sync();
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        CalendarDialogs.showEventDetailDialog(activity, shown(), AppTheme.of(activity),
                new CalendarDialogs.Callbacks() {
                    @Override
                    public void onJumpToDateAndView(LocalDate date, int view) {
                    }

                    @Override
                    public void onEventsMutated() {
                        answer = "";
                    }

                    @Override
                    public void onRequestWritePermission() {
                    }
                });
        View sheet = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        until(() -> FrostedEventsTest.text(sheet, t -> t.equals("儲存")) != null);
        FrostedEventsTest.find(sheet, v -> "金色".contentEquals(String.valueOf(v.getContentDescription()))).performClick();
        assertNull("Notion events keep any color", FrostedEventsTest.text(sheet, t -> t.contains("Google 沒有這個顏色")));
        answer = null;
        FrostedEventsTest.text(sheet, t -> t.equals("儲存")).performClick();
        until(() -> answer != null);
        assertEquals(FrostedColor.GOLD, shown().color);
        sync();
        assertEquals("after a sync", FrostedColor.GOLD, shown().color);
    }

    private CalendarEvent shown() {
        return NotionManager.loadAppEventsInRange(app, day, day, Collections.emptySet()).get(0);
    }

    // ---- Lists of the same name

    @Test
    public void tellsListsOfTheSameNameApart() throws Exception {
        Map<String, String> d = SameNameLists.differences(Arrays.asList(
                filtered("a", NAME, box("完成", false)), filtered("b", NAME, box("完成", true)),
                filtered("c", "拍攝 · 表格", box("完成", true))));
        assertEquals("只收沒勾「完成」的行程", d.get("a"));
        assertEquals("只收有勾「完成」的行程", d.get("b"));
        assertNull("its name is the only one", d.get("c"));
    }

    @Test
    public void leavesOutWhatTheyHaveInCommon() throws Exception {
        String place = "{\"property\":\"地點\",\"select\":{\"equals\":\"棚內\"}}";
        String kind = "{\"property\":\"類型\",\"select\":{\"does_not_equal\":\"會議\"}}";
        Map<String, String> d = SameNameLists.differences(Arrays.asList(
                filtered("a", NAME, "{\"and\":[" + place + "," + kind + "," + box("完成", false) + "]}"),
                filtered("b", NAME, "{\"and\":[" + place + "," + box("完成", true) + "]}"),
                filtered("c", NAME, place)));
        assertEquals("只收沒勾「完成」、「類型」不是「會議」的行程", d.get("a"));
        assertEquals("只收有勾「完成」的行程", d.get("b"));
        assertEquals("不管「類型」「完成」，都會收", d.get("c"));
    }

    @Test
    public void namesOtherDifferences() throws Exception {
        Map<String, String> d = SameNameLists.differences(Arrays.asList(
                filtered("all", NAME, ""), filtered("some", NAME, "{\"or\":[" + box("完成", false) + ","
                        + "{\"property\":\"地點\",\"select\":{\"equals\":\"棚內\"}}]}")));
        assertEquals("沒有篩選，全部都收", d.get("all"));
        assertEquals("只收沒勾「完成」或「地點」是「棚內」的行程", d.get("some"));

        d = SameNameLists.differences(Arrays.asList(filtered("a", NAME, ""), filtered("b", NAME, "")));
        assertEquals("條件和同名的清單一樣，留一個就好", d.get("a"));
    }

    // ---- Helpers

    private static String box(String column, boolean on) {
        return "{\"property\":\"" + column + "\",\"checkbox\":{\"equals\":" + on + "}}";
    }

    private static NotionManager.NotionSource filtered(String key, String name, String filter) {
        return new NotionManager.NotionSource(key, FakeNotion.DATABASE, FakeNotion.DATABASE, key, "calendar",
                name, name, "", FakeNotion.DATE, "拍攝日", "date", "", filter, 0, false);
    }

    private static NotionManager.NotionSource view(String key, String viewId, boolean done) {
        return new NotionManager.NotionSource(key, FakeNotion.DATABASE, FakeNotion.DATABASE, viewId, "calendar",
                NAME, NAME, "", FakeNotion.DATE, "拍攝日", "date", "", box("完成", done), 0, false);
    }

    private void hideEverywhere(String key) {
        AppPrefs.setAppCalendarHidden(app, key, true);
        CalendarWidgetProvider.setCalendarKeyHidden(app, CalendarWidgetProvider.PROFILE_DEFAULT, key, true);
    }

    private static NotionManager.NotionSource open() {
        return view("open", "v-open", false);
    }

    private void save(NotionManager.NotionSource... sources) {
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace(
                "測試", Arrays.asList(sources), new ArrayList<>(), new ArrayList<>(), ""));
    }

    private void sync() {
        boolean[] done = {false};
        until(() -> {
            if (done[0]) return true;
            NotionManager.refreshEventsOnlyAsync(app, 0L, new NotionManager.SyncCallback() {
                @Override
                public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                    done[0] = true;
                }

                @Override
                public void onError(String errorMessage) {
                    throw new AssertionError(errorMessage);
                }
            });
            pause();
            return done[0];
        });
    }

    /** @return how many events were read, and what went wrong */
    private String tick(String key) {
        String[] done = {null};
        NotionManager.syncListsAsync(app, Collections.singletonList(key),
                (events, problem) -> done[0] = events + " " + problem);
        until(() -> done[0] != null);
        return done[0];
    }

    private NotionManager.NotionEditableSchema schema() {
        NotionManager.NotionEditableSchema[] got = {null};
        NotionManager.fetchEditableSchemaAsync(app, "open", null, new NotionManager.SchemaCallback() {
            @Override
            public void onReady(NotionManager.NotionEditableSchema schema) {
                got[0] = schema;
            }

            @Override
            public void onError(String message) {
                throw new AssertionError(message);
            }
        });
        until(() -> got[0] != null);
        return got[0];
    }

    private void drag(NotionManager.NotionEditableSchema schema, int hour) {
        change(schema, null, hour);
    }

    private void change(NotionManager.NotionEditableSchema schema, String title, int hour) {
        answer = null;
        ZonedDateTime begin = day.atTime(hour, 0).atZone(zone);
        NotionManager.updateNotionEventAsync(app, "open", PAGE, schema, title, false, day, day, begin,
                begin.plusHours(1), "", null, null, null, new NotionManager.MutationCallback() {
                    @Override
                    public void onSuccess() {
                        answer = "";
                    }

                    @Override
                    public void onError(String errorMessage) {
                        answer = errorMessage;
                    }
                });
        until(() -> answer != null);
    }

    private NotionManager.NotionSource source(String key) {
        for (NotionManager.NotionSource s : NotionManager.loadCache(app).sources) {
            if (s.sourceKey.equals(key)) return s;
        }
        throw new AssertionError(key);
    }

    private List<NotionManager.NotionCachedEvent> events(String key) {
        List<NotionManager.NotionCachedEvent> out = new ArrayList<>();
        for (NotionManager.NotionCachedEvent ev : NotionManager.loadCache(app).events) {
            if (ev.sourceKey.equals(key)) out.add(ev);
        }
        return out;
    }

    private String at(int hour) {
        return day.atTime(hour, 0).atZone(zone).toOffsetDateTime().toString();
    }

    private String at(NotionManager.NotionCachedEvent ev) {
        return java.time.Instant.ofEpochMilli(ev.beginMillis).atZone(zone).toOffsetDateTime().toString();
    }

    private static JSONObject date(String start) throws Exception {
        return new JSONObject().put("date", new JSONObject().put("start", start));
    }

    private static void until(BooleanSupplier done) {
        for (int i = 0; i < 500; i++) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            if (done.getAsBoolean()) return;
            pause();
        }
        assertFalse("took too long", true);
    }

    private static void pause() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
