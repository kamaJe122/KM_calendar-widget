package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;

import java.lang.ref.WeakReference;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds events that are already at the same time, or at the same place on the same day. */
final class Conflicts {

    /** A time that is about to be saved. */
    static final class Slot {
        final long begin;
        final long end;

        Slot(long begin, long end) {
            this.begin = begin;
            this.end = end;
        }
    }

    private static final int SHOWN = 5;
    /** The question that is on the screen, and where. */
    private static WeakReference<AlertDialog> asking = new WeakReference<>(null);
    private static WeakReference<Activity> askingIn = new WeakReference<>(null);

    private Conflicts() {
    }

    /**
     * @param except the event being edited (null for a new one)
     * @return one line for every clash, empty when there is none
     */
    static List<String> find(Context context, List<Slot> slots, String location, CalendarEvent except) {
        List<String> out = new ArrayList<>();
        boolean byTime = Features.on(context, Features.WARN_OVERLAP);
        boolean byPlace = Features.on(context, Features.WARN_SAME_PLACE);
        if (slots.isEmpty() || !byTime && !byPlace) return out;
        ZoneId zone = ZoneId.systemDefault();
        long begin = Long.MAX_VALUE;
        long end = Long.MIN_VALUE;
        for (Slot slot : slots) {
            begin = Math.min(begin, slot.begin);
            end = Math.max(end, slot.end);
        }
        LocalDate first = day(begin, zone);
        LocalDate last = day(end, zone);
        String group = except == null ? "" : Tentative.groupOf(context, RecentEdits.keyOf(except));
        List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                context, first, last, AppPrefs.getAppHiddenCalendars(context));
        String place = location == null ? "" : normal(location);
        for (Slot slot : slots) {
            for (CalendarEvent ev : events) {
                // Something that runs for days (a campaign, a trip) is no reason to warn every time.
                if (ev.allDay || end(ev) - ev.beginMillis >= 86_400_000L || isSame(ev, except)) continue;
                // The other candidate times of the same plan: only one of them will stay.
                if (!group.isEmpty() && group.equals(Tentative.groupOf(context, RecentEdits.keyOf(ev)))) continue;
                boolean overlap = byTime && overlaps(ev, slot);
                boolean samePlace = byPlace && !place.isEmpty() && place.equals(normal(ev.location))
                        && day(ev.beginMillis, zone).equals(day(slot.begin, zone));
                if (!overlap && !samePlace) continue;
                LocalDate d = day(ev.beginMillis, zone);
                String line = d.getMonthValue() + "/" + d.getDayOfMonth() + " " + ev.formatTimeRange(zone)
                        + "　" + ev.title + (overlap ? "" : "（同一個地點）");
                if (!out.contains(line)) out.add(line);
            }
        }
        return out;
    }

    private static boolean overlaps(CalendarEvent ev, Slot slot) {
        if (!EndsOnly.isSplit(ev)) return ev.beginMillis < slot.end && end(ev) > slot.begin;
        for (long[] part : EndsOnly.parts(ev)) {
            if (part[0] < slot.end && part[1] > slot.begin) return true;
        }
        return false;
    }

    private static long end(CalendarEvent ev) {
        return ev.hasExplicitEnd && ev.endMillis > ev.beginMillis ? ev.endMillis : ev.beginMillis + 60_000L;
    }

    private static boolean isSame(CalendarEvent ev, CalendarEvent except) {
        return except != null && RecentEdits.keyOf(ev).equals(RecentEdits.keyOf(except))
                && (ev.isNotion() || ev.beginMillis == except.beginMillis);
    }

    private static LocalDate day(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
    }

    static String normal(String place) {
        return place.replaceAll("[\\s,，。()（）-]", "").toLowerCase(Locale.ROOT);
    }

    /** Runs {@code save} at once when there is no clash, otherwise asks first. */
    static void askThen(Activity activity, List<String> clashes, Runnable save) {
        AlertDialog open = asking.get();
        if (open != null && open.isShowing() && askingIn.get() == activity) return; // tapped twice, asked once
        if (clashes.isEmpty()) {
            save.run();
            return;
        }
        List<String> shown = clashes.subList(0, Math.min(SHOWN, clashes.size()));
        AlertDialog ask = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("和 " + clashes.size() + " 筆行程撞期")
                .setMessage(String.join("\n", shown) + (clashes.size() > SHOWN ? "\n…" : "")
                        + "\n\n不想再看到這個提醒：設定中心 → 功能開關。")
                .setPositiveButton("仍要儲存", (d, w) -> save.run())
                .setNegativeButton("回去改", null)
                .show();
        asking = new WeakReference<>(ask);
        askingIn = new WeakReference<>(activity);
    }
}
