package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.RemoteViews;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAppWidgetManager;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** The dates in the list of the widget: Android never tells a widget how far its list was scrolled. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rTW-w411dp-h891dp")
public class WidgetDatesTest {

    private static final String[] WEEK = {"週一", "週二", "週三", "週四", "週五", "週六", "週日"};
    /** Never at the end of a month. */
    private final LocalDate day = LocalDate.now().plusMonths(1).withDayOfMonth(10);
    private Application app;
    private ShadowAppWidgetManager widgets;
    private int id;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.installWithGoogle(app);
        widgets = Shadows.shadowOf(AppWidgetManager.getInstance(app));
        id = widgets.createWidget(CalendarWidgetProvider.class, R.layout.widget_calendar);
        add(1, "剪輯", day, 11);
        add(2, "拍攝", day.plusDays(1), 9);
        add(3, "晚餐", day.plusDays(1), 18);
    }

    @Test
    public void everyDateIsScrolledWithItsEvents() {
        CalendarWidgetProvider.setDaysToShow(app, id, 3);
        assertEquals("[" + name(day) + " 10日, 剪輯 @10日, " + name(day.plusDays(1)) + " 11日, 拍攝 @11日, 晚餐 @11日, "
                + name(day.plusDays(2)) + " 12日, 沒有行程]", rows(day, day).toString());
        tap(day);
        assertEquals("nothing above the list that could be wrong", View.GONE,
                widget().findViewById(R.id.day_header).getVisibility());
    }

    @Test
    public void aDayOfAnotherMonthSaysSo() {
        CalendarWidgetProvider.setDaysToShow(app, id, 2);
        LocalDate last = day.withDayOfMonth(1).minusDays(1);
        List<String> rows = rows(last, last);
        assertEquals(name(last) + " " + last.getDayOfMonth() + "日", rows.get(0));
        assertTrue(rows.toString(), rows.contains(
                name(last.plusDays(1)) + " " + last.plusDays(1).getMonthValue() + "月1日"));
    }

    @Test
    public void withASingleDayTheDateStaysAboveTheList() {
        CalendarWidgetProvider.setDaysToShow(app, id, 1);
        assertEquals("[剪輯]", rows(day, day).toString());
        tap(day);
        View header = widget().findViewById(R.id.day_header);
        assertEquals(View.VISIBLE, header.getVisibility());
        assertEquals("10日", ((TextView) header.findViewById(R.id.day_title)).getText().toString());
    }

    @Test
    public void aTappedDateIsShownFromItsTop_butARefreshLeavesTheListAlone() {
        CalendarWidgetProvider.setDaysToShow(app, id, 3);
        CalendarWidgetProvider.updateWidget(app, id);
        assertEquals("the first time", 0, scrolledTo());
        CalendarWidgetProvider.updateWidget(app, id);
        assertEquals("a refresh", -1, scrolledTo());
        tap(day);
        assertEquals("another day", 0, scrolledTo());
        CalendarWidgetProvider.updateWidget(app, id);
        assertEquals("a refresh", -1, scrolledTo());
        tap(day);
        assertEquals("the same day again", 0, scrolledTo());
        new CalendarWidgetProvider().onReceive(app, new Intent(CalendarWidgetProvider.ACTION_TODAY)
                .setData(Uri.parse("calwidget://today/" + id)));
        assertEquals("back to today", 0, scrolledTo());
    }

    // ---- Helpers

    private static String name(LocalDate d) {
        return WEEK[d.getDayOfWeek().getValue() - 1];
    }

    private void add(long row, String title, LocalDate d, int hour) {
        long begin = d.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        FakeCalendar.add(row, title, "", begin, begin + 3_600_000L);
    }

    private void tap(LocalDate d) {
        new CalendarWidgetProvider().onReceive(app, new Intent(CalendarWidgetProvider.ACTION_SELECT)
                .setData(Uri.parse("calwidget://select/" + id + "/" + d.toEpochDay())));
    }

    private View widget() {
        return widgets.getViewFor(id);
    }

    /** Where the last update has sent the list; -1 = nowhere. */
    private int scrolledTo() {
        ListView list = widget().findViewById(R.id.agenda_list);
        int to = Shadows.shadowOf(list).getSmoothScrolledPosition();
        list.smoothScrollToPosition(-1);
        return to;
    }

    /** The rows of the list from top to bottom, events with their date. */
    private List<String> rows(LocalDate first, LocalDate month) {
        RemoteViews.RemoteCollectionItems items = CalendarWidgetProvider.buildAgenda(
                app, id, first, LocalDate.now(), ZoneId.systemDefault(), month, 200f);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < items.getItemCount(); i++) {
            View row = items.getItemView(i).apply(app, new FrameLayout(app));
            TextView date = row.findViewById(R.id.item_date);
            if (row.findViewById(R.id.item_day) != null) {
                out.add(((TextView) row.findViewById(R.id.item_weekday)).getText() + " "
                        + ((TextView) row.findViewById(R.id.item_day)).getText());
            } else if (date == null) {
                out.add(((TextView) row).getText().toString());
            } else {
                out.add(((TextView) row.findViewById(R.id.item_title)).getText()
                        + (date.getVisibility() == View.VISIBLE ? " @" + date.getText() : ""));
            }
        }
        return out;
    }
}
