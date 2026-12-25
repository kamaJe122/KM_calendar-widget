package io.github.kamaje122.calwidget;

import java.util.List;
import java.util.Locale;

/**
 * Narrows the calendar down to the events that match a word or belong to one calendar.
 * Not saved: the next start of the app shows everything. Widgets and reminders are not affected.
 */
final class FocusFilter {

    private static volatile String query = "";
    private static volatile String sourceKey = "";
    private static volatile String label = "";

    private FocusFilter() {
    }

    static void set(String text, String onlySourceKey, String shownAs) {
        query = text.toLowerCase(Locale.ROOT);
        sourceKey = onlySourceKey;
        label = shownAs;
    }

    static void clear() {
        set("", "", "");
    }

    static boolean isOn() {
        return !query.isEmpty() || !sourceKey.isEmpty();
    }

    static String label() {
        return label;
    }

    static void apply(List<CalendarEvent> events) {
        if (!isOn()) return;
        final String q = query;
        final String key = sourceKey;
        events.removeIf(ev -> !key.isEmpty() && !key.equals(ev.sourceKey)
                || !CalendarDataRepository.matches(ev, q));
    }
}
