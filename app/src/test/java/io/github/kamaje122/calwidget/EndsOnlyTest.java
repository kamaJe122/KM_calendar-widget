package io.github.kamaje122.calwidget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** 「只看頭尾」: only the first and the last hour of a long event are shown and count as busy. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, instrumentedPackages = "io.github.kamaje122.calwidget")
public class EndsOnlyTest {

    private final ZoneId zone = ZoneId.systemDefault();
    private final LocalDate day = LocalDate.now().plusDays(2);
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FakeCalendar.install(app);
    }

    @Test
    public void marksOnlyTheChosenEvent() {
        add(1, 9, 18);
        add(2, 9, 18);
        EndsOnly.set(app, "G:1", true, false);
        assertTrue(load(1).endsOnly);
        assertFalse(load(2).endsOnly);

        Features.set(app, Features.ENDS_ONLY, false);
        assertFalse("switched off in the settings", load(1).endsOnly);
        Features.set(app, Features.ENDS_ONLY, true);
        EventAlarmManager.clear(app, load(1));
        assertFalse("deleted together with the event", load(1).endsOnly);
    }

    @Test
    public void cutsLongEventsInTwo() {
        CalendarEvent ev = marked(1, 9, 18);
        assertEquals("09:00–10:00、17:00–18:00", spans(ev));
        assertEquals("09:00–10:00、17:00–18:00", ev.formatAgendaSubtitle(zone));
        assertEquals("details still say the whole time", "09:00 – 18:00", ev.formatTimeRange(zone));
        assertEquals("two hours are both ends already", "09:00–11:00", spans(marked(2, 9, 11)));

        CalendarEvent night = marked(3, 22, 30);
        assertEquals("22:00–23:00、05:00–06:00", spans(night));
        assertEquals("22:00–23:00、隔天 05:00–06:00", night.formatAgendaSubtitle(zone, day.toEpochDay()));
    }

    @Test
    public void theTimeBetweenIsFree() {
        marked(1, 9, 18);
        FreeTime.Wish w = FreeTime.wish(app);
        w.days = 1;
        w.from = 8 * 60;
        w.to = 20 * 60;
        w.length = 30;
        w.gap = 0;
        w.weekends = true;
        w.ignored = new HashSet<>();
        StringBuilder free = new StringBuilder();
        for (FreeTime.Span s : FreeTime.find(app, w, day)) {
            free.append(CalendarEvent.formatHm(s.begin, zone)).append('-')
                    .append(CalendarEvent.formatHm(s.end, zone)).append(' ');
        }
        assertEquals("08:00-09:00 10:00-17:00 18:00-20:00 ", free.toString());
    }

    @Test
    public void warnsAboutClashesOnlyAtTheEnds() {
        marked(1, 9, 18);
        assertEquals(0, clashes(12, 14));
        assertEquals(0, clashes(10, 17));
        assertEquals(1, clashes(8, 12));
        assertEquals(1, clashes(16, 19));
        EndsOnly.set(app, "G:1", false, false);
        assertEquals(1, clashes(12, 14));
    }

    private int clashes(int from, int to) {
        return Conflicts.find(app, Collections.singletonList(new Conflicts.Slot(at(from), at(to))), "", null).size();
    }

    private CalendarEvent marked(long id, int from, int to) {
        add(id, from, to);
        EndsOnly.set(app, "G:" + id, true, false);
        return load(id);
    }

    private void add(long id, int from, int to) {
        FakeCalendar.add(id, "活動", "", at(from), at(to));
    }

    private long at(int hour) {
        LocalDateTime t = day.atStartOfDay().plusHours(hour);
        return t.atZone(zone).toInstant().toEpochMilli();
    }

    private CalendarEvent load(long id) {
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(app, day, day, new HashSet<>())) {
            if (ev.eventId == id) return ev;
        }
        throw new AssertionError("no event " + id);
    }

    private String spans(CalendarEvent ev) {
        List<long[]> parts = EndsOnly.parts(ev);
        StringBuilder sb = new StringBuilder();
        for (long[] p : parts) {
            if (sb.length() > 0) sb.append("、");
            sb.append(CalendarEvent.formatHm(p[0], zone)).append("–").append(CalendarEvent.formatHm(p[1], zone));
        }
        return sb.toString();
    }
}
