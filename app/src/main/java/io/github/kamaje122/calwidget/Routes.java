package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.net.Uri;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The stops of a day: directions through all of them, a short order, and which ones are done. */
final class Routes {

    /** Google Maps takes at most nine stops on the way to the last one. */
    static final int MAX_STOPS = 10;

    private static final String PREFS = "km_route";
    private static final String KEY_MODE = "mode";
    private static final String KEY_DONE = "done_";
    private static final String KEY_ORDER = "order_";
    static final String[] MODES = {"driving", "two-wheeler", "transit", "walking"};
    static final String[] MODE_NAMES = {"開車", "機車", "大眾運輸", "走路"};

    private static final Pattern POINT = Pattern.compile("^(-?\\d{1,2}\\.\\d+),\\s*(-?\\d{1,3}\\.\\d+)(?:\\(.*\\))?$");

    private Routes() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int mode(Context context) {
        return Math.max(0, Math.min(MODES.length - 1, sp(context).getInt(KEY_MODE, 0)));
    }

    static void setMode(Context context, int mode) {
        sp(context).edit().putInt(KEY_MODE, mode).apply();
    }

    // ---- Stops that were reached

    private static String doneKey(CalendarEvent ev) {
        return KEY_DONE + RecentEdits.keyOf(ev) + "@" + ev.startEpochDay;
    }

    static boolean isDone(Context context, CalendarEvent ev) {
        return sp(context).contains(doneKey(ev));
    }

    static void setDone(Context context, CalendarEvent ev, boolean done) {
        SharedPreferences.Editor e = sp(context).edit();
        if (done) e.putLong(doneKey(ev), System.currentTimeMillis());
        else e.remove(doneKey(ev));
        long old = System.currentTimeMillis() - 400L * 86_400_000L;
        for (java.util.Map.Entry<String, ?> x : sp(context).getAll().entrySet()) {
            if (x.getKey().startsWith(KEY_DONE) && x.getValue() instanceof Long && (Long) x.getValue() < old) {
                e.remove(x.getKey());
            }
        }
        e.apply();
    }

    // ---- Own order of a day

    static void saveOrder(Context context, LocalDate day, List<CalendarEvent> stops) {
        List<String> keys = new ArrayList<>();
        for (CalendarEvent ev : stops) keys.add(RecentEdits.keyOf(ev));
        SharedPreferences.Editor e = sp(context).edit();
        for (String k : sp(context).getAll().keySet()) {
            if (k.startsWith(KEY_ORDER)
                    && Long.parseLong(k.substring(KEY_ORDER.length())) < LocalDate.now().toEpochDay()) e.remove(k);
        }
        if (stops.isEmpty()) e.remove(KEY_ORDER + day.toEpochDay());
        else e.putString(KEY_ORDER + day.toEpochDay(), String.join(",", keys));
        e.apply();
    }

    // ---- Directions

    /** What Google Maps can look up for this address: a place, an address or "lat,lng"; "" for a bare link. */
    static String query(String address) {
        Matcher m = POINT.matcher(address.trim());
        if (m.matches()) return m.group(1) + "," + m.group(2);
        return MapLinks.opensMap(address) ? MapLinks.label(address).replaceAll("\\s+", " ").trim() : "";
    }

    /** From where the phone is now, through every address in this order. */
    static String url(List<String> addresses, String mode, boolean navigate) {
        List<String> stops = new ArrayList<>();
        for (String a : addresses) {
            String q = query(a);
            if (!q.isEmpty() && stops.size() < MAX_STOPS) stops.add(q);
        }
        if (stops.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("https://www.google.com/maps/dir/?api=1&destination=")
                .append(Uri.encode(stops.get(stops.size() - 1)));
        if (stops.size() > 1) {
            sb.append("&waypoints=").append(Uri.encode(String.join("|", stops.subList(0, stops.size() - 1))));
        }
        sb.append("&travelmode=").append(mode);
        return navigate ? sb.append("&dir_action=navigate").toString() : sb.toString();
    }

    static void open(Activity activity, List<String> addresses, boolean navigate) {
        String url = url(addresses, MODES[mode(activity)], navigate);
        if (url.isEmpty()) {
            // Only a short link: Google Maps knows where it leads.
            if (!addresses.isEmpty()) MapLinks.open(activity, addresses.get(0));
            return;
        }
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            activity.startActivity(new Intent(view).setPackage(MapLinks.MAPS_APP));
        } catch (RuntimeException e) {
            Phones.start(activity, view, "找不到可以開啟地圖的 App");
        }
    }

