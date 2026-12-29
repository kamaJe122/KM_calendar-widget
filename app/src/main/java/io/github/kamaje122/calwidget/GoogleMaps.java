package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

/** How long the way to an event takes, asked from Google Maps with the user's own key. */
final class GoogleMaps {

    static final String KEY_PAGE = "https://mapsplatform.google.com/maps-demo-key/";
    /** What a free key may ask in one day. */
    static final int FREE_PER_DAY = 100;

    private static final String PREFS = "km_maps";
    private static final String KEY_KEY = "key";
    private static final String KEY_HOME = "home";
    private static final String KEY_DAY = "day";
    private static final String KEY_COUNT = "count";
    /** In the order of {@link Routes#MODES}. */
    private static final String[] MODES = {"DRIVE", "TWO_WHEELER", "TRANSIT", "WALK"};

    private GoogleMaps() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String key(Context context) {
        return sp(context).getString(KEY_KEY, "");
    }

    static void setKey(Context context, String key) {
        sp(context).edit().putString(KEY_KEY, key.replaceAll("\\s+", "")).apply();
    }

    static boolean isReady(Context context) {
        return !key(context).isEmpty();
    }

    /** Where the user usually leaves from, or "". */
    static String home(Context context) {
        return sp(context).getString(KEY_HOME, "");
    }

    static void setHome(Context context, String address) {
        sp(context).edit().putString(KEY_HOME, address.trim()).apply();
    }

    /** Questions asked today, on this phone. */
    static int askedToday(Context context) {
        return sp(context).getLong(KEY_DAY, 0L) == LocalDate.now().toEpochDay() ? sp(context).getInt(KEY_COUNT, 0) : 0;
    }

    private static JSONObject ask(Context context, String tool, JSONObject arguments) throws MapsMcp.Failure {
        synchronized (GoogleMaps.class) {
            sp(context).edit().putInt(KEY_COUNT, askedToday(context) + 1)
                    .putLong(KEY_DAY, LocalDate.now().toEpochDay()).apply();
        }
        return MapsMcp.call(key(context), tool, arguments);
    }

    /**
     * The way from one address to the other. Needs the network.
     *
     * @param mode        index in {@link Routes#MODES}
     * @param startMillis when to be there
     * @param guess       minutes the way took last time or is thought to take; decides whose traffic counts
     */
    static MapsMcp.Way way(Context context, String from, String to, int mode, long startMillis, int guess)
            throws MapsMcp.Failure {
        return between(context, waypoint(context, from), waypoint(context, to), mode, startMillis, guess);
    }

    /** The same, but an answer of the last minutes is not asked for again. */
    static MapsMcp.Way recentWay(Context context, String from, String to, int mode, long startMillis, int guess)
            throws MapsMcp.Failure {
        String about = from + "\n" + to + "\n" + startMillis + "\n" + mode;
        synchronized (RECENT) {
            Recent known = RECENT.get(about);
            if (known != null && Math.abs(System.currentTimeMillis() - known.at) < RECENT_MS) return known.way;
        }
        MapsMcp.Way way = way(context, from, to, mode, startMillis, guess);
        synchronized (RECENT) {
            RECENT.put(about, new Recent(way));
        }
        return way;
    }

    /** Answers of the last minutes, so that opening the same event again costs no questions. */
    private static final long RECENT_MS = 10L * 60_000L;
    private static final Map<String, Recent> RECENT = new LinkedHashMap<String, Recent>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Recent> eldest) {
            return size() > 40;
        }
    };

    /** Which place a short link leads to, so that it is asked for only once and not for every way of getting there. */
    private static final Map<String, String> PLACES = new ConcurrentHashMap<>();

    private static final class Recent {
        final MapsMcp.Way way;
        final long at = System.currentTimeMillis();

        Recent(MapsMcp.Way way) {
            this.way = way;
        }
    }

    private static MapsMcp.Way between(Context context, JSONObject from, JSONObject to, int mode, long startMillis,
                                       int guess) throws MapsMcp.Failure {
        try {
            JSONObject q = MapsMcp.wayQuestion(from, to, MODES[mode], startMillis,
                    startMillis - guess * 60_000L, System.currentTimeMillis());
            // A place name without a city means the one in Taiwan.
            if ("Asia/Taipei".equals(TimeZone.getDefault().getID())) {
                q.put("locationBias", new JSONObject().put("latitude", 24.15).put("longitude", 120.95));
            }
            MapsMcp.Way way = MapsMcp.way(ask(context, "compute_routes", q));
            if (way == null) throw new MapsMcp.Failure("Google 地圖找不到這條路，可能沒有這種走法，或地址不夠完整。", false);
            return way;
        } catch (JSONException e) {
            throw new MapsMcp.Failure("這個地址不能查路程。", false);
        }
    }

    /** A short question that shows whether the key works. Needs the network. */
    static MapsMcp.Way tryKey(Context context) throws MapsMcp.Failure {
        return way(context, "台北車站", "台北101", 3, 0L, 0);
    }

    private static JSONObject waypoint(Context context, String address) throws MapsMcp.Failure {
        String q = Routes.query(address);
        try {
            if (q.matches("-?[\\d.]+,-?[\\d.]+")) {
                String[] p = q.split(",");
                return MapsMcp.at(Double.parseDouble(p[0]), Double.parseDouble(p[1]));
            }
            if (!q.isEmpty()) return MapsMcp.address(q);
            // Only a short link: Google knows which place it leads to.
            String link = EventLinks.firstUrl(address);
            String id = PLACES.get(link);
            if (id == null) {
                id = MapsMcp.placeId(ask(context, "resolve_maps_urls",
                        new JSONObject().put("urls", new org.json.JSONArray().put(link))));
                if (id.isEmpty()) throw new MapsMcp.Failure("這個地圖連結找不到地點，請改填地址。", false);
                PLACES.put(link, id);
            }
            return MapsMcp.place(id);
        } catch (JSONException e) {
            throw new MapsMcp.Failure("這個地址不能查路程。", false);
        }
    }

    static String kilometers(int meters) {
        return meters < 1000 ? meters + " 公尺" : String.format(Locale.US, "%.1f 公里", meters / 1000f);
    }
}
