package io.github.kamaje122.calwidget;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/** Office days in Taiwan, from the government calendars that have been published so far. */
final class Workdays {

    static final int LAST_KNOWN_YEAR = 2027;

    /** Days off that fall on Monday to Friday; no weekend is a make-up work day in these years. */
    private static final String[] WEEKDAYS_OFF = {
            "2026-01-01", "2026-02-16", "2026-02-17", "2026-02-18", "2026-02-19", "2026-02-20",
            "2026-02-27", "2026-04-03", "2026-04-06", "2026-05-01", "2026-06-19", "2026-09-25",
            "2026-09-28", "2026-10-09", "2026-10-26", "2026-12-25",
            "2027-01-01", "2027-02-04", "2027-02-05", "2027-02-08", "2027-02-09", "2027-02-10",
            "2027-03-01", "2027-04-05", "2027-04-06", "2027-04-30", "2027-06-09", "2027-09-15",
            "2027-09-28", "2027-10-11", "2027-10-25", "2027-12-24", "2027-12-31"
    };
    private static final Set<LocalDate> OFF = new HashSet<>();

    static {
        for (String d : WEEKDAYS_OFF) OFF.add(LocalDate.parse(d));
    }

    private Workdays() {
    }

    static boolean isDayOff(LocalDate d) {
        return d.getDayOfWeek().getValue() >= 6 || OFF.contains(d);
    }

    /** The day itself when it is a work day, otherwise the first work day after it. */
    static LocalDate onOrAfter(LocalDate d) {
        while (isDayOff(d)) d = d.plusDays(1);
        return d;
    }
}
