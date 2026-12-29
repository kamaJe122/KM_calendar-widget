package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.PowerManager;

import java.util.List;

/**
 * Looks at the traffic once more before it is time to leave. Only for events whose way was looked up, and only ever
 * makes the reminder earlier.
 */
final class LeaveTraffic {

    /** Minutes before the planned time of the reminder. */
    static final int[] CHECKS = {45, 20};

    private static final String PREFS = "km_leave_traffic";

    /** One look at the traffic. */
    static final class Seen {
        final long checkedAt;
        /** Minutes the way takes, 0 when it could not be found out. */
        final int minutes;

        Seen(long checkedAt, int minutes) {
            this.checkedAt = checkedAt;
            this.minutes = minutes;
        }
    }

    /** An event whose traffic has to be looked at now. */
    static final class Check {
        final CalendarEvent event;
        final TravelTime travel;

        Check(CalendarEvent event, TravelTime travel) {
            this.event = event;
            this.travel = travel;
        }
    }

    private LeaveTraffic() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String key(CalendarEvent ev, TravelTime t) {
        return ev.beginMillis + "|" + RecentEdits.keyOf(ev) + "|" + t.mode + "|" + t.from + "|" + ev.addressToOpen();
    }

    static boolean isOn(Context context, CalendarEvent ev, TravelTime t) {
        return t.travel > 0 && t.isLookedUp() && Features.on(context, Features.TRAVEL_LIVE)
                && GoogleMaps.isReady(context) && MapLinks.opensMap(ev.addressToOpen());
    }

    static Seen seen(Context context, CalendarEvent ev, TravelTime t) {
        String s = sp(context).getString(key(ev, t), null);
        if (s == null) return null;
        String[] p = s.split(",");
        return new Seen(Long.parseLong(p[0]), Integer.parseInt(p[1]));
    }

    /**
     * When to look at the traffic: 0 for now, otherwise the time of the next look, or {@link Long#MAX_VALUE}.
     *
     * @param leaveAt when to remind without a traffic jam
     */
    static long nextCheck(long leaveAt, long lastCheck, long now) {
        if (now >= leaveAt) return Long.MAX_VALUE;
        for (int before : CHECKS) {
            long at = leaveAt - before * 60_000L;
            if (at > now) return at;
            boolean lastOne = before == CHECKS[CHECKS.length - 1];
            boolean nextOneIsDue = !lastOne && leaveAt - CHECKS[CHECKS.length - 1] * 60_000L <= now;
            if (lastCheck < at && !nextOneIsDue) return 0L;
        }
        return Long.MAX_VALUE;
    }

    /**
     * When to remind after a look at the traffic. Never later than planned, and never before the traffic was seen:
     * a reminder in the past would be taken for one that was missed.
     */
    static long leaveAt(long planned, int plannedMinutes, Seen seen) {
        if (seen == null || seen.minutes <= plannedMinutes) return planned;
        return Math.min(planned, Math.max(seen.checkedAt, planned - (seen.minutes - plannedMinutes) * 60_000L));
    }

    /** Asks Google Maps about every event. Needs the network. */
    static void look(Context context, List<Check> checks) {
        if (checks.isEmpty()) return;
        PowerManager pm = context.getSystemService(PowerManager.class);
        PowerManager.WakeLock awake = pm == null ? null
                : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kmcal:traffic");
        if (awake != null) awake.acquire(40_000L);
        try {
            SharedPreferences.Editor e = sp(context).edit();
            long old = System.currentTimeMillis() - 86_400_000L;
            for (String k : sp(context).getAll().keySet()) {
                if (Long.parseLong(k.substring(0, k.indexOf('|'))) < old) e.remove(k);
            }
            // Written down first, so that nobody else asks the same meanwhile.
            for (Check c : checks) {
                Seen before = seen(context, c.event, c.travel);
                e.putString(key(c.event, c.travel),
                        System.currentTimeMillis() + "," + (before == null ? 0 : before.minutes));
            }
            e.commit();
            for (Check c : checks) {
                Seen before = seen(context, c.event, c.travel);
                int minutes = before == null ? 0 : before.minutes;
                // The questions that are left belong to the user.
                if (GoogleMaps.askedToday(context) < GoogleMaps.FREE_PER_DAY - 10) {
                    try {
                        minutes = GoogleMaps.way(context, c.travel.from, c.event.addressToOpen(), c.travel.mode,
                                c.event.beginMillis, c.travel.travel).minutes();
                    } catch (MapsMcp.Failure ignored) {
                        // What was seen before still counts, and without it the planned time.
                    }
                }
                e.putString(key(c.event, c.travel), System.currentTimeMillis() + "," + minutes);
            }
            e.commit();
        } finally {
            if (awake != null && awake.isHeld()) awake.release();
        }
    }
}