    // ---- A short order

    /** Latitude and longitude of the address, or null when it cannot be found. Needs the network. */
    static double[] locate(Context context, String address) {
        Matcher m = POINT.matcher(address.trim());
        if (m.matches()) return new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))};
        String q = query(address);
        if (q.isEmpty() || !Geocoder.isPresent()) return null;
        try {
            List<Address> found = new Geocoder(context, Locale.TRADITIONAL_CHINESE).getFromLocationName(q, 1);
            return found == null || found.isEmpty() ? null
                    : new double[]{found.get(0).getLatitude(), found.get(0).getLongitude()};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static double distance(double[] a, double[] b) {
        double lat = Math.toRadians((a[0] + b[0]) / 2);
        return Math.hypot(a[0] - b[0], (a[1] - b[1]) * Math.cos(lat)) * 111.2; // km
    }

    /** A short way through all points that begins at the first one, as the crow flies. */
    static int[] shortOrder(double[][] p) {
        int n = p.length;
        int[] order = new int[n];
        boolean[] used = new boolean[n];
        for (int i = 1, at = 0; i < n; i++) {
            used[at] = true;
            int best = -1;
            for (int j = 0; j < n; j++) {
                if (!used[j] && (best < 0 || distance(p[at], p[j]) < distance(p[at], p[best]))) best = j;
            }
            order[i] = best;
            at = best;
        }
        // Turn pieces around as long as that makes the way shorter.
        boolean better = true;
        while (better) {
            better = false;
            for (int i = 1; i < n - 1; i++) {
                for (int j = i + 1; j < n; j++) {
                    double before = distance(p[order[i - 1]], p[order[i]])
                            + (j + 1 < n ? distance(p[order[j]], p[order[j + 1]]) : 0);
                    double after = distance(p[order[i - 1]], p[order[j]])
                            + (j + 1 < n ? distance(p[order[i]], p[order[j + 1]]) : 0);
                    if (after < before - 1e-9) {
                        for (int a = i, b = j; a < b; a++, b--) {
                            int t = order[a];
                            order[a] = order[b];
                            order[b] = t;
                        }
                        better = true;
                    }
                }
            }
        }
        return order;
    }

    static double length(double[][] p, int[] order) {
        double sum = 0;
        for (int i = 1; i < order.length; i++) sum += distance(p[order[i - 1]], p[order[i]]);
        return sum;
    }

    /** The day's events that have an address on the map: in the user's own order, otherwise by time. */
    static List<CalendarEvent> stops(Context context, LocalDate day) {
        List<CalendarEvent> out = new ArrayList<>();
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(
                context, day, day, AppPrefs.getAppHiddenCalendars(context))) {
            String a = ev.addressToOpen();
            if (ev.startEpochDay == day.toEpochDay() && !a.isEmpty() && MapLinks.opensMap(a)
                    && MeetingLinks.of(context, ev).isEmpty()) {
                out.add(ev);
            }
        }
        out.sort(java.util.Comparator.comparingLong(ev -> ev.allDay ? 0L : ev.beginMillis));
        String own = sp(context).getString(KEY_ORDER + day.toEpochDay(), "");
        if (!own.isEmpty()) {
            List<String> keys = java.util.Arrays.asList(own.split(","));
            out.sort(java.util.Comparator.comparingInt(ev -> {
                int i = keys.indexOf(RecentEdits.keyOf(ev));
                return i < 0 ? keys.size() : i;
            }));
        }
        return out;
    }
}
