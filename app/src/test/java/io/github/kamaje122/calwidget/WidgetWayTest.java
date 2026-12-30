package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;
import android.provider.CalendarContract.Events;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;

/** 車程時間 in the list of the widget: a line of its own between the title and the time. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class WidgetWayTest {

    private final LocalDate day = LocalDate.now().plusDays(1);
    private Application app;
    private FakeNotion notion;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
    }

    @After
    public void tearDown() {
        if (notion == null) return;
        NotionManager.clearAccount(app);
        notion.close();
    }

    @Test
    public void saysWhenToLeaveAboveTheTime() {
        add(1, "剪輯", 11, 13, null);
        add(2, "拍攝", 14, 17, new TravelTime(35, "家", 0, 15));
        add(3, "晚餐", 18, 20, new TravelTime(70, "家", 1, 15));
        add(4, "散步", 21, 22, new TravelTime(10, "", 0, 15));
        RemoteViews.RemoteCollectionItems list = show(day);
        assertEquals("剪輯|11:00–13:00 · 一號棚", text(row(list, 0)));
        assertEquals("拍攝|13:25 出發 · 35 分|14:00–17:00 · 一號棚", text(row(list, 1)));
        assertEquals("晚餐|16:50 出發 · 1 小時 10 分|18:00–20:00 · 一號棚", text(row(list, 2)));
        assertEquals("散步|20:50 出發 · 10 分|21:00–22:00 · 一號棚", text(row(list, 3)));
        assertEquals(R.drawable.ic_way_car, icon(row(list, 1)));
        assertEquals(R.drawable.ic_way_scooter, icon(row(list, 2)));
        assertEquals("by hand: a car, as everywhere", R.drawable.ic_way_car, icon(row(list, 3)));
        assertEquals("the icon in words", "16:50 出發 · 機車 1 小時 10 分",
                row(list, 2).findViewById(R.id.item_way).getContentDescription().toString());

        Features.set(app, Features.TRAVEL, false);
        assertEquals("拍攝|14:00–17:00 · 一號棚", text(row(show(day), 1)));
    }

    @Test
    public void onlyOnTheFirstDay_andSaysWhenItIsTheEveningBefore() {
        add(1, "外景", 0, 30, new TravelTime(20, "", 0, 15));
        assertEquals("前一天 23:40 出發 · 20 分", text(row(show(day), 0)).split("\\|")[1]);
        String next = text(row(show(day.plusDays(1)), 0));
        assertTrue(next, next.startsWith("外景|") && !next.contains("出發"));
    }

    /** While scrolling, the list fills a row again that has shown another event before. */
    @Test
    public void aRowUsedAgainKeepsNothingOfTheEventBefore() {
        add(1, "拍攝", 14, 17, new TravelTime(35, "家", 0, 15));
        add(2, "剪輯", 18, 19, null);
        FakeCalendar.ROWS.get(1L).put(Events.EVENT_COLOR, 0xFF33B679);
        RemoteViews.RemoteCollectionItems list = show(day);
        View used = row(list, 0);
        assertEquals("拍攝|13:25 出發 · 35 分|14:00–17:00 · 一號棚", text(used));
        assertEquals(View.VISIBLE, used.findViewById(R.id.item_calendar_bar).getVisibility());
        list.getItemView(1).reapply(app, used);
        assertEquals("剪輯|18:00–19:00 · 一號棚", text(used));
        assertEquals(View.GONE, used.findViewById(R.id.item_calendar_bar).getVisibility());
        list.getItemView(0).reapply(app, used);
        assertEquals("拍攝|13:25 出發 · 35 分|14:00–17:00 · 一號棚", text(used));
    }

    @Test
    public void knowsTheTravelTimeOfNotion() throws Exception {
        NotionManager.saveToken(app, "ntn_test");
        notion = new FakeNotion();
        notion.columns.put("ffff", new String[]{"車程", "number"});
        String page = "22222222-2222-2222-2222-222222222222";
        notion.addPage(page, "開拍", day.atTime(14, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), false);
        notion.pages.get(page).put("ffff", new JSONObject().put("number", 40));
        NotionManager.saveCache(app, new NotionManager.CachedWorkspace("測試", Collections.singletonList(
                new NotionManager.NotionSource("list", FakeNotion.DATABASE, FakeNotion.DATABASE, "", "calendar",
                        "拍攝", "拍攝", "", FakeNotion.DATE, "拍攝日", "date", "", "", 0, false)),
                new ArrayList<>(), new ArrayList<>(), ""));
        boolean[] synced = {false};
        NotionManager.refreshEventsOnlyAsync(app, 0L, new NotionManager.SyncCallback() {
            @Override
            public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                synced[0] = true;
            }

            @Override
            public void onError(String message) {
                throw new AssertionError(message);
            }
        });
        for (int i = 0; i < 500 && !synced[0]; i++) {
            Thread.sleep(10);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        String shown = text(row(show(day), 0));
        assertTrue(shown, shown.startsWith("開拍|13:20 出發 · 40 分|14:00"));
        for (CalendarWidgetProvider.Event ev
                : CalendarWidgetProvider.loadEvents(app, 1, day, ZoneId.systemDefault(), false)) {
            assertEquals("the event that a tap opens knows it as well", 40, ev.travelMinutes);
        }
    }

    // ---- Helpers

    private void add(long id, String title, int from, int to, TravelTime way) {
        FakeCalendar.add(id, title, "一號棚", at(from), at(to));
        TravelTime.set(app, "G:" + id, way, null);
    }

    private long at(int hour) {
        return day.atStartOfDay().plusHours(hour).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** The list of the widget for this day. */
    private RemoteViews.RemoteCollectionItems show(LocalDate d) {
        return CalendarWidgetProvider.buildAgenda(app, 1, d, LocalDate.now(), ZoneId.systemDefault(), d, 200f);
    }

    private View row(RemoteViews.RemoteCollectionItems list, int i) {
        return list.getItemView(i).apply(app, new FrameLayout(app));
    }

    private static int icon(View row) {
        ImageView icon = row.findViewById(R.id.item_way_icon);
        return Shadows.shadowOf(icon.getDrawable()).getCreatedFromResId();
    }

    /** What can be read in a row, from top to bottom. */
    private static String text(View row) {
        TextView way = row.findViewById(R.id.item_way);
        boolean shown = row.findViewById(R.id.item_way_line).getVisibility() == View.VISIBLE;
        return ((TextView) row.findViewById(R.id.item_title)).getText() + "|" + (shown ? way.getText() + "|" : "")
                + ((TextView) row.findViewById(R.id.item_time)).getText();
    }
}
